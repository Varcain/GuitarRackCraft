/*
 * Copyright (C) 2026 Kamil Lulko <kamil.lulko@gmail.com>
 *
 * This file is part of Guitar RackCraft.
 *
 * Guitar RackCraft is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Guitar RackCraft is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Guitar RackCraft. If not, see <https://www.gnu.org/licenses/>.
 */

package com.varcain.guitarrackcraft.engine

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * How a preset loaded: [missing] the effects that couldn't be added (the
 * others are in the rack with their settings).
 */
data class PresetLoad(
    val missing: List<String>,
    val metronome: MetronomeSnapshot? = null,
) {
    /** What didn't load, to tell; null if it all did. */
    val problem: String? get() = if (missing.isEmpty()) null else "missing: ${missing.joinToString()}"
}

/**
 * Manages preset save/load using JSON files stored in filesDir/presets/.
 * Each preset captures the full chain state (all plugins' control ports + state properties).
 */
class PresetManager(private val engine: NativeEngine) {

    companion object {
        private const val TAG = "PresetManager"
        private const val PRESETS_DIR = "presets"

        /** The file a preset of this name is saved in. */
        fun presetFile(context: Context, name: String): File =
            File(File(context.filesDir, PRESETS_DIR).apply { mkdirs() }, "$name.json")
    }

    private fun presetsDir(context: Context): File {
        val dir = File(context.filesDir, PRESETS_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /**
     * Save the current chain state as a named preset.
     * @return true if saved successfully.
     */
    fun savePreset(context: Context, name: String, metronome: MetronomeSnapshot): Boolean {
        val stateJson = engine.saveChainState()
        if (stateJson == null) {
            Log.e(TAG, "savePreset: nativeSaveChainState returned null")
            return false
        }

        // Parse the native JSON and add metadata
        val root = metronome.attachTo(JSONObject(stateJson))
        root.put("presetName", name)
        root.put("timestamp", System.currentTimeMillis())

        // Collect plugin URIs for quick identification
        val plugins = root.optJSONArray("plugins")
        if (plugins != null) {
            val uris = JSONArray()
            for (i in 0 until plugins.length()) {
                uris.put(plugins.getJSONObject(i).optString("uri", ""))
            }
            root.put("pluginUris", uris)
        }

        val file = File(presetsDir(context), "$name.json")
        file.writeText(root.toString(2))
        Log.i(TAG, "savePreset: saved '$name' to ${file.absolutePath}")
        return true
    }

    /**
     * Load a preset by name: reads the file and delegates to [loadPresetFromJson].
     * @return how it loaded, or null if it couldn't be read.
     */
    fun loadPreset(context: Context, name: String): PresetLoad? {
        val file = File(presetsDir(context), "$name.json")
        if (!file.exists()) {
            Log.e(TAG, "loadPreset: file not found: ${file.absolutePath}")
            return null
        }
        return loadPresetFromJson(file.readText())
    }

    /**
     * Load a preset from a raw JSON string: clears the current rack, adds plugins by URI,
     * then restores their control port values and state properties. Plugins that can't
     * be added are skipped; the others still get their settings.
     * @return how it loaded, or null if the JSON has no plugins array (the rack is left as it is).
     */
    fun loadPresetFromJson(json: String): PresetLoad? {
        val root = JSONObject(json)
        val plugins = root.optJSONArray("plugins")
        if (plugins == null) {
            Log.e(TAG, "loadPresetFromJson: no plugins array in preset")
            return null
        }

        // Clear current rack (remove in reverse order to keep indices valid)
        val rackSize = engine.getRackSize()
        for (i in (rackSize - 1) downTo 0) {
            engine.removePluginFromRack(i)
        }

        // Add each plugin by URI. The native engine accepts "FORMAT:id":
        //   LV2  → "LV2:<lv2-uri>"
        //   VST2 → "VST2:<uuid>"
        //   VST3 → "VST3:<uuid>"
        // Legacy presets (pre-2026-05-26) wrote only "uri" without a "format"
        // field — back then only LV2 was supported, so default to "LV2".
        // Rack position of each plugin added, with its JSON entry
        val added = mutableListOf<Pair<Int, JSONObject>>()
        val missing = mutableListOf<String>()
        for (i in 0 until plugins.length()) {
            val pluginObj = plugins.getJSONObject(i)
            val uri = pluginObj.optString("uri", "")
            val format = pluginObj.optString("format", "").ifEmpty { "LV2" }
            if (uri.isEmpty()) {
                Log.e(TAG, "loadPresetFromJson: plugin[$i] has no URI")
                missing += "effect ${i + 1}"
                continue
            }
            val fullId = "$format:$uri"
            val pos = engine.addPluginToRack(fullId, -1)
            if (pos < 0) {
                Log.e(TAG, "loadPresetFromJson: failed to add plugin '$fullId'")
                missing += pluginName(fullId, uri)
                continue
            }
            added += pos to pluginObj
        }

        // Restore parameters for each plugin added. A plugin's state reported as not
        // restored is only logged: some report it every time, the rest still applies.
        for ((pos, pluginObj) in added) {
            if (!restorePluginFromJson(pos, pluginObj)) {
                Log.w(TAG, "loadPresetFromJson: plugin at $pos reported its state not restored")
            }
        }

        Log.i(TAG, "loadPresetFromJson: restored, missing=$missing")
        return PresetLoad(missing, MetronomeSnapshot.fromJson(root.optJSONObject("metronome")))
    }

    /** A plugin's name if the engine knows it, else the end of its URI. */
    private fun pluginName(fullId: String, uri: String): String =
        runCatching { engine.getAvailablePlugins().firstOrNull { it.fullId == fullId }?.name }.getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?: uri.trimEnd('/', '#').substringAfterLast('/').substringAfterLast('#').ifEmpty { uri }

    /**
     * List all saved presets.
     * @return list of preset names (without .json extension).
     */
    fun listPresets(context: Context): List<String> {
        val dir = presetsDir(context)
        return dir.listFiles { f -> f.extension == "json" }
            ?.map { it.nameWithoutExtension }
            ?.sorted()
            ?: emptyList()
    }

    /**
     * Delete a saved preset.
     * @return true if deleted.
     */
    fun deletePreset(context: Context, name: String): Boolean {
        val file = File(presetsDir(context), "$name.json")
        val ok = file.delete()
        Log.i(TAG, "deletePreset: '$name' deleted=$ok")
        return ok
    }

    fun getPresetJson(context: Context, name: String): String? {
        val file = File(presetsDir(context), "$name.json")
        return if (file.exists()) file.readText() else null
    }

    private fun restorePluginFromJson(pluginIndex: Int, pluginObj: JSONObject): Boolean {
        // Control ports
        val controlPortsArr = pluginObj.optJSONArray("controlPorts")
        val portCount = controlPortsArr?.length() ?: 0
        val portValues = FloatArray(portCount)
        val portIndices = IntArray(portCount)
        for (i in 0 until portCount) {
            val cp = controlPortsArr!!.getJSONObject(i)
            portIndices[i] = cp.getInt("index")
            portValues[i] = cp.getDouble("value").toFloat()
        }

        // State properties
        val propsArr = pluginObj.optJSONArray("stateProperties")
        val propCount = propsArr?.length() ?: 0
        val propKeys = Array(propCount) { "" }
        val propTypes = Array(propCount) { "" }
        val propValues = Array(propCount) { ByteArray(0) }
        val propFlags = IntArray(propCount)
        for (i in 0 until propCount) {
            val prop = propsArr!!.getJSONObject(i)
            propKeys[i] = prop.getString("key")
            propTypes[i] = prop.getString("type")
            propFlags[i] = prop.optInt("flags", 0)

            val encoding = prop.optString("encoding", "")
            val valueStr = prop.optString("value", "")
            propValues[i] = if (encoding == "base64") {
                Base64.decode(valueStr, Base64.DEFAULT)
            } else {
                // String value — add null terminator for LV2 compatibility
                (valueStr + "\u0000").toByteArray(Charsets.UTF_8)
            }
        }

        return engine.restorePluginState(
            pluginIndex, portValues, portIndices,
            propKeys, propTypes, propValues, propFlags
        )
    }
}

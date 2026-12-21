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

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** How a rack card was shown. */
data class CardUi(
    val expanded: Boolean = true,
    val uiMode: UiType? = null,
    val x11Scale: Float = Float.NaN,
    val modguiScale: Float = Float.NaN,
)

/** A rack card's look, saved by its place in the rack. */
data class SavedCard(val pluginId: String, val ui: CardUi)

/** What the screens showed, read when they open. */
data class SavedUi(val cards: List<SavedCard>, val playbackOpen: Boolean)

/**
 * The app as it was when last used, put back on the next start: the rack
 * with every effect's settings, how its cards were shown, and the playback
 * session. Saved under the app's files whenever it goes to the background,
 * and as it is used, so a crash loses little.
 *
 * A start that crashes before it is through counts against the saved
 * state: after [MAX_FAILED_STARTS] such starts in a row, the next one
 * starts fresh, in case it is what crashes the app.
 */
object LastState {
    private const val TAG = "LastState"
    private const val DIR_NAME = "last_state"
    private const val RACK_FILE = "rack.json"
    private const val UI_FILE = "ui.json"
    const val PLAYBACK_FILE = "playback.json"

    private const val PREFS = "startup"
    private const val KEY_UNFINISHED = "unfinishedStarts"
    /** Starts in a row that may crash before the state is set aside. */
    const val MAX_FAILED_STARTS = 2
    /** The preset a rack set aside after crashes is kept as, with the date and time. */
    const val CRASHED_RACK_PRESET = "Rack before crash"
    /** The preset a rack that could not all be restored is kept as, with the date and time. */
    const val UNRESTORED_RACK_PRESET = "Rack before restart"

    /** Saves outlive the screen that asked for them. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** One save at a time. */
    val writeLock = Mutex()

    // A replacement preset may already have updated preferences by the time
    // we set aside the rack from the previous run.
    private var startupMetronome: MetronomeSnapshot? = null

    @Volatile private var begun = false
    @Volatile private var startedFresh = false
    /** The preset the rack set aside on a fresh start is in, if it is. */
    @Volatile var crashedRackPreset: String? = null
        private set
    /** The rack was restored (or found in place) in this process. */
    @Volatile var rackRestored = false
    /** The rack and playback are being restored: leaving meanwhile doesn't finish the start. */
    @Volatile var restoring = false

    /** The rack's state as last written, to write only changes. */
    @Volatile var lastRackJson: String? = null

    fun dir(context: Context): File = File(context.filesDir, DIR_NAME)

    /**
     * Called as the app starts: counts the start, and sets the saved state
     * aside if the starts before it crashed. Once per process.
     */
    @Synchronized
    fun begin(context: Context) {
        if (begun) return
        begun = true
        startupMetronome = MetronomePreferences(context).read()
        (context.applicationContext as? Application)?.registerActivityLifecycleCallbacks(LeaveWatcher(context.applicationContext))
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val unfinished = prefs.getInt(KEY_UNFINISHED, 0)
        if (unfinished > MAX_FAILED_STARTS) {
            Log.w(TAG, "$unfinished starts in a row did not finish: starting fresh")
            // The rack stays at hand as a preset, in case it was not the cause
            readRack(context)?.let { json -> crashedRackPreset = keepAsPreset(context, CRASHED_RACK_PRESET, json) }
            discard(context)
            startedFresh = true
            prefs.edit().putInt(KEY_UNFINISHED, 1).commit()
        } else {
            // Written now: a crash leaves no chance later
            prefs.edit().putInt(KEY_UNFINISHED, unfinished + 1).commit()
        }
    }

    /**
     * Keeps a rack as a new preset named [base] with the date and time, so it
     * never replaces one kept before. Returns its name, or null if it failed.
     */
    fun keepAsPreset(context: Context, base: String, json: String): String? = runCatching {
        val stamp = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())
        var name = "$base ($stamp)"
        var n = 2
        while (PresetManager.presetFile(context, name).exists()) name = "$base ($stamp, ${n++})"
        val preset = runCatching {
            startupMetronome?.attachTo(JSONObject(json))?.toString(2)
        }.onFailure { Log.w(TAG, "Keeping original rack without metronome metadata", it) }
            .getOrNull() ?: json
        PresetManager.presetFile(context, name).writeText(preset)
        name
    }.onFailure { Log.e(TAG, "Keeping the rack as a preset failed", it) }.getOrNull()

    /** Whether this start was fresh, after starts that crashed; told once. */
    fun takeFreshStart(): Boolean = startedFresh.also { startedFresh = false }

    /** The app started without crashing, or left normally. */
    fun startFinished(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_UNFINISHED, 0) != 0) prefs.edit().putInt(KEY_UNFINISHED, 0).apply()
    }

    /**
     * Finishes the start when the app goes to the background, unless it does
     * while the restore runs. Watching from the start, before the engine is up.
     */
    private class LeaveWatcher(private val context: Context) : Application.ActivityLifecycleCallbacks {
        private var started = 0

        override fun onActivityStarted(activity: Activity) {
            started++
        }

        override fun onActivityStopped(activity: Activity) {
            started = (started - 1).coerceAtLeast(0)
            if (started == 0 && !restoring) startFinished(context)
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    /** Removes the saved state and the files kept for it. */
    private fun discard(context: Context) {
        dir(context).deleteRecursively()
        playbackWorkDir(context).deleteRecursively()
    }

    /** Where files decoded for playback tracks are kept between runs. */
    fun playbackWorkDir(context: Context): File = File(context.noBackupFilesDir, "playback")

    fun playbackFile(context: Context): File = File(dir(context), PLAYBACK_FILE)

    // --- Rack ---

    /** The rack's state as [NativeEngine.saveChainState] gave it, or null. */
    fun readRack(context: Context): String? = runCatching {
        File(dir(context), RACK_FILE).takeIf { it.exists() }?.readText()
    }.onFailure { Log.e(TAG, "Reading the rack failed", it) }.getOrNull()

    /** Writes the rack's state if it changed; under [writeLock]. */
    fun writeRack(context: Context, chainJson: String) {
        if (chainJson == lastRackJson) return
        writeAtomically(File(dir(context), RACK_FILE), chainJson)
        lastRackJson = chainJson
    }

    // --- Screens ---

    fun readUi(context: Context): SavedUi? = runCatching {
        val file = File(dir(context), UI_FILE)
        if (!file.exists()) return null
        val json = JSONObject(file.readText())
        val arr = json.optJSONArray("cards") ?: JSONArray()
        SavedUi(
            cards = (0 until arr.length()).map { i ->
                val c = arr.getJSONObject(i)
                SavedCard(
                    pluginId = c.optString("pluginId"),
                    ui = CardUi(
                        expanded = c.optBoolean("expanded", true),
                        uiMode = UiType.values().firstOrNull { it.name == c.optString("uiMode") },
                        x11Scale = c.optDouble("x11Scale", Double.NaN).toFloat(),
                        modguiScale = c.optDouble("modguiScale", Double.NaN).toFloat(),
                    ),
                )
            },
            playbackOpen = json.optBoolean("playbackOpen", false),
        )
    }.onFailure { Log.e(TAG, "Reading the screens failed", it) }.getOrNull()

    /** Under [writeLock]. */
    fun writeUi(context: Context, ui: SavedUi) {
        val cards = JSONArray()
        ui.cards.forEach { c ->
            cards.put(JSONObject().apply {
                put("pluginId", c.pluginId)
                put("expanded", c.ui.expanded)
                c.ui.uiMode?.let { put("uiMode", it.name) }
                if (!c.ui.x11Scale.isNaN()) put("x11Scale", c.ui.x11Scale.toDouble())
                if (!c.ui.modguiScale.isNaN()) put("modguiScale", c.ui.modguiScale.toDouble())
            })
        }
        val json = JSONObject().apply {
            put("cards", cards)
            put("playbackOpen", ui.playbackOpen)
        }.toString()
        val file = File(dir(context), UI_FILE)
        if (file.exists() && runCatching { file.readText() }.getOrNull() == json) return
        writeAtomically(file, json)
    }

    /** Written whole and synced, then put in place, so a crash or power loss leaves the last one. */
    fun writeAtomically(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray())
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }
}

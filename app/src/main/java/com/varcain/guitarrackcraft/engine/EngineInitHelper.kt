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
import android.util.Log
import com.varcain.guitarrackcraft.BuildConfig
import java.io.File

/**
 * Shared engine initialization logic used by both MainActivity and X11PluginUIActivity.
 */
object EngineInitHelper {

    private const val TAG = "EngineInitHelper"

    /** The engine was set up in this process. */
    @Volatile private var processReady = false

    /**
     * Runs [init], which sets the engine up and says whether it did, once per
     * process: a new activity in the same process (Back then back in, a
     * configuration change) finds the engine, with the rack in it, as it
     * was. nativeInit again would replace them with empty ones.
     */
    @Synchronized
    fun initOnce(init: () -> Boolean): Boolean {
        if (!processReady) processReady = init()
        return processReady
    }

    /**
     * Initialize the native engine with LV2 path, native lib dir, and files dir.
     * For playstore flavor, extracts plugin .so from PAD packs first.
     * Returns true if initialization succeeded.
     */
    fun initEngine(
        context: Context,
        onExtractionProgress: ((extracted: Int, total: Int) -> Unit)? = null
    ): Boolean {
        val engine = NativeEngine.getInstance()
        val lv2Dir = File(context.applicationContext.filesDir, "lv2")
        val lv2Path = lv2Dir.canonicalPath
        Log.d(TAG, "Setting LV2 path: $lv2Path")
        engine.nativeSetLv2Path(lv2Path)
        engine.nativeSetNativeLibDir(context.applicationInfo.nativeLibraryDir ?: "")
        engine.nativeSetFilesDir(context.applicationContext.filesDir.absolutePath)

        // For playstore flavor: extract plugin .so from PAD packs before init
        if (BuildConfig.USE_ASSET_PACKS) {
            PluginAssetExtractor.ensurePluginsExtracted(context, onExtractionProgress)
            val pluginDir = PluginAssetExtractor.getPluginDir(context)
            engine.nativeSetPluginLibDir(pluginDir.absolutePath)
            Log.d(TAG, "Plugin lib dir (PAD): ${pluginDir.absolutePath}")
        }

        // The writable scratch dir plugin UI .so copies go to; the X11 client
        // libs themselves load from nativeLibraryDir.
        engine.ensureX11LibsDir(context)
        val ok = engine.nativeInit()
        if (!ok) {
            Log.e(TAG, "Failed to initialize native engine")
        } else {
            val count = engine.getAvailablePlugins().size
            Log.d(TAG, "Native engine init OK, plugin count=$count")
        }
        return ok
    }
}

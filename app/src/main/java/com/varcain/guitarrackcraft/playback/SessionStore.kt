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

package com.varcain.guitarrackcraft.playback

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What a saved session holds of a track. Files from the device are kept in
 * the session's folder ([sourcePath]); takes are the app's recordings
 * ([recording], their timestamp).
 */
data class SessionTrackDoc(
    val name: String,
    val kind: TrackKind,
    val sourcePath: String?,
    val recording: String?,
    val tone: TrackTone,
    val volume: Float,
    val pan: Float,
    val muted: Boolean,
    val offsetSec: Double,
)

/** What is saved of a session; two equal ones sound the same. */
data class SessionDoc(
    val tracks: List<SessionTrackDoc>,
    /** Index of the soloed track. */
    val solo: Int?,
    val loop: LoopState,
    val liveMuted: Boolean,
)

/** A saved session, as listed. */
data class SavedSession(
    val name: String,
    val dir: File,
    val savedAt: Long,
    val trackCount: Int,
)

/** A saved session, read back. */
class SessionFile(
    val name: String,
    val doc: SessionDoc,
    val positionSec: Double,
    val view: PlaybackView?,
)

/**
 * Saved playback sessions: a folder each in the app's files, with
 * [SESSION_FILE] and the session's audio files.
 */
object SessionStore {
    const val SESSION_FILE = "session.json"
    private const val DIR_NAME = "sessions"
    private const val FORMAT = 1

    fun root(context: Context): File = File(context.filesDir, DIR_NAME)

    /** The folder a session of this name is saved in. */
    fun folderFor(context: Context, name: String): File = File(root(context), folderName(name))

    /** A name as a folder name: names that differ only in odd characters share it. */
    fun folderName(name: String): String =
        name.trim().replace(Regex("[^A-Za-z0-9 ._()\\-]"), "_").trim('.', ' ').take(64).ifEmpty { "Session" }

    /**
     * A file in [dir] for a track's audio, named after it and not one of
     * [taken]: the files the session keeps. Others there are left over.
     */
    fun audioFileFor(dir: File, trackName: String, taken: Set<String>): File {
        val base = folderName(trackName)
        var name = "$base.wav"
        var n = 2
        while (name in taken) {
            name = "$base ($n).wav"
            n++
        }
        return File(dir, name)
    }

    fun list(context: Context): List<SavedSession> =
        root(context).listFiles { f -> f.isDirectory }
            ?.mapNotNull { dir ->
                runCatching {
                    val json = JSONObject(File(dir, SESSION_FILE).readText())
                    SavedSession(
                        name = json.optString("name", dir.name),
                        dir = dir,
                        savedAt = json.optLong("savedAt", dir.lastModified()),
                        trackCount = json.optJSONArray("tracks")?.length() ?: 0,
                    )
                }.getOrNull()
            }
            ?.sortedByDescending { it.savedAt }
            ?: emptyList()

    fun write(dir: File, name: String, doc: SessionDoc, positionSec: Double, view: PlaybackView) {
        val tracks = JSONArray()
        doc.tracks.forEach { t ->
            tracks.put(JSONObject().apply {
                put("name", t.name)
                put("kind", t.kind.name)
                // Device files by name in the folder, so it can move
                t.sourcePath?.let { put("file", File(it).name) }
                t.recording?.let { put("recording", it) }
                put("tone", t.tone.name)
                put("volume", t.volume.toDouble())
                put("pan", t.pan.toDouble())
                put("muted", t.muted)
                put("offsetSec", t.offsetSec)
            })
        }
        val json = JSONObject().apply {
            put("format", FORMAT)
            put("name", name)
            put("savedAt", System.currentTimeMillis())
            put("positionSec", positionSec)
            put("view", view.name)
            put("liveMuted", doc.liveMuted)
            doc.solo?.let { put("solo", it) }
            put("loop", JSONObject().apply {
                put("enabled", doc.loop.enabled)
                put("startSec", doc.loop.startSec)
                put("endSec", doc.loop.endSec)
            })
            put("tracks", tracks)
        }
        // Written whole, then put in place, so a crash leaves the last save
        val tmp = File(dir, "$SESSION_FILE.tmp")
        tmp.writeText(json.toString(2))
        if (!tmp.renameTo(File(dir, SESSION_FILE))) {
            File(dir, SESSION_FILE).writeText(json.toString(2))
            tmp.delete()
        }
    }

    fun read(dir: File): SessionFile {
        val json = JSONObject(File(dir, SESSION_FILE).readText())
        val arr = json.optJSONArray("tracks") ?: JSONArray()
        val tracks = (0 until arr.length()).mapNotNull { i ->
            val t = arr.getJSONObject(i)
            val kind = enumOrNull<TrackKind>(t.optString("kind")) ?: return@mapNotNull null
            SessionTrackDoc(
                name = t.optString("name", "Track ${i + 1}"),
                kind = kind,
                sourcePath = t.optString("file").takeIf { it.isNotEmpty() }?.let { File(dir, it).absolutePath },
                recording = t.optString("recording").takeIf { it.isNotEmpty() },
                tone = enumOrNull<TrackTone>(t.optString("tone")) ?: TrackTone.DRY,
                volume = t.optDouble("volume", 1.0).toFloat(),
                pan = t.optDouble("pan", 0.0).toFloat(),
                muted = t.optBoolean("muted", false),
                offsetSec = t.optDouble("offsetSec", 0.0),
            )
        }
        val loop = json.optJSONObject("loop")
        return SessionFile(
            name = json.optString("name", dir.name),
            doc = SessionDoc(
                tracks = tracks,
                solo = if (json.has("solo")) json.optInt("solo") else null,
                loop = LoopState(
                    enabled = loop?.optBoolean("enabled", false) ?: false,
                    startSec = loop?.optDouble("startSec", 0.0) ?: 0.0,
                    endSec = loop?.optDouble("endSec", 0.0) ?: 0.0,
                ),
                liveMuted = json.optBoolean("liveMuted", false),
            ),
            positionSec = json.optDouble("positionSec", 0.0),
            view = enumOrNull<PlaybackView>(json.optString("view")),
        )
    }

    private inline fun <reified T : Enum<T>> enumOrNull(name: String): T? =
        enumValues<T>().firstOrNull { it.name == name }
}

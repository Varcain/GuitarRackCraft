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
import com.varcain.guitarrackcraft.engine.LastState.writeAtomically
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

/**
 * The playback as it was when the app was last used, to put back on the
 * next start: tracks by their files' paths, [owned] those decoded for it.
 */
class LastPlayback(
    val doc: SessionDoc,
    val owned: Set<String>,
    val positionSec: Double,
    /** The saved session it is, if any. */
    val sessionName: String?,
    val sessionDir: String?,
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
        // Device files by name in the folder, so it can move
        val json = docToJson(doc) { File(it).name }.apply {
            put("format", FORMAT)
            put("name", name)
            put("savedAt", System.currentTimeMillis())
            put("positionSec", positionSec)
            put("view", view.name)
        }
        writeAtomically(File(dir, SESSION_FILE), json.toString(2))
    }

    fun read(dir: File): SessionFile {
        val json = JSONObject(File(dir, SESSION_FILE).readText())
        return SessionFile(
            name = json.optString("name", dir.name),
            doc = docFromJson(json) { File(dir, it).absolutePath },
            positionSec = json.optDouble("positionSec", 0.0),
            view = enumOrNull<PlaybackView>(json.optString("view")),
        )
    }

    fun writeLast(file: File, last: LastPlayback) {
        val json = docToJson(last.doc) { it }.apply {
            put("owned", JSONArray(last.owned.toList()))
            put("positionSec", last.positionSec)
            last.sessionName?.let { put("sessionName", it) }
            last.sessionDir?.let { put("sessionDir", it) }
        }
        writeAtomically(file, json.toString())
    }

    fun readLast(file: File): LastPlayback? {
        if (!file.exists()) return null
        val json = JSONObject(file.readText())
        val owned = json.optJSONArray("owned")
        return LastPlayback(
            doc = docFromJson(json) { it },
            owned = (0 until (owned?.length() ?: 0)).map { owned!!.getString(it) }.toSet(),
            positionSec = json.optDouble("positionSec", 0.0),
            sessionName = json.optString("sessionName").takeIf { it.isNotEmpty() },
            sessionDir = json.optString("sessionDir").takeIf { it.isNotEmpty() },
        )
    }

    /** A doc as JSON, a track's device file written as [fileValue] gives it. */
    private fun docToJson(doc: SessionDoc, fileValue: (String) -> String): JSONObject {
        val tracks = JSONArray()
        doc.tracks.forEach { t ->
            tracks.put(JSONObject().apply {
                put("name", t.name)
                put("kind", t.kind.name)
                t.sourcePath?.let { put("file", fileValue(it)) }
                t.recording?.let { put("recording", it) }
                put("tone", t.tone.name)
                put("volume", t.volume.toDouble())
                put("pan", t.pan.toDouble())
                put("muted", t.muted)
                put("offsetSec", t.offsetSec)
            })
        }
        return JSONObject().apply {
            put("liveMuted", doc.liveMuted)
            doc.solo?.let { put("solo", it) }
            put("loop", JSONObject().apply {
                put("enabled", doc.loop.enabled)
                put("startSec", doc.loop.startSec)
                put("endSec", doc.loop.endSec)
            })
            put("tracks", tracks)
        }
    }

    /** A doc from JSON, a track's device file found by [filePath]. */
    private fun docFromJson(json: JSONObject, filePath: (String) -> String): SessionDoc {
        val arr = json.optJSONArray("tracks") ?: JSONArray()
        val tracks = (0 until arr.length()).mapNotNull { i ->
            val t = arr.getJSONObject(i)
            val kind = enumOrNull<TrackKind>(t.optString("kind")) ?: return@mapNotNull null
            SessionTrackDoc(
                name = t.optString("name", "Track ${i + 1}"),
                kind = kind,
                sourcePath = t.optString("file").takeIf { it.isNotEmpty() }?.let(filePath),
                recording = t.optString("recording").takeIf { it.isNotEmpty() },
                tone = enumOrNull<TrackTone>(t.optString("tone")) ?: TrackTone.DRY,
                volume = t.optDouble("volume", 1.0).toFloat(),
                pan = t.optDouble("pan", 0.0).toFloat(),
                muted = t.optBoolean("muted", false),
                offsetSec = t.optDouble("offsetSec", 0.0),
            )
        }
        val loop = json.optJSONObject("loop")
        return SessionDoc(
            tracks = tracks,
            solo = if (json.has("solo")) json.optInt("solo") else null,
            loop = LoopState(
                enabled = loop?.optBoolean("enabled", false) ?: false,
                startSec = loop?.optDouble("startSec", 0.0) ?: 0.0,
                endSec = loop?.optDouble("endSec", 0.0) ?: 0.0,
            ),
            liveMuted = json.optBoolean("liveMuted", false),
        )
    }

    private inline fun <reified T : Enum<T>> enumOrNull(name: String): T? =
        enumValues<T>().firstOrNull { it.name == name }
}

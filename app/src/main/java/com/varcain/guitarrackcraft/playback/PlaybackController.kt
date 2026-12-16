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

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import com.varcain.guitarrackcraft.engine.AudioDecoder
import com.varcain.guitarrackcraft.engine.NativeEngine
import com.varcain.guitarrackcraft.engine.PlaybackEngine
import com.varcain.guitarrackcraft.engine.RecordingEntry
import com.varcain.guitarrackcraft.engine.RecordingManager
import com.varcain.guitarrackcraft.engine.LastState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class TrackKind { BACKING, DI, TAKE }

/** How a track sounds; see the native TrackTone. */
enum class TrackTone(val native: Int, val label: String) {
    DRY(0, "Dry"),
    RECORDED(1, "Recorded"),
    RACK(2, "Rack"),
}

enum class PlaybackView(val label: String) {
    LIST("List"),
    TIMELINE("Timeline"),
    PADS("Pads"),
}

/** Volume slider position (0–1) to gain: a square law, so 0.7071 is −6 dB. */
fun volumeGain(position: Float): Float = position * position

const val DEFAULT_BACKING_VOLUME = 0.7071f

data class SessionTrack(
    val slot: Int,
    val name: String,
    val kind: TrackKind,
    /** The file played Dry or through the Rack: a backing track or a DI. */
    val sourcePath: String,
    /** A take's processed file, for the Recorded tone. */
    val recordedPath: String?,
    /** Files decoded for the session, deleted with the track. */
    val ownsSource: Boolean,
    val durationSec: Double = 0.0,
    val offsetSec: Double = 0.0,
    val volume: Float,
    val pan: Float = 0f,
    val muted: Boolean = false,
    val tone: TrackTone,
    /** The recording a take comes from. */
    val recordingTimestamp: String? = null,
    val peaks: FloatArray = FloatArray(0),
    val recordedPeaks: FloatArray? = null,
    /** The engine's rate when it was loaded: at another, it loads again. */
    val loadedRate: Float = 0f,
) {
    val hasRecorded: Boolean get() = recordedPath != null
    val endSec: Double get() = offsetSec + durationSec

    /** The tones this track can take. */
    val tones: List<TrackTone>
        get() = when {
            kind == TrackKind.BACKING -> listOf(TrackTone.DRY)
            hasRecorded -> listOf(TrackTone.DRY, TrackTone.RECORDED, TrackTone.RACK)
            else -> listOf(TrackTone.DRY, TrackTone.RACK)
        }

    /** The peaks of the file the tone plays. */
    val tonePeaks: FloatArray
        get() = if (tone == TrackTone.RECORDED) recordedPeaks ?: peaks else peaks
}

data class TransportState(
    val playing: Boolean = false,
    val positionSec: Double = 0.0,
    val lengthSec: Double = 0.0,
)

/** The loop; with no range set the whole session loops. */
data class LoopState(
    val enabled: Boolean = false,
    val startSec: Double = 0.0,
    val endSec: Double = 0.0,
) {
    val hasRange: Boolean get() = endSec > startSec
}

/** A take being recorded, added as a track when recording stops. */
data class TakeInProgress(
    val name: String,
    val files: RecordingManager.Files,
    val liveMuted: Boolean,
    /** Tracks switched from Rack to Dry while it records. */
    val dryWhileRecording: Set<Int>,
)

/** A mix being exported. */
data class ExportProgress(val label: String, val fraction: Float)

class PlaybackMessage(
    val text: String,
    val actionLabel: String? = null,
    val action: (() -> Unit)? = null,
)

/**
 * The tracks played along with the live guitar, their shared transport, and
 * takes recorded over them. Owns the engine's playback session.
 */
@OptIn(FlowPreview::class)
class PlaybackController(
    private val app: Application,
    private val scope: CoroutineScope,
    /** The rack and playback being restored: the tracks stay as they are until it's done. */
    val restoring: StateFlow<Boolean>,
) {
    private val prefs = app.getSharedPreferences("playback", Context.MODE_PRIVATE)

    private val _tracks = MutableStateFlow<List<SessionTrack>>(emptyList())
    val tracks: StateFlow<List<SessionTrack>> = _tracks.asStateFlow()

    private val _transport = MutableStateFlow(TransportState())
    val transport: StateFlow<TransportState> = _transport.asStateFlow()

    private val _loop = MutableStateFlow(LoopState())
    val loop: StateFlow<LoopState> = _loop.asStateFlow()

    private val _liveMuted = MutableStateFlow(false)
    val liveMuted: StateFlow<Boolean> = _liveMuted.asStateFlow()

    private val _solo = MutableStateFlow<Int?>(null)
    val solo: StateFlow<Int?> = _solo.asStateFlow()

    private val _view = MutableStateFlow(
        PlaybackView.values().firstOrNull { it.name == prefs.getString(KEY_VIEW, null) } ?: PlaybackView.LIST
    )
    val view: StateFlow<PlaybackView> = _view.asStateFlow()

    private val _take = MutableStateFlow<TakeInProgress?>(null)
    val take: StateFlow<TakeInProgress?> = _take.asStateFlow()

    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    private val _messages = MutableSharedFlow<PlaybackMessage>(extraBufferCapacity = 8)
    val messages: SharedFlow<PlaybackMessage> = _messages.asSharedFlow()

    /** The saved session these tracks are, if any. */
    private val _sessionName = MutableStateFlow<String?>(null)
    val sessionName: StateFlow<String?> = _sessionName.asStateFlow()
    private var sessionDir: File? = null
    /** The session as last saved or opened. */
    private val savedDoc = MutableStateFlow<SessionDoc?>(null)

    /** Whether there are changes to save. */
    val modified: StateFlow<Boolean> = combine(_tracks, _solo, _loop, _liveMuted, savedDoc) { t, solo, loop, live, saved ->
        if (saved == null) t.isNotEmpty() else docOf(t, solo, loop, live) != saved
    }.stateIn(scope, SharingStarted.Eagerly, false)

    private val _export = MutableStateFlow<ExportProgress?>(null)
    val export: StateFlow<ExportProgress?> = _export.asStateFlow()
    private var exportJob: Job? = null

    /** Engine and track list changes, one at a time. */
    private val loadMutex = Mutex()
    /** Slots of removed tracks not yet freed in the engine. */
    private val removing = mutableSetOf<Int>()
    /** Names of takes recorded, not yet listed. */
    private val addingTakes = mutableSetOf<String>()

    /** Engine stops so far: a load failing across one was interrupted, its file not missing. */
    @Volatile private var engineStops = 0

    /** Files decoded for tracks, kept while the app is not running. */
    private val workDir = LastState.playbackWorkDir(app)
    /** The playback as it was put back: saved only once it is. */
    @Volatile private var restored = false

    init {
        // Start empty: the engine outlives this (a new screen in the same
        // process). The tracks come back by [restoreLast]; files decoded for
        // others earlier are no one's now.
        scope.launch(Dispatchers.IO) {
            loadMutex.withLock {
                PlaybackEngine.pause()
                PlaybackEngine.setLiveMuted(false)
                for (slot in 0 until PlaybackEngine.MAX_TRACKS) PlaybackEngine.removeTrack(slot)
                File(app.cacheDir, LEGACY_CACHE_DIR).deleteRecursively()
                val kept = runCatching { SessionStore.readLast(LastState.playbackFile(app)) }.getOrNull()
                    ?.doc?.tracks?.mapNotNull { it.sourcePath }?.toSet().orEmpty()
                workDir.listFiles()?.filter { it.absolutePath !in kept }?.forEach { it.delete() }
            }
        }
        scope.launch {
            while (isActive) {
                if (_tracks.value.isNotEmpty() && engineRunning()) refreshTransport()
                delay(POLL_MS)
            }
        }
        // Saved as it changes, so a crash loses little
        scope.launch {
            combine(_tracks, _solo, _loop, _liveMuted, _sessionName) { t, solo, loop, live, name ->
                listOf(docOf(t, solo, loop, live), name)
            }.drop(1).debounce(SAVE_DELAY_MS).collect { saveLast() }
        }
    }

    // --- Tracks ---

    fun track(slot: Int): SessionTrack? = _tracks.value.firstOrNull { it.slot == slot }

    /** The track going through the rack, if any. */
    fun rackTrack(): SessionTrack? = _tracks.value.firstOrNull { it.tone == TrackTone.RACK }

    /** Adds a file from the device: decoded to a WAV the session owns. */
    fun addFile(uri: Uri, name: String, kind: TrackKind) {
        if (restoringNow() || !checkCanAdd()) return
        scope.launch {
            _busy.value = "Loading $name…"
            val out = File(workDir.apply { mkdirs() }, "track_${System.nanoTime()}.wav")
            try {
                withContext(Dispatchers.IO) { AudioDecoder.decodeToWav(app, uri, out) }
                val tone = if (kind == TrackKind.DI && rackTrack() == null) TrackTone.RACK else TrackTone.DRY
                val added = addTrack(
                    SessionTrack(
                        slot = -1, name = name, kind = kind,
                        sourcePath = out.absolutePath, recordedPath = null, ownsSource = true,
                        volume = if (kind == TrackKind.BACKING) DEFAULT_BACKING_VOLUME else 1f,
                        tone = tone,
                    )
                )
                if (added == null) out.delete() else message("Added $name")
            } catch (e: Exception) {
                out.delete()
                message("Can't play $name: ${e.message ?: "unsupported format"}")
            } finally {
                _busy.value = null
            }
        }
    }

    /** Adds one of the app's recordings, with its DI and its recorded tone. */
    fun addRecording(entry: RecordingEntry, tone: TrackTone = TrackTone.RECORDED) {
        if (restoringNow() || !checkCanAdd()) return
        scope.launch {
            _busy.value = "Loading ${entry.displayName}…"
            try {
                val added = addTrack(
                    SessionTrack(
                        slot = -1, name = RecordingManager.shortName(entry.timestamp), kind = TrackKind.TAKE,
                        sourcePath = entry.rawFile.absolutePath,
                        recordedPath = entry.processedFile.absolutePath, ownsSource = false,
                        volume = 1f, tone = tone, recordingTimestamp = entry.timestamp,
                    )
                )
                if (added != null) message("Added ${added.name}")
            } finally {
                _busy.value = null
            }
        }
    }

    /** Adds a recording by the path of one of its files (the Recordings screen). */
    fun addRecordingFile(path: String) {
        val file = File(path)
        val ts = file.name.removePrefix("Raw_").removePrefix("Processed_").removeSuffix(".wav")
        val entry = RecordingManager.listRecordings(app).firstOrNull { it.timestamp == ts }
        if (entry == null) {
            message("Recording not found")
            return
        }
        // A raw take is played through the rack; a processed one as recorded
        addRecording(entry, if (file.name.startsWith("Raw_")) TrackTone.RACK else TrackTone.RECORDED)
    }

    fun setTone(slot: Int, tone: TrackTone) {
        val t = track(slot) ?: return
        if (tone !in t.tones || tone == t.tone) return
        if (tone == TrackTone.RACK) {
            rackTrack()?.takeIf { it.slot != slot }?.let { other ->
                val fallback = if (other.hasRecorded) TrackTone.RECORDED else TrackTone.DRY
                update(other.slot) { it.copy(tone = fallback) }
                pushTone(other.slot)
                message("${other.name} switched to ${fallback.label}")
            }
            _take.value?.let { take ->
                // Option 2: a Rack track plays Dry while the live guitar records
                if (!take.liveMuted) _take.value = take.copy(dryWhileRecording = take.dryWhileRecording + slot)
            }
        }
        update(slot) { it.copy(tone = tone) }
        pushTone(slot)
    }

    fun setVolume(slot: Int, volume: Float) {
        update(slot) { it.copy(volume = volume.coerceIn(0f, 1f)) }
        pushGains()
    }

    fun setPan(slot: Int, pan: Float) {
        update(slot) { it.copy(pan = pan.coerceIn(-1f, 1f)) }
        PlaybackEngine.setPan(slot, pan.coerceIn(-1f, 1f))
    }

    fun toggleMute(slot: Int) {
        update(slot) { it.copy(muted = !it.muted) }
        pushGains()
    }

    fun toggleSolo(slot: Int) {
        _solo.value = if (_solo.value == slot) null else slot
        pushGains()
    }

    fun setOffset(slot: Int, offsetSec: Double) {
        update(slot) { it.copy(offsetSec = offsetSec) }
        PlaybackEngine.setOffset(slot, offsetSec)
        afterLengthChange()
    }

    fun nudge(slot: Int, deltaSec: Double) {
        track(slot)?.let { setOffset(slot, it.offsetSec + deltaSec) }
    }

    fun moveToPlayhead(slot: Int) = setOffset(slot, _transport.value.positionSec)

    fun rename(slot: Int, name: String) {
        if (name.isNotBlank()) update(slot) { it.copy(name = name.trim()) }
    }

    fun remove(slot: Int) {
        if (restoringNow()) return
        val t = track(slot) ?: return
        _tracks.value = _tracks.value.filterNot { it.slot == slot }
        if (_solo.value == slot) {
            _solo.value = null
            pushGains()
        }
        // Not reused until the engine has let it go
        removing += slot
        scope.launch {
            loadMutex.withLock {
                // A session opened meanwhile may have put a track of its own there
                val reused = track(slot) != null
                withContext(Dispatchers.IO) {
                    if (!reused) PlaybackEngine.removeTrack(slot)  // waits for the fade out
                    if (t.ownsSource) File(t.sourcePath).delete()
                }
            }
            removing -= slot
            afterLengthChange()
        }
    }

    /** Removes every track and starts a new, unsaved session. */
    fun removeAll() {
        if (restoringNow()) return
        if (_take.value != null) {
            message("Stop recording first")
            return
        }
        scope.launch {
            loadMutex.withLock { clearTracksNow() }
            _loop.value = LoopState()
            _sessionName.value = null
            sessionDir = null
            savedDoc.value = null
            afterLengthChange()
        }
    }

    // --- Saved sessions ---

    /** Saves the session under [name], replacing one saved so before. */
    fun saveSession(name: String) {
        val title = name.trim()
        if (title.isEmpty() || restoringNow()) return
        if (_take.value != null) {
            message("Stop recording first")
            return
        }
        scope.launch {
            _busy.value = "Saving $title…"
            try {
                loadMutex.withLock {
                    val dir = SessionStore.folderFor(app, title)
                    val tracks = _tracks.value
                    val saved = withContext(Dispatchers.IO) { writeSession(dir, title, tracks) }
                    // The tracks' files are the session's now; keep changes made meanwhile
                    val paths = saved.associate { it.slot to it.sourcePath }
                    _tracks.value = _tracks.value.map { t ->
                        paths[t.slot]?.let { t.copy(sourcePath = it, ownsSource = false) } ?: t
                    }
                    _sessionName.value = title
                    sessionDir = dir
                    savedDoc.value = docOf(saved, _solo.value, _loop.value, _liveMuted.value)
                }
                message("Saved $title")
            } catch (e: Exception) {
                Log.e(TAG, "Saving $title failed", e)
                message("Can't save $title: ${e.message}")
            } finally {
                _busy.value = null
            }
        }
    }

    /**
     * Writes a session to [dir]: files from the device go in the folder
     * (moved when decoded for it, else copied), the rest of it is removed.
     * Returns the tracks with their files there.
     */
    private fun writeSession(dir: File, name: String, tracks: List<SessionTrack>): List<SessionTrack> {
        dir.mkdirs()
        val dirPath = dir.canonicalPath
        fun inDir(path: String) = File(path).parentFile?.canonicalPath == dirPath
        val keep = tracks.filter { it.recordingTimestamp == null && inDir(it.sourcePath) }
            .map { File(it.sourcePath).name }.toMutableSet()
        val saved = tracks.map { t ->
            if (t.recordingTimestamp != null || inDir(t.sourcePath)) return@map t
            val src = File(t.sourcePath)
            val target = SessionStore.audioFileFor(dir, t.name, keep)
            if (t.ownsSource) {
                if (!src.renameTo(target)) {
                    src.copyTo(target, overwrite = true)
                    src.delete()
                }
            } else {
                src.copyTo(target, overwrite = true)
            }
            keep += target.name
            t.copy(sourcePath = target.absolutePath, ownsSource = false)
        }
        SessionStore.write(dir, name, docOf(saved, _solo.value, _loop.value, _liveMuted.value),
            _transport.value.positionSec, _view.value)
        dir.listFiles()?.filter { it.name != SessionStore.SESSION_FILE && it.name !in keep }?.forEach { it.delete() }
        return saved
    }

    /** Replaces the tracks with a saved session's. */
    fun openSession(session: SavedSession) {
        if (restoringNow()) return
        if (!engineRunning()) {
            message("Start the engine to open a session")
            return
        }
        if (_take.value != null) {
            message("Stop recording first")
            return
        }
        scope.launch {
            _busy.value = "Opening ${session.name}…"
            try {
                val file = withContext(Dispatchers.IO) { SessionStore.read(session.dir) }
                val missing: List<String>
                loadMutex.withLock {
                    clearTracksNow()
                    val result = loadDocNow(file.doc, emptySet(), file.positionSec)
                    if (result == null) {
                        // The engine stopped: none of it opened, the session stays as saved
                        _loop.value = LoopState()
                        _sessionName.value = null
                        sessionDir = null
                        savedDoc.value = null
                        afterLengthChange()
                        message("Opening ${file.name} was interrupted: the engine stopped")
                        return@launch
                    }
                    missing = result
                    file.view?.let(::setView)
                    _sessionName.value = file.name
                    sessionDir = session.dir
                    // Missing tracks make it differ from what was saved
                    savedDoc.value = if (missing.isEmpty()) currentDoc() else file.doc
                }
                message(
                    if (missing.isEmpty()) "Opened ${file.name}"
                    else "Opened ${file.name}, missing: ${missing.joinToString()}"
                )
            } catch (e: Exception) {
                Log.e(TAG, "Opening ${session.name} failed", e)
                message("Can't open ${session.name}: ${e.message}")
            } finally {
                _busy.value = null
            }
        }
    }

    /** Deletes a saved session. Open, its tracks stay, unsaved. */
    suspend fun deleteSession(session: SavedSession) {
        if (restoringNow()) return
        // Done whole, even if the caller goes away meanwhile
        scope.launch { deleteSessionNow(session) }.join()
    }

    private suspend fun deleteSessionNow(session: SavedSession) {
        loadMutex.withLock {
            val dirPath = session.dir.canonicalPath
            val tracks = _tracks.value
            val kept = withContext(Dispatchers.IO) {
                // Tracks playing the session's files get them back as their own
                workDir.mkdirs()
                val moved = tracks.mapNotNull { t ->
                    val src = File(t.sourcePath)
                    if (t.recordingTimestamp != null || src.parentFile?.canonicalPath != dirPath) return@mapNotNull null
                    val target = File(workDir, "track_${System.nanoTime()}.wav")
                    if (!src.renameTo(target)) src.copyTo(target, overwrite = true)
                    t.slot to target.absolutePath
                }.toMap()
                session.dir.deleteRecursively()
                moved
            }
            _tracks.value = _tracks.value.map { t -> kept[t.slot]?.let { t.copy(sourcePath = it, ownsSource = true) } ?: t }
            if (sessionDir?.canonicalPath == dirPath) {
                _sessionName.value = null
                sessionDir = null
                savedDoc.value = null
            }
        }
        message("Deleted ${session.name}")
    }

    // --- Exporting the mix ---

    /**
     * Whether exporting records the mix live: a track playing through the
     * rack only sounds live, so the range is played through once.
     */
    fun exportIsLive(): Boolean = _tracks.value.any { it.tone == TrackTone.RACK && effectiveGain(it) > 0f }

    /** The range exported: the loop's, or the whole session. */
    fun exportRange(loopOnly: Boolean): Pair<Double, Double> {
        val l = _loop.value
        val length = PlaybackEngine.lengthSec()
        return if (loopOnly && l.hasRange) l.startSec to minOf(l.endSec, length) else 0.0 to length
    }

    /** Exports the mix as heard, live guitar aside, to [uri]. */
    fun exportMix(uri: Uri, format: ExportFormat, loopOnly: Boolean) {
        if (exportJob?.isActive == true) return
        if (_take.value != null || RecordingManager.isRecording()) {
            message("Stop recording first")
            return
        }
        if (!engineRunning() || PlaybackEngine.sampleRate() <= 0f) {
            message("Start the engine to export")
            return
        }
        val (start, end) = exportRange(loopOnly)
        if (end - start < MIN_LOOP_SEC) {
            message("Nothing to export")
            return
        }
        val live = exportIsLive()
        // Effects ring out past the end of the session, not of a loop
        val tail = live && !(loopOnly && _loop.value.hasRange)
        exportJob = scope.launch {
            _export.value = ExportProgress(if (live) "Getting ready…" else "Rendering…", 0f)
            try {
                if (live) exportLive(uri, format, start, end, tail) else exportOffline(uri, format, start, end)
                message("Exported ${documentName(uri) ?: "the mix"}", "Share") { share(uri, format.mime) }
            } catch (e: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) { deleteDocument(uri) }
                message("Export cancelled")
            } catch (e: Exception) {
                Log.e(TAG, "Export failed", e)
                withContext(NonCancellable + Dispatchers.IO) { deleteDocument(uri) }
                message("Can't export: ${e.message}")
            } finally {
                _export.value = null
            }
        }
    }

    fun cancelExport() {
        exportJob?.cancel()
    }

    private suspend fun exportOffline(uri: Uri, format: ExportFormat, start: Double, end: Double) =
        withContext(Dispatchers.IO) {
            val rate = PlaybackEngine.sampleRate().roundToInt()
            val first = (start * rate).roundToLong()
            val total = ((end - start) * rate).roundToLong()
            openDocument(uri).use { out ->
                format.writer(out, rate, total).use { writer ->
                    val mix = FloatArray(CHUNK_FRAMES * 2)
                    val pcm = ShortArray(CHUNK_FRAMES * 2)
                    val converter = Pcm16Converter()
                    var done = 0L
                    while (done < total) {
                        ensureActive()
                        val n = minOf(CHUNK_FRAMES.toLong(), total - done).toInt()
                        PlaybackEngine.renderMix(first + done, mix, n)
                        converter.convert(mix, n, pcm)
                        writer.write(pcm, n)
                        done += n
                        _export.value = ExportProgress("Rendering…", done.toFloat() / total)
                    }
                    writer.finish()
                }
            }
        }

    /**
     * Plays the range through with the live guitar muted, recording the
     * engine's output, then writes it out. With [tail], the rack's effects
     * ring out after the end, the silence after them cut.
     */
    private suspend fun exportLive(uri: Uri, format: ExportFormat, start: Double, end: Double, tail: Boolean) {
        val rate = PlaybackEngine.sampleRate().roundToInt()
        val dir = File(app.cacheDir, EXPORT_DIR).apply { mkdirs() }
        val rackFile = File(dir, "rack.wav")
        val mixFile = File(dir, "mix.wav")
        val position = _transport.value.positionSec
        val length = end - start
        try {
            var recording = false
            val takeStart = try {
                PlaybackEngine.pause()
                PlaybackEngine.setLoop(false, 0.0, 0.0)
                PlaybackEngine.setLiveMuted(true)
                PlaybackEngine.seek(start)
                delay(FADE_WAIT_MS)
                if (!PlaybackEngine.startMixRecording(rackFile.absolutePath, mixFile.absolutePath)) {
                    throw IOException("can't record the mix")
                }
                recording = true
                PlaybackEngine.play()
                var last = -1.0
                var still = 0
                while (true) {
                    delay(POLL_MS)
                    if (!engineRunning()) throw IOException("the engine stopped")
                    val pos = PlaybackEngine.positionSec()
                    _export.value = ExportProgress(
                        "Recording the mix live · ${clock(pos - start)} / ${clock(length)}",
                        ((pos - start) / length).toFloat().coerceIn(0f, 1f) * LIVE_SHARE,
                    )
                    if (pos >= end) break
                    if (!PlaybackEngine.isPlaying()) {
                        if (pos < end - 0.25) throw IOException("playback stopped")
                        break
                    }
                    still = if (pos == last) still + 1 else 0
                    last = pos
                    if (still > 40) throw IOException("playback stalled")
                }
                PlaybackEngine.pause()
                if (tail) {
                    _export.value = ExportProgress("Letting the effects ring out…", LIVE_SHARE)
                    delay(TAIL_MS)
                } else {
                    delay(FADE_WAIT_MS)
                }
                withContext(Dispatchers.IO) { RecordingManager.stopRecording() }
                recording = false
                PlaybackEngine.takeStartSec().also { if (it.isNaN()) throw IOException("the mix wasn't recorded") }
            } finally {
                withContext(NonCancellable) {
                    if (recording) withContext(Dispatchers.IO) { RecordingManager.stopRecording() }
                    PlaybackEngine.pause()
                    PlaybackEngine.setLiveMuted(_liveMuted.value)
                    applyLoop()
                    PlaybackEngine.seek(position)
                    refreshTransport()
                }
            }
            _export.value = ExportProgress("Writing…", LIVE_SHARE)
            withContext(Dispatchers.IO) {
                // The recording starts where the transport was when it began
                val skip = ((start - takeStart) * rate).roundToLong()
                writeRecordedMix(mixFile, uri, format, rate, skip, (length * rate).roundToLong(),
                    if (tail) TAIL_MS * rate / 1000 else 0L)
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                rackFile.delete()
                mixFile.delete()
            }
        }
    }

    /**
     * Writes [frames] of the recorded mix from [skip], then up to
     * [tailFrames] more, as far as they are not silent, faded out at the end.
     */
    private suspend fun writeRecordedMix(
        file: File, uri: Uri, format: ExportFormat, rate: Int, skip: Long, frames: Long, tailFrames: Long,
    ) = coroutineScope {
        WavPcmReader(file).use { reader ->
            var total = frames
            if (tailFrames > 0) {
                val tailBuf = ShortArray(tailFrames.toInt() * 2)
                reader.read(skip + frames, tailFrames.toInt(), tailBuf)
                val loudSample = tailBuf.indices.lastOrNull { abs(tailBuf[it].toInt()) > SILENCE }
                // Up to the last sound, and 20 ms on
                if (loudSample != null) total += minOf(tailFrames, loudSample / 2 + 1L + rate / 50)
            }
            val fade = minOf(total, rate / 100L)
            openDocument(uri).use { out ->
                format.writer(out, rate, total).use { writer ->
                    val pcm = ShortArray(CHUNK_FRAMES * 2)
                    var done = 0L
                    while (done < total) {
                        ensureActive()
                        val n = minOf(CHUNK_FRAMES.toLong(), total - done).toInt()
                        reader.read(skip + done, n, pcm)
                        // Fade out the last 10 ms, so the cut is not heard
                        for (i in 0 until n) {
                            val left = total - (done + i)
                            if (left <= fade) {
                                val g = (left - 1).toFloat() / fade
                                pcm[2 * i] = (pcm[2 * i] * g).toInt().toShort()
                                pcm[2 * i + 1] = (pcm[2 * i + 1] * g).toInt().toShort()
                            }
                        }
                        writer.write(pcm, n)
                        done += n
                        _export.value = ExportProgress("Writing…", LIVE_SHARE + (1 - LIVE_SHARE) * done / total)
                    }
                    writer.finish()
                }
            }
        }
    }

    private fun openDocument(uri: Uri): OutputStream =
        BufferedOutputStream(app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("can't write the file"))

    private fun deleteDocument(uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(app.contentResolver, uri) }
    }

    private fun documentName(uri: Uri): String? = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    private fun share(uri: Uri, mime: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            app.startActivity(
                Intent.createChooser(send, null)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }.onFailure { message("Can't share: ${it.message}") }
    }

    private fun clock(sec: Double): String {
        val s = sec.coerceAtLeast(0.0).toInt()
        return "%d:%02d".format(s / 60, s % 60)
    }

    /** Saved sessions, latest first. */
    suspend fun savedSessions(): List<SavedSession> = withContext(Dispatchers.IO) { SessionStore.list(app) }

    private fun trackFromDoc(d: SessionTrackDoc, slot: Int): SessionTrack? {
        val base = SessionTrack(
            slot = slot, name = d.name, kind = d.kind, sourcePath = "", recordedPath = null, ownsSource = false,
            offsetSec = d.offsetSec, volume = d.volume, pan = d.pan, muted = d.muted, tone = d.tone,
        )
        return if (d.recording != null) {
            val files = RecordingManager.filesFor(app, d.recording) ?: return null
            base.copy(
                sourcePath = files.raw.absolutePath,
                recordedPath = files.processed.takeIf { it.exists() }?.absolutePath,
                recordingTimestamp = d.recording,
            )
        } else {
            val path = d.sourcePath?.takeIf { File(it).exists() } ?: return null
            base.copy(sourcePath = path)
        }
    }

    /**
     * Loads a doc's tracks, with its solo, loop and live mute, and seeks to
     * [positionSec]; tracks playing a file of [owned] own it. Returns the
     * names of tracks whose files are gone, or null if the engine stopped
     * meanwhile: then what loaded is taken out again and nothing changes.
     * Under [loadMutex], the engine empty.
     */
    private suspend fun loadDocNow(doc: SessionDoc, owned: Set<String>, positionSec: Double): List<String>? {
        val stops = engineStops
        val missing = mutableListOf<String>()
        val loaded = mutableListOf<SessionTrack>()
        var solo: Int? = null
        doc.tracks.forEachIndexed { i, d ->
            val t = trackFromDoc(d, slot = loaded.size)
                ?.let { it.copy(ownsSource = it.recordingTimestamp == null && it.sourcePath in owned) }
            val track = t?.let { loadIntoEngine(it) }
            if (track == null && t != null && (!engineRunning() || engineStops != stops)) {
                // Its file is there: not missing, the engine stopped
                withContext(Dispatchers.IO) { loaded.forEach { PlaybackEngine.removeTrack(it.slot) } }
                return null
            }
            if (track == null) {
                missing += d.name
            } else {
                if (doc.solo == i) solo = track.slot
                loaded += track
            }
        }
        _tracks.value = loaded
        _solo.value = solo
        _loop.value = doc.loop
        _liveMuted.value = doc.liveMuted
        PlaybackEngine.setLiveMuted(doc.liveMuted)
        pushGains()
        afterLengthChange()
        seek(positionSec.coerceIn(0.0, PlaybackEngine.lengthSec()))
        return missing
    }

    // --- The playback as it was ---

    /**
     * Puts back the playback as the app was last left: once per screen, the
     * engine running. Stopped, where it was. False if the engine isn't
     * running, to be tried again when it is.
     */
    suspend fun restoreLast(): Boolean {
        // Until then nothing is saved over what there is to restore
        if (restored) return true
        if (!engineRunning()) return false
        // Cancelled (the screen closed) or the engine stopped, it isn't restored:
        // nothing is saved over it
        var cancelled = false
        var interrupted = false
        try {
            val last = withContext(Dispatchers.IO) {
                runCatching { SessionStore.readLast(LastState.playbackFile(app)) }
                    .onFailure { Log.e(TAG, "Reading the last playback failed", it) }.getOrNull()
            }
            if (last == null || last.doc.tracks.isEmpty()) return true
            _busy.value = "Restoring playback…"
            val missing: List<String>
            loadMutex.withLock {
                if (_tracks.value.isNotEmpty()) return true
                // Again if the engine is back already; else when it starts
                var result = loadDocNow(last.doc, last.owned, last.positionSec)
                var tries = 1
                while (result == null && engineRunning() && tries++ < LOAD_TRIES) {
                    result = loadDocNow(last.doc, last.owned, last.positionSec)
                }
                if (result == null) {
                    interrupted = true
                    return false
                }
                missing = result
                val dir = last.sessionDir?.let(::File)
                val saved = dir?.let { withContext(Dispatchers.IO) { runCatching { SessionStore.read(it) }.getOrNull() } }
                if (saved != null) {
                    _sessionName.value = last.sessionName ?: saved.name
                    sessionDir = dir
                    savedDoc.value = saved.doc
                }
            }
            if (missing.isNotEmpty()) message("Restored playback, missing: ${missing.joinToString()}")
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Restoring playback failed", e)
        } finally {
            _busy.value = null
            if (!cancelled && !interrupted) restored = true
        }
        return true
    }

    /** Saves the playback as it is, to restore on the next start. */
    fun saveLast() {
        if (!restored) return
        val last = LastPlayback(
            doc = currentDoc(),
            owned = _tracks.value.filter { it.ownsSource }.map { it.sourcePath }.toSet(),
            positionSec = _transport.value.positionSec,
            sessionName = _sessionName.value,
            sessionDir = sessionDir?.absolutePath,
        )
        LastState.scope.launch {
            LastState.writeLock.withLock {
                runCatching { SessionStore.writeLast(LastState.playbackFile(app), last) }
                    .onFailure { Log.e(TAG, "Saving the playback failed", it) }
            }
        }
    }

    /** Takes every track out of the engine; under [loadMutex]. */
    private suspend fun clearTracksNow() {
        PlaybackEngine.pause()
        val old = _tracks.value
        _tracks.value = emptyList()
        _solo.value = null
        withContext(Dispatchers.IO) {
            old.forEach {
                PlaybackEngine.removeTrack(it.slot)
                if (it.ownsSource) File(it.sourcePath).delete()
            }
        }
    }

    private fun currentDoc(): SessionDoc = docOf(_tracks.value, _solo.value, _loop.value, _liveMuted.value)

    private fun docOf(tracks: List<SessionTrack>, solo: Int?, loop: LoopState, liveMuted: Boolean) = SessionDoc(
        tracks = tracks.map {
            SessionTrackDoc(
                name = it.name, kind = it.kind,
                sourcePath = if (it.recordingTimestamp == null) it.sourcePath else null,
                recording = it.recordingTimestamp,
                tone = it.tone, volume = it.volume, pan = it.pan, muted = it.muted, offsetSec = it.offsetSec,
            )
        },
        solo = tracks.indexOfFirst { it.slot == solo }.takeIf { it >= 0 },
        loop = loop,
        liveMuted = liveMuted,
    )

    // --- Transport ---

    fun togglePlay() = if (_transport.value.playing) pause() else play()

    fun play() {
        if (!engineRunning()) {
            message("Start the engine to play")
            return
        }
        PlaybackEngine.play()
        refreshTransport()
    }

    fun pause() {
        PlaybackEngine.pause()
        refreshTransport()
    }

    fun seek(positionSec: Double) {
        PlaybackEngine.seek(positionSec.coerceAtLeast(0.0))
        refreshTransport()
    }

    /** Back to the loop's start, or the start when already there. */
    fun toStart() {
        val start = playedLoopRange()?.first?.takeIf { _loop.value.enabled }
        val atLoopStart = start != null && _transport.value.positionSec <= start + 0.1
        seek(if (start != null && !atLoopStart) start else 0.0)
    }

    fun toggleLoop() {
        _loop.value = _loop.value.copy(enabled = !_loop.value.enabled)
        applyLoop()
    }

    /** Sets the loop range; looping turns on unless [turnOn] is false (a resize). */
    fun setLoopRange(startSec: Double, endSec: Double, turnOn: Boolean = true) {
        val a = minOf(startSec, endSec).coerceAtLeast(0.0)
        val b = maxOf(startSec, endSec)
        if (b - a < MIN_LOOP_SEC) return
        _loop.value = LoopState(enabled = turnOn || _loop.value.enabled, startSec = a, endSec = b)
        applyLoop()
    }

    fun clearLoopRange() {
        _loop.value = _loop.value.copy(startSec = 0.0, endSec = 0.0)
        applyLoop()
    }

    fun toggleLiveMute() {
        _liveMuted.value = !_liveMuted.value
        PlaybackEngine.setLiveMuted(_liveMuted.value)
    }

    /** Shows a message where playback is shown. */
    fun notice(text: String) = message(text)

    fun setView(view: PlaybackView) {
        _view.value = view
        prefs.edit().putString(KEY_VIEW, view.name).apply()
    }

    // --- Recording takes ---

    /** The name the next take gets. */
    fun nextTakeName(): String {
        val names = _tracks.value.map { it.name } + addingTakes + listOfNotNull(_take.value?.name)
        val n = names.mapNotNull { TAKE_NAME.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }.maxOrNull() ?: 0
        return "Take ${n + 1}"
    }

    /**
     * A take is about to record: with the live guitar playing, a track
     * going through the rack plays Dry meanwhile (else it would be in the
     * take), switched before the recorder starts. Returns those tracks.
     */
    fun beforeTake(): Set<Int> {
        if (_liveMuted.value) return emptySet()
        val dry = _tracks.value.filter { it.tone == TrackTone.RACK }.map { it.slot }.toSet()
        dry.forEach { PlaybackEngine.setTone(it, TrackTone.DRY.native) }
        return dry
    }

    /**
     * A recording started, or failed to ([files] null), with the tracks
     * [beforeTake] switched to Dry. As a take, it becomes a track when it
     * stops, and the transport starts if it was stopped.
     */
    fun onRecordingStarted(files: RecordingManager.Files?, asTake: Boolean, dry: Set<Int> = emptySet()) {
        if (files == null || !asTake) {
            restoreTones(dry)
            return
        }
        _take.value = TakeInProgress(nextTakeName(), files, _liveMuted.value, dry)
        if (_tracks.value.isNotEmpty() && !PlaybackEngine.isPlaying()) play()
    }

    private fun restoreTones(slots: Set<Int>) {
        slots.forEach { slot -> track(slot)?.let { PlaybackEngine.setTone(slot, it.tone.native) } }
    }

    /** The recording stopped and its files are complete. */
    fun onRecordingStopped(durationSec: Double) {
        val take = _take.value ?: return
        _take.value = null
        restoreTones(take.dryWhileRecording)
        if (durationSec < MIN_TAKE_SEC) return

        // Placed where it was played: the guitar reached the rack a round
        // trip after the transport played what it was played over. Reamped
        // takes (live guitar muted) need no correction.
        val start = PlaybackEngine.takeStartSec()
        val latencySec = if (take.liveMuted) 0.0 else PlaybackEngine.roundTripLatencyMs() / 1000.0
        val offset = if (!start.isNaN()) start - latencySec else 0.0
        Log.i(TAG, "${take.name}: starts at %.3f s (transport %.3f s, latency %.1f ms)"
            .format(offset, start, latencySec * 1000))
        // Its name is taken until it is listed
        addingTakes += take.name
        scope.launch {
            val added = try {
                addTrack(
                    SessionTrack(
                        slot = -1, name = take.name, kind = TrackKind.TAKE,
                        sourcePath = take.files.raw.absolutePath,
                        recordedPath = take.files.processed.absolutePath, ownsSource = false,
                        offsetSec = offset, volume = 1f, tone = TrackTone.RECORDED,
                        recordingTimestamp = take.files.timestamp,
                    )
                )
            } finally {
                addingTakes -= take.name
            }
            if (added == null) {
                message("${take.name} is in Recordings")
                return@launch
            }
            message("${take.name} added to Recordings", "Undo") {
                remove(added.slot)
                RecordingManager.deleteRecording(app, take.files.timestamp)
            }
        }
    }

    /** The engine (re)started: tracks loaded at another rate are loaded again. */
    fun onEngineStarted() {
        PlaybackEngine.setLiveMuted(_liveMuted.value)
        scope.launch {
            // Checked once a track loading meanwhile is in: it may be at the old rate
            loadMutex.withLock {
                if (_tracks.value.all { it.loadedRate == PlaybackEngine.sampleRate() }) return@withLock
                _busy.value = "Reloading tracks…"
                try {
                    reloadNow()
                } finally {
                    _busy.value = null
                }
            }
        }
    }

    /** The engine stopped, and the transport with it: it doesn't go on by itself. */
    fun onEngineStopped() {
        engineStops++
        PlaybackEngine.pause()
        if (_transport.value.playing) _transport.value = _transport.value.copy(playing = false)
    }

    /**
     * Loads the tracks at another rate again, one by one, keeping changes
     * made to them meanwhile; tracks removed meanwhile stay removed, and
     * those that can't be loaded are taken out. Under [loadMutex].
     */
    private suspend fun reloadNow() {
        val failed = mutableListOf<String>()
        for (slot in _tracks.value.map { it.slot }) {
            val t = track(slot)?.takeIf { it.loadedRate != PlaybackEngine.sampleRate() } ?: continue
            val loaded = loadIntoEngine(t)
            if (loaded == null) {
                // Stopped meanwhile: the rest load again when it starts
                if (!engineRunning()) return
                // Else its old audio would play on, unlisted, at the old rate
                failed += t.name
                _tracks.value = _tracks.value.filterNot { it.slot == slot }
                if (_solo.value == slot) _solo.value = null
                withContext(Dispatchers.IO) {
                    PlaybackEngine.removeTrack(slot)
                    if (t.ownsSource) File(t.sourcePath).delete()
                }
                continue
            }
            update(slot) {
                it.copy(
                    recordedPath = loaded.recordedPath,
                    tone = if (loaded.recordedPath == null && it.tone == TrackTone.RECORDED) TrackTone.DRY else it.tone,
                    durationSec = loaded.durationSec,
                    peaks = loaded.peaks,
                    recordedPeaks = loaded.recordedPeaks,
                    loadedRate = loaded.loadedRate,
                )
            }
            // Changes made while it loaded went to the audio it replaced
            track(slot)?.let {
                PlaybackEngine.setTone(slot, engineTone(it).native)
                PlaybackEngine.setGain(slot, effectiveGain(it))
                PlaybackEngine.setPan(slot, it.pan)
                PlaybackEngine.setOffset(slot, it.offsetSec)
            }
        }
        pushGains()
        afterLengthChange()
        if (failed.isNotEmpty()) message("Can't load ${failed.joinToString()} again, removed")
    }

    // --- Internals ---

    private fun engineRunning() = NativeEngine.getInstance().isEngineRunning()

    /** Whether the restore runs, told if so: the tracks can't change until it's done. */
    fun restoringNow(): Boolean {
        if (restoring.value) message(RESTORING_NOTICE)
        return restoring.value
    }

    private fun checkCanAdd(): Boolean {
        if (!engineRunning()) {
            message("Start the engine to add tracks")
            return false
        }
        if (_tracks.value.size >= PlaybackEngine.MAX_TRACKS) {
            message("Up to ${PlaybackEngine.MAX_TRACKS} tracks")
            return false
        }
        return true
    }

    /** Loads a track into a free slot and lists it; null if it failed. */
    private suspend fun addTrack(track: SessionTrack): SessionTrack? = loadMutex.withLock {
        val used = _tracks.value.map { it.slot }.toSet() + removing
        val slot = (0 until PlaybackEngine.MAX_TRACKS).firstOrNull { it !in used }
        if (slot == null) {
            message("Up to ${PlaybackEngine.MAX_TRACKS} tracks")
            return@withLock null
        }
        // Only one track goes through the rack
        val tone = if (track.tone == TrackTone.RACK && rackTrack() != null) {
            if (track.hasRecorded) TrackTone.RECORDED else TrackTone.DRY
        } else track.tone
        val loaded = loadIntoEngine(track.copy(slot = slot, tone = tone))
        if (loaded == null) {
            message("Can't load ${track.name}")
            return@withLock null
        }
        _tracks.value = _tracks.value + loaded
        pushGains()
        afterLengthChange()
        loaded
    }

    private suspend fun loadIntoEngine(t: SessionTrack): SessionTrack? = withContext(Dispatchers.IO) {
        // The engine restarting at another rate meanwhile, it is loaded again
        // at that rate (the engine refuses it at the old one). Still behind,
        // its rate says so: it is reloaded with the others.
        var rate: Float
        var tries = 0
        do {
            val before = PlaybackEngine.sampleRate()
            rate = PlaybackEngine.loadTrack(
                t.slot, t.sourcePath, t.recordedPath, engineTone(t).native, effectiveGain(t), t.pan, t.offsetSec
            )
        } while (PlaybackEngine.sampleRate() != (if (rate > 0f) rate else before) && ++tries < LOAD_TRIES)
        if (rate <= 0f) return@withContext null
        val hasRecorded = t.recordedPath != null && PlaybackEngine.trackDurationSec(t.slot, true) > 0.0
        t.copy(
            recordedPath = if (hasRecorded) t.recordedPath else null,
            tone = if (!hasRecorded && t.tone == TrackTone.RECORDED) TrackTone.DRY else t.tone,
            durationSec = max(
                PlaybackEngine.trackDurationSec(t.slot, false),
                if (hasRecorded) PlaybackEngine.trackDurationSec(t.slot, true) else 0.0
            ),
            peaks = PlaybackEngine.trackPeaks(t.slot, false, PEAK_BUCKETS),
            recordedPeaks = if (hasRecorded) PlaybackEngine.trackPeaks(t.slot, true, PEAK_BUCKETS) else null,
            loadedRate = rate,
        )
    }

    private fun update(slot: Int, change: (SessionTrack) -> SessionTrack) {
        _tracks.value = _tracks.value.map { if (it.slot == slot) change(it) else it }
    }

    private fun engineTone(t: SessionTrack): TrackTone =
        if (_take.value?.dryWhileRecording?.contains(t.slot) == true) TrackTone.DRY else t.tone

    private fun pushTone(slot: Int) {
        track(slot)?.let { PlaybackEngine.setTone(slot, engineTone(it).native) }
    }

    private fun effectiveGain(t: SessionTrack): Float {
        val solo = _solo.value
        return if (t.muted || (solo != null && solo != t.slot)) 0f else volumeGain(t.volume)
    }

    private fun pushGains() {
        _tracks.value.forEach { PlaybackEngine.setGain(it.slot, effectiveGain(it)) }
    }

    private fun afterLengthChange() {
        applyLoop()
        if (_tracks.value.isEmpty()) {
            PlaybackEngine.pause()
            PlaybackEngine.seek(0.0)
        }
        refreshTransport()
    }

    /**
     * The loop range as played: what of it is within the session, which may
     * have got shorter (a loop past the end would never come round).
     */
    private fun playedLoopRange(): Pair<Double, Double>? {
        val l = _loop.value
        val end = minOf(l.endSec, PlaybackEngine.lengthSec())
        return if (l.hasRange && end - l.startSec >= MIN_LOOP_SEC) l.startSec to end else null
    }

    private fun applyLoop() {
        val range = playedLoopRange()
        when {
            !_loop.value.enabled -> PlaybackEngine.setLoop(false, 0.0, 0.0)
            range != null -> PlaybackEngine.setLoop(true, range.first, range.second)
            else -> PlaybackEngine.setLoop(true, 0.0, PlaybackEngine.lengthSec())
        }
    }

    private fun refreshTransport() {
        if (!engineRunning()) return
        val t = TransportState(PlaybackEngine.isPlaying(), PlaybackEngine.positionSec(), PlaybackEngine.lengthSec())
        if (t != _transport.value) _transport.value = t
    }

    private fun message(text: String, actionLabel: String? = null, action: (() -> Unit)? = null) {
        _messages.tryEmit(PlaybackMessage(text, actionLabel, action))
    }

    companion object {
        private const val TAG = "Playback"
        private const val KEY_VIEW = "view"
        /** Where earlier versions decoded tracks to. */
        private const val LEGACY_CACHE_DIR = "playback"
        private const val SAVE_DELAY_MS = 1000L
        const val RESTORING_NOTICE = "Wait until the rack and playback are restored"
        private const val EXPORT_DIR = "export"
        private const val CHUNK_FRAMES = 8192
        /** Share of the progress bar for playing the mix through live. */
        private const val LIVE_SHARE = 0.9f
        private const val TAIL_MS = 3000L
        private const val FADE_WAIT_MS = 60L
        /** 16-bit level under which the tail counts as silent: about -70 dB. */
        private const val SILENCE = 10
        private const val POLL_MS = 33L
        private const val PEAK_BUCKETS = 1500
        private const val LOAD_TRIES = 3
        const val MIN_LOOP_SEC = 0.1
        private const val MIN_TAKE_SEC = 0.2
        private val TAKE_NAME = Regex("Take (\\d+)")
    }
}

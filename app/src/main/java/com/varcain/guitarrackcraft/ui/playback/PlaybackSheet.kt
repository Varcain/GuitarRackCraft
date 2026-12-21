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

@file:OptIn(ExperimentalMaterial3Api::class)

package com.varcain.guitarrackcraft.ui.playback

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SaveAs
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.varcain.guitarrackcraft.engine.MetronomeSnapshot
import com.varcain.guitarrackcraft.engine.PlaybackEngine
import com.varcain.guitarrackcraft.engine.RecordingEntry
import com.varcain.guitarrackcraft.engine.RecordingManager
import com.varcain.guitarrackcraft.engine.hasPreset
import com.varcain.guitarrackcraft.engine.readPresetJson
import com.varcain.guitarrackcraft.playback.ExportFormat
import com.varcain.guitarrackcraft.playback.LoopState
import com.varcain.guitarrackcraft.playback.PlaybackController
import com.varcain.guitarrackcraft.playback.PlaybackView
import com.varcain.guitarrackcraft.playback.SavedSession
import com.varcain.guitarrackcraft.playback.SessionStore
import com.varcain.guitarrackcraft.playback.SessionTrack
import com.varcain.guitarrackcraft.playback.TakeInProgress
import com.varcain.guitarrackcraft.playback.TrackKind
import com.varcain.guitarrackcraft.playback.TrackTone
import com.varcain.guitarrackcraft.playback.TransportState
import com.varcain.guitarrackcraft.ui.rack.RackViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

// --- Shared look ---

internal fun kindColor(kind: TrackKind): Color = when (kind) {
    TrackKind.BACKING -> Color(0xFF64B5F6)
    TrackKind.DI -> Color(0xFFFFB74D)
    TrackKind.TAKE -> Color(0xFFCE93D8)
}

internal fun kindLabel(kind: TrackKind): String = when (kind) {
    TrackKind.BACKING -> "Backing track"
    TrackKind.DI -> "Guitar DI"
    TrackKind.TAKE -> "Take"
}

internal fun toneColor(tone: TrackTone): Color = when (tone) {
    TrackTone.DRY -> Color(0xFFB0BEC5)
    TrackTone.RECORDED -> Color(0xFFBB86FC)
    TrackTone.RACK -> Color(0xFF03DAC6)
}

internal val RecordRed = Color(0xFFE53935)

internal fun formatTime(sec: Double): String {
    val s = sec.coerceAtLeast(0.0).toInt()
    return "%d:%02d".format(s / 60, s % 60)
}

/** m:ss.s, for loop edges. */
internal fun formatTenths(sec: Double): String {
    // Rounded first, so 59.97 s is 1:00.0, not 0:60.0
    val tenths = (sec.coerceAtLeast(0.0) * 10).roundToLong()
    return "%d:%02d.%d".format(tenths / 600, tenths % 600 / 10, tenths % 10)
}

/** A track's start: to the millisecond, as it is nudged by 10 ms. */
internal fun formatOffset(sec: Double): String {
    val ms = (abs(sec) * 1000).roundToLong()
    return "%s%d:%02d.%03d".format(if (ms > 0 && sec < 0) "−" else "", ms / 60000, ms % 60000 / 1000, ms % 1000)
}

internal fun formatDb(volume: Float): String =
    if (volume <= 0.001f) "−∞ dB" else "%+.1f dB".format(40f * log10(volume))

internal fun panLabel(pan: Float): String = when {
    abs(pan) < 0.02f -> "Center"
    pan < 0 -> "L ${(-pan * 100).roundToInt()}"
    else -> "R ${(pan * 100).roundToInt()}"
}

internal fun isAudible(track: SessionTrack, solo: Int?): Boolean =
    !track.muted && (solo == null || solo == track.slot)

private fun viewIcon(view: PlaybackView): ImageVector = when (view) {
    PlaybackView.LIST -> Icons.Default.ViewList
    PlaybackView.TIMELINE -> Icons.Default.Timeline
    PlaybackView.PADS -> Icons.Default.GridView
}

// --- Messages ---

/** Shows playback messages in the snackbar host on top: a sheet's, else the rack's. */
class PlaybackSnackbars(private val fallback: SnackbarHostState) {
    private val stack = mutableStateListOf<SnackbarHostState>()
    val current: SnackbarHostState get() = stack.lastOrNull() ?: fallback
    fun push(host: SnackbarHostState) = stack.add(host)
    fun pop(host: SnackbarHostState) = stack.remove(host)
}

@Composable
fun rememberPlaybackSnackbars(controller: PlaybackController, fallback: SnackbarHostState): PlaybackSnackbars {
    val snackbars = remember(fallback) { PlaybackSnackbars(fallback) }
    LaunchedEffect(controller, snackbars) {
        controller.messages.collect { m ->
            val host = snackbars.current
            host.currentSnackbarData?.dismiss()
            launch {
                val result = host.showSnackbar(
                    message = m.text,
                    actionLabel = m.actionLabel,
                    duration = if (m.actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed) m.action?.invoke()
            }
        }
    }
    return snackbars
}

@Composable
private fun SnackbarSlot(snackbars: PlaybackSnackbars, modifier: Modifier = Modifier) {
    val host = remember { SnackbarHostState() }
    DisposableEffect(host) {
        snackbars.push(host)
        onDispose { snackbars.pop(host) }
    }
    SnackbarHost(host, modifier)
}

// --- Mini player ---

/** The playback strip above the rack's bottom bar, while there are tracks. */
@Composable
fun MiniPlayer(controller: PlaybackController, onOpen: () -> Unit) {
    val tracks by controller.tracks.collectAsState()
    val take by controller.take.collectAsState()
    if (tracks.isEmpty() && take == null) return
    val transport by controller.transport.collectAsState()
    val loop by controller.loop.collectAsState()
    val solo by controller.solo.collectAsState()
    val sessionName by controller.sessionName.collectAsState()

    val title = take?.let { "Recording ${it.name}" }
        ?: sessionName
        ?: if (tracks.size == 1) tracks[0].name else "${tracks.size} tracks"
    val subtitle = buildString {
        append(formatTime(transport.positionSec)).append(" / ").append(formatTime(transport.lengthSec))
        if (loop.enabled) append(" · Loop")
        tracks.firstOrNull { it.tone == TrackTone.RACK }?.let { append(" · ").append(it.name).append(" → Rack") }
    }
    Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Column {
            LinearProgressIndicator(
                progress = if (transport.lengthSec > 0) (transport.positionSec / transport.lengthSec).toFloat().coerceIn(0f, 1f) else 0f,
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = if (take != null) RecordRed else MaterialTheme.colorScheme.primary,
            )
            Row(
                modifier = Modifier.padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = controller::togglePlay) {
                    Icon(
                        if (transport.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (transport.playing) "Pause" else "Play",
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (take != null) RecordRed else MaterialTheme.colorScheme.onSurface)
                    Text(subtitle, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    tracks.forEach { t ->
                        Box(
                            Modifier.size(8.dp).clip(CircleShape)
                                .background(kindColor(t.kind).copy(alpha = if (isAudible(t, solo)) 1f else 0.25f))
                        )
                    }
                }
                IconButton(onClick = onOpen) {
                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Open playback")
                }
            }
        }
    }
}

// --- Playback sheet ---

/** Tracks, their views and the transport, over the rack. */
@Composable
fun PlaybackSheet(
    metronome: MetronomeSnapshot?,
    viewModel: RackViewModel,
    snackbars: PlaybackSnackbars,
    onOpenRecordings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val controller = viewModel.playback
    val context = LocalContext.current
    val tracks by controller.tracks.collectAsState()
    val view by controller.view.collectAsState()
    val take by controller.take.collectAsState()
    val busy by controller.busy.collectAsState()
    val restoring by controller.restoring.collectAsState()
    val blockingOperation by viewModel.blockingOperation.collectAsState()
    val solo by controller.solo.collectAsState()
    val liveMuted by controller.liveMuted.collectAsState()
    val isRecording by viewModel.isRecording.collectAsState()
    val isEngineRunning by viewModel.isEngineRunning.collectAsState()

    val sessionName by controller.sessionName.collectAsState()
    val modified by controller.modified.collectAsState()
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var optionsSlot by rememberSaveable { mutableStateOf<Int?>(null) }
    var showSave by rememberSaveable { mutableStateOf(false) }
    var showOpen by rememberSaveable { mutableStateOf(false) }
    var confirmOpen by remember { mutableStateOf<SavedSession?>(null) }
    var showExport by rememberSaveable { mutableStateOf(false) }
    // Format and range of the export waiting for its file
    var pendingExport by rememberSaveable { mutableStateOf<String?>(null) }
    val exportProgress by controller.export.collectAsState()
    val exportFile = rememberLauncherForActivityResult(CreateAudioDocument()) { uri ->
        val pending = pendingExport?.split(':')
        pendingExport = null
        val format = pending?.getOrNull(0)?.let { runCatching { ExportFormat.valueOf(it) }.getOrNull() }
        if (uri != null && format != null) controller.exportMix(uri, format, pending.getOrNull(1) == "loop")
    }
    var confirmNew by remember { mutableStateOf(false) }
    // Changes that would be lost by replacing the tracks
    val unsaved = tracks.isNotEmpty() && modified
    var pendingKind by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val kind = pendingKind?.let { runCatching { TrackKind.valueOf(it) }.getOrNull() } ?: TrackKind.BACKING
        pendingKind = null
        if (uri != null) scope.launch { controller.addFile(uri, displayName(context, uri), kind) }
    }
    val pickFile: (TrackKind) -> Unit = { kind ->
        when {
            controller.restoringNow() -> {}
            !isEngineRunning -> controller.notice("Start the engine to add tracks")
            else -> {
                pendingKind = kind.name
                // Ogg files are often typed application/ogg
                picker.launch(arrayOf("audio/*", "application/ogg"))
            }
        }
    }
    val openAdd = {
        when {
            controller.restoringNow() -> {}
            isEngineRunning -> showAdd = true
            else -> controller.notice("Start the engine to add tracks")
        }
    }
    val toggleTake = { viewModel.toggleRecording(context, asTake = true) }
    // A recording's preset into the rack, the outcome shown where playback is
    val loadPreset: (RecordingEntry, (Boolean) -> Unit) -> Unit = { entry, done ->
        val name = RecordingManager.shortName(entry.timestamp)
        if (controller.restoringNow()) {
            done(false)
        } else scope.launch {
            val json = withContext(Dispatchers.IO) { entry.readPresetJson() }
            if (json == null) {
                controller.notice("$name has no preset")
                done(false)
            } else {
                viewModel.loadRecordingPreset(json) { result ->
                    controller.notice(
                        when {
                            result == null -> "Can't load the preset of $name"
                            result.problem != null -> "Rack set to the preset of $name, ${result.problem}"
                            else -> "Rack set to the preset of $name"
                        }
                    )
                    done(result != null)
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            SheetHeader(
                controller = controller,
                hasTracks = tracks.isNotEmpty(),
                onAdd = openAdd,
                onSave = { sessionName?.let(controller::saveSession) ?: run { showSave = true } },
                onSaveAs = { showSave = true },
                onOpenSession = { showOpen = true },
                onNewSession = { if (unsaved) confirmNew = true else controller.removeAll() },
                onExport = { showExport = true },
            )
            // Restoring, the rack's progress shown here too
            (busy ?: if (restoring) blockingOperation ?: "Restoring playback…" else null)?.let {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            ViewSwitcher(view, controller::setView)
            if (tracks.isNotEmpty() || take != null) {
                LiveGuitarBar(controller, liveMuted, tracks.firstOrNull { it.tone == TrackTone.RACK })
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (tracks.isEmpty() && take == null) {
                    EmptyPlayback(
                        onAdd = openAdd,
                        onOpenSession = { showOpen = true },
                    )
                } else when (view) {
                    PlaybackView.LIST -> TrackListView(
                        controller = controller, tracks = tracks, solo = solo, take = take,
                        recordingSec = viewModel.recordingDurationSec,
                        onOptions = { optionsSlot = it },
                    )
                    PlaybackView.TIMELINE -> TimelineView(
                        metronome = metronome,
                        controller = controller, tracks = tracks, solo = solo, take = take,
                        onOptions = { optionsSlot = it },
                    )
                    PlaybackView.PADS -> PadsView(
                        controller = controller, tracks = tracks, solo = solo, take = take,
                        isRecording = isRecording, recordingSec = viewModel.recordingDurationSec,
                        onOptions = { optionsSlot = it }, onRecord = toggleTake, onAdd = openAdd,
                    )
                }
                SnackbarSlot(snackbars, Modifier.align(Alignment.BottomCenter))
            }
            TransportDock(
                controller = controller,
                isRecording = isRecording,
                recordingSec = viewModel.recordingDurationSec,
                onRecord = toggleTake,
            )
        }
    }

    if (showAdd) {
        AddTrackSheet(
            controller = controller,
            snackbars = snackbars,
            onPickFile = { kind ->
                showAdd = false
                pickFile(kind)
            },
            onAddRecording = { entry ->
                showAdd = false
                controller.addRecording(entry)
            },
            onLoadPreset = loadPreset,
            onDismiss = { showAdd = false },
        )
    }
    if (showSave) {
        SaveSessionDialog(
            controller = controller,
            initialName = sessionName ?: defaultSessionName(tracks),
            onSave = { name ->
                showSave = false
                controller.saveSession(name)
            },
            onDismiss = { showSave = false },
        )
    }
    if (showExport) {
        ExportDialog(
            controller = controller,
            onExport = { format, loopOnly, fileName ->
                showExport = false
                pendingExport = "${format.name}:${if (loopOnly) "loop" else "all"}"
                exportFile.launch(fileName to format.mime)
            },
            onDismiss = { showExport = false },
        )
    }
    exportProgress?.let { progress ->
        AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text("Exporting mix") },
            text = {
                Column {
                    Text(progress.label, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(progress = progress.fraction, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = controller::cancelExport) { Text("Cancel") } },
        )
    }
    if (showOpen) {
        OpenSessionSheet(
            controller = controller,
            snackbars = snackbars,
            onOpen = { session ->
                showOpen = false
                if (unsaved) confirmOpen = session else controller.openSession(session)
            },
            onDismiss = { showOpen = false },
        )
    }
    confirmOpen?.let { session ->
        DiscardDialog(
            text = "Open ${session.name}? The tracks here have changes that are not saved.",
            confirm = "Open",
            onConfirm = { confirmOpen = null; controller.openSession(session) },
            onDismiss = { confirmOpen = null },
        )
    }
    if (confirmNew) {
        DiscardDialog(
            text = "Remove all tracks? They have changes that are not saved.",
            confirm = "Remove",
            onConfirm = { confirmNew = false; controller.removeAll() },
            onDismiss = { confirmNew = false },
        )
    }
    optionsSlot?.let { slot ->
        TrackOptionsSheet(
            controller = controller,
            slot = slot,
            snackbars = snackbars,
            onOpenRecordings = onOpenRecordings,
            onLoadPreset = { entry -> loadPreset(entry) {} },
            onDismiss = { optionsSlot = null },
        )
    }
}

private suspend fun displayName(context: Context, uri: Uri): String {
    val name = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
    } ?: uri.lastPathSegment ?: "Track"
    return name.substringBeforeLast('.').ifBlank { name }
}

@Composable
private fun SheetHeader(
    controller: PlaybackController,
    hasTracks: Boolean,
    onAdd: () -> Unit,
    onSave: () -> Unit,
    onSaveAs: () -> Unit,
    onOpenSession: () -> Unit,
    onNewSession: () -> Unit,
    onExport: () -> Unit,
) {
    val sessionName by controller.sessionName.collectAsState()
    val modified by controller.modified.collectAsState()
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Playback", style = MaterialTheme.typography.titleLarge)
            val subtitle = when {
                sessionName != null && modified -> "$sessionName · edited"
                sessionName != null -> sessionName
                hasTracks -> "Not saved"
                else -> null
            }
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (modified) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
            }
        }
        FilledTonalButton(onClick = onAdd, contentPadding = PaddingValues(horizontal = 14.dp)) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Add track")
        }
        Spacer(Modifier.width(8.dp))
        Box {
            OutlinedButton(onClick = { menu = true }, contentPadding = PaddingValues(start = 14.dp, end = 8.dp)) {
                Text("Session")
                Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(20.dp))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (hasTracks) {
                    DropdownMenuItem(
                        text = { Text(if (sessionName != null) "Save" else "Save session…") },
                        leadingIcon = { Icon(Icons.Default.Save, null) },
                        enabled = sessionName == null || modified,
                        onClick = { menu = false; onSave() },
                    )
                    if (sessionName != null) {
                        DropdownMenuItem(
                            text = { Text("Save as…") },
                            leadingIcon = { Icon(Icons.Default.SaveAs, null) },
                            onClick = { menu = false; onSaveAs() },
                        )
                    }
                }
                DropdownMenuItem(
                    text = { Text("Open session…") },
                    leadingIcon = { Icon(Icons.Default.FolderOpen, null) },
                    onClick = { menu = false; onOpenSession() },
                )
                if (hasTracks) {
                    DropdownMenuItem(
                        text = { Text("New session") },
                        leadingIcon = { Icon(Icons.Default.NoteAdd, null) },
                        onClick = { menu = false; onNewSession() },
                    )
                    DropdownMenuItem(
                        text = { Text("Export mix…") },
                        leadingIcon = { Icon(Icons.Default.FileDownload, null) },
                        onClick = { menu = false; onExport() },
                    )
                }
            }
        }
    }
}

@Composable
private fun ViewSwitcher(view: PlaybackView, onSelect: (PlaybackView) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(3.dp)
    ) {
        PlaybackView.values().forEach { v ->
            val selected = v == view
            val color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(50))
                    .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                    .clickable { onSelect(v) }
                    .padding(vertical = 7.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(viewIcon(v), contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(v.label, style = MaterialTheme.typography.labelLarge, color = color)
            }
        }
    }
}

@Composable
private fun LiveGuitarBar(controller: PlaybackController, liveMuted: Boolean, rackTrack: SessionTrack?) {
    val text = when {
        liveMuted && rackTrack != null -> "Live guitar muted · recording reamps ${rackTrack.name}"
        liveMuted -> "Live guitar muted"
        rackTrack != null -> "Live guitar and ${rackTrack.name} play through the rack"
        else -> "Live guitar plays through the rack"
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (liveMuted) Icons.Default.MicOff else Icons.Default.Mic, contentDescription = null,
            tint = if (liveMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        TextButton(onClick = controller::toggleLiveMute) { Text(if (liveMuted) "Unmute" else "Mute") }
    }
}

@Composable
private fun EmptyPlayback(onAdd: () -> Unit, onOpenSession: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Default.QueueMusic, contentDescription = null, tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(12.dp))
        Text("Play along", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "Add a backing track, a guitar DI to hear through the rack, or one of your recordings. " +
                "Record takes over them to layer up to 8 tracks.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onAdd, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Add track")
        }
        TextButton(onClick = onOpenSession) { Text("Open a saved session") }
    }
}

// --- Transport ---

@Composable
private fun TransportDock(
    controller: PlaybackController,
    isRecording: Boolean,
    recordingSec: StateFlow<Double>,
    onRecord: () -> Unit,
) {
    val transport by controller.transport.collectAsState()
    val loop by controller.loop.collectAsState()
    val recSec by recordingSec.collectAsState()
    var loopPreview by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val shownLoop = loopPreview ?: if (loop.hasRange) loop.startSec to loop.endSec else null
    Surface(tonalElevation = 3.dp) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 8.dp)) {
            ScrubBar(
                transport = transport,
                loop = loop,
                loopPreview = loopPreview,
                onLoopPreview = { loopPreview = it },
                onSeek = controller::seek,
                onLoop = controller::setLoopRange,
            )
            Row(Modifier.fillMaxWidth()) {
                Text(formatTime(transport.positionSec), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val loopColor = if (loopPreview != null || (loop.hasRange && loop.enabled)) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                    Text(
                        shownLoop?.let { (a, b) -> "Loop ${formatTenths(minOf(a, b))}–${formatTenths(maxOf(a, b))}" }
                            ?: "Hold and drag to set a loop",
                        style = MaterialTheme.typography.labelSmall,
                        color = loopColor,
                    )
                    // Back to looping the whole session
                    if (loop.hasRange && loopPreview == null) {
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Clear the loop range",
                            tint = loopColor,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable(onClick = controller::clearLoopRange)
                                .padding(2.dp)
                                .size(14.dp),
                        )
                    }
                }
                Text(formatTime(transport.lengthSec), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(4.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DockButton(Icons.Default.Repeat, if (loop.hasRange) "A–B" else "Loop", active = loop.enabled,
                    onClick = controller::toggleLoop)
                DockButton(Icons.Default.SkipPrevious, "Start", onClick = controller::toStart)
                FilledIconButton(onClick = controller::togglePlay, modifier = Modifier.size(60.dp)) {
                    Icon(
                        if (transport.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (transport.playing) "Pause" else "Play",
                        modifier = Modifier.size(34.dp),
                    )
                }
                DockButton(
                    if (isRecording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                    if (isRecording) formatTime(recSec) else "Take",
                    tint = RecordRed, onClick = onRecord,
                )
                DockButton(Icons.Default.Speed, "1.0×", dimmed = true,
                    onClick = { controller.notice("Speed and pitch are next: not built yet") })
            }
        }
    }
}

@Composable
private fun DockButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    active: Boolean = false,
    dimmed: Boolean = false,
    tint: Color? = null,
) {
    val color = tint ?: if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(60.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp)
            .alpha(if (dimmed) 0.45f else 1f),
    ) {
        Icon(icon, contentDescription = label, tint = color, modifier = Modifier.size(24.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)
    }
}

/** Waits for [down] to lift (true) or move past touch slop (false). */
internal suspend fun AwaitPointerEventScope.awaitTapOrMove(down: PointerInputChange): Boolean {
    while (true) {
        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return true
        if (!c.pressed) return true
        if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) return false
    }
}

// --- Loop range handles, on the scrub bar and the timeline ruler ---

internal enum class LoopEdge { START, END }

internal val LOOP_HANDLE_WIDTH = 14.dp
/** Reach of a handle past its edges, for fingers. */
internal val LOOP_HANDLE_SLOP = 10.dp

/**
 * Left of the start and end handles of a loop drawn from [x0] to [x1]:
 * outside the range, kept on screen; null when the edge is off screen.
 */
private fun loopHandleLefts(x0: Float, x1: Float, width: Float, handleW: Float): Pair<Float?, Float?> {
    val start = if (x0 in 0f..width) (x0 - handleW).coerceIn(0f, max(0f, width - handleW)) else null
    val end = if (x1 in 0f..width) x1.coerceIn(0f, max(0f, width - handleW)) else null
    return start to end
}

/** The handle at [x], if any: the nearer one when both are in reach. */
internal fun loopEdgeAt(x: Float, x0: Float, x1: Float, width: Float, handleW: Float, slop: Float): LoopEdge? {
    val (l, r) = loopHandleLefts(x0, x1, width, handleW)
    val reach = handleW / 2 + slop
    val dl = l?.let { abs(x - (it + handleW / 2)) } ?: Float.MAX_VALUE
    val dr = r?.let { abs(x - (it + handleW / 2)) } ?: Float.MAX_VALUE
    return when {
        dl <= reach && dl <= dr -> LoopEdge.START
        dr <= reach -> LoopEdge.END
        else -> null
    }
}

/** Handles with arrows pointing out, at the edges of a loop drawn from [x0] to [x1]. */
internal fun DrawScope.drawLoopHandles(x0: Float, x1: Float, top: Float, height: Float, color: Color, arrowColor: Color) {
    val w = LOOP_HANDLE_WIDTH.toPx()
    val (l, r) = loopHandleLefts(x0, x1, size.width, w)
    val a = min(w, height) * 0.3f
    fun handle(left: Float, pointsLeft: Boolean) {
        drawRoundRect(color, Offset(left, top), Size(w, height), CornerRadius(3.dp.toPx()))
        val cx = left + w / 2
        val cy = top + height / 2
        val dir = if (pointsLeft) -1f else 1f
        val arrow = Path().apply {
            moveTo(cx - dir * a * 0.6f, cy - a)
            lineTo(cx - dir * a * 0.6f, cy + a)
            lineTo(cx + dir * a * 0.6f, cy)
            close()
        }
        drawPath(arrow, arrowColor)
    }
    l?.let { handle(it, pointsLeft = true) }
    r?.let { handle(it, pointsLeft = false) }
}

/**
 * Drags [edge] of the loop from [start] to [end] until [down] lifts,
 * reporting each range to [onRange]; returns the last. [secAt] gives the
 * time at an x; the edge keeps its distance from the finger.
 */
internal suspend fun AwaitPointerEventScope.dragLoopEdge(
    down: PointerInputChange,
    edge: LoopEdge,
    start: Double,
    end: Double,
    edgeX: Float,
    secAt: (Float) -> Double,
    onRange: (Pair<Double, Double>) -> Unit,
): Pair<Double, Double> {
    val grab = down.position.x - edgeX
    var a = start
    var b = end
    onRange(a to b)
    while (true) {
        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
        if (!c.pressed) break
        c.consume()
        val sec = secAt(c.position.x - grab)
        if (edge == LoopEdge.START) a = min(sec, b - PlaybackController.MIN_LOOP_SEC).coerceAtLeast(0.0)
        else b = max(sec, a + PlaybackController.MIN_LOOP_SEC)
        onRange(a to b)
    }
    return a to b
}

/**
 * The session's position: tap or drag to seek, hold then drag to set the
 * loop range, drag the handles at its edges to resize it.
 */
@Composable
private fun ScrubBar(
    transport: TransportState,
    loop: LoopState,
    loopPreview: Pair<Double, Double>?,
    onLoopPreview: (Pair<Double, Double>?) -> Unit,
    onSeek: (Double) -> Unit,
    onLoop: (Double, Double, Boolean) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val length by rememberUpdatedState(transport.lengthSec)
    val loopNow by rememberUpdatedState(loop)
    var scrubSec by remember { mutableStateOf<Double?>(null) }
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f)
    val loopColor = MaterialTheme.colorScheme.primary.copy(alpha = if (loop.enabled) 0.28f else 0.12f)

    Canvas(
        Modifier
            .fillMaxWidth()
            .height(36.dp)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val len = length
                    if (len <= 0.0) return@awaitEachGesture
                    val width = size.width.toFloat()
                    fun sec(x: Float) = (x / width).coerceIn(0f, 1f) * len
                    fun xAt(sec: Double) = (sec / len).toFloat().coerceIn(0f, 1f) * width
                    down.consume()

                    val l = loopNow
                    val edge = if (!l.hasRange) null else loopEdgeAt(
                        down.position.x, xAt(l.startSec), xAt(l.endSec), width,
                        LOOP_HANDLE_WIDTH.toPx(), LOOP_HANDLE_SLOP.toPx(),
                    )
                    if (edge != null) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val (a, b) = dragLoopEdge(
                            down, edge, l.startSec, l.endSec,
                            xAt(if (edge == LoopEdge.START) l.startSec else l.endSec), ::sec, onLoopPreview,
                        )
                        onLoop(a, b, false)
                        onLoopPreview(null)
                        return@awaitEachGesture
                    }

                    val start = sec(down.position.x)
                    when (withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { awaitTapOrMove(down) }) {
                        true -> onSeek(start)
                        false -> {
                            while (true) {
                                val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) break
                                c.consume()
                                scrubSec = sec(c.position.x).also(onSeek)
                            }
                            scrubSec = null
                        }
                        null -> {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            var range = start to start
                            onLoopPreview(range)
                            while (true) {
                                val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) break
                                c.consume()
                                range = start to sec(c.position.x)
                                onLoopPreview(range)
                            }
                            onLoop(range.first, range.second, true)
                            onLoopPreview(null)
                        }
                    }
                }
            }
    ) {
        val len = transport.lengthSec
        val mid = size.height / 2
        fun x(sec: Double) = if (len > 0) (sec / len).toFloat().coerceIn(0f, 1f) * size.width else 0f
        val barH = 4.dp.toPx()
        drawRoundRect(trackColor, Offset(0f, mid - barH / 2), Size(size.width, barH), CornerRadius(barH / 2))
        val range = loopPreview ?: if (loop.hasRange) loop.startSec to loop.endSec else null
        val x0 = range?.let { x(minOf(it.first, it.second)) }
        val x1 = range?.let { x(maxOf(it.first, it.second)) }
        if (x0 != null && x1 != null) {
            val h = 18.dp.toPx()
            drawRoundRect(if (loopPreview != null) primary.copy(alpha = 0.4f) else loopColor,
                Offset(x0, mid - h / 2), Size(x1 - x0, h), CornerRadius(3.dp.toPx()))
        }
        val pos = x(scrubSec ?: transport.positionSec)
        drawRoundRect(primary, Offset(0f, mid - barH / 2), Size(pos, barH), CornerRadius(barH / 2))
        drawCircle(primary, radius = 7.dp.toPx(), center = Offset(pos, mid))
        if (x0 != null && x1 != null) {
            val h = 26.dp.toPx()
            drawLoopHandles(x0, x1, mid - h / 2, h,
                primary.copy(alpha = if (loop.enabled || loopPreview != null) 1f else 0.55f), onPrimary)
        }
    }
}

// --- Saved sessions ---

private val sessionDateFormat = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())

/** A name for a new session: its first backing track's, else the date. */
private fun defaultSessionName(tracks: List<SessionTrack>): String =
    tracks.firstOrNull { it.kind == TrackKind.BACKING }?.name
        ?: "Session ${sessionDateFormat.format(Date())}"

@Composable
private fun SaveSessionDialog(
    controller: PlaybackController,
    initialName: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(TextFieldValue(initialName, TextRange(0, initialName.length))) }
    val saved by produceState<List<SavedSession>>(emptyList()) { value = controller.savedSessions() }
    val current by controller.sessionName.collectAsState()
    val folder = SessionStore.folderName(name.text)
    // Saving over another saved session replaces it
    val replaces = saved.firstOrNull { it.dir.name == folder }
        ?.takeIf { current == null || SessionStore.folderName(current!!) != folder }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save session") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (name.text.isNotBlank()) onSave(name.text) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    replaces?.let { "Replaces the saved session ${it.name}" }
                        ?: "Saves the tracks, their files and settings, the loop and where the playhead is",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (replaces != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name.text) }, enabled = name.text.isNotBlank()) {
                Text(if (replaces != null) "Replace" else "Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun OpenSessionSheet(
    controller: PlaybackController,
    snackbars: PlaybackSnackbars,
    onOpen: (SavedSession) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val current by controller.sessionName.collectAsState()
    var refresh by remember { mutableStateOf(0) }
    val sessions by produceState<List<SavedSession>?>(null, refresh) { value = controller.savedSessions() }
    var confirmDelete by remember { mutableStateOf<SavedSession?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(0.7f)) {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                Text("Open session", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
                val list = sessions
                when {
                    list == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    list.isEmpty() -> Text(
                        "No saved sessions yet. Save one from the ⋮ menu in Playback.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(4.dp),
                    )
                    else -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
                        items(list, key = { it.dir.name }) { session ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onOpen(session) }
                                    .padding(start = 4.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier.size(36.dp).clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Default.QueueMusic, null, tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp))
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(session.name, style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        buildString {
                                            append(if (session.trackCount == 1) "1 track" else "${session.trackCount} tracks")
                                            append(" · ").append(sessionDateFormat.format(Date(session.savedAt)))
                                            if (current != null && SessionStore.folderName(current!!) == session.dir.name) append(" · open")
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { confirmDelete = session }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Delete ${session.name}",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
            SnackbarSlot(snackbars, Modifier.align(Alignment.BottomCenter))
        }
    }

    confirmDelete?.let { session ->
        DiscardDialog(
            text = "Delete the saved session ${session.name}? Its takes stay in Recordings.",
            confirm = "Delete",
            onConfirm = {
                confirmDelete = null
                scope.launch {
                    controller.deleteSession(session)
                    refresh++
                }
            },
            onDismiss = { confirmDelete = null },
        )
    }
}

@Composable
private fun DiscardDialog(text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(confirm, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// --- Exporting the mix ---

/** Asks where to create a file: (name, MIME type) in, its URI out. */
private class CreateAudioDocument : ActivityResultContract<Pair<String, String>, Uri?>() {
    override fun createIntent(context: Context, input: Pair<String, String>): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.second)
            .putExtra(Intent.EXTRA_TITLE, input.first)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        if (resultCode == Activity.RESULT_OK) intent?.data else null
}

@Composable
private fun ExportDialog(
    controller: PlaybackController,
    onExport: (format: ExportFormat, loopOnly: Boolean, fileName: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val formats = remember { ExportFormat.available() }
    var formatName by rememberSaveable { mutableStateOf(formats.first().name) }
    val format = formats.firstOrNull { it.name == formatName } ?: formats.first()
    val loop by controller.loop.collectAsState()
    val sessionName by controller.sessionName.collectAsState()
    var loopOnly by rememberSaveable { mutableStateOf(false) }
    val useLoop = loopOnly && loop.hasRange
    val live = remember { controller.exportIsLive() }
    val (start, end) = controller.exportRange(useLoop)
    val rateKhz = PlaybackEngine.sampleRate() / 1000f

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export mix") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Format", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                formats.forEach { f ->
                    ChoiceRow(
                        selected = f == format,
                        title = f.label,
                        text = "${f.description} · 16-bit, ${"%.1f".format(rateKhz).removeSuffix(".0")} kHz",
                    ) { formatName = f.name }
                }
                if (loop.hasRange) {
                    Spacer(Modifier.height(8.dp))
                    Text("Range", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    ChoiceRow(!useLoop, "Whole session", formatTime(controller.exportRange(false).second)) { loopOnly = false }
                    ChoiceRow(useLoop, "Loop", "${formatTenths(loop.startSec)}–${formatTenths(loop.endSec)}") { loopOnly = true }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    if (live) {
                        "A track plays through the rack, so the mix is recorded live: playback runs through " +
                            "${formatTime(end - start)} once, with the live guitar muted."
                    } else {
                        "The tracks as you hear them, without the live guitar. Takes a few seconds."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val base = SessionStore.folderName(sessionName ?: "Mix") + if (useLoop) " (loop)" else ""
                onExport(format, useLoop, "$base.${format.extension}")
            }) { Text("Export…") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ChoiceRow(selected: Boolean, title: String, text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// --- Add track ---

@Composable
private fun AddTrackSheet(
    controller: PlaybackController,
    snackbars: PlaybackSnackbars,
    onPickFile: (TrackKind) -> Unit,
    onAddRecording: (RecordingEntry) -> Unit,
    onLoadPreset: (RecordingEntry, (Boolean) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val tracks by controller.tracks.collectAsState()
    val recordings by produceState<List<RecordingEntry>?>(null) {
        value = withContext(Dispatchers.IO) { RecordingManager.listRecordings(context) }
    }
    // The recording whose preset is loading, and the one last put in the rack
    var loadingPreset by remember { mutableStateOf<String?>(null) }
    var appliedPreset by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(0.85f)) {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                Text("Add track", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 4.dp))
                SectionLabel("From your device")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SourceCard(
                        Modifier.weight(1f), Icons.Default.MusicNote, kindColor(TrackKind.BACKING),
                        "Backing track", "A song or jam track, played as it is",
                    ) { onPickFile(TrackKind.BACKING) }
                    SourceCard(
                        Modifier.weight(1f), Icons.Default.GraphicEq, kindColor(TrackKind.DI),
                        "Guitar DI", "A dry guitar recording, to play through the rack",
                    ) { onPickFile(TrackKind.DI) }
                }
                SectionLabel("Your recordings")
                val list = recordings
                when {
                    list == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    list.isEmpty() -> Text(
                        "No recordings yet. Press Take in the player to record over your tracks.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(4.dp),
                    )
                    else -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
                        items(list, key = { it.timestamp }) { entry ->
                            val added = tracks.any { it.recordingTimestamp == entry.timestamp }
                            RecordingItem(
                                entry = entry,
                                added = added,
                                presetLoading = loadingPreset == entry.timestamp,
                                presetApplied = appliedPreset == entry.timestamp,
                                onAdd = { onAddRecording(entry) },
                                onLoadPreset = {
                                    loadingPreset = entry.timestamp
                                    onLoadPreset(entry) { ok ->
                                        loadingPreset = null
                                        if (ok) appliedPreset = entry.timestamp
                                    }
                                },
                            )
                        }
                    }
                }
            }
            SnackbarSlot(snackbars, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp),
    )
}

@Composable
private fun SourceCard(
    modifier: Modifier,
    icon: ImageVector,
    color: Color,
    title: String,
    text: String,
    onClick: () -> Unit,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(14.dp)
    ) {
        Icon(icon, contentDescription = null, tint = color)
        Spacer(Modifier.height(8.dp))
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RecordingItem(
    entry: RecordingEntry,
    added: Boolean,
    presetLoading: Boolean,
    presetApplied: Boolean,
    onAdd: () -> Unit,
    onLoadPreset: () -> Unit,
) {
    val hasPreset = entry.hasPreset()
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = !added, onClick = onAdd)
            .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // An added recording fades, its preset button aside
        val fade = if (added) 0.5f else 1f
        Box(
            Modifier.size(36.dp).alpha(fade).clip(CircleShape).background(kindColor(TrackKind.TAKE).copy(alpha = 0.2f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.GraphicEq, null, tint = kindColor(TrackKind.TAKE), modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).alpha(fade)) {
            Text(RecordingManager.shortName(entry.timestamp), style = MaterialTheme.typography.bodyLarge)
            Text(
                "${formatTime(entry.durationSec)} · DI and recorded tone",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (hasPreset) {
            IconButton(onClick = onLoadPreset, enabled = !presetLoading) {
                when {
                    presetLoading -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    presetApplied -> Icon(Icons.Default.CheckCircle, contentDescription = "Preset loaded",
                        tint = MaterialTheme.colorScheme.primary)
                    else -> Icon(Icons.Default.LibraryMusic, contentDescription = "Load its preset",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Box(Modifier.size(48.dp).alpha(fade), contentAlignment = Alignment.Center) {
            if (added) {
                Text("Added", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Icon(Icons.Default.Add, contentDescription = "Add", tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

// --- Track options ---

private fun toneDescription(track: SessionTrack, tone: TrackTone): String = when (tone) {
    TrackTone.DRY -> when (track.kind) {
        TrackKind.BACKING -> "The file as it is"
        TrackKind.DI -> "The DI as recorded, without effects"
        TrackKind.TAKE -> "The take's DI, without effects"
    }
    TrackTone.RECORDED -> "As you heard it, through the rack it was recorded with"
    TrackTone.RACK -> "Through the rack as it is now. One track at a time."
}

@Composable
private fun TrackOptionsSheet(
    controller: PlaybackController,
    slot: Int,
    snackbars: PlaybackSnackbars,
    onOpenRecordings: () -> Unit,
    onLoadPreset: (RecordingEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val tracks by controller.tracks.collectAsState()
    val take by controller.take.collectAsState()
    val track = tracks.firstOrNull { it.slot == slot }
    LaunchedEffect(track == null) { if (track == null) onDismiss() }
    if (track == null) return
    val recording by produceState<RecordingEntry?>(null, track.recordingTimestamp) {
        val ts = track.recordingTimestamp ?: return@produceState
        value = withContext(Dispatchers.IO) { RecordingManager.listRecordings(context).firstOrNull { it.timestamp == ts } }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Box(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp).padding(bottom = 24.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(4.dp).height(36.dp).clip(RoundedCornerShape(2.dp)).background(kindColor(track.kind)))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(track.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${kindLabel(track.kind)} · ${formatTime(track.durationSec)}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                if (track.tones.size > 1) {
                    SectionLabel("Tone")
                    track.tones.forEach { tone ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                .clickable { controller.setTone(slot, tone) }.padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = track.tone == tone, onClick = { controller.setTone(slot, tone) })
                            Column {
                                Text(tone.label, style = MaterialTheme.typography.bodyLarge)
                                Text(toneDescription(track, tone), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (take?.dryWhileRecording?.contains(slot) == true) {
                        Text("Plays Dry until you stop recording, so it stays out of the take",
                            style = MaterialTheme.typography.bodySmall, color = RecordRed,
                            modifier = Modifier.padding(start = 12.dp, top = 4.dp))
                    }
                }

                SectionLabel("Volume")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Slider(value = track.volume, onValueChange = { controller.setVolume(slot, it) }, modifier = Modifier.weight(1f))
                    Text(formatDb(track.volume), style = MaterialTheme.typography.labelMedium,
                        textAlign = TextAlign.End, modifier = Modifier.width(68.dp))
                }
                SectionLabel("Pan")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Slider(
                        value = track.pan, onValueChange = { controller.setPan(slot, if (abs(it) < 0.04f) 0f else it) },
                        valueRange = -1f..1f, enabled = track.tone != TrackTone.RACK, modifier = Modifier.weight(1f),
                    )
                    Text(panLabel(track.pan), style = MaterialTheme.typography.labelMedium,
                        textAlign = TextAlign.End, modifier = Modifier.width(68.dp))
                }
                if (track.tone == TrackTone.RACK) {
                    Text("The rack plays in stereo, so pan applies to Dry and Recorded",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                SectionLabel("Starts at")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(formatOffset(track.offsetSec), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { controller.nudge(slot, -0.01) }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("−10 ms") }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = { controller.nudge(slot, 0.01) }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("+10 ms") }
                }
                Row {
                    TextButton(onClick = { controller.moveToPlayhead(slot) }) { Text("To playhead") }
                    TextButton(onClick = { controller.setOffset(slot, 0.0) }) { Text("To 0:00") }
                }

                Divider(Modifier.padding(vertical = 8.dp))
                if (track.recordingTimestamp != null) {
                    TextButton(onClick = { onDismiss(); onOpenRecordings() }) { Text("Show in Recordings") }
                    recording?.takeIf { it.hasPreset() }?.let { entry ->
                        TextButton(onClick = {
                            onLoadPreset(entry)
                            onDismiss()
                        }) { Text("Load the preset it was recorded with") }
                    }
                }
                TextButton(onClick = { controller.remove(slot); onDismiss() }) {
                    Text("Remove track", color = MaterialTheme.colorScheme.error)
                }
            }
            SnackbarSlot(snackbars, Modifier.align(Alignment.BottomCenter))
        }
    }
}

// --- Bits shared by the views ---

@Composable
internal fun SmallToggle(
    text: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
    size: Int = 32,
) {
    Box(
        Modifier
            .size(size.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) activeColor else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = if (size >= 30) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = if (active) Color.Black else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal val MuteColor = Color(0xFFEF9A9A)
internal val SoloColor = Color(0xFFFFE082)

@Composable
internal fun ToneSelector(
    tones: List<TrackTone>,
    selected: TrackTone,
    onSelect: (TrackTone) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))) {
        tones.forEach { tone ->
            val sel = tone == selected
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (sel) toneColor(tone) else Color.Transparent)
                    .clickable { onSelect(tone) }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(tone.label, style = MaterialTheme.typography.labelMedium,
                    color = if (sel) Color.Black else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun RecordingBadge(take: TakeInProgress, recordingSec: StateFlow<Double>, modifier: Modifier = Modifier) {
    val sec by recordingSec.collectAsState()
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(RecordRed.copy(alpha = 0.12f))
            .border(1.dp, RecordRed.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(RecordRed))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("Recording ${take.name}", style = MaterialTheme.typography.titleSmall)
            Text(
                when {
                    take.liveMuted -> "Reamping: the live guitar is muted"
                    take.dryWhileRecording.isNotEmpty() -> "Rack tracks play Dry until you stop"
                    else -> "Added as a track when you stop"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(formatTime(sec), style = MaterialTheme.typography.titleSmall, color = RecordRed)
    }
}


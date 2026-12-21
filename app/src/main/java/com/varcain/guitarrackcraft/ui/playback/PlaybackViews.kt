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

package com.varcain.guitarrackcraft.ui.playback

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varcain.guitarrackcraft.engine.MetronomeSnapshot
import com.varcain.guitarrackcraft.engine.PlaybackEngine
import com.varcain.guitarrackcraft.playback.PlaybackController
import com.varcain.guitarrackcraft.playback.SessionTrack
import com.varcain.guitarrackcraft.playback.TakeInProgress
import com.varcain.guitarrackcraft.playback.TrackKind
import com.varcain.guitarrackcraft.playback.TransportState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

// --- List ---

@Composable
internal fun TrackListView(
    controller: PlaybackController,
    tracks: List<SessionTrack>,
    solo: Int?,
    take: TakeInProgress?,
    recordingSec: StateFlow<Double>,
    onOptions: (Int) -> Unit,
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 72.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(tracks, key = { it.slot }) { t ->
            TrackRow(
                track = t,
                solo = solo,
                dryWhileRecording = take?.dryWhileRecording?.contains(t.slot) == true,
                controller = controller,
                onOptions = { onOptions(t.slot) },
            )
        }
        if (take != null) item(key = "take") { RecordingBadge(take, recordingSec) }
    }
}

@Composable
private fun TrackRow(
    track: SessionTrack,
    solo: Int?,
    dryWhileRecording: Boolean,
    controller: PlaybackController,
    onOptions: () -> Unit,
) {
    val audible = isAudible(track, solo)
    val color = kindColor(track.kind)
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
    ) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(color.copy(alpha = if (audible) 1f else 0.3f)))
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).alpha(if (audible) 1f else 0.5f)) {
                    Text(track.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        buildString {
                            append(kindLabel(track.kind)).append(" · ").append(formatTime(track.durationSec))
                            if (abs(track.offsetSec) >= 0.0005) append(" · at ").append(formatOffset(track.offsetSec))
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                SmallToggle("M", track.muted, MuteColor, { controller.toggleMute(track.slot) })
                Spacer(Modifier.width(6.dp))
                SmallToggle("S", solo == track.slot, SoloColor, { controller.toggleSolo(track.slot) })
                IconButton(onClick = onOptions) { Icon(Icons.Default.MoreVert, contentDescription = "Track options") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (track.tones.size > 1) {
                    ToneSelector(track.tones, track.tone, { controller.setTone(track.slot, it) })
                    Spacer(Modifier.width(8.dp))
                }
                Icon(Icons.Default.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Slider(
                    value = track.volume,
                    onValueChange = { controller.setVolume(track.slot, it) },
                    modifier = Modifier.weight(1f).height(32.dp).padding(start = 4.dp, end = 8.dp),
                )
            }
            if (dryWhileRecording) {
                Text("Plays Dry while you record", style = MaterialTheme.typography.labelSmall, color = RecordRed)
            }
        }
    }
}

// --- Timeline ---

private val LANE_HEIGHT = 64.dp
private val HEADER_WIDTH = 108.dp
private val RULER_HEIGHT = 30.dp
/** How near 0:00, on screen, a dragged clip snaps to it. */
private val SNAP_DISTANCE = 12.dp
private const val MIN_PPS = 2f
private const val MAX_PPS = 1200f
/** Left alone this long, a timeline scrolled by hand follows the playhead again. */
private const val FOLLOW_RESUME_MS = 4000L
/** Or this long, with the playhead in view. */
private const val FOLLOW_SETTLE_MS = 1000L
private val RULER_STEPS = doubleArrayOf(0.1, 0.25, 0.5, 1.0, 2.0, 5.0, 10.0, 15.0, 30.0, 60.0, 120.0, 300.0)

private fun rulerLabel(sec: Double, step: Double): String {
    if (step < 1.0) return formatTenths(sec)
    val s = sec.roundToLong()
    return "%d:%02d".format(s / 60, s % 60)
}

/**
 * Tracks as lanes on a time ruler. Tap to seek, drag a clip to move it
 * (it snaps to 0:00), drag elsewhere or with two fingers to scroll, pinch
 * to zoom; drag on the ruler to set the loop range, and its handles to
 * resize it.
 */
@Composable
internal fun TimelineView(
    metronome: MetronomeSnapshot?,
    controller: PlaybackController,
    tracks: List<SessionTrack>,
    solo: Int?,
    take: TakeInProgress?,
    onOptions: (Int) -> Unit,
) {
    val transportState = controller.transport.collectAsState()
    val lengthSec by remember { derivedStateOf { transportState.value.lengthSec } }
    val loop by controller.loop.collectAsState()
    val density = LocalDensity.current
    val laneHpx = with(density) { LANE_HEIGHT.toPx() }

    var widthPx by remember { mutableFloatStateOf(0f) }
    var pps by remember { mutableFloatStateOf(0f) }
    var scrollX by remember { mutableFloatStateOf(0f) }
    var drag by remember { mutableStateOf<Pair<Int, Double>?>(null) }
    var loopDrag by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val tracksNow by rememberUpdatedState(tracks)
    /** When the timeline was last scrolled or zoomed by hand, which pauses following the playhead; 0 while it follows. */
    var followPausedAt by remember { mutableLongStateOf(0L) }
    fun pauseFollow() { followPausedAt = SystemClock.uptimeMillis() }
    val haptic = LocalHapticFeedback.current
    val snapPx = with(density) { SNAP_DISTANCE.toPx() }

    /** Where a clip dragged by [delta] starts: snapped to 0:00 when near it. */
    fun draggedOffset(t: SessionTrack, delta: Double): Double {
        val raw = t.offsetSec + delta
        return if (abs(raw) * pps <= snapPx) 0.0 else max(raw, 0.05 - t.durationSec)
    }

    // The recording clock keeps running past the backing and remembers seeks and loops.
    var takeStart by remember(take) { mutableDoubleStateOf(Double.NaN) }
    var recordingPosition by remember(take) { mutableDoubleStateOf(Double.NaN) }
    LaunchedEffect(take) {
        while (take != null) {
            // Starting playback mid-take can replace the provisional zero origin.
            takeStart = PlaybackEngine.takeStartSec()
            recordingPosition = PlaybackEngine.recordingPositionSec()
            delay(33)
        }
    }
    val positionState = remember(take) {
        derivedStateOf {
            val t = transportState.value
            timelinePositionSec(t.positionSec, t.playing, recordingPosition)
        }
    }

    val positionSec by positionState
    val takePosition by rememberUpdatedState(positionState.takeIf { take != null })
    fun maxScroll(): Float {
        val sessionEnd = ((lengthSec + 4.0) * pps).toFloat() - widthPx
        // Leave room ahead of a growing take so following can advance a page at a time.
        return max(sessionEnd, ((takePosition?.value ?: 0.0) * pps).toFloat())
    }
    fun clampScroll(x: Float) = x.coerceIn(0f, maxScroll())
    fun zoomAround(px: Float, factor: Float) {
        if (pps <= 0f) return
        pauseFollow()
        val sec = (px + scrollX) / pps
        pps = (pps * factor).coerceIn(MIN_PPS, MAX_PPS)
        scrollX = clampScroll(sec * pps - px)
    }

    // Fit the session when first shown
    LaunchedEffect(widthPx, lengthSec > 0) {
        if (pps == 0f && widthPx > 0f) pps = (widthPx / max(lengthSec, 8.0).toFloat() * 0.95f).coerceIn(MIN_PPS, MAX_PPS)
    }
    // Keep the playhead in view while playing. Scrolled or zoomed by hand,
    // the timeline stays put until play starts, a tap seeks, or it is left
    // alone a while (a moment, with the playhead in view)
    LaunchedEffect(take) {
        var wasPlaying = false
        snapshotFlow { (take != null || transportState.value.playing) to positionSec }.collect { (active, pos) ->
            if (active && !wasPlaying) followPausedAt = 0L
            wasPlaying = active
            if (active && drag == null && widthPx > 0f && pps > 0f) {
                val x = (pos * pps).toFloat() - scrollX
                val inView = x >= 0f && x <= widthPx * 0.92f
                if (followPausedAt != 0L) {
                    val idle = SystemClock.uptimeMillis() - followPausedAt
                    if (idle > FOLLOW_RESUME_MS || (inView && idle > FOLLOW_SETTLE_MS)) followPausedAt = 0L
                }
                if (!inView && followPausedAt == 0L) scrollX = clampScroll((pos * pps).toFloat() - widthPx * 0.08f)
            }
        }
    }
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)
    val laneColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.03f)
    val loopShade = MaterialTheme.colorScheme.primary.copy(alpha = if (loop.enabled) 0.10f else 0.04f)
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val playheadColor = MaterialTheme.colorScheme.onSurface

    fun step(): Double = RULER_STEPS.firstOrNull { it * pps >= with(density) { 56.dp.toPx() } } ?: RULER_STEPS.last()
    fun DrawScope.drawBeatGrid(ruler: Boolean) {
        val click = metronome ?: return
        val barColor = primary.copy(alpha = if (ruler) 0.8f else 0.24f)
        val beatColor = gridColor.copy(alpha = if (ruler) 0.4f else 0.1f)
        forEachBeatMark(click.bpm, click.beats, pps, scrollX, size.width, 10.dp.toPx()) { x, bar ->
            val top = if (ruler) size.height - (if (bar) 11.dp else 6.dp).toPx() else 0f
            drawLine(if (bar) barColor else beatColor, Offset(x, top), Offset(x, size.height), 1.dp.toPx())
        }
    }
    /** The loop range shown: being dragged, else set; start first. */
    fun loopRange(): Pair<Double, Double>? =
        (loopDrag ?: if (loop.hasRange) loop.startSec to loop.endSec else null)?.let { (a, b) -> min(a, b) to max(a, b) }
    fun DrawScope.drawLoop(top: Float, bottom: Float, color: Color) {
        loopRange()?.let { (a, b) ->
            val x0 = (a * pps).toFloat() - scrollX
            val x1 = (b * pps).toFloat() - scrollX
            drawRect(if (loopDrag != null) primary.copy(alpha = 0.25f) else color, Offset(x0, top), Size(x1 - x0, bottom - top))
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Ruler
        Row(Modifier.fillMaxWidth().height(RULER_HEIGHT)) {
            Row(Modifier.width(HEADER_WIDTH).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { zoomAround(widthPx / 2, 1f / 1.6f) }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.ZoomOut, contentDescription = "Zoom out", modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = { zoomAround(widthPx / 2, 1.6f) }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.ZoomIn, contentDescription = "Zoom in", modifier = Modifier.size(20.dp))
                }
            }
            Canvas(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            if (pps <= 0f) return@awaitEachGesture
                            fun sec(x: Float) = ((x + scrollX) / pps).toDouble().coerceIn(0.0, max(lengthSec, 0.0))
                            fun xAt(sec: Double) = (sec * pps).toFloat() - scrollX
                            down.consume()

                            val l = loop
                            val edge = if (!l.hasRange) null else loopEdgeAt(
                                down.position.x, xAt(l.startSec), xAt(l.endSec), size.width.toFloat(),
                                LOOP_HANDLE_WIDTH.toPx(), LOOP_HANDLE_SLOP.toPx(),
                            )
                            if (edge != null) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val (a, b) = dragLoopEdge(
                                    down, edge, l.startSec, l.endSec,
                                    xAt(if (edge == LoopEdge.START) l.startSec else l.endSec), ::sec,
                                ) { loopDrag = it }
                                controller.setLoopRange(a, b, turnOn = false)
                                loopDrag = null
                                return@awaitEachGesture
                            }

                            val start = sec(down.position.x)
                            if (awaitTapOrMove(down)) {
                                followPausedAt = 0L
                                controller.seek(start)
                                return@awaitEachGesture
                            }
                            loopDrag = start to start
                            while (true) {
                                val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) break
                                c.consume()
                                loopDrag = start to sec(c.position.x)
                            }
                            loopDrag?.let { (a, b) -> controller.setLoopRange(a, b) }
                            loopDrag = null
                        }
                    }
            ) {
                if (pps <= 0f) return@Canvas
                drawLoop(0f, size.height, primary.copy(alpha = if (loop.enabled) 0.3f else 0.12f))
                drawBeatGrid(ruler = true)
                val st = step()
                var t = (scrollX / pps / st).toInt() * st
                while ((t * pps).toFloat() - scrollX < size.width) {
                    val x = (t * pps).toFloat() - scrollX
                    if (x >= 0f) {
                        if (metronome == null) {
                            drawLine(gridColor.copy(alpha = 0.4f), Offset(x, size.height * 0.55f), Offset(x, size.height), 1.dp.toPx())
                        }
                        drawText(textMeasurer.measure(rulerLabel(t, st), labelStyle), topLeft = Offset(x + 3.dp.toPx(), 2.dp.toPx()))
                    }
                    t += st
                }
                val px = (positionSec * pps).toFloat() - scrollX
                if (px in 0f..size.width) {
                    val tri = Path().apply {
                        moveTo(px - 6.dp.toPx(), size.height - 9.dp.toPx())
                        lineTo(px + 6.dp.toPx(), size.height - 9.dp.toPx())
                        lineTo(px, size.height)
                        close()
                    }
                    drawPath(tri, playheadColor)
                }
                loopRange()?.let { (a, b) ->
                    val h = size.height - 6.dp.toPx()
                    drawLoopHandles(
                        (a * pps).toFloat() - scrollX, (b * pps).toFloat() - scrollX, 3.dp.toPx(), h,
                        primary.copy(alpha = if (loop.enabled || loopDrag != null) 1f else 0.55f), onPrimary,
                    )
                }
            }
        }
        Divider()

        val laneCount = tracks.size + if (take != null) 1 else 0
        Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            Row {
                Column(Modifier.width(HEADER_WIDTH)) {
                    tracks.forEach { t ->
                        LaneHeader(t, solo, controller, onOptions = { onOptions(t.slot) })
                    }
                    if (take != null) {
                        Row(Modifier.height(LANE_HEIGHT).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(RecordRed))
                            Spacer(Modifier.width(6.dp))
                            Text(take.name, style = MaterialTheme.typography.labelLarge, color = RecordRed)
                        }
                    }
                }
                Box(
                    Modifier
                        .weight(1f)
                        .height(LANE_HEIGHT * max(laneCount, 1))
                        .onSizeChanged { widthPx = it.width.toFloat() }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (pps <= 0f) return@awaitEachGesture
                                val lane = (down.position.y / laneHpx).toInt()
                                val hit = tracksNow.getOrNull(lane)
                                val downSec = ((down.position.x + scrollX) / pps).toDouble()
                                val onClip = hit != null && downSec >= hit.offsetSec && downSec <= hit.endSec
                                // 0 undecided, 1 scroll, 2 move clip, 3 pinch, 4 vertical: left to the parent
                                var mode = 0
                                var total = Offset.Zero
                                var snapped = hit?.offsetSec == 0.0
                                fun feelSnap() {
                                    val now = drag?.let { (slot, d) ->
                                        tracksNow.firstOrNull { it.slot == slot }?.let { draggedOffset(it, d) == 0.0 }
                                    } ?: false
                                    if (now && !snapped) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    snapped = now
                                }
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.isEmpty()) break
                                    if (pressed.size >= 2 && mode != 4) {
                                        if (mode == 2) drag = null
                                        mode = 3
                                        val centroid = event.calculateCentroid(useCurrent = false)
                                        zoomAround(centroid.x, event.calculateZoom())
                                        scrollX = clampScroll(scrollX - event.calculatePan().x)
                                        event.changes.forEach { it.consume() }
                                        continue
                                    }
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: continue
                                    val delta = change.positionChange()
                                    when (mode) {
                                        0 -> {
                                            total += delta
                                            if (total.getDistance() > viewConfiguration.touchSlop) {
                                                mode = when {
                                                    abs(total.y) > abs(total.x) -> 4
                                                    onClip -> 2
                                                    else -> 1
                                                }
                                                if (mode == 2) {
                                                    drag = hit!!.slot to (total.x / pps).toDouble()
                                                    feelSnap()
                                                }
                                                if (mode == 1) {
                                                    scrollX = clampScroll(scrollX - total.x)
                                                    pauseFollow()
                                                }
                                                if (mode != 4) change.consume()
                                            }
                                        }
                                        1 -> {
                                            scrollX = clampScroll(scrollX - delta.x)
                                            pauseFollow()
                                            change.consume()
                                        }
                                        2 -> {
                                            drag = drag?.let { it.first to it.second + delta.x / pps }
                                            feelSnap()
                                            change.consume()
                                        }
                                    }
                                }
                                when (mode) {
                                    0 -> {
                                        followPausedAt = 0L
                                        controller.seek(downSec.coerceAtLeast(0.0))
                                    }
                                    2 -> drag?.let { (slot, d) ->
                                        controller.track(slot)?.let { t -> controller.setOffset(slot, draggedOffset(t, d)) }
                                    }
                                }
                                drag = null
                            }
                        }
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        if (pps <= 0f) return@Canvas
                        drawLoop(0f, size.height, loopShade)
                        if (metronome != null) {
                            drawBeatGrid(ruler = false)
                        } else {
                            val st = step()
                            var g = (scrollX / pps / st).toInt() * st
                            while ((g * pps).toFloat() - scrollX < size.width) {
                                val x = (g * pps).toFloat() - scrollX
                                if (x >= 0f) drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), 1f)
                                g += st
                            }
                        }
                        loopRange()?.let { (a, b) ->
                            val edgeColor = primary.copy(alpha = if (loop.enabled || loopDrag != null) 0.6f else 0.25f)
                            val x0 = (a * pps).toFloat() - scrollX
                            val x1 = (b * pps).toFloat() - scrollX
                            drawLine(edgeColor, Offset(x0, 0f), Offset(x0, size.height), 1.dp.toPx())
                            drawLine(edgeColor, Offset(x1, 0f), Offset(x1, size.height), 1.dp.toPx())
                        }
                        tracks.forEachIndexed { i, t ->
                            val top = i * laneHpx
                            if (i % 2 == 1) drawRect(laneColor, Offset(0f, top), Size(size.width, laneHpx))
                            val dragged = drag?.takeIf { it.first == t.slot }
                            val offset = dragged?.let { draggedOffset(t, it.second) } ?: t.offsetSec
                            if (dragged != null && offset == 0.0) {
                                // The 0:00 mark the clip snapped to
                                val x = max(0f, -scrollX) + 1.dp.toPx()
                                drawLine(primary, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
                            }
                            drawClip(t, offset, top, laneHpx, pps, scrollX, isAudible(t, solo))
                            if (dragged != null) {
                                drawText(
                                    textMeasurer.measure(formatOffset(offset), labelStyle.copy(color = playheadColor)),
                                    topLeft = Offset(max(0f, (offset * pps).toFloat() - scrollX) + 4.dp.toPx(), top + 2.dp.toPx()),
                                )
                            }
                        }
                        // Edge times while the loop is set or resized
                        if (loopDrag != null) loopRange()?.let { (a, b) ->
                            val style = labelStyle.copy(color = primary)
                            val startLabel = textMeasurer.measure(formatTenths(a), style)
                            val endLabel = textMeasurer.measure(formatTenths(b), style)
                            val y = 1.dp.toPx()
                            drawText(startLabel, topLeft = Offset((a * pps).toFloat() - scrollX + 4.dp.toPx(), y))
                            drawText(endLabel, topLeft = Offset((b * pps).toFloat() - scrollX - endLabel.size.width - 4.dp.toPx(), y))
                        }
                    }
                    // Keep moving graphics separate from waveforms and the grid.
                    Canvas(Modifier.fillMaxSize()) {
                        if (pps <= 0f) return@Canvas
                        if (take != null) {
                            val top = tracks.size * laneHpx
                            val pos = positionSec
                            val start = if (takeStart.isNaN()) 0.0 else takeStart
                            val x0 = (start * pps).toFloat() - scrollX
                            val x1 = (pos * pps).toFloat() - scrollX
                            drawRoundRect(RecordRed.copy(alpha = 0.3f), Offset(x0, top + 6.dp.toPx()),
                                Size(max(x1 - x0, 2f), laneHpx - 12.dp.toPx()), CornerRadius(4.dp.toPx()))
                        }
                        val x = (positionSec * pps).toFloat() - scrollX
                        if (x in 0f..size.width) drawLine(playheadColor, Offset(x, 0f), Offset(x, size.height), 1.5.dp.toPx())
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawClip(
    track: SessionTrack,
    offsetSec: Double,
    top: Float,
    laneH: Float,
    pps: Float,
    scrollX: Float,
    audible: Boolean,
) {
    val color = kindColor(track.kind)
    val alpha = if (audible) 1f else 0.3f
    val pad = 5.dp.toPx()
    val x0 = (offsetSec * pps).toFloat() - scrollX
    val x1 = ((offsetSec + track.durationSec) * pps).toFloat() - scrollX
    if (x1 < 0f || x0 > size.width) return
    val h = laneH - 2 * pad
    drawRoundRect(color.copy(alpha = 0.16f * alpha), Offset(x0, top + pad), Size(x1 - x0, h), CornerRadius(5.dp.toPx()))
    drawRoundRect(color.copy(alpha = 0.7f * alpha), Offset(x0, top + pad), Size(x1 - x0, h), CornerRadius(5.dp.toPx()),
        style = Stroke(1.dp.toPx()))
    val peaks = track.tonePeaks
    if (peaks.isEmpty() || x1 - x0 < 1f) return
    val mid = top + laneH / 2
    val half = h / 2 - 2.dp.toPx()
    val stepPx = 2.dp.toPx().coerceAtLeast(2f)
    var x = max(x0, 0f)
    val end = min(x1, size.width)
    val waveColor = color.copy(alpha = 0.85f * alpha)
    while (x < end) {
        val idx = ((x - x0) / (x1 - x0) * peaks.size).toInt().coerceIn(0, peaks.size - 1)
        val p = peaks[idx].coerceIn(0f, 1f) * half
        drawLine(waveColor, Offset(x, mid - p - 0.5f), Offset(x, mid + p + 0.5f), stepPx * 0.6f)
        x += stepPx
    }
}

@Composable
private fun LaneHeader(track: SessionTrack, solo: Int?, controller: PlaybackController, onOptions: () -> Unit) {
    val audible = isAudible(track, solo)
    Row(
        Modifier.height(LANE_HEIGHT).fillMaxWidth().clickable(onClick = onOptions),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(3.dp).fillMaxHeight().padding(vertical = 6.dp).background(kindColor(track.kind).copy(alpha = if (audible) 1f else 0.3f)))
        Column(Modifier.weight(1f).padding(start = 7.dp).alpha(if (audible) 1f else 0.5f)) {
            Text(track.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.tone.label, style = MaterialTheme.typography.labelSmall, color = toneColor(track.tone))
        }
        Column(Modifier.padding(end = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            SmallToggle("M", track.muted, MuteColor, { controller.toggleMute(track.slot) }, size = 24)
            SmallToggle("S", solo == track.slot, SoloColor, { controller.toggleSolo(track.slot) }, size = 24)
        }
    }
}

// --- Pads ---

/** Tracks as pads: tap one to mute or unmute it. */
@Composable
internal fun PadsView(
    controller: PlaybackController,
    tracks: List<SessionTrack>,
    solo: Int?,
    take: TakeInProgress?,
    isRecording: Boolean,
    recordingSec: StateFlow<Double>,
    onOptions: (Int) -> Unit,
    onRecord: () -> Unit,
    onAdd: () -> Unit,
) {
    val transportState = controller.transport.collectAsState()
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 72.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(tracks, key = { it.slot }) { t ->
            Pad(t, solo, transportState, controller, onOptions = { onOptions(t.slot) })
        }
        item(key = "record") {
            RecordPad(take?.name ?: controller.nextTakeName(), isRecording, recordingSec, onRecord)
        }
        if (tracks.size < PlaybackEngine.MAX_TRACKS) {
            item(key = "add") { AddPad(onAdd) }
        }
    }
}

@Composable
private fun Pad(
    track: SessionTrack,
    solo: Int?,
    transportState: State<TransportState>,
    controller: PlaybackController,
    onOptions: () -> Unit,
) {
    val audible = isAudible(track, solo)
    val color = kindColor(track.kind)
    val shape = RoundedCornerShape(16.dp)
    Box(
        Modifier
            .aspectRatio(1.2f)
            .clip(shape)
            .background(color.copy(alpha = if (audible) 0.22f else 0.06f))
            .border(2.dp, color.copy(alpha = if (audible) 0.9f else 0.25f), shape)
            .clickable { controller.toggleMute(track.slot) }
    ) {
        // Waveform behind, with how far the playhead is through the clip
        Canvas(Modifier.fillMaxSize()) {
            val peaks = track.tonePeaks
            val mid = size.height * 0.62f
            val half = size.height * 0.2f
            if (peaks.isNotEmpty()) {
                val stepPx = 3.dp.toPx()
                var x = 0f
                while (x < size.width) {
                    val p = peaks[(x / size.width * peaks.size).toInt().coerceIn(0, peaks.size - 1)].coerceIn(0f, 1f) * half
                    drawLine(color.copy(alpha = if (audible) 0.35f else 0.12f), Offset(x, mid - p), Offset(x, mid + p), stepPx * 0.6f)
                    x += stepPx
                }
            }
            val t = transportState.value
            if (track.durationSec > 0) {
                val frac = ((t.positionSec - track.offsetSec) / track.durationSec).toFloat()
                if (frac in 0f..1f) {
                    val x = frac * size.width
                    drawLine(color.copy(alpha = if (audible) 1f else 0.4f), Offset(x, mid - half - 4.dp.toPx()), Offset(x, mid + half + 4.dp.toPx()), 2.dp.toPx())
                }
            }
        }
        Column(Modifier.fillMaxSize().padding(start = 12.dp, top = 10.dp, end = 4.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(track.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (audible) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        if (track.kind == TrackKind.BACKING) kindLabel(track.kind) else track.tone.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (track.kind == TrackKind.BACKING) MaterialTheme.colorScheme.onSurfaceVariant else toneColor(track.tone),
                    )
                }
                Icon(
                    Icons.Default.MoreVert, contentDescription = "Track options",
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onOptions).padding(6.dp).size(20.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        track.muted -> "Muted"
                        solo != null && solo != track.slot -> "Off: another is solo"
                        solo == track.slot -> "Solo"
                        else -> "On"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (audible) color else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                SmallToggle("S", solo == track.slot, SoloColor, { controller.toggleSolo(track.slot) }, size = 28)
                Spacer(Modifier.width(6.dp))
            }
        }
    }
}

@Composable
private fun RecordPad(name: String, isRecording: Boolean, recordingSec: StateFlow<Double>, onRecord: () -> Unit) {
    val sec by recordingSec.collectAsState()
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .aspectRatio(1.2f)
            .clip(shape)
            .background(RecordRed.copy(alpha = if (isRecording) 0.25f else 0.06f))
            .border(2.dp, RecordRed.copy(alpha = if (isRecording) 1f else 0.5f), shape)
            .clickable(onClick = onRecord),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(if (isRecording) Icons.Default.Stop else Icons.Default.FiberManualRecord, contentDescription = null,
            tint = RecordRed, modifier = Modifier.size(36.dp))
        Text(if (isRecording) "Stop $name" else "Record $name", style = MaterialTheme.typography.titleSmall)
        if (isRecording) Text(formatTime(sec), style = MaterialTheme.typography.labelMedium, color = RecordRed)
    }
}

@Composable
private fun AddPad(onAdd: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .aspectRatio(1.2f)
            .clip(shape)
            .border(2.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f), shape)
            .clickable(onClick = onAdd),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Default.Add, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
        Text("Add track", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}


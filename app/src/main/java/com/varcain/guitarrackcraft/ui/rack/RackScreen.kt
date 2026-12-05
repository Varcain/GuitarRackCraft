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

package com.varcain.guitarrackcraft.ui.rack

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.zIndex
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.lifecycle.viewmodel.compose.viewModel
import com.varcain.guitarrackcraft.engine.AudioSettingsManager
import com.varcain.guitarrackcraft.engine.RackManager
import com.varcain.guitarrackcraft.engine.X11Bridge
import com.varcain.guitarrackcraft.engine.PluginInfo
import com.varcain.guitarrackcraft.engine.UiType
import com.varcain.guitarrackcraft.ui.modgui.InlineModguiView
import com.varcain.guitarrackcraft.ui.x11.PluginX11UiView
import com.varcain.guitarrackcraft.ui.x11.X11DisplayManager
import android.net.Uri
import com.varcain.guitarrackcraft.BuildConfig
import com.varcain.guitarrackcraft.engine.RecordingEntry
import com.varcain.guitarrackcraft.engine.RecordingManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.withFrameNanos
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.spring
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll

/**
 * Compute the vertical graphicsLayer translation that keeps the zoomed-out rack
 * framed inside the viewport at any scroll position (and seamlessly continuous
 * across the transition where the scaled rack fits inside the viewport).
 */
private fun computeZoomTranslationY(
    scrollY: Float,
    contentHeight: Float,
    viewportHeight: Float,
    scale: Float
): Float {
    if (contentHeight <= viewportHeight || scale >= 1f) return 0f
    val scaledHeight = contentHeight * scale
    if (scaledHeight <= viewportHeight) return scrollY
    val maxScroll = (contentHeight - viewportHeight).coerceAtLeast(1f)
    return (scrollY / maxScroll) * contentHeight * (1f - scale)
}

/**
 * Item positions for drag-drop: unscaled (top in plugin-list px, height px) per plugin index.
 * Finger coordinates are tracked in viewport space and mapped into unscaled content space
 * through the inverse zoom transform so dragging stays 1:1 under the finger across zoom-out
 * and edge auto-scroll.
 */
private class ScrollableDragDropState(
    private val itemPositions: MutableList<Pair<Int, Int>>,
    private val pluginListTop: () -> Float,
    private val onMove: (from: Int, to: Int, displacedOffsetPx: Float) -> Unit
) {
    var draggedIndex by mutableStateOf<Int?>(null)
        private set
    var draggedOffset by mutableFloatStateOf(0f)
        private set
    var fingerScreenY by mutableFloatStateOf(0f)
        private set

    private var grabOffsetInItem = 0f
    private var originalIndex = -1

    private fun screenToContentY(
        screenY: Float,
        scrollY: Float,
        scale: Float,
        zoomTranslationY: Float
    ): Float {
        val safeScale = scale.coerceAtLeast(0.1f)
        return (screenY + scrollY - zoomTranslationY) / safeScale
    }

    fun onDragStart(
        screenY: Float,
        scrollY: Float,
        scale: Float,
        zoomTranslationY: Float
    ) {
        val listTop = pluginListTop()
        val contentY = screenToContentY(screenY, scrollY, scale, zoomTranslationY)
        val yInList = (contentY - listTop).toInt()
        val idx = itemPositions.indexOfFirst { (top, h) -> h > 0 && yInList in top until (top + h) }
        if (idx < 0) return
        draggedIndex = idx
        originalIndex = idx
        fingerScreenY = screenY
        grabOffsetInItem = (contentY - listTop) - itemPositions[idx].first
        draggedOffset = 0f
    }

    fun onDragTo(
        screenY: Float,
        scrollY: Float,
        scale: Float,
        zoomTranslationY: Float
    ) {
        fingerScreenY = screenY
        updatePosition(scrollY, scale, zoomTranslationY)
    }

    fun updatePosition(
        scrollY: Float,
        scale: Float,
        zoomTranslationY: Float
    ) {
        var dragged = draggedIndex ?: return
        if (dragged >= itemPositions.size) return

        val listTop = pluginListTop()
        val fingerInList = screenToContentY(fingerScreenY, scrollY, scale, zoomTranslationY) - listTop
        val desiredTop = fingerInList - grabOffsetInItem

        // Update itemPositions synchronously on each swap so high-rate touch events
        // never read stale pre-layout positions before the next Compose layout pass.
        while (true) {
            val (draggedTop, draggedHeight) = itemPositions[dragged]
            val draggedCenter = desiredTop + draggedHeight / 2f

            val below = if (dragged + 1 < itemPositions.size) dragged + 1 else null
            val above = if (dragged - 1 >= 0) dragged - 1 else null
            val targetIndex = when {
                below != null && draggedCenter > itemPositions[below].first + itemPositions[below].second / 2f -> below
                above != null && draggedCenter < itemPositions[above].first + itemPositions[above].second / 2f -> above
                else -> null
            } ?: break

            val (targetTop, targetHeight) = itemPositions[targetIndex]
            val newDisplacedTop: Int
            if (targetIndex > dragged) {
                val gap = targetTop - (draggedTop + draggedHeight)
                newDisplacedTop = draggedTop
                itemPositions[dragged] = newDisplacedTop to targetHeight
                itemPositions[targetIndex] = (draggedTop + targetHeight + gap) to draggedHeight
            } else {
                val gap = draggedTop - (targetTop + targetHeight)
                newDisplacedTop = targetTop + draggedHeight + gap
                itemPositions[targetIndex] = targetTop to draggedHeight
                itemPositions[dragged] = newDisplacedTop to targetHeight
            }
            val displacedOffsetPx = (targetTop - newDisplacedTop).toFloat()
            onMove(dragged, targetIndex, displacedOffsetPx)
            dragged = targetIndex
            draggedIndex = targetIndex
        }

        draggedOffset = desiredTop - itemPositions[dragged].first
    }

    fun onDragEnd(): Pair<Int, Int>? {
        val result = draggedIndex?.let { current ->
            if (originalIndex != current) Pair(originalIndex, current) else null
        }
        draggedIndex = null
        draggedOffset = 0f
        originalIndex = -1
        return result
    }

    fun onDragCancel() {
        draggedIndex = null
        draggedOffset = 0f
        originalIndex = -1
    }
}

@Composable
private fun rememberScrollableDragDropState(
    itemPositions: MutableList<Pair<Int, Int>>,
    pluginListTop: () -> Float,
    onMove: (from: Int, to: Int, displacedOffsetPx: Float) -> Unit
): ScrollableDragDropState {
    return remember(itemPositions, pluginListTop, onMove) {
        ScrollableDragDropState(itemPositions, pluginListTop, onMove)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun RackScreen(
    isVisible: Boolean = true,
    onNavigateToBrowser: () -> Unit,
    onNavigateToSettings: () -> Unit = {},
    onNavigateToRecordings: () -> Unit = {},
    onNavigateToTone3000: (String?, String?, String?, Int, String?) -> Unit = { _, _, _, _, _ -> },
    onNavigateToVstManager: () -> Unit = {},
    onReplacePlugin: (Int) -> Unit = {},
    viewModel: RackViewModel = viewModel()
) {
    // Refresh rack state when screen becomes visible (e.g. returning from browser)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshRack()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val context = LocalContext.current
    var currentBufferSize by remember { mutableIntStateOf(AudioSettingsManager.getBufferSize(context)) }

    // Refresh when navigating back to this screen (isVisible changes to true)
    LaunchedEffect(isVisible) {
        if (isVisible) {
            viewModel.refreshRack()
            currentBufferSize = AudioSettingsManager.getBufferSize(context)
        }
    }

    val isEngineRunning by viewModel.isEngineRunning.collectAsState()
    val latencyMs by viewModel.latencyMs.collectAsState()
    val inputLevel by viewModel.inputLevel.collectAsState()
    val outputLevel by viewModel.outputLevel.collectAsState()
    val cpuLoad by viewModel.cpuLoad.collectAsState()
    val xRunCount by viewModel.xRunCount.collectAsState()
    val inputClipping by viewModel.inputClipping.collectAsState()
    val outputClipping by viewModel.outputClipping.collectAsState()
    val rackPlugins by viewModel.rackPlugins.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val presetMessage by viewModel.presetMessage.collectAsState()
    val blockingOperation by viewModel.blockingOperation.collectAsState()

    val wavLoaded by viewModel.wavLoaded.collectAsState()
    val wavDurationSec by viewModel.wavDurationSec.collectAsState()
    val wavPositionSec by viewModel.wavPositionSec.collectAsState()
    val isWavPlaying by viewModel.isWavPlaying.collectAsState()
    val loadedFileName by viewModel.loadedFileName.collectAsState()
    val wavRepeat by viewModel.wavRepeat.collectAsState()
    val wavProcessEffects by viewModel.wavProcessEffects.collectAsState()

    val isRecording by viewModel.isRecording.collectAsState()
    val recordingDurationSec by viewModel.recordingDurationSec.collectAsState()

    var showWavDialog by rememberSaveable { mutableStateOf(false) }

    // Fullscreen state
    var fullscreenPluginIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var fullscreenPluginWidth by rememberSaveable { mutableIntStateOf(0) }
    var fullscreenPluginHeight by rememberSaveable { mutableIntStateOf(0) }
    val isFullscreenActive = fullscreenPluginIndex != null

    // Orientation handling for fullscreen
    val activity = context as? Activity
    LaunchedEffect(fullscreenPluginIndex) {
        if (fullscreenPluginIndex != null && fullscreenPluginWidth > 0 && fullscreenPluginHeight > 0) {
            if (fullscreenPluginWidth > fullscreenPluginHeight * 1.3) {
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
            }
        } else if (fullscreenPluginIndex == null) {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }
    DisposableEffect(Unit) {
        onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
    }
    BackHandler(enabled = isFullscreenActive) {
        fullscreenPluginIndex = null
    }
    BackHandler(enabled = blockingOperation != null) { }

    val scope = rememberCoroutineScope()
    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { selectedUri ->
            scope.launch {
                val fileName = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.query(selectedUri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { if (it.moveToFirst()) it.getString(0) else null }
                    }.getOrNull()
                } ?: selectedUri.lastPathSegment ?: "audio"
                viewModel.loadAudio(selectedUri, fileName)
            }
        }
    }

    // Poll WAV position and handle repeat
    LaunchedEffect(wavLoaded) {
        while (wavLoaded) {
            viewModel.updateWavPosition()
            delay(200)
        }
    }
    LaunchedEffect(isWavPlaying, wavRepeat, wavPositionSec, wavDurationSec) {
        if (!isWavPlaying && wavRepeat && wavLoaded && wavDurationSec > 0 && wavPositionSec >= wavDurationSec - 0.3) {
            viewModel.wavRestart()
        }
    }

    var showPresetSheet by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(presetMessage) {
        presetMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearPresetMessage()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
            if (isFullscreenActive) return@Scaffold
            val statusText = if (isEngineRunning) {
                var s = "Running · %.1f ms · CPU %.0f%%".format(latencyMs, cpuLoad * 100f)
                if (xRunCount > 0) s += " · XRuns $xRunCount"
                if (inputClipping || outputClipping) s += " · Clip!"
                s
            } else "Stopped"
            val statusColor = if (inputClipping || outputClipping)
                MaterialTheme.colorScheme.error
            else
                MaterialTheme.colorScheme.onSurfaceVariant

            val cutoutPadding = WindowInsets.displayCutout.asPaddingValues()
            val cutoutTop = cutoutPadding.calculateTopPadding()

            // Get actual cutout bounds to center VU meters in each half
            val view = LocalView.current
            val density = LocalDensity.current
            val displayCutout = view.rootWindowInsets?.displayCutout
            val screenWidthPx = view.width.toFloat()
            // Find the cutout center zone (left edge to right edge) with generous padding
            val cutoutCenterStartDp: Dp
            val cutoutCenterEndDp: Dp
            if (displayCutout != null && displayCutout.boundingRects.isNotEmpty()) {
                val topCutout = displayCutout.boundingRects.firstOrNull { it.top == 0 }
                    ?: displayCutout.boundingRects[0]
                val extraPadding = with(density) { 4.dp.toPx() }
                cutoutCenterStartDp = with(density) { (topCutout.left - extraPadding).coerceAtLeast(0f).toDp() }
                cutoutCenterEndDp = with(density) { (screenWidthPx - topCutout.right - extraPadding).coerceAtLeast(0f).toDp() }
            } else {
                cutoutCenterStartDp = 0.dp
                cutoutCenterEndDp = 0.dp
            }

            Surface(
                tonalElevation = 3.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // VU meters row — sits inside the cutout/status bar area
                    if (isEngineRunning) {
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(cutoutTop)
                        ) {
                            val halfWidth = minOf(cutoutCenterStartDp, cutoutCenterEndDp)
                            val meterWidth = halfWidth * 0.8f

                            Row(
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // In VU meter — centered in left half
                                Box(
                                    modifier = Modifier.width(halfWidth),
                                    contentAlignment = Alignment.Center
                                ) {
                                    VuMeter(
                                        modifier = Modifier.width(meterWidth),
                                        label = "In",
                                        level = inputLevel,
                                        clipping = inputClipping,
                                        onClippingTap = { viewModel.resetClipping() }
                                    )
                                }
                                // Out VU meter — centered in right half
                                Box(
                                    modifier = Modifier.width(halfWidth),
                                    contentAlignment = Alignment.Center
                                ) {
                                    VuMeter(
                                        modifier = Modifier.width(meterWidth),
                                        label = "Out",
                                        level = outputLevel,
                                        clipping = outputClipping,
                                        onClippingTap = { viewModel.resetClipping() }
                                    )
                                }
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.height(cutoutTop))
                    }

                    // Status row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = statusColor,
                            modifier = Modifier
                                .weight(1f)
                                .clickable(enabled = inputClipping || outputClipping) {
                                    viewModel.resetClipping()
                                }
                        )
                        // Quick buffer size selector
                        val bufferLabel = AudioSettingsManager.BUFFER_SIZE_OPTIONS
                            .find { it.first == currentBufferSize }?.second ?: "Auto"
                        Box {
                            var showBufferMenu by remember { mutableStateOf(false) }
                            Row(
                                modifier = Modifier
                                    .clickable { showBufferMenu = true }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Buffer:",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = bufferLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            DropdownMenu(
                                expanded = showBufferMenu,
                                onDismissRequest = { showBufferMenu = false }
                            ) {
                                AudioSettingsManager.BUFFER_SIZE_OPTIONS.forEach { (size, label) ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                label,
                                                fontWeight = if (size == currentBufferSize) FontWeight.Bold else FontWeight.Normal
                                            )
                                        },
                                        onClick = {
                                            showBufferMenu = false
                                            if (size != currentBufferSize) {
                                                currentBufferSize = size
                                                AudioSettingsManager.setBufferSize(context, size)
                                                viewModel.restartEngine(context)
                                            }
                                        }
                                    )
                                }
                            }
                        }
                        Box {
                            var showOverflowMenu by remember { mutableStateOf(false) }
                            var showAboutDialog by remember { mutableStateOf(false) }
                            IconButton(
                                onClick = { showOverflowMenu = true },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = "More options",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Settings") },
                                    onClick = {
                                        showOverflowMenu = false
                                        onNavigateToSettings()
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Settings,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Recordings") },
                                    onClick = {
                                        showOverflowMenu = false
                                        onNavigateToRecordings()
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Album,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("TONE3000") },
                                    onClick = {
                                        showOverflowMenu = false
                                        onNavigateToTone3000(null, null, null, -1, null)
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Cloud,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                )
                                if (com.varcain.guitarrackcraft.BuildConfig.HAS_VST_HOST) {
                                    DropdownMenuItem(
                                        text = { Text("Manage VST") },
                                        onClick = {
                                            showOverflowMenu = false
                                            onNavigateToVstManager()
                                        },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.Extension,
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("About") },
                                    onClick = {
                                        showOverflowMenu = false
                                        showAboutDialog = true
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Info,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                )
                            }
                            if (showAboutDialog) {
                                AboutDialog(
                                    onDismiss = { showAboutDialog = false }
                                )
                            }
                        }
                    }
                }
            }
        },
            bottomBar = {
            if (isFullscreenActive) return@Scaffold
            Column {
                if (wavLoaded) {
                    WavPlaybackBar(
                        fileName = loadedFileName,
                        positionSec = wavPositionSec,
                        durationSec = wavDurationSec,
                        isPlaying = isWavPlaying,
                        repeat = wavRepeat,
                        onPlayPause = {
                            if (isWavPlaying) viewModel.wavPause() else viewModel.wavPlay()
                        },
                        onRestart = { viewModel.wavRestart() },
                        onStop = {
                            viewModel.wavPause()
                            viewModel.wavSeek(0.0)
                        },
                        onToggleRepeat = { viewModel.wavToggleRepeat() },
                        onSeek = { viewModel.wavSeek(it) },
                        onClose = { viewModel.unloadWav() }
                    )
                }
                RackBottomBar(
                    isEngineRunning = isEngineRunning,
                    onToggleEngine = {
                        if (isEngineRunning) viewModel.stopEngine() else viewModel.restartEngine(context)
                    },
                    onAddPlugin = onNavigateToBrowser,
                    onOpenPresets = {
                        viewModel.refreshPresets(context)
                        showPresetSheet = true
                    },
                    isRecording = isRecording,
                    recordingDurationSec = recordingDurationSec,
                    onToggleRecording = { viewModel.toggleRecording(context) },
                    onOpenWav = { showWavDialog = true }
                )
            }
            }
        ) { padding ->

    // Preset bottom sheet
    if (showPresetSheet) {
        PresetBottomSheet(
            viewModel = viewModel,
            onDismiss = { showPresetSheet = false }
        )
    }

    // WAV load dialog
    var showRecordingPicker by remember { mutableStateOf(false) }
    if (showWavDialog) {
        WavLoadDialog(
            isEngineRunning = isEngineRunning,
            wavLoaded = wavLoaded,
            fileName = loadedFileName,
            positionSec = wavPositionSec,
            durationSec = wavDurationSec,
            isPlaying = isWavPlaying,
            repeat = wavRepeat,
            // Ogg files are often typed application/ogg
            onLoadAudio = { audioPickerLauncher.launch(arrayOf("audio/*", "application/ogg")) },
            onLoadRecordings = { showRecordingPicker = true },
            onPlayPause = { if (isWavPlaying) viewModel.wavPause() else viewModel.wavPlay() },
            onRestart = { viewModel.wavRestart() },
            onStop = { viewModel.wavPause(); viewModel.wavSeek(0.0) },
            onToggleRepeat = { viewModel.wavToggleRepeat() },
            onSeek = { viewModel.wavSeek(it) },
            onClose = { viewModel.unloadWav() },
            processEffects = wavProcessEffects,
            onToggleProcessEffects = { viewModel.wavToggleProcessEffects() },
            onDismiss = { showWavDialog = false }
        )
    }
    if (showRecordingPicker) {
        RecordingPickerDialog(
            onPickRecording = { path, isRaw ->
                viewModel.setWavProcessEffects(isRaw)
                viewModel.loadWav(path, java.io.File(path).name)
                showRecordingPicker = false
            },
            onDismiss = { showRecordingPicker = false }
        )
    }
        // Drag-reorder state — use scrollable Column so all plugin cards stay in composition (no re-render when scrolling)
        val localPlugins = remember { mutableStateOf(rackPlugins.toMutableStateList()) }
        val scrollState = rememberScrollState()
        val viewportHeightPxState = remember { mutableFloatStateOf(0f) }
        val contentHeightPxState = remember { mutableFloatStateOf(0f) }
        val pluginListTopInContent = remember { mutableFloatStateOf(0f) }
        val itemPositions = remember { mutableStateListOf<Pair<Int, Int>>() }
        val swapOffsets = remember { mutableStateMapOf<Long, Float>() }
        val swapAnimTriggers = remember { mutableStateMapOf<Long, Int>() }
        val dragDropState = rememberScrollableDragDropState(
            itemPositions = itemPositions,
            pluginListTop = { pluginListTopInContent.floatValue },
            onMove = { from, to, displacedOffsetPx ->
                val list = localPlugins.value
                if (from in list.indices && to in list.indices) {
                    val displaced = list[to]
                    if (displacedOffsetPx != 0f) {
                        swapOffsets[displaced.instanceId] = displacedOffsetPx
                        swapAnimTriggers[displaced.instanceId] =
                            (swapAnimTriggers[displaced.instanceId] ?: 0) + 1
                    }
                    val item = list.removeAt(from)
                    list.add(to, item)
                }
            }
        )
        // Sync from viewmodel only when not dragging
        LaunchedEffect(rackPlugins, dragDropState.draggedIndex) {
            if (dragDropState.draggedIndex == null) {
                localPlugins.value = rackPlugins.toMutableStateList()
                swapOffsets.clear()
                swapAnimTriggers.clear()
            }
        }
        // Keep positions list size in sync with plugin count (so onGloballyPositioned can set itemPositions[index])
        val pluginCount = localPlugins.value.size
        if (itemPositions.size < pluginCount) {
            repeat(pluginCount - itemPositions.size) { itemPositions.add(0 to 0) }
        } else if (itemPositions.size > pluginCount) {
            repeat(itemPositions.size - pluginCount) { itemPositions.removeAt(itemPositions.size - 1) }
        }

        val isDragging = dragDropState.draggedIndex != null
        val listScaleState = animateFloatAsState(
            targetValue = if (isDragging) 0.7f else 1f,
            animationSpec = tween(durationMillis = 250),
            label = "rackZoom"
        )
        val listScale = listScaleState.value
        val rackDensity = LocalDensity.current
        val edgeZonePx = remember(rackDensity) { with(rackDensity) { 80.dp.toPx() } }
        val maxAutoScrollSpeedPx = remember(rackDensity) { with(rackDensity) { 650.dp.toPx() } }

        // Keep the dragged card pinned under the finger while zoom animates and
        // smoothly auto-scroll when dragging near the top or bottom viewport edge.
        LaunchedEffect(isDragging) {
            if (!isDragging) return@LaunchedEffect
            var lastFrameNs = 0L
            var scrollRemainder = 0f
            while (isActive) {
                withFrameNanos { frameNs ->
                    val dtSec = if (lastFrameNs == 0L) 0f
                        else ((frameNs - lastFrameNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    lastFrameNs = frameNs

                    val vpH = viewportHeightPxState.floatValue
                    val contentH = contentHeightPxState.floatValue
                    val scale = listScaleState.value

                    if (dtSec > 0f && vpH > 0f && contentH * scale > vpH && scrollState.maxValue > 0) {
                        val edgeZone = minOf(edgeZonePx, vpH * 0.18f)
                        val fingerY = dragDropState.fingerScreenY
                        val scrollDelta = when {
                            fingerY < edgeZone -> {
                                val factor = ((edgeZone - fingerY) / edgeZone).coerceIn(0f, 1f)
                                -maxAutoScrollSpeedPx * factor * factor * dtSec
                            }
                            fingerY > vpH - edgeZone -> {
                                val factor = ((fingerY - (vpH - edgeZone)) / edgeZone).coerceIn(0f, 1f)
                                maxAutoScrollSpeedPx * factor * factor * dtSec
                            }
                            else -> 0f
                        }
                        if (scrollDelta != 0f) {
                            scrollRemainder += scrollDelta
                            val intDelta = scrollRemainder.toInt()
                            if (intDelta != 0) {
                                scrollRemainder -= intDelta
                                val clamped = (scrollState.value + intDelta).coerceIn(0, scrollState.maxValue)
                                if (clamped != scrollState.value) {
                                    scrollState.dispatchRawDelta((clamped - scrollState.value).toFloat())
                                }
                            }
                        } else {
                            scrollRemainder = 0f
                        }
                    }

                    val scrollY = scrollState.value.toFloat()
                    val ty = computeZoomTranslationY(scrollY, contentH, vpH, scale)
                    dragDropState.updatePosition(scrollY, scale, ty)
                }
            }
        }

        // Block scroll dispatching while a drag is active
        val dragScrollBlocker = remember {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    return if (dragDropState.draggedIndex != null) available else Offset.Zero
                }
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (isFullscreenActive) PaddingValues(0.dp) else padding)
        ) {
            val viewportHeight = maxHeight
            viewportHeightPxState.floatValue = constraints.maxHeight.toFloat()
            val zoomTranslationY = computeZoomTranslationY(
                scrollY = scrollState.value.toFloat(),
                contentHeight = contentHeightPxState.floatValue,
                viewportHeight = viewportHeightPxState.floatValue,
                scale = listScale
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (isFullscreenActive) Modifier else Modifier.nestedScroll(dragScrollBlocker))
                    .then(if (isFullscreenActive) Modifier else Modifier.verticalScroll(scrollState))
                    .then(if (isFullscreenActive) Modifier else Modifier.pointerInput(Unit) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { offset ->
                            val scrollY = scrollState.value.toFloat()
                            val scale = listScaleState.value
                            val ty = computeZoomTranslationY(
                                scrollY,
                                contentHeightPxState.floatValue,
                                viewportHeightPxState.floatValue,
                                scale
                            )
                            // pointerInput is inner to verticalScroll, so offset.y = screenY + scrollY
                            dragDropState.onDragStart(offset.y - scrollY, scrollY, scale, ty)
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val scrollY = scrollState.value.toFloat()
                            val scale = listScaleState.value
                            val ty = computeZoomTranslationY(
                                scrollY,
                                contentHeightPxState.floatValue,
                                viewportHeightPxState.floatValue,
                                scale
                            )
                            dragDropState.onDragTo(change.position.y - scrollY, scrollY, scale, ty)
                        },
                        onDragEnd = {
                            dragDropState.onDragEnd()?.let { (from, to) ->
                                viewModel.reorderPlugins(from, to)
                            }
                        },
                        onDragCancel = {
                            dragDropState.onDragCancel()
                        }
                    )
                })
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .wrapContentHeight()
                        .onGloballyPositioned { coords ->
                            contentHeightPxState.floatValue = coords.size.height.toFloat()
                        }
                        .graphicsLayer {
                            scaleX = listScale
                            scaleY = listScale
                            translationY = zoomTranslationY
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
                        }
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .wrapContentHeight()
                    ) {
            if (!isFullscreenActive) {
            Spacer(modifier = Modifier.height(16.dp))
            if (!isEngineRunning) {
                val bannerText = buildAnnotatedString {
                    append("Engine not running, tap ")
                    appendInlineContent("playIcon", "[>]")
                    append(" Play to start the engine")
                }
                val bannerInlineContent = mapOf(
                    "playIcon" to InlineTextContent(
                        Placeholder(
                            width = 18.sp,
                            height = 18.sp,
                            placeholderVerticalAlign = PlaceholderVerticalAlign.Center
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                )
                Card(
                    onClick = { viewModel.restartEngine(context) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Text(
                        text = bannerText,
                        inlineContent = bannerInlineContent,
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
            errorMessage?.let { error ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = error,
                            modifier = Modifier.weight(1f),
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        IconButton(onClick = { viewModel.clearError() }) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Dismiss",
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
            if (localPlugins.value.isEmpty()) {
                EmptyRackPlaceholder(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp)
                )
            }
            } // end !isFullscreenActive
            if (localPlugins.value.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (isFullscreenActive) Modifier.fillMaxHeight() else Modifier)
                        .onGloballyPositioned { coords ->
                            pluginListTopInContent.floatValue = coords.positionInParent().y
                        },
                    verticalArrangement = if (isFullscreenActive) Arrangement.Top else Arrangement.spacedBy(8.dp)
                ) {
                    localPlugins.value.forEachIndexed { index, plugin ->
                        key(plugin.instanceId) {
                        val isDragged = dragDropState.draggedIndex == index
                        val nativeIndex = plugin.index
                        val isThisPluginFullscreen = fullscreenPluginIndex == nativeIndex
                        val hideThisPlugin = isFullscreenActive && !isThisPluginFullscreen

                        // Displacement animation for non-dragged items during reorder
                        val offsetAnim = remember { Animatable(0f) }
                        val swapTrigger = swapAnimTriggers[plugin.instanceId] ?: 0
                        LaunchedEffect(swapTrigger) {
                            if (swapTrigger > 0) {
                                val target = swapOffsets[plugin.instanceId] ?: 0f
                                if (target != 0f) {
                                    offsetAnim.snapTo(target)
                                    swapOffsets.remove(plugin.instanceId)
                                    offsetAnim.animateTo(
                                        0f,
                                        spring(dampingRatio = 0.8f, stiffness = 800f)
                                    )
                                }
                            }
                        }
                        val rawDisplacement = swapOffsets[plugin.instanceId] ?: 0f
                        val displacementOffset =
                            if (rawDisplacement != 0f) rawDisplacement else offsetAnim.value

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (isThisPluginFullscreen) Modifier.fillMaxHeight() else Modifier)
                                .then(if (hideThisPlugin) Modifier.height(0.dp) else Modifier)
                                .onGloballyPositioned { coords ->
                                    if (index < itemPositions.size && dragDropState.draggedIndex == null) {
                                        // Pure unscaled layout coords inside the plugin list Column,
                                        // unaffected by graphicsLayer zoom or scrollState.
                                        itemPositions[index] = coords.positionInParent().y.toInt() to coords.size.height
                                    }
                                }
                        ) {
                            PluginCard(
                                plugin = plugin,
                                pluginIndex = nativeIndex,
                                viewModel = viewModel,
                                onRemove = { viewModel.removePlugin(nativeIndex) },
                                onReplace = { onReplacePlugin(nativeIndex) },
                                isFullscreen = isThisPluginFullscreen,
                                isAnyPluginFullscreen = isFullscreenActive,
                                isRackVisible = isVisible,
                                screenHeight = viewportHeight,
                                onOpenFullscreen = { pluginIdx, _, w, h ->
                                    fullscreenPluginWidth = w
                                    fullscreenPluginHeight = h
                                    fullscreenPluginIndex = pluginIdx
                                },
                                onExitFullscreen = {
                                    fullscreenPluginIndex = null
                                },
                                onNavigateToTone3000 = onNavigateToTone3000,
                                modifier = Modifier
                                    .then(if (isThisPluginFullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                                    .zIndex(if (isDragged) 1f else 0f)
                                    .graphicsLayer {
                                        translationY = if (isDragged) dragDropState.draggedOffset
                                            else displacementOffset
                                        scaleX = if (isDragged) 1.05f else 1f
                                        scaleY = if (isDragged) 1.05f else 1f
                                        shadowElevation = if (isDragged) 16f else 0f
                                    }
                            )
                        }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            }
        }
        }
        blockingOperation?.let { label ->
            BlockingOperationOverlay(label = label)
        }
    }
}


@Composable
private fun BlockingOperationOverlay(label: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(100f)
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Surface(
            tonalElevation = 8.dp,
            shadowElevation = 8.dp,
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(strokeWidth = 3.dp)
                Text(
                    text = "$label...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun EmptyRackPlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "No plugins in rack",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = "Tap + to add plugins",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun defaultScaleForAspectRatio(width: Int, height: Int): Float =
    if (width >= height) 1.0f else 0.4f

/** Fixed height for the X11 plugin viewport so the X server root window matches the plugin box (not full screen). */
private val x11ViewportHeight = 360.dp

@Composable
private fun ResizeHandle(
    currentScale: Float,
    onScaleChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val scaleState = rememberUpdatedState(currentScale)
    val callbackState = rememberUpdatedState(onScaleChange)
    Box(
        modifier = modifier
            .width(48.dp)
            .height(20.dp)
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    val scaleDelta = dragAmount.y / (300.dp.toPx())
                    val newScale = (scaleState.value + scaleDelta).coerceIn(0.3f, 1f)
                    callbackState.value(newScale)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.width(24.dp).height(10.dp)) {
            val strokeWidth = 1.5.dp.toPx()
            val color = Color.Gray.copy(alpha = 0.7f)
            val gap = size.height / 4f
            for (i in 0..2) {
                val y = gap + i * gap
                drawLine(
                    color = color,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = strokeWidth
                )
            }
        }
    }
}

@Composable
private fun VuMeter(
    modifier: Modifier = Modifier,
    label: String,
    level: Float,
    clipping: Boolean,
    onClippingTap: () -> Unit
) {
    val barHeight = 6.dp
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val green = Color(0xFF4CAF50)
    val yellow = Color(0xFFFFC107)
    val red = Color(0xFFF44336)
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(barHeight)
                    .clip(RoundedCornerShape(4.dp))
                    .background(trackColor)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(level.coerceIn(0f, 1f))
                        .background(
                            brush = Brush.horizontalGradient(
                                colors = listOf(green, yellow, red),
                                startX = 0f,
                                endX = 500f
                            ),
                            shape = RoundedCornerShape(4.dp)
                        )
                )
            }
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(
                        if (clipping) red
                        else MaterialTheme.colorScheme.surfaceVariant
                    )
                    .clickable(onClick = onClippingTap),
                contentAlignment = Alignment.Center
            ) { }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginCard(
    plugin: RackPlugin,
    pluginIndex: Int,
    viewModel: RackViewModel,
    onRemove: () -> Unit,
    onReplace: () -> Unit = {},
    isFullscreen: Boolean = false,
    isAnyPluginFullscreen: Boolean = false,
    isRackVisible: Boolean = true,
    screenHeight: Dp = 0.dp,
    onOpenFullscreen: (pluginIndex: Int, uiType: UiType, width: Int, height: Int) -> Unit = { _, _, _, _ -> },
    onExitFullscreen: () -> Unit = {},
    onNavigateToTone3000: (String?, String?, String?, Int, String?) -> Unit = { _, _, _, _, _ -> },
    modifier: Modifier = Modifier.fillMaxWidth()
) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    val pluginInfo = remember(pluginIndex) { RackManager.getRackPluginInfo(pluginIndex) }

    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth()
        ) {
            // Parameter controls / plugin UI — always in composition to avoid re-renders
            if (pluginInfo != null) {
                // Determine which UI modes are available
                val availableUiTypes = remember(pluginInfo) {
                    buildList {
                        if (pluginInfo.hasX11Ui) add(UiType.X11)
                        if (pluginInfo.hasModgui) add(UiType.MODGUI)
                        add(UiType.SLIDERS)
                    }
                }
                var currentUiMode by rememberSaveable(pluginInfo.fullId) {
                    mutableStateOf(viewModel.getPreferredUiTypeForPlugin(pluginInfo))
                }
                LaunchedEffect(pluginIndex, pluginInfo, currentUiMode) {
                    Log.i("GuitarRackCraft.UI", "Plugin[$pluginIndex] ${pluginInfo.name}: chosen UI mode=$currentUiMode (preferred=${pluginInfo.preferredUiType}, available=${pluginInfo.guiTypes})")
                }

                var x11UserScale by rememberSaveable { mutableStateOf(Float.NaN) }
                var modguiUserScale by rememberSaveable { mutableStateOf(Float.NaN) }

                // Hoisted dimension state — used by fullscreen button for orientation decision
                var x11PluginNaturalW by remember { mutableStateOf(0) }
                var x11PluginNaturalH by remember { mutableStateOf(0) }
                var x11UIScale by remember { mutableStateOf(1f) }
                var modguiContentWidth by remember { mutableStateOf(0) }
                var modguiContentHeight by remember { mutableStateOf(0) }

                // Top bar: context menu + plugin name + expand/remove — hidden in fullscreen
                if (!isFullscreen) Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            MaterialTheme.colorScheme.surfaceColorAtElevation(2.dp),
                            RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 2.dp, vertical = 0.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Context menu button
                    var showContextMenu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(
                            onClick = { showContextMenu = true },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Options", modifier = Modifier.size(20.dp))
                        }
                        DropdownMenu(
                            expanded = showContextMenu,
                            onDismissRequest = { showContextMenu = false }
                        ) {
                            // UI mode selection
                            if (availableUiTypes.size > 1) {
                                availableUiTypes.forEach { uiType ->
                                    val isSelected = currentUiMode == uiType
                                    val icon = when (uiType) {
                                        UiType.X11 -> Icons.Default.DesktopWindows
                                        UiType.MODGUI -> Icons.Default.Dashboard
                                        UiType.SLIDERS -> Icons.Default.Tune
                                    }
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                uiType.displayName,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                            )
                                        },
                                        onClick = {
                                            currentUiMode = uiType
                                            viewModel.setPreferredUiTypeForPlugin(pluginInfo.fullId, uiType)
                                            showContextMenu = false
                                        },
                                        leadingIcon = {
                                            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
                                        },
                                        modifier = if (uiType == UiType.X11) Modifier.testTag("plugin_native_ui_button") else Modifier
                                    )
                                }
                                Divider()
                            }
                            // Scale slider
                            val hasScale = (currentUiMode == UiType.X11 && !x11UserScale.isNaN()) ||
                                    (currentUiMode == UiType.MODGUI && !modguiUserScale.isNaN())
                            if (hasScale) {
                                val scaleVal = when (currentUiMode) {
                                    UiType.X11 -> if (x11UserScale.isNaN()) 1f else x11UserScale
                                    UiType.MODGUI -> if (modguiUserScale.isNaN()) 1f else modguiUserScale
                                    else -> 1f
                                }
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Slider(
                                        value = scaleVal,
                                        onValueChange = { v ->
                                            when (currentUiMode) {
                                                UiType.X11 -> x11UserScale = v
                                                UiType.MODGUI -> modguiUserScale = v
                                                else -> {}
                                            }
                                        },
                                        valueRange = 0.3f..1f,
                                        modifier = Modifier.width(150.dp).padding(horizontal = 4.dp)
                                    )
                                }
                                Divider()
                            }
                        }
                    }

                    Text(
                        text = plugin.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    // Collapse
                    IconButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier.size(32.dp).testTag("plugin_card_expand")
                    ) {
                        Icon(
                            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (expanded) "Collapse" else "Expand",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    // Fullscreen button:
                    //   - LV2 X11 / Modgui: shown when those modes are active (uses LV2 dims)
                    //   - VST: always shown in LANDSCAPE so users can pop the wine editor
                    //     full-screen without first switching into X11 mode (wine editors
                    //     are typically wider than tall and benefit most from landscape).
                    val isLandscapeOrientation = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
                        android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    val isVstFsCandidate = (pluginInfo.format == "VST2" || pluginInfo.format == "VST3") &&
                        com.varcain.guitarrackcraft.BuildConfig.HAS_VST_HOST &&
                        isLandscapeOrientation
                    val showFullscreenButton = currentUiMode == UiType.X11 || currentUiMode == UiType.MODGUI ||
                        isVstFsCandidate
                    if (showFullscreenButton) {
                        IconButton(
                            onClick = {
                                if (isVstFsCandidate && currentUiMode != UiType.X11) {
                                    // Auto-switch into X11 so the fullscreen layout renders
                                    // VstInlineEditor (the sliders panel would be useless full-screen).
                                    currentUiMode = UiType.X11
                                    viewModel.setPreferredUiTypeForPlugin(pluginInfo.fullId, UiType.X11)
                                }
                                val (w, h) = when {
                                    pluginInfo.format == "VST2" || pluginInfo.format == "VST3" -> {
                                        // Use the wine editor's reported size; falls back to 0/0
                                        // if not yet known (orientation request is gated on
                                        // w > h*1.3 so 0/0 just skips the rotate, harmless).
                                        val encoded = runCatching {
                                            com.varcain.guitarrackcraft.engine.NativeEngine.getInstance()
                                                .nativeGetRackPluginEditorSize(pluginIndex)
                                        }.getOrDefault(0L)
                                        Pair((encoded ushr 32).toInt(), (encoded and 0xffffffffL).toInt())
                                    }
                                    currentUiMode == UiType.X11 -> Pair(x11PluginNaturalW, x11PluginNaturalH)
                                    else -> Pair(modguiContentWidth, modguiContentHeight)
                                }
                                onOpenFullscreen(pluginIndex, UiType.X11, w, h)
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.Fullscreen,
                                contentDescription = "Fullscreen",
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    // Keyboard — VST plugins in X11 mode (wine editor is on-screen)
                    val isVstPluginChrome = pluginInfo.format == "VST2" || pluginInfo.format == "VST3"
                    if (isVstPluginChrome && com.varcain.guitarrackcraft.BuildConfig.HAS_VST_HOST &&
                        currentUiMode == UiType.X11) {
                        IconButton(
                            onClick = {
                                com.varcain.guitarrackcraft.ui.vst.VstKeyboardAction.showKeyboard(pluginIndex)
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.Keyboard,
                                contentDescription = "Keyboard",
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    // Replace
                    IconButton(
                        onClick = onReplace,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Default.SwapHoriz,
                            contentDescription = "Replace",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    // Remove
                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Remove",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                val contentModifier = when {
                    isFullscreen -> Modifier.fillMaxSize()
                    expanded -> Modifier
                    else -> Modifier.height(0.dp).alpha(0f)
                }
                Column(modifier = contentModifier) {

                Spacer(modifier = Modifier.height(8.dp))

                // Allocate X11 display number for this plugin — always kept alive while in rack.
                // Display is only released when plugin is removed from rack (onDispose).
                // VST plugins have their OWN X11 server inside vsthost_lib (different display
                // number range) — they don't borrow from :app's X11DisplayManager.
                val isVstPlugin = pluginInfo.format == "VST2" || pluginInfo.format == "VST3"
                var x11DisplayNumber by remember {
                    mutableStateOf(
                        if (pluginInfo.hasX11Ui && !isVstPlugin) X11DisplayManager.allocateDisplay() else -1
                    )
                }

                // Cleanup X11 display when plugin is removed from rack
                DisposableEffect(Unit) {
                    onDispose {
                        if (x11DisplayNumber >= 0) {
                            Log.i("GuitarRackCraft.UI", "Plugin[$pluginIndex]: Releasing X11 display $x11DisplayNumber (removed from rack)")
                            val dispNum = x11DisplayNumber
                            x11DisplayNumber = -1
                            X11DisplayManager.teardownExecutor.execute {
                                X11Bridge.destroyPluginUIForDisplay(dispNum)
                                X11Bridge.detachAndDestroyX11DisplayIfExists(dispNum)
                                X11DisplayManager.releaseDisplay(dispNum)
                            }
                        }
                    }
                }

                // --- X11 UI file picker (ui:requestValue) ---
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                var x11FileRequestPending by remember { mutableStateOf<Pair<Int, String>?>(null) }
                var showX11FilePicker by remember { mutableStateOf(false) }

                val x11FilePicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    val req = x11FileRequestPending ?: return@rememberLauncherForActivityResult
                    if (uri != null) {
                        scope.launch(Dispatchers.IO) {
                            val pickerConfig = getX11FilePickerConfig(req.second)
                            val fileName = resolvePickedFileName(
                                context,
                                uri,
                                "model",
                                pickerConfig.extensions + "zip"
                            )
                            val storageDir = pickerConfig.storageDirs.first()
                            val destDir = java.io.File(context.filesDir, storageDir)
                            destDir.mkdirs()
                            val destFile = java.io.File(destDir, fileName)
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                destFile.outputStream().use { output -> input.copyTo(output) }
                            }
                            withContext(Dispatchers.Main) {
                                viewModel.setPluginFilePath(req.first, req.second, destFile.absolutePath)
                                X11Bridge.deliverFileToPluginUI(req.first, req.second, destFile.absolutePath)
                            }
                        }
                    }
                    x11FileRequestPending = null
                }

                // Poll for X11 UI file requests when X11 UI is visible
                val x11UiActive = currentUiMode == UiType.X11
                LaunchedEffect(x11UiActive, x11DisplayNumber) {
                    if (x11UiActive && x11DisplayNumber >= 0) {
                        while (isActive) {
                            val req = X11Bridge.pollFileRequest()
                            if (req != null && req.size == 2) {
                                x11FileRequestPending = Pair(req[0].toInt(), req[1])
                                showX11FilePicker = true
                            }
                            delay(100)
                        }
                    }
                }

                // X11 file picker dialog
                if (showX11FilePicker && x11FileRequestPending != null) {
                    val req = x11FileRequestPending!!
                    val pickerConfig = remember(req.second) { getX11FilePickerConfig(req.second) }
                    X11FilePickerDialog(
                        config = pickerConfig,
                        sourcePluginIndex = req.first,
                        sourcePropertyUri = req.second,
                        onFileSelected = { path ->
                            showX11FilePicker = false
                            viewModel.setPluginFilePath(req.first, req.second, path)
                            X11Bridge.deliverFileToPluginUI(req.first, req.second, path)
                            x11FileRequestPending = null
                        },
                        onBrowseFiles = {
                            showX11FilePicker = false
                            x11FilePicker.launch(arrayOf("*/*"))
                        },
                        onNavigateToTone3000 = onNavigateToTone3000,
                        onDismiss = {
                            showX11FilePicker = false
                            x11FileRequestPending = null
                        }
                    )
                }

                var vstWineFileRequestPending by remember { mutableStateOf<VstWineFilePickerRequest?>(null) }
                var showVstWineFilePicker by remember { mutableStateOf(false) }
                var vstWinePickerNavigatingToTone3000 by remember { mutableStateOf(false) }
                var vstWinePickerLeftRackForTone3000 by remember { mutableStateOf(false) }

                fun respondVstWineFilePicker(
                    request: VstWineFilePickerRequest,
                    cancelled: Boolean,
                    windowsPath: String = ""
                ) {
                    com.varcain.guitarrackcraft.engine.NativeEngine.getInstance()
                        .nativeRespondVstFilePicker(
                            request.pluginIndex,
                            request.sequence,
                            cancelled,
                            windowsPath
                        )
                }

                LaunchedEffect(pluginIndex) {
                    RackManager.vstTone3000FileSelectedEvents.collect { event ->
                        if (event.pluginIndex != pluginIndex) return@collect
                        val request = vstWineFileRequestPending ?: return@collect
                        if (request.pluginIndex != event.pluginIndex) return@collect

                        showVstWineFilePicker = false
                        val windowsPath = withContext(Dispatchers.IO) {
                            runCatching {
                                copyExistingFileForVstWinePicker(event.filePath, request)
                            }.getOrElse { error ->
                                Log.e("GuitarRackCraft.UI", "VST Tone3000 picker copy failed", error)
                                ""
                            }
                        }

                        respondVstWineFilePicker(
                            request,
                            cancelled = windowsPath.isEmpty(),
                            windowsPath = windowsPath
                        )
                        if (windowsPath.isNotEmpty()) {
                            RackManager.notifyModelLoaded(
                                request.pluginIndex,
                                java.io.File(event.filePath).nameWithoutExtension
                            )
                        }
                        vstWineFileRequestPending = null
                        vstWinePickerNavigatingToTone3000 = false
                        vstWinePickerLeftRackForTone3000 = false
                    }
                }

                LaunchedEffect(isRackVisible, vstWinePickerNavigatingToTone3000, vstWineFileRequestPending) {
                    if (vstWineFileRequestPending == null) {
                        vstWinePickerNavigatingToTone3000 = false
                        vstWinePickerLeftRackForTone3000 = false
                        return@LaunchedEffect
                    }
                    if (vstWinePickerNavigatingToTone3000 && !isRackVisible) {
                        vstWinePickerLeftRackForTone3000 = true
                    }
                    if (isRackVisible && vstWinePickerNavigatingToTone3000 && vstWinePickerLeftRackForTone3000) {
                        showVstWineFilePicker = true
                        vstWinePickerNavigatingToTone3000 = false
                        vstWinePickerLeftRackForTone3000 = false
                    }
                }

                val vstWineFilePicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    val request = vstWineFileRequestPending ?: return@rememberLauncherForActivityResult
                    if (uri == null) {
                        respondVstWineFilePicker(request, cancelled = true)
                        vstWineFileRequestPending = null
                        return@rememberLauncherForActivityResult
                    }

                    scope.launch(Dispatchers.IO) {
                        val windowsPath = runCatching {
                            copySafUriForVstWinePicker(context, uri, request)
                        }.getOrElse { error ->
                            Log.e("GuitarRackCraft.UI", "VST picker copy failed", error)
                            ""
                        }
                        withContext(Dispatchers.Main) {
                            respondVstWineFilePicker(
                                request,
                                cancelled = windowsPath.isEmpty(),
                                windowsPath = windowsPath
                            )
                            vstWineFileRequestPending = null
                        }
                    }
                }

                if (showVstWineFilePicker && vstWineFileRequestPending != null) {
                    val request = vstWineFileRequestPending!!
                    GenericFilePickerDialog(
                        title = request.config.title,
                        storageDirs = request.config.storageDirs,
                        extensions = request.config.extensions,
                        builtInItems = request.config.builtInItems,
                        onFileSelected = { path ->
                            showVstWineFilePicker = false
                            scope.launch(Dispatchers.IO) {
                                val windowsPath = runCatching {
                                    copyExistingFileForVstWinePicker(path, request)
                                }.getOrElse { error ->
                                    Log.e("GuitarRackCraft.UI", "VST picker existing-file copy failed", error)
                                    ""
                                }
                                withContext(Dispatchers.Main) {
                                    respondVstWineFilePicker(
                                        request,
                                        cancelled = windowsPath.isEmpty(),
                                        windowsPath = windowsPath
                                    )
                                    vstWineFileRequestPending = null
                                }
                            }
                        },
                        onBrowseFiles = {
                            showVstWineFilePicker = false
                            vstWineFilePicker.launch(mimeTypesForVstWinePicker(request))
                        },
                        onNavigateToTone3000 = {
                            showVstWineFilePicker = false
                            vstWinePickerNavigatingToTone3000 = true
                            vstWinePickerLeftRackForTone3000 = false
                            val initialPlatform = when (request.kind) {
                                VstWinePickerKind.IR -> "ir"
                                VstWinePickerKind.MODEL -> "nam"
                            }
                            val initialGear = if (request.kind == VstWinePickerKind.IR) "ir" else null
                            onNavigateToTone3000(null, initialGear, initialPlatform, request.pluginIndex, null)
                        },
                        dismissBeforeTone3000 = false,
                        onDismiss = {
                            showVstWineFilePicker = false
                            respondVstWineFilePicker(request, cancelled = true)
                            vstWineFileRequestPending = null
                            vstWinePickerNavigatingToTone3000 = false
                            vstWinePickerLeftRackForTone3000 = false
                        }
                    )
                }

                // CRITICAL: Always keep PluginX11UiView in composition to avoid TextureView destruction.
                // When switching away from X11 mode, we hide it instead of removing it.
                // This prevents the Android graphics driver from destroying shared mutexes.
                // VST plugins have their own X11 server (vsthost_lib) and use the separate
                // VstInlineEditor block further down — skip the LV2 viewport entirely.
                var x11UiReady by rememberSaveable { mutableStateOf(false) }
                var x11OnScreen by remember { mutableStateOf(true) }
                if (pluginInfo.format == "LV2") {
                Box(modifier = if (isFullscreen && currentUiMode == UiType.X11) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
                    BoxWithConstraints(
                        modifier = if (isFullscreen && currentUiMode == UiType.X11) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        val userScale = if (isFullscreen) 1f else if (x11UserScale.isNaN()) 1f else x11UserScale
                        val effectiveScale = if (isFullscreen) 1f else (x11UIScale * userScale).coerceIn(0.3f, 1f)
                        val x11Height = if (isFullscreen && x11PluginNaturalW > 0 && x11PluginNaturalH > 0) {
                            // Aspect-fit to screen
                            val aspect = x11PluginNaturalH.toFloat() / x11PluginNaturalW.toFloat()
                            val fitHeight = maxWidth * aspect
                            if (fitHeight > screenHeight) screenHeight else fitHeight
                        } else if (x11PluginNaturalW > 0 && x11PluginNaturalH > 0) {
                            maxWidth * effectiveScale * (x11PluginNaturalH.toFloat() / x11PluginNaturalW.toFloat())
                        } else {
                            if (isFullscreen) screenHeight else x11ViewportHeight
                        }
                        val x11Visible = currentUiMode == UiType.X11
                        val x11ShowContent = x11Visible && x11UiReady
                        Box(
                            modifier = Modifier
                                .then(if (isFullscreen) Modifier.fillMaxWidth() else Modifier.fillMaxWidth(fraction = effectiveScale))
                                .height(if (x11Visible) x11Height else 0.dp)
                                .alpha(if (x11ShowContent) 1f else 0f)
                                .testTag("x11_plugin_viewport")
                                .clip(RoundedCornerShape(4.dp))
                                .onGloballyPositioned { coords ->
                                    val bounds = coords.boundsInWindow()
                                    x11OnScreen = !bounds.isEmpty
                                }
                        ) {
                            if (x11DisplayNumber >= 0) {
                                PluginX11UiView(
                                    pluginIndex = pluginIndex,
                                    displayNumber = x11DisplayNumber,
                                    isVisible = expanded && currentUiMode == UiType.X11 && (!isAnyPluginFullscreen || isFullscreen),
                                    shouldDestroyOnDispose = true,
                                    modifier = Modifier.fillMaxSize(),
                                    onPluginSizeKnown = { w, h, scale ->
                                        x11PluginNaturalW = w
                                        x11PluginNaturalH = h
                                        x11UIScale = scale
                                        if (x11UserScale.isNaN()) {
                                            x11UserScale = defaultScaleForAspectRatio(w, h)
                                        }
                                        x11UiReady = true
                                    }
                                )
                            }
                        }
                    }
                    // Fullscreen back button — overlays on top of viewport
                    if (isFullscreen && currentUiMode == UiType.X11) {
                        IconButton(
                            onClick = onExitFullscreen,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(16.dp)
                                .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Exit fullscreen",
                                tint = Color.White
                            )
                        }
                    }
                }
                // Resize handle — below X11 viewport, hidden in fullscreen
                if (!isFullscreen && currentUiMode == UiType.X11 && x11UiReady) {
                    ResizeHandle(
                        currentScale = if (x11UserScale.isNaN()) 1f else x11UserScale,
                        onScaleChange = { x11UserScale = it },
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                }
                }  // end if (pluginInfo.format == "LV2")

                // VST X11 (wine editor) — uses vsthost_lib's separate X11 server.
                // Composed only when X11 mode is active. PluginSurface uses
                // destroyOnDispose=false so the wine subprocess + X11 server
                // stay alive on mode switch; only the SurfaceView is recreated.
                // attachSurface drains any prior render thread on re-attach.
                if (isVstPlugin && com.varcain.guitarrackcraft.BuildConfig.HAS_VST_HOST &&
                    currentUiMode == UiType.X11) {
                    var vstUiReady by remember { mutableStateOf(false) }
                    Box(
                        modifier = if (isFullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        // Mirror the LV2 X11 scale machinery: auto-scale tall/stompbox editors
                        // down (defaultScaleForAspectRatio) and honor the user scale slider /
                        // resize bar. Fullscreen ignores the scale (it fits the screen instead).
                        val userScale = if (isFullscreen) 1f else if (x11UserScale.isNaN()) 1f else x11UserScale
                        val effectiveScale = if (isFullscreen) 1f else userScale.coerceIn(0.3f, 1f)
                        Box(modifier = if (isFullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth(fraction = effectiveScale)) {
                            com.varcain.guitarrackcraft.ui.vst.VstInlineEditor(
                                pluginIndex,
                                isFullscreen = isFullscreen,
                                onPluginSizeKnown = { w, h ->
                                    x11PluginNaturalW = w
                                    x11PluginNaturalH = h
                                    if (x11UserScale.isNaN()) {
                                        x11UserScale = defaultScaleForAspectRatio(w, h)
                                    }
                                    vstUiReady = true
                                },
                                onFilePickerRequested = { sequence, title, filterPatterns, initialDir, copyDirLinux, copyDirWindows ->
                                    val existing = vstWineFileRequestPending
                                    if (existing != null) {
                                        true
                                    } else {
                                        val classified = getVstWineFilePickerConfig(title, filterPatterns)
                                        if (classified == null) {
                                            false
                                        } else {
                                            val (kind, config) = classified
                                            vstWineFileRequestPending = VstWineFilePickerRequest(
                                                pluginIndex = pluginIndex,
                                                sequence = sequence,
                                                title = title,
                                                filterPatterns = filterPatterns,
                                                initialDir = initialDir,
                                                copyDirLinux = copyDirLinux,
                                                copyDirWindows = copyDirWindows,
                                                kind = kind,
                                                config = config
                                            )
                                            showVstWineFilePicker = true
                                            true
                                        }
                                    }
                                }
                            )
                        }
                        if (isFullscreen) {
                            Column(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                IconButton(
                                    onClick = onExitFullscreen,
                                    modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape)
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Exit fullscreen",
                                        tint = Color.White
                                    )
                                }
                                // Soft-keyboard toggle — mirrors the exe-installer fullscreen
                                // control; raises the IME against the wine editor surface for
                                // plugins with text fields (license keys, in-editor search).
                                IconButton(
                                    onClick = { com.varcain.guitarrackcraft.ui.vst.VstKeyboardAction.showKeyboard(pluginIndex) },
                                    modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape)
                                ) {
                                    Icon(
                                        Icons.Default.Keyboard,
                                        contentDescription = "Toggle keyboard",
                                        tint = Color.White
                                    )
                                }
                            }
                        }
                    }
                    // Resize handle — the scale "bar" below the VST editor, hidden in fullscreen.
                    if (!isFullscreen && vstUiReady) {
                        ResizeHandle(
                            currentScale = if (x11UserScale.isNaN()) 1f else x11UserScale,
                            onScaleChange = { x11UserScale = it },
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        )
                    }
                }

                // Model picker shared state — declared before modgui block so it can be referenced there
                val modelConfig = remember(pluginInfo.id) { getModelPluginConfig(pluginInfo.id) }
                var modelFilePickerTrigger by remember { mutableStateOf(0) }
                var modelActiveModelName by rememberSaveable { mutableStateOf<String?>(null) }
                var modelFiles by remember { mutableStateOf<List<java.io.File>>(emptyList()) }

                // Sync active model/IR display name from native plugin state (restored presets,
                // Tone3000 selections while navigated away, or files picked inside X11 UI).
                LaunchedEffect(pluginIndex, plugin.instanceId, modelConfig, isRackVisible) {
                    val cfg = modelConfig ?: return@LaunchedEffect
                    val path = withContext(Dispatchers.IO) {
                        RackManager.getPluginFilePath(pluginIndex, cfg.propertyUri)
                    }
                    if (!path.isNullOrEmpty() && path != "None") {
                        modelActiveModelName = if (path == "default") {
                            cfg.builtInItems.find { it.second == "default" }?.first ?: "Default"
                        } else {
                            java.io.File(path).nameWithoutExtension
                        }
                    }
                }

                // Observe model loaded events from external sources (e.g. Tone3000 download)
                LaunchedEffect(pluginIndex) {
                    RackManager.modelLoadedEvents.collect { event ->
                        if (event.pluginIndex == pluginIndex) {
                            modelActiveModelName = event.modelName
                        }
                    }
                }

                // Keep modgui always in composition (like X11) so it doesn't re-render on each switch.
                if (pluginInfo.hasModgui) {
                    var modguiReady by rememberSaveable { mutableStateOf(false) }
                    var modguiOnScreen by remember { mutableStateOf(true) }
                    @Suppress("NAME_SHADOWING") val density = LocalDensity.current
                    val modguiModeActive = currentUiMode == UiType.MODGUI
                    val modguiVisible = modguiModeActive && modguiReady
                    val modguiFullscreen = isFullscreen && modguiModeActive
                    Box(modifier = if (modguiFullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
                        BoxWithConstraints(
                            modifier = Modifier
                                .then(if (modguiFullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                                .then(if (!modguiModeActive) Modifier.height(0.dp) else Modifier)
                                .alpha(if (modguiVisible) 1f else 0f)
                                .onGloballyPositioned { coords ->
                                    val bounds = coords.boundsInWindow()
                                    modguiOnScreen = !bounds.isEmpty
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            val effectiveScale = if (modguiFullscreen) 1f else (if (modguiUserScale.isNaN()) 1f else modguiUserScale).coerceIn(0.3f, 1f)
                            val heightDp = if (modguiFullscreen && modguiContentWidth > 0 && modguiContentHeight > 0) {
                                // Aspect-fit to screen
                                val aspect = modguiContentHeight.toFloat() / modguiContentWidth.toFloat()
                                val fitHeight = maxWidth * aspect
                                if (fitHeight > screenHeight) screenHeight else fitHeight
                            } else if (modguiContentWidth > 0 && modguiContentHeight > 0) {
                                val availableWidthPx = with(density) { maxWidth.toPx() } * effectiveScale
                                val scale = availableWidthPx / modguiContentWidth.toFloat()
                                with(density) { (modguiContentHeight * scale).toDp() }
                            } else {
                                if (modguiFullscreen) screenHeight else 200.dp
                            }
                            InlineModguiView(
                                pluginIndex = pluginIndex,
                                pluginInfo = pluginInfo,
                                isVisible = expanded && modguiOnScreen && (!isAnyPluginFullscreen || isFullscreen),
                                modifier = Modifier
                                    .then(if (modguiFullscreen) Modifier.fillMaxWidth() else Modifier.fillMaxWidth(fraction = effectiveScale))
                                    .height(heightDp),
                                onContentSize = { w, h ->
                                    modguiContentWidth = w
                                    modguiContentHeight = h
                                    if (modguiUserScale.isNaN()) {
                                        modguiUserScale = defaultScaleForAspectRatio(w, h)
                                    }
                                    modguiReady = true
                                },
                                onFilePickerRequested = { modelFilePickerTrigger++ },
                                modelDisplayName = modelActiveModelName,
                                modelFiles = modelFiles,
                                onModelSelected = { path ->
                                    modelActiveModelName = java.io.File(path).nameWithoutExtension
                                    modelConfig?.let { cfg ->
                                        viewModel.setPluginFilePath(
                                            pluginIndex,
                                            cfg.propertyUri,
                                            path
                                        )
                                    }
                                }
                            )
                        }
                        // Fullscreen back button — overlays on top of modgui viewport
                        if (modguiFullscreen) {
                            IconButton(
                                onClick = onExitFullscreen,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(16.dp)
                                    .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Exit fullscreen",
                                    tint = Color.White
                                )
                            }
                        }
                    }
                    // Resize handle — below Modgui viewport, hidden in fullscreen
                    if (!modguiFullscreen && modguiModeActive && modguiReady) {
                        ResizeHandle(
                            currentScale = if (modguiUserScale.isNaN()) 1f else modguiUserScale,
                            onScaleChange = { modguiUserScale = it },
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        )
                    }
                }

                // ModelPicker: headless, kept in composition for the file picker launcher
                if (modelConfig != null) {
                    val initialPlatform = when {
                        pluginInfo.id.contains("neural-amp-modeler") || pluginInfo.id.contains("neuralrack", ignoreCase = true) -> "nam"
                        pluginInfo.id.contains("aidadsp") -> "aida-x"
                        else -> null
                    }
                    ModelPicker(
                        pluginIndex = pluginIndex,
                        viewModel = viewModel,
                        config = modelConfig,
                        externalPickerTrigger = modelFilePickerTrigger,
                        onActiveModelChanged = { modelActiveModelName = it },
                        onModelFilesChanged = { modelFiles = it },
                        onNavigateToTone3000 = {
                            val sourceSlot = modelConfig.propertyUri.substringAfterLast('#', "").ifEmpty { null }
                            onNavigateToTone3000(null, null, initialPlatform, pluginIndex, sourceSlot)
                        }
                    )
                }

                if (!isFullscreen) when (currentUiMode) {
                    UiType.X11 -> {
                        // X11 view is always present above, just show it
                        LaunchedEffect(pluginIndex, pluginInfo) {
                            Log.i("GuitarRackCraft.UI", "Plugin[$pluginIndex] ${pluginInfo.name}: showing X11 UI (portrait)")
                        }
                    }
                    UiType.MODGUI -> {
                        // Modgui is always present above, nothing extra needed
                    }
                    UiType.SLIDERS -> {
                      Column(modifier = Modifier.padding(horizontal = 12.dp)) {
                        if (modelConfig != null) {
                            var modelDropdownExpanded by remember { mutableStateOf(false) }
                            ExposedDropdownMenuBox(
                                expanded = modelDropdownExpanded,
                                onExpandedChange = {
                                    if (modelFiles.size > 1) {
                                        modelDropdownExpanded = it
                                    } else {
                                        modelFilePickerTrigger++
                                    }
                                }
                            ) {
                                OutlinedTextField(
                                    value = modelActiveModelName ?: modelConfig.placeholder,
                                    onValueChange = {},
                                    readOnly = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .menuAnchor(),
                                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = modelDropdownExpanded) }
                                )
                                ExposedDropdownMenu(
                                    expanded = modelDropdownExpanded,
                                    onDismissRequest = { modelDropdownExpanded = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("\u2026", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) },
                                        onClick = {
                                            modelDropdownExpanded = false
                                            modelFilePickerTrigger++
                                        }
                                    )
                                    modelFiles.forEach { modelFile ->
                                        DropdownMenuItem(
                                            text = { Text(modelFile.nameWithoutExtension) },
                                            onClick = {
                                                modelDropdownExpanded = false
                                                modelActiveModelName = modelFile.nameWithoutExtension
                                                viewModel.setPluginFilePath(
                                                    pluginIndex,
                                                    modelConfig.propertyUri,
                                                    modelFile.absolutePath
                                                )
                                            }
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                        val controlPorts = pluginInfo.controlPorts
                        val isVst = pluginInfo.format == "VST2" || pluginInfo.format == "VST3"
                        if (controlPorts.isNotEmpty()) {
                            Divider()
                            Spacer(modifier = Modifier.height(8.dp))
                            Column(
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                controlPorts.forEach { port ->
                                    ParameterControl(
                                        port = port,
                                        pluginIndex = pluginIndex,
                                        viewModel = viewModel
                                    )
                                }
                            }
                        } else if (modelConfig == null && !isVst) {
                            Text(
                                text = "No control parameters available",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                      }
                    }
                }
                } // end contentModifier Column
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ParameterControl(
    port: com.varcain.guitarrackcraft.engine.PortInfo,
    pluginIndex: Int,
    viewModel: RackViewModel
) {
    val currentValue = remember { mutableStateOf(viewModel.getParameter(pluginIndex, port.index)) }
    var isUserInteracting by remember { mutableStateOf(false) }

    // Poll native parameter value periodically so that changes made via the X11 UI
    // (or other external sources) are reflected in the Android slider controls.
    LaunchedEffect(pluginIndex, port.index) {
        while (true) {
            delay(200)
            if (!isUserInteracting) {
                val nativeValue = viewModel.getParameter(pluginIndex, port.index)
                if (kotlin.math.abs(nativeValue - currentValue.value) > 1e-5f) {
                    currentValue.value = nativeValue
                }
            }
        }
    }

    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = port.name.ifEmpty { port.symbol },
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = if (port.scalePoints.isNotEmpty()) {
                    port.scalePoints.find { kotlin.math.abs(it.value - currentValue.value) < 1e-6f }
                        ?.label ?: "%.2f".format(currentValue.value)
                } else {
                    "%.2f".format(currentValue.value)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (port.isToggle) {
            // Toggle port: switch
            Switch(
                checked = currentValue.value > 0.5f,
                onCheckedChange = { checked ->
                    val newValue = if (checked) port.maxValue else port.minValue
                    currentValue.value = newValue
                    viewModel.setParameter(pluginIndex, port.index, newValue)
                }
            )
        } else if (port.scalePoints.isNotEmpty()) {
            // Enumeration port: dropdown
            var expanded by remember { mutableStateOf(false) }
            ExposedDropdownMenuBox(
                expanded = expanded,
                onExpandedChange = { expanded = it }
            ) {
                OutlinedTextField(
                    value = port.scalePoints.find { kotlin.math.abs(it.value - currentValue.value) < 1e-6f }
                        ?.label ?: "%.2f".format(currentValue.value),
                    onValueChange = {},
                    readOnly = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(),
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) }
                )
                ExposedDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false }
                ) {
                    port.scalePoints.forEach { sp ->
                        DropdownMenuItem(
                            text = { Text(sp.label) },
                            onClick = {
                                currentValue.value = sp.value
                                viewModel.setParameter(pluginIndex, port.index, sp.value)
                                expanded = false
                            }
                        )
                    }
                }
            }
        } else {
            // Continuous port: slider
            Slider(
                value = currentValue.value,
                onValueChange = { newValue ->
                    isUserInteracting = true
                    currentValue.value = newValue
                    viewModel.setParameter(pluginIndex, port.index, newValue)
                },
                onValueChangeFinished = {
                    isUserInteracting = false
                },
                valueRange = port.minValue..port.maxValue,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

private data class ModelPluginConfig(
    val propertyUri: String,
    val extensions: Set<String>,
    val storageDirs: List<String>,
    val placeholder: String,
    val builtInItems: List<Pair<String, String>> = emptyList()
)

private fun getModelPluginConfig(pluginId: String): ModelPluginConfig? = when {
    pluginId.contains("neural-amp-modeler") || pluginId.contains("neuralrack", ignoreCase = true) -> ModelPluginConfig(
        propertyUri = if (pluginId.contains("neural-amp-modeler")) "http://github.com/mikeoliphant/neural-amp-modeler-lv2#model" else "urn:brummer:neuralrack#Neural_Model",
        extensions = setOf("nam", "nammodel", "json"),
        storageDirs = listOf("neural_models", "aidax_models"),
        placeholder = "No model loaded",
        builtInItems = if (pluginId.contains("neural-amp-modeler")) listOf("Default: NAM Profile" to "default") else emptyList()
    )
    pluginId.contains("rt-neural-loader") -> ModelPluginConfig(
        propertyUri = "http://aidadsp.cc/plugins/aidadsp-bundle/rt-neural-loader#json",
        extensions = setOf("json", "aidax", "aidadspmodel"),
        storageDirs = listOf("aidax_models"),
        placeholder = "No model loaded",
        builtInItems = listOf("Default: California Clean" to "default")
    )
    pluginId.contains("aidadsp") -> ModelPluginConfig(
        propertyUri = "http://aidadsp.cc/plugins/aidadsp-bundle/rt-neural-generic#json",
        extensions = setOf("json", "aidax", "aidadspmodel"),
        storageDirs = listOf("aidax_models"),
        placeholder = "No model loaded",
        builtInItems = listOf("Default: California Clean" to "default")
    )
    pluginId.contains("ImpulseLoader") -> ModelPluginConfig(
        propertyUri = "urn:brummer:ImpulseLoader#irfile",
        extensions = setOf("wav"),
        storageDirs = listOf("ir_models"),
        placeholder = "No IR loaded"
    )
    else -> null
}

private data class X11FilePickerConfig(
    val title: String,
    val storageDirs: List<String>,
    val extensions: Set<String>,
    val builtInItems: List<Pair<String, String>> // displayName to deliveryValue
)

private enum class VstWinePickerKind {
    MODEL,
    IR
}

private data class VstWineFilePickerRequest(
    val pluginIndex: Int,
    val sequence: Int,
    val title: String,
    val filterPatterns: String,
    val initialDir: String,
    val copyDirLinux: String,
    val copyDirWindows: String,
    val kind: VstWinePickerKind,
    val config: X11FilePickerConfig
)

private fun getX11FilePickerConfig(propertyUri: String): X11FilePickerConfig = when {
    propertyUri.endsWith("#json") || propertyUri.contains("rt-neural-generic#json") -> X11FilePickerConfig(
        title = "Select AIDA-X Model",
        storageDirs = listOf("aidax_models"),
        extensions = setOf("json", "aidax", "aidadspmodel"),
        builtInItems = listOf("Default: California Clean" to "default")
    )
    propertyUri.endsWith("#cabinet") || propertyUri.contains("irfile") -> X11FilePickerConfig(
        title = "Select Impulse Response",
        storageDirs = listOf("ir_models"),
        extensions = setOf("wav"),
        builtInItems = if (propertyUri.endsWith("#cabinet")) listOf("Default: V30 Audix i5" to "default") else emptyList()
    )
    propertyUri.contains("neural-amp-modeler") || propertyUri.contains("neuralrack#Neural_Model") -> X11FilePickerConfig(
        title = "Select Neural Model",
        storageDirs = listOf("neural_models", "aidax_models"),
        extensions = setOf("nam", "nammodel", "json"),
        builtInItems = if (propertyUri.contains("neural-amp-modeler")) listOf("Default: NAM Profile" to "default") else emptyList()
    )
    else -> X11FilePickerConfig(
        title = "Select File",
        storageDirs = listOf("aidax_models"),
        extensions = emptySet(),
        builtInItems = emptyList()
    )
}

private fun getVstWineFilePickerConfig(
    title: String,
    filterPatterns: String
): Pair<VstWinePickerKind, X11FilePickerConfig>? {
    val haystack = "$title\n$filterPatterns".lowercase()
    val isIr = haystack.contains(".wav") ||
        haystack.contains("*.wav") ||
        haystack.contains("impulse") ||
        Regex("""\bir\b""").containsMatchIn(haystack)
    val isModel = haystack.contains(".nam") ||
        haystack.contains("*.nam") ||
        haystack.contains("nammodel") ||
        haystack.contains("profile") ||
        haystack.contains("model")

    return when {
        isIr -> VstWinePickerKind.IR to X11FilePickerConfig(
            title = "Select Impulse Response",
            storageDirs = listOf("ir_models"),
            extensions = setOf("wav"),
            builtInItems = emptyList()
        )
        isModel -> VstWinePickerKind.MODEL to X11FilePickerConfig(
            title = "Select Neural Model",
            storageDirs = listOf("neural_models", "aidax_models"),
            extensions = setOf("nam", "nammodel", "json"),
            builtInItems = emptyList()
        )
        else -> null
    }
}

private fun mimeTypesForVstWinePicker(request: VstWineFilePickerRequest): Array<String> =
    when (request.kind) {
        VstWinePickerKind.IR -> arrayOf("audio/*", "*/*")
        VstWinePickerKind.MODEL -> arrayOf("*/*")
    }

@Composable
private fun GenericFilePickerDialog(
    title: String,
    storageDirs: List<String>,
    extensions: Set<String>,
    builtInItems: List<Pair<String, String>>,
    onFileSelected: (String) -> Unit,
    onBrowseFiles: () -> Unit,
    onNavigateToTone3000: () -> Unit,
    showTone3000: Boolean = true,
    dismissBeforeTone3000: Boolean = true,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var existingFiles by remember { mutableStateOf<List<java.io.File>>(emptyList()) }
    var favorites by remember { mutableStateOf(com.varcain.guitarrackcraft.engine.ModelFavoritesManager.getFavorites(context)) }
    var expandedGroups by remember { mutableStateOf(setOf<String>()) }

    fun refreshFiles() {
        val allFiles = mutableListOf<java.io.File>()
        storageDirs.forEach { dirName ->
            val dir = java.io.File(context.filesDir, dirName)
            if (dir.exists()) {
                allFiles.addAll(
                    dir.walk()
                        .filter { it.isFile }
                        .filter { extensions.isEmpty() || it.extension.lowercase() in extensions }
                        .toList()
                )
            }
        }
        existingFiles = allFiles.sortedBy { it.name.lowercase() }
    }

    LaunchedEffect(storageDirs) {
        withContext(Dispatchers.IO) {
            refreshFiles()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                item {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onBrowseFiles() }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(Icons.Default.Folder, contentDescription = null)
                            Text("Browse files\u2026", fontWeight = FontWeight.Bold)
                        }
                        if (showTone3000) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (dismissBeforeTone3000) {
                                            onDismiss()
                                        }
                                        onNavigateToTone3000()
                                    }
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(Icons.Default.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text("Browse TONE3000", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }

                val favoriteFiles = existingFiles.filter { favorites.contains(it.absolutePath) }
                val nonFavoriteFiles = existingFiles.filter { !favorites.contains(it.absolutePath) }

                if (favoriteFiles.isNotEmpty()) {
                    item { Divider() }
                    item {
                        Text(
                            "Favorites",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                        )
                    }
                    items(favoriteFiles) { file ->
                        FileItemRow(
                            name = file.nameWithoutExtension,
                            path = file.absolutePath,
                            isFavorite = true,
                            onSelect = { onFileSelected(it) },
                            onToggleFavorite = {
                                com.varcain.guitarrackcraft.engine.ModelFavoritesManager.toggleFavorite(context, it)
                                favorites = com.varcain.guitarrackcraft.engine.ModelFavoritesManager.getFavorites(context)
                            },
                            onDelete = {
                                java.io.File(it).delete()
                                refreshFiles()
                            }
                        )
                    }
                }

                if (builtInItems.isNotEmpty() || nonFavoriteFiles.isNotEmpty()) {
                    item { Divider() }
                }

                if (builtInItems.isNotEmpty()) {
                    item {
                        Text(
                            "Built-in",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                        )
                    }
                    items(builtInItems) { (name, value) ->
                        FileItemRow(
                            name = name,
                            path = value,
                            isFavorite = favorites.contains(value),
                            canDelete = false,
                            onSelect = { onFileSelected(it) },
                            onToggleFavorite = {
                                com.varcain.guitarrackcraft.engine.ModelFavoritesManager.toggleFavorite(context, it)
                                favorites = com.varcain.guitarrackcraft.engine.ModelFavoritesManager.getFavorites(context)
                            }
                        )
                    }
                }

                if (nonFavoriteFiles.isNotEmpty()) {
                    item {
                        Text(
                            "On device",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                        )
                    }

                    val groups = nonFavoriteFiles.groupBy { file ->
                        val parent = file.parentFile ?: return@groupBy null
                        val isAtRoot = storageDirs.any { dirName -> 
                            parent.absolutePath == java.io.File(context.filesDir, dirName).absolutePath 
                        }
                        if (isAtRoot) null else parent.name
                    }

                    groups.forEach { (groupName, files) ->
                        if (groupName == null) {
                            items(files) { file ->
                                FileItemRow(
                                    name = file.nameWithoutExtension,
                                    path = file.absolutePath,
                                    isFavorite = false,
                                    onSelect = { onFileSelected(it) },
                                    onToggleFavorite = {
                                        com.varcain.guitarrackcraft.engine.ModelFavoritesManager.toggleFavorite(context, it)
                                        favorites = com.varcain.guitarrackcraft.engine.ModelFavoritesManager.getFavorites(context)
                                    },
                                    onDelete = {
                                        java.io.File(it).delete()
                                        refreshFiles()
                                    }
                                )
                            }
                        } else {
                            val isExpanded = expandedGroups.contains(groupName)
                            item(key = groupName) {
                                GroupRow(
                                    name = groupName.replace("_", " "),
                                    isExpanded = isExpanded,
                                    onClick = {
                                        expandedGroups = if (isExpanded) expandedGroups - groupName else expandedGroups + groupName
                                    }
                                )
                            }
                            if (isExpanded) {
                                items(files) { file ->
                                    FileItemRow(
                                        name = file.nameWithoutExtension,
                                        path = file.absolutePath,
                                        isFavorite = false,
                                        onSelect = { onFileSelected(it) },
                                        onToggleFavorite = {
                                            com.varcain.guitarrackcraft.engine.ModelFavoritesManager.toggleFavorite(context, it)
                                            favorites = com.varcain.guitarrackcraft.engine.ModelFavoritesManager.getFavorites(context)
                                        },
                                        onDelete = {
                                            java.io.File(it).delete()
                                            refreshFiles()
                                        },
                                        modifier = Modifier.padding(start = 24.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun GroupRow(
    name: String,
    isExpanded: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Default.Folder,
            contentDescription = null,
            modifier = Modifier.size(24.dp).padding(4.dp),
            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
        )
        Text(
            text = name,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold
        )
        Icon(
            if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            contentDescription = null,
            modifier = Modifier.size(24.dp).padding(4.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun FileItemRow(
    name: String,
    path: String,
    isFavorite: Boolean,
    canDelete: Boolean = true,
    onSelect: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onDelete: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onSelect(path) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = { onToggleFavorite(path) },
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                contentDescription = "Favorite",
                tint = if (isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
        Text(
            text = name,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            style = MaterialTheme.typography.bodyMedium
        )
        if (canDelete && onDelete != null) {
            IconButton(
                onClick = { onDelete(path) },
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "Delete",
                    tint = MaterialTheme.colorScheme.error.copy(alpha = 0.7f),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun X11FilePickerDialog(
    config: X11FilePickerConfig,
    sourcePluginIndex: Int,
    sourcePropertyUri: String,
    onFileSelected: (String) -> Unit,
    onBrowseFiles: () -> Unit,
    onNavigateToTone3000: (String?, String?, String?, Int, String?) -> Unit,
    onDismiss: () -> Unit
) {
    GenericFilePickerDialog(
        title = config.title,
        storageDirs = config.storageDirs,
        extensions = config.extensions,
        builtInItems = config.builtInItems,
        onFileSelected = onFileSelected,
        onBrowseFiles = onBrowseFiles,
        onNavigateToTone3000 = {
            val initialPlatform = when {
                config.title.contains("Neural Model") -> "nam"
                config.title.contains("AIDA-X") -> "aida-x"
                config.title.contains("Impulse Response") -> "ir"
                else -> null
            }
            val initialGear = if (config.title.contains("Impulse Response")) "ir" else null
            val sourceSlot = sourcePropertyUri.substringAfterLast('#', "").ifEmpty { null }
            onNavigateToTone3000(null, initialGear, initialPlatform, sourcePluginIndex, sourceSlot)
        },
        onDismiss = onDismiss
    )
}

private fun extractModelsFromZip(
    context: android.content.Context,
    uri: android.net.Uri,
    zipFileName: String,
    config: ModelPluginConfig
): List<java.io.File> {
    val baseName = zipFileName.substringBeforeLast('.')
    val storageDir = config.storageDirs.first()
    val destDir = java.io.File(context.filesDir, "$storageDir/$baseName")
    destDir.mkdirs()

    val extractedFiles = mutableListOf<java.io.File>()
    context.contentResolver.openInputStream(uri)?.use { inputStream ->
        java.util.zip.ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val entryName = entry.name.substringAfterLast('/')
                    val ext = entryName.substringAfterLast('.', "").lowercase()
                    if (ext in config.extensions) {
                        val outFile = java.io.File(destDir, entryName)
                        outFile.outputStream().use { out -> zis.copyTo(out) }
                        extractedFiles.add(outFile)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }
    return extractedFiles.sortedBy { it.name.lowercase() }
}

private fun resolvePickedFileName(
    context: android.content.Context,
    uri: android.net.Uri,
    fallbackName: String,
    allowedExtensions: Set<String>
): String {
    val displayName = context.contentResolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME),
        null,
        null,
        null
    )?.use { cursor ->
        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (nameIndex >= 0 && cursor.moveToFirst()) cursor.getString(nameIndex) else null
    }

    val rawName = displayName
        ?: uri.lastPathSegment?.substringAfterLast('/')
        ?: fallbackName

    val sanitized = rawName
        .substringAfterLast('/')
        .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        .trim()
        .ifEmpty { fallbackName }

    val extension = sanitized.substringAfterLast('.', "").lowercase()
    if (extension.isNotEmpty() || allowedExtensions.isEmpty()) {
        return sanitized
    }

    val fallbackExtension = allowedExtensions.firstOrNull { it != "zip" } ?: return sanitized
    return "$sanitized.$fallbackExtension"
}

private fun copyExistingFileForVstWinePicker(
    selectedPath: String,
    request: VstWineFilePickerRequest
): String {
    val source = java.io.File(selectedPath)
    if (!source.isFile) throw IOException("Selected file does not exist: $selectedPath")
    return copyLocalFileIntoVstWinePicker(source, request)
}

private fun copySafUriForVstWinePicker(
    context: android.content.Context,
    uri: android.net.Uri,
    request: VstWineFilePickerRequest
): String {
    val fileName = resolvePickedFileName(
        context,
        uri,
        if (request.kind == VstWinePickerKind.IR) "ir" else "model",
        request.config.extensions + if (request.kind == VstWinePickerKind.MODEL) setOf("zip") else emptySet()
    )

    val storageDir = request.config.storageDirs.first()
    val storedFile = if (fileName.lowercase().endsWith(".zip") && request.kind == VstWinePickerKind.MODEL) {
        val models = extractModelsFromZip(
            context,
            uri,
            fileName,
            ModelPluginConfig(
                propertyUri = "",
                extensions = request.config.extensions,
                storageDirs = request.config.storageDirs,
                placeholder = ""
            )
        )
        models.firstOrNull() ?: throw IOException("No supported model files found in $fileName")
    } else {
        val destDir = java.io.File(context.filesDir, storageDir)
        destDir.mkdirs()
        val destFile = java.io.File(destDir, fileName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            destFile.outputStream().use { output -> input.copyTo(output) }
        } ?: throw IOException("Could not open picked URI")
        destFile
    }

    return copyLocalFileIntoVstWinePicker(storedFile, request)
}

private fun copyLocalFileIntoVstWinePicker(
    source: java.io.File,
    request: VstWineFilePickerRequest
): String {
    val destDir = java.io.File(request.copyDirLinux)
    if (!destDir.exists() && !destDir.mkdirs()) {
        throw IOException("Could not create ${destDir.absolutePath}")
    }

    val safeName = sanitizeVstWineFileName(source.name)
    val destFile = uniqueVstWineDestinationFile(destDir, safeName)
    source.inputStream().use { input ->
        destFile.outputStream().use { output -> input.copyTo(output) }
    }

    val windowsDir = request.copyDirWindows.ifBlank { "C:\\vstpoc_picker" }.trimEnd('\\')
    return "$windowsDir\\${destFile.name}"
}

private fun sanitizeVstWineFileName(name: String): String {
    val sanitized = name
        .substringAfterLast('/')
        .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        .trim()
        .trim('.')
    return sanitized.ifEmpty { "picked_file" }.take(180)
}

private fun uniqueVstWineDestinationFile(dir: java.io.File, fileName: String): java.io.File {
    val first = java.io.File(dir, fileName)
    if (!first.exists()) return first

    val dot = fileName.lastIndexOf('.')
    val base = if (dot > 0) fileName.substring(0, dot) else fileName
    val ext = if (dot > 0) fileName.substring(dot) else ""
    for (i in 1..999) {
        val candidate = java.io.File(dir, "${base}_$i$ext")
        if (!candidate.exists()) return candidate
    }
    return java.io.File(dir, "${base}_${System.currentTimeMillis()}$ext")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelPicker(
    pluginIndex: Int,
    viewModel: RackViewModel,
    config: ModelPluginConfig,
    externalPickerTrigger: Int = 0,
    onActiveModelChanged: ((String?) -> Unit)? = null,
    onModelFilesChanged: ((List<java.io.File>) -> Unit)? = null,
    onNavigateToTone3000: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var modelFiles by remember { mutableStateOf<List<java.io.File>>(emptyList()) }
    var selectedModelIndex by rememberSaveable { mutableStateOf(-1) }
    var isExtracting by remember { mutableStateOf(false) }
    var showDialog by remember { mutableStateOf(false) }

    // Report model files changes to parent
    LaunchedEffect(modelFiles) {
        onModelFilesChanged?.invoke(modelFiles)
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult

        val fileName = resolvePickedFileName(
            context,
            uri,
            "model",
            config.extensions + "zip"
        )

        if (fileName.lowercase().endsWith(".zip")) {
            isExtracting = true
            scope.launch(Dispatchers.IO) {
                try {
                    val models = extractModelsFromZip(context, uri, fileName, config)
                    withContext(Dispatchers.Main) {
                        isExtracting = false
                        if (models.isNotEmpty()) {
                            modelFiles = models
                            selectedModelIndex = 0
                            onActiveModelChanged?.invoke(models[0].nameWithoutExtension)
                            viewModel.setPluginFilePath(
                                pluginIndex,
                                config.propertyUri,
                                models[0].absolutePath
                            )
                        } else {
                            Log.e("ModelPicker", "No models found in $fileName")
                        }
                    }
                } catch (e: Exception) {
                    Log.e("ModelPicker", "Failed to extract zip: ${e.message}", e)
                    withContext(Dispatchers.Main) { isExtracting = false }
                }
            }
        } else {
            try {
                val storageDir = config.storageDirs.first()
                val modelsDir = java.io.File(context.filesDir, storageDir)
                modelsDir.mkdirs()
                val destFile = java.io.File(modelsDir, fileName)

                context.contentResolver.openInputStream(uri)?.use { input ->
                    destFile.outputStream().use { output -> input.copyTo(output) }
                }

                modelFiles = listOf(destFile)
                selectedModelIndex = 0
                onActiveModelChanged?.invoke(destFile.nameWithoutExtension)
                viewModel.setPluginFilePath(
                    pluginIndex,
                    config.propertyUri,
                    destFile.absolutePath
                )
            } catch (e: Exception) {
                Log.e("ModelPicker", "Failed to load model: ${e.message}", e)
            }
        }
    }

    // External trigger to open file picker (e.g. from modgui click)
    LaunchedEffect(externalPickerTrigger) {
        if (externalPickerTrigger > 0) {
            showDialog = true
        }
    }

    if (showDialog) {
        GenericFilePickerDialog(
            title = "Select Model",
            storageDirs = config.storageDirs,
            extensions = config.extensions,
            builtInItems = config.builtInItems,
            onFileSelected = { path ->
                showDialog = false
                val name = if (path == "default") {
                    config.builtInItems.find { it.second == "default" }?.first ?: "Default"
                } else {
                    java.io.File(path).nameWithoutExtension
                }
                onActiveModelChanged?.invoke(name)
                viewModel.setPluginFilePath(pluginIndex, config.propertyUri, path)
            },
            onBrowseFiles = {
                showDialog = false
                launcher.launch(arrayOf("*/*"))
            },
            onNavigateToTone3000 = onNavigateToTone3000,
            onDismiss = {
                showDialog = false
            }
        )
    }
}

@Composable
private fun RackBottomBar(
    isEngineRunning: Boolean,
    onToggleEngine: () -> Unit,
    onAddPlugin: () -> Unit,
    onOpenPresets: () -> Unit,
    isRecording: Boolean,
    recordingDurationSec: Double,
    onToggleRecording: () -> Unit,
    onOpenWav: () -> Unit
) {
    Surface(tonalElevation = 3.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            BottomBarButton(
                icon = Icons.Default.LibraryMusic,
                label = "Presets",
                onClick = onOpenPresets
            )
            BottomBarButton(
                icon = Icons.Default.Add,
                label = "Add",
                onClick = onAddPlugin,
                testTag = "rack_add_plugin"
            )
            BottomBarButton(
                icon = if (isRecording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                label = if (isRecording) formatRecordingDuration(recordingDurationSec) else "Record",
                onClick = onToggleRecording,
                tint = if (isRecording) MaterialTheme.colorScheme.error else Color(0xFFE53935)
            )
            BottomBarButton(
                icon = Icons.Default.MusicNote,
                label = "Playback",
                onClick = onOpenWav
            )
            BottomBarButton(
                icon = if (isEngineRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                label = if (isEngineRunning) "Stop" else "Play",
                onClick = onToggleEngine,
                tint = if (isEngineRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                testTag = "rack_engine_fab"
            )
        }
    }
}

private fun formatRecordingDuration(seconds: Double): String {
    val totalSec = seconds.toInt()
    val min = totalSec / 60
    val sec = totalSec % 60
    return "%d:%02d".format(min, sec)
}

@Composable
private fun BottomBarButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    testTag: String? = null
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(24.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint
        )
    }
}

@Composable
private fun WavLoadDialog(
    isEngineRunning: Boolean,
    wavLoaded: Boolean,
    fileName: String?,
    positionSec: Double,
    durationSec: Double,
    isPlaying: Boolean,
    repeat: Boolean,
    onLoadAudio: () -> Unit,
    onLoadRecordings: () -> Unit,
    onPlayPause: () -> Unit,
    onRestart: () -> Unit,
    onStop: () -> Unit,
    onToggleRepeat: () -> Unit,
    onSeek: (Double) -> Unit,
    onClose: () -> Unit,
    processEffects: Boolean,
    onToggleProcessEffects: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Playback") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onLoadAudio,
                        enabled = isEngineRunning,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Default.MusicNote, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Load audio", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onLoadRecordings,
                        enabled = isEngineRunning,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Default.Album, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Recordings", style = MaterialTheme.typography.labelMedium)
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable(onClick = onToggleProcessEffects)
                        .padding(vertical = 4.dp)
                ) {
                    Checkbox(
                        checked = processEffects,
                        onCheckedChange = { onToggleProcessEffects() }
                    )
                    Text(
                        text = "Process through effects",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }

                if (wavLoaded) {
                    Spacer(modifier = Modifier.height(12.dp))

                    // File name
                    fileName?.let { name ->
                        Text(
                            text = name,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    // Seek slider
                    if (durationSec > 0) {
                        Slider(
                            value = positionSec.toFloat().coerceIn(0f, durationSec.toFloat()),
                            onValueChange = { onSeek(it.toDouble()) },
                            valueRange = 0f..durationSec.toFloat(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = formatWavTime(positionSec),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = formatWavTime(durationSec),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Playback controls
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onToggleRepeat, modifier = Modifier.size(36.dp)) {
                            Icon(
                                Icons.Default.Repeat,
                                contentDescription = if (repeat) "Repeat on" else "Repeat off",
                                tint = if (repeat) MaterialTheme.colorScheme.primary
                                       else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(16.dp))
                        IconButton(onClick = onRestart, modifier = Modifier.size(36.dp)) {
                            Icon(
                                Icons.Default.SkipPrevious,
                                contentDescription = "Restart",
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        IconButton(onClick = onPlayPause, modifier = Modifier.size(44.dp)) {
                            Icon(
                                if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                modifier = Modifier.size(32.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        IconButton(onClick = onStop, modifier = Modifier.size(36.dp)) {
                            Icon(
                                Icons.Default.StopCircle,
                                contentDescription = "Stop",
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }

                    // Unload button
                    Spacer(modifier = Modifier.height(8.dp))
                    TextButton(onClick = onClose) {
                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Unload")
                    }
                } else if (!isEngineRunning) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Start the engine to load a WAV file",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun WavPlaybackBar(
    fileName: String?,
    positionSec: Double,
    durationSec: Double,
    isPlaying: Boolean,
    repeat: Boolean,
    onPlayPause: () -> Unit,
    onRestart: () -> Unit,
    onStop: () -> Unit,
    onToggleRepeat: () -> Unit,
    onSeek: (Double) -> Unit,
    onClose: () -> Unit
) {
    Surface(tonalElevation = 1.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            // File name + close
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.MusicNote,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = fileName ?: "WAV",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onClose, modifier = Modifier.size(24.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Close", modifier = Modifier.size(16.dp))
                }
            }

            // Progress slider
            if (durationSec > 0) {
                Slider(
                    value = positionSec.toFloat().coerceIn(0f, durationSec.toFloat()),
                    onValueChange = { onSeek(it.toDouble()) },
                    valueRange = 0f..durationSec.toFloat(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = formatWavTime(positionSec),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = formatWavTime(durationSec),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Playback controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onToggleRepeat, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Default.Repeat,
                        contentDescription = if (repeat) "Repeat on" else "Repeat off",
                        tint = if (repeat) MaterialTheme.colorScheme.primary
                               else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(16.dp))
                IconButton(onClick = onRestart, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Default.SkipPrevious,
                        contentDescription = "Restart",
                        modifier = Modifier.size(24.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                IconButton(onClick = onPlayPause, modifier = Modifier.size(44.dp)) {
                    Icon(
                        if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        modifier = Modifier.size(32.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                IconButton(onClick = onStop, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Default.StopCircle,
                        contentDescription = "Stop",
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
    }
}

private fun formatWavTime(sec: Double): String {
    val totalSec = sec.coerceAtLeast(0.0).toInt()
    val m = totalSec / 60
    val s = totalSec % 60
    return "%d:%02d".format(m, s)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PresetBottomSheet(
    viewModel: RackViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val presetList by viewModel.presetList.collectAsState()
    val recentPresets by viewModel.recentPresets.collectAsState()
    var showSaveDialog by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            // Recently used section
            if (recentPresets.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Recently Used", style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = {
                        viewModel.clearRecentPresets(context)
                    }) {
                        Text("Clear")
                    }
                }
                recentPresets.forEach { name ->
                    PresetListItem(
                        name = name,
                        onLoad = {
                            viewModel.loadPreset(context, name)
                            onDismiss()
                        },
                        onShare = {
                            val json = viewModel.getPresetJson(context, name)
                            if (json != null) {
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, json)
                                    putExtra(Intent.EXTRA_SUBJECT, "$name.json")
                                }
                                context.startActivity(Intent.createChooser(intent, "Share preset"))
                            }
                        },
                        showDelete = false
                    )
                }
                Divider(modifier = Modifier.padding(vertical = 8.dp))
            }

            // All presets section
            Text("All Presets", style = MaterialTheme.typography.titleSmall)
            if (presetList.isEmpty()) {
                Text(
                    "No saved presets",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                presetList.forEach { name ->
                    PresetListItem(
                        name = name,
                        onLoad = {
                            viewModel.loadPreset(context, name)
                            onDismiss()
                        },
                        onShare = {
                            val json = viewModel.getPresetJson(context, name)
                            if (json != null) {
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, json)
                                    putExtra(Intent.EXTRA_SUBJECT, "$name.json")
                                }
                                context.startActivity(Intent.createChooser(intent, "Share preset"))
                            }
                        },
                        onDelete = {
                            viewModel.deletePreset(context, name)
                        },
                        showDelete = true
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = { showSaveDialog = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Save Current Preset")
            }
        }
    }

    if (showSaveDialog) {
        PresetSaveDialog(
            existingNames = presetList,
            onSave = { name ->
                showSaveDialog = false
                viewModel.savePreset(context, name)
            },
            onDismiss = { showSaveDialog = false }
        )
    }
}

@Composable
private fun PresetListItem(
    name: String,
    onLoad: () -> Unit,
    onShare: () -> Unit,
    onDelete: (() -> Unit)? = null,
    showDelete: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onLoad)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onShare, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Default.Share, contentDescription = "Share", modifier = Modifier.size(18.dp))
        }
        if (showDelete && onDelete != null) {
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Delete, contentDescription = "Delete", modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun PresetSaveDialog(
    existingNames: List<String>,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    val nameExists = name.isNotBlank() && existingNames.any { it.equals(name.trim(), ignoreCase = true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save Preset") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Preset name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (nameExists) {
                    Text(
                        text = "A preset with this name exists and will be overwritten",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name.trim()) },
                enabled = name.isNotBlank()
            ) {
                Text(if (nameExists) "Overwrite" else "Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun RecordingPickerDialog(
    onPickRecording: (path: String, isRaw: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val recordings = remember { RecordingManager.listRecordings(context) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Recording") },
        text = {
            if (recordings.isEmpty()) {
                Text(
                    "No recordings available.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.heightIn(max = 400.dp)
                ) {
                    items(recordings, key = { it.timestamp }) { entry ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = entry.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = formatWavTime(entry.durationSec),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = { onPickRecording(entry.rawFile.absolutePath, true) },
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text("Raw", style = MaterialTheme.typography.labelSmall)
                                    }
                                    OutlinedButton(
                                        onClick = { onPickRecording(entry.processedFile.absolutePath, false) },
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text("Processed", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
fun AboutDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val appName = remember(context) {
        context.applicationInfo.loadLabel(context.packageManager).toString()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("About") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(vertical = 8.dp)
            ) {
                Text(
                    text = "$appName ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Build: ${BuildConfig.BUILD_STAMP}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "© \"Varcain\" Kamil Lulko",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "This app is free software; you can redistribute it and/or modify it under the terms of the GNU General Public License (GPL).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    )
}

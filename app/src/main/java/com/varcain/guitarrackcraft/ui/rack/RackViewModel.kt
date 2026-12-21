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

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.varcain.guitarrackcraft.engine.AudioEngine
import com.varcain.guitarrackcraft.engine.AudioSettingsManager
import com.varcain.guitarrackcraft.engine.AudioStreamInfo
import com.varcain.guitarrackcraft.engine.CardUi
import com.varcain.guitarrackcraft.engine.LastState
import com.varcain.guitarrackcraft.engine.NativeEngine
import com.varcain.guitarrackcraft.engine.PresetLoad
import com.varcain.guitarrackcraft.engine.PresetManager
import com.varcain.guitarrackcraft.engine.RackManager
import com.varcain.guitarrackcraft.engine.PluginInfo
import com.varcain.guitarrackcraft.engine.PluginUiPreferenceManager
import com.varcain.guitarrackcraft.engine.RecordingManager
import com.varcain.guitarrackcraft.engine.RecentPresetsManager
import com.varcain.guitarrackcraft.engine.SavedCard
import com.varcain.guitarrackcraft.engine.SavedUi
import com.varcain.guitarrackcraft.engine.UiType
import com.varcain.guitarrackcraft.engine.UsbAudioManager
import com.varcain.guitarrackcraft.playback.PlaybackController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

data class RackPlugin(
    val index: Int,
    val name: String,
    val pluginId: String,
    val instanceId: Long = nextInstanceId()
) {
    companion object {
        // From a random start, so state saved for a card by an earlier process
        // (rememberSaveable after the app was killed) never matches one now
        private val counter = java.util.concurrent.atomic.AtomicLong(kotlin.random.Random.nextLong())
        fun nextInstanceId(): Long = counter.getAndIncrement()
    }
}

class RackViewModel(application: Application) : AndroidViewModel(application) {

    private val _isEngineRunning = MutableStateFlow(false)
    val isEngineRunning: StateFlow<Boolean> = _isEngineRunning.asStateFlow()

    private val _streamInfo = MutableStateFlow(AudioStreamInfo())
    val streamInfo: StateFlow<AudioStreamInfo> = _streamInfo.asStateFlow()

    private val _sampleRate = MutableStateFlow(48000f)
    val sampleRate: StateFlow<Float> = _sampleRate.asStateFlow()

    private val _bufferFrameCount = MutableStateFlow(0)
    val bufferFrameCount: StateFlow<Int> = _bufferFrameCount.asStateFlow()

    private var autoPermissionRequestedDeviceId: Int = -1

    private val _latencyMs = MutableStateFlow(0.0)
    val latencyMs: StateFlow<Double> = _latencyMs.asStateFlow()

    private val _inputLevel = MutableStateFlow(0f)
    val inputLevel: StateFlow<Float> = _inputLevel.asStateFlow()

    private val _outputLevel = MutableStateFlow(0f)
    val outputLevel: StateFlow<Float> = _outputLevel.asStateFlow()

    private val _cpuLoad = MutableStateFlow(0f)
    val cpuLoad: StateFlow<Float> = _cpuLoad.asStateFlow()

    private val _xRunCount = MutableStateFlow(0)
    val xRunCount: StateFlow<Int> = _xRunCount.asStateFlow()

    private val _inputClipping = MutableStateFlow(false)
    val inputClipping: StateFlow<Boolean> = _inputClipping.asStateFlow()

    private val _outputClipping = MutableStateFlow(false)
    val outputClipping: StateFlow<Boolean> = _outputClipping.asStateFlow()

    private val _rackPlugins = MutableStateFlow<List<RackPlugin>>(emptyList())
    val rackPlugins: StateFlow<List<RackPlugin>> = _rackPlugins.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    // Preset state
    private val presetManager = PresetManager(NativeEngine.getInstance())
    private var recentPresetsManager: RecentPresetsManager? = null

    private val _presetList = MutableStateFlow<List<String>>(emptyList())
    val presetList: StateFlow<List<String>> = _presetList.asStateFlow()

    private val _recentPresets = MutableStateFlow<List<String>>(emptyList())
    val recentPresets: StateFlow<List<String>> = _recentPresets.asStateFlow()

    private val _presetMessage = MutableStateFlow<String?>(null)
    val presetMessage: StateFlow<String?> = _presetMessage.asStateFlow()

    private val _blockingOperation = MutableStateFlow<String?>(null)
    val blockingOperation: StateFlow<String?> = _blockingOperation.asStateFlow()

    /** The rack and playback being restored: nothing changes them until it's done. */
    private val _restoring = MutableStateFlow(false)

    /** Tracks played along with the live guitar. */
    val playback = PlaybackController(application, viewModelScope, _restoring.asStateFlow())
    val metronome = MetronomeState(application)

    // --- The app as it was last left (see LastState) ---

    private val savedUi = LastState.readUi(application)
    /** Looks for the cards, given them once the rack is as saved. */
    private var pendingCards: List<SavedCard>? = savedUi?.cards
    /** How each card is shown, by instance. */
    private val cardUi = ConcurrentHashMap<Long, CardUi>()
    /** Whether the playback sheet is open: shown so at the start. */
    @Volatile var playbackOpen: Boolean = savedUi?.playbackOpen ?: false
        set(value) {
            if (field != value) {
                field = value
                requestSave()
            }
        }
    private var restoreStarted = false
    /** The saved rack is being loaded: the rack isn't as saved yet. */
    private var restoringRack = false
    /** The rack and playback were restored for this screen. */
    @Volatile private var restoreDone = false
    private var saveJob: Job? = null
    /** The rack changed in the app since it was last saved. */
    private var rackChanged = false
    /** A save asked for during a blocking operation, made when it ends. */
    private var savePending = false
    private val startedActivities = mutableSetOf<Int>()
    private val activityCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            startedActivities += System.identityHashCode(activity)
        }

        override fun onActivityStopped(activity: Activity) {
            startedActivities -= System.identityHashCode(activity)
            if (startedActivities.isNotEmpty()) return
            // Gone to the background: closed, or maybe killed there. The rack's
            // settings may have changed in its own UIs, unseen here.
            saveLastState(withRack = true)
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    // Recording state
    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _recordingDurationSec = MutableStateFlow(0.0)
    val recordingDurationSec: StateFlow<Double> = _recordingDurationSec.asStateFlow()

    init {
        val ctx = getApplication<Application>()
        UsbAudioManager.registerHotplugReceiver(
            context = ctx,
            onAttached = {
                autoPermissionRequestedDeviceId = -1
                if (AudioSettingsManager.isDirectUsbEnabled(ctx)) {
                    restartEngine(ctx)
                }
            },
            onActiveDetached = {
                handleUsbDisconnect(ctx)
            }
        )
        application.registerActivityLifecycleCallbacks(activityCallbacks)
        if (LastState.takeFreshStart()) {
            metronome.stop()
            _presetMessage.value = "Started fresh after ${LastState.MAX_FAILED_STARTS + 1} crashed starts" +
                (LastState.crashedRackPreset?.let { ". The rack is in presets as '$it'" } ?: "")
        }
        startConfiguredEngine(ctx)
        updateRackState()

        // Refresh rack state periodically to catch external changes
        viewModelScope.launch {
            delay(1000)
            updateRackState()
        }

        // Poll meters when engine is running
        viewModelScope.launch {
            var cpuSum = 0f
            var latencySum = 0.0
            var sampleCount = 0
            while (true) {
                if (_isEngineRunning.value) {
                    try {
                        // In Direct USB mode, detect a dead RT stream even if Android never
                        // delivered ACTION_USB_DEVICE_DETACHED (e.g. bus stall / hub reset).
                        val directUsb = _streamInfo.value.isUsbUac
                        if (directUsb && !AudioEngine.isUsbStreamAlive()) {
                            android.util.Log.w("AudioLifecycle", "Direct USB stream died; falling back to Oboe")
                            handleUsbDisconnect(ctx)
                            delay(50)
                            continue
                        }
                        if (!directUsb && !AudioEngine.isRunning()) {
                            // Oboe may still be closing the stream on its error thread.
                            // Leave native teardown to the next restart or lifecycle stop.
                            stopRecording()
                            refreshSessionState(false)
                            continue
                        }
                        _inputLevel.value = AudioEngine.getInputLevel()
                        _outputLevel.value = AudioEngine.getOutputLevel()
                        metronome.pollBeat()
                        _inputClipping.value = AudioEngine.isInputClipping()
                        _outputClipping.value = AudioEngine.isOutputClipping()
                        cpuSum += AudioEngine.getCpuLoad()
                        latencySum += AudioEngine.getLatencyMs()
                        sampleCount++
                        if (sampleCount >= 20) { // ~1 second (20 × 50ms)
                            _cpuLoad.value = cpuSum / sampleCount
                            _latencyMs.value = latencySum / sampleCount
                            _xRunCount.value = AudioEngine.getXRunCount()
                            cpuSum = 0f
                            latencySum = 0.0
                            sampleCount = 0
                        }
                        // Poll recording duration
                        if (_isRecording.value) {
                            _recordingDurationSec.value = RecordingManager.getRecordingDurationSec()
                        }
                    } catch (_: Exception) { }
                } else {
                    cpuSum = 0f
                    latencySum = 0.0
                    sampleCount = 0
                }
                delay(50)
            }
        }
    }

    private fun refreshSessionState(running: Boolean) {
        _isEngineRunning.value = running
        // A started engine counts from zero
        _xRunCount.value = 0
        if (running) {
            _streamInfo.value = AudioEngine.getStreamInfo()
            _sampleRate.value = AudioEngine.getSampleRate()
            _bufferFrameCount.value = AudioEngine.getBufferFrameCount()
            metronome.onEngineStarted()
            playback.onEngineStarted()
            restoreOnce()
        } else {
            _streamInfo.value = AudioStreamInfo()
            _bufferFrameCount.value = 0
            playback.onEngineStopped()
            metronome.onEngineStopped()
        }
    }

    private fun startConfiguredEngine(context: Context) {
        val appCtx = context.applicationContext
        val bufSize = AudioSettingsManager.getBufferSize(appCtx)
        val useDirectUsb = AudioSettingsManager.isDirectUsbEnabled(appCtx)

        viewModelScope.launch {
            try {
                if (useDirectUsb) {
                    val preferredKey = AudioSettingsManager.getUsbDeviceKey(appCtx)
                    val usbDev = UsbAudioManager.findTargetDevice(appCtx, preferredKey)
                    if (usbDev != null) {
                        if (UsbAudioManager.hasPermission(appCtx, usbDev)) {
                            val opened = UsbAudioManager.openOrReuseDevice(appCtx, usbDev)
                            if (opened != null) {
                                val inputCh = AudioSettingsManager.getUsbInputChannel(appCtx)
                                UsbAudioManager.syncSystemMediaVolume(appCtx)
                                val started = AudioEngine.startUsb(
                                    usbFd = opened.fd,
                                    rawDescriptors = opened.rawDescriptors,
                                    sampleRate = 48000f,
                                    bufferFrames = bufSize,
                                    inputChannel = inputCh
                                )
                                android.util.Log.i("AudioLifecycle", "RackViewModel.startUsb() result=$started")
                                if (started) {
                                    refreshSessionState(true)
                                    _errorMessage.value = null
                                    return@launch
                                } else {
                                    AudioEngine.stop()
                                    UsbAudioManager.closeActiveDevice()
                                    _errorMessage.value = "Direct USB Audio failed to start — using standard audio"
                                }
                            }
                        } else {
                            // No permission yet: request once automatically, run Oboe meanwhile.
                            UsbAudioManager.closeActiveDevice()
                            if (autoPermissionRequestedDeviceId != usbDev.deviceId) {
                                autoPermissionRequestedDeviceId = usbDev.deviceId
                                UsbAudioManager.requestPermission(appCtx, usbDev) { granted ->
                                    if (granted && AudioSettingsManager.isDirectUsbEnabled(appCtx)) {
                                        restartEngine(appCtx)
                                    }
                                }
                            }
                        }
                    } else {
                        UsbAudioManager.closeActiveDevice()
                    }
                } else {
                    UsbAudioManager.closeActiveDevice()
                }

                // Oboe path / fallback (sanitize saved IDs in case USB card is gone or re-probing)
                val inputId = AudioSettingsManager.sanitizeInputDeviceId(
                    appCtx, AudioSettingsManager.getInputDeviceId(appCtx)
                )
                val outputId = AudioSettingsManager.sanitizeOutputDeviceId(
                    appCtx, AudioSettingsManager.getOutputDeviceId(appCtx)
                )
                android.util.Log.i("AudioLifecycle", "RackViewModel.startEngine(input=$inputId, output=$outputId, buf=$bufSize)")
                val started = AudioEngine.start(
                    inputDeviceId = inputId,
                    outputDeviceId = outputId,
                    bufferFrames = bufSize
                )
                android.util.Log.i("AudioLifecycle", "RackViewModel.startEngine() result=$started")
                refreshSessionState(started)
                if (started && !useDirectUsb) {
                    _errorMessage.value = null
                }
            } catch (e: Exception) {
                refreshSessionState(false)
                _errorMessage.value = "Failed to start engine: ${e.message}"
            }
        }
    }

    fun startEngine(inputDeviceId: Int = 0, outputDeviceId: Int = 0, bufferFrames: Int = 0) {
        android.util.Log.i("AudioLifecycle", "RackViewModel.startEngine(input=$inputDeviceId, output=$outputDeviceId, buf=$bufferFrames) (thread=${Thread.currentThread().name})")
        viewModelScope.launch {
            try {
                val started = AudioEngine.start(
                    inputDeviceId = inputDeviceId,
                    outputDeviceId = outputDeviceId,
                    bufferFrames = bufferFrames
                )
                android.util.Log.i("AudioLifecycle", "RackViewModel.startEngine() result=$started")
                refreshSessionState(started)
                if (started) {
                    _errorMessage.value = null
                }
            } catch (e: Exception) {
                refreshSessionState(false)
                _errorMessage.value = "Failed to start engine: ${e.message}"
            }
        }
    }

    private var restartJob: Job? = null

    fun restartEngine(context: Context) {
        val appCtx = context.applicationContext
        restartJob?.cancel()
        restartJob = viewModelScope.launch {
            // Keep USB claims open across same-device restarts (e.g. buffer size or input channel
            // changes) so we don't trigger a snd-usb-audio reprobe race.
            val keepUsb = AudioSettingsManager.isDirectUsbEnabled(appCtx) && run {
                val target = UsbAudioManager.findTargetDevice(appCtx, AudioSettingsManager.getUsbDeviceKey(appCtx))
                target != null && UsbAudioManager.isActiveDevice(target.deviceId)
            }
            android.util.Log.i("AudioLifecycle", "RackViewModel.restartEngine(keepUsb=$keepUsb)")
            shutdownEngine(releaseUsb = !keepUsb)
            delay(100)
            startConfiguredEngine(appCtx)
        }
    }

    fun requestUsbPermission(context: Context) {
        val appCtx = context.applicationContext
        val target = UsbAudioManager.findTargetDevice(appCtx, AudioSettingsManager.getUsbDeviceKey(appCtx))
            ?: return
        autoPermissionRequestedDeviceId = target.deviceId
        UsbAudioManager.requestPermission(appCtx, target) { granted ->
            if (granted && AudioSettingsManager.isDirectUsbEnabled(appCtx)) {
                restartEngine(appCtx)
            }
        }
    }

    private fun handleUsbDisconnect(context: Context) {
        val appCtx = context.applicationContext
        autoPermissionRequestedDeviceId = -1
        restartJob?.cancel()
        restartJob = viewModelScope.launch {
            shutdownEngine(releaseUsb = true)
            delay(100)
            startConfiguredEngine(appCtx)
        }
    }

    // --- The app as it was last left ---

    /**
     * Puts back the rack and the playback as the app was last left, once the
     * engine runs. The rack once per process: a new screen finds it in place.
     * The playback is tried again on the next engine start if the engine
     * stopped before it.
     */
    private fun restoreOnce() {
        if (restoreStarted || restoreDone) return
        restoreStarted = true
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            setRestoring(true)
            try {
                // A preset load already running ends first; new ones are refused until done
                _blockingOperation.first { it == null }
                if (!LastState.rackRestored) {
                    restoringRack = true
                    LastState.rackRestored = true
                    try {
                        val json = withContext(Dispatchers.IO) { LastState.readRack(ctx) }
                        if (json != null && hasPlugins(json)) {
                            if (RackManager.getRackSize() == 0) {
                                restoreRack(ctx, json)
                            } else {
                                // Built before the engine started: kept, the saved one at hand
                                val kept = keepUnrestoredRack(ctx, json)
                                _presetMessage.value = "The rack from before the restart wasn't loaded over this one" +
                                    (kept?.let { ". It is in presets as '$it'" } ?: "")
                            }
                        }
                    } catch (e: CancellationException) {
                        // Closed before the rack loaded: the next screen restores it. A load
                        // started runs to the end (it can't be stopped), the rack then in place.
                        if (RackManager.getRackSize() == 0) LastState.rackRestored = false
                        throw e
                    } finally {
                        restoringRack = false
                    }
                }
                if (!playback.restoreLast()) {
                    restoreStarted = false
                    return@launch
                }
                updateRackStateNow()
                pendingCards = null
                restoreDone = true
            } finally {
                setRestoring(false)
                // Changes made while the tracks loaded; not if cancelled, the restore not through
                if (isActive) saveLastState()
            }
            delay(START_SETTLE_MS)
            LastState.startFinished(ctx)
        }
    }

    private fun setRestoring(on: Boolean) {
        LastState.restoring = on
        _restoring.value = on
    }

    /** Refuses changes to the rack while the restore runs, saying so. */
    private fun refuseWhileRestoring(): Boolean {
        if (_restoring.value) _presetMessage.value = PlaybackController.RESTORING_NOTICE
        return _restoring.value
    }

    private fun hasPlugins(json: String): Boolean = pluginCount(json) > 0

    private fun pluginCount(json: String): Int =
        runCatching { JSONObject(json).optJSONArray("plugins")?.length() ?: 0 }.getOrDefault(0)

    private suspend fun restoreRack(ctx: Context, json: String) {
        val engine = NativeEngine.getInstance()
        val result = try {
            withBlockingOperation("Restoring rack…") {
                val loaded = withContext(Dispatchers.IO) {
                    engine.setChainBypass(true)
                    try {
                        presetManager.loadPresetFromJson(json)
                    } finally {
                        engine.setChainBypass(false)
                    }
                }
                updateRackStateNow(forceNewInstanceIds = true, cards = pendingCards)
                loaded
            }
        } catch (e: CancellationException) {
            // Closed as it loaded: if effects are missing, the whole rack stays at hand all the same
            val size = RackManager.getRackSize()
            if (size > 0 && size < pluginCount(json)) {
                LastState.scope.launch { LastState.keepAsPreset(ctx, LastState.UNRESTORED_RACK_PRESET, json) }
            }
            throw e
        } catch (e: Exception) {
            android.util.Log.e("AudioLifecycle", "restoreRack failed: ${e.message}", e)
            updateRackStateNow(forceNewInstanceIds = true, cards = pendingCards)
            null
        }
        // The restore's own change needs no save; edits after it do
        saveJob?.cancel()
        rackChanged = false
        if (result == null || result.missing.isNotEmpty()) {
            // What is saved next is the rack as it came back: the whole one stays at hand
            val kept = keepUnrestoredRack(ctx, json)
            _presetMessage.value = "Some effects couldn't be restored" +
                (result?.problem?.let { " ($it)" } ?: "") +
                (kept?.let { ". The whole rack is in presets as '$it'" } ?: "")
        }
    }

    /** Keeps a saved rack that isn't the one in place as a preset; its name, or null. */
    private suspend fun keepUnrestoredRack(ctx: Context, json: String): String? {
        val name = withContext(Dispatchers.IO) { LastState.keepAsPreset(ctx, LastState.UNRESTORED_RACK_PRESET, json) }
        refreshPresets(ctx)
        return name
    }

    /**
     * Saves the app as it is, to restore on the next start. The rack's state
     * only with [withRack] or after the rack changed in the app: getting it
     * holds the chain, and asks each Wine plugin for its state. Nothing is
     * saved while the restore runs, nor over a saved rack not restored yet
     * unless the rack was changed here (the saved one is then kept as a preset).
     * The playback saves only once it was restored.
     */
    fun saveLastState(withRack: Boolean = false) {
        if (_restoring.value) return
        if (_blockingOperation.value != null) {
            savePending = true
            return
        }
        var keepSavedRack = false
        if (!LastState.rackRestored) {
            // Changed before the engine started: the saved rack won't be loaded over it
            if (!rackChanged) return
            LastState.rackRestored = true
            keepSavedRack = true
        }
        if (withRack) rackChanged = true
        val saveRack = rackChanged
        rackChanged = false
        val ctx = getApplication<Application>()
        val ui = SavedUi(
            cards = _rackPlugins.value.map { SavedCard(it.pluginId, cardUi[it.instanceId] ?: CardUi()) },
            playbackOpen = playbackOpen,
        )
        playback.saveLast()
        LastState.scope.launch {
            LastState.writeLock.withLock {
                runCatching {
                    if (keepSavedRack) keepSavedRack(ctx)
                    if (saveRack) NativeEngine.getInstance().saveChainState()?.let { LastState.writeRack(ctx, it) }
                    LastState.writeUi(ctx, ui)
                }.onFailure { android.util.Log.e("LastState", "Saving failed: ${it.message}", it) }
            }
        }
    }

    /** Keeps the saved rack, not restored, as a preset before this one is saved over it. */
    private fun keepSavedRack(ctx: Context) {
        val json = LastState.readRack(ctx)?.takeIf(::hasPlugins) ?: return
        val name = LastState.keepAsPreset(ctx, LastState.UNRESTORED_RACK_PRESET, json) ?: return
        viewModelScope.launch {
            refreshPresets(ctx)
            _presetMessage.value = "The rack from before the restart wasn't restored. It is in presets as '$name'"
        }
    }

    /** Saves shortly, after changes that come together; [rack] if the rack changed. */
    private fun requestSave(rack: Boolean = false) {
        if (rack) rackChanged = true
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DELAY_MS)
            saveLastState()
        }
    }

    /** How a card was shown: given it again when it comes back. */
    fun cardUi(instanceId: Long): CardUi? = cardUi[instanceId]

    fun setCardUi(instanceId: Long, ui: CardUi) {
        if (cardUi.put(instanceId, ui) != ui) requestSave()
    }

    fun resetClipping() {
        AudioEngine.resetClipping()
        _inputClipping.value = false
        _outputClipping.value = false
    }

    fun resetXRunCount() {
        AudioEngine.resetXRunCount()
        _xRunCount.value = 0
    }

    fun stopEngine() {
        metronome.stop()
        shutdownEngine(releaseUsb = true)
    }

    private fun shutdownEngine(releaseUsb: Boolean) {
        android.util.Log.i("AudioLifecycle", "RackViewModel.stopEngine(releaseUsb=$releaseUsb) -> native (thread=${Thread.currentThread().name})")
        stopRecording()
        AudioEngine.stop()
        if (releaseUsb) {
            UsbAudioManager.closeActiveDevice()
        }
        refreshSessionState(false)
    }

    /**
     * Starts or stops recording. Recorded over tracks, it is a take: added
     * to them when it stops, where it was played.
     */
    fun toggleRecording(context: Context, asTake: Boolean = playback.tracks.value.isNotEmpty()) {
        if (_isRecording.value) {
            stopRecording()
        } else {
            if (!_isEngineRunning.value) {
                _errorMessage.value = "Start the engine first to record"
                return
            }
            // A take adds a track
            if (asTake && playback.restoringNow()) return
            val dry = if (asTake) playback.beforeTake() else emptySet()
            val files = RecordingManager.startRecordingFiles(
                context, metronome.snapshot(),
                withBackingTracks = asTake && playback.tracks.value.isNotEmpty(),
            )
            _isRecording.value = files != null
            if (files == null) {
                _errorMessage.value = "Failed to start recording"
            } else {
                _recordingDurationSec.value = 0.0
            }
            playback.onRecordingStarted(files, asTake, dry)
        }
    }

    fun stopRecording() {
        if (_isRecording.value) {
            val duration = RecordingManager.getRecordingDurationSec()
            RecordingManager.stopRecording()
            _isRecording.value = false
            _recordingDurationSec.value = 0.0
            playback.onRecordingStopped(duration)
            metronome.refreshWaiting()
        }
    }

    fun removePlugin(position: Int) {
        // Off the main thread — VST removal triggers WineVstPlugin::deactivate
        // which waits up to 3s for the wine subprocess to exit + ~2s for the
        // X11 server's serverLoop to drain. On the main thread this trips
        // Android's input-dispatch ANR (5s) and the OS force-closes the app.
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (RackManager.removePlugin(position)) {
                    updateRackState()
                } else {
                    _errorMessage.value = "Failed to remove plugin at position $position"
                }
            } catch (e: Exception) {
                _errorMessage.value = "Failed to remove plugin: ${e.message}"
            }
        }
    }

    fun reorderPlugins(fromPos: Int, toPos: Int) {
        viewModelScope.launch {
            try {
                if (RackManager.reorder(fromPos, toPos)) {
                    requestSave(rack = true)
                    updateRackState()
                } else {
                    _errorMessage.value = "Failed to reorder plugins"
                }
            } catch (e: Exception) {
                _errorMessage.value = "Failed to reorder plugins: ${e.message}"
            }
        }
    }

    fun refreshRack(forceNewInstanceIds: Boolean = false) {
        updateRackState(forceNewInstanceIds)
    }

    fun setPluginFilePath(pluginIndex: Int, propertyUri: String, filePath: String) {
        viewModelScope.launch {
            try {
                com.varcain.guitarrackcraft.engine.NativeEngine.getInstance()
                    .setPluginFilePath(pluginIndex, propertyUri, filePath)
                requestSave(rack = true)
            } catch (e: Exception) {
                _errorMessage.value = "Failed to set file path: ${e.message}"
            }
        }
    }

    fun setParameter(pluginIndex: Int, portIndex: Int, value: Float) {
        viewModelScope.launch {
            try {
                RackManager.setParameter(pluginIndex, portIndex, value)
                requestSave(rack = true)
            } catch (e: Exception) {
                _errorMessage.value = "Failed to set parameter: ${e.message}"
            }
        }
    }

    fun getParameter(pluginIndex: Int, portIndex: Int): Float {
        return try {
            RackManager.getParameter(pluginIndex, portIndex)
        } catch (e: Exception) {
            0.0f
        }
    }

    /**
     * Returns the UI type to use for this plugin: last user choice if stored and still available,
     * otherwise the default (MODGUI > Native > Sliders).
     */
    fun getPreferredUiTypeForPlugin(pluginInfo: PluginInfo): UiType {
        val ctx = getApplication<Application>()
        val stored = PluginUiPreferenceManager.getStoredUiType(ctx, pluginInfo.fullId)
        return if (stored != null && pluginInfo.guiTypes.contains(stored)) stored
        else pluginInfo.preferredUiType
    }

    /** Persists the user's UI choice for this plugin so it is used when the plugin is added again. */
    fun setPreferredUiTypeForPlugin(pluginFullId: String, uiType: UiType) {
        PluginUiPreferenceManager.setStoredUiType(getApplication<Application>(), pluginFullId, uiType)
    }

    /** With [cards], the restored rack's: given to its cards by place, skipping effects that are missing. */
    private suspend fun updateRackStateNow(forceNewInstanceIds: Boolean = false, cards: List<SavedCard>? = null) {
        try {
            val plugins = RackManager.getRackPlugins()
            val oldList = _rackPlugins.value
            // Preserve instanceIds for plugins that stayed in the rack,
            // unless forceNewInstanceIds is set (e.g. after preset load which
            // removes and re-adds all plugins — the native UIs are detached
            // and Compose must tear down and recreate views).
            val availableOld = if (forceNewInstanceIds) emptyMap()
                else oldList.groupBy { it.pluginId }.mapValues { it.value.toMutableList() }
            val list = plugins.mapIndexed { index, pluginInfo ->
                val fullId = pluginInfo.fullId
                val existing = availableOld[fullId]?.removeFirstOrNull()
                RackPlugin(
                    index = index,
                    name = pluginInfo.name.ifEmpty { pluginInfo.id },
                    pluginId = fullId,
                    instanceId = existing?.instanceId ?: RackPlugin.nextInstanceId()
                )
            }
            // The cards as they were shown, once the rack is as saved
            if (cards != null) {
                var next = 0
                list.forEach { p ->
                    while (next < cards.size && cards[next].pluginId != p.pluginId) next++
                    if (next < cards.size) cardUi[p.instanceId] = cards[next++].ui
                }
                pendingCards = null
            } else {
                // Found in place (a new screen in the same process)
                val pending = pendingCards?.takeIf { LastState.rackRestored && !restoringRack }
                if (pending != null && pending.map { it.pluginId } == list.map { it.pluginId }) {
                    list.forEachIndexed { i, p -> cardUi[p.instanceId] = pending[i].ui }
                    pendingCards = null
                }
            }
            cardUi.keys.retainAll(list.map { it.instanceId }.toSet())
            val changed = list.map { it.pluginId } != oldList.map { it.pluginId }
            _rackPlugins.value = list
            if (changed) requestSave(rack = true)
            android.util.Log.i("AudioLifecycle", "updateRackState: ok size=${plugins.size} forceNewInstanceIds=$forceNewInstanceIds")
        } catch (e: Exception) {
            _errorMessage.value = "Failed to get rack plugins: ${e.message}"
            android.util.Log.e("AudioLifecycle", "updateRackState: failed (keeping previous list to avoid tearing down X11 UIs): ${e.message}", e)
        }
    }

    private fun updateRackState(forceNewInstanceIds: Boolean = false) {
        viewModelScope.launch {
            updateRackStateNow(forceNewInstanceIds)
        }
    }

    private suspend fun <T> withBlockingOperation(label: String, block: suspend () -> T): T {
        _blockingOperation.value = label
        return try {
            block()
        } finally {
            _blockingOperation.value = null
            if (savePending) {
                savePending = false
                saveLastState()
            }
        }
    }

    private fun ensureRecentManager(ctx: Context): RecentPresetsManager {
        return recentPresetsManager ?: RecentPresetsManager(ctx).also { recentPresetsManager = it }
    }

    fun refreshPresets(ctx: Context) {
        _presetList.value = presetManager.listPresets(ctx)
        _recentPresets.value = ensureRecentManager(ctx).getRecents()
    }

    fun savePreset(ctx: Context, name: String) {
        viewModelScope.launch {
            val ok = try {
                withBlockingOperation("Saving preset") {
                    metronome.refreshWaiting()
                    val snapshot = metronome.snapshot()
                    withContext(Dispatchers.IO) {
                        presetManager.savePreset(ctx, name, snapshot)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("AudioLifecycle", "savePreset failed: ${e.message}", e)
                false
            }
            if (ok) {
                ensureRecentManager(ctx).addRecent(name)
                refreshPresets(ctx)
                _presetMessage.value = "Preset '$name' saved"
            } else {
                _presetMessage.value = "Failed to save preset"
            }
        }
    }

    fun loadPreset(ctx: Context, name: String) {
        if (refuseWhileRestoring()) return
        viewModelScope.launch {
            val result = loadIntoRack { presetManager.loadPreset(ctx, name) }
            if (result != null) {
                ensureRecentManager(ctx).addRecent(name)
                refreshPresets(ctx)
            }
            _presetMessage.value = when {
                result == null -> "Failed to load preset"
                result.problem != null -> "Preset '$name' loaded, ${result.problem}"
                else -> "Preset '$name' loaded"
            }
        }
    }

    /**
     * Loads a preset into the rack by [load], blocking the screen meanwhile,
     * and saves the rack after. Null if it couldn't be loaded.
     */
    private suspend fun loadIntoRack(load: () -> PresetLoad?): PresetLoad? {
        val engine = NativeEngine.getInstance()
        return try {
            withBlockingOperation("Loading preset") {
                val loaded = runCatching {
                    withContext(Dispatchers.IO) {
                        engine.setChainBypass(true)
                        try {
                            load()
                        } finally {
                            engine.setChainBypass(false)
                        }
                    }
                }
                if (loaded.isFailure || loaded.getOrNull() != null) {
                    // Whatever it got to, the rack is shown and saved as it is now
                    updateRackStateNow(forceNewInstanceIds = true)
                    requestSave(rack = true)
                }
                loaded.getOrThrow()?.also { it.metronome?.let(metronome::restore) }
            }
        } catch (e: Exception) {
            android.util.Log.e("AudioLifecycle", "Loading a preset failed: ${e.message}", e)
            null
        }
    }

    /**
     * Loads a recording's preset into the rack. With [onDone], it is told
     * how it went (null if it didn't load) instead of the rack's message.
     */
    fun loadRecordingPreset(json: String, onDone: ((PresetLoad?) -> Unit)? = null) {
        if (refuseWhileRestoring()) {
            onDone?.invoke(null)
            return
        }
        viewModelScope.launch {
            val result = loadIntoRack { presetManager.loadPresetFromJson(json) }
            when {
                onDone != null -> onDone(result)
                result == null -> _presetMessage.value = "Failed to load recording preset"
                result.problem != null -> _presetMessage.value = "Recording preset loaded, ${result.problem}"
                else -> _presetMessage.value = "Recording preset loaded"
            }
        }
    }

    fun deletePreset(ctx: Context, name: String) {
        viewModelScope.launch {
            presetManager.deletePreset(ctx, name)
            ensureRecentManager(ctx).removeRecent(name)
            refreshPresets(ctx)
            _presetMessage.value = "Preset '$name' deleted"
        }
    }

    fun getPresetJson(ctx: Context, name: String): String? {
        return presetManager.getPresetJson(ctx, name)
    }

    fun clearRecentPresets(ctx: Context) {
        ensureRecentManager(ctx).clearRecents()
        _recentPresets.value = emptyList()
    }

    fun clearError() {
        _errorMessage.value = null
    }

    fun clearPresetMessage() {
        _presetMessage.value = null
    }

    override fun onCleared() {
        super.onCleared()
        getApplication<Application>().unregisterActivityLifecycleCallbacks(activityCallbacks)
        UsbAudioManager.unregisterHotplugReceiver()
    }

    companion object {
        private const val SAVE_DELAY_MS = 500L
        /** How long the app runs after restoring before its start counts as done. */
        private const val START_SETTLE_MS = 10_000L
    }
}

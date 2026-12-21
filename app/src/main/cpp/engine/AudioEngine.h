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

#ifndef GUITARRACKCRAFT_AUDIO_ENGINE_H
#define GUITARRACKCRAFT_AUDIO_ENGINE_H

#include <oboe/Oboe.h>
#include <atomic>
#include <limits>
#include <memory>
#include <string>
#include <unordered_map>
#include <vector>
#include "plugin/PluginChain.h"
#include "AudioRecorder.h"
#include "Metronome.h"
#include "PlaybackSession.h"
#include "usb/UacStream.h"

namespace guitarrackcraft {

/**
 * Audio engine using Oboe for low-latency audio I/O.
 * Processes audio through the plugin chain in real-time.
 */
class AudioEngine : public oboe::AudioStreamCallback {
public:
    AudioEngine();
    ~AudioEngine();

    /**
     * Start audio processing.
     * @param sampleRate Desired sample rate (will use device default if not supported)
     * @return true if started successfully
     */
    bool start(float sampleRate = 48000.0f, int32_t inputDeviceId = 0,
               int32_t outputDeviceId = 0, int32_t bufferFrames = 0);

    /**
     * Start audio processing using userspace USB Audio Class (UAC 1.0/2.0).
     * Caller owns usbFd and must keep it open until stop() returns.
     */
    bool startUsb(int usbFd, const uint8_t* rawDescriptors, size_t descriptorsLen,
                  float sampleRate = 48000.0f, int32_t bufferFrames = 0,
                  int32_t inputChannel = 0);

    /**
     * True if a Direct USB UAC stream is active and its RT thread is still alive.
     */
    bool isUsbStreamAlive() const;

    /**
     * Set Direct USB Audio output gain (0.0–1.0), smoothly ramped on the RT thread.
     * Used to mirror Android's hardware media volume buttons when bypassing AudioFlinger.
     */
    void setUsbOutputGain(float gain);

    /**
     * Stop audio processing.
     */
    void stop();

    /**
     * Check if engine is running.
     */
    bool isRunning() const;

    /**
     * Get the plugin chain (for adding/removing plugins).
     */
    PluginChain& getChain() { return chain_; }
    const PluginChain& getChain() const { return chain_; }

    /**
     * Get current sample rate.
     */
    float getSampleRate() const { return sampleRate_; }

    /**
     * Get actual callback frame count (buffer size used by the audio callback).
     */
    uint32_t getCallbackFrameCount() const { return callbackFrameCount_; }

    struct StreamInfo {
        bool isAAudio = false;         // AAudio vs OpenSL ES
        bool inputExclusive = false;   // Exclusive sharing mode granted
        bool outputExclusive = false;
        bool inputLowLatency = false;  // LowLatency performance mode granted
        bool outputLowLatency = false;
        bool outputMMap = false;       // MMAP used (lowest path)
        bool outputCallback = true;    // Using data callback
        int32_t framesPerBurst = 0;    // Hardware burst size
        // Direct USB UAC fields
        bool isUsbUac = false;
        int32_t uacVersion = 0;        // 1 or 2
        int32_t usbBitDepth = 0;       // 16, 24, or 32
        int32_t usbCaptureChannels = 0;
        int32_t usbPlaybackChannels = 0;
    };

    /**
     * Get stream configuration info for the low-latency checklist.
     */
    StreamInfo getStreamInfo() const;

    /**
     * Get current latency in milliseconds.
     */
    double getLatencyMs() const;

    /**
     * Get input peak level (0.0–1.0).
     */
    float getInputLevel() const;

    /**
     * Get output peak level (0.0–1.0).
     */
    float getOutputLevel() const;

    /**
     * Get CPU load (0.0–1.0) from processing time vs buffer duration.
     */
    float getCpuLoad() const;

    /**
     * Get the audio xrun (underrun/overrun) count from the output stream,
     * plus the Wine VST underruns, since start or the last resetXRunCount().
     */
    int32_t getXRunCount() const;

    /** Counts xruns from zero again (call when user taps to reset). */
    void resetXRunCount();

    /**
     * True if input has clipped (peak >= 0.99).
     */
    bool isInputClipping() const;

    /**
     * True if output has clipped (peak >= 0.99).
     */
    bool isOutputClipping() const;

    /**
     * Clear clipping indicators (call when user taps to reset).
     */
    void resetClipping();

    /**
     * Bypass chain processing (audio passthrough). Use during preset loading
     * to prevent the audio thread from processing a partially-built chain.
     */
    void setChainBypass(bool bypass) { chainBypass_.store(bypass); }

    /**
     * Get the audio recorder for real-time recording of raw input and processed output.
     */
    AudioRecorder& getRecorder() { return recorder_; }
    Metronome& getMetronome() { return metronome_; }

    /**
     * Starts recording what goes into the rack (raw, mono) and what comes out
     * of it (processed, stereo), before the session's direct tracks are mixed
     * in: a take of the guitar alone.
     */
    bool startRecording(const std::string& rawPath, const std::string& processedPath,
                        bool awaitPlayback = false);

    /**
     * Starts recording the whole output, the session's direct tracks mixed
     * in, as the processed file (raw is the rack's input): a mix, bounced.
     */
    bool startMixRecording(const std::string& rawPath, const std::string& mixPath);

    /**
     * Timeline position (seconds) the recording in progress starts at:
     * before 0 when started just before the transport at 0. A standalone
     * click anchors at zero. NaN without playback or an audible click.
     */
    double getTakeStartSec() const;
    double getRecordingPositionSec() const;

    /** Input plus output latency, to place a take where it was played. */
    double getRoundTripLatencyMs() const;

    // --- Playback session (tracks to play along with) ---

    PlaybackSession& getSession() { return session_; }

    /**
     * Loads a WAV into a session slot, resampled to the engine rate, with a
     * take's processed WAV (recordedPath, may be empty) for the Recorded tone.
     * The engine must be running (sample rate known). Returns the rate it
     * was loaded at, 0 if it wasn't.
     */
    float loadSessionTrack(int slot, const std::string& sourcePath, const std::string& recordedPath,
                          TrackTone tone, float gain, float pan, double offsetSec);

    /** Mutes the live input where it goes into the rack, ramped. */
    void setLiveMuted(bool muted) { liveGainTarget_.store(muted ? 0.0f : 1.0f); }

    // Oboe AudioStreamCallback implementation
    oboe::DataCallbackResult onAudioReady(
        oboe::AudioStream* audioStream,
        void* audioData,
        int32_t numFrames) override;

    void onErrorBeforeClose(oboe::AudioStream* oboeStream, oboe::Result error) override;
    void onErrorAfterClose(oboe::AudioStream* oboeStream, oboe::Result error) override;

private:
    std::unique_ptr<oboe::AudioStream> inputStream_;
    std::unique_ptr<oboe::AudioStream> outputStream_;
    std::unique_ptr<UacStream> uacStream_;
    PluginChain chain_;
    float sampleRate_;
    int32_t inputDeviceId_ = 0;
    int32_t outputDeviceId_ = 0;
    int32_t requestedBufferFrames_ = 0;
    uint32_t callbackFrameCount_ = 0;  // Power-of-2 frames per audio callback
    std::atomic<bool> isRunning_;
    std::atomic<bool> chainBypass_{false};  // skip chain processing (passthrough)

    // Audio buffers for processing
    std::vector<float> inputBuffer_;
    std::vector<float> outputBufferLeft_;
    std::vector<float> outputBufferRight_;
    
    // Temporary buffers for plugin chain
    const float* inputPtrs_[2];
    float* outputPtrs_[2];

    // Level metering and CPU (written from audio thread, read from UI)
    std::atomic<float> inputPeakLevel_{0.0f};
    std::atomic<float> outputPeakLevel_{0.0f};
    std::atomic<float> cpuLoad_{0.0f};
    std::atomic<bool> inputClipping_{false};
    std::atomic<bool> outputClipping_{false};
    float inputPeakHold_{0.0f};
    float outputPeakHold_{0.0f};

    // Aggregated subprocess (wine VST) load. Sampled periodically from the
    // audio callback (every ~1s) so the UI's getCpuLoad includes VSTs that
    // run out-of-process. Without this, a Helix Native that's saturating the
    // wine subprocess shows 1% CPU because the audio thread itself is idle —
    // the wine subprocess is the bottleneck and it isn't measured here. Its
    // xruns come from the chain's underrun count.
    std::atomic<float>   vstCpuLoad_{0.0f};
    // Counts at start or the last resetXRunCount(): the stream's and the
    // chain's counters can't be reset, so they are counted from these
    std::atomic<int32_t> streamXRunBase_{0};
    std::atomic<int32_t> vstUnderrunBase_{0};
    int32_t streamXRuns() const;
    /** Per-plugin last-sampled jiffies counter, keyed by subprocess pid.
     *  Lives in audio-callback context — only touched at periodic-sample
     *  cadence (not every callback). */
    std::unordered_map<int, uint64_t> vstLastJiffies_;
    /** Wall-time when vstLastJiffies_ was last updated (clock_gettime ns). */
    uint64_t vstLastSampleNs_{0};
    /** Accumulated frames since last /proc sample (~1 Hz regardless of block size). */
    uint32_t vstSampleFrames_{0};
    /** Accumulated frames since last 1 Hz peak/xrun debug log (avoids per-block steady_clock calls). */
    uint32_t debugLogFrames_{0};

    static constexpr float kClippingThreshold = 0.99f;
    static constexpr float kPeakDecay = 0.95f;

    // Direct USB output gain (mirrors Android media volume; smoothed in UAC callback)
    std::atomic<float> usbOutputGain_{1.0f};
    float usbCurrentGain_{1.0f};

    // Playback session
    PlaybackSession session_;
    Metronome metronome_;
    std::vector<float> directLeft_;      // session tracks mixed after the rack
    std::vector<float> directRight_;
    std::vector<float> rackInput_;       // session tracks going through the rack
    std::vector<float> chainInput_;      // live input plus rackInput_
    std::atomic<float> liveGainTarget_{1.0f};
    float liveGain_{1.0f};               // audio thread: ramps to liveGainTarget_

    // Where the take being recorded sits on the session timeline
    static constexpr int64_t kNoTakeStart = std::numeric_limits<int64_t>::min();
    std::atomic<bool> takeArmed_{false};       // set when recording starts
    std::atomic<int64_t> takeStartFrame_{kNoTakeStart};
    std::atomic<int64_t> recordingPosition_{-1};
    std::atomic<bool> recordMix_{false};       // recording the output, not the rack's
    int64_t takeFramesFed_{0};                 // audio thread
    bool takeAnchored_{false};                 // audio thread
    bool takeSettling_{false};                 // audio thread: not fed yet, see processAudioBlock

    AudioRecorder recorder_;

    bool createAudioStreams(float sampleRate);
    void closeStreams();
    void processAudioBlock(const float* liveInputMono, float* outLeft,
                           float* outRight, int32_t numFrames);
};

} // namespace guitarrackcraft

#endif // GUITARRACKCRAFT_AUDIO_ENGINE_H

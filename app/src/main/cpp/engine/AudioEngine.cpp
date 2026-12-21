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

#include "AudioEngine.h"
#include "utils/WavIO.h"
#include "utils/ThreadUtils.h"
#include <oboe/OboeExtensions.h>
#include <android/log.h>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <unistd.h>
#include <algorithm>
#include <thread>

#define LOG_TAG "AudioEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace guitarrackcraft {

AudioEngine::AudioEngine()
    : sampleRate_(48000.0f)
    , isRunning_(false)
{
    inputPtrs_[0] = nullptr;
    inputPtrs_[1] = nullptr;
    outputPtrs_[0] = nullptr;
    outputPtrs_[1] = nullptr;
}

AudioEngine::~AudioEngine() {
    stop();
}

bool AudioEngine::start(float sampleRate, int32_t inputDeviceId,
                        int32_t outputDeviceId, int32_t bufferFrames) {
    LOGI("start() ENTER tid=%ld sampleRate=%.0f inputDev=%d outputDev=%d bufFrames=%d isRunning_=%d",
         getTid(), sampleRate, inputDeviceId, outputDeviceId, bufferFrames, isRunning_ ? 1 : 0);
    if (isRunning_) {
        LOGI("start() early return (already running)");
        return true;
    }

    sampleRate_ = sampleRate;
    inputDeviceId_ = inputDeviceId;
    outputDeviceId_ = outputDeviceId;
    requestedBufferFrames_ = bufferFrames;

    if (!createAudioStreams(sampleRate)) {
        LOGE("Failed to create audio streams");
        return false;
    }

    // Activate plugin chain with the power-of-2 callback frame count
    // so convolver plugins configure their partition size correctly
    LOGI("Using callback frame count: %u (power-of-2)", callbackFrameCount_);
    vstSampleFrames_ = 0;
    streamXRunBase_.store(0);
    vstUnderrunBase_.store(chain_.getUnderrunCount());
    debugLogFrames_ = 0;
    chain_.setSampleRate(sampleRate_, callbackFrameCount_);
    chain_.activate();

    isRunning_ = true;
    LOGI("start() EXIT tid=%ld Audio engine started at %.0f Hz", getTid(), sampleRate_);
    return true;
}

bool AudioEngine::startUsb(int usbFd, const uint8_t* rawDescriptors, size_t descriptorsLen,
                           float sampleRate, int32_t bufferFrames, int32_t inputChannel) {
    LOGI("startUsb() ENTER tid=%ld fd=%d descLen=%zu sampleRate=%.0f bufFrames=%d inputCh=%d isRunning_=%d",
         getTid(), usbFd, descriptorsLen, sampleRate, bufferFrames, inputChannel, isRunning_ ? 1 : 0);
    if (isRunning_) {
        LOGI("startUsb() early return (already running)");
        return true;
    }

    // Ensure any stale UAC/Oboe state is cleaned up before starting.
    if (uacStream_) {
        uacStream_->stop();
        uacStream_.reset();
    }

    UacStreamConfig cfg;
    cfg.requestedSampleRate = sampleRate > 0.0f ? static_cast<uint32_t>(sampleRate) : 48000u;
    cfg.requestedBlockFrames = bufferFrames > 0 ? static_cast<uint32_t>(bufferFrames) : 0u;
    cfg.inputChannel = inputChannel;

    auto stream = std::make_unique<UacStream>();
    // Start with isRunning_=false so the RT callback emits silence while we size buffers
    // and activate the plugin chain.
    if (!stream->start(usbFd, rawDescriptors, descriptorsLen, cfg,
                       [this](const float* inMono, float* outL, float* outR, uint32_t numFrames) {
                           if (!isRunning_.load(std::memory_order_acquire) || numFrames == 0) {
                               std::memset(outL, 0, numFrames * sizeof(float));
                               std::memset(outR, 0, numFrames * sizeof(float));
                               return;
                           }
                           processAudioBlock(inMono, outL, outR, static_cast<int32_t>(numFrames));
                           const float targetGain = usbOutputGain_.load(std::memory_order_relaxed);
                           if (usbCurrentGain_ != targetGain) {
                               const float maxStep = 1.0f / std::max(1.0f, sampleRate_ * 0.005f);
                               for (uint32_t f = 0; f < numFrames; ++f) {
                                   float diff = targetGain - usbCurrentGain_;
                                   if (std::fabs(diff) <= maxStep) {
                                       usbCurrentGain_ = targetGain;
                                   } else {
                                       usbCurrentGain_ += (diff > 0.0f ? maxStep : -maxStep);
                                   }
                                   outL[f] *= usbCurrentGain_;
                                   outR[f] *= usbCurrentGain_;
                               }
                           } else if (usbCurrentGain_ != 1.0f) {
                               const float g = usbCurrentGain_;
                               for (uint32_t f = 0; f < numFrames; ++f) {
                                   outL[f] *= g;
                                   outR[f] *= g;
                               }
                           }
                       })) {
        LOGE("startUsb(): UacStream::start failed");
        return false;
    }

    UacStreamStatus status = stream->getStatus();
    sampleRate_ = static_cast<float>(status.sampleRate);
    callbackFrameCount_ = status.blockFrames;

    // Pre-size buffers before enabling processing (prevents cold-start crash when Oboe never ran).
    inputBuffer_.assign(callbackFrameCount_, 0.0f);
    outputBufferLeft_.assign(callbackFrameCount_, 0.0f);
    outputBufferRight_.assign(callbackFrameCount_, 0.0f);
    directLeft_.assign(callbackFrameCount_, 0.0f);
    directRight_.assign(callbackFrameCount_, 0.0f);
    rackInput_.assign(callbackFrameCount_, 0.0f);
    chainInput_.assign(callbackFrameCount_, 0.0f);
    session_.setSampleRate(sampleRate_);
    vstSampleFrames_ = 0;
    streamXRunBase_.store(0);
    vstUnderrunBase_.store(chain_.getUnderrunCount());
    debugLogFrames_ = 0;

    uacStream_ = std::move(stream);

    LOGI("startUsb(): activating chain at %.0f Hz, block=%u", sampleRate_, callbackFrameCount_);
    chain_.setSampleRate(sampleRate_, callbackFrameCount_);
    chain_.activate();

    // Clear any transient xruns accumulated while chain_.activate() launched plugins/Wine.
    uacStream_->resetXRunCount();
    usbCurrentGain_ = usbOutputGain_.load(std::memory_order_relaxed);
    isRunning_.store(true, std::memory_order_release);
    LOGI("startUsb() EXIT tid=%ld Direct USB UAC%d started at %.0f Hz",
         getTid(), status.uacVersion, sampleRate_);
    return true;
}

bool AudioEngine::isUsbStreamAlive() const {
    return uacStream_ && uacStream_->isRunning();
}

void AudioEngine::setUsbOutputGain(float gain) {
    usbOutputGain_.store(std::clamp(gain, 0.0f, 1.0f), std::memory_order_relaxed);
}

void AudioEngine::stop() {
    LOGI("stop() entered tid=%ld isRunning_=%d hasUac=%d",
         getTid(), isRunning_.load() ? 1 : 0, uacStream_ ? 1 : 0);

    // Signal callbacks to stop immediately.
    const bool wasRunning = isRunning_.exchange(false, std::memory_order_acq_rel);

    // Unconditionally stop and join UAC RT thread BEFORE chain_.deactivate() and BEFORE
    // returning (so Kotlin can safely close the USB fd). Runs even if !wasRunning
    // (e.g., after a disconnect or half-started stream).
    if (uacStream_) {
        LOGI("stop() stopping UacStream");
        uacStream_->stop();
        uacStream_.reset();
    }

    if (recorder_.isRecording()) {
        recorder_.stopRecording();
    }

    if (wasRunning) {
        LOGI("stop() calling chain_.deactivate()");
        chain_.deactivate();
    }

    closeStreams();
    // The tracks stop with the engine, not to go on by themselves when it starts again
    session_.stop();
    metronome_.stop();
    LOGI("stop() done");
}

bool AudioEngine::isRunning() const {
    return isRunning_;
}

AudioEngine::StreamInfo AudioEngine::getStreamInfo() const {
    StreamInfo info;
    if (uacStream_) {
        auto s = uacStream_->getStatus();
        info.isUsbUac = true;
        info.uacVersion = s.uacVersion;
        info.usbBitDepth = static_cast<int32_t>(s.bitDepth);
        info.usbCaptureChannels = static_cast<int32_t>(s.captureChannels);
        info.usbPlaybackChannels = static_cast<int32_t>(s.playbackChannels);
        info.framesPerBurst = static_cast<int32_t>(s.blockFrames);
        return info;
    }
    if (outputStream_) {
        info.isAAudio = outputStream_->getAudioApi() == oboe::AudioApi::AAudio;
        info.outputExclusive = outputStream_->getSharingMode() == oboe::SharingMode::Exclusive;
        info.outputLowLatency = outputStream_->getPerformanceMode() == oboe::PerformanceMode::LowLatency;
        info.outputMMap = oboe::OboeExtensions::isMMapUsed(outputStream_.get());
        info.outputCallback = true; // always using callback
        info.framesPerBurst = outputStream_->getFramesPerBurst();
    }
    if (inputStream_) {
        info.inputExclusive = inputStream_->getSharingMode() == oboe::SharingMode::Exclusive;
        info.inputLowLatency = inputStream_->getPerformanceMode() == oboe::PerformanceMode::LowLatency;
    }
    return info;
}

double AudioEngine::getLatencyMs() const {
    if (uacStream_) {
        return uacStream_->getLatencyMs();
    }
    if (!outputStream_) {
        return 0.0;
    }
    
    int64_t framesWritten = outputStream_->getFramesWritten();
    int64_t framesRead = outputStream_->getFramesRead();
    int32_t bufferSize = outputStream_->getBufferSizeInFrames();
    
    double latencyFrames = bufferSize + (framesWritten - framesRead);
    return (latencyFrames / sampleRate_) * 1000.0;
}

float AudioEngine::getInputLevel() const {
    return inputPeakLevel_.load();
}

float AudioEngine::getOutputLevel() const {
    return outputPeakLevel_.load();
}

float AudioEngine::getCpuLoad() const {
    /* Audio-thread load (cpuLoad_) measures chain.process() wall time vs
     * buffer duration. For LV2 plugins (in-process), that's the real
     * processing cost. For VST plugins (out-of-process via wine), it
     * measures only the shm push/pull — the wine subprocess does the
     * actual work on different threads in another address space. Reporting
     * the max of the two captures the bottleneck either way. */
    return std::max(cpuLoad_.load(), vstCpuLoad_.load());
}

int32_t AudioEngine::streamXRuns() const {
    if (uacStream_) {
        return uacStream_->getXRunCount();
    }
    if (outputStream_) {
        auto result = outputStream_->getXRunCount();
        return result ? result.value() : 0;
    }
    return 0;
}

int32_t AudioEngine::getXRunCount() const {
    /* Oboe-side xruns only happen when the audio thread itself misses a
     * deadline. VST plugins under wine zero-fill on their own (the audio
     * thread sees full buffers, just silent) — so Oboe never knows. Add
     * the chain's underrun count so the UI's "xruns" reflects both.
     * A stream counter below its base has started over: a new stream.
     * The chain's count only grows; its base is read first so a reset in
     * between can't make it negative. */
    const int32_t streamBase = streamXRunBase_.load();
    const int32_t stream = streamXRuns();
    const int32_t vstBase = vstUnderrunBase_.load();
    const int32_t vst = chain_.getUnderrunCount();
    return (stream >= streamBase ? stream - streamBase : stream) + (vst - vstBase);
}

void AudioEngine::resetXRunCount() {
    streamXRunBase_.store(streamXRuns());
    vstUnderrunBase_.store(chain_.getUnderrunCount());
}

bool AudioEngine::isInputClipping() const {
    return inputClipping_.load();
}

bool AudioEngine::isOutputClipping() const {
    return outputClipping_.load();
}

void AudioEngine::resetClipping() {
    inputClipping_.store(false);
    outputClipping_.store(false);
}

// --- Playback session ---

float AudioEngine::loadSessionTrack(int slot, const std::string& sourcePath,
                                   const std::string& recordedPath, TrackTone tone,
                                   float gain, float pan, double offsetSec) {
    if (!isRunning_) {
        LOGE("loadSessionTrack: engine not running");
        return 0.0f;
    }
    // The rate it is loaded at: a restart at another rate meanwhile makes setTrack refuse it
    const float rate = session_.sampleRate();
    auto load = [rate](const std::string& path) -> std::unique_ptr<TrackAudio> {
        std::vector<float> samples;
        uint32_t fileRate = 44100;
        uint32_t numChannels = 1;
        if (!guitarrackcraft::readWavFile(path, samples, fileRate, numChannels)) return nullptr;
        auto track = TrackAudio::fromInterleaved(samples, numChannels, fileRate, rate);
        if (track) {
            LOGI("Track loaded: %zu frames, %zu channel(s) at %.0f Hz (from %u Hz, %u channel(s)): %s",
                 track->frames(), track->channels.size(), rate, fileRate, numChannels,
                 path.c_str());
        }
        return track;
    };
    auto source = load(sourcePath);
    if (!source) {
        LOGE("loadSessionTrack: no audio in %s", sourcePath.c_str());
        return 0.0f;
    }
    std::unique_ptr<TrackAudio> recorded;
    if (!recordedPath.empty()) {
        recorded = load(recordedPath);
        if (!recorded) LOGE("loadSessionTrack: no audio in %s", recordedPath.c_str());
    }
    const auto offset = static_cast<int64_t>(std::llround(offsetSec * rate));
    return session_.setTrack(slot, std::move(source), std::move(recorded), tone, gain, pan, offset) ? rate : 0.0f;
}

bool AudioEngine::startRecording(const std::string& rawPath, const std::string& processedPath,
                                 bool awaitPlayback) {
    session_.expectPlay(awaitPlayback);
    recordMix_.store(false);
    recordingPosition_.store(-1);
    takeStartFrame_.store(kNoTakeStart);
    takeArmed_.store(true);
    return recorder_.startRecording(rawPath, processedPath, sampleRate_);
}

bool AudioEngine::startMixRecording(const std::string& rawPath, const std::string& mixPath) {
    session_.expectPlay(true);
    recordMix_.store(true);
    recordingPosition_.store(-1);
    takeStartFrame_.store(kNoTakeStart);
    takeArmed_.store(true);
    return recorder_.startRecording(rawPath, mixPath, sampleRate_);
}

double AudioEngine::getRecordingPositionSec() const {
    const int64_t frame = recordingPosition_.load(std::memory_order_relaxed);
    const float rate = session_.sampleRate();
    return recorder_.isRecording() && frame >= 0 && rate > 0.0f
        ? static_cast<double>(frame) / rate : std::numeric_limits<double>::quiet_NaN();
}

double AudioEngine::getTakeStartSec() const {
    const int64_t frame = takeStartFrame_.load();
    const float rate = session_.sampleRate();
    return frame != kNoTakeStart && rate > 0.0f ? static_cast<double>(frame) / rate
                                                : std::numeric_limits<double>::quiet_NaN();
}

double AudioEngine::getRoundTripLatencyMs() const {
    if (uacStream_) {
        return uacStream_->getLatencyMs();  // capture to playback already
    }
    if (inputStream_ && outputStream_) {
        auto in = inputStream_->calculateLatencyMillis();
        auto out = outputStream_->calculateLatencyMillis();
        if (in && out) return in.value() + out.value();
    }
    return 2.0 * getLatencyMs();
}

void AudioEngine::processAudioBlock(const float* liveInputMono,
                                    float* outLeft,
                                    float* outRight,
                                    int32_t numFrames) {
    // Session tracks: those with the Rack tone go into the rack with the
    // live input (Oboe mic / Direct USB UAC); the others are mixed in after.
    const bool buffersFit = static_cast<size_t>(numFrames) <= directLeft_.size() &&
                            static_cast<size_t>(numFrames) <= chainInput_.size();
    // A take starting is seen before rendering: tracks switched out of the
    // rack for it were switched before it was armed, so this render plays
    // them so. It waits for them to fade out of the rack (below).
    const bool recording = recorder_.isRecording();
    if (takeArmed_.load(std::memory_order_relaxed) && takeArmed_.exchange(false)) {
        takeFramesFed_ = 0;
        takeAnchored_ = false;
        takeSettling_ = true;
    }
    PlaybackSession::Block session;
    if (buffersFit) {
        session = session_.render(directLeft_.data(), directRight_.data(), rackInput_.data(), numFrames);
    }
    const bool rackTracks = session.active && session.rack;
    const bool directTracks = session.active && session.direct;

    const float liveTarget = liveGainTarget_.load(std::memory_order_relaxed);
    const float* activeInput = liveInputMono;
    if (buffersFit && (rackTracks || liveGain_ != 1.0f || liveTarget != 1.0f)) {
        const float maxStep = 1.0f / std::max(1.0f, sampleRate_ * PlaybackSession::kFadeSeconds);
        float* in = chainInput_.data();
        for (int32_t i = 0; i < numFrames; ++i) {
            const float diff = liveTarget - liveGain_;
            if (diff != 0.0f) {
                liveGain_ = std::fabs(diff) <= maxStep ? liveTarget : liveGain_ + (diff > 0.0f ? maxStep : -maxStep);
            }
            in[i] = liveInputMono[i] * liveGain_ + (rackTracks ? rackInput_[i] : 0.0f);
        }
        activeInput = in;
    }

    // Input peak metering and clipping
    float inputPeak = 0.0f;
    bool inputClip = false;
    for (int32_t i = 0; i < numFrames; ++i) {
        float s = std::fabs(activeInput[i]);
        if (s > inputPeak) inputPeak = s;
        if (s >= kClippingThreshold) inputClip = true;
    }
    inputPeakHold_ = std::max(inputPeak, inputPeakHold_ * kPeakDecay);
    inputPeakLevel_.store(inputPeakHold_);
    if (inputClip) inputClipping_.store(true);

    // Set up input pointers (mono guitar input -> stereo)
    inputPtrs_[0] = activeInput;
    inputPtrs_[1] = activeInput;

    // Set up output pointers
    outputPtrs_[0] = outLeft;
    outputPtrs_[1] = outRight;

    // Skip chain processing when bypassed (during preset load)
    if (chainBypass_.load()) {
        std::memcpy(outLeft, activeInput, static_cast<size_t>(numFrames) * sizeof(float));
        std::memcpy(outRight, activeInput, static_cast<size_t>(numFrames) * sizeof(float));
    } else {
        // Process through plugin chain (measure CPU time)
        double bufferDurationMs = (numFrames / static_cast<double>(sampleRate_)) * 1000.0;
        auto t0 = std::chrono::high_resolution_clock::now();
        chain_.process(inputPtrs_, outputPtrs_, numFrames);
        auto t1 = std::chrono::high_resolution_clock::now();
        double processMs = std::chrono::duration<double, std::milli>(t1 - t0).count();
        float load = static_cast<float>(processMs / bufferDurationMs);
        if (load > 1.0f) load = 1.0f;

        /* Sample subprocess (wine VST) CPU every ~1s of audio frames
         * (independent of block size). */
        vstSampleFrames_ += static_cast<uint32_t>(numFrames);
        uint32_t sampleInterval = sampleRate_ > 0.0f ? static_cast<uint32_t>(sampleRate_) : 48000u;
        if (vstSampleFrames_ >= sampleInterval) {
            vstSampleFrames_ = 0;
            struct timespec ts{};
            clock_gettime(CLOCK_MONOTONIC, &ts);
            uint64_t nowNs = (uint64_t)ts.tv_sec * 1'000'000'000ULL + ts.tv_nsec;
            uint64_t totalDeltaJiffies = 0;
            const size_t n = chain_.getSize();
            for (size_t i = 0; i < n; ++i) {
                guitarrackcraft::IPlugin* p = chain_.getPlugin((int)i);
                if (!p) continue;
                int pid = p->getSubprocessPid();
                if (pid <= 0) continue;
                char path[64];
                std::snprintf(path, sizeof(path), "/proc/%d/stat", pid);
                FILE* f = std::fopen(path, "r");
                if (!f) continue;
                char buf[512];
                size_t got = std::fread(buf, 1, sizeof(buf) - 1, f);
                std::fclose(f);
                if (got == 0) continue;
                buf[got] = 0;
                char* p2 = std::strrchr(buf, ')');
                if (!p2) continue;
                unsigned long long fields[16] = {0};
                int read = std::sscanf(p2 + 1,
                    " %*c %*d %*d %*d %*d %*d %*u %*u %*u %*u %*u %llu %llu",
                    &fields[13], &fields[14]);
                if (read != 2) continue;
                uint64_t cur = fields[13] + fields[14];
                auto it = vstLastJiffies_.find(pid);
                if (it != vstLastJiffies_.end()) {
                    totalDeltaJiffies += cur - it->second;
                    it->second = cur;
                } else {
                    vstLastJiffies_[pid] = cur;
                }
            }
            if (vstLastSampleNs_ > 0 && nowNs > vstLastSampleNs_) {
                uint64_t elapsedNs = nowNs - vstLastSampleNs_;
                long clk = sysconf(_SC_CLK_TCK);
                if (clk <= 0) clk = 100;
                double secs = (double)elapsedNs / 1.0e9;
                double frac = ((double)totalDeltaJiffies / (double)clk) / secs;
                if (frac > 1.0) frac = 1.0;
                vstCpuLoad_.store((float)frac);
            }
            vstLastSampleNs_ = nowNs;
        }
        cpuLoad_.store(load);
    }

    // Feed recorder (lock-free ring buffer write) with the rack's input and
    // output: the guitar alone, so takes can be layered. A mix being
    // recorded gets the output with the direct tracks, below.
    if (takeSettling_ && !session.rackLeaving) takeSettling_ = false;
    const bool feeding = recording && !takeSettling_;
    const bool settling = recording && takeSettling_;
    const int64_t takeFrame = feeding ? takeFramesFed_ : -1;
    const bool recordMix = recordMix_.load(std::memory_order_relaxed);
    if (feeding) {
        if (!takeAnchored_ && session.playingFrames > 0) {
            // Frames fed before the transport started were played over its start
            takeStartFrame_.store(session.startFrame - takeFramesFed_);
            takeAnchored_ = true;
        }
        takeFramesFed_ += numFrames;
        if (!recordMix) recorder_.feedAudio(activeInput, outLeft, outRight, numFrames);
    }

    if (directTracks) {
        for (int32_t i = 0; i < numFrames; ++i) {
            outLeft[i] += directLeft_[i];
            outRight[i] += directRight_[i];
        }
    }
    if (feeding && recordMix) recorder_.feedAudio(activeInput, outLeft, outRight, numFrames);

    // Monitor only, after both the guitar and mix recording taps.
    const auto monitor = metronome_.mix(outLeft, outRight, numFrames, sampleRate_,
                                        session, takeFrame, settling);
    if (recording) recordingPosition_.store(monitor.recordingPosition, std::memory_order_relaxed);
    // A first take played to the click has a timing reference too. Keep
    // this provisional so later playback can still anchor the take.
    if (monitor.standaloneClick && !recordMix && !takeAnchored_ &&
        takeStartFrame_.load(std::memory_order_relaxed) == kNoTakeStart) {
        takeStartFrame_.store(0);
    }

    // Output peak metering
    float outputPeak = 0.0f;
    bool outputClip = false;
    for (int32_t i = 0; i < numFrames; ++i) {
        float s = std::max(std::fabs(outLeft[i]), std::fabs(outRight[i]));
        if (s > outputPeak) outputPeak = s;
        if (s >= kClippingThreshold) outputClip = true;
    }
    outputPeakHold_ = std::max(outputPeak, outputPeakHold_ * kPeakDecay);
    outputPeakLevel_.store(outputPeakHold_);
    if (outputClip) outputClipping_.store(true);

    // Rate-limited debug: input/output levels (once per second by frame count, zero clock syscalls)
    debugLogFrames_ += static_cast<uint32_t>(numFrames);
    uint32_t logInterval = sampleRate_ > 0.0f ? static_cast<uint32_t>(sampleRate_) : 48000u;
    if (debugLogFrames_ >= logInterval) {
        debugLogFrames_ = 0;
        const char* track = !session.active ? "off"
            : rackTracks ? (directTracks ? "rack+mix" : "rack") : "mix";
        if (uacStream_) {
            LOGI("processAudioBlock: source=UAC tracks=%s numFrames=%d inPeak=%.4f outPeak=%.4f uacXruns=%d vstUnder=%d",
                 track, numFrames, inputPeak, outputPeak,
                 uacStream_->getXRunCount(), chain_.getUnderrunCount());
        } else {
            LOGI("processAudioBlock: source=mic tracks=%s numFrames=%d inPeak=%.4f outPeak=%.4f",
                 track, numFrames, inputPeak, outputPeak);
        }
    }
}

oboe::DataCallbackResult AudioEngine::onAudioReady(
    oboe::AudioStream* audioStream,
    void* audioData,
    int32_t numFrames) {
    // Debug: log callback thread still active (rate-limited) to correlate with closeStreams() tid
    {
        static std::atomic<int> enterCount{0};
        static auto lastEnterLog = std::chrono::steady_clock::now();
        int c = enterCount++;
        auto now = std::chrono::steady_clock::now();
        if (c < 3 || std::chrono::duration<double>(now - lastEnterLog).count() >= 5.0) {
            if (c >= 3) lastEnterLog = now;
            LOGI("onAudioReady ENTER tid=%ld (callback thread, count=%d)", getTid(), c);
        }
    }
    // Debug: log when callback bails due to shutdown (rate-limited)
    if (!isRunning_ || numFrames <= 0) {
        static std::atomic<int> bailCount{0};
        int c = bailCount++;
        if (c < 5 || (c % 50 == 0)) {
            LOGI("onAudioReady: bail tid=%ld !isRunning_=%d numFrames=%d (bail #%d)",
                 getTid(), isRunning_ ? 0 : 1, numFrames, c);
        }
        return oboe::DataCallbackResult::Continue;
    }
    // Only process when the output stream needs data (we do not set callback on input).
    if (audioStream != outputStream_.get()) {
        return oboe::DataCallbackResult::Continue;
    }

    // Clamp to pre-allocated buffer capacity (no heap allocation on RT thread).
    const int32_t bufCap = static_cast<int32_t>(
        std::min({inputBuffer_.size(), outputBufferLeft_.size(), outputBufferRight_.size()}));
    const int32_t procFrames = std::min(numFrames, bufCap);

    // Read live input (zero-pad short reads before processing). Also while it
    // is muted: that keeps the input stream drained.
    int32_t framesRead = 0;
    if (inputStream_) {
        auto result = inputStream_->read(inputBuffer_.data(), procFrames, 0);
        if (result == oboe::Result::OK) {
            framesRead = result.value();
        }
    }
    if (framesRead < procFrames) {
        std::memset(inputBuffer_.data() + framesRead, 0,
                    static_cast<size_t>(procFrames - framesRead) * sizeof(float));
    }

    processAudioBlock(inputBuffer_.data(),
                      outputBufferLeft_.data(),
                      outputBufferRight_.data(),
                      procFrames);

    // Copy to output (stereo: interleave; mono: mix)
    float* outputData = static_cast<float*>(audioData);
    int32_t numChannels = audioStream->getChannelCount();
    if (numChannels == 2) {
        for (int32_t i = 0; i < procFrames; ++i) {
            outputData[i * 2] = outputBufferLeft_[i];
            outputData[i * 2 + 1] = outputBufferRight_[i];
        }
        for (int32_t i = procFrames; i < numFrames; ++i) {
            outputData[i * 2] = 0.0f;
            outputData[i * 2 + 1] = 0.0f;
        }
    } else {
        for (int32_t i = 0; i < procFrames; ++i) {
            outputData[i] = (outputBufferLeft_[i] + outputBufferRight_[i]) * 0.5f;
        }
        for (int32_t i = procFrames; i < numFrames; ++i) {
            outputData[i] = 0.0f;
        }
    }

    return oboe::DataCallbackResult::Continue;
}

void AudioEngine::onErrorBeforeClose(oboe::AudioStream* oboeStream, oboe::Result error) {
    LOGE("onErrorBeforeClose tid=%ld stream=%p error=%s (set isRunning_=false so callback bails)",
         getTid(), static_cast<void*>(oboeStream), oboe::convertToText(error));
    // Signal callback to exit immediately; Oboe will close the stream after we return.
    isRunning_ = false;
}

void AudioEngine::onErrorAfterClose(oboe::AudioStream* oboeStream, oboe::Result error) {
    LOGE("onErrorAfterClose tid=%ld stream=%p error=%s", getTid(), static_cast<void*>(oboeStream), oboe::convertToText(error));
    isRunning_ = false;
    session_.stop();
    metronome_.stop();
    // Do NOT reset() the stream here. The underlying AAudio stream is already closed by
    // Oboe/the system (e.g. AudioBoost cancelling boost can trigger this). If we run
    // outputStream_.reset() on this thread, the destructor (~AAudioLoader) runs while
    // the audio callback thread may still be inside Oboe -> pthread_mutex_lock on
    // destroyed mutex (SIGABRT). Leave the stream object alive; stop() -> closeStreams()
    // will run later (from lifecycle or user) and destroy it on the main thread after
    // the 250ms sleep, when the callback thread is guaranteed idle.
}

bool AudioEngine::createAudioStreams(float sampleRate) {
    // Enable MMAP data path for lowest latency (must be set before opening streams).
    // Without this, AAudio uses the legacy non-MMAP path and cannot grant exclusive mode.
    oboe::OboeExtensions::setMMapEnabled(true);
    LOGI("MMAP supported=%d enabled=%d", oboe::OboeExtensions::isMMapSupported(),
         oboe::OboeExtensions::isMMapEnabled());

    // --- Input stream (mono, for guitar) ---
    // Force AAudio API — OpenSL ES cannot do exclusive or MMAP.
    // Oboe's QuirksManager may silently choose OpenSL ES otherwise.
    // Use a dedicated builder to avoid leaking input-only settings to output.
    // Do NOT set a callback on input — only the output stream drives the callback.
    // We read from the input inside the output stream's onAudioReady.
    oboe::AudioStreamBuilder inputBuilder;
    inputBuilder.setDirection(oboe::Direction::Input)
           ->setAudioApi(oboe::AudioApi::AAudio)
           ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
           ->setSharingMode(oboe::SharingMode::Exclusive)
           ->setFormat(oboe::AudioFormat::Float)
           ->setChannelCount(1)
           ->setSampleRate(static_cast<int32_t>(sampleRate))
           ->setInputPreset(oboe::InputPreset::VoiceRecognition);

    if (inputDeviceId_ != 0) {
        inputBuilder.setDeviceId(inputDeviceId_);
        LOGI("Input device ID set to %d", inputDeviceId_);
    }

    oboe::AudioStream* inputStreamPtr = nullptr;
    oboe::Result result = inputBuilder.openStream(&inputStreamPtr);
    if (result != oboe::Result::OK) {
        // AAudio failed — retry without forcing API (let Oboe pick)
        LOGE("AAudio input open failed (%s), retrying with default API", oboe::convertToText(result));
        inputBuilder.setAudioApi(oboe::AudioApi::Unspecified);
        result = inputBuilder.openStream(&inputStreamPtr);
        if (result != oboe::Result::OK) {
            LOGE("Failed to open input stream: %s", oboe::convertToText(result));
            return false;
        }
    }
    inputStream_.reset(inputStreamPtr);

    LOGI("Input stream opened: api=%d sharing=%d perf=%d mmap=%d",
         static_cast<int>(inputStream_->getAudioApi()),
         static_cast<int>(inputStream_->getSharingMode()),
         static_cast<int>(inputStream_->getPerformanceMode()),
         oboe::OboeExtensions::isMMapUsed(inputStream_.get()));

    // Use actual sample rate from stream
    sampleRate_ = static_cast<float>(inputStream_->getSampleRate());

    // --- Output stream (stereo) ---
    oboe::AudioStreamBuilder outputBuilder;
    outputBuilder.setDirection(oboe::Direction::Output)
           ->setAudioApi(oboe::AudioApi::AAudio)
           ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
           ->setSharingMode(oboe::SharingMode::Exclusive)
           ->setFormat(oboe::AudioFormat::Float)
           ->setChannelCount(2)
           ->setSampleRate(static_cast<int32_t>(sampleRate_))
           ->setUsage(oboe::Usage::Game)
           ->setCallback(this);

    if (outputDeviceId_ != 0) {
        outputBuilder.setDeviceId(outputDeviceId_);
        LOGI("Output device ID set to %d", outputDeviceId_);
    }

    oboe::AudioStream* outputStreamPtr = nullptr;
    result = outputBuilder.openStream(&outputStreamPtr);
    if (result != oboe::Result::OK) {
        // AAudio failed — retry without forcing API
        LOGE("AAudio output open failed (%s), retrying with default API", oboe::convertToText(result));
        outputBuilder.setAudioApi(oboe::AudioApi::Unspecified);
        result = outputBuilder.openStream(&outputStreamPtr);
        if (result != oboe::Result::OK) {
            LOGE("Failed to open output stream: %s", oboe::convertToText(result));
            closeStreams();
            return false;
        }
    }

    LOGI("Output stream opened: api=%d sharing=%d perf=%d mmap=%d",
         static_cast<int>(outputStreamPtr->getAudioApi()),
         static_cast<int>(outputStreamPtr->getSharingMode()),
         static_cast<int>(outputStreamPtr->getPerformanceMode()),
         oboe::OboeExtensions::isMMapUsed(outputStreamPtr));

    // Determine callback block size.
    // If the user requested a specific buffer size, use it directly.
    // Otherwise, ensure power-of-2 for convolver plugin compatibility.
    {
        if (requestedBufferFrames_ > 0) {
            callbackFrameCount_ = static_cast<uint32_t>(requestedBufferFrames_);
            LOGI("Using user-requested buffer frames: %u", callbackFrameCount_);
            outputStreamPtr->close();
            delete outputStreamPtr;
            outputStreamPtr = nullptr;

            outputBuilder.setFramesPerCallback(requestedBufferFrames_);
            result = outputBuilder.openStream(&outputStreamPtr);
            if (result != oboe::Result::OK) {
                LOGE("Failed to reopen output stream with requested buffer: %s",
                     oboe::convertToText(result));
                closeStreams();
                return false;
            }
        } else {
            int32_t framesPerBurst = outputStreamPtr->getFramesPerBurst();
            uint32_t po2 = 1;
            while (po2 < static_cast<uint32_t>(framesPerBurst)) po2 <<= 1;
            callbackFrameCount_ = po2;

            bool isPo2 = (framesPerBurst > 0) &&
                          ((framesPerBurst & (framesPerBurst - 1)) == 0);
            if (!isPo2) {
                LOGI("framesPerBurst=%d not power-of-2, reopening with framesPerCallback=%u",
                     framesPerBurst, po2);
                outputStreamPtr->close();
                delete outputStreamPtr;
                outputStreamPtr = nullptr;

                outputBuilder.setFramesPerCallback(static_cast<int32_t>(po2));
                result = outputBuilder.openStream(&outputStreamPtr);
                if (result != oboe::Result::OK) {
                    LOGE("Failed to reopen output stream with po2 callback: %s",
                         oboe::convertToText(result));
                    closeStreams();
                    return false;
                }
            } else {
                LOGI("framesPerBurst=%d already power-of-2", framesPerBurst);
            }
        }
    }

    outputStream_.reset(outputStreamPtr);

    // Start streams
    result = inputStream_->requestStart();
    if (result != oboe::Result::OK) {
        LOGE("Failed to start input stream: %s", oboe::convertToText(result));
        closeStreams();
        return false;
    }

    result = outputStream_->requestStart();
    if (result != oboe::Result::OK) {
        LOGE("Failed to start output stream: %s", oboe::convertToText(result));
        closeStreams();
        return false;
    }

    // Allocate buffers (generous capacity so RT callback never reallocates)
    int32_t bufferSize = std::max({
        outputStream_->getBufferCapacityInFrames(),
        outputStream_->getBufferSizeInFrames(),
        static_cast<int32_t>(callbackFrameCount_),
        2048
    });
    inputBuffer_.assign(bufferSize, 0.0f);
    outputBufferLeft_.assign(bufferSize, 0.0f);
    outputBufferRight_.assign(bufferSize, 0.0f);
    directLeft_.assign(bufferSize, 0.0f);
    directRight_.assign(bufferSize, 0.0f);
    rackInput_.assign(bufferSize, 0.0f);
    chainInput_.assign(bufferSize, 0.0f);
    session_.setSampleRate(sampleRate_);

    LOGI("Audio streams created: %d Hz, buffer size: %d frames", 
         static_cast<int>(sampleRate_), bufferSize);

    return true;
}

void AudioEngine::closeStreams() {
    LOGI("closeStreams() ENTER tid=%ld (caller thread; AudioTrack callback is different tid)", getTid());
    
    // First, signal the callback to stop immediately to prevent new callbacks
    // from starting while we're tearing down.
    isRunning_.store(false);
    
    if (inputStream_) {
        LOGI("closeStreams() input stream stop+close+reset");
        inputStream_->stop();
        inputStream_->close();
        inputStream_.reset();
    }

    if (outputStream_) {
        LOGI("closeStreams() output stream stop");
        outputStream_->stop();
        LOGI("closeStreams() output stream close");
        outputStream_->close();
        // Wait for any in-flight AAudio callback to finish before destroying the
        // stream object. close() already removed us from AAudioStreamCollection,
        // so late callbacks will see !isStreamAlive and return Stop. If we reset()
        // too soon, ~AudioStreamAAudio / ~AAudioLoader run while the AudioTrack
        // thread is still in getStream() -> destroyed mutex (SIGABRT).
        // 
        // INCREASED from 250ms to 500ms: The 250ms delay was not sufficient on some
        // devices (e.g., OnePlus) where the audio callback thread takes longer to
        // fully exit, especially when the app is being force-closed or when there
        // are concurrent EGL/GL operations that may interfere with the audio subsystem.
        static constexpr int kStreamCloseSleepMs = 500;
        LOGI("closeStreams() sleep %dms before outputStream_.reset() [tid=%ld]", kStreamCloseSleepMs, getTid());
        std::this_thread::sleep_for(std::chrono::milliseconds(kStreamCloseSleepMs));
        LOGI("closeStreams() outputStream_.reset() NOW tid=%ld", getTid());
        outputStream_.reset();
        LOGI("closeStreams() output stream destroyed tid=%ld", getTid());
    }
    LOGI("closeStreams() done");
}

} // namespace guitarrackcraft

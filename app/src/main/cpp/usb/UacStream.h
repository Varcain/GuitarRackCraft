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

#ifndef GUITARRACKCRAFT_UAC_STREAM_H
#define GUITARRACKCRAFT_UAC_STREAM_H

#include "UacDescriptor.h"
#include "engine/RingBuffer.h"
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <functional>
#include <memory>
#include <thread>
#include <vector>

namespace oboe { class AudioStream; }

namespace guitarrackcraft {

using UacAudioCallback = std::function<void(const float* inMono,
                                            float* outLeft,
                                            float* outRight,
                                            uint32_t numFrames)>;

struct UacStreamConfig {
    uint32_t requestedSampleRate = 48000;
    uint32_t requestedBlockFrames = 0;   // 0 = Auto (64 frames, power-of-2)
    int32_t inputChannel = 0;            // 0 = Ch 1, 1 = Ch 2, ... (clamped to captureChannels - 1)
    uint32_t outUrbDepth = 0;            // 0 = auto-scale with blockFrames (3..6 ms), else clamp 2..8
};

struct UacStreamStatus {
    int uacVersion = 0;          // 1 or 2
    uint32_t sampleRate = 0;
    uint32_t blockFrames = 0;    // Power-of-2 DSP callback size
    uint32_t bitDepth = 0;       // 16, 24, or 32
    uint32_t captureChannels = 0;
    uint32_t playbackChannels = 0;
    bool explicitFeedback = false;
    bool highSpeed = false;
};

/**
 * Full-duplex userspace USB Audio Class (UAC 1.0 & 2.0) stream using Linux usbfs
 * asynchronous isochronous URBs on a pre-opened Android UsbDeviceConnection fd.
 */
class UacStream {
public:
    UacStream();
    ~UacStream();

    UacStream(const UacStream&) = delete;
    UacStream& operator=(const UacStream&) = delete;

    /**
     * Configure the USB audio interface and start the real-time isochronous I/O thread.
     * The caller owns usbFd and MUST NOT close it until stop() has returned.
     */
    bool start(int usbFd,
               const uint8_t* rawDescriptors,
               size_t descriptorsLen,
               const UacStreamConfig& config,
               UacAudioCallback callback);

    /**
     * Unconditionally stop the RT thread, discard & reap all in-flight URBs,
     * reset streaming interfaces to alt-setting 0, and free URB memory.
     */
    void stop();

    bool isRunning() const { return running_.load(std::memory_order_acquire); }
    bool wasDisconnected() const { return disconnected_.load(std::memory_order_acquire); }
    UacStreamStatus getStatus() const { return status_; }
    double getLatencyMs() const { return latencyMs_.load(std::memory_order_relaxed); }
    int32_t getXRunCount() const { return xrunCount_.load(std::memory_order_relaxed); }
    void resetXRunCount() { xrunCount_.store(0, std::memory_order_relaxed); }

private:
    struct IsoUrb;
    struct RtThreadDonor;

    bool startOnRtAudioThread();
    void closeRtDonor();
    void ioThreadFunc();
    bool negotiateUac2SampleRate(const UacDeviceConfig& devCfg, uint32_t requested, uint32_t& outRate);
    bool negotiateUac1SampleRate(const UacDeviceConfig& devCfg, uint32_t requested, uint32_t& outRate);
    void configureFeatureUnits(const UacDeviceConfig& devCfg);
    bool setInterfaceAlt(uint8_t iface, uint8_t alt);
    bool setUac1EndpointRate(uint8_t epAddr, uint32_t rate);

    bool submitUrb(IsoUrb& iso);
    void handleFeedbackUrb(IsoUrb& iso);
    void handleCaptureUrb(IsoUrb& iso);
    void refillPlaybackUrb(IsoUrb& iso);
    void prepareSilentPlaybackUrb(IsoUrb& iso);

    int usbFd_ = -1;
    UacEndpointInfo captureAlt_{};
    UacEndpointInfo playbackAlt_{};
    bool interfacesActivated_ = false;

    UacStreamConfig config_{};
    UacStreamStatus status_{};
    UacAudioCallback callback_;

    uint32_t inPacketsPerUrb_ = 1;
    uint32_t outPacketsPerUrb_ = 1;
    uint32_t outPps_ = 1000;
    uint32_t outUrbDepth_ = 4;
    uint32_t maxOutPacketFrames_ = 64;
    uint32_t minOutPacketFrames_ = 1;
    uint32_t targetRingFrames_ = 128;

    // Unified 16.16 fixed-point rate pacer
    uint32_t nominalRate16_16_ = 0;
    uint32_t baseRate16_16_ = 0;
    uint32_t outFrac16_16_ = 0;
    int fbShift_ = 0;
    bool fbShiftLocked_ = false;
    uint32_t warmupUrbs_ = 0;

    // Pre-allocated URBs & audio buffers (allocated once in start(), freed in stop() after join)
    std::vector<std::unique_ptr<IsoUrb>> inUrbs_;
    std::vector<std::unique_ptr<IsoUrb>> outUrbs_;
    std::vector<std::unique_ptr<IsoUrb>> fbUrbs_;
    int32_t inFlightCount_ = 0;

    RingBuffer captureRing_;
    RingBuffer playbackRing_;
    std::vector<float> decodeScratch_;
    std::vector<float> encodeScratch_;
    std::vector<float> blockIn_;
    std::vector<float> blockOutL_;
    std::vector<float> blockOutR_;
    std::vector<float> blockStereo_;

    std::atomic<bool> running_{false};
    std::atomic<bool> stopRequested_{false};
    std::atomic<bool> disconnected_{false};
    std::atomic<double> latencyMs_{0.0};
    std::atomic<int32_t> xrunCount_{0};

    // ioThreadFunc() runs on the SCHED_FIFO callback thread of rtDonorStream_ when audioserver
    // grants one, otherwise on ioThread_ (SCHED_OTHER, nice -19).
    std::shared_ptr<RtThreadDonor> rtDonor_;
    std::shared_ptr<oboe::AudioStream> rtDonorStream_;
    std::atomic<bool> loopClaimed_{false};
    std::thread ioThread_;
};

} // namespace guitarrackcraft

#endif // GUITARRACKCRAFT_UAC_STREAM_H

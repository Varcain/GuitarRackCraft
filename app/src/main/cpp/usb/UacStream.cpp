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

#include "UacStream.h"
#include "UacPcm.h"
#include "utils/ThreadUtils.h"

#include <android/log.h>
#include <oboe/Oboe.h>
#include <cerrno>
#include <climits>
#include <cstdio>
#include <cstring>
#include <dlfcn.h>
#include <linux/usb/ch9.h>
#include <linux/usbdevice_fs.h>
#include <poll.h>
#include <pthread.h>
#include <sched.h>
#include <set>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <time.h>
#include <unistd.h>
#include <algorithm>

#define LOG_TAG "UacStream"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace guitarrackcraft {

namespace {

constexpr uint32_t kInUrbCount = 12;          // Costs zero latency, prevents IN starvation
constexpr uint32_t kFbUrbCount = 2;
constexpr uint32_t kDefaultBlockFrames = 64;
constexpr int kMaxConsecutiveTimeouts = 10;   // 10 * 50ms = 500ms with zero completions -> dead

// Android APerformanceHint API (API 33+, libandroid.so) resolved via dlsym
// so minSdk 26 builds stay compatible. Lifts uclamp.min and keeps grc-uac-rt
// off low-clocked efficiency cores without needing SCHED_FIFO / root.
struct PerfHintApi {
    using GetManagerFn = void* (*)();
    using CreateSessionFn = void* (*)(void*, const int32_t*, size_t, int64_t);
    using ReportDurationFn = int (*)(void*, int64_t);
    using CloseSessionFn = void (*)(void*);

    GetManagerFn getManager = nullptr;
    CreateSessionFn createSession = nullptr;
    ReportDurationFn reportDuration = nullptr;
    CloseSessionFn closeSession = nullptr;

    bool available() const { return getManager && createSession && closeSession; }
};

const PerfHintApi& getPerfHintApi() {
    static PerfHintApi api = [] {
        PerfHintApi a;
        a.getManager = reinterpret_cast<PerfHintApi::GetManagerFn>(
            dlsym(RTLD_DEFAULT, "APerformanceHint_getManager"));
        a.createSession = reinterpret_cast<PerfHintApi::CreateSessionFn>(
            dlsym(RTLD_DEFAULT, "APerformanceHint_createSession"));
        a.reportDuration = reinterpret_cast<PerfHintApi::ReportDurationFn>(
            dlsym(RTLD_DEFAULT, "APerformanceHint_reportActualWorkDuration"));
        a.closeSession = reinterpret_cast<PerfHintApi::CloseSessionFn>(
            dlsym(RTLD_DEFAULT, "APerformanceHint_closeSession"));
        return a;
    }();
    return api;
}

// Compute the non-little-core cpu_set on heterogeneous SoCs so the RT thread stays off the
// slowest efficiency cores. Keep it wide: when a higher-priority RT task (SurfaceFlinger, HWC,
// crtc_commit, SensorService) takes our core, RT push/pull can only move us within this mask.
unsigned long computeFastCoreSet(cpu_set_t& outSet) {
    CPU_ZERO(&outSet);
    long n = sysconf(_SC_NPROCESSORS_ONLN);
    int count = (n > 0 && n <= 64) ? static_cast<int>(n) : 0;
    if (count <= 2) return 0;

    long maxFreq[64] = {};
    long highest = 0;
    long lowest = LONG_MAX;
    for (int i = 0; i < count; ++i) {
        char path[96];
        std::snprintf(path, sizeof(path),
                      "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
        FILE* f = std::fopen(path, "r");
        if (!f) continue;
        long v = 0;
        if (std::fscanf(f, "%ld", &v) == 1 && v > 0) {
            maxFreq[i] = v;
            if (v > highest) highest = v;
            if (v < lowest) lowest = v;
        }
        std::fclose(f);
    }
    if (highest <= 0 || lowest >= highest) return 0;

    unsigned long mask = 0;
    for (int i = 0; i < count; ++i) {
        if (maxFreq[i] > lowest) {
            CPU_SET(i, &outSet);
            if (i < 64) mask |= (1UL << i);
        }
    }
    return mask;
}

unsigned long getCurrentAffinityMask() {
    cpu_set_t cur;
    CPU_ZERO(&cur);
    if (sched_getaffinity(0, sizeof(cur), &cur) != 0) return 0;
    unsigned long mask = 0;
    for (int i = 0; i < 64; ++i) {
        if (CPU_ISSET(i, &cur)) mask |= (1UL << i);
    }
    return mask;
}

int usbControlTransfer(int fd,
                       uint8_t requestType,
                       uint8_t request,
                       uint16_t value,
                       uint16_t index,
                       void* data,
                       uint16_t length,
                       uint32_t timeoutMs = 500) {
    struct usbdevfs_ctrltransfer ctrl{};
    ctrl.bRequestType = requestType;
    ctrl.bRequest = request;
    ctrl.wValue = value;
    ctrl.wIndex = index;
    ctrl.wLength = length;
    ctrl.timeout = timeoutMs;
    ctrl.data = data;
    return ioctl(fd, USBDEVFS_CONTROL, &ctrl);
}

uint32_t readU32LE(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) |
           (static_cast<uint32_t>(p[3]) << 24);
}

uint32_t readU24LE(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16);
}

uint32_t roundToPowerOf2(uint32_t v) {
    if (v < 4) return 4;
    if (v > 1024) return 1024;
    uint32_t po2 = 4;
    while (po2 < v && po2 < 1024) po2 <<= 1;
    return po2;
}

bool isFatalUsbError(int statusOrErrno) {
    int err = statusOrErrno < 0 ? -statusOrErrno : statusOrErrno;
    return err == ENODEV || err == ESHUTDOWN;
}

} // namespace

struct UacStream::IsoUrb {
    enum class Kind { Capture, Playback, Feedback };

    Kind kind;
    bool inFlight = false;
    uint32_t numPackets = 0;
    uint32_t packetStride = 0;
    std::vector<uint8_t> urbStorage;
    std::vector<uint8_t> dataBuf;

    IsoUrb(Kind k, uint32_t packets, uint32_t strideBytes)
        : kind(k), numPackets(packets), packetStride(strideBytes) {
        size_t urbBytes = sizeof(struct usbdevfs_urb) +
                          static_cast<size_t>(packets) * sizeof(struct usbdevfs_iso_packet_desc);
        urbStorage.resize(urbBytes, 0);
        dataBuf.resize(static_cast<size_t>(packets) * strideBytes, 0);
    }

    struct usbdevfs_urb* urb() {
        return reinterpret_cast<struct usbdevfs_urb*>(urbStorage.data());
    }
};

// Untrusted apps get EPERM from sched_setscheduler(SCHED_FIFO), so a plain thread stays SCHED_OTHER
// and the scheduler lets UI/RenderThread/GC preempt it for several ms, which drains the OUT URB queue.
// audioserver does promote the data callback thread of a low-latency output stream to SCHED_FIFO,
// so a silent stream lends us that thread: its first callback runs ioThreadFunc() until stop().
struct UacStream::RtThreadDonor : oboe::AudioStreamDataCallback, oboe::AudioStreamErrorCallback {
    explicit RtThreadDonor(UacStream& s) : owner(s) {}

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData,
                                          int32_t numFrames) override {
        std::memset(audioData, 0, static_cast<size_t>(numFrames) * stream->getBytesPerFrame());
        if (!owner.loopClaimed_.exchange(true, std::memory_order_acq_rel)) {
            owner.ioThreadFunc();
        }
        // Keep emitting silence until stop() closes the stream. Returning Stop would make Oboe
        // (API <= 30) stop the stream from a detached thread that can outlive close().
        return oboe::DataCallbackResult::Continue;
    }

    // The callback thread may still be inside ioThreadFunc(): never let Oboe stop/close the
    // stream on a disconnect. UacStream::stop() closes it once the loop has returned.
    bool onError(oboe::AudioStream*, oboe::Result) override { return true; }

    UacStream& owner;
};

UacStream::UacStream() = default;

UacStream::~UacStream() {
    stop();
}

bool UacStream::setInterfaceAlt(uint8_t iface, uint8_t alt) {
    struct usbdevfs_setinterface si{};
    si.interface = iface;
    si.altsetting = alt;
    int ret = ioctl(usbFd_, USBDEVFS_SETINTERFACE, &si);
    if (ret < 0) {
        LOGE("SETINTERFACE iface=%u alt=%u failed: errno=%d (%s)", iface, alt, errno, strerror(errno));
        return false;
    }
    return true;
}

bool UacStream::setUac1EndpointRate(uint8_t epAddr, uint32_t rate) {
    uint8_t buf[3] = {
        static_cast<uint8_t>(rate & 0xFFu),
        static_cast<uint8_t>((rate >> 8) & 0xFFu),
        static_cast<uint8_t>((rate >> 16) & 0xFFu),
    };
    int ret = usbControlTransfer(usbFd_, 0x22, 0x01, 0x0100, epAddr, buf, 3);
    if (ret < 0) {
        LOGW("UAC1 SET_CUR sample rate %u on ep 0x%02x failed (errno=%d), continuing", rate, epAddr, errno);
        return false;
    }
    return true;
}

bool UacStream::negotiateUac2SampleRate(const UacDeviceConfig& devCfg,
                                        uint32_t requested,
                                        uint32_t& outRate) {
    std::set<uint8_t> clockIds;
    for (const auto& alt : devCfg.captureAlts) {
        if (alt.clockSourceId != 0) clockIds.insert(alt.clockSourceId);
    }
    for (const auto& alt : devCfg.playbackAlts) {
        if (alt.clockSourceId != 0) clockIds.insert(alt.clockSourceId);
    }

    if (clockIds.empty()) {
        LOGW("UAC2: no clock source ID found in descriptors, assuming %u Hz", requested);
        outRate = requested;
        return true;
    }

    // Query RANGE on the first clock using a 2-step read (2 bytes -> 2 + 12*n bytes).
    auto queryClockRates = [&](uint8_t clockId, std::vector<uint32_t>& rates) {
        uint16_t wIndex = static_cast<uint16_t>((static_cast<uint16_t>(clockId) << 8) | devCfg.acInterfaceNum);
        uint8_t hdr[2] = {0, 0};
        int ret = usbControlTransfer(usbFd_, 0xA1, 0x02, 0x0100, wIndex, hdr, 2);
        if (ret < 2) {
            LOGW("UAC2 RANGE header read failed on clock %u (ret=%d errno=%d)", clockId, ret, errno);
            return;
        }
        uint16_t numSubRanges = static_cast<uint16_t>(hdr[0]) | (static_cast<uint16_t>(hdr[1]) << 8);
        if (numSubRanges == 0 || numSubRanges > 64) {
            return;
        }
        uint16_t totalBytes = static_cast<uint16_t>(2 + 12 * numSubRanges);
        std::vector<uint8_t> buf(totalBytes, 0);
        ret = usbControlTransfer(usbFd_, 0xA1, 0x02, 0x0100, wIndex, buf.data(), totalBytes);
        if (ret < 2) {
            return;
        }
        size_t got = static_cast<size_t>(ret);
        for (uint16_t i = 0; i < numSubRanges; ++i) {
            size_t off = 2 + static_cast<size_t>(i) * 12;
            if (off + 12 > got) break;
            uint32_t rMin = readU32LE(buf.data() + off);
            uint32_t rMax = readU32LE(buf.data() + off + 4);
            uint32_t rRes = readU32LE(buf.data() + off + 8);
            if (rMin == rMax || rRes == 0) {
                rates.push_back(rMin);
            } else {
                // Continuous or stepped subrange: check standard audio rates inside it
                const uint32_t standards[] = {48000, 44100, 96000, 88200};
                for (uint32_t s : standards) {
                    if (s >= rMin && s <= rMax && ((s - rMin) % rRes == 0)) {
                        rates.push_back(s);
                    }
                }
                if (rates.empty()) {
                    rates.push_back(rMin);
                }
            }
        }
    };

    // Intersect supported rates across all distinct clocks (if RANGE succeeds).
    std::vector<uint32_t> commonRates;
    bool haveAnyRange = false;
    for (uint8_t clockId : clockIds) {
        std::vector<uint32_t> r;
        queryClockRates(clockId, r);
        if (!r.empty()) {
            if (!haveAnyRange) {
                commonRates = std::move(r);
                haveAnyRange = true;
            } else {
                std::vector<uint32_t> inter;
                for (uint32_t v : commonRates) {
                    if (std::find(r.begin(), r.end(), v) != r.end()) {
                        inter.push_back(v);
                    }
                }
                if (!inter.empty()) {
                    commonRates = std::move(inter);
                }
            }
        }
    }

    // Choose target rate: requested -> 48000 -> 44100 -> first rate <= 96000 -> first rate.
    uint32_t chosen = requested;
    if (!commonRates.empty()) {
        auto has = [&](uint32_t r) {
            return std::find(commonRates.begin(), commonRates.end(), r) != commonRates.end();
        };
        if (has(requested)) {
            chosen = requested;
        } else if (has(48000)) {
            chosen = 48000;
        } else if (has(44100)) {
            chosen = 44100;
        } else {
            chosen = commonRates[0];
            for (uint32_t r : commonRates) {
                if (r <= 96000) {
                    chosen = r;
                    break;
                }
            }
        }
    }

    // Apply SET_CUR and verify with GET_CUR on every distinct clock.
    for (uint8_t clockId : clockIds) {
        uint16_t wIndex = static_cast<uint16_t>((static_cast<uint16_t>(clockId) << 8) | devCfg.acInterfaceNum);
        uint8_t rateBytes[4] = {
            static_cast<uint8_t>(chosen & 0xFFu),
            static_cast<uint8_t>((chosen >> 8) & 0xFFu),
            static_cast<uint8_t>((chosen >> 16) & 0xFFu),
            static_cast<uint8_t>((chosen >> 24) & 0xFFu),
        };
        int setRet = usbControlTransfer(usbFd_, 0x21, 0x01, 0x0100, wIndex, rateBytes, 4);

        uint8_t curBytes[4] = {0, 0, 0, 0};
        int getRet = usbControlTransfer(usbFd_, 0xA1, 0x01, 0x0100, wIndex, curBytes, 4);
        if (getRet == 4) {
            uint32_t curRate = readU32LE(curBytes);
            if (curRate != chosen) {
                if (setRet < 0 && curRate >= 8000 && curRate <= 192000) {
                    // Fixed clock stalled SET_CUR; adopt its actual rate.
                    LOGI("UAC2 clock %u appears fixed at %u Hz (requested %u Hz)", clockId, curRate, chosen);
                    chosen = curRate;
                } else if (curRate >= 8000 && curRate <= 192000) {
                    LOGW("UAC2 clock %u GET_CUR=%u Hz (expected %u Hz), adopting %u Hz",
                         clockId, curRate, chosen, curRate);
                    chosen = curRate;
                }
            }
        } else if (setRet < 0) {
            LOGE("UAC2 clock %u SET_CUR and GET_CUR both failed (setRet=%d getRet=%d)", clockId, setRet, getRet);
            return false;
        }
    }

    outRate = chosen;
    return true;
}

bool UacStream::negotiateUac1SampleRate(const UacDeviceConfig& devCfg,
                                        uint32_t requested,
                                        uint32_t& outRate) {
    auto bothSupport = [&](uint32_t r) {
        bool inOk = false, outOk = false;
        for (const auto& a : devCfg.captureAlts) {
            if (a.supportsSampleRate(r)) { inOk = true; break; }
        }
        for (const auto& a : devCfg.playbackAlts) {
            if (a.supportsSampleRate(r)) { outOk = true; break; }
        }
        return inOk && outOk;
    };

    const uint32_t preferred[] = {requested, 48000, 44100, 96000, 32000};
    for (uint32_t r : preferred) {
        if (r > 0 && bothSupport(r)) {
            outRate = r;
            return true;
        }
    }
    for (const auto& a : devCfg.captureAlts) {
        for (uint32_t r : a.sampleRates) {
            if (r > 0 && bothSupport(r)) {
                outRate = r;
                return true;
            }
        }
        if (a.minSampleRate > 0 && bothSupport(a.minSampleRate)) {
            outRate = a.minSampleRate;
            return true;
        }
    }
    return false;
}

void UacStream::configureFeatureUnits(const UacDeviceConfig& devCfg) {
    for (const auto& fu : devCfg.featureUnits) {
        const char* roleName = "unknown";
        uint8_t muteVal = 0;
        switch (fu.role) {
            case UacFeatureUnitRole::Playback:
                roleName = "playback";
                muteVal = 0;
                break;
            case UacFeatureUnitRole::Capture:
                roleName = "capture";
                muteVal = 0;
                break;
            case UacFeatureUnitRole::DirectMonitor:
                // Explicitly mute hardware sidetone/direct-monitor paths so the dry guitar
                // signal does not bleed into the headphones alongside processed USB playback.
                roleName = "direct-monitor";
                muteVal = 1;
                break;
            case UacFeatureUnitRole::Unknown:
                LOGI("UAC Feature Unit %u (unknown role, %u ch): leaving untouched",
                     fu.unitId, fu.numChannels);
                continue;
        }

        uint16_t wIndex = static_cast<uint16_t>((static_cast<uint16_t>(fu.unitId) << 8) | devCfg.acInterfaceNum);
        // Apply to master (ch 0) and per-channel mutes (ch 1..numChannels); ignore STALL/errors.
        uint8_t maxCh = std::min<uint8_t>(fu.numChannels, 8);
        uint32_t okCount = 0;
        for (uint8_t ch = 0; ch <= maxCh; ++ch) {
            uint16_t wValue = static_cast<uint16_t>(0x0100u | ch);
            if (usbControlTransfer(usbFd_, 0x21, 0x01, wValue, wIndex, &muteVal, 1, 100) >= 0) {
                ++okCount;
            }
        }
        LOGI("UAC Feature Unit %u (%s, %u ch): %s (ok=%u/%u)",
             fu.unitId, roleName, fu.numChannels,
             muteVal ? "muted" : "unmuted", okCount, static_cast<unsigned>(maxCh + 1u));
    }
}

bool UacStream::start(int usbFd,
                      const uint8_t* rawDescriptors,
                      size_t descriptorsLen,
                      const UacStreamConfig& config,
                      UacAudioCallback callback) {
    stop();

    if (usbFd < 0 || !rawDescriptors || descriptorsLen == 0 || !callback) {
        LOGE("start(): invalid arguments");
        return false;
    }

    usbFd_ = usbFd;
    config_ = config;
    callback_ = std::move(callback);
    disconnected_.store(false, std::memory_order_relaxed);
    xrunCount_.store(0, std::memory_order_relaxed);
    latencyMs_.store(0.0, std::memory_order_relaxed);

    // 1. Query active configuration value (GET_CONFIGURATION 0x80/0x08).
    uint8_t activeConfig = 0;
    int cfgRet = usbControlTransfer(usbFd_, 0x80, 0x08, 0, 0, &activeConfig, 1, 250);
    if (cfgRet != 1) {
        LOGW("GET_CONFIGURATION failed (ret=%d errno=%d), falling back to first configuration", cfgRet, errno);
        activeConfig = 0;
    }

    // 2. Parse UAC descriptors for the active configuration.
    UacDeviceConfig devCfg;
    if (!parseUacDescriptors(rawDescriptors, descriptorsLen, activeConfig, devCfg)) {
        LOGE("Failed to parse full-duplex PCM UAC descriptors (activeConfig=%u)", activeConfig);
        usbFd_ = -1;
        return false;
    }

    // 3. Detect USB bus speed.
    int speed = ioctl(usbFd_, USBDEVFS_GET_SPEED);
    bool highSpeed = (speed >= 0) ? (speed >= USB_SPEED_HIGH) : (devCfg.uacVersion == 2);

    // 4. Negotiate sample rate (UAC2: set clocks BEFORE SETINTERFACE; UAC1: pick rate, set ep AFTER).
    uint32_t sampleRate = config.requestedSampleRate > 0 ? config.requestedSampleRate : 48000;
    bool rateOk = (devCfg.uacVersion == 2)
        ? negotiateUac2SampleRate(devCfg, sampleRate, sampleRate)
        : negotiateUac1SampleRate(devCfg, sampleRate, sampleRate);
    if (!rateOk) {
        LOGE("Failed to negotiate sample rate (UAC%d)", devCfg.uacVersion);
        usbFd_ = -1;
        return false;
    }

    // 5. Select best capture & playback alt-settings validated against wMaxPacketSize.
    const UacEndpointInfo* capAlt = selectBestAlt(devCfg.captureAlts, sampleRate, highSpeed, false);
    const UacEndpointInfo* pbAlt = selectBestAlt(devCfg.playbackAlts, sampleRate, highSpeed, true);
    if (!capAlt || !pbAlt) {
        LOGE("No compatible full-duplex alt-settings for %u Hz (highSpeed=%d cap=%p pb=%p)",
             sampleRate, highSpeed ? 1 : 0, static_cast<const void*>(capAlt), static_cast<const void*>(pbAlt));
        usbFd_ = -1;
        return false;
    }

    captureAlt_ = *capAlt;
    playbackAlt_ = *pbAlt;

    // 6. Activate streaming alt-settings.
    if (!setInterfaceAlt(captureAlt_.interfaceNum, captureAlt_.altSetting)) {
        usbFd_ = -1;
        return false;
    }
    if (!setInterfaceAlt(playbackAlt_.interfaceNum, playbackAlt_.altSetting)) {
        setInterfaceAlt(captureAlt_.interfaceNum, 0);
        usbFd_ = -1;
        return false;
    }
    interfacesActivated_ = true;

    // 7. UAC1 endpoint sampling frequency control (must run AFTER SETINTERFACE).
    if (devCfg.uacVersion == 1) {
        if (captureAlt_.hasSamFreqControl) {
            setUac1EndpointRate(captureAlt_.endpointAddr, sampleRate);
        }
        if (playbackAlt_.hasSamFreqControl) {
            setUac1EndpointRate(playbackAlt_.endpointAddr, sampleRate);
        }
    }

    // 8. Configure Feature Units by topology: unmute playback/capture, mute hardware sidetone.
    configureFeatureUnits(devCfg);

    // 9. Compute framing, ring sizing, and pre-allocate all RT buffers & URBs.
    uint32_t blockFrames = (config.requestedBlockFrames > 0)
        ? roundToPowerOf2(config.requestedBlockFrames)
        : kDefaultBlockFrames;

    config_.inputChannel = std::clamp(config.inputChannel, 0,
                                      static_cast<int32_t>(captureAlt_.channels) - 1);

    uint32_t inPps = uacPacketsPerSecond(captureAlt_.interval, highSpeed);
    outPps_ = uacPacketsPerSecond(playbackAlt_.interval, highSpeed);
    // Use 0.5 ms URBs on High-Speed UAC2 interfaces at small block sizes (<= 32f);
    // Full-Speed UAC1 stays at its 1.0 ms USB frame floor.
    uint32_t targetUrbsPerSec = (highSpeed && blockFrames <= 32) ? 2000u : 1000u;
    inPacketsPerUrb_ = std::max(1u, inPps / targetUrbsPerSec);
    outPacketsPerUrb_ = std::max(1u, outPps_ / targetUrbsPerSec);

    // Put OS-jitter headroom in the hardware OUT URB queue (where it prevents USB DAC
    // starvation pops) while keeping playbackRing_ minimal (~1 URB above blockFrames).
    uint32_t autoOutDepth = (blockFrames <= 8)  ? 4u
                          : (blockFrames <= 16) ? 5u
                          : (blockFrames <= 32) ? 6u
                                                : 8u;
    outUrbDepth_ = (config.outUrbDepth > 0)
        ? std::clamp(config.outUrbDepth, 2u, 8u)
        : autoOutDepth;

    uint32_t outFrameBytes = playbackAlt_.channels * playbackAlt_.subslotBytes;
    uint32_t inFrameBytes = captureAlt_.channels * captureAlt_.subslotBytes;

    nominalRate16_16_ = static_cast<uint32_t>((static_cast<uint64_t>(sampleRate) << 16) / outPps_);
    baseRate16_16_ = nominalRate16_16_;
    outFrac16_16_ = 0;
    fbShift_ = 0;
    fbShiftLocked_ = false;
    warmupUrbs_ = kInUrbCount + outUrbDepth_ + 4;

    uint32_t nominalMaxPerPkt = (sampleRate + outPps_ - 1u) / outPps_;
    uint32_t epMaxFrames = playbackAlt_.maxPacketSize / outFrameBytes;
    maxOutPacketFrames_ = std::min(nominalMaxPerPkt + 2u, epMaxFrames);
    minOutPacketFrames_ = (nominalMaxPerPkt > 2u) ? (nominalMaxPerPkt - 2u) : 1u;
    if (minOutPacketFrames_ > maxOutPacketFrames_) {
        minOutPacketFrames_ = maxOutPacketFrames_;
    }

    // Keep playbackRing_ lean (blockFrames + 1 URB) since outUrbDepth_ carries the
    // OS-wakeup safety headroom directly inside the xHCI controller.
    uint32_t outUrbsPerSec = std::max(1u, outPps_ / outPacketsPerUrb_);
    uint32_t outFramesPerUrb = (sampleRate + outUrbsPerSec - 1u) / outUrbsPerSec;
    uint32_t urbUnit = std::max(maxOutPacketFrames_, outFramesPerUrb);
    targetRingFrames_ = blockFrames + urbUnit;

    // Size ring buffers with generous headroom (power-of-2 inside RingBuffer).
    size_t ringFramesCap = std::max<size_t>(4096, static_cast<size_t>(blockFrames) * 8);
    captureRing_.resize(ringFramesCap);
    playbackRing_.resize(ringFramesCap * 2);

    // Prefill playbackRing_ with targetRingFrames_ of stereo silence.
    std::vector<float> initSilence(static_cast<size_t>(targetRingFrames_) * 2, 0.0f);
    playbackRing_.write(initSilence.data(), initSilence.size());

    // Pre-allocate scratch & block buffers (zero allocations in RT loop).
    uint32_t maxInPktFrames = captureAlt_.maxPacketSize / inFrameBytes + 1u;
    decodeScratch_.assign(maxInPktFrames, 0.0f);
    encodeScratch_.assign(static_cast<size_t>(maxOutPacketFrames_) * 2, 0.0f);
    blockIn_.assign(blockFrames, 0.0f);
    blockOutL_.assign(blockFrames, 0.0f);
    blockOutR_.assign(blockFrames, 0.0f);
    blockStereo_.assign(static_cast<size_t>(blockFrames) * 2, 0.0f);

    // Allocate URB pools.
    inUrbs_.clear();
    outUrbs_.clear();
    fbUrbs_.clear();
    inFlightCount_ = 0;

    for (uint32_t i = 0; i < kInUrbCount; ++i) {
        inUrbs_.push_back(std::make_unique<IsoUrb>(
            IsoUrb::Kind::Capture, inPacketsPerUrb_, captureAlt_.maxPacketSize));
    }
    for (uint32_t i = 0; i < outUrbDepth_; ++i) {
        outUrbs_.push_back(std::make_unique<IsoUrb>(
            IsoUrb::Kind::Playback, outPacketsPerUrb_, playbackAlt_.maxPacketSize));
    }
    if (playbackAlt_.feedbackEndpointAddr != 0 && playbackAlt_.feedbackMaxPacketSize >= 3) {
        uint32_t fbStride = std::max<uint32_t>(4u, playbackAlt_.feedbackMaxPacketSize);
        for (uint32_t i = 0; i < kFbUrbCount; ++i) {
            fbUrbs_.push_back(std::make_unique<IsoUrb>(IsoUrb::Kind::Feedback, 1, fbStride));
        }
    }

    status_.uacVersion = devCfg.uacVersion;
    status_.sampleRate = sampleRate;
    status_.blockFrames = blockFrames;
    status_.bitDepth = playbackAlt_.bitResolution;
    status_.captureChannels = captureAlt_.channels;
    status_.playbackChannels = playbackAlt_.channels;
    status_.explicitFeedback = !fbUrbs_.empty();
    status_.highSpeed = highSpeed;

    LOGI("Starting UAC%d stream: %u Hz, block=%u, highSpeed=%d, in=iface%u/alt%u ep=0x%02x (%uch %ubit %upkt/urb), "
         "out=iface%u/alt%u ep=0x%02x (%uch %ubit %upkt/urb depth=%u), fb=0x%02x, inputCh=%d",
         status_.uacVersion, status_.sampleRate, status_.blockFrames, highSpeed ? 1 : 0,
         captureAlt_.interfaceNum, captureAlt_.altSetting, captureAlt_.endpointAddr,
         captureAlt_.channels, captureAlt_.bitResolution, inPacketsPerUrb_,
         playbackAlt_.interfaceNum, playbackAlt_.altSetting, playbackAlt_.endpointAddr,
         playbackAlt_.channels, playbackAlt_.bitResolution, outPacketsPerUrb_, outUrbDepth_,
         playbackAlt_.feedbackEndpointAddr, config_.inputChannel);

    stopRequested_.store(false, std::memory_order_release);
    running_.store(true, std::memory_order_release);
    if (!startOnRtAudioThread()) {
        ioThread_ = std::thread(&UacStream::ioThreadFunc, this);
    }
    return true;
}

bool UacStream::startOnRtAudioThread() {
    loopClaimed_.store(false, std::memory_order_release);
    rtDonor_ = std::make_shared<RtThreadDonor>(*this);

    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Shared)  // an exclusive MMAP stream would replay stale data
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Mono)
        ->setDataCallback(rtDonor_)
        ->setErrorCallback(rtDonor_);
    oboe::Result r = builder.openStream(rtDonorStream_);
    if (r == oboe::Result::OK) {
        r = rtDonorStream_->requestStart();
    }
    if (r != oboe::Result::OK) {
        LOGW("RT donor stream failed (%s), running UAC loop on a normal thread", oboe::convertToText(r));
        closeRtDonor();
        return false;
    }

    // The first callback arrives within a few ms. If it does not, claim the loop here so a late
    // callback cannot run it too, and fall back to a normal thread.
    for (int i = 0; i < 30 && !loopClaimed_.load(std::memory_order_acquire); ++i) {
        usleep(10'000);
    }
    if (!loopClaimed_.exchange(true, std::memory_order_acq_rel)) {
        LOGW("RT donor stream never called back, running UAC loop on a normal thread");
        closeRtDonor();
        return false;
    }
    return true;
}

void UacStream::closeRtDonor() {
    if (rtDonorStream_) {
        rtDonorStream_->close();
        rtDonorStream_.reset();
    }
    rtDonor_.reset();
}

void UacStream::stop() {
    stopRequested_.store(true, std::memory_order_release);
    if (ioThread_.joinable()) {
        ioThread_.join();
    }
    if (rtDonorStream_) {
        // ioThreadFunc() runs on the donor's callback thread and clears running_ as its last step.
        while (running_.load(std::memory_order_acquire)) {
            usleep(1000);
        }
        closeRtDonor();
    }
    running_.store(false, std::memory_order_release);

    // Reset streaming interfaces to zero-bandwidth alt-setting 0 AFTER thread join.
    if (usbFd_ >= 0 && interfacesActivated_) {
        struct usbdevfs_setinterface si{};
        si.altsetting = 0;
        si.interface = captureAlt_.interfaceNum;
        if (ioctl(usbFd_, USBDEVFS_SETINTERFACE, &si) < 0 && errno != ENODEV) {
            LOGW("Reset capture iface %u to alt 0 failed: errno=%d", captureAlt_.interfaceNum, errno);
        }
        si.interface = playbackAlt_.interfaceNum;
        if (ioctl(usbFd_, USBDEVFS_SETINTERFACE, &si) < 0 && errno != ENODEV) {
            LOGW("Reset playback iface %u to alt 0 failed: errno=%d", playbackAlt_.interfaceNum, errno);
        }
        interfacesActivated_ = false;
    }

    // Free URB memory strictly after all in-flight URBs have been reaped.
    inUrbs_.clear();
    outUrbs_.clear();
    fbUrbs_.clear();
    inFlightCount_ = 0;
    usbFd_ = -1;
}

bool UacStream::submitUrb(IsoUrb& iso) {
    struct usbdevfs_urb* u = iso.urb();
    int ret = ioctl(usbFd_, USBDEVFS_SUBMITURB, u);
    if (ret < 0) {
        if (isFatalUsbError(errno)) {
            disconnected_.store(true, std::memory_order_release);
        } else {
            xrunCount_.fetch_add(1, std::memory_order_relaxed);
            LOGW("SUBMITURB ep=0x%02x failed: errno=%d (%s)", u->endpoint, errno, strerror(errno));
        }
        return false;
    }
    iso.inFlight = true;
    ++inFlightCount_;
    return true;
}

void UacStream::prepareSilentPlaybackUrb(IsoUrb& iso) {
    struct usbdevfs_urb* u = iso.urb();
    const uint32_t outFrameBytes = playbackAlt_.channels * playbackAlt_.subslotBytes;
    uint32_t totalBytes = 0;

    std::memset(iso.dataBuf.data(), 0, iso.dataBuf.size());
    for (uint32_t i = 0; i < iso.numPackets; ++i) {
        outFrac16_16_ += baseRate16_16_;
        uint32_t frames = outFrac16_16_ >> 16;
        outFrac16_16_ &= 0xFFFFu;
        frames = std::clamp(frames, minOutPacketFrames_, maxOutPacketFrames_);
        uint32_t bytes = frames * outFrameBytes;
        u->iso_frame_desc[i].length = bytes;
        u->iso_frame_desc[i].actual_length = 0;
        u->iso_frame_desc[i].status = 0;
        totalBytes += bytes;
    }

    u->type = USBDEVFS_URB_TYPE_ISO;
    u->endpoint = playbackAlt_.endpointAddr;
    u->flags = USBDEVFS_URB_ISO_ASAP;
    u->buffer = iso.dataBuf.data();
    u->buffer_length = static_cast<int>(totalBytes);
    u->number_of_packets = static_cast<int>(iso.numPackets);
    u->usercontext = &iso;
}

void UacStream::handleFeedbackUrb(IsoUrb& iso) {
    struct usbdevfs_urb* u = iso.urb();
    const auto& desc = u->iso_frame_desc[0];

    if (desc.status == 0 && desc.actual_length >= 3) {
        uint32_t raw = (desc.actual_length >= 4)
            ? readU32LE(iso.dataBuf.data())
            : (readU24LE(iso.dataBuf.data()) << 2);

        if (raw > 0) {
            // Feedback is samples per (micro)frame; scale by 2^(dataBInterval - 1) to get samples/packet.
            uint32_t intervalShift = (playbackAlt_.interval > 1 && playbackAlt_.interval <= 16)
                ? static_cast<uint32_t>(playbackAlt_.interval - 1)
                : 0u;
            uint64_t scaled = static_cast<uint64_t>(raw) << intervalShift;

            const uint64_t minValid = (static_cast<uint64_t>(nominalRate16_16_) * 95u) / 100u;
            const uint64_t maxValid = (static_cast<uint64_t>(nominalRate16_16_) * 105u) / 100u;

            auto applyShift = [](uint64_t val, int shift) -> uint64_t {
                return shift >= 0 ? (val << shift) : (val >> (-shift));
            };

            if (!fbShiftLocked_) {
                const int candidates[] = {0, 2, -2, 1, -1, 4, -4, 3, -3};
                for (int s : candidates) {
                    uint64_t v = applyShift(scaled, s);
                    if (v >= minValid && v <= maxValid) {
                        fbShift_ = s;
                        fbShiftLocked_ = true;
                        LOGI("UAC explicit feedback locked (len=%u shift=%d rate=%.4f frames/pkt)",
                             desc.actual_length, fbShift_, static_cast<double>(v) / 65536.0);
                        break;
                    }
                }
            }

            if (fbShiftLocked_) {
                uint64_t v = applyShift(scaled, fbShift_);
                if (v >= minValid && v <= maxValid) {
                    // Exponential smoothing (1/4 new, 3/4 old) to filter quantization jitter.
                    uint32_t target = static_cast<uint32_t>(v);
                    baseRate16_16_ = (baseRate16_16_ * 3u + target) / 4u;
                }
            }
        }
    }

    // Resubmit feedback URB
    u->iso_frame_desc[0].length = std::min<unsigned int>(iso.packetStride,
                                                         status_.highSpeed ? 4u : 3u);
    u->iso_frame_desc[0].actual_length = 0;
    u->iso_frame_desc[0].status = 0;
    u->buffer_length = static_cast<int>(u->iso_frame_desc[0].length);
    submitUrb(iso);
}

void UacStream::handleCaptureUrb(IsoUrb& iso) {
    struct usbdevfs_urb* u = iso.urb();
    const uint32_t inFrameBytes = captureAlt_.channels * captureAlt_.subslotBytes;

    for (uint32_t i = 0; i < iso.numPackets; ++i) {
        const auto& desc = u->iso_frame_desc[i];
        if (desc.status != 0) {
            if (warmupUrbs_ == 0) {
                xrunCount_.fetch_add(1, std::memory_order_relaxed);
            }
            continue;
        }
        uint32_t bytes = desc.actual_length;
        if (bytes >= inFrameBytes) {
            uint32_t frames = bytes / inFrameBytes;
            if (frames > decodeScratch_.size()) {
                frames = static_cast<uint32_t>(decodeScratch_.size());
            }
            const uint8_t* pktPtr = iso.dataBuf.data() + static_cast<size_t>(i) * iso.packetStride;
            decodeUacCapture(pktPtr, frames, captureAlt_.channels,
                             captureAlt_.format, config_.inputChannel, decodeScratch_.data());
            captureRing_.write(decodeScratch_.data(), frames);
        }
    }

    // Prepare & immediately resubmit IN URB
    for (uint32_t i = 0; i < iso.numPackets; ++i) {
        u->iso_frame_desc[i].length = iso.packetStride;
        u->iso_frame_desc[i].actual_length = 0;
        u->iso_frame_desc[i].status = 0;
    }
    u->buffer_length = static_cast<int>(iso.numPackets * iso.packetStride);
    submitUrb(iso);
}

void UacStream::refillPlaybackUrb(IsoUrb& iso) {
    struct usbdevfs_urb* u = iso.urb();
    const uint32_t outFrameBytes = playbackAlt_.channels * playbackAlt_.subslotBytes;

    // Unified always-on ring-fill servo around targetRingFrames_.
    // Gently nudges playback packet rate up when ring > target and down when ring < target.
    // Note: overflow trimming runs AFTER Phase 5 finishes draining all reaped OUT URBs so we
    // never discard buffered frames right before popping them on a multi-URB wake.
    uint32_t ringFrames = static_cast<uint32_t>(playbackRing_.available() / 2);

    int32_t errorFrames = static_cast<int32_t>(ringFrames) - static_cast<int32_t>(targetRingFrames_);
    // Apply a +/- 1 URB deadband so Synchronous UAC1 interfaces receive constant exact-size
    // packets during steady state (no 47/49-frame packet jitter) while still correcting drift.
    const int32_t deadband = static_cast<int32_t>(maxOutPacketFrames_);
    int32_t adjError = 0;
    if (errorFrames > deadband) {
        adjError = errorFrames - deadband;
    } else if (errorFrames < -deadband) {
        adjError = errorFrames + deadband;
    }
    int32_t servo16_16 = std::clamp(adjError * 64, -32768, 32768);
    int64_t rateSigned = static_cast<int64_t>(baseRate16_16_) + static_cast<int64_t>(servo16_16);
    uint32_t effectiveRate = rateSigned > 0 ? static_cast<uint32_t>(rateSigned) : nominalRate16_16_;

    uint32_t totalBytes = 0;
    uint8_t* writePtr = iso.dataBuf.data();
    bool hadUnderrun = false;

    for (uint32_t i = 0; i < iso.numPackets; ++i) {
        outFrac16_16_ += effectiveRate;
        uint32_t frames = outFrac16_16_ >> 16;
        outFrac16_16_ &= 0xFFFFu;
        frames = std::clamp(frames, minOutPacketFrames_, maxOutPacketFrames_);

        size_t needSamples = static_cast<size_t>(frames) * 2;
        size_t gotSamples = playbackRing_.read(encodeScratch_.data(), needSamples);
        if (gotSamples < needSamples) {
            std::memset(encodeScratch_.data() + gotSamples, 0,
                        (needSamples - gotSamples) * sizeof(float));
            hadUnderrun = true;
        }

        encodeUacPlayback(encodeScratch_.data(), frames, playbackAlt_.channels,
                          playbackAlt_.format, playbackAlt_.bitResolution, writePtr);

        uint32_t bytes = frames * outFrameBytes;
        u->iso_frame_desc[i].length = bytes;
        u->iso_frame_desc[i].actual_length = 0;
        u->iso_frame_desc[i].status = 0;
        writePtr += bytes;
        totalBytes += bytes;
    }

    if (hadUnderrun && warmupUrbs_ == 0) {
        xrunCount_.fetch_add(1, std::memory_order_relaxed);
    }

    u->buffer_length = static_cast<int>(totalBytes);
    submitUrb(iso);
}

void UacStream::ioThreadFunc() {
    pthread_setname_np(pthread_self(), "grc-uac-rt");
    const long tid = getTid();
    if (setpriority(PRIO_PROCESS, static_cast<id_t>(tid), -19) != 0) {
        LOGW("setpriority(-19) failed: errno=%d", errno);
    }
    {
        struct sched_param sp{};
        sched_getparam(0, &sp);
        const int policy = sched_getscheduler(0) & ~SCHED_RESET_ON_FORK;
        LOGI("grc-uac-rt tid=%ld sched=%s rtprio=%d", tid,
             policy == SCHED_FIFO ? "FIFO" : policy == SCHED_RR ? "RR" : "OTHER", sp.sched_priority);
    }

    // Create ADPF PerformanceHint session (API 33+) so Android lifts uclamp.min
    // and avoids multi-millisecond runqueue/DVFS stalls on our 1 ms USB cadence.
    const auto& perfApi = getPerfHintApi();
    void* perfSession = nullptr;
    constexpr int64_t kPerfTargetNs = 1'000'000LL;  // 1 ms USB frame period
    if (perfApi.available()) {
        void* mgr = perfApi.getManager();
        if (mgr) {
            int32_t tids[1] = { static_cast<int32_t>(tid) };
            perfSession = perfApi.createSession(mgr, tids, 1, kPerfTargetNs);
            if (perfSession) {
                LOGI("PerformanceHint session created for grc-uac-rt tid=%ld target=%lldns",
                     tid, static_cast<long long>(kPerfTargetNs));
            }
        }
    }

    // Pin after ADPF session attach, and remember the mask so we can re-assert it
    // whenever Android cpuset transitions (top-app/foreground/screen) wipe Cpus_allowed.
    cpu_set_t fastCoreSet;
    const unsigned long fastCoreMask = computeFastCoreSet(fastCoreSet);
    if (fastCoreMask != 0 && sched_setaffinity(0, sizeof(fastCoreSet), &fastCoreSet) == 0) {
        LOGI("grc-uac-rt tid=%ld pinned to fast cores mask=0x%lx", tid, fastCoreMask);
    }

    // Submit initial Capture (IN) URBs.
    for (auto& iso : inUrbs_) {
        struct usbdevfs_urb* u = iso->urb();
        u->type = USBDEVFS_URB_TYPE_ISO;
        u->endpoint = captureAlt_.endpointAddr;
        u->flags = USBDEVFS_URB_ISO_ASAP;
        u->buffer = iso->dataBuf.data();
        u->buffer_length = static_cast<int>(iso->numPackets * iso->packetStride);
        u->number_of_packets = static_cast<int>(iso->numPackets);
        u->usercontext = iso.get();
        for (uint32_t i = 0; i < iso->numPackets; ++i) {
            u->iso_frame_desc[i].length = iso->packetStride;
        }
        if (!submitUrb(*iso)) break;
    }

    // Submit initial Explicit Feedback URBs (if present).
    for (auto& iso : fbUrbs_) {
        struct usbdevfs_urb* u = iso->urb();
        u->type = USBDEVFS_URB_TYPE_ISO;
        u->endpoint = playbackAlt_.feedbackEndpointAddr;
        u->flags = USBDEVFS_URB_ISO_ASAP;
        u->buffer = iso->dataBuf.data();
        uint32_t pktLen = std::min<uint32_t>(iso->packetStride, status_.highSpeed ? 4u : 3u);
        u->buffer_length = static_cast<int>(pktLen);
        u->number_of_packets = 1;
        u->usercontext = iso.get();
        u->iso_frame_desc[0].length = pktLen;
        if (!submitUrb(*iso)) break;
    }

    // Submit initial Playback (OUT) URBs filled with plain silence (not drawn from ring).
    for (auto& iso : outUrbs_) {
        prepareSilentPlaybackUrb(*iso);
        if (!submitUrb(*iso)) break;
    }

    // Fixed-capacity stack vectors for per-wake ordered processing (zero heap allocs).
    constexpr size_t kMaxBatch = 32;
    IsoUrb* reapedIn[kMaxBatch];
    IsoUrb* reapedFb[kMaxBatch];
    IsoUrb* reapedOut[kMaxBatch];

    int consecutiveTimeouts = 0;
    const uint32_t blockFrames = status_.blockFrames;
    const double sampleRateD = static_cast<double>(status_.sampleRate);

    // 1-second diagnostic counters (RT-thread only, zero allocations)
    auto nowNs = []() -> int64_t {
        struct timespec ts{};
        clock_gettime(CLOCK_MONOTONIC, &ts);
        return static_cast<int64_t>(ts.tv_sec) * 1'000'000'000LL + ts.tv_nsec;
    };
    int64_t statsStartNs = nowNs();
    int64_t lastWakeNs = statsStartNs;
    int64_t maxWakeUs = 0;
    int64_t maxWorkUs = 0;
    int64_t perfWindowMaxNs = 0;
    uint32_t perfWakeCounter = 0;
    uint32_t statInFrames = 0;
    uint32_t statOutFrames = 0;
    uint32_t statInErrs = 0;
    uint32_t statOutErrs = 0;
    uint32_t statOutStarve = 0;
    uint32_t statRingDrops = 0;
    uint32_t statOutUnders = 0;
    uint32_t statMaxNIn = 0;
    uint32_t statMaxNOut = 0;
    int statLastInStatus = 0;
    uint32_t statRingMin = UINT32_MAX;
    uint32_t statRingMax = 0;
    const uint32_t inFrameBytes = captureAlt_.channels * captureAlt_.subslotBytes;
    const uint32_t outFrameBytes = playbackAlt_.channels * playbackAlt_.subslotBytes;
    const uint32_t inPps = uacPacketsPerSecond(captureAlt_.interval, status_.highSpeed);
    const double inUrbMs = (static_cast<double>(inPacketsPerUrb_) * 1000.0) / static_cast<double>(inPps);
    const double outUrbMs = (static_cast<double>(outPacketsPerUrb_) * 1000.0) / static_cast<double>(outPps_);
    const uint32_t outUrbsPerSec = std::max(1u, outPps_ / outPacketsPerUrb_);
    const uint32_t outFramesPerUrb = (status_.sampleRate + outUrbsPerSec - 1u) / outUrbsPerSec;
    const uint32_t maxAllowedRing = targetRingFrames_ +
        std::max<uint32_t>(blockFrames * 4u, outUrbDepth_ * outFramesPerUrb);

    while (!stopRequested_.load(std::memory_order_acquire) &&
           !disconnected_.load(std::memory_order_acquire)) {
        struct pollfd pfd{};
        pfd.fd = usbFd_;
        pfd.events = POLLOUT;  // usbfs signals POLLOUT when a completed URB is ready to reap

        int pr = poll(&pfd, 1, 50);
        int64_t wakeNs = nowNs();
        int64_t wakeGapUs = (wakeNs - lastWakeNs) / 1000;
        if (wakeGapUs > maxWakeUs) maxWakeUs = wakeGapUs;
        lastWakeNs = wakeNs;

        if (pr < 0) {
            if (errno == EINTR) continue;
            LOGE("poll() failed: errno=%d (%s)", errno, strerror(errno));
            disconnected_.store(true, std::memory_order_release);
            break;
        }
        if (pr == 0) {
            if (++consecutiveTimeouts >= kMaxConsecutiveTimeouts) {
                LOGE("UAC stream stalled (%d consecutive poll timeouts), marking dead", consecutiveTimeouts);
                disconnected_.store(true, std::memory_order_release);
                break;
            }
            continue;
        }
        if (pfd.revents & (POLLERR | POLLHUP | POLLNVAL)) {
            LOGW("USB device disconnected (poll revents=0x%x)", pfd.revents);
            disconnected_.store(true, std::memory_order_release);
            break;
        }

        // Phase 1: Reap ALL completed URBs first.
        size_t nIn = 0, nFb = 0, nOut = 0;
        bool fatalError = false;
        while (true) {
            struct usbdevfs_urb* reaped = nullptr;
            int r = ioctl(usbFd_, USBDEVFS_REAPURBNDELAY, &reaped);
            if (r < 0) {
                if (errno == EAGAIN) break;
                if (isFatalUsbError(errno)) {
                    disconnected_.store(true, std::memory_order_release);
                    fatalError = true;
                }
                break;
            }
            if (!reaped) break;
            consecutiveTimeouts = 0;

            auto* iso = static_cast<IsoUrb*>(reaped->usercontext);
            if (iso && iso->inFlight) {
                iso->inFlight = false;
                --inFlightCount_;
            }
            if (warmupUrbs_ > 0) {
                --warmupUrbs_;
            }

            if (reaped->status != 0 && isFatalUsbError(reaped->status)) {
                disconnected_.store(true, std::memory_order_release);
                fatalError = true;
                break;
            }
            if (!iso) continue;

            if (iso->kind == IsoUrb::Kind::Capture && nIn < kMaxBatch) {
                reapedIn[nIn++] = iso;
            } else if (iso->kind == IsoUrb::Kind::Feedback && nFb < kMaxBatch) {
                reapedFb[nFb++] = iso;
            } else if (iso->kind == IsoUrb::Kind::Playback && nOut < kMaxBatch) {
                reapedOut[nOut++] = iso;
            }
        }

        if (fatalError || stopRequested_.load(std::memory_order_acquire)) {
            break;
        }

        // Phase 2: Process Feedback URBs.
        for (size_t i = 0; i < nFb; ++i) {
            handleFeedbackUrb(*reapedFb[i]);
        }

        // Phase 3: Decode Capture URBs & immediately resubmit.
        for (size_t i = 0; i < nIn; ++i) {
            struct usbdevfs_urb* u = reapedIn[i]->urb();
            for (uint32_t p = 0; p < reapedIn[i]->numPackets; ++p) {
                const auto& d = u->iso_frame_desc[p];
                if (d.status != 0) {
                    ++statInErrs;
                    statLastInStatus = static_cast<int>(d.status);
                } else {
                    statInFrames += d.actual_length / inFrameBytes;
                }
            }
            handleCaptureUrb(*reapedIn[i]);
        }

        // Phase 4: Run all ready power-of-2 DSP blocks.
        while (captureRing_.available() >= blockFrames) {
            captureRing_.read(blockIn_.data(), blockFrames);
            callback_(blockIn_.data(), blockOutL_.data(), blockOutR_.data(), blockFrames);
            for (uint32_t f = 0; f < blockFrames; ++f) {
                blockStereo_[f * 2] = blockOutL_[f];
                blockStereo_[f * 2 + 1] = blockOutR_[f];
            }
            playbackRing_.write(blockStereo_.data(), static_cast<size_t>(blockFrames) * 2);
        }

        // Phase 5: Refill & resubmit Playback URBs.
        if (nIn > statMaxNIn) statMaxNIn = static_cast<uint32_t>(nIn);
        if (nOut > statMaxNOut) statMaxNOut = static_cast<uint32_t>(nOut);
        // If every single OUT URB completed before we woke, xHCI ran dry (hardware pop!).
        if (nOut >= outUrbDepth_ && warmupUrbs_ == 0) {
            ++statOutStarve;
            xrunCount_.fetch_add(1, std::memory_order_relaxed);
        }
        int32_t xrunsBeforeOut = xrunCount_.load(std::memory_order_relaxed);
        uint32_t outErrsThisWake = 0;
        for (size_t i = 0; i < nOut; ++i) {
            struct usbdevfs_urb* u = reapedOut[i]->urb();
            for (uint32_t p = 0; p < reapedOut[i]->numPackets; ++p) {
                if (u->iso_frame_desc[p].status != 0) {
                    ++statOutErrs;
                    if (warmupUrbs_ == 0) {
                        ++outErrsThisWake;
                    }
                }
            }
            refillPlaybackUrb(*reapedOut[i]);
            statOutFrames += static_cast<uint32_t>(reapedOut[i]->urb()->buffer_length) / outFrameBytes;
            uint32_t rf = static_cast<uint32_t>(playbackRing_.available() / 2);
            if (rf < statRingMin) statRingMin = rf;
            if (rf > statRingMax) statRingMax = rf;
        }
        int32_t xrunsAfterOut = xrunCount_.load(std::memory_order_relaxed);
        if (xrunsAfterOut > xrunsBeforeOut) {
            statOutUnders += static_cast<uint32_t>(xrunsAfterOut - xrunsBeforeOut);
        }
        if (outErrsThisWake > 0) {
            xrunCount_.fetch_add(static_cast<int32_t>(outErrsThisWake), std::memory_order_relaxed);
        }

        // Post-refill overflow safety cap: only trim AFTER all reaped OUT URBs have drained.
        // Count any trim as an xrun since dropping frames causes an audible splice.
        uint32_t postRingFrames = static_cast<uint32_t>(playbackRing_.available() / 2);
        if (postRingFrames > maxAllowedRing) {
            uint32_t toDrop = postRingFrames - targetRingFrames_;
            while (toDrop > 0) {
                uint32_t chunk = std::min<uint32_t>(toDrop, static_cast<uint32_t>(encodeScratch_.size() / 2));
                size_t dropped = playbackRing_.read(encodeScratch_.data(), static_cast<size_t>(chunk) * 2);
                if (dropped == 0) break;
                toDrop -= static_cast<uint32_t>(dropped / 2);
            }
            if (warmupUrbs_ == 0) {
                ++statRingDrops;
                xrunCount_.fetch_add(1, std::memory_order_relaxed);
            }
        }

        // Report actual duration to ADPF every 16 wakes (~16 ms) so PowerHAL lifts
        // uclamp.min when wakeup/processing latency approaches or exceeds the 1 ms target.
        int64_t workNs = nowNs() - wakeNs;
        if (workNs / 1000 > maxWorkUs) maxWorkUs = workNs / 1000;
        if (perfSession && perfApi.reportDuration) {
            int64_t lateNs = std::max<int64_t>(0, (wakeGapUs * 1000LL) - kPerfTargetNs);
            int64_t reportedNs = std::max<int64_t>(workNs + lateNs, kPerfTargetNs);
            if (reportedNs > perfWindowMaxNs) perfWindowMaxNs = reportedNs;
            if (++perfWakeCounter >= 16) {
                perfApi.reportDuration(perfSession, perfWindowMaxNs);
                perfWindowMaxNs = 0;
                perfWakeCounter = 0;
            }
        }

        // Update atomic latency estimate (ms).
        double outUrbsMs = static_cast<double>(outUrbDepth_) * outUrbMs;
        double ringMs = (static_cast<double>(playbackRing_.available() / 2) / sampleRateD) * 1000.0;
        double blockMs = (static_cast<double>(blockFrames) / sampleRateD) * 1000.0;
        latencyMs_.store(inUrbMs + blockMs + ringMs + outUrbsMs, std::memory_order_relaxed);

        // Rate-limited 1-second diagnostics & affinity guard
        if (wakeNs - statsStartNs >= 1'000'000'000LL) {
            unsigned long curAff = getCurrentAffinityMask();
            int repinned = 0;
            if (fastCoreMask != 0 && curAff != fastCoreMask) {
                if (sched_setaffinity(0, sizeof(fastCoreSet), &fastCoreSet) == 0) {
                    repinned = 1;
                }
            }
            LOGI("UAC stats: inFps=%u outFps=%u ring=[%u..%u]/%u inErr=%u(st=%d) outErr=%u starve=%u drop=%u under=%u maxWakeUs=%lld maxWorkUs=%lld batch=[%u,%u] cpu=%d aff=0x%lx repin=%d totalXruns=%d",
                 statInFrames, statOutFrames,
                 statRingMin == UINT32_MAX ? 0u : statRingMin, statRingMax, targetRingFrames_,
                 statInErrs, statLastInStatus, statOutErrs, statOutStarve, statRingDrops, statOutUnders,
                 static_cast<long long>(maxWakeUs), static_cast<long long>(maxWorkUs),
                 statMaxNIn, statMaxNOut, sched_getcpu(), curAff, repinned,
                 xrunCount_.load(std::memory_order_relaxed));
            statsStartNs = wakeNs;
            statInFrames = 0;
            statOutFrames = 0;
            statInErrs = 0;
            statOutErrs = 0;
            statOutStarve = 0;
            statRingDrops = 0;
            statOutUnders = 0;
            statMaxNIn = 0;
            statMaxNOut = 0;
            statLastInStatus = 0;
            statRingMin = UINT32_MAX;
            statRingMax = 0;
            maxWakeUs = 0;
            maxWorkUs = 0;
        }
    }

    // Deterministic URB teardown: discard every still-in-flight URB (synchronous usb_kill_urb),
    // then reap until inFlightCount_ == 0 (URBs remain reapable even after disconnect).
    auto discardPool = [&](std::vector<std::unique_ptr<IsoUrb>>& pool) {
        for (auto& iso : pool) {
            if (iso && iso->inFlight) {
                ioctl(usbFd_, USBDEVFS_DISCARDURB, iso->urb());
            }
        }
    };
    discardPool(inUrbs_);
    discardPool(fbUrbs_);
    discardPool(outUrbs_);

    int reapRetries = 0;
    while (inFlightCount_ > 0 && reapRetries < 200) {
        struct usbdevfs_urb* reaped = nullptr;
        int r = ioctl(usbFd_, USBDEVFS_REAPURBNDELAY, &reaped);
        if (r == 0 && reaped) {
            auto* iso = static_cast<IsoUrb*>(reaped->usercontext);
            if (iso && iso->inFlight) {
                iso->inFlight = false;
                --inFlightCount_;
            }
            continue;
        }
        if (errno == EAGAIN) {
            struct pollfd pfd{};
            pfd.fd = usbFd_;
            pfd.events = POLLOUT;
            int pr = poll(&pfd, 1, 5);
            if (pr <= 0) {
                ++reapRetries;
            }
            continue;
        }
        // ENODEV with no more reapable URBs
        break;
    }

    if (inFlightCount_ > 0) {
        LOGW("Teardown finished with %d URBs un-reaped", inFlightCount_);
    }

    if (perfSession && perfApi.closeSession) {
        perfApi.closeSession(perfSession);
        perfSession = nullptr;
    }

    LOGI("UAC RT thread exited (disconnected=%d xruns=%d)",
         disconnected_.load() ? 1 : 0, xrunCount_.load());
    // Last access to *this on the donor path: stop() may tear down state as soon as this is seen.
    running_.store(false, std::memory_order_release);
}

} // namespace guitarrackcraft

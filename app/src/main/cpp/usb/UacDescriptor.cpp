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

#include "UacDescriptor.h"
#include <algorithm>
#include <array>
#include <unordered_map>
#include <unordered_set>

namespace guitarrackcraft {

namespace {

constexpr uint8_t kDescConfig        = 0x02;
constexpr uint8_t kDescInterface     = 0x04;
constexpr uint8_t kDescEndpoint      = 0x05;
constexpr uint8_t kDescCsInterface   = 0x24;
constexpr uint8_t kDescCsEndpoint    = 0x25;

constexpr uint8_t kUsbClassAudio     = 0x01;
constexpr uint8_t kSubClassAC        = 0x01;
constexpr uint8_t kSubClassAS        = 0x02;
constexpr uint8_t kProtoUac2         = 0x20;

// AC class-specific subtypes
constexpr uint8_t kAcInputTerminal       = 0x02;
constexpr uint8_t kAcOutputTerminal      = 0x03;
constexpr uint8_t kAcMixerUnit           = 0x04;
constexpr uint8_t kAcSelectorUnit        = 0x05;
constexpr uint8_t kAcFeatureUnit         = 0x06;
constexpr uint8_t kAcEffectUnitUac2      = 0x07;
constexpr uint8_t kAcProcessingUnitUac1  = 0x07;
constexpr uint8_t kAcExtensionUnitUac1   = 0x08;
constexpr uint8_t kAcProcessingUnitUac2  = 0x08;
constexpr uint8_t kAcExtensionUnitUac2   = 0x09;
constexpr uint8_t kAcClockSource         = 0x0A;
constexpr uint8_t kAcClockSelector       = 0x0B;
constexpr uint8_t kAcSampleRateConverter = 0x0D;

constexpr uint16_t kTerminalUsbStreaming = 0x0101;

// AS class-specific subtypes
constexpr uint8_t kAsGeneral         = 0x01;
constexpr uint8_t kAsFormatType      = 0x02;

// CS endpoint subtypes
constexpr uint8_t kEpGeneral         = 0x01;

inline uint16_t readU16LE(const uint8_t* p) {
    return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}

inline uint32_t readU24LE(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16);
}

inline uint32_t readU32LE(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) |
           (static_cast<uint32_t>(p[3]) << 24);
}

UacSampleFormat mapSampleFormat(uint8_t subslotBytes, uint8_t bitResolution) {
    if (subslotBytes == 2 && bitResolution <= 16) {
        return UacSampleFormat::S16_LE;
    }
    if (subslotBytes == 3 && bitResolution <= 24) {
        return UacSampleFormat::S24_3LE;
    }
    if (subslotBytes == 4 && (bitResolution == 24 || bitResolution == 32)) {
        return UacSampleFormat::S32_LE;
    }
    return UacSampleFormat::Unknown;
}

UacSyncType decodeSyncType(uint8_t bmAttributes) {
    switch ((bmAttributes >> 2) & 0x03u) {
        case 1: return UacSyncType::Async;
        case 2: return UacSyncType::Adaptive;
        case 3: return UacSyncType::Sync;
        default: return UacSyncType::None;
    }
}

struct PendingAlt {
    bool active = false;
    bool isPcm = false;
    bool hasFormat = false;
    bool hasDataEp = false;
    UacEndpointInfo ep;
};

} // namespace

bool UacEndpointInfo::supportsSampleRate(uint32_t rate) const {
    if (!sampleRates.empty()) {
        return std::find(sampleRates.begin(), sampleRates.end(), rate) != sampleRates.end();
    }
    if (minSampleRate > 0 && maxSampleRate >= minSampleRate) {
        return rate >= minSampleRate && rate <= maxSampleRate;
    }
    // UAC2 does not list sample rates in the format descriptor (queried via clock RANGE).
    return true;
}

uint32_t uacPacketsPerSecond(uint8_t bInterval, bool highSpeed) {
    uint8_t clamped = bInterval < 1 ? 1 : (bInterval > 16 ? 16 : bInterval);
    uint32_t baseRate = highSpeed ? 8000u : 1000u;
    uint32_t divisor = 1u << (clamped - 1u);
    uint32_t pps = baseRate / divisor;
    return pps > 0 ? pps : 1u;
}

bool parseUacDescriptors(const uint8_t* data,
                         size_t length,
                         uint8_t activeConfigValue,
                         UacDeviceConfig& outConfig) {
    outConfig = UacDeviceConfig{};
    if (!data || length < 9) {
        return false;
    }

    // Locate the active Configuration Descriptor (or first if activeConfigValue == 0).
    size_t cfgStart = length;
    size_t cfgEnd = length;
    size_t firstCfgStart = length;
    size_t firstCfgEnd = length;

    size_t pos = 0;
    while (pos + 2 <= length) {
        uint8_t bLength = data[pos];
        uint8_t bDescType = data[pos + 1];
        if (bLength < 2 || pos + bLength > length) {
            break;
        }
        if (bDescType == kDescConfig && bLength >= 9) {
            uint16_t wTotalLength = readU16LE(data + pos + 2);
            uint8_t bConfigVal = data[pos + 5];
            size_t end = std::min(length, pos + static_cast<size_t>(wTotalLength));
            if (firstCfgStart == length) {
                firstCfgStart = pos;
                firstCfgEnd = end;
            }
            if (activeConfigValue != 0 && bConfigVal == activeConfigValue) {
                cfgStart = pos;
                cfgEnd = end;
                break;
            }
            // Jump to the next configuration descriptor if wTotalLength is valid.
            if (end > pos) {
                pos = end;
                continue;
            }
        }
        pos += bLength;
    }

    if (cfgStart == length) {
        if (firstCfgStart == length) {
            return false;
        }
        cfgStart = firstCfgStart;
        cfgEnd = firstCfgEnd;
    }

    // Audio Control topology maps for clock resolution and Feature Unit role classification
    std::unordered_map<uint8_t, uint8_t> terminalToClock;
    std::unordered_map<uint8_t, std::vector<uint8_t>> clockSelectors;
    std::unordered_map<uint8_t, bool> clockSources;
    std::unordered_map<uint8_t, uint16_t> inputTerminals;
    std::unordered_map<uint8_t, uint16_t> outputTerminals;
    std::unordered_map<uint8_t, std::vector<uint8_t>> entitySources;

    bool foundAC = false;
    uint8_t curClass = 0;
    uint8_t curSubClass = 0;
    uint8_t curProto = 0;
    uint8_t curIfaceNum = 0;
    uint8_t curAltSetting = 0;

    PendingAlt pending;
    auto commitPending = [&]() {
        if (!pending.active) return;
        if (pending.isPcm && pending.hasFormat && pending.hasDataEp &&
            pending.ep.channels > 0 && pending.ep.format != UacSampleFormat::Unknown) {
            if (pending.ep.isCapture()) {
                outConfig.captureAlts.push_back(pending.ep);
            } else {
                outConfig.playbackAlts.push_back(pending.ep);
            }
        }
        pending = PendingAlt{};
    };

    pos = cfgStart;
    while (pos + 2 <= cfgEnd) {
        uint8_t bLength = data[pos];
        uint8_t bDescType = data[pos + 1];
        if (bLength < 2 || pos + bLength > cfgEnd) {
            break;
        }
        const uint8_t* d = data + pos;

        if (bDescType == kDescInterface && bLength >= 9) {
            commitPending();
            curIfaceNum = d[2];
            curAltSetting = d[3];
            curClass = d[5];
            curSubClass = d[6];
            curProto = d[7];

            if (curClass == kUsbClassAudio && curSubClass == kSubClassAC && !foundAC) {
                foundAC = true;
                outConfig.uacVersion = (curProto == kProtoUac2) ? 2 : 1;
                outConfig.acInterfaceNum = curIfaceNum;
            } else if (curClass == kUsbClassAudio && curSubClass == kSubClassAS && curAltSetting > 0) {
                pending.active = true;
                pending.ep.interfaceNum = curIfaceNum;
                pending.ep.altSetting = curAltSetting;
            }
        } else if (bDescType == kDescCsInterface && bLength >= 3) {
            uint8_t subtype = d[2];
            if (curClass == kUsbClassAudio && curSubClass == kSubClassAC) {
                auto addMultiPinSources = [&](uint8_t unitId, size_t nrPinsOff) {
                    if (nrPinsOff >= bLength) return;
                    uint8_t nrPins = d[nrPinsOff];
                    auto& srcs = entitySources[unitId];
                    for (uint8_t i = 0; i < nrPins && nrPinsOff + 1 + i < bLength; ++i) {
                        srcs.push_back(d[nrPinsOff + 1 + i]);
                    }
                };

                if (outConfig.uacVersion == 2) {
                    if (subtype == kAcClockSource && bLength >= 8) {
                        clockSources[d[3]] = true;
                    } else if (subtype == kAcClockSelector && bLength >= 6) {
                        uint8_t selId = d[3];
                        uint8_t nrPins = d[4];
                        std::vector<uint8_t> pins;
                        for (uint8_t i = 0; i < nrPins && static_cast<size_t>(5 + i) < bLength; ++i) {
                            pins.push_back(d[5 + i]);
                        }
                        if (!pins.empty()) {
                            clockSelectors[selId] = std::move(pins);
                        }
                    } else if (subtype == kAcInputTerminal && bLength >= 17) {
                        inputTerminals[d[3]] = readU16LE(d + 4);
                        terminalToClock[d[3]] = d[7];
                    } else if (subtype == kAcOutputTerminal && bLength >= 12) {
                        outputTerminals[d[3]] = readU16LE(d + 4);
                        entitySources[d[3]].push_back(d[7]);
                        terminalToClock[d[3]] = d[8];
                    } else if ((subtype == kAcMixerUnit || subtype == kAcSelectorUnit) && bLength >= 6) {
                        addMultiPinSources(d[3], 4);
                    } else if (subtype == kAcFeatureUnit && bLength >= 10) {
                        // UAC2 Feature Unit: bUnitID(3), bSourceID(4), bmaControls[0..N](4B each), iFeature(last)
                        entitySources[d[3]].push_back(d[4]);
                        size_t ctrlBytes = (bLength > 6) ? (bLength - 6) : 0;
                        size_t entries = ctrlBytes / 4;
                        uint8_t numCh = (entries > 1) ? static_cast<uint8_t>(entries - 1) : 0;
                        outConfig.featureUnits.push_back(UacFeatureUnit{d[3], numCh});
                    } else if (subtype == kAcEffectUnitUac2 && bLength >= 7) {
                        entitySources[d[3]].push_back(d[6]);
                    } else if ((subtype == kAcProcessingUnitUac2 || subtype == kAcExtensionUnitUac2) && bLength >= 8) {
                        addMultiPinSources(d[3], 6);
                    } else if (subtype == kAcSampleRateConverter && bLength >= 5) {
                        entitySources[d[3]].push_back(d[4]);
                    }
                } else {
                    if (subtype == kAcInputTerminal && bLength >= 12) {
                        inputTerminals[d[3]] = readU16LE(d + 4);
                    } else if (subtype == kAcOutputTerminal && bLength >= 9) {
                        outputTerminals[d[3]] = readU16LE(d + 4);
                        entitySources[d[3]].push_back(d[7]);
                    } else if ((subtype == kAcMixerUnit || subtype == kAcSelectorUnit) && bLength >= 6) {
                        addMultiPinSources(d[3], 4);
                    } else if (subtype == kAcFeatureUnit && bLength >= 7) {
                        // UAC1 Feature Unit: bUnitID(3), bSourceID(4), bControlSize(5), bmaControls..., iFeature
                        entitySources[d[3]].push_back(d[4]);
                        uint8_t ctrlSize = d[5];
                        if (ctrlSize > 0 && bLength >= static_cast<size_t>(7 + ctrlSize)) {
                            size_t entries = (bLength - 7) / ctrlSize;
                            uint8_t numCh = (entries > 1) ? static_cast<uint8_t>(entries - 1) : 0;
                            outConfig.featureUnits.push_back(UacFeatureUnit{d[3], numCh});
                        }
                    } else if ((subtype == kAcProcessingUnitUac1 || subtype == kAcExtensionUnitUac1) && bLength >= 8) {
                        addMultiPinSources(d[3], 6);
                    }
                }
            } else if (pending.active && curClass == kUsbClassAudio && curSubClass == kSubClassAS) {
                if (subtype == kAsGeneral) {
                    if (outConfig.uacVersion == 2 && bLength >= 16) {
                        pending.ep.terminalLink = d[3];
                        uint8_t fmtType = d[5];
                        uint32_t bmFormats = readU32LE(d + 6);
                        pending.ep.channels = d[10];
                        pending.isPcm = (fmtType == 1) && ((bmFormats & 0x01u) != 0);
                    } else if (outConfig.uacVersion == 1 && bLength >= 7) {
                        pending.ep.terminalLink = d[3];
                        uint16_t formatTag = readU16LE(d + 5);
                        pending.isPcm = (formatTag == 0x0001u);
                    }
                } else if (subtype == kAsFormatType && bLength >= 6) {
                    uint8_t fmtType = d[3];
                    if (fmtType == 1) {
                        if (outConfig.uacVersion == 2 && bLength >= 6) {
                            pending.ep.subslotBytes = d[4];
                            pending.ep.bitResolution = d[5];
                            pending.ep.format = mapSampleFormat(pending.ep.subslotBytes, pending.ep.bitResolution);
                            pending.hasFormat = true;
                        } else if (outConfig.uacVersion == 1 && bLength >= 8) {
                            pending.ep.channels = d[4];
                            pending.ep.subslotBytes = d[5];
                            pending.ep.bitResolution = d[6];
                            pending.ep.format = mapSampleFormat(pending.ep.subslotBytes, pending.ep.bitResolution);
                            uint8_t samFreqType = d[7];
                            if (samFreqType == 0 && bLength >= 14) {
                                pending.ep.minSampleRate = readU24LE(d + 8);
                                pending.ep.maxSampleRate = readU24LE(d + 11);
                            } else {
                                for (uint8_t i = 0; i < samFreqType; ++i) {
                                    size_t off = 8 + static_cast<size_t>(i) * 3;
                                    if (off + 3 > bLength) break;
                                    pending.ep.sampleRates.push_back(readU24LE(d + off));
                                }
                            }
                            pending.hasFormat = true;
                        }
                    }
                }
            }
        } else if (bDescType == kDescEndpoint && pending.active && bLength >= 7) {
            // Note: UAC1 standard audio endpoint descriptors are 9 bytes (extra bRefresh, bSynchAddress);
            // walking by bLength handles both 7-byte and 9-byte forms cleanly.
            uint8_t epAddr = d[2];
            uint8_t bmAttr = d[3];
            if ((bmAttr & 0x03u) == 0x01u) {  // Isochronous
                uint16_t rawMaxPkt = readU16LE(d + 4);
                uint16_t baseMaxPkt = rawMaxPkt & 0x07FFu;
                uint16_t mult = 1u + ((rawMaxPkt >> 11) & 0x03u);
                uint16_t maxPkt = static_cast<uint16_t>(baseMaxPkt * mult);
                uint8_t interval = d[6] == 0 ? 1 : d[6];
                uint8_t usageType = (bmAttr >> 4) & 0x03u;

                bool isExplicitFeedback = (usageType == 0x01u) ||
                    (pending.hasDataEp && !pending.ep.isCapture() && (epAddr & 0x80u) != 0);

                if (isExplicitFeedback) {
                    pending.ep.feedbackEndpointAddr = epAddr;
                    pending.ep.feedbackMaxPacketSize = maxPkt;
                    pending.ep.feedbackInterval = interval;
                } else if (!pending.hasDataEp) {
                    pending.ep.endpointAddr = epAddr;
                    pending.ep.maxPacketSize = maxPkt;
                    pending.ep.interval = interval;
                    pending.ep.syncType = decodeSyncType(bmAttr);
                    pending.hasDataEp = true;
                }
            }
        } else if (bDescType == kDescCsEndpoint && pending.active && bLength >= 4) {
            if (outConfig.uacVersion == 1 && d[2] == kEpGeneral) {
                if ((d[3] & 0x01u) != 0) {
                    pending.ep.hasSamFreqControl = true;
                }
            }
        }

        pos += bLength;
    }

    commitPending();

    if (!foundAC || outConfig.captureAlts.empty() || outConfig.playbackAlts.empty()) {
        return false;
    }

    // Resolve UAC2 clock source IDs (walking through clock selectors if needed).
    if (outConfig.uacVersion == 2) {
        auto resolveClock = [&](UacEndpointInfo& ep) {
            auto it = terminalToClock.find(ep.terminalLink);
            if (it == terminalToClock.end()) return;
            uint8_t id = it->second;
            for (int depth = 0; depth < 4; ++depth) {
                if (clockSources.count(id)) {
                    ep.clockSourceId = id;
                    return;
                }
                auto selIt = clockSelectors.find(id);
                if (selIt != clockSelectors.end() && !selIt->second.empty()) {
                    if (ep.clockSelectorId == 0) {
                        ep.clockSelectorId = id;
                    }
                    id = selIt->second[0];
                } else {
                    break;
                }
            }
            // Fallback: use last resolved ID even if Clock Source descriptor wasn't seen.
            ep.clockSourceId = id;
        };

        for (auto& alt : outConfig.captureAlts) resolveClock(alt);
        for (auto& alt : outConfig.playbackAlts) resolveClock(alt);
    }

    // Classify Feature Units by Audio Control signal-flow topology so callers can unmute
    // USB playback/capture paths while muting hardware direct-monitoring (sidetone) paths.
    if (!outConfig.featureUnits.empty()) {
        std::unordered_map<uint8_t, std::vector<uint8_t>> entitySinks;
        for (const auto& kv : entitySources) {
            for (uint8_t src : kv.second) {
                entitySinks[src].push_back(kv.first);
            }
        }

        std::unordered_set<uint8_t> usbInputTerminals;
        std::unordered_set<uint8_t> usbOutputTerminals;
        for (const auto& kv : inputTerminals) {
            if (kv.second == kTerminalUsbStreaming) {
                usbInputTerminals.insert(kv.first);
            }
        }
        for (const auto& alt : outConfig.playbackAlts) {
            if (alt.terminalLink != 0) {
                usbInputTerminals.insert(alt.terminalLink);
            }
        }
        for (const auto& kv : outputTerminals) {
            if (kv.second == kTerminalUsbStreaming) {
                usbOutputTerminals.insert(kv.first);
            }
        }
        for (const auto& alt : outConfig.captureAlts) {
            if (alt.terminalLink != 0) {
                usbOutputTerminals.insert(alt.terminalLink);
            }
        }

        auto traverse = [](uint8_t startId,
                           const std::unordered_map<uint8_t, std::vector<uint8_t>>& adj,
                           auto&& onNode) {
            std::array<bool, 256> visited{};
            std::vector<uint8_t> stack;
            visited[startId] = true;
            stack.push_back(startId);
            while (!stack.empty()) {
                uint8_t cur = stack.back();
                stack.pop_back();
                auto it = adj.find(cur);
                if (it == adj.end()) continue;
                for (uint8_t next : it->second) {
                    if (!visited[next]) {
                        visited[next] = true;
                        onNode(next);
                        stack.push_back(next);
                    }
                }
            }
        };

        for (auto& fu : outConfig.featureUnits) {
            bool hasUsbIn = false;
            bool hasPhysIn = false;
            bool hasUsbOut = false;
            bool hasPhysOut = false;

            traverse(fu.unitId, entitySources, [&](uint8_t id) {
                if (usbInputTerminals.count(id)) {
                    hasUsbIn = true;
                } else if (inputTerminals.count(id)) {
                    hasPhysIn = true;
                }
            });
            traverse(fu.unitId, entitySinks, [&](uint8_t id) {
                if (usbOutputTerminals.count(id)) {
                    hasUsbOut = true;
                } else if (outputTerminals.count(id)) {
                    hasPhysOut = true;
                }
            });

            if (hasPhysIn && !hasUsbIn && hasPhysOut && !hasUsbOut) {
                fu.role = UacFeatureUnitRole::DirectMonitor;
            } else if (hasUsbIn && (hasPhysOut || !hasUsbOut)) {
                fu.role = UacFeatureUnitRole::Playback;
            } else if (hasUsbOut && (hasPhysIn || !hasUsbIn)) {
                fu.role = UacFeatureUnitRole::Capture;
            } else {
                fu.role = UacFeatureUnitRole::Unknown;
            }
        }
    }

    return true;
}

const UacEndpointInfo* selectBestAlt(const std::vector<UacEndpointInfo>& alts,
                                     uint32_t targetSampleRate,
                                     bool highSpeed,
                                     bool preferStereo) {
    const UacEndpointInfo* best = nullptr;
    int bestScore = -1;

    for (const auto& alt : alts) {
        if (!alt.supportsSampleRate(targetSampleRate)) {
            continue;
        }
        if (alt.channels == 0 || alt.subslotBytes == 0 || alt.format == UacSampleFormat::Unknown) {
            continue;
        }

        // Validate wMaxPacketSize can carry at least (ceil(rate/pps) + 1) frames for async/drift margin.
        uint32_t pps = uacPacketsPerSecond(alt.interval, highSpeed);
        uint32_t maxFramesPerPkt = (targetSampleRate + pps - 1u) / pps + 1u;
        uint32_t requiredBytes = maxFramesPerPkt * alt.channels * alt.subslotBytes;
        if (alt.maxPacketSize < requiredBytes) {
            continue;
        }

        int score = 0;
        // Prefer 24-bit or 32-bit over 16-bit
        if (alt.bitResolution >= 24) {
            score += 100;
        } else {
            score += 50;
        }
        // Slightly prefer packed 24-bit or 32-bit cleanly
        if (alt.subslotBytes == 3 || alt.subslotBytes == 4) {
            score += 10;
        }
        // Channel preference
        if (preferStereo) {
            if (alt.channels == 2) {
                score += 40;
            } else if (alt.channels > 2) {
                score += 20;
            } else {
                score += 5;
            }
        } else {
            // Capture: prefer 2-ch (common guitar interfaces) or more; 1-ch is also fine
            if (alt.channels == 2) {
                score += 30;
            } else if (alt.channels == 1) {
                score += 20;
            } else {
                score += 25;
            }
        }

        if (score > bestScore) {
            bestScore = score;
            best = &alt;
        }
    }

    return best;
}

} // namespace guitarrackcraft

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

#ifndef GUITARRACKCRAFT_UAC_DESCRIPTOR_H
#define GUITARRACKCRAFT_UAC_DESCRIPTOR_H

#include "UacPcm.h"
#include <cstddef>
#include <cstdint>
#include <vector>

namespace guitarrackcraft {

enum class UacSyncType : uint8_t {
    None = 0,
    Async = 1,      // bmAttributes bits 3:2 == 0x04
    Adaptive = 2,   // bmAttributes bits 3:2 == 0x08
    Sync = 3,       // bmAttributes bits 3:2 == 0x0C
};

struct UacEndpointInfo {
    uint8_t interfaceNum = 0;
    uint8_t altSetting = 0;
    uint8_t endpointAddr = 0;       // bit 7: 1=IN, 0=OUT
    uint16_t maxPacketSize = 0;     // decoded including HS additional-transactions multiplier
    uint8_t interval = 1;           // raw bInterval (>= 1)
    UacSyncType syncType = UacSyncType::None;
    uint8_t channels = 0;           // FORMAT_TYPE (UAC1) or AS_GENERAL (UAC2)
    uint8_t subslotBytes = 0;       // 2, 3, or 4
    uint8_t bitResolution = 0;      // 16, 24, or 32
    UacSampleFormat format = UacSampleFormat::Unknown;
    uint8_t terminalLink = 0;
    uint8_t clockSourceId = 0;      // UAC2 resolved clock source ID
    uint8_t clockSelectorId = 0;    // UAC2 optional clock selector ID
    bool hasSamFreqControl = false; // UAC1 CS endpoint bmAttributes bit 0
    // UAC1 discrete or continuous sample rates
    std::vector<uint32_t> sampleRates;
    uint32_t minSampleRate = 0;
    uint32_t maxSampleRate = 0;
    // Optional explicit feedback endpoint (IN endpoint paired with OUT alt-setting)
    uint8_t feedbackEndpointAddr = 0;
    uint16_t feedbackMaxPacketSize = 0;
    uint8_t feedbackInterval = 1;

    bool isCapture() const { return (endpointAddr & 0x80u) != 0; }
    bool supportsSampleRate(uint32_t rate) const;
};

enum class UacFeatureUnitRole : uint8_t {
    Unknown = 0,
    Playback,       // USB streaming -> physical output (including post-mixer master output)
    Capture,        // Physical input -> USB streaming (including shared capture/monitor input)
    DirectMonitor,  // Physical input -> physical output only (hardware sidetone/passthrough)
};

struct UacFeatureUnit {
    uint8_t unitId = 0;
    uint8_t numChannels = 0;        // number of logical channels beyond master (ch 0)
    UacFeatureUnitRole role = UacFeatureUnitRole::Unknown;
};

struct UacDeviceConfig {
    int uacVersion = 0;             // 1 or 2
    uint8_t acInterfaceNum = 0;
    std::vector<UacFeatureUnit> featureUnits;
    std::vector<UacEndpointInfo> captureAlts;
    std::vector<UacEndpointInfo> playbackAlts;
};

/**
 * Compute USB packets per second for an isochronous endpoint.
 */
uint32_t uacPacketsPerSecond(uint8_t bInterval, bool highSpeed);

/**
 * Parse raw USB descriptors (Device Descriptor + Configuration Descriptors) for the
 * specified activeConfigurationValue (from GET_CONFIGURATION; pass 0 to use first config).
 * Returns true if a valid full-duplex (both capture and playback) PCM UAC device is found.
 */
bool parseUacDescriptors(const uint8_t* data,
                         size_t length,
                         uint8_t activeConfigValue,
                         UacDeviceConfig& outConfig);

/**
 * Select the best matching alt-setting for targetSampleRate and bus speed.
 * Rejects any alt whose wMaxPacketSize cannot fit (ceil(rate/pps) + 1) frames
 * or (for UAC1) does not advertise targetSampleRate.
 */
const UacEndpointInfo* selectBestAlt(const std::vector<UacEndpointInfo>& alts,
                                     uint32_t targetSampleRate,
                                     bool highSpeed,
                                     bool preferStereo);

} // namespace guitarrackcraft

#endif // GUITARRACKCRAFT_UAC_DESCRIPTOR_H

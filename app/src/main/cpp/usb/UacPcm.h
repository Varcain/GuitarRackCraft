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

#ifndef GUITARRACKCRAFT_UAC_PCM_H
#define GUITARRACKCRAFT_UAC_PCM_H

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>

namespace guitarrackcraft {

enum class UacSampleFormat : uint8_t {
    Unknown = 0,
    S16_LE,     // bSubslotSize=2, 16-bit signed little-endian
    S24_3LE,    // bSubslotSize=3, 24-bit packed signed little-endian
    S32_LE,     // bSubslotSize=4, 24-in-32 (MSB-aligned) or 32-bit signed little-endian
};

inline uint8_t uacFormatBytes(UacSampleFormat fmt) {
    switch (fmt) {
        case UacSampleFormat::S16_LE:  return 2;
        case UacSampleFormat::S24_3LE: return 3;
        case UacSampleFormat::S32_LE:  return 4;
        default:                       return 0;
    }
}

inline float decodeUacSample(const uint8_t* p, UacSampleFormat fmt) {
    switch (fmt) {
        case UacSampleFormat::S16_LE: {
            uint16_t u = static_cast<uint16_t>(p[0]) |
                         (static_cast<uint16_t>(p[1]) << 8);
            int16_t s = static_cast<int16_t>(u);
            return static_cast<float>(s) * (1.0f / 32768.0f);
        }
        case UacSampleFormat::S24_3LE: {
            uint32_t u = (static_cast<uint32_t>(p[0]) << 8) |
                         (static_cast<uint32_t>(p[1]) << 16) |
                         (static_cast<uint32_t>(p[2]) << 24);
            int32_t s = static_cast<int32_t>(u);
            return static_cast<float>(s) * (1.0f / 2147483648.0f);
        }
        case UacSampleFormat::S32_LE: {
            uint32_t u = static_cast<uint32_t>(p[0]) |
                         (static_cast<uint32_t>(p[1]) << 8) |
                         (static_cast<uint32_t>(p[2]) << 16) |
                         (static_cast<uint32_t>(p[3]) << 24);
            int32_t s = static_cast<int32_t>(u);
            return static_cast<float>(s) * (1.0f / 2147483648.0f);
        }
        default:
            return 0.0f;
    }
}

inline void encodeUacSample(float sample, UacSampleFormat fmt, uint8_t bitResolution, uint8_t* p) {
    float clamped = std::clamp(sample, -1.0f, 1.0f);
    switch (fmt) {
        case UacSampleFormat::S16_LE: {
            long v = std::lrint(static_cast<double>(clamped) * 32768.0);
            if (v > 32767) v = 32767;
            if (v < -32768) v = -32768;
            uint16_t u = static_cast<uint16_t>(static_cast<int16_t>(v));
            p[0] = static_cast<uint8_t>(u & 0xFFu);
            p[1] = static_cast<uint8_t>((u >> 8) & 0xFFu);
            break;
        }
        case UacSampleFormat::S24_3LE: {
            long long v = std::llrint(static_cast<double>(clamped) * 8388608.0);
            if (v > 8388607LL) v = 8388607LL;
            if (v < -8388608LL) v = -8388608LL;
            uint32_t u = static_cast<uint32_t>(static_cast<int32_t>(v));
            p[0] = static_cast<uint8_t>(u & 0xFFu);
            p[1] = static_cast<uint8_t>((u >> 8) & 0xFFu);
            p[2] = static_cast<uint8_t>((u >> 16) & 0xFFu);
            break;
        }
        case UacSampleFormat::S32_LE: {
            long long v = std::llrint(static_cast<double>(clamped) * 2147483648.0);
            if (v > 2147483647LL) v = 2147483647LL;
            if (v < -2147483648LL) v = -2147483648LL;
            uint32_t u = static_cast<uint32_t>(static_cast<int32_t>(v));
            if (bitResolution == 24) {
                u &= 0xFFFFFF00u;
            }
            p[0] = static_cast<uint8_t>(u & 0xFFu);
            p[1] = static_cast<uint8_t>((u >> 8) & 0xFFu);
            p[2] = static_cast<uint8_t>((u >> 16) & 0xFFu);
            p[3] = static_cast<uint8_t>((u >> 24) & 0xFFu);
            break;
        }
        default:
            break;
    }
}

/**
 * Decode an interleaved USB capture packet into mono float samples by extracting
 * a single channel (clamped to [0, channels - 1]).
 */
inline void decodeUacCapture(const uint8_t* src,
                             uint32_t numFrames,
                             uint8_t channels,
                             UacSampleFormat fmt,
                             int32_t inputChannel,
                             float* dstMono) {
    const uint8_t sampleBytes = uacFormatBytes(fmt);
    if (sampleBytes == 0 || channels == 0 || numFrames == 0) {
        return;
    }
    const int32_t ch = std::clamp(inputChannel, 0, static_cast<int32_t>(channels) - 1);
    const size_t frameStride = static_cast<size_t>(channels) * sampleBytes;
    const size_t chOffset = static_cast<size_t>(ch) * sampleBytes;

    for (uint32_t i = 0; i < numFrames; ++i) {
        dstMono[i] = decodeUacSample(src + static_cast<size_t>(i) * frameStride + chOffset, fmt);
    }
}

/**
 * Encode interleaved stereo floats (L, R, L, R, ...) into a USB playback packet.
 * - 1-channel device: downmixes (L + R) * 0.5f.
 * - 2+-channel device: writes L to ch 0, R to ch 1, zeros ch 2..N-1.
 */
inline void encodeUacPlayback(const float* srcStereoInterleaved,
                              uint32_t numFrames,
                              uint8_t channels,
                              UacSampleFormat fmt,
                              uint8_t bitResolution,
                              uint8_t* dst) {
    const uint8_t sampleBytes = uacFormatBytes(fmt);
    if (sampleBytes == 0 || channels == 0 || numFrames == 0) {
        return;
    }
    const size_t frameStride = static_cast<size_t>(channels) * sampleBytes;
    if (channels > 2) {
        std::memset(dst, 0, static_cast<size_t>(numFrames) * frameStride);
    }

    if (channels == 1) {
        for (uint32_t i = 0; i < numFrames; ++i) {
            float mono = (srcStereoInterleaved[i * 2] + srcStereoInterleaved[i * 2 + 1]) * 0.5f;
            encodeUacSample(mono, fmt, bitResolution, dst + static_cast<size_t>(i) * frameStride);
        }
    } else {
        for (uint32_t i = 0; i < numFrames; ++i) {
            uint8_t* framePtr = dst + static_cast<size_t>(i) * frameStride;
            encodeUacSample(srcStereoInterleaved[i * 2], fmt, bitResolution, framePtr);
            encodeUacSample(srcStereoInterleaved[i * 2 + 1], fmt, bitResolution, framePtr + sampleBytes);
        }
    }
}

} // namespace guitarrackcraft

#endif // GUITARRACKCRAFT_UAC_PCM_H

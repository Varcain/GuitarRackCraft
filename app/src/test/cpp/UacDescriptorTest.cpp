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
#include "UacPcm.h"

#include <cassert>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <vector>

using namespace guitarrackcraft;

namespace {

void pushU16(std::vector<uint8_t>& v, uint16_t x) {
    v.push_back(static_cast<uint8_t>(x & 0xFFu));
    v.push_back(static_cast<uint8_t>((x >> 8) & 0xFFu));
}

void pushU24(std::vector<uint8_t>& v, uint32_t x) {
    v.push_back(static_cast<uint8_t>(x & 0xFFu));
    v.push_back(static_cast<uint8_t>((x >> 8) & 0xFFu));
    v.push_back(static_cast<uint8_t>((x >> 16) & 0xFFu));
}

void appendDeviceDesc(std::vector<uint8_t>& out) {
    std::vector<uint8_t> d(18, 0);
    d[0] = 18;
    d[1] = 0x01; // DT_DEVICE
    out.insert(out.end(), d.begin(), d.end());
}

void appendConfigHeader(std::vector<uint8_t>& out, uint8_t configVal, const std::vector<uint8_t>& body) {
    uint16_t totalLen = static_cast<uint16_t>(9 + body.size());
    out.push_back(9);
    out.push_back(0x02); // DT_CONFIG
    pushU16(out, totalLen);
    out.push_back(3);    // bNumInterfaces
    out.push_back(configVal);
    out.push_back(0);
    out.push_back(0x80);
    out.push_back(50);
    out.insert(out.end(), body.begin(), body.end());
}

void appendIface(std::vector<uint8_t>& out, uint8_t num, uint8_t alt, uint8_t numEps,
                 uint8_t cls, uint8_t sub, uint8_t proto) {
    out.push_back(9);
    out.push_back(0x04); // DT_INTERFACE
    out.push_back(num);
    out.push_back(alt);
    out.push_back(numEps);
    out.push_back(cls);
    out.push_back(sub);
    out.push_back(proto);
    out.push_back(0);
}

void testUac1FullDuplex() {
    std::vector<uint8_t> body;
    // AC interface 0, UAC1 (proto=0x00)
    appendIface(body, 0, 0, 0, 0x01, 0x01, 0x00);
    // UAC1 Feature Unit (unitId=5, ctrlSize=1, master + 2 ch -> len = 7 + 3 = 10)
    body.insert(body.end(), {10, 0x24, 0x06, 5, 1, 1, 0x01, 0x02, 0x02, 0});

    // Playback AS interface 1, alt 0 (zero bandwidth)
    appendIface(body, 1, 0, 0, 0x01, 0x02, 0x00);
    // Playback AS interface 1, alt 1: 16-bit stereo 48kHz
    appendIface(body, 1, 1, 2, 0x01, 0x02, 0x00);
    body.insert(body.end(), {7, 0x24, 0x01, 1, 1, 0x01, 0x00}); // AS_GENERAL PCM
    // FORMAT_TYPE I: 2 ch, 2B subslot, 16-bit, 1 discrete rate (48000)
    body.insert(body.end(), {11, 0x24, 0x02, 1, 2, 2, 16, 1});
    pushU24(body, 48000);
    // 9-byte UAC1 OUT iso async endpoint (0x01), maxPkt=200, interval=1
    body.insert(body.end(), {9, 0x05, 0x01, 0x05, 200, 0, 1, 0, 0x81});
    // CS endpoint with sampling freq control
    body.insert(body.end(), {7, 0x25, 0x01, 0x01, 0, 0, 0});
    // 9-byte UAC1 explicit feedback IN endpoint (0x81), usage=0x10 (bmAttr=0x11)
    body.insert(body.end(), {9, 0x05, 0x81, 0x11, 3, 0, 1, 5, 0});

    // Playback AS interface 1, alt 2: 24-bit packed S24_3LE stereo, continuous 44100..48000
    appendIface(body, 1, 2, 1, 0x01, 0x02, 0x00);
    body.insert(body.end(), {7, 0x24, 0x01, 1, 1, 0x01, 0x00});
    body.insert(body.end(), {14, 0x24, 0x02, 1, 2, 3, 24, 0}); // continuous
    pushU24(body, 44100);
    pushU24(body, 48000);
    // 9-byte UAC1 OUT endpoint (0x01), maxPkt=300 (> 49*2*3=294)
    body.insert(body.end(), {9, 0x05, 0x01, 0x09, 0x2C, 0x01, 1, 0, 0});
    body.insert(body.end(), {7, 0x25, 0x01, 0x01, 0, 0, 0});

    // Capture AS interface 2, alt 1: 2-ch 24-bit packed, 48000 Hz
    appendIface(body, 2, 1, 1, 0x01, 0x02, 0x00);
    body.insert(body.end(), {7, 0x24, 0x01, 2, 1, 0x01, 0x00});
    body.insert(body.end(), {11, 0x24, 0x02, 1, 2, 3, 24, 1});
    pushU24(body, 48000);
    body.insert(body.end(), {9, 0x05, 0x82, 0x05, 0x2C, 0x01, 1, 0, 0});
    body.insert(body.end(), {7, 0x25, 0x01, 0x01, 0, 0, 0});

    std::vector<uint8_t> raw;
    appendDeviceDesc(raw);
    appendConfigHeader(raw, 1, body);

    UacDeviceConfig cfg;
    assert(parseUacDescriptors(raw.data(), raw.size(), 1, cfg));
    assert(cfg.uacVersion == 1);
    assert(cfg.acInterfaceNum == 0);
    assert(cfg.featureUnits.size() == 1);
    assert(cfg.featureUnits[0].unitId == 5);
    assert(cfg.featureUnits[0].numChannels == 2);
    assert(cfg.playbackAlts.size() == 2);
    assert(cfg.captureAlts.size() == 1);

    // Alt 1 has explicit feedback endpoint
    assert(cfg.playbackAlts[0].feedbackEndpointAddr == 0x81);
    assert(cfg.playbackAlts[0].hasSamFreqControl);
    assert(cfg.playbackAlts[0].format == UacSampleFormat::S16_LE);

    // selectBestAlt should prefer 24-bit alt 2 over 16-bit alt 1 at 48000 Hz
    const UacEndpointInfo* pb = selectBestAlt(cfg.playbackAlts, 48000, false, true);
    assert(pb != nullptr);
    assert(pb->altSetting == 2);
    assert(pb->format == UacSampleFormat::S24_3LE);
    assert(pb->supportsSampleRate(44100));
    assert(pb->supportsSampleRate(48000));
    assert(!pb->supportsSampleRate(96000));

    const UacEndpointInfo* cap = selectBestAlt(cfg.captureAlts, 48000, false, false);
    assert(cap != nullptr);
    assert(cap->endpointAddr == 0x82);
    assert(cap->channels == 2);
}

void testUac2MultiConfigAndClocks() {
    // Config 1: dummy non-audio config
    std::vector<uint8_t> cfg1Body;
    appendIface(cfg1Body, 0, 0, 0, 0xFF, 0x00, 0x00);

    // Config 2: real UAC 2.0 full-duplex device with Clock Selector + distinct clocks
    std::vector<uint8_t> cfg2Body;
    appendIface(cfg2Body, 0, 0, 0, 0x01, 0x01, 0x20); // AC iface 0, UAC2
    // Clock Source 41 (playback) and Clock Source 42 (capture)
    cfg2Body.insert(cfg2Body.end(), {8, 0x24, 0x0A, 41, 0x03, 0x07, 0, 0});
    cfg2Body.insert(cfg2Body.end(), {8, 0x24, 0x0A, 42, 0x03, 0x07, 0, 0});
    // Clock Selector 40 -> pin 0 = Clock Source 41
    cfg2Body.insert(cfg2Body.end(), {7, 0x24, 0x0B, 40, 1, 41, 0});
    // Input Terminal 1 (USB streaming OUT -> playback): len=17, bCSourceID at offset 7 = 40 (selector)
    {
        std::vector<uint8_t> it(17, 0);
        it[0] = 17; it[1] = 0x24; it[2] = 0x02; it[3] = 1; it[7] = 40;
        cfg2Body.insert(cfg2Body.end(), it.begin(), it.end());
    }
    // Output Terminal 2 (USB streaming IN -> capture): len=12, bCSourceID at offset 8 = 42
    {
        std::vector<uint8_t> ot(12, 0);
        ot[0] = 12; ot[1] = 0x24; ot[2] = 0x03; ot[3] = 2; ot[8] = 42;
        cfg2Body.insert(cfg2Body.end(), ot.begin(), ot.end());
    }
    // UAC2 Feature Unit 10: 2 ch -> 6 + 3*4 = 18 bytes
    {
        std::vector<uint8_t> fu(18, 0);
        fu[0] = 18; fu[1] = 0x24; fu[2] = 0x06; fu[3] = 10; fu[4] = 1;
        cfg2Body.insert(cfg2Body.end(), fu.begin(), fu.end());
    }

    // Playback AS iface 1, alt 1: 2 ch, 24-in-32 S32_LE, HS bInterval=1 (8000 pps), maxPkt=64 (fits 48kHz: (6+1)*2*4=56 <= 64, rejects 96kHz: (12+1)*8=104 > 64!)
    appendIface(cfg2Body, 1, 1, 2, 0x01, 0x02, 0x20);
    {
        std::vector<uint8_t> asg(16, 0);
        asg[0] = 16; asg[1] = 0x24; asg[2] = 0x01; asg[3] = 1; // terminalLink=1
        asg[5] = 1; // FORMAT_TYPE_I
        asg[6] = 1; // bmFormats bit 0 = PCM
        asg[10] = 2; // bNrChannels = 2
        cfg2Body.insert(cfg2Body.end(), asg.begin(), asg.end());
    }
    cfg2Body.insert(cfg2Body.end(), {6, 0x24, 0x02, 1, 4, 24}); // subslot=4, bitRes=24
    // OUT EP 0x01 async (0x05), maxPkt=64, bInterval=1
    cfg2Body.insert(cfg2Body.end(), {7, 0x05, 0x01, 0x05, 64, 0, 1});
    // Explicit Feedback IN EP 0x81 (usage=0x10 -> 0x11), maxPkt=4, bInterval=4
    cfg2Body.insert(cfg2Body.end(), {7, 0x05, 0x81, 0x11, 4, 0, 4});

    // Capture AS iface 2, alt 1: 4 ch, 24-in-32 S32_LE, HS bInterval=1, wMaxPacketSize with HS 2x multiplier (0x0880 -> 128 * 2 = 256B)
    appendIface(cfg2Body, 2, 1, 1, 0x01, 0x02, 0x20);
    {
        std::vector<uint8_t> asg(16, 0);
        asg[0] = 16; asg[1] = 0x24; asg[2] = 0x01; asg[3] = 2; // terminalLink=2
        asg[5] = 1;
        asg[6] = 1;
        asg[10] = 4; // 4 input channels
        cfg2Body.insert(cfg2Body.end(), asg.begin(), asg.end());
    }
    cfg2Body.insert(cfg2Body.end(), {6, 0x24, 0x02, 1, 4, 24});
    cfg2Body.insert(cfg2Body.end(), {7, 0x05, 0x82, 0x05, 0x80, 0x08, 1});

    std::vector<uint8_t> raw;
    appendDeviceDesc(raw);
    appendConfigHeader(raw, 1, cfg1Body);
    appendConfigHeader(raw, 2, cfg2Body);

    // Asking for config 1 should fail (non-audio); asking for config 2 should succeed.
    UacDeviceConfig cfg;
    assert(!parseUacDescriptors(raw.data(), raw.size(), 1, cfg));
    assert(parseUacDescriptors(raw.data(), raw.size(), 2, cfg));
    assert(cfg.uacVersion == 2);
    assert(cfg.featureUnits.size() == 1 && cfg.featureUnits[0].numChannels == 2);
    assert(cfg.playbackAlts.size() == 1);
    assert(cfg.captureAlts.size() == 1);

    // Clock resolution through selector 40 -> 41 for playback, direct 42 for capture.
    assert(cfg.playbackAlts[0].clockSelectorId == 40);
    assert(cfg.playbackAlts[0].clockSourceId == 41);
    assert(cfg.playbackAlts[0].feedbackEndpointAddr == 0x81);
    assert(cfg.captureAlts[0].clockSourceId == 42);
    assert(cfg.captureAlts[0].channels == 4);
    assert(cfg.captureAlts[0].maxPacketSize == 256); // HS 2x multiplier decoded

    // wMaxPacketSize check: 48 kHz passes (56 <= 64), 96 kHz rejected (104 > 64).
    assert(selectBestAlt(cfg.playbackAlts, 48000, true, true) != nullptr);
    assert(selectBestAlt(cfg.playbackAlts, 96000, true, true) == nullptr);
    assert(selectBestAlt(cfg.captureAlts, 48000, true, false) != nullptr);
}

void testMalformedAndHalfDuplex() {
    UacDeviceConfig cfg;
    assert(!parseUacDescriptors(nullptr, 0, 0, cfg));

    // bLength == 0 infinite-loop guard
    uint8_t badZero[] = {9, 0x02, 16, 0, 1, 1, 0, 0x80, 50, 0, 0x04, 0, 0};
    assert(!parseUacDescriptors(badZero, sizeof(badZero), 1, cfg));

    // bLength == 1 overrun guard
    uint8_t badOne[] = {9, 0x02, 12, 0, 1, 1, 0, 0x80, 50, 1, 0x04, 0};
    assert(!parseUacDescriptors(badOne, sizeof(badOne), 1, cfg));

    // Truncated descriptor claiming 200 bytes
    uint8_t trunc[] = {9, 0x02, 200, 0, 1, 1, 0, 0x80, 50, 200, 0x04, 0};
    assert(!parseUacDescriptors(trunc, sizeof(trunc), 1, cfg));

    // Playback-only (half-duplex) should be rejected
    std::vector<uint8_t> body;
    appendIface(body, 0, 0, 0, 0x01, 0x01, 0x00);
    appendIface(body, 1, 1, 1, 0x01, 0x02, 0x00);
    body.insert(body.end(), {7, 0x24, 0x01, 1, 1, 0x01, 0x00});
    body.insert(body.end(), {11, 0x24, 0x02, 1, 2, 2, 16, 1});
    pushU24(body, 48000);
    body.insert(body.end(), {9, 0x05, 0x01, 0x05, 200, 0, 1, 0, 0});
    std::vector<uint8_t> raw;
    appendDeviceDesc(raw);
    appendConfigHeader(raw, 1, body);
    assert(!parseUacDescriptors(raw.data(), raw.size(), 1, cfg));
}

void testPcmCodecs() {
    // 1. S16_LE round-trip (2 ch)
    {
        float stereo[4] = {0.5f, -0.5f, 1.2f, -1.2f}; // test clamping too
        uint8_t buf[8] = {};
        encodeUacPlayback(stereo, 2, 2, UacSampleFormat::S16_LE, 16, buf);
        float ch0[2] = {}, ch1[2] = {};
        decodeUacCapture(buf, 2, 2, UacSampleFormat::S16_LE, 0, ch0);
        decodeUacCapture(buf, 2, 2, UacSampleFormat::S16_LE, 1, ch1);
        assert(std::fabs(ch0[0] - 0.5f) < 1e-4f);
        assert(std::fabs(ch1[0] + 0.5f) < 1e-4f);
        assert(std::fabs(ch0[1] - 0.99997f) < 1e-4f);
        assert(std::fabs(ch1[1] + 1.0f) < 1e-4f);

        // Out-of-range channel clamps to channels - 1 (ch 1)
        float clamped[2] = {};
        decodeUacCapture(buf, 2, 2, UacSampleFormat::S16_LE, 99, clamped);
        assert(std::fabs(clamped[0] - ch1[0]) < 1e-6f);
    }

    // 2. S24_3LE round-trip (2 ch)
    {
        float stereo[4] = {0.25f, -0.75f, 0.0f, -1.0f};
        uint8_t buf[12] = {};
        encodeUacPlayback(stereo, 2, 2, UacSampleFormat::S24_3LE, 24, buf);
        float ch0[2] = {}, ch1[2] = {};
        decodeUacCapture(buf, 2, 2, UacSampleFormat::S24_3LE, 0, ch0);
        decodeUacCapture(buf, 2, 2, UacSampleFormat::S24_3LE, 1, ch1);
        assert(std::fabs(ch0[0] - 0.25f) < 1e-6f);
        assert(std::fabs(ch1[0] + 0.75f) < 1e-6f);
        assert(std::fabs(ch0[1]) < 1e-6f);
        assert(std::fabs(ch1[1] + 1.0f) < 1e-6f);
    }

    // 3. S32_LE (24-in-32 MSB-aligned with zero LSB) + 4-ch zeroing of ch 2..3
    {
        float stereo[2] = {0.5f, -0.25f};
        uint8_t buf[16];
        std::memset(buf, 0xAA, sizeof(buf));
        encodeUacPlayback(stereo, 1, 4, UacSampleFormat::S32_LE, 24, buf);
        assert(buf[0] == 0x00); // bottom 8 bits zeroed for 24-in-32
        assert(buf[4] == 0x00);
        // Channels 2 and 3 must be zeroed
        for (int i = 8; i < 16; ++i) assert(buf[i] == 0);
        float ch0 = 0, ch1 = 0;
        decodeUacCapture(buf, 1, 4, UacSampleFormat::S32_LE, 0, &ch0);
        decodeUacCapture(buf, 1, 4, UacSampleFormat::S32_LE, 1, &ch1);
        assert(std::fabs(ch0 - 0.5f) < 1e-6f);
        assert(std::fabs(ch1 + 0.25f) < 1e-6f);
    }

    // 4. 1-channel OUT mono downmix
    {
        float stereo[2] = {0.8f, 0.2f};
        uint8_t buf[2] = {};
        encodeUacPlayback(stereo, 1, 1, UacSampleFormat::S16_LE, 16, buf);
        float out = 0;
        decodeUacCapture(buf, 1, 1, UacSampleFormat::S16_LE, 0, &out);
        assert(std::fabs(out - 0.5f) < 1e-4f);
    }
}

} // namespace

int main() {
    testUac1FullDuplex();
    testUac2MultiConfigAndClocks();
    testMalformedAndHalfDuplex();
    testPcmCodecs();
    std::printf("All UAC descriptor & PCM tests passed!\n");
    return 0;
}

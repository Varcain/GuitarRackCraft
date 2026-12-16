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

/*
 * Host test, no Android needed:
 *   g++ -std=c++17 -O1 -g -fsanitize=address,undefined -I app/src/main/cpp/engine \
 *       app/src/test/cpp/PlaybackSessionTest.cpp app/src/main/cpp/engine/PlaybackSession.cpp \
 *       -pthread -o /tmp/playback_session_test && /tmp/playback_session_test
 * and the same with -fsanitize=thread for the concurrent track changes.
 */

#include "PlaybackSession.h"

#include <atomic>
#include <cassert>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <thread>
#include <vector>

using namespace guitarrackcraft;

namespace {

// At 1 kHz the declicking fades are 5 frames long.
constexpr float kRate = 1000.0f;
constexpr int kFade = 5;

bool near(float a, float b) { return std::fabs(a - b) < 1e-4f; }

/** Frame f holds f + 1 on the left and -(f + 1) on the right. */
std::unique_ptr<TrackAudio> makeTrack(size_t frames, uint32_t channels, float scale = 1.0f) {
    std::vector<float> interleaved(frames * channels);
    for (size_t f = 0; f < frames; ++f) {
        for (uint32_t c = 0; c < channels; ++c) {
            interleaved[f * channels + c] = (c == 1 ? -1.0f : 1.0f) * scale * static_cast<float>(f + 1);
        }
    }
    return TrackAudio::fromInterleaved(interleaved, channels, static_cast<uint32_t>(kRate), kRate);
}

/** A mono track of one value. */
std::unique_ptr<TrackAudio> makeConstant(size_t frames, float value) {
    return TrackAudio::fromInterleaved(std::vector<float>(frames, value), 1,
                                       static_cast<uint32_t>(kRate), kRate);
}

struct Out {
    std::vector<float> l, r, rack;
    PlaybackSession::Block block;
};

Out render(PlaybackSession& s, int frames) {
    Out o{std::vector<float>(frames, 99.0f), std::vector<float>(frames, 99.0f),
          std::vector<float>(frames, 99.0f), {}};
    o.block = s.render(o.l.data(), o.r.data(), o.rack.data(), frames);
    return o;
}

void testFromInterleaved() {
    auto mono = makeTrack(4, 1);
    assert(mono && mono->channels.size() == 1 && mono->frames() == 4);
    assert(mono->channels[0][3] == 4.0f);

    auto stereo = makeTrack(4, 2);
    assert(stereo && stereo->channels.size() == 2);
    assert(stereo->channels[0][3] == 4.0f && stereo->channels[1][3] == -4.0f);

    // The same signal on both sides is kept as mono
    std::vector<float> dual = {1, 1, 2, 2, 3, 3};
    auto collapsed = TrackAudio::fromInterleaved(dual, 2, 1000, 1000.0f);
    assert(collapsed && collapsed->channels.size() == 1 && collapsed->channels[0][2] == 3.0f);

    // Four channels mix to mono
    std::vector<float> quad = {1, 2, 3, 4, 4, 4, 4, 4};
    auto mixed = TrackAudio::fromInterleaved(quad, 4, 1000, 1000.0f);
    assert(mixed && mixed->channels.size() == 1 && near(mixed->channels[0][0], 2.5f));

    // Resampling keeps the duration
    auto resampled = TrackAudio::fromInterleaved(std::vector<float>(441, 0.5f), 1, 44100, 48000.0f);
    assert(resampled && resampled->frames() == 480 && near(resampled->channels[0][100], 0.5f));

    assert(!TrackAudio::fromInterleaved({}, 1, 1000, 1000.0f));
    assert(!TrackAudio::fromInterleaved({1.0f}, 0, 1000, 1000.0f));
}

void testSilentWithoutTracks() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.play();
    assert(!s.isPlaying());  // nothing to play
    Out o = render(s, 8);
    assert(!o.block.active);
}

void testPlayFadesInThenExact() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    assert(s.setTrack(0, makeTrack(100, 2), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0));
    s.play();
    Out o = render(s, 20);
    assert(o.block.active && o.block.direct && !o.block.rack && o.block.playing);
    assert(o.block.startFrame == 0);
    // Both the transport and the track fade in over the first frames
    assert(o.l[0] > 0.0f && o.l[0] < 1.0f);
    for (int i = kFade; i < 20; ++i) {
        assert(near(o.l[i], static_cast<float>(i + 1)));
        assert(near(o.r[i], -static_cast<float>(i + 1)));
        assert(o.rack[i] == 0.0f);
    }
    assert(s.positionFrames() == 20);
}

void testMonoFillsBothAndGainPan() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(0, makeConstant(100, 1.0f), nullptr, TrackTone::Dry, 0.5f, 0.0f, 0);
    s.play();
    Out o = render(s, 20);
    assert(near(o.l[19], 0.5f) && near(o.r[19], 0.5f));
    s.setPan(0, 1.0f);  // hard right: the left fades out
    o = render(s, 20);
    assert(near(o.l[19], 0.0f) && near(o.r[19], 0.5f));
}

void testTracksMixAtOffsets() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(0, makeConstant(10, 1.0f), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0);
    s.setTrack(3, makeConstant(10, 2.0f), nullptr, TrackTone::Dry, 1.0f, 0.0f, 20);
    assert(s.lengthFrames() == 30);
    s.play();
    Out o = render(s, 30);
    assert(near(o.l[8], 1.0f));      // first track only
    assert(near(o.l[15], 0.0f));     // gap
    assert(near(o.l[25], 2.0f));     // second track
    // A negative offset cuts the start off: the second track's last 5
    // frames play from the start, on top of the first track
    s.setOffset(3, -5);
    assert(s.lengthFrames() == 10);
    s.pause();
    render(s, 2 * kFade);
    s.seek(0);
    s.play();
    o = render(s, 10);
    assert(near(o.l[4], 3.0f) && near(o.l[7], 1.0f));
}

void testRackToneGoesToRackInput() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(0, makeConstant(100, 0.5f), nullptr, TrackTone::Rack, 1.0f, -1.0f, 0);
    s.play();
    Out o = render(s, 20);
    assert(o.block.rack && !o.block.direct);
    assert(near(o.rack[19], 0.5f));  // pan does not apply
    assert(near(o.l[19], 0.0f) && near(o.r[19], 0.0f));
}

void testRecordedTonePlaysTheOtherFile() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(0, makeConstant(100, 0.25f), makeConstant(100, 0.75f), TrackTone::Recorded, 1.0f, 0.0f, 0);
    s.play();
    Out o = render(s, 20);
    assert(near(o.l[19], 0.75f));
}

void testToneChangeFadesThrough() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(0, makeConstant(200, 0.25f), makeConstant(200, 0.75f), TrackTone::Dry, 1.0f, 0.0f, 0);
    s.play();
    render(s, 20);
    s.setTone(0, TrackTone::Recorded);
    Out o = render(s, 3 * kFade);
    // Down to silence on the old file, then up on the new one: never a jump
    float prev = 0.25f;
    bool sawSilence = false;
    for (float v : o.l) {
        assert(std::fabs(v - prev) <= 0.75f / kFade + 1e-4f);
        if (near(v, 0.0f)) sawSilence = true;
        prev = v;
    }
    assert(sawSilence && near(o.l.back(), 0.75f));
}

void testEndStopsWithoutLoop() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(0, makeTrack(30, 1), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0);
    s.play();
    Out o = render(s, 40);
    assert(near(o.l[29], 30.0f) && o.l[30] == 0.0f && o.l[39] == 0.0f);
    assert(!s.isPlaying() && s.positionFrames() == 30);
    // Play again starts over
    s.play();
    o = render(s, 10);
    assert(o.block.startFrame == 0);
}

void testLoopWrapsWithCrossfade() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(0, makeTrack(100, 1), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0);
    s.setLoop(true, 10, 30);
    s.seek(20);
    s.play();
    Out o = render(s, 40);
    assert(s.isPlaying());
    // 20..29, then back to 10 with a crossfade, then exact again
    assert(near(o.l[9], 30.0f));
    assert(o.l[10] > 11.0f && o.l[10] <= 31.0f && o.l[12] < o.l[10]);
    assert(near(o.l[10 + kFade], 11.0f + kFade));
    assert(s.positionFrames() == 20);
}

void testPauseFadesOut() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(0, makeConstant(100, 1.0f), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0);
    s.play();
    render(s, 20);
    s.pause();
    Out o = render(s, 20);
    assert(o.block.active && !o.block.playing);
    assert(o.l[0] < 1.0f && o.l[0] > 0.0f);
    assert(o.l[kFade] == 0.0f && o.l[19] == 0.0f);
    o = render(s, 5);
    assert(!o.block.active);
}

void testSeekWhilePaused() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(0, makeTrack(100, 1), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0);
    s.seek(50);
    assert(s.positionFrames() == 50);
    Out o = render(s, 4);
    assert(!o.block.active && s.positionFrames() == 50);
    s.play();
    o = render(s, 10);
    assert(o.block.startFrame == 50 && near(o.l[9], 60.0f));
}

void testRemoveFadesOut() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(0, makeConstant(1000, 1.0f), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0);
    s.setTrack(1, makeConstant(1000, 0.5f), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0);
    s.setLoop(true, 0, 900);  // keeps playing however fast this thread renders
    s.play();
    render(s, 20);
    // removeTrack waits for the fade: run it beside an "audio thread"
    std::atomic<bool> done{false};
    std::thread remover([&] { s.removeTrack(1); done = true; });
    std::vector<float> seen;
    while (!done) {
        Out o = render(s, 1);
        seen.push_back(o.l[0]);
    }
    remover.join();
    Out o = render(s, 10);
    assert(near(o.l[9], 1.0f));
    assert(!s.hasTrack(1));
    for (size_t i = 1; i < seen.size(); ++i) assert(std::fabs(seen[i] - seen[i - 1]) <= 0.5f / kFade + 1e-4f);
}

void testRemoveWaitsForLongCallbacks() {
    // Callbacks far apart (40 ms each, at 1 kHz): removing or replacing a
    // track waits for the audio thread to fade it out, however long that is
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(0, makeConstant(10000, 1.0f), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0);
    s.setTrack(1, makeConstant(10000, 0.5f), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0);
    s.play();
    render(s, 20);
    std::atomic<bool> done{false};
    std::vector<float> seen;
    std::thread audio([&] {
        for (int extra = 0; extra < 2;) {
            if (done) ++extra;
            Out o = render(s, 40);
            seen.insert(seen.end(), o.l.begin(), o.l.end());
            std::this_thread::sleep_for(std::chrono::milliseconds(40));
        }
    });
    std::this_thread::sleep_for(std::chrono::milliseconds(10));
    s.setTrack(1, makeConstant(10000, 0.25f), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0);
    s.removeTrack(1);
    done = true;
    audio.join();
    assert(near(seen.back(), 1.0f) && !s.hasTrack(1));
    for (size_t i = 1; i < seen.size(); ++i) assert(std::fabs(seen[i] - seen[i - 1]) <= 0.5f / kFade + 1e-4f);
}

void testStopIsSilentAtOnce() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(0, makeConstant(100, 1.0f), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0);
    s.play();
    render(s, 20);
    s.stop();
    assert(!s.isPlaying());
    // Nothing left of what played when the audio thread runs again
    Out o = render(s, 8);
    assert(!o.block.active && s.positionFrames() == 20);
    s.play();
    o = render(s, 10);
    assert(o.block.startFrame == 20 && o.l[0] < 1.0f && near(o.l[9], 1.0f));
}

void testRateChangeKeepsThePlaceInTime() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(0, makeTrack(100, 1), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0);
    s.seek(50);
    render(s, 4);
    s.setSampleRate(2 * kRate);
    assert(s.positionFrames() == 100);
    s.setSampleRate(2 * kRate);
    assert(s.positionFrames() == 100);
    // Tracks loaded at the old rate are refused
    assert(!s.setTrack(1, makeTrack(10, 1), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0));
    assert(!s.hasTrack(1));
}

void testRackLeaving() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(0, makeConstant(10000, 1.0f), nullptr, TrackTone::Rack, 1.0f, 0.0f, 0);
    s.setLoop(true, 0, 9000);  // keeps playing however fast the remover is
    s.play();
    Out o = render(s, 20);
    assert(o.block.rack && !o.block.rackLeaving);
    s.setTone(0, TrackTone::Dry);
    o = render(s, 2);
    assert(o.block.rackLeaving);
    // The block the fade out ends in still has some of it
    o = render(s, kFade);
    assert(o.block.rackLeaving);
    o = render(s, 10);
    assert(!o.block.rack && o.block.direct && !o.block.rackLeaving);

    // Moved while it stays in the rack (its clip dragged): not leaving
    s.setTone(0, TrackTone::Rack);
    render(s, 20);
    s.setOffset(0, 3);
    for (int i = 0; i < 2 * kFade; ++i) {
        o = render(s, 1);
        assert(!o.block.rackLeaving);
    }
    assert(o.block.rack);

    // Removed: leaving while it fades out
    std::atomic<bool> done{false};
    std::thread remover([&] { s.removeTrack(0); done = true; });
    bool sawLeaving = false;
    while (!done) sawLeaving |= render(s, 1).block.rackLeaving;
    remover.join();
    assert(sawLeaving && !render(s, 4).block.rack);
}

void testPeaks() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    s.setTrack(2, makeTrack(100, 2), nullptr, TrackTone::Dry, 1.0f, 0.0f, 0);
    std::vector<float> p = s.peaks(2, false, 4);
    assert(p.size() == 4 && near(p[0], 25.0f) && near(p[3], 100.0f));
    assert(s.peaks(2, true, 4).empty());
    assert(s.trackFrames(2, false) == 100);
}

void testConcurrentChanges() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    std::atomic<bool> stop{false};
    std::thread audio([&] {
        std::vector<float> l(64), r(64), rack(64);
        while (!stop) s.render(l.data(), r.data(), rack.data(), 64);
    });
    for (int n = 0; n < 300; ++n) {
        const int slot = n % PlaybackSession::kMaxTracks;
        s.setTrack(slot, makeTrack(64 + n, 1 + n % 2), n % 3 ? makeTrack(32, 1) : nullptr,
                   static_cast<TrackTone>(n % 3), 0.5f, 0.0f, n % 50);
        s.play();
        s.setTone((slot + 3) % PlaybackSession::kMaxTracks, static_cast<TrackTone>((n + 1) % 3));
        s.setOffset((slot + 5) % PlaybackSession::kMaxTracks, n % 7);
        if (n % 4 == 0) s.removeTrack((slot + 1) % PlaybackSession::kMaxTracks);
        if (n % 5 == 0) s.seek(n % 40);
        s.setLoop(n % 2, 5, 60);
        s.peaks(slot, false, 16);
    }
    stop = true;
    audio.join();
}

} // namespace

void testRenderMix() {
    PlaybackSession s;
    s.setSampleRate(kRate);
    // Stereo, from timeline frame 5
    s.setTrack(0, makeTrack(10, 2), nullptr, TrackTone::Dry, 1.0f, 0.0f, 5);
    // Recorded tone, gain 2 panned left, its first 3 frames cut off
    s.setTrack(1, makeConstant(10, 0.5f), makeConstant(10, 0.25f), TrackTone::Recorded, 2.0f, -0.5f, -3);
    // Through the rack, and muted: left out
    s.setTrack(2, makeConstant(20, 1.0f), nullptr, TrackTone::Rack, 1.0f, 0.0f, 0);
    s.setTrack(3, makeConstant(20, 7.0f), nullptr, TrackTone::Dry, 0.0f, 0.0f, 0);

    // Frames 2..13 of the timeline, with the transport stopped
    std::vector<float> mix(2 * 12, 99.0f);
    s.renderMix(2, mix.data(), 12);
    auto l = [&](int i) { return mix[2 * i]; };
    auto r = [&](int i) { return mix[2 * i + 1]; };
    assert(near(l(0), 0.5f) && near(r(0), 0.25f));     // the take alone: 0.25 x (2, 1)
    assert(near(l(3), 1.5f) && near(r(3), -0.75f));    // the stereo track's first frame on top
    assert(near(l(5), 3.0f) && near(r(5), -3.0f));     // the take has ended
    assert(near(l(11), 9.0f) && near(r(11), -9.0f));
    // Past the end: silence
    s.renderMix(40, mix.data(), 4);
    for (int i = 0; i < 8; ++i) assert(mix[i] == 0.0f);
    // What it renders is what plays, once the fade in is done
    s.removeTrack(1);
    s.play();
    Out o = render(s, 14);
    s.renderMix(0, mix.data(), 12);
    for (int i = kFade; i < 12; ++i) assert(near(o.l[i], l(i)) && near(o.r[i], r(i)));
}

int main() {
    testFromInterleaved();
    testSilentWithoutTracks();
    testPlayFadesInThenExact();
    testMonoFillsBothAndGainPan();
    testTracksMixAtOffsets();
    testRackToneGoesToRackInput();
    testRecordedTonePlaysTheOtherFile();
    testToneChangeFadesThrough();
    testEndStopsWithoutLoop();
    testLoopWrapsWithCrossfade();
    testPauseFadesOut();
    testSeekWhilePaused();
    testRemoveFadesOut();
    testRemoveWaitsForLongCallbacks();
    testStopIsSilentAtOnce();
    testRateChangeKeepsThePlaceInTime();
    testRackLeaving();
    testPeaks();
    testConcurrentChanges();
    testRenderMix();
    std::printf("All playback session tests passed!\n");
    return 0;
}

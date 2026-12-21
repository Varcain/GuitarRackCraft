// SPDX-License-Identifier: GPL-3.0-or-later
// g++ -std=c++17 -I app/src/main/cpp/engine app/src/test/cpp/MetronomeTransportTest.cpp app/src/main/cpp/engine/{Metronome,PlaybackSession}.cpp -pthread -o /tmp/metronome_transport && /tmp/metronome_transport

#include "Metronome.h"

#include <algorithm>
#include <cassert>
#include <vector>

using namespace guitarrackcraft;

namespace {

constexpr int rate = 44100;
constexpr int bpm = 137;
constexpr int beat = (rate * 60 + bpm - 1) / bpm;
constexpr int length = beat + 80;

std::vector<float> reference(int tempo) {
    Metronome manual;
    manual.set(tempo, 4, 2, 100);
    std::vector<float> left(length * 3), right(left.size());
    manual.mix(left.data(), right.data(), left.size(), rate);
    return left;
}

struct Fixture {
    PlaybackSession session;
    Metronome click;
    int64_t position = -1;
    bool standaloneClick = false;

    Fixture() {
        session.setSampleRate(rate);
        auto track = TrackAudio::fromInterleaved(std::vector<float>(length), 1, rate, rate);
        assert(session.setTrack(0, std::move(track), nullptr, TrackTone::Dry, 1, 0, 0));
    }

    std::vector<float> mix(int n, int64_t take = -1, bool awaiting = false) {
        std::vector<float> left(n), right(n), rack(n);
        auto block = session.render(left.data(), right.data(), rack.data(), n);
        auto result = click.mix(left.data(), right.data(), n, rate, block, take, awaiting);
        position = result.recordingPosition;
        standaloneClick = result.standaloneClick;
        assert(left == right);
        return left;
    }
};

void playback() {
    Fixture f;
    const auto ref = reference(bpm);
    f.click.set(bpm, 4, 2, 100);
    assert(f.mix(64)[1] != 0); // independent before Play
    f.session.seek(beat - 7);
    f.session.play();
    auto audio = f.mix(40);
    assert(std::equal(audio.begin(), audio.end(), ref.begin() + beat - 7));
    assert(f.click.beat() == 1);

    f.session.setLoop(true, beat - 5, beat + 32);
    audio = f.mix(147); // immediate wrap and several more within the block
    for (int i = 0; i < 147; ++i) assert(audio[i] == ref[beat - 5 + i % 37]);
    f.session.pause();
    assert(f.mix(17) == std::vector<float>(17)); // no click during pause fade
    assert(f.click.waiting() && f.click.beat() == -1);
    f.click.set(120, 4, 2, 100);
    assert(f.mix(256) == std::vector<float>(256));

    f.session.setLoop(false, 0, 0);
    f.session.seek(beat);
    f.session.play();
    assert(f.mix(10) == std::vector<float>(10));
    assert(f.click.beat() == 0 && !f.click.waiting());
    f.click.set(bpm, 4, 2, 100);
    audio = f.mix(128);
    assert(std::equal(audio.begin(), audio.begin() + 70, ref.begin() + beat + 10));
    assert(std::all_of(audio.begin() + 70, audio.end(), [](float v) { return v == 0; }));
    assert(f.click.waiting());
    f.session.play();
    assert(f.mix(64)[1] != 0);
    f.click.stop();
    assert(f.mix(64, 0) == std::vector<float>(64));
    assert(!f.click.waiting());
}

void recording() {
    Fixture f;
    const auto ref = reference(bpm);
    f.click.set(bpm, 4, 2, 100, true);
    assert(f.click.waiting() && f.mix(64) == std::vector<float>(64));
    f.session.expectPlay(true);
    assert(f.mix(128, 0) == std::vector<float>(128));
    assert(f.position == -1);
    f.session.seek(beat - 20);
    f.session.play();
    auto audio = f.mix(200, 128); // playback ends halfway through
    assert(std::equal(audio.begin(), audio.end(), ref.begin() + beat - 20));
    assert(f.position == beat + 180);
    audio = f.mix(64, 328);
    assert(std::equal(audio.begin(), audio.end(), ref.begin() + beat + 180));
    assert(f.mix(64) == std::vector<float>(64) && f.click.waiting());

    // A standalone recording starts at zero and retains fractional beats.
    for (int i = 0; i < 3 * beat; i += 193) {
        audio = f.mix(193, i);
        assert(std::equal(audio.begin(), audio.end(), ref.begin() + i));
    }
    assert(f.mix(64) == std::vector<float>(64) && f.click.waiting());
    f.click.stop();
    f.session.seek(beat);
    f.session.play();
    assert(f.mix(100, 0) == std::vector<float>(100));
    assert(f.position == beat + 100);
    f.click.set(bpm, 4, 2, 100, true);
    audio = f.mix(64, 100);
    assert(std::equal(audio.begin(), audio.end(), ref.begin() + beat + 100));
}

void restart() {
    Fixture f;
    f.click.set(bpm, 4, 2, 100);
    f.mix(64);
    f.click.stop();
    assert(!f.click.followsTransport()); // standalone survives a restart
    f.click.set(bpm, 4, 2, 100);
    f.session.play();
    f.mix(64);
    assert(!f.click.waiting() && f.click.followsTransport());
    f.session.stop();
    f.click.stop();
    assert(f.click.followsTransport());
    f.click.set(bpm, 4, 2, 100, f.click.followsTransport());
    assert(f.click.followsTransport() && f.mix(64) == std::vector<float>(64));
    assert(f.click.waiting());
    f.click.stop();
    f.click.set(bpm, 4, 2, 100);
    assert(!f.click.followsTransport());
    f.mix(64, 0);
    f.click.stop();
    assert(f.click.followsTransport());
}

void firstTake() {
    Fixture f;
    f.mix(64, 0);
    assert(!f.standaloneClick);
    f.click.set(bpm, 4, 2, 0, true);
    f.mix(64, 0);
    assert(!f.standaloneClick);
    f.click.set(bpm, 4, 2, 100);
    assert(f.mix(64, 0)[1] != 0 && f.standaloneClick);
    f.session.expectPlay(true);
    f.session.play();
    f.session.pause(); // cancelled before any backing frame
    assert(f.mix(64, 0)[1] != 0 && f.position == 64 && f.standaloneClick);
    f.session.setOffset(0, -length);
    assert(f.session.lengthFrames() == 0);
    f.session.expectPlay(true);
    assert(f.mix(64, 0) == std::vector<float>(64));
    assert(f.position == -1 && !f.standaloneClick);
    f.session.play(); // no playable frames
    auto audio = f.mix(64, 64);
    assert(f.position == 128 && f.standaloneClick);
    assert(std::equal(audio.begin(), audio.end(), reference(bpm).begin() + 64));
}

} // namespace

int main() {
    playback();
    recording();
    restart();
    firstTake();
}

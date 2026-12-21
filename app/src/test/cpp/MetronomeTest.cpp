// SPDX-License-Identifier: GPL-3.0-or-later
// Host test from the project root:
// g++ -std=c++17 -I app/src/main/cpp/engine app/src/test/cpp/MetronomeTest.cpp app/src/main/cpp/engine/Metronome.cpp -o /tmp/metronome_test && /tmp/metronome_test

#include "Metronome.h"

#include <algorithm>
#include <cassert>
#include <cmath>
#include <vector>

using guitarrackcraft::Metronome;

namespace {

// Fractional frames per beat and uneven callback boundaries must not drift.
void checkTiming(int rate, int bpm) {
    Metronome click;
    click.set(bpm, 5, 1, 50);
    constexpr int block = 193;
    float l[block]{}, r[block]{};
    int total = 0;
    for (int n = 0; n < 60; ++n) {
        const int boundary = (n * 60 * rate + bpm - 1) / bpm;
        while (total < boundary) {
            const int count = std::min(block, boundary - total);
            click.mix(l, r, count, rate);
            total += count;
        }
        assert(click.beat() == (n == 0 ? -1 : (n - 1) % 5));
        click.mix(l, r, 1, rate);
        ++total;
        assert(click.beat() == n % 5);
    }
}

void checkSound() {
    Metronome click;
    constexpr int frames = 24000; // one beat at 120 BPM
    auto render = [&] {
        std::vector<float> l(frames, 0.125f), r(frames, -0.25f);
        click.mix(l.data(), r.data(), frames, 48000);
        float peak = 0;
        for (int i = 0; i < frames; ++i) {
            const float added = l[i] - 0.125f;
            assert(std::fabs(added - (r[i] + 0.25f)) < 1e-6f);
            if (i >= 1200) assert(added == 0);
            peak = std::max(peak, std::fabs(added));
        }
        return peak;
    };
    assert(render() == 0);
    click.set(120, 3, 0b010, 100);
    const float regular = render();
    assert(regular > 0.15f);
    assert(render() > regular * 1.4f);
    click.set(120, 3, 0b010, 50);
    assert(std::fabs(render() - regular / 2) < 1e-6f);
    assert(click.beat() == 2);
    click.set(120, 3, 0b010, 0);
    assert(render() == 0 && click.beat() == 0);
    click.set(0, 3, 1, 100);
    assert(render() == 0 && click.beat() == -1);
}

void checkLiveChanges() {
    Metronome click;
    float l[12000]{}, r[12000]{};
    click.set(120, 4, 1, 50);
    click.mix(l, r, 12000, 48000); // half a beat
    click.set(240, 4, 1, 50);
    click.mix(l, r, 6000, 48000);
    assert(click.beat() == 0);
    click.mix(l, r, 5, 48000);
    assert(click.beat() == 1);
    click.set(0, 4, 1, 50);
    click.set(120, 4, 1, 50);
    click.mix(l, r, 5, 48000);
    assert(click.beat() == 0);
}

} // namespace

int main() {
    checkTiming(44100, 137);
    checkTiming(48000, 96);
    checkTiming(96000, 211);
    checkSound();
    checkLiveChanges();
}

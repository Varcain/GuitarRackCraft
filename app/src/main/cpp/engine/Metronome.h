// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <atomic>
#include <cstdint>

namespace guitarrackcraft {

class Metronome {
public:
    // Control thread. A tempo of zero stops the click.
    void set(int bpm, int beats, int accents, int volume);
    void stop() { set(0, 4, 0, 0); }
    int beat() const {
        return settings_.load(std::memory_order_relaxed).bpm
            ? beat_.load(std::memory_order_relaxed) : -1;
    }

    // Audio thread. Add the same click to both monitor channels.
    void mix(float* left, float* right, int frames, float sampleRate);

private:
    struct Settings {
        uint32_t start;
        uint8_t bpm, beats, accents, volume;
    };
    static_assert(std::atomic<Settings>::is_always_lock_free);
    std::atomic<Settings> settings_{Settings{}};
    std::atomic<int> beat_{-1};

    // Owned by the audio callback.
    uint32_t lastStart_ = 0;
    int current_ = -1;
    double phase_ = 0;
    int clickFrame_ = 0;
    bool accented_ = false;
};

} // namespace guitarrackcraft

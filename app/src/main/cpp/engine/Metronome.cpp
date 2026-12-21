// SPDX-License-Identifier: GPL-3.0-or-later
#include "Metronome.h"

#include <algorithm>
#include <cmath>

namespace guitarrackcraft {

void Metronome::set(int bpm, int beats, int accents, int volume) {
    auto next = settings_.load(std::memory_order_relaxed);
    // Detect a stop and restart even when both occurred between callbacks.
    if (bpm > 0 && !next.bpm) ++next.start;
    next.bpm = bpm > 0 ? std::clamp(bpm, 30, 240) : 0;
    next.beats = std::clamp(beats, 2, 6);
    next.accents = accents;
    next.volume = std::clamp(volume, 0, 100);
    settings_.store(next, std::memory_order_relaxed);
    if (!next.bpm) beat_.store(-1, std::memory_order_relaxed);
}

void Metronome::mix(float* left, float* right, int frames, float sampleRate) {
    const auto s = settings_.load(std::memory_order_relaxed);
    if (!s.bpm || sampleRate <= 0) return;

    // Accumulate BPM units per frame, retaining the fractional beat across
    // callback boundaries and tempo changes, even for non-integral periods.
    const double period = 60.0 * sampleRate;
    if (s.start != lastStart_ || current_ >= s.beats) {
        lastStart_ = s.start;
        current_ = -1;
        phase_ = period;
    }
    const int duration = static_cast<int>(sampleRate * 0.025f);
    for (int i = 0; i < frames; ++i) {
        if (phase_ >= period) {
            phase_ -= period;
            current_ = (current_ + 1) % s.beats;
            beat_.store(current_, std::memory_order_relaxed);
            accented_ = (s.accents & (1 << current_)) != 0;
            clickFrame_ = 0;
        }
        phase_ += s.bpm;
        if (clickFrame_ < duration) {
            const float t = clickFrame_ / sampleRate;
            const float fade = 1.f - static_cast<float>(clickFrame_++) / duration;
            const float gain = s.volume * (accented_ ? 0.003f : 0.002f);
            const float tone = std::sin(6.2831853f * (accented_ ? 1500.f : 1000.f) * t);
            const float click = gain * tone * fade * fade * fade;
            left[i] += click;
            right[i] += click;
        }
    }
}

} // namespace guitarrackcraft

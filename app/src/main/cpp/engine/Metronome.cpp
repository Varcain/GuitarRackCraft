// SPDX-License-Identifier: GPL-3.0-or-later
#include "Metronome.h"

#include <algorithm>
#include <cmath>

namespace guitarrackcraft {

void Metronome::set(int bpm, int beats, int accents, int volume, bool waiting) {
    auto next = settings_.load(std::memory_order_relaxed);
    // Detect a stop and restart even when both occurred between callbacks.
    if (bpm > 0 && !next.bpm) next.start = ((next.start + 2u) & ~1u) | unsigned(waiting);
    next.bpm = bpm > 0 ? std::clamp(bpm, 30, 240) : 0;
    next.beats = std::clamp(beats, 2, 6);
    next.accents = accents;
    next.volume = std::clamp(volume, 0, 100);
    settings_.store(next, std::memory_order_relaxed);
}

int Metronome::beat() const {
    const auto s = settings_.load(std::memory_order_relaxed);
    const auto status = status_.load(std::memory_order_relaxed);
    return s.bpm && status.start == s.start ? status.beat : -1;
}

bool Metronome::waiting() const {
    const auto s = settings_.load(std::memory_order_relaxed);
    const auto status = status_.load(std::memory_order_relaxed);
    return s.bpm && (status.start == s.start ? status.beat < 0 : (s.start & 1u));
}

bool Metronome::followsTransport() const {
    const auto s = settings_.load(std::memory_order_relaxed);
    const auto status = status_.load(std::memory_order_relaxed);
    return status.start == s.start ? status.followsTransport : (s.start & 1u);
}

Metronome::MixResult Metronome::mix(float* left, float* right, int frames, float sampleRate,
                                   const PlaybackSession::Block& playback, int64_t takeFrame, bool settling) {
    // Keep the take aligned even if the click is enabled after playback
    // ended. Continue from the last rendered position after seeks or loops.
    const int played = playback.playingFrames;
    if (takeFrame == 0) takeOffset_ = 0;
    if (takeFrame >= 0 && played > 0) {
        takeOffset_ = playback.endFrame - played - takeFrame;
    }

    const bool awaitingPlayback = settling || (takeFrame >= 0 && playback.playPending);
    if (awaitingPlayback && !played) takeFrame = -1;
    const int64_t takeEnd = takeFrame >= 0 ? takeFrame + takeOffset_ + frames : -1;
    const auto s = settings_.load(std::memory_order_relaxed);
    if (!s.bpm || sampleRate <= 0) return {takeEnd, false};
    if (lastStart_ != s.start) {
        lastStart_ = s.start;
        followTransport_ = s.start & 1u;
        current_ = -1;
    }
    if (played || takeFrame >= 0 || awaitingPlayback) followTransport_ = true;
    if (!followTransport_) {
        render(left, right, frames, sampleRate, s, -1);
    } else {
        int64_t pos = playback.startFrame;
        for (int i = 0; i < played;) {
            int count = played - i;
            if (playback.loopEnd) {
                count = std::min<int64_t>(count, playback.loopEnd - pos);
            }
            render(left + i, right + i, count, sampleRate, s, pos);
            i += count;
            pos = playback.loopStart;
        }
        if (takeFrame >= 0 && frames > played) {
            render(left + played, right + played, frames - played, sampleRate, s,
                   takeFrame + takeOffset_ + played);
        } else if (takeFrame < 0 && !playback.playing) {
            current_ = -1;
        }
    }
    status_.store({s.start, static_cast<int16_t>(current_), followTransport_, 0},
                  std::memory_order_relaxed);
    return {takeEnd, takeFrame >= 0 && !played && s.volume > 0};
}

void Metronome::render(float* left, float* right, int frames, float sampleRate,
                       const Settings& s, int64_t timelineFrame) {
    const double period = 60.0 * sampleRate;
    if (timelineFrame >= 0) {
        // Reconstruct the exact beat and click envelope on the timeline.
        // Beat n starts at ceil(n * period / bpm), even after a jump.
        const double units = static_cast<double>(timelineFrame) * s.bpm;
        current_ = static_cast<int64_t>(units / period) % s.beats;
        phase_ = std::fmod(units, period);
        clickFrame_ = static_cast<int>(phase_ / s.bpm);
        accented_ = (s.accents & (1 << current_)) != 0;
    } else if (current_ < 0 || current_ >= s.beats) {
        // Free running preserves fractional phase across tempo edits.
        current_ = -1;
        phase_ = period;
    }
    const int duration = static_cast<int>(sampleRate * 0.025f);
    for (int i = 0; i < frames; ++i) {
        if (phase_ >= period) {
            phase_ -= period;
            current_ = (current_ + 1) % s.beats;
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

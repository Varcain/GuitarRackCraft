// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "PlaybackSession.h"

namespace guitarrackcraft {

class Metronome {
public:
    // Control thread. Zero disables. Waiting applies only on a fresh enable.
    void set(int bpm, int beats, int accents, int volume, bool waiting = false);
    void stop() { set(0, 4, 0, 0); }
    int beat() const;
    bool waiting() const;
    // Retains the last enabled mode through engine shutdown.
    bool followsTransport() const;

    struct MixResult {
        int64_t recordingPosition;
        bool standaloneClick;
    };

    // Audio thread, after recording taps. Pass the count of frames already
    // fed to this take, or -1 when this block is not being recorded.
    // Returns the recording's timeline position after this block, or -1
    // while no take clock is running. Advances even if the click is off.
    MixResult mix(float* left, float* right, int frames, float sampleRate,
                  const PlaybackSession::Block& playback = {}, int64_t takeFrame = -1,
                  bool settling = false);

private:
    struct Settings {
        uint32_t start; // generation, low bit set for a waiting start
        uint8_t bpm, beats, accents, volume;
    };
    struct Status {
        uint32_t start;
        int16_t beat;
        bool followsTransport;
        uint8_t reserved;
    };
    static_assert(std::atomic<Settings>::is_always_lock_free);
    static_assert(std::atomic<Status>::is_always_lock_free);
    std::atomic<Settings> settings_{Settings{}};
    std::atomic<Status> status_{Status{0, -1, false, 0}};

    // Owned by the audio callback.
    void render(float* left, float* right, int frames, float sampleRate,
                const Settings& s, int64_t timelineFrame);
    int64_t takeOffset_ = 0;
    uint32_t lastStart_ = 0;
    bool followTransport_ = false;
    int current_ = -1;
    double phase_ = 0;
    int clickFrame_ = 0;
    bool accented_ = false;
};

} // namespace guitarrackcraft

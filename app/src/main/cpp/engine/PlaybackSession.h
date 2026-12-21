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

#ifndef GUITARRACKCRAFT_PLAYBACK_SESSION_H
#define GUITARRACKCRAFT_PLAYBACK_SESSION_H

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <vector>

namespace guitarrackcraft {

/** The decoded audio of one file at the engine's sample rate. */
struct TrackAudio {
    /** One channel (mono) or two (stereo), all the same length. */
    std::vector<std::vector<float>> channels;
    float sampleRate = 0.0f;

    size_t frames() const { return channels.empty() ? 0 : channels[0].size(); }

    /**
     * Builds a track from interleaved samples, resampled from srcRate to
     * dstRate. Mono is kept; stereo too, unless both channels are the same;
     * more channels are mixed to mono. Returns nullptr when there is nothing
     * to play.
     */
    static std::unique_ptr<TrackAudio> fromInterleaved(const std::vector<float>& samples,
                                                       uint32_t numChannels,
                                                       uint32_t srcRate,
                                                       float dstRate);
};

/**
 * How a track sounds: its file as is (Dry: the DI, or the backing track),
 * the processed file of a take (Recorded), or its DI through the rack (Rack).
 */
enum class TrackTone : int32_t { Dry = 0, Recorded = 1, Rack = 2 };

/**
 * The tracks loaded for playback and their shared transport.
 *
 * Each track sits on the session's timeline at an offset (negative offsets
 * cut off its start). A track renders into the direct mix, which is added to
 * the rack's output, or, with the Rack tone, into the rack's input.
 *
 * The control methods may be called from any non-realtime thread. render()
 * is called from the audio thread only: it never blocks or allocates.
 * Starting, stopping, seeking and looping are declicked with short fades, as
 * are changes to a track (tone, offset, mute) and adding or removing one.
 */
class PlaybackSession {
public:
    static constexpr int kMaxTracks = 8;
    /** Length of the declicking fades. */
    static constexpr float kFadeSeconds = 0.005f;

    /** What render() wrote. */
    struct Block {
        bool active = false;       // false: nothing written, the session is silent
        bool direct = false;       // a track wrote to the direct mix
        bool rack = false;         // a track wrote to the rack input
        bool playPending = false;  // recording opened before its Play command
        bool playing = false;      // the transport is running
        bool rackLeaving = false;  // a track still fades out of the rack input (tone change, removal)
        int64_t startFrame = -1;   // timeline frame of the block's first frame
        int32_t playingFrames = 0; // excludes pause fades and silence after the end
        int64_t endFrame = 0;      // position after the last rendered frame
        int64_t loopStart = 0;
        int64_t loopEnd = 0;       // exclusive, zero when not looping
    };

    PlaybackSession() = default;
    ~PlaybackSession();
    PlaybackSession(const PlaybackSession&) = delete;
    PlaybackSession& operator=(const PlaybackSession&) = delete;

    /**
     * The rate tracks are loaded at, and fades are timed by. At another
     * rate, the position and the loop keep their place in time; tracks
     * have to be loaded again.
     */
    void setSampleRate(float rate);
    float sampleRate() const { return sampleRate_.load(); }

    /**
     * Puts a track in a slot (0 to kMaxTracks - 1), replacing any there.
     * recorded may be null. Returns false for a bad slot, no source, or
     * audio not at the session's rate.
     */
    bool setTrack(int slot, std::unique_ptr<TrackAudio> source, std::unique_ptr<TrackAudio> recorded,
                  TrackTone tone, float gain, float pan, int64_t offsetFrames);
    /** Fades the track out, then frees it once render() is done with it. */
    void removeTrack(int slot);
    void setTone(int slot, TrackTone tone);
    /** Linear gain, 0 for muted. */
    void setGain(int slot, float gain);
    /** -1 (left) to 1 (right); ignored with the Rack tone. */
    void setPan(int slot, float pan);
    void setOffset(int slot, int64_t offsetFrames);

    bool hasTrack(int slot) const;
    size_t trackFrames(int slot, bool recorded) const;
    /** Peak level of each of `buckets` equal parts of a track's file. */
    std::vector<float> peaks(int slot, bool recorded, int buckets) const;

    /**
     * Control thread: mixes numFrames of the timeline from startFrame into
     * interleavedLR, as render() plays the tracks once steady: at their
     * tone, gain, pan and offset. Tracks going through the rack are left
     * out; they only sound live.
     */
    void renderMix(int64_t startFrame, float* interleavedLR, int32_t numFrames) const;

    /** A take opens the recorder before requesting Play. Play or Pause
     * resolves the pending request even if no audio can be rendered. */
    void expectPlay(bool pending) { playPending_.store(pending); }

    /** Starts the transport; from the start when it had played to the end. */
    void play();
    void pause();
    /**
     * The audio thread stopped (the engine did): the transport stops, and
     * starts silent again, with nothing left to fade out.
     */
    void stop();
    void seek(int64_t frame);
    /** While enabled, reaching end jumps back to start. */
    void setLoop(bool enabled, int64_t startFrame, int64_t endFrame);

    bool isPlaying() const { return playing_.load(); }
    /** The position, counting a seek the audio thread has yet to make. */
    int64_t positionFrames() const;
    /** Where the last track ends. */
    int64_t lengthFrames() const { return length_.load(); }

    /**
     * Audio thread: renders numFrames into the three buffers, which it
     * clears first. Returns active = false, writing nothing, when silent.
     */
    Block render(float* directL, float* directR, float* rackMono, int32_t numFrames);

private:
    struct Slot {
        std::atomic<TrackAudio*> source{nullptr};
        std::atomic<TrackAudio*> recorded{nullptr};
        std::atomic<bool> enabled{false};
        std::atomic<int32_t> tone{0};
        std::atomic<float> gain{0.0f};
        std::atomic<float> pan{0.0f};
        std::atomic<int64_t> offset{0};
        std::atomic<int64_t> frames{0};      // the longer of its files, for the length
        std::atomic<bool> sounding{false};   // published by render(): may be heard

        // Audio-thread state: what is playing now. Changes to tone or offset
        // wait for the gains to fade to zero.
        bool live = false;
        int32_t rtTone = 0;
        int64_t rtOffset = 0;
        float gainL = 0.0f;
        float gainR = 0.0f;
    };

    Block renderBlock(float* directL, float* directR, float* rackMono, int32_t numFrames);
    bool waitForRender() const;
    void waitForFadeOut(const Slot& s) const;
    void retireLocked(int slot);
    void updateLength();
    static bool validSlot(int slot) { return slot >= 0 && slot < kMaxTracks; }

    Slot slots_[kMaxTracks];
    mutable std::mutex mutex_;              // serialises loading and freeing tracks; never taken by render()
    std::mutex lengthMutex_;                // serialises length updates
    std::atomic<uint32_t> renderEpoch_{0};  // odd while render() runs (see waitForRender)
    std::atomic<float> sampleRate_{48000.0f};
    std::atomic<int64_t> length_{0};
    std::atomic<bool> playPending_{false};
    std::atomic<bool> playing_{false};
    std::atomic<bool> loopEnabled_{false};
    std::atomic<int64_t> loopStart_{0};
    std::atomic<int64_t> loopEnd_{0};
    std::atomic<int64_t> seekRequest_{-1};  // frame to seek to, -1 for none
    std::atomic<int64_t> position_{0};      // published by render()
    std::atomic<int32_t> blockFrames_{0};   // frames of the last render(), for its period
    std::atomic<bool> stopRequest_{false};  // see stop()

    // Audio-thread transport state
    int64_t pos_ = 0;
    int32_t level_ = 0;       // start/stop fade: frames into it, up to the fade length
    int64_t fadeFrom_ = 0;    // where a seek or loop left off, faded out over fadeLeft_ frames
    int32_t fadeLeft_ = 0;
};

} // namespace guitarrackcraft

#endif // GUITARRACKCRAFT_PLAYBACK_SESSION_H

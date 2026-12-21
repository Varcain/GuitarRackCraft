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

#include "PlaybackSession.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <thread>

namespace guitarrackcraft {

std::unique_ptr<TrackAudio> TrackAudio::fromInterleaved(const std::vector<float>& samples,
                                                        uint32_t numChannels,
                                                        uint32_t srcRate,
                                                        float dstRate) {
    if (numChannels == 0 || srcRate == 0 || dstRate <= 0.0f) return nullptr;
    const size_t srcFrames = samples.size() / numChannels;
    if (srcFrames == 0) return nullptr;

    const float* src = samples.data();
    size_t stride = numChannels;
    std::vector<float> mono;
    if (numChannels > 2) {
        mono.resize(srcFrames);
        for (size_t f = 0; f < srcFrames; ++f) {
            float sum = 0.0f;
            for (uint32_t c = 0; c < numChannels; ++c) sum += src[f * numChannels + c];
            mono[f] = sum / static_cast<float>(numChannels);
        }
        src = mono.data();
        stride = 1;
    }
    size_t outChannels = stride == 2 ? 2 : 1;
    if (outChannels == 2) {
        // A stereo file with the same signal on both sides (the processed
        // recordings, mostly) plays and stores as mono.
        bool same = true;
        for (size_t f = 0; f < srcFrames && same; ++f) same = src[f * 2] == src[f * 2 + 1];
        if (same) outChannels = 1;
    }

    const bool sameRate = static_cast<float>(srcRate) == dstRate;
    const double ratio = static_cast<double>(dstRate) / static_cast<double>(srcRate);
    const size_t outFrames = sameRate
        ? srcFrames
        : static_cast<size_t>(std::llround(static_cast<double>(srcFrames) * ratio));
    if (outFrames == 0) return nullptr;

    auto track = std::make_unique<TrackAudio>();
    track->sampleRate = dstRate;
    track->channels.resize(outChannels);
    for (size_t c = 0; c < outChannels; ++c) {
        const float* in = src + c;
        std::vector<float>& out = track->channels[c];
        out.resize(outFrames);
        if (sameRate) {
            for (size_t i = 0; i < outFrames; ++i) out[i] = in[i * stride];
            continue;
        }
        // Linear interpolation
        for (size_t i = 0; i < outFrames; ++i) {
            const double srcIdx = static_cast<double>(i) / ratio;
            const size_t j = static_cast<size_t>(srcIdx);
            if (j + 1 >= srcFrames) {
                out[i] = in[(srcFrames - 1) * stride];
            } else {
                const float frac = static_cast<float>(srcIdx - static_cast<double>(j));
                out[i] = in[j * stride] * (1.0f - frac) + in[(j + 1) * stride] * frac;
            }
        }
    }
    return track;
}

PlaybackSession::~PlaybackSession() {
    // The owner stops the audio thread first.
    for (Slot& s : slots_) {
        delete s.source.load();
        delete s.recorded.load();
    }
}

// render() makes renderEpoch_ odd before it loads any track pointer, and even
// again when it is done with them. Both sides are sequentially consistent, so
// a render that loaded a pointer cleared before this call has made the epoch
// odd by now: wait for it to move on. False if the audio thread seems stuck.
bool PlaybackSession::waitForRender() const {
    const uint32_t epoch = renderEpoch_.load();
    if ((epoch & 1u) == 0) return true;
    constexpr int kMaxWaits = 10000;  // 1 s: far longer than any audio callback
    for (int waits = 0; renderEpoch_.load() == epoch; ++waits) {
        if (waits > kMaxWaits) return false;
        std::this_thread::sleep_for(std::chrono::microseconds(100));
    }
    return true;
}

// Waits until no render() runs and the last one left the slot silent. Once
// a slot is disabled, later renders leave it so: it has faded out. Gives up
// when the audio thread stops calling render() (the engine stopped).
void PlaybackSession::waitForFadeOut(const Slot& s) const {
    uint32_t seen = renderEpoch_.load();
    auto since = std::chrono::steady_clock::now();
    for (;;) {
        const uint32_t epoch = renderEpoch_.load();
        if ((epoch & 1u) == 0 && !s.sounding.load()) return;
        const auto now = std::chrono::steady_clock::now();
        if (epoch != seen) {
            seen = epoch;
            since = now;
        } else {
            // Three callback periods without one, and at least 20 ms
            const float rate = sampleRate_.load();
            const double period = rate > 0.0f ? blockFrames_.load() / static_cast<double>(rate) : 0.0;
            if (now - since > std::chrono::duration<double>(std::max(0.02, 3.0 * period))) return;
        }
        std::this_thread::sleep_for(std::chrono::microseconds(500));
    }
}

void PlaybackSession::retireLocked(int slot) {
    Slot& s = slots_[slot];
    if (!s.source.load() && !s.recorded.load()) return;
    // Let a running audio thread fade the track out first
    if (s.enabled.exchange(false)) waitForFadeOut(s);
    TrackAudio* source = s.source.exchange(nullptr);
    TrackAudio* recorded = s.recorded.exchange(nullptr);
    if (!waitForRender()) return;  // leak rather than free under the audio thread
    delete source;
    delete recorded;
}

void PlaybackSession::updateLength() {
    std::lock_guard<std::mutex> lock(lengthMutex_);
    int64_t length = 0;
    for (const Slot& s : slots_) {
        const int64_t frames = s.frames.load();
        if (frames > 0) length = std::max(length, s.offset.load() + frames);
    }
    length_.store(length);
}

bool PlaybackSession::setTrack(int slot, std::unique_ptr<TrackAudio> source,
                               std::unique_ptr<TrackAudio> recorded, TrackTone tone,
                               float gain, float pan, int64_t offsetFrames) {
    if (!validSlot(slot) || !source || source->frames() == 0) return false;
    if (recorded && recorded->frames() == 0) recorded.reset();
    std::lock_guard<std::mutex> lock(mutex_);
    // Loaded at a rate the session had before it restarted
    if (source->sampleRate != sampleRate() || (recorded && recorded->sampleRate != sampleRate())) return false;
    retireLocked(slot);
    Slot& s = slots_[slot];
    s.tone.store(static_cast<int32_t>(tone));
    s.gain.store(std::max(0.0f, gain));
    s.pan.store(std::clamp(pan, -1.0f, 1.0f));
    s.offset.store(offsetFrames);
    s.frames.store(static_cast<int64_t>(std::max(source->frames(), recorded ? recorded->frames() : 0)));
    s.recorded.store(recorded.release());
    s.source.store(source.release());
    s.enabled.store(true);
    updateLength();
    return true;
}

void PlaybackSession::removeTrack(int slot) {
    if (!validSlot(slot)) return;
    std::lock_guard<std::mutex> lock(mutex_);
    retireLocked(slot);
    // Only now: replaced, a track keeps its place in the length meanwhile
    slots_[slot].frames.store(0);
    updateLength();
}

void PlaybackSession::setTone(int slot, TrackTone tone) {
    if (validSlot(slot)) slots_[slot].tone.store(static_cast<int32_t>(tone));
}

void PlaybackSession::setGain(int slot, float gain) {
    if (validSlot(slot)) slots_[slot].gain.store(std::max(0.0f, gain));
}

void PlaybackSession::setPan(int slot, float pan) {
    if (validSlot(slot)) slots_[slot].pan.store(std::clamp(pan, -1.0f, 1.0f));
}

void PlaybackSession::setOffset(int slot, int64_t offsetFrames) {
    if (!validSlot(slot)) return;
    // Not under mutex_: a track loading or fading out meanwhile doesn't hold it up
    slots_[slot].offset.store(offsetFrames);
    updateLength();
}

bool PlaybackSession::hasTrack(int slot) const {
    return validSlot(slot) && slots_[slot].source.load() != nullptr;
}

size_t PlaybackSession::trackFrames(int slot, bool recorded) const {
    if (!validSlot(slot)) return 0;
    std::lock_guard<std::mutex> lock(mutex_);
    const TrackAudio* t = recorded ? slots_[slot].recorded.load() : slots_[slot].source.load();
    return t ? t->frames() : 0;
}

std::vector<float> PlaybackSession::peaks(int slot, bool recorded, int buckets) const {
    std::vector<float> out;
    if (!validSlot(slot) || buckets <= 0) return out;
    std::lock_guard<std::mutex> lock(mutex_);  // tracks are only freed under it
    const TrackAudio* t = recorded ? slots_[slot].recorded.load() : slots_[slot].source.load();
    if (!t || t->frames() == 0) return out;
    const size_t frames = t->frames();
    out.assign(static_cast<size_t>(buckets), 0.0f);
    for (const std::vector<float>& ch : t->channels) {
        for (size_t b = 0; b < out.size(); ++b) {
            const size_t from = b * frames / out.size();
            const size_t to = std::max(from + 1, (b + 1) * frames / out.size());
            float peak = out[b];
            for (size_t i = from; i < to && i < frames; ++i) peak = std::max(peak, std::fabs(ch[i]));
            out[b] = peak;
        }
    }
    return out;
}

void PlaybackSession::renderMix(int64_t startFrame, float* out, int32_t numFrames) const {
    if (numFrames <= 0) return;
    std::fill(out, out + 2 * static_cast<size_t>(numFrames), 0.0f);
    std::lock_guard<std::mutex> lock(mutex_);  // tracks are only freed under it
    for (const Slot& s : slots_) {
        const TrackAudio* source = s.source.load();
        if (!source || !s.enabled.load()) continue;
        const int32_t tone = s.tone.load();
        if (tone == static_cast<int32_t>(TrackTone::Rack)) continue;
        const float gain = s.gain.load();
        if (gain <= 0.0f) continue;
        const TrackAudio* recorded = s.recorded.load();
        const TrackAudio* t = tone == static_cast<int32_t>(TrackTone::Recorded) && recorded ? recorded : source;
        const float pan = s.pan.load();
        const float gainL = gain * std::min(1.0f, 1.0f - pan);
        const float gainR = gain * std::min(1.0f, 1.0f + pan);
        const float* left = t->channels.front().data();
        const float* right = t->channels.back().data();
        const int64_t length = static_cast<int64_t>(t->frames());
        // Frame i of the block plays the track's frame startFrame + i - offset
        const int64_t shift = startFrame - s.offset.load();
        const int64_t from = std::max<int64_t>(0, -shift);
        const int64_t to = std::min<int64_t>(numFrames, length - shift);
        for (int64_t i = from; i < to; ++i) {
            out[2 * i] += left[i + shift] * gainL;
            out[2 * i + 1] += right[i + shift] * gainR;
        }
    }
}

void PlaybackSession::play() {
    const int64_t length = length_.load();
    if (length > 0) {
        const bool loop = loopEnabled_.load() && loopEnd_.load() > loopStart_.load();
        if (!loop && positionFrames() >= length) seek(0);
        playing_.store(true);
    }
    playPending_.store(false);
}

void PlaybackSession::pause() {
    playing_.store(false);
    playPending_.store(false);
}

void PlaybackSession::stop() {
    pause();
    stopRequest_.store(true);
    for (Slot& s : slots_) s.sounding.store(false);
}

void PlaybackSession::setSampleRate(float rate) {
    const float old = sampleRate_.exchange(rate);
    if (old == rate || old <= 0.0f || rate <= 0.0f) return;
    // The timeline counts frames: keep the transport where it was in time
    const double ratio = static_cast<double>(rate) / old;
    auto rescale = [ratio](int64_t frames) {
        return static_cast<int64_t>(std::llround(static_cast<double>(frames) * ratio));
    };
    seekRequest_.store(rescale(positionFrames()));
    loopStart_.store(rescale(loopStart_.load()));
    loopEnd_.store(rescale(loopEnd_.load()));
}

void PlaybackSession::seek(int64_t frame) {
    seekRequest_.store(std::clamp<int64_t>(frame, 0, std::max<int64_t>(0, length_.load())));
}

void PlaybackSession::setLoop(bool enabled, int64_t startFrame, int64_t endFrame) {
    loopStart_.store(std::max<int64_t>(0, startFrame));
    loopEnd_.store(std::max<int64_t>(0, endFrame));
    loopEnabled_.store(enabled);
}

int64_t PlaybackSession::positionFrames() const {
    const int64_t pending = seekRequest_.load();
    return pending >= 0 ? pending : position_.load();
}

PlaybackSession::Block PlaybackSession::render(float* directL, float* directR, float* rackMono,
                                               int32_t numFrames) {
    if (numFrames <= 0) return {};
    blockFrames_.store(numFrames, std::memory_order_relaxed);
    renderEpoch_.fetch_add(1);
    const Block block = renderBlock(directL, directR, rackMono, numFrames);
    renderEpoch_.fetch_add(1, std::memory_order_release);
    return block;
}

namespace {

/** One track as render() plays it during a block. */
struct Voice {
    bool on = false;
    bool rack = false;
    const float* left = nullptr;
    const float* right = nullptr;
    int64_t length = 0;
    float targetL = 0.0f;
    float targetR = 0.0f;
    // Settings read at the start of the block, applied when the track is
    // silent if they differ from what plays.
    bool pending = false;
    bool canApply = false;
    int32_t tone = 0;
    int64_t offset = 0;
    float gain = 0.0f;
    float pan = 0.0f;
    const TrackAudio* source = nullptr;
    const TrackAudio* recorded = nullptr;
};

void aim(Voice& v, int32_t tone) {
    const TrackAudio* t = tone == static_cast<int32_t>(TrackTone::Recorded) && v.recorded
        ? v.recorded : v.source;
    v.left = t ? t->channels.front().data() : nullptr;
    v.right = t ? t->channels.back().data() : nullptr;
    v.length = t ? static_cast<int64_t>(t->frames()) : 0;
    v.rack = tone == static_cast<int32_t>(TrackTone::Rack);
    if (v.pending) {
        v.targetL = v.targetR = 0.0f;
    } else if (v.rack) {
        v.targetL = v.targetR = v.gain;
    } else {
        // Balance: full level at the centre, the far side fading out
        v.targetL = v.gain * std::min(1.0f, 1.0f - v.pan);
        v.targetR = v.gain * std::min(1.0f, 1.0f + v.pan);
    }
}

inline float approach(float value, float target, float step) {
    const float diff = target - value;
    if (std::fabs(diff) <= step) return target;
    return value + (diff > 0.0f ? step : -step);
}

} // namespace

PlaybackSession::Block PlaybackSession::renderBlock(float* directL, float* directR, float* rackMono,
                                                    int32_t numFrames) {
    Block block;
    const float rate = sampleRate_.load(std::memory_order_relaxed);
    const int32_t fadeFrames = std::max(1, static_cast<int32_t>(rate * kFadeSeconds));
    const float step = 1.0f / static_cast<float>(fadeFrames);

    if (stopRequest_.load(std::memory_order_relaxed) && stopRequest_.exchange(false)) {
        // The audio thread had stopped: nothing is left to fade out
        level_ = 0;
        fadeLeft_ = 0;
    }

    // Playing is read before the seek, so play() seeking back to the start
    // is never missed (it seeks first).
    block.playPending = playPending_.load();
    const bool playing = playing_.load();
    const int64_t seekTo = seekRequest_.exchange(-1);
    const int64_t length = length_.load();
    const int64_t loopStart = loopStart_.load();
    const int64_t loopEnd = loopEnd_.load();
    const bool loop = loopEnabled_.load() && loopEnd > loopStart;

    if (seekTo >= 0) {
        if (level_ > 0 && seekTo != pos_) {
            // Crossfade from where playback was to the new place
            fadeFrom_ = pos_;
            fadeLeft_ = fadeFrames;
        }
        pos_ = seekTo;
    }
    if (!playing && level_ <= 0) {
        fadeLeft_ = 0;
        position_.store(pos_);
        for (Slot& s : slots_) s.sounding.store(false);
        return block;
    }

    // Coming out of silence, the transport fades in: tracks can take their
    // settings at once, at full gain.
    const bool fromSilence = level_ <= 0;
    Voice voices[kMaxTracks];
    for (int n = 0; n < kMaxTracks; ++n) {
        Slot& s = slots_[n];
        Voice& v = voices[n];
        v.source = s.source.load();
        v.recorded = s.recorded.load();
        v.tone = s.tone.load(std::memory_order_relaxed);
        v.offset = s.offset.load(std::memory_order_relaxed);
        v.gain = s.gain.load(std::memory_order_relaxed);
        v.pan = s.pan.load(std::memory_order_relaxed);
        v.canApply = v.source && s.enabled.load();
        if (!s.live || fromSilence) {
            s.live = v.canApply;
            if (!v.canApply) continue;
            s.rtTone = v.tone;
            s.rtOffset = v.offset;
            s.gainL = s.gainR = 0.0f;
        }
        v.on = true;
        v.pending = !v.canApply || v.tone != s.rtTone || v.offset != s.rtOffset;
        aim(v, s.rtTone);
        if (fromSilence) {
            s.gainL = v.targetL;
            s.gainR = v.targetR;
        }
    }

    std::memset(directL, 0, sizeof(float) * static_cast<size_t>(numFrames));
    std::memset(directR, 0, sizeof(float) * static_cast<size_t>(numFrames));
    std::memset(rackMono, 0, sizeof(float) * static_cast<size_t>(numFrames));

    if (loop) {
        block.loopStart = loopStart;
        block.loopEnd = loopEnd;
    }
    bool ended = false;
    for (int32_t i = 0; i < numFrames; ++i) {
        if (loop && pos_ >= loopEnd) {
            if (level_ > 0) {
                fadeFrom_ = pos_;
                fadeLeft_ = fadeFrames;
            }
            pos_ = loopStart;
        } else if (!loop && pos_ >= length) {
            ended = true;
            break;
        }
        if (playing) {
            block.playingFrames = i + 1;
            level_ = std::min(fadeFrames, level_ + 1);
        } else if (--level_ <= 0) {
            level_ = 0;
            break;
        }
        if (block.startFrame < 0) block.startFrame = pos_;
        const float envelope = static_cast<float>(level_) * step;
        const float w = fadeLeft_ > 0 ? static_cast<float>(fadeLeft_) * step : 0.0f;  // weight of the old place

        for (int n = 0; n < kMaxTracks; ++n) {
            Voice& v = voices[n];
            if (!v.on) continue;
            Slot& s = slots_[n];
            s.gainL = approach(s.gainL, v.targetL, step);
            s.gainR = approach(s.gainR, v.targetR, step);
            if (v.pending && s.gainL == 0.0f && s.gainR == 0.0f) {
                // Silent: take the new settings
                if (!v.canApply) {
                    s.live = false;
                    v.on = false;
                    continue;
                }
                s.rtTone = v.tone;
                s.rtOffset = v.offset;
                v.pending = false;
                aim(v, s.rtTone);
            }
            if ((s.gainL == 0.0f && s.gainR == 0.0f) || !v.left) continue;

            const int64_t idx = pos_ - s.rtOffset;
            float l = 0.0f, r = 0.0f;
            if (idx >= 0 && idx < v.length) {
                l = v.left[idx];
                r = v.right[idx];
            }
            if (w > 0.0f) {
                const int64_t old = fadeFrom_ - s.rtOffset;
                const float oldL = old >= 0 && old < v.length ? v.left[old] : 0.0f;
                const float oldR = old >= 0 && old < v.length ? v.right[old] : 0.0f;
                l += (oldL - l) * w;
                r += (oldR - r) * w;
            }
            if (v.rack) {
                rackMono[i] += 0.5f * (l + r) * s.gainL * envelope;
                block.rack = true;
                // On its way out of the rack (removed, or to another tone), not
                // just moved in it
                if (v.pending && (!v.canApply || v.tone != static_cast<int32_t>(TrackTone::Rack))) {
                    block.rackLeaving = true;
                }
            } else {
                directL[i] += l * s.gainL * envelope;
                directR[i] += r * s.gainR * envelope;
                block.direct = true;
            }
        }
        if (fadeLeft_ > 0) {
            ++fadeFrom_;
            --fadeLeft_;
        }
        ++pos_;
    }
    if (ended) {
        playing_.store(false);
        level_ = 0;
        fadeLeft_ = 0;
    }
    for (Slot& s : slots_) s.sounding.store(s.live && level_ > 0);
    position_.store(pos_);
    block.endFrame = pos_;
    block.active = true;
    block.playing = playing && !ended;
    return block;
}

} // namespace guitarrackcraft

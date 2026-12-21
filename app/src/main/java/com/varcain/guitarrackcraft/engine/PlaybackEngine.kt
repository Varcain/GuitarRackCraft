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

package com.varcain.guitarrackcraft.engine

/**
 * The engine's playback session: up to [MAX_TRACKS] tracks on one transport,
 * played along with the live input. Times are in seconds.
 */
object PlaybackEngine {
    const val MAX_TRACKS = 8

    private val native get() = NativeEngine.getInstance()

    /**
     * Loads WAVs into a slot: the file, and a take's processed file for the
     * Recorded tone. The engine must be running. Returns the rate it was
     * loaded at, 0 if it wasn't.
     */
    fun loadTrack(
        slot: Int, sourcePath: String, recordedPath: String?,
        tone: Int, gain: Float, pan: Float, offsetSec: Double
    ): Float = native.nativeSessionLoadTrack(slot, sourcePath, recordedPath, tone, gain, pan, offsetSec)

    fun removeTrack(slot: Int) = native.nativeSessionRemoveTrack(slot)
    fun setTone(slot: Int, tone: Int) = native.nativeSessionSetTone(slot, tone)
    /** Linear gain, 0 for muted. */
    fun setGain(slot: Int, gain: Float) = native.nativeSessionSetGain(slot, gain)
    /** -1 (left) to 1 (right). */
    fun setPan(slot: Int, pan: Float) = native.nativeSessionSetPan(slot, pan)
    fun setOffset(slot: Int, offsetSec: Double) = native.nativeSessionSetOffset(slot, offsetSec)
    fun trackDurationSec(slot: Int, recorded: Boolean): Double = native.nativeSessionTrackDurationSec(slot, recorded)
    /** Peak level of each of [buckets] equal parts of a track's file. */
    fun trackPeaks(slot: Int, recorded: Boolean, buckets: Int): FloatArray =
        native.nativeSessionTrackPeaks(slot, recorded, buckets)

    /**
     * Mixes [numFrames] of the timeline from [startFrame] into [out]
     * (interleaved stereo) as the tracks play, those through the rack left
     * out: a mix rendered offline.
     */
    fun renderMix(startFrame: Long, out: FloatArray, numFrames: Int) =
        native.nativeSessionRenderMix(startFrame, out, numFrames)

    /** Starts recording the whole output, as the mix file. */
    fun startMixRecording(rawPath: String, mixPath: String): Boolean =
        native.nativeStartMixRecording(rawPath, mixPath)

    fun play() = native.nativeSessionPlay()
    fun pause() = native.nativeSessionPause()
    fun seek(positionSec: Double) = native.nativeSessionSeek(positionSec)
    fun setLoop(enabled: Boolean, startSec: Double, endSec: Double) = native.nativeSessionSetLoop(enabled, startSec, endSec)
    fun isPlaying(): Boolean = native.nativeSessionIsPlaying()
    fun positionSec(): Double = native.nativeSessionPositionSec()
    fun lengthSec(): Double = native.nativeSessionLengthSec()
    /** The rate tracks were loaded at; a restart at another rate needs them loaded again. */
    fun sampleRate(): Float = native.nativeSessionSampleRate()

    fun setLiveMuted(muted: Boolean) = native.nativeSetLiveMuted(muted)
    /** Timeline position the recording in progress starts at (maybe below 0), or NaN. */
    fun takeStartSec(): Double = native.nativeGetTakeStartSec()
    /** Current recording position on the timeline, or NaN if unavailable. */
    fun recordingPositionSec(): Double = native.nativeGetRecordingPositionSec()
    fun roundTripLatencyMs(): Double = native.nativeGetRoundTripLatencyMs()
}

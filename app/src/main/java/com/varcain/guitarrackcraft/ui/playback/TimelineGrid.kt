// SPDX-License-Identifier: GPL-3.0-or-later
package com.varcain.guitarrackcraft.ui.playback

/** Keep marks anchored to zero, dropping beats then doubling the bar interval as we zoom out. */
internal inline fun forEachBeatMark(
    bpm: Int,
    beatsPerBar: Int,
    pixelsPerSecond: Float,
    scrollX: Float,
    width: Float,
    minSpacing: Float,
    draw: (x: Float, bar: Boolean) -> Unit,
) {
    val beatWidth = pixelsPerSecond * 60.0 / bpm
    var stride = if (beatWidth >= minSpacing) 1 else beatsPerBar
    while (stride * beatWidth < minSpacing) stride *= 2
    var beat = (scrollX / (stride * beatWidth)).toLong() * stride
    while (true) {
        val x = (beat * beatWidth).toFloat() - scrollX
        if (x >= width) return
        if (x >= 0f) draw(x, beat % beatsPerBar == 0L)
        beat += stride
    }
}

/** Playback follows seeks and loops. A take can also run alone or outlast the backing. */
internal fun timelinePositionSec(
    positionSec: Double,
    playing: Boolean,
    recordingPositionSec: Double,
): Double = if (playing || recordingPositionSec.isNaN()) positionSec else recordingPositionSec

// SPDX-License-Identifier: GPL-3.0-or-later
package com.varcain.guitarrackcraft.ui.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineGridTest {
    @Test fun scrollingKeepsThreeBeatBarsAnchoredToZero() {
        val marks = mutableListOf<Pair<Float, Boolean>>()
        forEachBeatMark(120, 3, 100f, 125f, 200f, 10f) { x, bar -> marks += x to bar }
        assertEquals(listOf(25f to true, 75f to false, 125f to false, 175f to true), marks)
    }

    @Test fun zoomingOutKeepsOnlyWellSpacedBars() {
        val marks = mutableListOf<Pair<Float, Boolean>>()
        forEachBeatMark(240, 4, 2f, 0f, 48f, 10f) { x, bar -> marks += x to bar }
        assertEquals(listOf(0f to true, 16f to true, 32f to true), marks)
    }

    @Test fun followsActivePlaybackAndFallsBackToTransportWithoutARecordingClock() {
        assertEquals(2.5, timelinePositionSec(2.5, true, 12.0), 0.0)
        assertEquals(8.0, timelinePositionSec(8.0, false, Double.NaN), 0.0)
    }

    @Test fun followsRecordingAloneAndAfterPlaybackEnds() {
        assertEquals(3.0, timelinePositionSec(0.0, false, 3.0), 0.0)
        assertEquals(11.25, timelinePositionSec(10.0, false, 11.25), 0.0)
    }
}

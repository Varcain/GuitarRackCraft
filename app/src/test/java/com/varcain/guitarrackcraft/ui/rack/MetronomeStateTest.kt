// SPDX-License-Identifier: GPL-3.0-or-later
package com.varcain.guitarrackcraft.ui.rack

import com.varcain.guitarrackcraft.engine.MetronomeSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MetronomeStateTest {
    private var saved = MetronomeSnapshot()
    private val clicks = mutableListOf<List<Int>>()

    private fun createState() = MetronomeState(
        initial = saved,
        persist = { saved = it },
        setClick = { bpm, beats, accents, volume -> clicks.add(listOf(bpm, beats, accents, volume)) },
    )

    @Test
    fun recreatedStateWaitsForEngineBeforePlayingSavedSettings() {
        val original = createState()
        original.onEngineStarted()
        original.changeTempo(127)
        original.changeMeter(5)
        original.toggleAccent(4)
        original.changeVolume(72)
        original.togglePlay()
        original.onEngineStopped()
        clicks.clear()

        val recreated = createState()
        assertEquals(MetronomeSnapshot(127, 5, 17, 72, playing = true), recreated.snapshot())
        assertFalse(recreated.playing)
        assertTrue(clicks.isEmpty())
        recreated.onEngineStarted()
        assertTrue(recreated.playing)
        assertEquals(listOf(127, 5, 17, 72), clicks.single())
    }

    @Test
    fun restoredPresetResumesAfterTemporaryEngineShutdown() {
        val state = createState()
        val preset = MetronomeSnapshot(132, 3, 5, 64, playing = true)
        state.restore(preset)
        assertFalse(state.playing)
        assertTrue(clicks.isEmpty())
        state.onEngineStarted()
        assertTrue(state.playing)
        state.onEngineStopped()
        assertFalse(state.playing)
        assertEquals(preset, saved)
        assertEquals(preset, state.snapshot())
        state.onEngineStarted()
        assertTrue(state.playing)
        assertEquals(List(2) { listOf(132, 3, 5, 64) }, clicks)
    }

    @Test
    fun stoppingWhileEngineIsDownCancelsResume() {
        val state = createState()
        state.onEngineStarted()
        state.togglePlay()
        state.onEngineStopped()
        state.stop()
        assertFalse(saved.playing)
        state.onEngineStarted()
        assertFalse(state.playing)
        assertEquals(0, clicks.last().first())
    }

    @Test
    fun hidingStopsPlaybackAndRemainsSilentAfterRecreation() {
        val state = createState()
        state.onEngineStarted()
        state.togglePlay()
        state.toggleVisibility()
        assertFalse(state.playing)
        assertEquals(0, clicks.last().first())
        state.onEngineStopped()

        val recreated = createState()
        recreated.onEngineStarted()
        assertFalse(recreated.visible)
        recreated.toggleVisibility()
        assertFalse(recreated.playing)
        assertEquals(0, clicks.last().first())
    }
}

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

    private var nativeWaiting = false
    private var nativeFollowing = false

    private fun createState() = MetronomeState(
        initial = saved,
        persist = { saved = it },
        setClick = { bpm, beats, accents, volume, waiting ->
            if (bpm == 0 || (clicks.lastOrNull()?.first() ?: 0) == 0) {
                nativeWaiting = waiting
                nativeFollowing = waiting
            }
            clicks.add(listOf(bpm, beats, accents, volume))
        },
        isWaiting = { nativeWaiting },
        followsTransport = { nativeFollowing },
        readBeat = { 2 },
    )

    @Test
    fun transportTransitionsUpdateBeatAndSaveWithoutReconfiguringAudio() {
        val state = createState()
        state.onEngineStarted()
        state.togglePlay()
        state.pollBeat()
        assertEquals(2, state.beat)
        val initialCalls = clicks.size
        nativeFollowing = true
        nativeWaiting = true
        state.pollBeat()
        assertTrue(state.waiting)
        assertTrue(saved.waiting)
        assertTrue(saved.playing)
        assertEquals(-1, state.beat)
        nativeWaiting = false
        state.pollBeat()
        assertFalse(state.waiting)
        assertTrue(saved.waiting)
        assertEquals(2, state.beat)
        assertEquals(initialCalls, clicks.size)
    }

    @Test
    fun activeTransportStaysAudibleOnEditButRestoresSilently() {
        val state = createState()
        state.onEngineStarted()
        state.togglePlay()
        nativeFollowing = true
        state.pollBeat()
        state.changeTempo(122)
        assertFalse(state.waiting)
        assertEquals(2, state.beat)
        assertTrue(state.snapshot().waiting)
        assertTrue(saved.waiting)
        state.onEngineStopped()
        clicks.clear()
        val recreated = createState()
        recreated.onEngineStarted()
        assertTrue(recreated.playing)
        assertTrue(recreated.waiting)
        assertTrue(nativeWaiting)
    }

    @Test
    fun engineFailureBeforePollStillRearmsActiveTransport() {
        val state = createState()
        state.onEngineStarted()
        state.togglePlay()
        nativeFollowing = true
        state.onEngineStopped()
        assertTrue(saved.playing)
        assertTrue(saved.waiting)
        clicks.clear()
        state.onEngineStarted()
        assertTrue(state.waiting)
        assertTrue(nativeWaiting)
        state.startNow()
        assertFalse(saved.waiting)
        assertFalse(nativeWaiting)
    }

    @Test
    fun armSilentlyWithoutStartingStandaloneClick() {
        val state = createState()
        state.waitForTransport()
        assertFalse(saved.playing)
        state.onEngineStarted()
        state.waitForTransport()
        assertTrue(saved.waiting)
        assertTrue(nativeWaiting)
        assertEquals(listOf(0, 96), clicks.map { it.first() })
        state.toggleVisibility()
        state.waitForTransport()
        assertFalse(saved.playing)
    }

    @Test
    fun waitingSurvivesRecreationAndEditsUntilManualStart() {
        saved = MetronomeSnapshot(playing = true, waiting = true)
        val state = createState()
        state.onEngineStarted()
        assertTrue(nativeWaiting)
        state.changeTempo(120)
        state.changeVolume(88)
        assertTrue(nativeWaiting)
        assertTrue(saved.waiting)
        state.startNow()
        assertFalse(nativeWaiting)
        assertFalse(saved.waiting)
        assertEquals(listOf(120, 4, 1, 88), clicks.last())
    }

    @Test
    fun waitingCanBeDisabledOrHidden() {
        for (hide in listOf(false, true)) {
            val state = createState()
            state.onEngineStarted()
            state.togglePlay()
            state.restore(MetronomeSnapshot(playing = true, waiting = true))
            assertTrue(nativeWaiting)
            if (hide) state.toggleVisibility() else state.togglePlay()
            assertFalse(state.playing)
            assertFalse(saved.waiting)
            assertFalse(saved.playing)
            assertEquals(0, clicks.last().first())
        }
    }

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

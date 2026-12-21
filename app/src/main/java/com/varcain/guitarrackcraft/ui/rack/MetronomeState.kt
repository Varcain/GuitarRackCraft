// SPDX-License-Identifier: GPL-3.0-or-later
package com.varcain.guitarrackcraft.ui.rack

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varcain.guitarrackcraft.engine.AudioEngine
import com.varcain.guitarrackcraft.engine.MetronomePreferences
import com.varcain.guitarrackcraft.engine.MetronomeSnapshot
import kotlin.math.roundToInt

/** Startup uses the latest preferences, independent of the slower rack restore. */
class MetronomeState internal constructor(
    initial: MetronomeSnapshot,
    private val persist: (MetronomeSnapshot) -> Unit,
    private val setClick: (Int, Int, Int, Int) -> Unit,
) {
    constructor(context: Context) : this(MetronomePreferences(context))

    private constructor(prefs: MetronomePreferences) : this(
        prefs.read(), prefs::write, AudioEngine::setMetronome,
    )

    private var settings by mutableStateOf(initial.copy(playing = initial.visible && initial.playing))
    val visible get() = settings.visible
    val bpm get() = settings.bpm
    val beats get() = settings.beats
    val accents get() = settings.accents
    val volume get() = settings.volume

    private var engineReady by mutableStateOf(false)
    val playing get() = engineReady && settings.playing
    var beat by mutableIntStateOf(-1)
        private set

    fun snapshot() = settings

    fun restore(snapshot: MetronomeSnapshot) {
        taps.clear()
        update(snapshot)
    }

    fun onEngineStarted() {
        engineReady = true
        updateClick()
    }

    fun onEngineStopped() {
        engineReady = false
        beat = -1
    }

    fun toggleVisibility() = update(settings.copy(visible = !visible))

    fun togglePlay() {
        if (visible && engineReady) update(settings.copy(playing = !playing))
    }

    fun stop() = update(settings.copy(playing = false))

    fun pollBeat() {
        if (playing) beat = AudioEngine.getMetronomeBeat()
    }

    private fun updateClick() {
        if (!playing) beat = -1
        if (engineReady) setClick(if (playing) bpm else 0, beats, accents, volume)
    }

    private fun update(next: MetronomeSnapshot) {
        val value = if (next.visible) next else next.copy(playing = false)
        if (value == settings) return
        settings = value
        updateClick()
        persist(settings)
    }

    fun changeTempo(value: Int) = update(settings.copy(bpm = value.coerceIn(30, 240)))

    fun changeVolume(value: Int) = update(settings.copy(volume = value.coerceIn(0, 100)))

    fun changeMeter(value: Int) = update(settings.copy(beats = value.coerceIn(2, 6)))

    fun toggleAccent(index: Int) {
        if (index in 0 until beats) update(settings.copy(accents = accents xor (1 shl index)))
    }

    private val taps = ArrayDeque<Long>()

    fun tap() {
        val now = SystemClock.uptimeMillis()
        if (taps.isNotEmpty() && now - taps.last() > 2100) taps.clear()
        taps.addLast(now)
        if (taps.size > 5) taps.removeFirst()
        val elapsed = now - taps.first()
        if (elapsed > 0) {
            changeTempo((60_000.0 * (taps.size - 1) / elapsed).roundToInt())
        }
    }
}

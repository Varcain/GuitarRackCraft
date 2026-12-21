// SPDX-License-Identifier: GPL-3.0-or-later
package com.varcain.guitarrackcraft.ui.rack

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varcain.guitarrackcraft.engine.AudioEngine
import kotlin.math.roundToInt

/** Global practice settings, independent of presets and playback sessions. */
class MetronomeState(context: Context) {
    private val prefs = context.getSharedPreferences("metronome", Context.MODE_PRIVATE)
    var visible by mutableStateOf(prefs.getBoolean("visible", true))
        private set
    var playing by mutableStateOf(false)
        private set
    var beat by mutableIntStateOf(-1)
        private set
    var bpm by mutableIntStateOf(prefs.getInt("bpm", 96).coerceIn(30, 240))
        private set
    var beats by mutableIntStateOf(prefs.getInt("beats", 4).coerceIn(2, 6))
        private set
    var accents by mutableIntStateOf(prefs.getInt("accents", 1))
        private set
    var volume by mutableIntStateOf(prefs.getInt("volume", 50).coerceIn(0, 100))
        private set

    fun toggleVisibility() {
        visible = !visible
        if (!visible) stop()
        prefs.edit().putBoolean("visible", visible).apply()
    }

    fun togglePlay() {
        if (playing) {
            stop()
        } else if (visible && AudioEngine.isRunning()) {
            playing = true
            updateClick()
        }
    }

    fun stop() {
        if (!playing) return
        playing = false
        beat = -1
        AudioEngine.setMetronome(0, beats, accents, volume)
    }

    fun pollBeat() {
        if (playing) beat = AudioEngine.getMetronomeBeat()
    }

    private fun updateClick() {
        if (playing) AudioEngine.setMetronome(bpm, beats, accents, volume)
    }

    fun save() {
        prefs.edit().putInt("bpm", bpm).putInt("beats", beats)
            .putInt("accents", accents).putInt("volume", volume).apply()
    }

    fun changeTempo(value: Int) {
        bpm = value.coerceIn(30, 240)
        updateClick()
    }

    fun changeVolume(value: Int) {
        volume = value.coerceIn(0, 100)
        updateClick()
    }

    fun changeMeter(value: Int) {
        beats = value.coerceIn(2, 6)
        updateClick()
        save()
    }

    fun toggleAccent(index: Int) {
        accents = accents xor (1 shl index)
        updateClick()
        save()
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
            save()
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package com.varcain.guitarrackcraft.engine

import android.content.Context

/** Kept separately so metronome edits never have to serialize the plugin chain. */
internal class MetronomePreferences(context: Context) {
    private val prefs = context.getSharedPreferences("metronome", Context.MODE_PRIVATE)

    fun read(): MetronomeSnapshot {
        val values = prefs.all
        val defaults = MetronomeSnapshot()
        val visible = values["visible"] as? Boolean ?: defaults.visible
        val playing = visible && values["playing"] == true
        return MetronomeSnapshot(
            bpm = (values["bpm"] as? Int ?: defaults.bpm).coerceIn(30, 240),
            beats = (values["beats"] as? Int ?: defaults.beats).coerceIn(2, 6),
            accents = (values["accents"] as? Int ?: defaults.accents) and 63,
            volume = (values["volume"] as? Int ?: defaults.volume).coerceIn(0, 100),
            visible = visible,
            playing = playing,
            waiting = playing && values["waiting"] == true,
        )
    }

    fun write(value: MetronomeSnapshot) {
        prefs.edit().putBoolean("visible", value.visible).putBoolean("playing", value.playing)
            .putBoolean("waiting", value.waiting)
            .putInt("bpm", value.bpm).putInt("beats", value.beats)
            .putInt("accents", value.accents).putInt("volume", value.volume).apply()
    }
}

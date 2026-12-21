// SPDX-License-Identifier: GPL-3.0-or-later
package com.varcain.guitarrackcraft.engine

import org.json.JSONObject

/** The desired play state survives a temporary audio engine shutdown. */
data class MetronomeSnapshot(
    val bpm: Int = 96,
    val beats: Int = 4,
    val accents: Int = 1,
    val volume: Int = 50,
    val visible: Boolean = true,
    /** Enabled, including while silently waiting for Play or Record. */
    val playing: Boolean = false,
    /** Wait for transport on restore, even if the click was audible during playback. */
    val waiting: Boolean = false,
) {
    /** Record takes over an enabled click even when it started as standalone practice. */
    fun forRecording() = copy(waiting = visible && playing)

    fun attachTo(rack: JSONObject): JSONObject = rack.put("metronome", toJson())

    fun toJson(): JSONObject = JSONObject()
        .put("bpm", bpm)
        .put("beats", beats)
        .put("accents", accents)
        .put("volume", volume)
        .put("visible", visible)
        .put("playing", visible && playing)
        .put("waiting", visible && playing && waiting)

    companion object {
        /** Ignore incomplete or invalid metadata without rejecting the rack. */
        fun fromJson(json: JSONObject?): MetronomeSnapshot? {
            if (json == null) return null
            val visible = json.opt("visible") as? Boolean ?: return null
            val playing = json.opt("playing") as? Boolean ?: return null
            val waiting = when (val value = json.opt("waiting")) {
                null -> false // Presets saved before transport sync.
                is Boolean -> value
                else -> return null
            }
            return MetronomeSnapshot(
                bpm = json.intIn("bpm", 30..240) ?: return null,
                beats = json.intIn("beats", 2..6) ?: return null,
                // Accents for beats beyond the current meter are remembered.
                accents = json.intIn("accents", 0..63) ?: return null,
                volume = json.intIn("volume", 0..100) ?: return null,
                visible = visible,
                playing = visible && playing,
                waiting = visible && playing && waiting,
            )
        }

        private fun JSONObject.intIn(key: String, range: IntRange): Int? {
            val value = opt(key) as? Number ?: return null
            return value.toInt().takeIf { it in range && it.toDouble() == value.toDouble() }
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package com.varcain.guitarrackcraft.engine

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MetronomeSnapshotTest {
    @Test
    fun dryRecordingRetainsMetronomeWithEmptyPluginList() {
        val snapshot = MetronomeSnapshot(bpm = 112, playing = true)
        val rack = snapshot.forRecording().attachTo(JSONObject("""{"plugins":[]}"""))
        val saved = JSONObject(rack.toString())
        assertEquals(0, saved.getJSONArray("plugins").length())
        assertEquals(snapshot.copy(waiting = true), MetronomeSnapshot.fromJson(saved.getJSONObject("metronome")))
    }

    @Test
    fun recordingPreservesArmedAndDisabledClickModes() {
        for (snapshot in listOf(
            MetronomeSnapshot(playing = true, waiting = true),
            MetronomeSnapshot(),
            MetronomeSnapshot(visible = false),
        )) {
            assertEquals(snapshot, MetronomeSnapshot.fromJson(snapshot.forRecording().toJson()))
        }
    }

    @Test
    fun recoveryReplacesOldMetronomeWithoutChangingPlugins() {
        val rack = JSONObject("""{"plugins":[{"uri":"test"}],"metronome":{"bpm":90}}""")
        val snapshot = MetronomeSnapshot(bpm = 147, visible = false)
        val saved = JSONObject(snapshot.attachTo(rack).toString())
        assertEquals("test", saved.getJSONArray("plugins").getJSONObject(0).getString("uri"))
        assertEquals(snapshot, MetronomeSnapshot.fromJson(saved.getJSONObject("metronome")))
    }

    @Test
    fun settingsSurviveJsonRoundTrip() {
        val snapshots = listOf(
            MetronomeSnapshot(playing = true, waiting = true),
            MetronomeSnapshot(30, 2, 0, 0, visible = false, playing = false),
            MetronomeSnapshot(240, 6, 63, 100, visible = true, playing = true),
            // Changing meter preserves accent choices for temporarily unused beats.
            MetronomeSnapshot(121, 3, 0b100101, 73, visible = true, playing = false),
        )
        for (snapshot in snapshots) {
            val saved = snapshot.toJson().toString()
            assertEquals(snapshot, MetronomeSnapshot.fromJson(JSONObject(saved)))
        }
    }

    @Test
    fun legacyAndDisabledPresetsNeverWait() {
        val active = MetronomeSnapshot(playing = true)
        val json = active.toJson()
        json.remove("waiting")
        assertEquals(active, MetronomeSnapshot.fromJson(json))
        json.put("waiting", true).put("playing", false)
        assertEquals(MetronomeSnapshot(), MetronomeSnapshot.fromJson(json))
    }

    @Test
    fun hiddenMetronomeCannotResumePlayback() {
        val hidden = MetronomeSnapshot(visible = false)
        assertEquals(false, hidden.copy(playing = true).toJson().get("playing"))
        val json = hidden.toJson().put("playing", true)
        assertEquals(hidden, MetronomeSnapshot.fromJson(json))
    }

    @Test
    fun missingOrIncompleteSettingsAreIgnored() {
        assertNull(MetronomeSnapshot.fromJson(null))
        for (key in listOf("bpm", "beats", "accents", "volume", "visible", "playing")) {
            val json = MetronomeSnapshot().toJson()
            json.remove(key)
            assertNull(key, MetronomeSnapshot.fromJson(json))
        }
    }

    @Test
    fun invalidSettingsAreIgnoredWithoutCoercion() {
        val invalid = mapOf(
            "bpm" to listOf(29, 241, 96.5, "96", 4294967392L),
            "beats" to listOf(1, 7),
            "accents" to listOf(-1, 64),
            "volume" to listOf(-1, 101, JSONObject.NULL),
            "visible" to listOf("true", 1),
            "playing" to listOf("false", 0),
            "waiting" to listOf("false", 0, JSONObject.NULL),
        )
        for ((key, values) in invalid) {
            for (value in values) {
                val json = MetronomeSnapshot().toJson().put(key, value)
                assertNull("$key=$value", MetronomeSnapshot.fromJson(json))
            }
        }
    }
}

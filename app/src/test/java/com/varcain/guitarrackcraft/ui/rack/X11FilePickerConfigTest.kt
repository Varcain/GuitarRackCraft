// SPDX-License-Identifier: GPL-3.0-or-later
package com.varcain.guitarrackcraft.ui.rack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class X11FilePickerConfigTest {
    @Test
    fun neuralRackImpulseResponseSlotsOnlyOfferWavFiles() {
        for (slot in listOf("irfile", "irfile1")) {
            val config = getX11FilePickerConfig("urn:brummer:neuralrack#$slot")
            assertEquals("Select Impulse Response", config.title)
            assertEquals(listOf("ir_models"), config.storageDirs)
            assertEquals(setOf("wav"), config.extensions)
            assertTrue(config.builtInItems.isEmpty())
        }
    }

    @Test
    fun neuralRackAmpAndPedalKeepTheirModelPicker() {
        for (slot in listOf("Neural_Model", "Neural_Model1")) {
            val config = getX11FilePickerConfig("urn:brummer:neuralrack#$slot")
            assertEquals("Select Neural Model", config.title)
            assertEquals(listOf("neural_models", "aidax_models"), config.storageDirs)
            assertEquals(setOf("nam", "nammodel", "json"), config.extensions)
        }
    }
}

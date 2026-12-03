/*
 * Copyright (C) 2026 Kamil Lulko <kamil.lulko@gmail.com>
 *
 * This file is part of Guitar RackCraft.
 *
 * Guitar RackCraft is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Guitar RackCraft is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Guitar RackCraft. If not, see <https://www.gnu.org/licenses/>.
 */

package com.varcain.guitarrackcraft.ui.tone3000

import java.io.File

data class ModelFileInfo(
    val isNam: Boolean,
    val isIr: Boolean,
    val isAidaX: Boolean,
    val storageDirName: String,
    val extension: String,
    val toneDirName: String,
    val fileName: String
) {
    fun resolveFile(filesDir: File): File {
        val storageDir = File(filesDir, storageDirName)
        val toneDir = File(storageDir, toneDirName)
        return File(toneDir, fileName)
    }
}

/** A tone's files on the device: which of its listed models, and any others by name. */
data class LocalToneFiles(
    val modelIds: Set<String> = emptySet(),
    val otherFiles: List<String> = emptyList()
)

object ToneFileUtils {
    /** Download folders, one per format, each with a folder per tone. */
    private val STORAGE_DIRS = listOf("neural_models", "ir_models", "aidax_models")

    fun toneDirName(tone: Tone): String = tone.title.replace(" ", "_").replace("/", "-")


    fun classifyModel(tone: Tone, model: Model): ModelFileInfo {
        val modelFormat = model.formatValue(tone)?.lowercase()
        val toneFormat = tone.formatValue()?.lowercase()

        val isNam = modelFormat == "nam" ||
                model.name.lowercase().contains("nam") ||
                toneFormat == "nam" ||
                tone.gear?.lowercase()?.contains("nam") == true ||
                tone.title.lowercase().contains("nam")

        val isIr = modelFormat == "ir" || toneFormat == "ir"
        val isAidaX = modelFormat == "aida-x" || toneFormat == "aida-x"

        val storageDirName = when {
            isIr -> "ir_models"
            isNam -> "neural_models"
            isAidaX -> "aidax_models"
            else -> "aidax_models"
        }
        val extension = when {
            isIr -> "wav"
            isNam -> "nam"
            else -> "json"
        }

        val toneDirName = toneDirName(tone)
        // The A1 and A2 versions of a capture often share a name; keep them
        // apart. A1 keeps the bare name of the files saved before A2 existed.
        val architectureSuffix = when (Architecture.fromValue(model.architecture_version)) {
            Architecture.A2 -> "_A2"
            Architecture.CUSTOM -> "_Custom"
            else -> ""
        }
        val fileName = "${model.name.replace(" ", "_")}$architectureSuffix.$extension"

        return ModelFileInfo(
            isNam = isNam,
            isIr = isIr,
            isAidaX = isAidaX,
            storageDirName = storageDirName,
            extension = extension,
            toneDirName = toneDirName,
            fileName = fileName
        )
    }

    /** [tone]'s files, one per name: an AIDA-X model has a copy in neural_models. */
    private fun localFiles(filesDir: File, tone: Tone): List<File> {
        val dirName = toneDirName(tone)
        return STORAGE_DIRS
            .flatMap { File(File(filesDir, it), dirName).listFiles()?.filter { f -> f.isFile }.orEmpty() }
            .distinctBy { it.name }
    }

    fun isToneOnDevice(filesDir: File, tone: Tone): Boolean = localFiles(filesDir, tone).isNotEmpty()

    /**
     * Which of [models] are on the device, and [tone]'s files that are none of
     * them: models of an architecture not listed, or since renamed.
     */
    fun scanTone(filesDir: File, tone: Tone, models: List<Model>): LocalToneFiles {
        val downloaded = models.filter { classifyModel(tone, it).resolveFile(filesDir).exists() }
        val names = downloaded.mapTo(HashSet()) { classifyModel(tone, it).fileName }
        return LocalToneFiles(
            modelIds = downloaded.mapTo(HashSet()) { it.id },
            otherFiles = localFiles(filesDir, tone).map { it.name }.filter { it !in names }.sorted()
        )
    }

    /** Delete [tone]'s file [fileName] from every format folder, and its folders left empty. */
    fun deleteLocalFile(filesDir: File, tone: Tone, fileName: String) {
        val dirName = toneDirName(tone)
        for (storageDir in STORAGE_DIRS) {
            val toneDir = File(File(filesDir, storageDir), dirName)
            File(toneDir, fileName).delete()
            if (toneDir.list()?.isEmpty() == true) toneDir.delete()
        }
    }

    /**
     * Resolve the LV2 property URI for loading a file into a plugin.
     *
     * @param sourceSlot URI fragment identifying the specific slot (e.g. "Neural_Model1",
     *   "irfile1"). When non-null and targeting NeuralRack, this overrides the default
     *   slot so the file lands in the exact slot the user browsed from.
     */
    fun resolvePropertyUri(fileInfo: ModelFileInfo, pluginId: String?, sourceSlot: String? = null): String {
        val isNeuralRack = pluginId?.contains("neuralrack", ignoreCase = true) == true

        // If an explicit slot was provided and we're targeting NeuralRack, honour it
        if (sourceSlot != null && isNeuralRack) {
            return "urn:brummer:neuralrack#$sourceSlot"
        }

        return when {
            fileInfo.isNam || (fileInfo.isAidaX && pluginId?.contains("neural-amp-modeler") == true) ->
                "http://github.com/mikeoliphant/neural-amp-modeler-lv2#model"
            (fileInfo.isNam || fileInfo.isAidaX) && isNeuralRack ->
                "urn:brummer:neuralrack#Neural_Model"
            fileInfo.isIr && pluginId?.contains("ImpulseLoader") == true ->
                "urn:brummer:ImpulseLoader#irfile"
            fileInfo.isIr && isNeuralRack ->
                "urn:brummer:neuralrack#irfile"
            else -> "http://aidadsp.cc/plugins/aidadsp-bundle/rt-neural-generic#json"
        }
    }
}

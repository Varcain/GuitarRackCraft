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

import java.io.Serializable

data class DataWrapper<T>(
    val data: T
) : Serializable

data class PaginatedResponse<T>(
    val data: T,
    val page: Int,
    val page_size: Int,
    val total: Int,
    val total_pages: Int
) : Serializable

data class Tone(
    val id: String,
    val title: String,
    val description: String? = null,
    val user: EmbeddedUser? = null,
    val images: List<String>? = null,
    val models_count: Int = 0,
    val downloads_count: Int = 0,
    val favorites_count: Int = 0,
    val url: String,
    val gear: String? = null,
    val sizes: List<String>? = null,
    val format: String? = null,
    /** Deprecated TONE3000 response field kept for old cached/API responses. */
    val platform: String? = null,
    val a1_models_count: Int = 0,
    val a2_models_count: Int = 0,
    val irs_count: Int = 0,
    val custom_models_count: Int = 0,
    val tags: List<Tag>? = null,
    /** Make and model of the captured gear, e.g. "Fender Twin Reverb". */
    val makes: List<Tag>? = null,
    /** Whether the signed-in user has favorited this tone. */
    val is_favorite: Boolean = false
) : Serializable {
    fun formatValue(): String? = format ?: platform

    fun isIr(): Boolean = formatValue().equals("ir", ignoreCase = true)

    /** "1 model", "12 models", "3 IRs": IR tones count their files in irs_count. */
    fun fileCountLabel(architecture: Architecture?): String {
        val count = if (isIr()) irs_count.takeIf { it > 0 } ?: models_count else modelCountFor(architecture)
        val noun = if (isIr()) "IR" else "model"
        return if (count == 1) "1 $noun" else "$count ${noun}s"
    }

    fun modelCountFor(architecture: Architecture?): Int = when (architecture) {
        Architecture.A1 -> a1_models_count.takeIf { it > 0 } ?: models_count
        Architecture.A2 -> a2_models_count.takeIf { it > 0 } ?: models_count
        Architecture.CUSTOM -> custom_models_count.takeIf { it > 0 } ?: models_count
        null -> models_count
    }

    fun sizesLabel(): String? =
        sizes?.takeIf { it.isNotEmpty() }?.joinToString(", ") { ModelSize.fromString(it) }
}

data class EmbeddedUser(
    val id: String,
    val username: String,
    /** Only ever set for verified creators. */
    val display_name: String? = null,
    val is_verified: Boolean = false,
    val avatar_url: String? = null,
    val url: String
) : Serializable {
    fun displayName(): String = display_name ?: username
}

data class Tag(
    val id: String? = null,
    val name: String
) : Serializable

data class Session(
    val access_token: String,
    val refresh_token: String,
    val expires_in: Int,
    val token_type: String
) : Serializable

/** A tag with its public tone count, from GET /tags. */
data class PublicTag(
    val name: String,
    val tones_count: Int = 0
) : Serializable

data class User(
    val id: String,
    val username: String,
    val display_name: String? = null,
    val bio: String? = null,
    val avatar_url: String? = null,
    val url: String
) : Serializable {
    fun displayName(): String = display_name ?: username
}

data class Model(
    val id: String,
    val name: String,
    /** null for A2 NAM models, which have no size tiers. */
    val size: String? = null,
    val format: String? = null,
    /** Deprecated TONE3000 response field kept for old cached/API responses. */
    val platform: String? = null,
    val architecture_version: String? = null,
    val model_url: String,
    val created_at: String? = null,
    val updated_at: String? = null
) : Serializable {
    fun formatValue(tone: Tone? = null): String? = format ?: platform ?: tone?.formatValue()
}

/** Per-model progress shown along the bottom edge of a model card during download/save/load. */
data class ModelDownloadProgress(
    val stepLabel: String,
    /** Overall 0f..1f progress across steps, or null when indeterminate. */
    val progress: Float?,
    val isComplete: Boolean = false,
    val isError: Boolean = false
) {
    val isInProgress: Boolean get() = !isComplete && !isError

    companion object {
        fun connecting() = ModelDownloadProgress("Connecting...", null)

        fun downloading(bytesRead: Long, totalBytes: Long, weight: Float): ModelDownloadProgress =
            if (totalBytes > 0L) {
                val frac = (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                val pct = (frac * 100f).toInt()
                ModelDownloadProgress("Downloading... $pct%", frac * weight)
            } else {
                val kb = bytesRead / 1024L
                val label = if (kb > 0L) "Downloading... $kb KB" else "Downloading..."
                ModelDownloadProgress(label, null)
            }

        fun saving(progress: Float) = ModelDownloadProgress("Saving...", progress)
        fun loading(progress: Float) = ModelDownloadProgress("Loading into rack...", progress)
        fun completed(label: String) = ModelDownloadProgress(label, 1f, isComplete = true)
        fun failed(message: String) = ModelDownloadProgress(message, 1f, isError = true)
    }
}

/** The tone lists of the TONE3000 screen; [path] is the /tones/{path} list, null for search. */
enum class ToneTab(val label: String, val path: String?) {
    SEARCH("Search", null),
    FAVORITES("Favorites", "favorited"),
    DOWNLOADED("Downloaded", "downloaded"),
    CREATED("Created", "created")
}

enum class Platform(val value: String, val displayName: String) {
    NAM("nam", "NAM"),
    IR("ir", "IR"),
    AIDA_X("aida-x", "AIDA-X"),
    AA_SNAPSHOT("aa-snapshot", "A-A Snapshot"),
    PROTEUS("proteus", "Proteus");

    companion object {
        fun fromString(value: String?): String {
            if (value == null) return "Unknown"
            return values().find { it.value.lowercase() == value.lowercase() }?.displayName ?: value.replaceFirstChar { it.uppercase() }
        }
    }
}

enum class Gear(val value: String, val displayName: String) {
    AMP("amp", "Amp"),
    AMP_CAB("amp-cab", "Amp + Cab"),
    CAB("cab", "Cab"),
    PEDAL("pedal", "Pedal"),
    OUTBOARD("outboard", "Outboard"),
    SPACE("space", "Space"),
    EXPERIMENTAL("experimental", "Experimental");

    companion object {
        fun fromString(value: String?): String {
            if (value == null) return "Unknown"
            // full-rig is the deprecated name of amp-cab
            val normalized = if (value.equals("full-rig", ignoreCase = true)) "amp-cab" else value
            return values().find { it.value.equals(normalized, ignoreCase = true) }?.displayName
                ?: value.replaceFirstChar { it.uppercase() }
        }
    }
}

enum class Architecture(val value: String, val displayName: String) {
    A1("1", "A1"),
    A2("2", "A2"),
    CUSTOM("custom", "Custom");

    companion object {
        fun fromValue(value: String?): Architecture? {
            if (value == null) return null
            return values().find { it.value.equals(value, ignoreCase = true) }
        }

        fun fromString(value: String?): String {
            if (value == null) return "Unknown"
            return fromValue(value)?.displayName ?: value.replaceFirstChar { it.uppercase() }
        }
    }
}

enum class ModelSize(val value: String, val displayName: String) {
    STANDARD("standard", "Standard"),
    LITE("lite", "Lite"),
    FEATHER("feather", "Feather"),
    NANO("nano", "Nano"),
    CUSTOM("custom", "Custom");

    companion object {
        fun fromString(value: String?): String {
            if (value == null) return "Unknown"
            return values().find { it.value.lowercase() == value.lowercase() }?.displayName ?: value.replaceFirstChar { it.uppercase() }
        }
    }
}

enum class TonesSort(val value: String, val displayName: String) {
    BEST_MATCH("best-match", "Best Match"),
    NEWEST("newest", "Newest"),
    OLDEST("oldest", "Oldest"),
    TRENDING("trending", "Trending"),
    DOWNLOADS_ALL_TIME("downloads-all-time", "Most Downloads");

    companion object {
        fun fromString(value: String?): String {
            if (value == null) return "Best Match"
            return values().find { it.value.lowercase() == value.lowercase() }?.displayName ?: "Best Match"
        }
    }
}

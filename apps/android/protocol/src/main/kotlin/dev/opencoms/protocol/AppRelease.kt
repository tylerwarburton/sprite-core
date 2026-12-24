package dev.opencoms.protocol

import kotlinx.serialization.Serializable

/** The newest phone and watch apps, as published by ci/build.sh (update.json). */
@Serializable
data class AppRelease(val version: String, val build: Int, val phone: AppFile, val watch: AppFile) {
    companion object {
        private const val DOWNLOADS = "https://github.com/tylerwarburton/sprite-core/releases/download/"
        const val LATEST = DOWNLOADS + "opencoms-dev/update.json"

        /** null unless both apps come from this project's releases. */
        fun parse(json: String): AppRelease? =
            runCatching { Protocol.json.decodeFromString(serializer(), json) }.getOrNull()?.takeIf { r ->
                listOf(r.phone, r.watch).all { it.url.startsWith(DOWNLOADS) && ".." !in it.url && it.sha256.matches(Regex("[0-9a-f]{64}")) && it.size > 0 }
            }
    }
}

@Serializable
data class AppFile(val url: String, val sha256: String, val size: Long)

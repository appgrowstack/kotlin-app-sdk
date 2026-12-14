package com.appgrowstack.media

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

public enum class MediaFailureReason(public val wire: String) {
    UNKNOWN_KEY("unknown_key"),
    NO_VARIANT("no_variant"),
    DOWNLOAD_FAILED("download_failed"),
    HASH_MISMATCH("hash_mismatch"),
    NOT_ENTITLED("not_entitled"),
    KIND_MISMATCH("kind_mismatch"),
}

public data class MediaFailure(val key: String, val reason: MediaFailureReason, val catalogVersion: Int) {
    val name: String get() = NAME

    val params: JsonObject
        get() = buildJsonObject {
            put("key", key)
            put("reason", reason.wire)
            put("catalog_version", catalogVersion)
        }

    public companion object {
        public const val NAME: String = "media_failed"
    }
}

public sealed interface MediaResult {
    public data class Ready(override val file: File) : MediaResult

    public data class Fallback(val reason: MediaFailureReason) : MediaResult {
        override val file: File? get() = null
    }

    public val file: File?
}

public sealed interface MediaPickResult {
    public data class Picked(val pick: MediaPick) : MediaPickResult

    public data class Failed(val reason: MediaFailureReason) : MediaPickResult
}

public data class MediaContext(
    val lang: String?,
    val platform: String,
    val segments: Set<String> = emptySet(),
    val appearance: MediaAppearance = MediaAppearance.LIGHT,
    val avif: Boolean = true,
    val scale: Double = 2.0,
)

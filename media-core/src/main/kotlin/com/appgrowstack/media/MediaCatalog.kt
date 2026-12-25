package com.appgrowstack.media

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

public object MediaSdk {
    public const val NAME: String = "kotlin-app-media"

    public const val VERSION: String = "0.35.0"
}

@Serializable
public enum class MediaKind {
    @SerialName("image") IMAGE,
    @SerialName("lottie") LOTTIE,
    @SerialName("video") VIDEO,
    @SerialName("audio") AUDIO,
}

@Serializable
public enum class MediaAccess {
    @SerialName("public") PUBLIC,
    @SerialName("premium") PREMIUM,
}

@Serializable
public enum class MediaAppearance(public val wire: String) {
    @SerialName("light") LIGHT("light"),
    @SerialName("dark") DARK("dark"),
    ;

    public companion object {
        public fun of(wire: String): MediaAppearance? = entries.firstOrNull { it.wire == wire }
    }
}

@Serializable
public data class MediaFile(
    val sha256: String,
    val type: String,
    val bytes: Long,
    val width: Int? = null,
    val height: Int? = null,
    @SerialName("duration_ms") val durationMs: Long? = null,
) {
    val fileExtension: String? get() = EXTENSIONS[type]

    val fileName: String? get() = fileExtension?.let { "$sha256.$it" }

    public companion object {
        public val EXTENSIONS: Map<String, String> = mapOf(
            "image/avif" to "avif",
            "image/webp" to "webp",
            "application/json" to "json",
            "video/mp4" to "mp4",
            "audio/mp4" to "m4a",
        )
    }
}

@Serializable
public data class MediaWhen(
    val country: List<String>? = null,
    val segment: List<String>? = null,
    val platform: List<String>? = null,
    val appearance: MediaAppearance? = null,
)

@Serializable
public data class MediaVariant(
    val `when`: MediaWhen? = null,
    val langs: List<String>? = null,
    val from: String? = null,
    val until: String? = null,
    val files: List<MediaFile>,
)

@Serializable
public data class MediaEntry(
    val kind: MediaKind,
    val access: MediaAccess,
    @SerialName("base_url") val baseUrl: String? = null,
    val prefetch: Boolean,
    val alt: Map<String, String>? = null,
    val poster: List<MediaFile>? = null,
    val variants: List<MediaVariant>,
)

public data class MediaCatalog(
    val schemaVersion: Int,
    val project: String,
    val version: Int,
    val stage: String,
    val baseUrl: String,
    val media: Map<String, MediaEntry>,
) {
    val fileNames: Set<String>
        get() = media.values.flatMap { entry -> entry.variants.flatMap { it.files } + entry.poster.orEmpty() }.mapNotNull { it.fileName }.toSet()

    public fun urlOf(file: MediaFile, entry: MediaEntry): String? {
        if (entry.access != MediaAccess.PUBLIC) return null
        val name = file.fileName ?: return null
        val base = entry.baseUrl ?: baseUrl
        return if (base.endsWith("/")) base + name else "$base/$name"
    }

    public companion object {
        public const val SUPPORTED_SCHEMA_VERSION: Int = 1

        internal val json: Json = Json { ignoreUnknownKeys = true }

        public fun decode(text: String): MediaCatalog? = runCatching {
            val root = json.parseToJsonElement(text).jsonObject
            val schemaVersion = root.getValue("schema_version").jsonPrimitive.int
            if (schemaVersion != SUPPORTED_SCHEMA_VERSION) return null
            val media = (root["media"] as? JsonObject).orEmpty().mapNotNull { (key, value) ->
                runCatching { key to json.decodeFromJsonElement(MediaEntry.serializer(), value) }.getOrNull()
            }.toMap()
            MediaCatalog(
                schemaVersion,
                root.getValue("project").jsonPrimitive.content,
                root.getValue("version").jsonPrimitive.int,
                root.getValue("stage").jsonPrimitive.content,
                root.getValue("base_url").jsonPrimitive.content,
                media,
            )
        }.getOrNull()
    }
}

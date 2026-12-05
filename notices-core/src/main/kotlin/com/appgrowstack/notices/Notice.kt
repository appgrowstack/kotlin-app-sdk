package com.appgrowstack.notices

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonClassDiscriminator

@Serializable(with = NoticeKind.Wire::class)
public enum class NoticeKind(public val wire: String) {
    ANNOUNCEMENT("announcement"), FEATURE("feature"), MAINTENANCE("maintenance"), SUPPORT_REPLY("support_reply");

    public companion object {
        public fun of(wire: String): NoticeKind = entries.firstOrNull { it.wire == wire } ?: ANNOUNCEMENT
    }

    internal object Wire : KSerializer<NoticeKind> {
        override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("NoticeKind", PrimitiveKind.STRING)
        override fun serialize(encoder: Encoder, value: NoticeKind): Unit = encoder.encodeString(value.wire)
        override fun deserialize(decoder: Decoder): NoticeKind = of(decoder.decodeString())
    }
}

@Serializable(with = NoticeImportance.Wire::class)
public enum class NoticeImportance(public val wire: String) {
    NORMAL("normal"), IMPORTANT("important");

    public companion object {
        public fun of(wire: String): NoticeImportance = entries.firstOrNull { it.wire == wire } ?: NORMAL
    }

    internal object Wire : KSerializer<NoticeImportance> {
        override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("NoticeImportance", PrimitiveKind.STRING)
        override fun serialize(encoder: Encoder, value: NoticeImportance): Unit = encoder.encodeString(value.wire)
        override fun deserialize(decoder: Decoder): NoticeImportance = of(decoder.decodeString())
    }
}

@Serializable
public data class NoticeImage(
    val url: String,
    val width: Int,
    val height: Int,
    val alt: String? = null,
) {
    public val aspectRatio: Float get() = if (height > 0) width.toFloat() / height else 16f / 9f
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("kind")
public sealed interface NoticeLink {
    public val label: String?
    public val kindName: String

    @Serializable
    @SerialName("route")
    public data class Route(val route: String, override val label: String? = null) : NoticeLink {
        override val kindName: String get() = "route"
    }

    @Serializable
    @SerialName("url")
    public data class Url(val url: String, override val label: String? = null) : NoticeLink {
        override val kindName: String get() = "url"
    }
}

@Serializable
public data class Notice(
    val id: String,
    val kind: NoticeKind,
    val importance: NoticeImportance = NoticeImportance.NORMAL,
    val title: String,
    val body: String,
    val image: NoticeImage? = null,
    val link: NoticeLink? = null,
    @SerialName("published_at") val publishedAt: Long,
    @SerialName("ends_at") val endsAt: Long,
    val read: Boolean = false,
)

@Serializable
public data class NoticeFeed(
    val notices: List<Notice> = emptyList(),
    val unread: Int = notices.count { !it.read },
    val card: String? = null,
) {
    public companion object {
        public val EMPTY: NoticeFeed = NoticeFeed()

        internal val json: Json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

        public fun decode(text: String): NoticeFeed = json.decodeFromString(serializer(), text)
    }

    public fun encode(): String = json.encodeToString(serializer(), this)
}

public object NoticeRoute {
    public const val PREFIX: String = "notices/"

    public fun noticeId(route: String): String? {
        if (!route.startsWith(PREFIX)) return null
        val id = route.removePrefix(PREFIX)
        return id.takeIf { it.isNotEmpty() && '/' !in it }
    }
}

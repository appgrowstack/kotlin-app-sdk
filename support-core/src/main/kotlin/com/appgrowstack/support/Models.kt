package com.appgrowstack.support

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

@Serializable
public enum class SupportCategory(public val wire: String) {
    @SerialName("bug") BUG("bug"),
    @SerialName("billing") BILLING("billing"),
    @SerialName("account") ACCOUNT("account"),
    @SerialName("question") QUESTION("question"),
    @SerialName("request") REQUEST("request"),
    @SerialName("other") OTHER("other"),
}

@Serializable
public enum class SupportTicketStatus {
    @SerialName("waiting") WAITING,
    @SerialName("answered") ANSWERED,
    @SerialName("resolved") RESOLVED,
}

@Serializable(with = SupportValue.Serializer::class)
public sealed class SupportValue {
    public data class Text(val value: String) : SupportValue()
    public data class Integer(val value: Long) : SupportValue()
    public data class Decimal(val value: Double) : SupportValue()
    public data class Flag(val value: Boolean) : SupportValue()

    public companion object {
        public fun of(value: String): SupportValue = Text(value)
        public fun of(value: Long): SupportValue = Integer(value)
        public fun of(value: Int): SupportValue = Integer(value.toLong())
        public fun of(value: Double): SupportValue = Decimal(value)
        public fun of(value: Boolean): SupportValue = Flag(value)
    }

    public object Serializer : KSerializer<SupportValue> {
        override val descriptor: SerialDescriptor = JsonElement.serializer().descriptor

        override fun serialize(encoder: Encoder, value: SupportValue) {
            val json = encoder as? JsonEncoder ?: error("SupportValue is JSON only")
            json.encodeJsonElement(
                when (value) {
                    is Text -> JsonPrimitive(value.value.take(200))
                    is Integer -> JsonPrimitive(value.value)
                    is Decimal -> JsonPrimitive(value.value)
                    is Flag -> JsonPrimitive(value.value)
                },
            )
        }

        override fun deserialize(decoder: Decoder): SupportValue {
            val json = decoder as? JsonDecoder ?: error("SupportValue is JSON only")
            val element = json.decodeJsonElement() as? JsonPrimitive ?: error("SupportValue is a number, string or boolean")
            if (element.isString) return Text(element.content)
            element.booleanOrNull?.let { return Flag(it) }
            element.longOrNull?.let { return Integer(it) }
            element.doubleOrNull?.let { return Decimal(it) }
            return Text(element.content)
        }
    }
}

@Serializable
public data class SupportRecentEvent(
    val name: String,
    val at: Long,
    val props: Map<String, SupportValue> = emptyMap(),
)

@Serializable
public data class SupportCampaignShown(
    val campaign: String,
    @SerialName("set_version") val setVersion: Int,
    val at: Long,
)

@Serializable
public data class HelpArticle(
    val slug: String,
    val lang: String,
    val title: String,
    val summary: String,
    val url: String,
    val tags: List<String> = emptyList(),
    @SerialName("updated_at") val updatedAt: Long,
) {
    public val id: String get() = "$slug/$lang"
}

@Serializable
public data class SupportMessage(
    val id: String,
    val from: Author,
    val body: String,
    val at: Long,
) {
    @Serializable
    public enum class Author {
        @SerialName("user") USER,
        @SerialName("support") SUPPORT,
    }
}

@Serializable
public data class SupportTicket(
    @SerialName("ticket_id") val id: String,
    val status: SupportTicketStatus,
    val subject: String? = null,
    @SerialName("created_at") val createdAt: Long,
    @SerialName("updated_at") val updatedAt: Long,
    val messages: List<SupportMessage>,
) {
    public val latestReply: SupportMessage? get() = messages.lastOrNull { it.from == SupportMessage.Author.SUPPORT }
}

@Serializable
public data class SupportAttachment(
    val id: String,
    @SerialName("content_type") val contentType: String,
    val bytes: Int,
    val at: Long,
)

public data class SupportRequest(
    val category: SupportCategory,
    val subject: String? = null,
    val body: String,
    val email: String? = null,
    val images: List<SupportImage> = emptyList(),
)

public class SupportImage(public val data: ByteArray, public val contentType: String) {
    public companion object {
        public const val MAX_BYTES: Int = 5_000_000
    }

    override fun equals(other: Any?): Boolean = other is SupportImage && other.contentType == contentType && other.data.contentEquals(data)
    override fun hashCode(): Int = 31 * data.contentHashCode() + contentType.hashCode()
}

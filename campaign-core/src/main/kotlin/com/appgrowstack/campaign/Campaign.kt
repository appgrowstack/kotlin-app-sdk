package com.appgrowstack.campaign

import com.appgrowstack.rules.AppVersion
import com.appgrowstack.rules.AppVersionRange
import com.appgrowstack.rules.RuleCondition
import com.appgrowstack.experiment.ExperimentBuckets
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.OffsetDateTime

public data class ObservedEvent(val name: String, val props: Map<String, CampaignValue> = emptyMap())

@Serializable(with = CampaignImage.Serializer::class)
public sealed interface CampaignImage {
    public data class Asset(val name: String) : CampaignImage
    public data class Url(val url: String, val width: Int, val height: Int) : CampaignImage

    public fun toJson(): JsonObject = when (this) {
        is Asset -> JsonObject(mapOf("asset" to JsonPrimitive(name)))
        is Url -> JsonObject(mapOf("url" to JsonPrimitive(url), "width" to JsonPrimitive(width), "height" to JsonPrimitive(height)))
    }

    public companion object {
        public fun fromJson(json: JsonElement?): CampaignImage? {
            val obj = json as? JsonObject ?: return null
            if (obj.keys == setOf("asset")) {
                val name = (obj["asset"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
                return if (CampaignNames.isName(name)) Asset(name) else null
            }
            if (obj.keys != setOf("url", "width", "height")) return null
            val url = (obj["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val width = (obj["width"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: return null
            val height = (obj["height"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: return null
            if (!CampaignNames.isHttpsUrl(url) || width < 1 || height < 1) return null
            return Url(url, width, height)
        }
    }

    public object Serializer : KSerializer<CampaignImage> {
        override val descriptor: SerialDescriptor = JsonObject.serializer().descriptor
        override fun serialize(encoder: Encoder, value: CampaignImage) {
            (encoder as JsonEncoder).encodeJsonElement(value.toJson())
        }
        override fun deserialize(decoder: Decoder): CampaignImage {
            val element = (decoder as JsonDecoder).decodeJsonElement()
            return fromJson(element) ?: throw IllegalArgumentException("not a campaign image: $element")
        }
    }
}

public sealed interface CampaignResolvedValue {
    public data class Text(val value: String) : CampaignResolvedValue
    public data class Image(val value: CampaignImage) : CampaignResolvedValue
    public data class IntValue(val value: Long) : CampaignResolvedValue
    public data class BoolValue(val value: Boolean) : CampaignResolvedValue
    public data class StringValue(val value: String) : CampaignResolvedValue

    public fun toJson(): JsonElement = when (this) {
        is Text -> JsonPrimitive(value)
        is Image -> value.toJson()
        is IntValue -> JsonPrimitive(value)
        is BoolValue -> JsonPrimitive(value)
        is StringValue -> JsonPrimitive(value)
    }
}

public enum class CampaignType(public val code: String) {
    TRIAL_OFFER("trial_offer"), REVIEW_ASK("review_ask"), CROSS_PROMO("cross_promo"), SURVEY("survey"), CUSTOM("custom"),

    SCREEN("screen");

    public companion object {
        public fun of(code: String): CampaignType? = entries.firstOrNull { it.code == code }
    }
}

public data class CampaignTrigger(
    val id: String,
    val event: String,
    val condition: RuleCondition?,
    val waitSeconds: Int,
    val count: CampaignTriggerCount? = null,
    val delaySeconds: Int = 0,
    val whereJson: String = "null",
)

public data class CampaignTriggerCount(val op: Op, val value: Int, val withinDays: Int?) {
    public enum class Op(public val code: String) { EQ("eq"), GTE("gte"), LTE("lte") }

    public fun passes(got: Long): Boolean = when (op) {
        Op.EQ -> got == value.toLong()
        Op.GTE -> got >= value
        Op.LTE -> got <= value
    }
}

public data class CampaignLimits(
    val maxShown: Int,
    val maxPerAppVersion: Int?,
    val minHoursBetween: Double,
    val afterDismissDays: Double,
    val afterActionDays: Double?,
    val notAfterInLaunch: List<CampaignLaunchEvent> = emptyList(),
)

public data class CampaignLaunchEvent(
    val event: String,
    val condition: RuleCondition?,
)

public sealed interface CampaignTap {
    public data class Action(val name: String, val arguments: Map<String, CampaignValue>) : CampaignTap
    public data class Link(val url: String) : CampaignTap
}

public data class Campaign(
    val id: String,
    val type: CampaignType,
    val status: String,
    val title: String,
    val priority: Int,
    val platforms: List<String>,
    val appVersion: Map<String, AppVersionRange>,
    val channels: List<String>,
    val startsAt: Long?,
    val endsAt: Long?,
    val triggers: List<CampaignTrigger>,
    val audience: RuleCondition?,
    val limits: CampaignLimits,
    val layer: String,
    val holdout: ExperimentBuckets?,
    val placement: String,
    val values: Map<String, JsonElement>,
    val textKey: String?,
    val onTap: CampaignTap,
    val screen: CampaignScreenSpec? = null,
)

public data class CampaignPolicy(
    val maxPerSession: Int = 1,
    val maxPerDay: Int = 1,
    val cacheHours: Double = 72.0,
    val globalHoldout: Boolean = false,
    val minMinutesBetween: Int = 10,
)

public data class CampaignTarget(val name: String, val ascAppId: String?, val playPackage: String?)

public data class CampaignSet(
    val project: String,
    val version: Int,
    val policy: CampaignPolicy,
    val targets: Map<String, CampaignTarget>,
    val campaigns: List<Campaign>,
    val releases: Map<String, List<CampaignRelease>> = emptyMap(),
    val screens: Map<String, CampaignScreen> = emptyMap(),
    val pricing: List<CampaignPriceTier> = emptyList(),
    val catalog: JsonObject? = null,
    val legal: CampaignLegal? = null,
    val placements: Map<String, CampaignSetPlacement> = emptyMap(),
    val offers: List<CampaignTimedOffer> = emptyList(),
)

public data class CampaignRelease(val version: AppVersion, val releasedAt: Long, val halted: Boolean)

public data class CampaignContext(
    val appVersion: String,
    val build: String,
    val channel: String,
    val lang: String,
    val region: String,
    val timeZone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    val internalDevice: Boolean = false,
    val platform: String = "android",
    val firstSeenAt: Long? = null,
    val assignmentSource: String? = null,
    val assignmentId: String? = null,
)

internal object CampaignNames {
    private val name = Regex("^[a-z0-9_]{1,40}$")
    private val campaignId = Regex("^[a-z0-9-]{3,40}$")
    private val paramKey = Regex("^[a-z0-9_]{1,40}(\\.[a-z0-9_]{1,40}){0,3}$")
    private val eventName = Regex("^[a-z][a-z0-9_]{0,63}$")
    private val httpsUrl = Regex("^https://[^\\s]+$")

    fun isName(text: String) = name.matches(text)
    fun isCampaignId(text: String) = campaignId.matches(text)
    fun isParamKey(text: String) = paramKey.matches(text)
    fun isEventName(text: String) = eventName.matches(text)
    fun isHttpsUrl(text: String) = text.length <= 2048 && httpsUrl.matches(text)
}

public object CampaignTime {
    public fun parse(text: String): Long? = try {
        OffsetDateTime.parse(text).toInstant().toEpochMilli()
    } catch (_: Exception) {
        null
    }
}

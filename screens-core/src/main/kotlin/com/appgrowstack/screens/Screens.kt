package com.appgrowstack.screens

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

public object ScreensSdk {
    public const val NAME: String = "kotlin-app-screens"
    public const val VERSION: String = "0.12.6"
}

public enum class ScreenKind(public val wire: String) {
    PAYWALL("paywall"), FULLSCREEN("fullscreen"), SHEET("sheet"), MODAL("modal"), CARD("card"), BANNER("banner");

    public val isInline: Boolean get() = this == CARD || this == BANNER

    public val needsCloseButton: Boolean get() = this == PAYWALL || this == FULLSCREEN

    public companion object {
        public fun of(wire: String): ScreenKind? = entries.firstOrNull { it.wire == wire }
    }
}

public enum class ScreenPresentationStyle(public val wire: String) {
    FULL("full"), SHEET("sheet");

    public companion object {
        public fun of(wire: String): ScreenPresentationStyle = entries.firstOrNull { it.wire == wire } ?: FULL
    }
}

public data class ScreenHeight(val min: Double, val max: Double)

public data class ScreenPlacement(
    val name: String,
    val kinds: Set<ScreenKind>,
    val facts: Set<String> = emptySet(),
    val inlineHeight: ScreenHeight? = null,
) {
    val inline: Boolean get() = inlineHeight != null
}

public data class ScreenBundleRef(
    val id: String,
    val sha256: String,
    val kind: ScreenKind,
    val scriptSha256: String,
    val fallback: String = APP,
    val minHost: String? = null,
    val facts: List<String> = emptyList(),
    val swipeToDismiss: Boolean = true,
    val presentation: ScreenPresentationStyle = ScreenPresentationStyle.FULL,
) {
    val presentsAsSheet: Boolean
        get() = kind == ScreenKind.SHEET || (kind.needsCloseButton && presentation == ScreenPresentationStyle.SHEET)

    public companion object {
        public const val APP: String = "app"
    }
}

public sealed interface ScreenDecision {
    public data class Show(
        val campaign: String,
        val screen: ScreenBundleRef,
        val screens: Map<String, ScreenBundleRef>,
        val setVersion: Int,
        val priceTier: String? = null,
        val offering: String? = null,
        val params: List<String> = emptyList(),
    ) : ScreenDecision

    public data class Skip(val reason: String) : ScreenDecision
}

public interface ScreenDecider {
    public suspend fun decide(placement: String): ScreenDecision
    public suspend fun shown(decision: ScreenDecision.Show): List<ScreenEvent> = emptyList()
    public suspend fun closed(campaign: String, purchased: Boolean) {}
}

public data class ScreenPricingPhase(
    val formattedPrice: String,
    val priceAmountMicros: Long,
    val billingPeriod: String,
    val billingCycleCount: Int,
    val recurrenceMode: Int,
) {
    public companion object {
        public const val INFINITE_RECURRING: Int = 1
        public const val FINITE_RECURRING: Int = 2
        public const val NON_RECURRING: Int = 3
    }
}

public data class ScreenIntroOffer(
    val price: String,
    val period: String,
    val periodCount: Int,
    val cycles: Int,
    val paymentMode: String,
    val renewalPrice: String,
) {
    public fun toJson(): JsonObject = JsonObject(buildMap {
        put("price", JsonPrimitive(price))
        put("period", JsonPrimitive(period))
        put("period_count", JsonPrimitive(periodCount))
        put("cycles", JsonPrimitive(cycles))
        put("payment_mode", JsonPrimitive(paymentMode))
        put("renewal_price", JsonPrimitive(renewalPrice))
    })

    public companion object {
        public const val FREE_TRIAL: String = "free_trial"
        public const val PAY_UP_FRONT: String = "pay_up_front"
        public const val PAY_AS_YOU_GO: String = "pay_as_you_go"

        private val isoPeriod = Regex("^P(\\d+)([DWMY])$")

        public fun fromPricingPhases(phases: List<ScreenPricingPhase>): ScreenIntroOffer? {
            if (phases.size < 2) return null
            val intro = phases.first()
            val renewal = phases.last()
            if (renewal.recurrenceMode != ScreenPricingPhase.INFINITE_RECURRING) return null
            val (count, unit) = isoPeriod.find(intro.billingPeriod)?.destructured ?: return null
            val cycles = maxOf(1, intro.billingCycleCount)
            return ScreenIntroOffer(
                price = intro.formattedPrice,
                period = when (unit) { "D" -> "day"; "W" -> "week"; "M" -> "month"; else -> "year" },
                periodCount = count.toInt().coerceAtLeast(1),
                cycles = cycles,
                paymentMode = when {
                    intro.priceAmountMicros == 0L -> FREE_TRIAL
                    intro.recurrenceMode == ScreenPricingPhase.NON_RECURRING || cycles == 1 -> PAY_UP_FRONT
                    else -> PAY_AS_YOU_GO
                },
                renewalPrice = renewal.formattedPrice,
            )
        }
    }
}

public data class ScreenCommitment(
    val packageId: String,
    val price: String,
    val installments: Int,
    val totalPrice: String,
) {
    public fun toJson(): JsonObject = JsonObject(buildMap {
        put("package_id", JsonPrimitive(packageId))
        put("price", JsonPrimitive(price))
        put("period", JsonPrimitive("month"))
        put("installments", JsonPrimitive(installments.coerceAtLeast(1)))
        put("total_price", JsonPrimitive(totalPrice))
    })
}

public data class ScreenProduct(
    val packageId: String,
    val productId: String,
    val price: String,
    val period: String,
    val hasIntroOffer: Boolean = false,
    val pricePerMonth: String? = null,
    val introOffer: ScreenIntroOffer? = null,
    val commitment: ScreenCommitment? = null,
) {
    public val planPeriod: String get() = when (period) {
        "year" -> "yearly"
        "month" -> "monthly"
        "week" -> "weekly"
        else -> "lifetime"
    }

    public fun toJson(): JsonObject = JsonObject(buildMap {
        put("package_id", JsonPrimitive(packageId))
        put("product_id", JsonPrimitive(productId))
        put("price", JsonPrimitive(price))
        pricePerMonth?.let { put("price_per_month", JsonPrimitive(it)) }
        put("period", JsonPrimitive(period))
        put("has_intro_offer", JsonPrimitive(hasIntroOffer))
        introOffer?.let { put("intro_offer", it.toJson()) }
        commitment?.let { put("commitment", it.toJson()) }
    })
}

public enum class ScreenPurchaseResult(public val wire: String) { PURCHASED("purchased"), CANCELLED("cancelled"), PENDING("pending"), FAILED("failed") }

public enum class ScreenRestoreResult(public val wire: String) { RESTORED("restored"), NOTHING("nothing"), FAILED("failed") }

public interface ScreenStore {
    public suspend fun products(offering: String?): List<ScreenProduct>
    public suspend fun purchase(product: ScreenProduct): ScreenPurchaseResult
    public suspend fun restore(): ScreenRestoreResult
}

public enum class ScreenResult(public val wire: String) { PURCHASED("purchased"), CLOSED("closed"), SKIPPED("skipped") }

public enum class ScreenCloseHow(public val wire: String) {
    CLOSE_BUTTON("close_button"), SWIPE("swipe"), ACTION("action"), PURCHASED("purchased");

    internal val paywallVia: String get() = when (this) {
        CLOSE_BUTTON -> "close_button"
        SWIPE -> "swipe_down"
        ACTION -> "later"
        PURCHASED -> "auto"
    }
}

public enum class ScreenFailure(public val wire: String) {
    HOST_TOO_OLD("host_too_old"), BUNDLE_MISSING("bundle_missing"), HASH_MISMATCH("hash_mismatch"), TIMEOUT("timeout"), BRIDGE_ERROR("bridge_error"),
}

public enum class ScreenArgType(public val wire: String) {
    STRING("string"), INT("int"), NUMBER("number"), BOOL("bool");

    public companion object {
        public fun of(wire: String): ScreenArgType? = entries.firstOrNull { it.wire == wire }
    }
}

public data class ScreenActionArg(val type: ScreenArgType, val required: Boolean)

public data class ScreenAction(val args: Map<String, ScreenActionArg> = emptyMap())

public data class ScreenEvent(val name: String, val params: JsonObject)

public object ScreenHostRules {
    public const val CONTENT_SECURITY_POLICY: String =
        "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src data: blob:; media-src data: blob:; font-src data:"

    public const val READY_TIMEOUT_MILLIS: Long = 1_500

    public val HAPTICS: Set<String> = setOf("selection", "success", "light")

    public const val TRACK_PROPS: Int = 5
    public const val TRACK_VALUE_BYTES: Int = 64
    public val TRACK_RESERVED: Set<String> = setOf("screen", "action")
    public val TRACK_NAME: Regex = Regex("^[a-z0-9_]{1,40}$")

    private val SCRIPT_SHA256 = Regex("^[A-Za-z0-9+/]{43}=$")

    public fun contentSecurityPolicy(scriptSha256: String): String {
        require(SCRIPT_SHA256.matches(scriptSha256)) { "script_sha256" }
        return CONTENT_SECURITY_POLICY.replace("script-src 'self'", "script-src 'self' 'sha256-$scriptSha256'")
    }

    public fun hostFits(minHost: String?, host: String = ScreensSdk.VERSION): Boolean {
        if (minHost == null) return true
        val want = version(minHost) ?: return false
        val have = version(host) ?: return false
        for (i in 0 until 3) if (have[i] != want[i]) return have[i] > want[i]
        return true
    }

    private fun version(text: String): List<Int>? {
        val parts = text.substringBefore('-').split('.')
        if (parts.size !in 1..3) return null
        val numbers = parts.map { p -> p.toIntOrNull()?.takeIf { it >= 0 && p.all(Char::isDigit) } ?: return null }
        return numbers + List(3 - numbers.size) { 0 }
    }
}

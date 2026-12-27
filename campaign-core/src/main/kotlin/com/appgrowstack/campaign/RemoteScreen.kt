package com.appgrowstack.campaign

import com.appgrowstack.purchases.PurchaseIntroOffer
import com.appgrowstack.purchases.PurchaseOption
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePlan
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import kotlin.math.pow

public enum class RemoteScreenKind(public val wire: String) {
    PAYWALL("paywall"), FULLSCREEN("fullscreen"), SHEET("sheet"), MODAL("modal"), CARD("card"), BANNER("banner");

    public val isInline: Boolean get() = this == CARD || this == BANNER

    public val needsCloseButton: Boolean get() = this == PAYWALL || this == FULLSCREEN

    public companion object {
        public fun of(wire: String): RemoteScreenKind? = entries.firstOrNull { it.wire == wire }
    }
}

public enum class RemoteScreenPresentation(public val wire: String) {
    FULL("full"), SHEET("sheet"), OVERLAY("overlay");

    public companion object {
        public fun of(wire: String): RemoteScreenPresentation = entries.firstOrNull { it.wire == wire } ?: FULL
    }
}

public enum class RemoteScreenClose(public val wire: String) {
    START("start"), END("end");

    public enum class Corner { TOP_LEFT, TOP_RIGHT }

    public companion object {
        public val RIGHT_TO_LEFT_LANGS: Set<String> = setOf("ar", "ur", "fa", "he", "iw", "ps", "sd", "ug", "yi", "dv", "ckb")

        public fun of(wire: String?): RemoteScreenClose? = entries.firstOrNull { it.wire == wire }

        public fun isRightToLeft(lang: String): Boolean = lang.lowercase().split('-', '_').first() in RIGHT_TO_LEFT_LANGS

        public fun corner(close: RemoteScreenClose?, lang: String): Corner {
            if (close == null) return Corner.TOP_RIGHT
            return if ((close == START) != isRightToLeft(lang)) Corner.TOP_LEFT else Corner.TOP_RIGHT
        }
    }
}

public data class RemoteScreenSpec(
    val id: String,
    val sha256: String,
    val kind: RemoteScreenKind,
    val scriptSha256: String,
    val fallback: String = SKIP,
    val minHost: String? = null,
    val facts: List<String> = emptyList(),
    val swipeToDismiss: Boolean = true,
    val presentation: RemoteScreenPresentation = RemoteScreenPresentation.FULL,
    val close: RemoteScreenClose? = null,
    val dismissAfterSeconds: Int = DISMISS_AFTER_SECONDS,
    val surface: AiSurfaceSpec? = null,
) {
    val presentsAsSheet: Boolean
        get() = kind == RemoteScreenKind.SHEET || (kind.needsCloseButton && presentation == RemoteScreenPresentation.SHEET)

    val isOverlay: Boolean get() = kind == RemoteScreenKind.BANNER && presentation == RemoteScreenPresentation.OVERLAY

    val isInline: Boolean get() = kind.isInline && !isOverlay

    public fun inlineHeight(range: ClosedFloatingPointRange<Double>, textScale: Double): ClosedFloatingPointRange<Double> =
        if (surface == null) range else range.start..range.endInclusive * textScale.coerceAtLeast(1.0).pow(2)

    public companion object {
        public const val SKIP: String = "skip"
        public const val DISMISS_AFTER_SECONDS: Int = 6
    }
}

public data class RemoteScreenRequest(
    val screen: RemoteScreenSpec,
    val screens: Map<String, RemoteScreenSpec> = emptyMap(),
    val placement: String,
    val source: String? = null,
    val campaign: String? = null,
    val priceTier: String? = null,
    val offering: String? = null,
    val setVersion: Int = 0,
    val assignmentSource: String? = null,
    val facts: Map<String, JsonPrimitive> = emptyMap(),
    val inlineHeight: ClosedFloatingPointRange<Double>? = null,
    val paywall: RemoteScreenPaywallContext? = null,
    internal val person: RemoteScreenPerson? = null,
    internal val replacesShown: Boolean = false,
) {
    val showsCloseButton: Boolean get() = paywall?.closeButton ?: true

    internal fun updated(facts: Map<String, JsonPrimitive>, offer: RemoteScreenOffer?, closeButton: Boolean): RemoteScreenRequest {
        return copy(facts = facts, paywall = paywall?.copy(offer = offer, closeButton = closeButton))
    }
}

public data class RemoteScreenPaywallContext(
    val gate: PaywallGate = PaywallGate.NONE,
    val closeButtonSetting: PaywallCloseButton = PaywallCloseButton.ALWAYS,
    val closeButton: Boolean = true,
    val flowStep: String? = null,
    val step: RemoteScreenFlowStep? = null,
    val purchaseOption: PurchaseOption? = null,
    val offer: RemoteScreenOffer? = null,
)

public data class RemoteScreenIntroOffer(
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
        public fun of(offer: PurchaseIntroOffer): RemoteScreenIntroOffer = RemoteScreenIntroOffer(
            price = offer.price,
            period = offer.period.unit.wire,
            periodCount = offer.periodCount.coerceAtLeast(1),
            cycles = offer.cycles.coerceAtLeast(1),
            paymentMode = offer.paymentMode.wire,
            renewalPrice = offer.renewalPrice,
        )
    }
}

public data class RemoteScreenCommitment(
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

public data class RemoteScreenPassLength(val unit: String, val count: Int) {
    public val days: Int get() = count.coerceAtLeast(1) * when (unit) {
        "week" -> 7
        "month" -> 30
        "year" -> 365
        else -> 1
    }

    public fun toJson(): JsonObject = JsonObject(mapOf("unit" to JsonPrimitive(unit), "count" to JsonPrimitive(count.coerceAtLeast(1))))

    public companion object {
        public val UNITS: Set<String> = setOf("day", "week", "month", "year")
    }
}

public data class RemoteScreenProduct(
    val packageId: String,
    val productId: String,
    val price: String,
    val period: String,
    val hasIntroOffer: Boolean = false,
    val pricePerMonth: String? = null,
    val introOffer: RemoteScreenIntroOffer? = null,
    val commitment: RemoteScreenCommitment? = null,
    val pricePerDay: String? = null,
    val passLength: RemoteScreenPassLength? = null,
    val priceAmountMicros: Long? = null,
    val currencyCode: String? = null,
) {
    public val planPeriod: String get() = when (period) {
        "year" -> "yearly"
        "month" -> "monthly"
        "week" -> "weekly"
        PASS -> PASS
        else -> "lifetime"
    }

    public val days: Int? get() = when (period) {
        "year" -> 365
        "month" -> 30
        "week" -> 7
        PASS -> passLength?.days
        else -> null
    }

    public fun toJson(): JsonObject = JsonObject(buildMap {
        put("package_id", JsonPrimitive(packageId))
        put("product_id", JsonPrimitive(productId))
        put("price", JsonPrimitive(price))
        pricePerMonth?.let { put("price_per_month", JsonPrimitive(it)) }
        pricePerDay?.let { put("price_per_day", JsonPrimitive(it)) }
        if (priceAmountMicros != null && priceAmountMicros >= 0 && currencyCode != null && CURRENCY.matches(currencyCode)) {
            put("price_amount_micros", JsonPrimitive(priceAmountMicros))
            put("currency_code", JsonPrimitive(currencyCode))
        }
        put("period", JsonPrimitive(period))
        passLength?.takeIf { period == PASS && it.unit in RemoteScreenPassLength.UNITS }?.let { put("pass_length", it.toJson()) }
        put("has_intro_offer", JsonPrimitive(hasIntroOffer))
        introOffer?.let { put("intro_offer", it.toJson()) }
        commitment?.let { put("commitment", it.toJson()) }
    })

    public fun sells(packageId: String): Boolean = packageId == this.packageId || packageId == commitment?.packageId

    public companion object {
        public const val PASS: String = "pass"

        public fun of(pkg: PurchasePackage, locale: Locale = Locale.getDefault()): RemoteScreenProduct? {
            val period = when (pkg.plan) {
                PurchasePlan.ANNUAL -> "year"
                PurchasePlan.MONTHLY -> "month"
                PurchasePlan.WEEKLY -> "week"
                PurchasePlan.LIFETIME -> "lifetime"
                PurchasePlan.PASS -> PASS
                PurchasePlan.CONSUMABLE -> return null
            }
            val passLength = pkg.passLength?.takeIf { pkg.plan == PurchasePlan.PASS }?.let { RemoteScreenPassLength(it.unit.wire, it.count) }
            val money = pkg.priceAmountMicros >= 0 && CURRENCY.matches(pkg.currencyCode)
            val base = RemoteScreenProduct(
                packageId = pkg.id,
                productId = pkg.productId,
                price = pkg.price,
                period = period,
                hasIntroOffer = pkg.introOffer != null && pkg.introEligible,
                introOffer = pkg.introOffer?.let(RemoteScreenIntroOffer::of),
                commitment = pkg.commitment?.let { RemoteScreenCommitment(it.packageId, it.price, it.installments, it.totalPrice) },
                passLength = passLength,
                priceAmountMicros = pkg.priceAmountMicros.takeIf { money },
                currencyCode = pkg.currencyCode.takeIf { money },
            )
            if (!money) return base
            val amount = pkg.priceAmountMicros * (if (pkg.isCommitment) pkg.commitment?.installments ?: 1 else 1)
            val perMonth = if (period == "year") runCatching { pricePerDay(amount, pkg.currencyCode, 12, locale) }.getOrNull() else null
            val perDay = base.days?.let { days -> runCatching { pricePerDay(amount, pkg.currencyCode, days, locale) }.getOrNull() }
            return base.copy(pricePerMonth = perMonth, pricePerDay = perDay)
        }

        private val CURRENCY = Regex("^[A-Z]{3}$")

        public fun pricePerDay(priceAmountMicros: Long, currencyCode: String, days: Int, locale: Locale = Locale.getDefault()): String {
            val format = NumberFormat.getCurrencyInstance(locale)
            val currency = Currency.getInstance(currencyCode)
            val digits = currency.defaultFractionDigits.coerceAtLeast(0)
            format.currency = currency
            format.minimumFractionDigits = digits
            format.maximumFractionDigits = digits
            return format.format(priceAmountMicros / 1_000_000.0 / days.coerceAtLeast(1))
        }
    }
}

public enum class RemoteScreenResult(public val wire: String) { PURCHASED("purchased"), CLOSED("closed"), SKIPPED("skipped") }

public enum class RemoteScreenCloseHow(public val wire: String) {
    CLOSE_BUTTON("close_button"), SWIPE("swipe"), ACTION("action"), PURCHASED("purchased");

    internal val paywallVia: String get() = when (this) {
        CLOSE_BUTTON -> "close_button"
        SWIPE -> "swipe_down"
        ACTION -> "later"
        PURCHASED -> "auto"
    }

    internal val dismissal: CampaignDismissal? get() = when (this) {
        CLOSE_BUTTON -> CampaignDismissal.CLOSE_BUTTON
        SWIPE -> CampaignDismissal.SWIPE_DOWN
        ACTION -> CampaignDismissal.SECONDARY
        PURCHASED -> null
    }

    internal val screenPaywallVia: CampaignPaywallVia get() = when (this) {
        CLOSE_BUTTON -> CampaignPaywallVia.CLOSE_BUTTON
        SWIPE -> CampaignPaywallVia.SWIPE_DOWN
        ACTION -> CampaignPaywallVia.LATER
        PURCHASED -> CampaignPaywallVia.AUTO
    }
}

public enum class RemoteScreenFailure(public val wire: String) {
    HOST_TOO_OLD("host_too_old"), BUNDLE_MISSING("bundle_missing"), HASH_MISMATCH("hash_mismatch"), TIMEOUT("timeout"), BRIDGE_ERROR("bridge_error"), NO_PRODUCTS("no_products"),
}

public data class RemoteScreenActionArg(val kind: Kind, val required: Boolean) {
    public enum class Kind(public val wire: String) {
        STRING("string"), INT("int"), NUMBER("number"), BOOL("bool");

        public companion object {
            public fun of(wire: String): Kind? = entries.firstOrNull { it.wire == wire }
        }
    }
}

public data class RemoteScreenAppAction(val args: Map<String, RemoteScreenActionArg> = emptyMap())

public data class RemoteScreenApply(val name: String, val args: JsonObject, val before: JsonObject = JsonObject(emptyMap()), val tap: Int = 1)

public enum class RemoteScreenApplyResult(public val wire: String) { DONE("done"), REFUSED("refused"), FAILED("failed") }

public data class RemoteScreenEvent(val name: String, val params: JsonObject)

public object RemoteScreenHostRules {
    public const val CONTENT_SECURITY_POLICY: String =
        "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src data: blob:; media-src data: blob:; font-src data:"

    public const val READY_TIMEOUT_MILLIS: Long = 3_000
    internal const val ANSWERING_MILLIS: Long = 30 * 60_000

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

    public fun hostFits(minHost: String?, host: String = CampaignSdk.VERSION): Boolean {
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

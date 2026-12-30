package com.appgrowstack.purchases

import kotlinx.coroutines.flow.Flow
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneOffset
import java.util.Currency
import java.util.Locale

public object PurchasesSdk {
    public const val NAME: String = "kotlin-app-purchases"
    public const val VERSION: String = "0.41.0"
}

@JvmInline
public value class OfferingID(public val value: String) {
    override fun toString(): String = value

    public companion object {
        public val DEFAULT: OfferingID = OfferingID("default")
        public val NAME: Regex = Regex("[a-z][a-z0-9_]{0,39}")
    }
}

public enum class PurchasePlan(public val wire: String) {
    ANNUAL("annual"), MONTHLY("monthly"), WEEKLY("weekly"), LIFETIME("lifetime"), PASS("pass"), CONSUMABLE("consumable");

    internal val needsKnownEnd: Boolean get() = this == PASS || this == CONSUMABLE

    public companion object {
        public fun of(wire: String): PurchasePlan? = entries.firstOrNull { it.wire == wire }
    }
}

public enum class PurchasePeriodUnit(public val wire: String) {
    DAY("day"), WEEK("week"), MONTH("month"), YEAR("year");

    public companion object {
        public fun of(wire: String): PurchasePeriodUnit? = entries.firstOrNull { it.wire == wire }
    }
}

public data class PurchasePeriod(val unit: PurchasePeriodUnit, val count: Int) {
    public fun end(start: Instant): Instant {
        val from = start.atOffset(ZoneOffset.UTC)
        return when (unit) {
            PurchasePeriodUnit.DAY -> from.plusDays(count.toLong())
            PurchasePeriodUnit.WEEK -> from.plusWeeks(count.toLong())
            PurchasePeriodUnit.MONTH -> from.plusMonths(count.toLong())
            PurchasePeriodUnit.YEAR -> from.plusYears(count.toLong())
        }.toInstant()
    }

    public companion object {
        private val ISO = Regex("^P(\\d+)([DWMY])$")

        public fun iso8601(text: String): PurchasePeriod? {
            val (count, unit) = ISO.find(text)?.destructured ?: return null
            val value = count.toIntOrNull()?.takeIf { it >= 1 } ?: return null
            return PurchasePeriod(
                when (unit) {
                    "D" -> PurchasePeriodUnit.DAY
                    "W" -> PurchasePeriodUnit.WEEK
                    "M" -> PurchasePeriodUnit.MONTH
                    else -> PurchasePeriodUnit.YEAR
                },
                value,
            )
        }
    }
}

public enum class PurchasePaymentMode(public val wire: String) {
    FREE_TRIAL("free_trial"), PAY_AS_YOU_GO("pay_as_you_go"), PAY_UP_FRONT("pay_up_front"),
}

public data class PurchaseIntroOffer(
    val price: String,
    val period: PurchasePeriod,
    val periodCount: Int,
    val cycles: Int,
    val paymentMode: PurchasePaymentMode,
    val renewalPrice: String,
    val next: PurchaseIntroOffer? = null,
)

public data class PurchaseCommitment(
    val packageId: String,
    val price: String,
    val priceAmountMicros: Long,
    val installments: Int,
    val totalPrice: String,
) {
    public companion object {
        public const val TWELVE_MONTHS: String = "12mo_commitment"

        public fun of(packageId: String, price: String, priceAmountMicros: Long, currencyCode: String, installments: Int): PurchaseCommitment =
            PurchaseCommitment(packageId, price, priceAmountMicros, installments, money(priceAmountMicros * installments, currencyCode))

        private fun money(micros: Long, currencyCode: String): String {
            val format = NumberFormat.getCurrencyInstance(Locale.getDefault())
            runCatching { Currency.getInstance(currencyCode) }.getOrNull()?.let {
                format.currency = it
                format.maximumFractionDigits = it.defaultFractionDigits.coerceAtLeast(0)
            }
            return format.format(micros / 1_000_000.0)
        }
    }
}

public data class PurchasePackage(
    val id: String,
    val productId: String,
    val plan: PurchasePlan,
    val price: String,
    val priceAmountMicros: Long,
    val currencyCode: String,
    val period: PurchasePeriod? = null,
    val passLength: PurchasePeriod? = null,
    val introOffer: PurchaseIntroOffer? = null,
    val introEligible: Boolean = false,
    val commitment: PurchaseCommitment? = null,
    val basePlan: String? = null,
    val displayName: String? = null,
    val prepaid: Boolean = false,
) {
    public val isCommitment: Boolean get() = id == PurchaseCommitment.TWELVE_MONTHS || id == commitment?.packageId

    public val committed: PurchasePackage?
        get() {
            val plan = commitment ?: return null
            if (isCommitment) return this
            return copy(
                id = plan.packageId, price = plan.price, priceAmountMicros = plan.priceAmountMicros,
                period = PurchasePeriod(PurchasePeriodUnit.MONTH, 1), passLength = null, introOffer = null, introEligible = false,
            )
        }
}

public data class PurchaseOffering(val id: OfferingID, val packages: List<PurchasePackage>) {
    public fun pkg(id: String): PurchasePackage? =
        packages.firstOrNull { it.id == id } ?: packages.firstOrNull { it.commitment?.packageId == id }?.committed
}

public sealed interface PurchaseOption {
    public data class Promotional(val offerId: String) : PurchaseOption
    public data class WinBack(val offerId: String) : PurchaseOption
    public data class PlayOffer(val tag: String) : PurchaseOption
}

public sealed class PurchaseFailure(public val wire: String) : Exception(wire) {
    override fun fillInStackTrace(): Throwable = this

    public data object StoreUnavailable : PurchaseFailure("store_unavailable")

    public data object ProductNotFound : PurchaseFailure("product_not_found")

    public data object NotAllowed : PurchaseFailure("not_allowed")

    public data object Network : PurchaseFailure("network")

    public data object Verification : PurchaseFailure("verification")

    public data object AlreadyOwned : PurchaseFailure("already_owned")


    public data class Store(val code: String) : PurchaseFailure("store")
}

public sealed interface PurchaseOutcome {
    public data class Purchased(val transaction: StoreTransaction) : PurchaseOutcome
    public data object Cancelled : PurchaseOutcome
    public data object Pending : PurchaseOutcome
    public data class Failed(val failure: PurchaseFailure) : PurchaseOutcome
}

public sealed interface RestoreOutcome {
    public data class Restored(val transactions: List<StoreTransaction>) : RestoreOutcome
    public data object NothingToRestore : RestoreOutcome
    public data class Failed(val failure: PurchaseFailure) : RestoreOutcome
}

public enum class PurchaseStore(public val wire: String) {
    APP_STORE("app_store"), PLAY_STORE("play_store");

    public companion object {
        public fun of(wire: String): PurchaseStore? = entries.firstOrNull { it.wire == wire }
    }
}

public data class StoreTransaction(
    val store: PurchaseStore,
    val productId: String,
    val originalId: String,
    val purchasedAt: Instant,
    val expiresAt: Instant? = null,
    val environment: String? = null,
    val signed: String,
    val basePlan: String? = null,
) {
    internal val purchaseId: String get() = listOf(store.wire, productId, originalId).joinToString(":")

    internal val key: String
        get() = listOf(purchaseId, purchasedAt.toEpochMilli(), expiresAt?.toEpochMilli() ?: "").joinToString(":")
}

public data class StoreEntitlement(
    val productId: String,
    val expiresAt: Instant? = null,
    val basePlan: String? = null,
) {
    public companion object {
        public fun strongest(transactions: List<StoreTransaction>, catalog: PurchaseCatalog, now: Instant): StoreEntitlement? =
            catalog.dated(transactions.filter { catalog.owns(it.productId) })
                .filter { it.expiresAt?.isAfter(now) != false }
                .maxWithOrNull(compareBy(nullsLast()) { it.expiresAt })
                ?.let { StoreEntitlement(it.productId, it.expiresAt, it.basePlan) }
    }
}

public interface StorePurchasing {
    public suspend fun offering(id: OfferingID): Result<PurchaseOffering>
    public suspend fun purchase(pkg: PurchasePackage, option: PurchaseOption? = null): PurchaseOutcome
    public suspend fun restore(): RestoreOutcome
    public suspend fun currentTransactions(): List<StoreTransaction>
    public fun transactionUpdates(): Flow<StoreTransaction>
    public suspend fun storeEntitlement(): StoreEntitlement?
    public suspend fun finish(transaction: StoreTransaction) {}
    public suspend fun serverAnswered(answer: ServerEntitlement, unchecked: List<StoreTransaction>) {}
}

public data class PurchasingContext(
    val installId: String,
    val now: () -> Instant,
    val catalog: () -> PurchaseCatalog,
)

public fun interface Purchasing {
    public fun make(context: PurchasingContext): StorePurchasing

    public companion object
}

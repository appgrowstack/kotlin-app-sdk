package com.appgrowstack.purchases.play

import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseCatalogPackage
import com.appgrowstack.purchases.PurchaseCommitment
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseIntroOffer
import com.appgrowstack.purchases.PurchaseOption
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePaymentMode
import com.appgrowstack.purchases.PurchasePeriod
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.StoreTransaction
import java.time.Duration
import java.time.Instant

internal data class PlayPhase(
    val formattedPrice: String,
    val priceAmountMicros: Long,
    val currencyCode: String,
    val billingPeriod: String,
    val billingCycleCount: Int,
    val recurrenceMode: Int,
) {
    companion object {
        const val INFINITE_RECURRING: Int = 1
        const val FINITE_RECURRING: Int = 2
        const val NON_RECURRING: Int = 3
    }
}

internal data class PlayOffer(
    val basePlanId: String,
    val offerId: String?,
    val tags: List<String>,
    val token: String,
    val phases: List<PlayPhase>,
    val installments: Int? = null,
)

internal data class PlayProduct(
    val productId: String,
    val subscription: Boolean,
    val oneTime: PlayPhase? = null,
    val offers: List<PlayOffer> = emptyList(),
    val name: String = "",
)

internal data class PlayPurchase(
    val products: List<String>,
    val token: String,
    val state: Int,
    val purchaseTime: Long,
    val acknowledged: Boolean,
    val suspended: Boolean = false,
    val renews: Boolean = false,
    val updatesTo: List<String> = emptyList(),
    val buyer: PlayBuyer = PlayBuyer(),
) {
    companion object {
        const val UNSPECIFIED: Int = 0
        const val PURCHASED: Int = 1
        const val PENDING: Int = 2
    }
}

internal data class PlayBuyer(val accountId: String? = null, val profileId: String? = null)

internal enum class PlayReplacementMode { WITHOUT_PRORATION, CHARGE_FULL_PRICE }

internal data class PlayReplacement(val token: String, val productId: String, val mode: PlayReplacementMode)

internal data class PlayOrder(
    val productId: String,
    val offerToken: String?,
    val buyer: PlayBuyer,
    val replacement: PlayReplacement? = null,
)

internal object PlayBillingRules {
    const val OK = 0
    const val USER_CANCELED = 1
    const val SERVICE_UNAVAILABLE = 2
    const val BILLING_UNAVAILABLE = 3
    const val ITEM_UNAVAILABLE = 4
    const val DEVELOPER_ERROR = 5
    const val ERROR = 6
    const val ITEM_ALREADY_OWNED = 7
    const val ITEM_NOT_OWNED = 8
    const val NETWORK_ERROR = 12
    const val SERVICE_DISCONNECTED = -1
    const val FEATURE_NOT_SUPPORTED = -2
    const val SERVICE_TIMEOUT = -3

    fun failure(code: Int): PurchaseFailure = when (code) {
        SERVICE_UNAVAILABLE, NETWORK_ERROR, SERVICE_TIMEOUT -> PurchaseFailure.Network
        BILLING_UNAVAILABLE, SERVICE_DISCONNECTED -> PurchaseFailure.StoreUnavailable
        ITEM_UNAVAILABLE -> PurchaseFailure.ProductNotFound
        ITEM_ALREADY_OWNED -> PurchaseFailure.AlreadyOwned
        FEATURE_NOT_SUPPORTED -> PurchaseFailure.NotAllowed
        DEVELOPER_ERROR -> PurchaseFailure.Store("developer_error")
        ITEM_NOT_OWNED -> PurchaseFailure.Store("item_not_owned")
        ERROR -> PurchaseFailure.Store("error")
        else -> PurchaseFailure.Store("code_$code")
    }

    fun launchOutcome(code: Int): PurchaseOutcome? = when (code) {
        OK -> null
        USER_CANCELED -> PurchaseOutcome.Cancelled
        else -> PurchaseOutcome.Failed(failure(code))
    }

    fun basePlanOffer(product: PlayProduct, basePlan: String): PlayOffer? =
        product.offers.firstOrNull { it.basePlanId == basePlan && it.offerId == null }

    fun ownTags(product: PlayProduct, offer: PlayOffer): Set<String> {
        val inherited = basePlanOffer(product, offer.basePlanId)?.tags?.toSet().orEmpty()
        return offer.tags.toSet() - inherited
    }

    fun defaultOffer(product: PlayProduct, basePlan: String): PlayOffer? {
        val developerFree = product.offers
            .filter { it.basePlanId == basePlan && it.offerId != null && ownTags(product, it).isEmpty() && it.phases.isNotEmpty() }
            .minByOrNull { it.phases.first().priceAmountMicros }
        return developerFree ?: basePlanOffer(product, basePlan)
    }

    fun offer(product: PlayProduct, basePlan: String, option: PurchaseOption?): PlayOffer? {
        if (option is PurchaseOption.PlayOffer) {
            product.offers.firstOrNull { it.basePlanId == basePlan && it.offerId != null && option.tag in it.tags }?.let { return it }
        }
        return defaultOffer(product, basePlan)
    }

    fun introOffer(phases: List<PlayPhase>): PurchaseIntroOffer? {
        if (phases.size < 2) return null
        val renewal = phases.last()
        if (renewal.recurrenceMode != PlayPhase.INFINITE_RECURRING) return null
        return phases.dropLast(1).foldRight(null as PurchaseIntroOffer?) { phase, next -> introPhase(phase, renewal, next) ?: return null }
    }

    private fun introPhase(intro: PlayPhase, renewal: PlayPhase, next: PurchaseIntroOffer?): PurchaseIntroOffer? {
        val period = PurchasePeriod.iso8601(intro.billingPeriod) ?: return null
        val cycles = maxOf(1, intro.billingCycleCount)
        return PurchaseIntroOffer(
            price = intro.formattedPrice,
            period = period,
            periodCount = period.count,
            cycles = cycles,
            paymentMode = when {
                intro.priceAmountMicros == 0L -> PurchasePaymentMode.FREE_TRIAL
                intro.recurrenceMode == PlayPhase.NON_RECURRING || cycles == 1 -> PurchasePaymentMode.PAY_UP_FRONT
                else -> PurchasePaymentMode.PAY_AS_YOU_GO
            },
            renewalPrice = renewal.formattedPrice,
            next = next,
        )
    }

    fun pkg(entry: PurchaseCatalogPackage, product: PlayProduct): PurchasePackage? {
        val android = entry.android ?: return null
        if (!product.subscription) {
            val price = product.oneTime ?: return null
            return PurchasePackage(
                id = entry.id, productId = product.productId, plan = entry.plan, price = price.formattedPrice,
                priceAmountMicros = price.priceAmountMicros, currencyCode = price.currencyCode, passLength = entry.passLength,
                displayName = product.name,
            )
        }
        val basePlan = android.basePlan ?: return null
        val base = basePlanOffer(product, basePlan) ?: return null
        val full = base.phases.lastOrNull() ?: return null
        val chosen = defaultOffer(product, basePlan)
        val commitment = base.installments?.takeIf { it > 1 }
            ?.let { PurchaseCommitment.of(entry.id, full.formattedPrice, full.priceAmountMicros, full.currencyCode, it) }
        if (entry.id == PurchaseCommitment.TWELVE_MONTHS && commitment == null) return null
        val intro = chosen?.takeIf { it.offerId != null }?.let { introOffer(it.phases) }
        return PurchasePackage(
            id = entry.id,
            productId = product.productId,
            plan = entry.plan,
            price = full.formattedPrice,
            priceAmountMicros = full.priceAmountMicros,
            currencyCode = full.currencyCode,
            period = PurchasePeriod.iso8601(full.billingPeriod),
            introOffer = intro,
            introEligible = intro != null,
            commitment = commitment,
            basePlan = basePlan,
            displayName = product.name,
            prepaid = full.recurrenceMode == PlayPhase.NON_RECURRING,
        )
    }

    fun subscriptionToReplace(purchases: List<PlayPurchase>, productId: String, replaceable: Set<String>): PlayPurchase? =
        purchases
            .filter { purchase -> purchase.state == PlayPurchase.PURCHASED && purchase.products.any { it in replaceable } }
            .sortedWith(
                compareByDescending<PlayPurchase> { productId in it.products }
                    .thenBy { it.suspended }
                    .thenByDescending { it.renews }
                    .thenByDescending { it.purchaseTime },
            )
            .firstOrNull()

    fun replacement(owned: PlayPurchase, ownedProduct: PlayProduct?, ownedPlan: String?, wanted: PlayProduct, basePlan: String): PlayReplacement? {
        val sameProduct = wanted.productId in owned.products
        if (sameProduct && ownedPlan == basePlan) return null
        val mayBeTheSamePlan = sameProduct && ownedPlan == null
        val possible = ownedProduct?.offers.orEmpty()
            .filter { it.offerId == null && !(sameProduct && it.basePlanId == basePlan) && (ownedPlan == null || it.basePlanId == ownedPlan) }
        if (sameProduct && possible.isEmpty()) return null
        val next = basePlanOffer(wanted, basePlan)
        val nextDays = next?.let(::billingDays)
        val becomesLonger = !mayBeTheSamePlan && nextDays != null && possible.isNotEmpty() && possible.all { offer -> billingDays(offer)?.let { it < nextDays } == true }
        val prepaid = next?.phases?.lastOrNull()?.recurrenceMode == PlayPhase.NON_RECURRING
        val mode = if (owned.suspended || prepaid || becomesLonger) PlayReplacementMode.CHARGE_FULL_PRICE else PlayReplacementMode.WITHOUT_PRORATION
        val productId = if (sameProduct) wanted.productId else ownedProduct?.productId ?: owned.products.first()
        return PlayReplacement(owned.token, productId, mode)
    }

    private fun billingDays(offer: PlayOffer): Long? =
        offer.phases.lastOrNull()?.let { PurchasePeriod.iso8601(it.billingPeriod) }?.let { Duration.between(Instant.EPOCH, it.end(Instant.EPOCH)).toDays() }

    fun ended(purchases: List<PlayPurchase>, productId: String, catalog: PurchaseCatalog, now: Instant): List<PlayPurchase> {
        val bought = purchases.filter { it.state == PlayPurchase.PURCHASED }
        val dated = catalog.dated(bought.map { purchase -> transaction(purchase, purchase.products.firstOrNull { catalog.passLength(it) != null } ?: purchase.products.first()) })
        val ended = dated.filter { it.expiresAt?.isAfter(now) == false }.map { it.signed }.toSet()
        return bought.filter { productId in it.products && it.token in ended }
    }

    fun transaction(purchase: PlayPurchase, productId: String = purchase.products.first(), basePlan: String? = null): StoreTransaction =
        StoreTransaction(
            store = PurchaseStore.PLAY_STORE,
            productId = productId,
            originalId = purchase.token,
            purchasedAt = Instant.ofEpochMilli(purchase.purchaseTime),
            signed = purchase.token,
            basePlan = basePlan,
        )
}

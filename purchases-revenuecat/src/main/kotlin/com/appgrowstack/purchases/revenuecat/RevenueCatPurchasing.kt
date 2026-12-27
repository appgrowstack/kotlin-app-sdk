package com.appgrowstack.purchases.revenuecat

import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseCatalogPackage
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseIntroOffer
import com.appgrowstack.purchases.PurchaseOffering
import com.appgrowstack.purchases.PurchaseOption
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePaymentMode
import com.appgrowstack.purchases.PurchasePeriod
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.Purchasing
import com.appgrowstack.purchases.RestoreOutcome
import com.appgrowstack.purchases.StoreEntitlement
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.purchases.StoreTransaction
import com.revenuecat.purchases.CustomerInfo
import com.revenuecat.purchases.Package
import com.revenuecat.purchases.PackageType
import com.revenuecat.purchases.PurchaseParams
import com.revenuecat.purchases.Purchases
import com.revenuecat.purchases.PurchasesConfiguration
import com.revenuecat.purchases.PurchasesErrorCode
import com.revenuecat.purchases.PurchasesException
import com.revenuecat.purchases.PurchasesTransactionException
import com.revenuecat.purchases.awaitCustomerInfo
import com.revenuecat.purchases.awaitOfferings
import com.revenuecat.purchases.awaitPurchase
import com.revenuecat.purchases.awaitRestore
import com.revenuecat.purchases.models.GoogleStoreProduct
import com.revenuecat.purchases.models.PricingPhase
import com.revenuecat.purchases.models.RecurrenceMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

public class RevenueCatPurchasing(
    private val activity: () -> Activity?,
    private val catalog: () -> PurchaseCatalog,
    private val purchases: () -> Purchases = { Purchases.sharedInstance },
) : StorePurchasing {
    private val packages = ConcurrentHashMap<String, Package>()

    override suspend fun offering(id: OfferingID): Result<PurchaseOffering> {
        val offerings = try {
            purchases().awaitOfferings()
        } catch (e: PurchasesException) {
            return Result.failure(RevenueCatRules.failure(e.code))
        }
        val offering = RevenueCatRules.select(offerings.all, id) ?: return Result.failure(PurchaseFailure.ProductNotFound)
        val entries = catalog().packages(id)
        val chosen = RevenueCatRules.order(offering.availablePackages, entries) { it.identifier }
        val mapped = chosen.mapNotNull { (entry, rc) -> pkg(entry, rc)?.also { packages[key(it)] = rc } }
        if (mapped.isEmpty()) return Result.failure(PurchaseFailure.ProductNotFound)
        return Result.success(PurchaseOffering(id, mapped))
    }

    override suspend fun purchase(pkg: PurchasePackage, option: PurchaseOption?): PurchaseOutcome {
        val rc = packages[key(pkg)] ?: return PurchaseOutcome.Failed(PurchaseFailure.ProductNotFound)
        val host = activity()?.takeUnless { it.isFinishing || it.isDestroyed } ?: return PurchaseOutcome.Failed(PurchaseFailure.StoreUnavailable)
        val tagged = (option as? PurchaseOption.PlayOffer)?.let { rc.product.subscriptionOptions?.withTag(it.tag)?.firstOrNull() }
        val params = if (tagged != null) PurchaseParams.Builder(host, tagged).build() else PurchaseParams.Builder(host, rc).build()
        return try {
            val result = purchases().awaitPurchase(params)
            val transaction = result.storeTransaction
            PurchaseOutcome.Purchased(
                StoreTransaction(
                    store = PurchaseStore.PLAY_STORE,
                    productId = transaction.productIds.firstOrNull()?.substringBefore(':') ?: pkg.productId,
                    originalId = transaction.purchaseToken,
                    purchasedAt = Instant.ofEpochMilli(transaction.purchaseTime),
                    signed = transaction.purchaseToken,
                    basePlan = pkg.basePlan,
                ),
            )
        } catch (e: PurchasesTransactionException) {
            RevenueCatRules.outcome(e.code, e.userCancelled)
        } catch (e: PurchasesException) {
            RevenueCatRules.outcome(e.code, false)
        }
    }

    override suspend fun restore(): RestoreOutcome = try {
        if (active(purchases().awaitRestore()) != null) RestoreOutcome.Restored(emptyList()) else RestoreOutcome.NothingToRestore
    } catch (e: PurchasesException) {
        RestoreOutcome.Failed(RevenueCatRules.failure(e.code))
    }

    override suspend fun currentTransactions(): List<StoreTransaction> = emptyList()

    override fun transactionUpdates(): Flow<StoreTransaction> = emptyFlow()

    override suspend fun storeEntitlement(): StoreEntitlement? = try {
        active(purchases().awaitCustomerInfo())
    } catch (e: PurchasesException) {
        throw RevenueCatRules.failure(e.code)
    }

    private fun active(info: CustomerInfo): StoreEntitlement? {
        val id = catalog().entitlement
        val entitlement = (if (id != null) info.entitlements[id] else info.entitlements.active.values.firstOrNull())?.takeIf { it.isActive } ?: return null
        return StoreEntitlement(entitlement.productIdentifier, entitlement.expirationDate?.toInstant())
    }

    private fun key(pkg: PurchasePackage): String = "${pkg.id}|${pkg.productId}|${pkg.basePlan}"

    private fun pkg(entry: PurchaseCatalogPackage?, rc: Package): PurchasePackage? {
        val plan = entry?.plan ?: RevenueCatRules.plan(rc.packageType) ?: return null
        val product = rc.product
        val google = product as? GoogleStoreProduct
        val phases = product.defaultOption?.pricingPhases.orEmpty().map(::phase)
        val intro = product.defaultOption?.takeIf { it.freePhase != null || it.introPhase != null }?.let { RevenueCatRules.introOffer(phases) }
        return PurchasePackage(
            id = rc.identifier,
            productId = google?.productId ?: product.id.substringBefore(':'),
            plan = plan,
            price = product.price.formatted,
            priceAmountMicros = product.price.amountMicros,
            currencyCode = product.price.currencyCode,
            period = product.period?.let { PurchasePeriod.iso8601(it.iso8601) },
            introOffer = intro,
            introEligible = intro != null,
            basePlan = google?.basePlanId,
        )
    }

    private fun phase(phase: PricingPhase): RevenueCatPhase = RevenueCatPhase(
        formattedPrice = phase.price.formatted,
        priceAmountMicros = phase.price.amountMicros,
        billingPeriod = phase.billingPeriod.iso8601,
        billingCycleCount = phase.billingCycleCount ?: 1,
        infinite = phase.recurrenceMode == RecurrenceMode.INFINITE_RECURRING,
        nonRecurring = phase.recurrenceMode == RecurrenceMode.NON_RECURRING,
    )
}

internal data class RevenueCatPhase(
    val formattedPrice: String,
    val priceAmountMicros: Long,
    val billingPeriod: String,
    val billingCycleCount: Int,
    val infinite: Boolean,
    val nonRecurring: Boolean,
)

internal object RevenueCatRules {
    fun <O> select(all: Map<String, O>, id: OfferingID): O? = all[id.value]

    fun <P> order(available: List<P>, entries: List<PurchaseCatalogPackage>?, id: (P) -> String): List<Pair<PurchaseCatalogPackage?, P>> =
        if (entries == null) {
            available.map { null to it }
        } else {
            entries.mapNotNull { entry -> available.firstOrNull { id(it) == entry.id }?.let { entry to it } }
        }

    fun plan(type: PackageType): PurchasePlan? = when (type) {
        PackageType.ANNUAL -> PurchasePlan.ANNUAL
        PackageType.MONTHLY -> PurchasePlan.MONTHLY
        PackageType.WEEKLY -> PurchasePlan.WEEKLY
        PackageType.LIFETIME -> PurchasePlan.LIFETIME
        else -> null
    }

    fun failure(code: PurchasesErrorCode): PurchaseFailure = when (code) {
        PurchasesErrorCode.NetworkError -> PurchaseFailure.Network
        PurchasesErrorCode.StoreProblemError -> PurchaseFailure.StoreUnavailable
        PurchasesErrorCode.ProductNotAvailableForPurchaseError -> PurchaseFailure.ProductNotFound
        PurchasesErrorCode.PurchaseNotAllowedError, PurchasesErrorCode.InsufficientPermissionsError -> PurchaseFailure.NotAllowed
        PurchasesErrorCode.ProductAlreadyPurchasedError -> PurchaseFailure.AlreadyOwned
        PurchasesErrorCode.InvalidReceiptError -> PurchaseFailure.Verification
        else -> PurchaseFailure.Store(code.name)
    }

    fun outcome(code: PurchasesErrorCode, userCancelled: Boolean): PurchaseOutcome = when {
        userCancelled || code == PurchasesErrorCode.PurchaseCancelledError -> PurchaseOutcome.Cancelled
        code == PurchasesErrorCode.PaymentPendingError -> PurchaseOutcome.Pending
        else -> PurchaseOutcome.Failed(failure(code))
    }

    fun introOffer(phases: List<RevenueCatPhase>): PurchaseIntroOffer? {
        if (phases.size < 2) return null
        val intro = phases.first()
        val renewal = phases.last()
        if (!renewal.infinite) return null
        val period = PurchasePeriod.iso8601(intro.billingPeriod) ?: return null
        val cycles = maxOf(1, intro.billingCycleCount)
        return PurchaseIntroOffer(
            price = intro.formattedPrice,
            period = period,
            periodCount = period.count,
            cycles = cycles,
            paymentMode = when {
                intro.priceAmountMicros == 0L -> PurchasePaymentMode.FREE_TRIAL
                intro.nonRecurring || cycles == 1 -> PurchasePaymentMode.PAY_UP_FRONT
                else -> PurchasePaymentMode.PAY_AS_YOU_GO
            },
            renewalPrice = renewal.formattedPrice,
        )
    }
}

public fun Purchasing.Companion.revenueCat(context: Context, apiKey: String, activity: () -> Activity?): Purchasing = Purchasing { purchasing ->
    if (context.isDebuggable) purchasing.catalog().passProblem(readsPassLengths = false)?.let(::error)
    if (!Purchases.isConfigured) Purchases.configure(PurchasesConfiguration.Builder(context.applicationContext, apiKey).build())
    RevenueCatPurchasing(activity, purchasing.catalog)
}

private val Context.isDebuggable: Boolean get() = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

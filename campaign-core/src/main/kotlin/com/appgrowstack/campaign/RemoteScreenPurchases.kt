package com.appgrowstack.campaign

import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOffering
import com.appgrowstack.purchases.PurchaseOption
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.RestoreOutcome
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.purchases.StoreTransaction
import kotlinx.coroutines.CancellationException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

public class RemoteScreenPurchases(
    public val purchasing: StorePurchasing,
    public val entitlements: EntitlementResolver? = null,
    private val locale: () -> Locale = { Locale.getDefault() },
) {
    private val loaded = ConcurrentHashMap<OfferingID, PurchaseOffering>()
    private val inFlight = AtomicInteger()

    public val busy: Boolean get() = inFlight.get() > 0

    @Volatile
    public var onPurchased: suspend (StoreTransaction) -> Unit = {}

    public suspend fun offering(id: String?): PurchaseOffering? {
        val key = id?.let(::OfferingID) ?: OfferingID.DEFAULT
        val offering = guarded { purchasing.offering(key).getOrNull() }?.takeIf { it.packages.isNotEmpty() } ?: return loaded[key]
        loaded[key] = offering
        return offering
    }

    public suspend fun products(offering: String?): List<RemoteScreenProduct> {
        val language = locale()
        return offering(offering)?.packages?.mapNotNull { RemoteScreenProduct.of(it, language) }.orEmpty()
    }

    internal suspend fun packages(): List<PurchasePackage> =
        offering(null)?.packages?.filter { it.plan != PurchasePlan.CONSUMABLE }.orEmpty()

    internal fun product(pkg: PurchasePackage): RemoteScreenProduct? = RemoteScreenProduct.of(pkg, locale())

    public suspend fun purchase(packageId: String, offering: String?, option: PurchaseOption? = null): PurchaseOutcome {
        val key = offering?.let(::OfferingID) ?: OfferingID.DEFAULT
        val pkg = (loaded[key] ?: offering(offering))?.pkg(packageId)?.takeUnless { it.plan == PurchasePlan.CONSUMABLE }
            ?: return PurchaseOutcome.Failed(PurchaseFailure.ProductNotFound)
        val allowed = option.takeUnless { pkg.isCommitment && (it is PurchaseOption.Promotional || it is PurchaseOption.WinBack) }
        inFlight.incrementAndGet()
        try {
            val outcome = guarded { entitlements?.purchase(pkg, allowed) ?: purchasing.purchase(pkg, allowed) }
                ?: return PurchaseOutcome.Failed(PurchaseFailure.StoreUnavailable)
            if (outcome is PurchaseOutcome.Purchased) guarded { onPurchased(outcome.transaction) }
            return outcome
        } finally {
            inFlight.decrementAndGet()
        }
    }

    public suspend fun restore(): RestoreOutcome {
        inFlight.incrementAndGet()
        try {
            return guarded { entitlements?.restore() ?: purchasing.restore() } ?: RestoreOutcome.Failed(PurchaseFailure.StoreUnavailable)
        } finally {
            inFlight.decrementAndGet()
        }
    }

    private suspend fun <T> guarded(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

public val PurchaseOutcome.wire: String
    get() = when (this) {
        is PurchaseOutcome.Purchased -> "purchased"
        PurchaseOutcome.Cancelled -> "cancelled"
        PurchaseOutcome.Pending -> "pending"
        is PurchaseOutcome.Failed -> "failed"
    }

public val RestoreOutcome.wire: String
    get() = when (this) {
        is RestoreOutcome.Restored -> "restored"
        RestoreOutcome.NothingToRestore -> "nothing"
        is RestoreOutcome.Failed -> "failed"
    }

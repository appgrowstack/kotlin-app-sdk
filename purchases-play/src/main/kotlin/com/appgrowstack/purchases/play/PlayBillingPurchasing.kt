package com.appgrowstack.purchases.play

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOffering
import com.appgrowstack.purchases.PurchaseOption
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.Purchasing
import com.appgrowstack.purchases.RestoreOutcome
import com.appgrowstack.purchases.StoreEntitlement
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.purchases.StoreTransaction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

public class PlayBillingPurchasing(
    context: Context,
    private val activity: () -> Activity?,
    private val installId: String,
    private val catalog: () -> PurchaseCatalog,
) : StorePurchasing {
    private val updates = MutableSharedFlow<StoreTransaction>(extraBufferCapacity = 64)
    private val details = ConcurrentHashMap<String, ProductDetails>()
    private val connecting = Mutex()
    private val buying = Mutex()
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var inFlight: InFlight? = null

    private class InFlight(val pkg: PurchasePackage, val result: CompletableDeferred<PurchaseOutcome>)

    private val listener = PurchasesUpdatedListener { result, purchases -> delivered(result, purchases.orEmpty()) }

    private val client: BillingClient = BillingClient.newBuilder(context.applicationContext)
        .setListener(listener)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().enablePrepaidPlans().build())
        .enableAutoServiceReconnection()
        .build()

    override suspend fun offering(id: OfferingID): Result<PurchaseOffering> {
        val entries = catalog().packages(id) ?: return Result.failure(PurchaseFailure.ProductNotFound)
        val wanted = entries.mapNotNull { it.android }
        if (wanted.isEmpty()) return Result.failure(PurchaseFailure.ProductNotFound)
        connect()?.let { return Result.failure(PlayBillingRules.failure(it)) }
        val products = wanted.distinctBy { it.product }.map { android ->
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(android.product)
                .setProductType(if (android.basePlan != null) BillingClient.ProductType.SUBS else BillingClient.ProductType.INAPP)
                .build()
        }
        val (result, found) = queryDetails(products)
        if (result.responseCode != PlayBillingRules.OK) return Result.failure(PlayBillingRules.failure(result.responseCode))
        found.forEach { details[it.productId] = it }
        val packages = entries.mapNotNull { entry ->
            val android = entry.android ?: return@mapNotNull null
            found.firstOrNull { it.productId == android.product }?.let { PlayBillingRules.pkg(entry, snapshot(it)) }
        }
        if (packages.isEmpty()) return Result.failure(PurchaseFailure.ProductNotFound)
        return Result.success(PurchaseOffering(id, packages))
    }

    override suspend fun purchase(pkg: PurchasePackage, option: PurchaseOption?): PurchaseOutcome = buying.withLock {
        connect()?.let { return PurchaseOutcome.Failed(PlayBillingRules.failure(it)) }
        val product = details[pkg.productId] ?: return PurchaseOutcome.Failed(PurchaseFailure.ProductNotFound)
        val params = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(product)
        val basePlan = pkg.basePlan
        if (basePlan != null) {
            val offer = PlayBillingRules.offer(snapshot(product), basePlan, option) ?: return PurchaseOutcome.Failed(PurchaseFailure.ProductNotFound)
            params.setOfferToken(offer.token)
        }
        val flow = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(params.build()))
            .setObfuscatedAccountId(installId)
            .build()
        val host = activity()?.takeUnless { it.isFinishing || it.isDestroyed } ?: return PurchaseOutcome.Failed(PurchaseFailure.StoreUnavailable)
        val waiting = InFlight(pkg, CompletableDeferred())
        inFlight = waiting
        try {
            val launched = onMain { client.launchBillingFlow(host, flow) }
            PlayBillingRules.launchOutcome(launched.responseCode)?.let { return it }
            waiting.result.await()
        } finally {
            inFlight = null
        }
    }

    override suspend fun restore(): RestoreOutcome {
        connect()?.let { return RestoreOutcome.Failed(PlayBillingRules.failure(it)) }
        val (code, purchases) = queryPurchases()
        if (code != PlayBillingRules.OK) return RestoreOutcome.Failed(PlayBillingRules.failure(code))
        val owned = purchases.filter { it.state == PlayPurchase.PURCHASED }
        owned.forEach { acknowledge(it) }
        return if (owned.isEmpty()) RestoreOutcome.NothingToRestore else RestoreOutcome.Restored(owned.map { PlayBillingRules.transaction(it) })
    }

    override suspend fun currentTransactions(): List<StoreTransaction> {
        if (connect() != null) return emptyList()
        val (code, purchases) = queryPurchases()
        if (code != PlayBillingRules.OK) return emptyList()
        return purchases.filter { it.state == PlayPurchase.PURCHASED }.onEach { acknowledge(it) }.map { PlayBillingRules.transaction(it) }
    }

    override fun transactionUpdates(): Flow<StoreTransaction> = updates.asSharedFlow()

    override suspend fun storeEntitlement(): StoreEntitlement? {
        val owned = catalog().androidProducts
        if (connect() != null) return null
        val (code, purchases) = queryPurchases()
        if (code != PlayBillingRules.OK) return null
        return purchases.filter { it.state == PlayPurchase.PURCHASED }
            .firstNotNullOfOrNull { purchase -> purchase.products.firstOrNull { it in owned } }
            ?.let { StoreEntitlement(it) }
    }

    private fun delivered(result: BillingResult, purchases: List<Purchase>) {
        val waiting = inFlight
        if (result.responseCode != PlayBillingRules.OK) {
            waiting?.result?.complete(PlayBillingRules.launchOutcome(result.responseCode) ?: PurchaseOutcome.Failed(PurchaseFailure.Store("empty")))
            return
        }
        val snapshots = purchases.map(::snapshot)
        val mine = waiting?.let { w -> snapshots.firstOrNull { w.pkg.productId in it.products } }
        if (waiting != null && mine == null) waiting.result.complete(PurchaseOutcome.Failed(PurchaseFailure.Store("empty")))
        for (purchase in snapshots) {
            val target = waiting.takeIf { purchase === mine }
            when (purchase.state) {
                PlayPurchase.PENDING -> target?.result?.complete(PurchaseOutcome.Pending)
                PlayPurchase.PURCHASED -> if (purchase.acknowledged) {
                    finish(purchase, target)
                } else {
                    client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.token).build()) { finish(purchase, target) }
                }
            }
        }
    }

    private fun finish(purchase: PlayPurchase, waiting: InFlight?) {
        if (waiting != null) {
            waiting.result.complete(PurchaseOutcome.Purchased(PlayBillingRules.transaction(purchase, waiting.pkg.productId, waiting.pkg.basePlan)))
        } else {
            updates.tryEmit(PlayBillingRules.transaction(purchase))
        }
    }

    private suspend fun acknowledge(purchase: PlayPurchase) {
        if (purchase.acknowledged) return
        suspendCancellableCoroutine { continuation ->
            client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.token).build()) { continuation.resume(Unit) }
        }
    }

    private suspend fun connect(): Int? = connecting.withLock {
        if (client.isReady) return null
        val code = suspendCancellableCoroutine { continuation ->
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (continuation.isActive) continuation.resume(result.responseCode)
                }

                override fun onBillingServiceDisconnected() {
                    if (continuation.isActive) continuation.resume(PlayBillingRules.SERVICE_DISCONNECTED)
                }
            })
        }
        code.takeUnless { it == PlayBillingRules.OK }
    }

    private suspend fun queryDetails(products: List<QueryProductDetailsParams.Product>): Pair<BillingResult, List<ProductDetails>> =
        suspendCancellableCoroutine { continuation ->
            val params = QueryProductDetailsParams.newBuilder().setProductList(products).build()
            client.queryProductDetailsAsync(params) { result, found -> continuation.resume(result to found.productDetailsList) }
        }

    private suspend fun queryPurchases(): Pair<Int, List<PlayPurchase>> {
        val all = mutableListOf<PlayPurchase>()
        for (type in listOf(BillingClient.ProductType.SUBS, BillingClient.ProductType.INAPP)) {
            val (result, purchases) = suspendCancellableCoroutine { continuation ->
                client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(type).build()) { result, purchases ->
                    continuation.resume(result to purchases)
                }
            }
            if (result.responseCode != PlayBillingRules.OK) return result.responseCode to emptyList()
            all += purchases.map(::snapshot)
        }
        return PlayBillingRules.OK to all
    }

    private suspend fun <T> onMain(block: () -> T): T =
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            suspendCancellableCoroutine { continuation -> main.post { continuation.resume(block()) } }
        }

    private fun snapshot(purchase: Purchase): PlayPurchase = PlayPurchase(
        products = purchase.products,
        token = purchase.purchaseToken,
        state = when (purchase.purchaseState) {
            Purchase.PurchaseState.PURCHASED -> PlayPurchase.PURCHASED
            Purchase.PurchaseState.PENDING -> PlayPurchase.PENDING
            else -> PlayPurchase.UNSPECIFIED
        },
        purchaseTime = purchase.purchaseTime,
        acknowledged = purchase.isAcknowledged,
    )

    private fun snapshot(product: ProductDetails): PlayProduct {
        val subscription = product.productType == BillingClient.ProductType.SUBS
        val oneTime = product.oneTimePurchaseOfferDetailsList?.firstOrNull()
        return PlayProduct(
            productId = product.productId,
            subscription = subscription,
            oneTime = oneTime?.let {
                PlayPhase(it.formattedPrice, it.priceAmountMicros, it.priceCurrencyCode, "", 1, PlayPhase.NON_RECURRING)
            },
            offers = product.subscriptionOfferDetails.orEmpty().map { offer ->
                PlayOffer(
                    basePlanId = offer.basePlanId,
                    offerId = offer.offerId,
                    tags = offer.offerTags,
                    token = offer.offerToken,
                    phases = offer.pricingPhases.pricingPhaseList.map {
                        PlayPhase(it.formattedPrice, it.priceAmountMicros, it.priceCurrencyCode, it.billingPeriod, it.billingCycleCount, it.recurrenceMode)
                    },
                    installments = offer.installmentPlanDetails?.installmentPlanCommitmentPaymentsCount,
                )
            },
        )
    }
}

public fun Purchasing.Companion.playBilling(context: Context, activity: () -> Activity?): Purchasing = Purchasing { purchasing ->
    PlayBillingPurchasing(context, activity, purchasing.installId, purchasing.catalog)
}

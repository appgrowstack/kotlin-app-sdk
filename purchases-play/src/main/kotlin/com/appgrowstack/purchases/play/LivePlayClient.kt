package com.appgrowstack.purchases.play

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.InAppMessageParams
import com.android.billingclient.api.InAppMessageResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.appgrowstack.purchases.PurchaseAndroidProduct
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOutcome
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

internal class LivePlayClient(context: Context, private val activity: () -> Activity?) : PlayClient {
    private val details = ConcurrentHashMap<String, ProductDetails>()
    private val connecting = Mutex()
    private val main = Handler(Looper.getMainLooper())
    private val boughtPlans = context.applicationContext.getSharedPreferences("purchases.play.plans", Context.MODE_PRIVATE)
    private val application = context.applicationContext as? Application

    @Volatile
    private var delivered: (Int, List<PlayPurchase>) -> Unit = { _, _ -> }

    private val client: BillingClient = BillingClient.newBuilder(context.applicationContext)
        .setListener { result, purchases -> delivered(result.responseCode, purchases.orEmpty().map(::snapshot)) }
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().enablePrepaidPlans().build())
        .enableAutoServiceReconnection()
        .build()

    override fun listen(delivered: (code: Int, purchases: List<PlayPurchase>) -> Unit) {
        this.delivered = delivered
    }

    override suspend fun connect(): Int? = connecting.withLock {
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

    override suspend fun products(wanted: List<PurchaseAndroidProduct>): Pair<Int, List<PlayProduct>> {
        val products = wanted.map { android ->
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(android.product)
                .setProductType(if (android.basePlan != null) BillingClient.ProductType.SUBS else BillingClient.ProductType.INAPP)
                .build()
        }
        val params = QueryProductDetailsParams.newBuilder().setProductList(products).build()
        val (code, found) = suspendCancellableCoroutine { continuation ->
            client.queryProductDetailsAsync(params) { result, found -> continuation.resume(result.responseCode to found.productDetailsList) }
        }
        found.forEach { details[it.productId] = it }
        return code to found.map(::snapshot)
    }

    override suspend fun subscriptionsWithSuspended(): Pair<Int, List<PlayPurchase>> {
        val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).includeSuspendedSubscriptions(true).build()
        val (code, purchases) = suspendCancellableCoroutine { continuation ->
            client.queryPurchasesAsync(params) { result, purchases -> continuation.resume(result.responseCode to purchases) }
        }
        return code to purchases.map(::snapshot)
    }

    override suspend fun purchases(): Pair<Int, List<PlayPurchase>> {
        val all = mutableListOf<PlayPurchase>()
        for (type in listOf(BillingClient.ProductType.SUBS, BillingClient.ProductType.INAPP)) {
            val (code, purchases) = suspendCancellableCoroutine { continuation ->
                client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(type).build()) { result, purchases ->
                    continuation.resume(result.responseCode to purchases)
                }
            }
            if (code != PlayBillingRules.OK) return code to emptyList()
            all += purchases.map(::snapshot)
        }
        return PlayBillingRules.OK to all
    }

    override suspend fun launch(order: PlayOrder): PurchaseOutcome? {
        val product = details[order.productId] ?: return PurchaseOutcome.Failed(PurchaseFailure.ProductNotFound)
        val host = activity()?.takeUnless { it.isFinishing || it.isDestroyed } ?: return PurchaseOutcome.Failed(PurchaseFailure.StoreUnavailable)
        val params = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(product)
        order.offerToken?.let(params::setOfferToken)
        order.replacement?.let { params.setSubscriptionProductReplacementParams(productReplacement(it)) }
        val flow = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(params.build()))
        order.buyer.accountId?.let(flow::setObfuscatedAccountId)
        order.buyer.profileId?.let(flow::setObfuscatedProfileId)
        order.replacement?.let { replaced ->
            flow.setSubscriptionUpdateParams(BillingFlowParams.SubscriptionUpdateParams.newBuilder().setOldPurchaseToken(replaced.token).build())
        }
        return PlayBillingRules.launchOutcome(onMain { client.launchBillingFlow(host, flow.build()) }.responseCode)
    }

    private fun productReplacement(replacement: PlayReplacement): SubscriptionProductReplacementParams =
        SubscriptionProductReplacementParams.newBuilder()
            .setOldProductId(replacement.productId)
            .setReplacementMode(
                when (replacement.mode) {
                    PlayReplacementMode.WITHOUT_PRORATION -> SubscriptionProductReplacementParams.ReplacementMode.WITHOUT_PRORATION
                    PlayReplacementMode.CHARGE_FULL_PRICE -> SubscriptionProductReplacementParams.ReplacementMode.CHARGE_FULL_PRICE
                },
            )
            .build()

    override fun onAppOpened(opened: () -> Unit) {
        val openings = AppOpenings(opened)
        application?.registerActivityLifecycleCallbacks(openings)
        main.post { activity()?.let(openings::onActivityResumed) }
    }

    override suspend fun showMessages(): String? {
        val host = activity()?.takeUnless { it.isFinishing || it.isDestroyed || it.window.decorView.windowToken == null } ?: return null
        val params = InAppMessageParams.newBuilder()
            .addInAppMessageCategoryToShow(InAppMessageParams.InAppMessageCategoryId.TRANSACTIONAL)
            .build()
        return suspendCancellableCoroutine { continuation ->
            main.post {
                val shown = client.showInAppMessages(host, params) { result ->
                    val updated = result.responseCode == InAppMessageResult.InAppMessageResponseCode.SUBSCRIPTION_STATUS_UPDATED
                    if (continuation.isActive) continuation.resume(result.purchaseToken.takeIf { updated })
                }
                if (shown.responseCode != PlayBillingRules.OK && continuation.isActive) continuation.resume(null)
            }
        }
    }

    override suspend fun consume(token: String): Int = suspendCancellableCoroutine { continuation ->
        client.consumeAsync(ConsumeParams.newBuilder().setPurchaseToken(token).build()) { result, _ -> continuation.resume(result.responseCode) }
    }

    override fun acknowledge(token: String, done: () -> Unit) {
        client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build()) { done() }
    }

    override fun boughtPlan(token: String): String? = boughtPlans.getString(token, null)

    override fun keepBoughtPlan(token: String, basePlan: String) {
        boughtPlans.edit().putString(token, basePlan).apply()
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
        suspended = purchase.isSuspended,
        renews = purchase.isAutoRenewing,
        updatesTo = purchase.pendingPurchaseUpdate?.products.orEmpty(),
        buyer = PlayBuyer(purchase.accountIdentifiers?.obfuscatedAccountId, purchase.accountIdentifiers?.obfuscatedProfileId),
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
            name = product.name,
        )
    }
}

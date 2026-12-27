package com.appgrowstack.purchases.play

import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseAndroidProduct
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOffering
import com.appgrowstack.purchases.PurchaseOption
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.Purchasing
import com.appgrowstack.purchases.RestoreOutcome
import com.appgrowstack.purchases.ServerEntitlement
import com.appgrowstack.purchases.StoreEntitlement
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.purchases.StoreTransaction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

public class PlayBillingPurchasing internal constructor(
    private val client: PlayClient,
    private val installId: String,
    private val catalog: () -> PurchaseCatalog,
    private val now: () -> Instant,
    private val retiredSubscriptions: Set<String> = emptySet(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : StorePurchasing {
    private val updates = MutableSharedFlow<StoreTransaction>(extraBufferCapacity = 64)
    private val products = ConcurrentHashMap<String, PlayProduct>()
    private val buying = Mutex()

    @Volatile
    private var serverSaysEnded = false

    @Volatile
    private var unchecked: Set<String> = emptySet()

    @Volatile
    private var inFlight: InFlight? = null

    @Volatile
    private var messages: Job? = null

    private class InFlight(val pkg: PurchasePackage, val result: CompletableDeferred<PurchaseOutcome>)

    public constructor(
        context: Context,
        activity: () -> Activity?,
        installId: String,
        catalog: () -> PurchaseCatalog,
        now: () -> Instant = Instant::now,
        retiredSubscriptions: Set<String> = emptySet(),
    ) : this(LivePlayClient(context, activity), installId, catalog, now, retiredSubscriptions)

    init {
        client.listen(::delivered)
        client.onAppOpened(::showMessages)
    }

    override suspend fun offering(id: OfferingID): Result<PurchaseOffering> {
        val catalog = catalog()
        val entries = catalog.packages(id) ?: return Result.failure(PurchaseFailure.ProductNotFound)
        val wanted = entries.mapNotNull { it.android }
        if (wanted.isEmpty()) return Result.failure(PurchaseFailure.ProductNotFound)
        client.connect()?.let { return Result.failure(PlayBillingRules.failure(it)) }
        val (code, found) = client.products(wanted.distinctBy { it.product })
        if (code != PlayBillingRules.OK) return Result.failure(PlayBillingRules.failure(code))
        found.forEach { products[it.productId] = it }
        val packages = entries.mapNotNull { entry ->
            val android = entry.android ?: return@mapNotNull null
            found.firstOrNull { it.productId == android.product }?.let { PlayBillingRules.pkg(entry, it) }
        }
        if (packages.isEmpty()) return Result.failure(PurchaseFailure.ProductNotFound)
        return Result.success(PurchaseOffering(id, packages))
    }

    override suspend fun purchase(pkg: PurchasePackage, option: PurchaseOption?): PurchaseOutcome {
        if (!buying.tryLock()) return PurchaseOutcome.Cancelled
        try {
            return buy(pkg, option)
        } finally {
            buying.unlock()
        }
    }

    private suspend fun buy(pkg: PurchasePackage, option: PurchaseOption?): PurchaseOutcome {
        if (pkg.isCommitment && pkg.commitment == null) return PurchaseOutcome.Failed(PurchaseFailure.NotAllowed)
        client.connect()?.let { return PurchaseOutcome.Failed(PlayBillingRules.failure(it)) }
        val product = products[pkg.productId] ?: return PurchaseOutcome.Failed(PurchaseFailure.ProductNotFound)
        val offer = pkg.basePlan?.let {
            PlayBillingRules.offer(product, it, option) ?: return PurchaseOutcome.Failed(PurchaseFailure.ProductNotFound)
        }
        if (pkg.plan == PurchasePlan.PASS) consumeEnded(pkg.productId)
        val order = if (offer == null) {
            PlayOrder(pkg.productId, null, PlayBuyer(installId))
        } else {
            subscriptionOrder(product, offer).getOrElse { return PurchaseOutcome.Failed(it as PurchaseFailure) }
        }
        val waiting = InFlight(pkg, CompletableDeferred())
        inFlight = waiting
        try {
            client.launch(order)?.let { return it }
            return waiting.result.await()
        } finally {
            inFlight = null
        }
    }

    private suspend fun subscriptionOrder(product: PlayProduct, offer: PlayOffer): Result<PlayOrder> {
        val (code, purchases) = client.subscriptionsWithSuspended()
        if (code != PlayBillingRules.OK) return Result.failure(PlayBillingRules.failure(code))
        val owned = PlayBillingRules.subscriptionToReplace(purchases, product.productId, catalog().androidProducts + retiredSubscriptions)
            ?: return Result.success(PlayOrder(product.productId, offer.token, PlayBuyer(installId)))
        acknowledge(owned)
        val replacement = PlayBillingRules.replacement(owned, soldProduct(owned, product), client.boughtPlan(owned.token), product, offer.basePlanId)
        return Result.success(PlayOrder(product.productId, offer.token, owned.buyer, replacement))
    }

    private suspend fun soldProduct(owned: PlayPurchase, wanted: PlayProduct): PlayProduct? {
        if (wanted.productId in owned.products) return wanted
        val android = catalog().allPackages.firstNotNullOfOrNull { entry -> entry.android?.takeIf { it.product in owned.products } }
            ?: owned.products.firstOrNull { it in retiredSubscriptions }?.let { PurchaseAndroidProduct(it) }
            ?: return null
        return products[android.product] ?: client.products(listOf(android)).second.firstOrNull()?.also { products[it.productId] = it }
    }

    private fun showMessages() {
        if (inFlight != null) return
        messages?.cancel()
        messages = scope.launch {
            if (client.connect() != null || inFlight != null) return@launch
            val token = client.showMessages() ?: return@launch
            owned(client.purchases().second).filter { it.signed == token }.forEach { updates.emit(it) }
        }
    }

    override suspend fun restore(): RestoreOutcome {
        client.connect()?.let { return RestoreOutcome.Failed(PlayBillingRules.failure(it)) }
        val (code, purchases) = client.purchases()
        if (code != PlayBillingRules.OK) return RestoreOutcome.Failed(PlayBillingRules.failure(code))
        val owned = owned(purchases)
        val leavesNothingToAsk = owned.all { catalog().owns(it.productId) }
        if (leavesNothingToAsk && StoreEntitlement.strongest(owned, catalog(), now()) == null) return RestoreOutcome.NothingToRestore
        return RestoreOutcome.Restored(owned)
    }

    override suspend fun currentTransactions(): List<StoreTransaction> = owned(readPurchases())

    private suspend fun readPurchases(): List<PlayPurchase> {
        client.connect()?.let { throw PlayBillingRules.failure(it) }
        val (code, purchases) = client.purchases()
        if (code != PlayBillingRules.OK) throw PlayBillingRules.failure(code)
        return purchases
    }

    override fun transactionUpdates(): Flow<StoreTransaction> = updates.asSharedFlow()

    override suspend fun storeEntitlement(): StoreEntitlement? {
        val bought = readPurchases().filter { it.state == PlayPurchase.PURCHASED }.map(::transaction)
        return StoreEntitlement.strongest(bought, catalog(), now())
    }

    private suspend fun owned(purchases: List<PlayPurchase>): List<StoreTransaction> =
        purchases.filter { it.state == PlayPurchase.PURCHASED }.onEach { acknowledge(it) }.map(::transaction)

    private fun transaction(purchase: PlayPurchase): StoreTransaction =
        PlayBillingRules.transaction(purchase, basePlan = client.boughtPlan(purchase.token))

    override suspend fun serverAnswered(answer: ServerEntitlement, unchecked: List<StoreTransaction>) {
        this.unchecked = unchecked.map { it.signed }.toSet()
        serverSaysEnded = !answer.active
    }

    override suspend fun finish(transaction: StoreTransaction) {
        if (catalog().plan(transaction.productId, transaction.basePlan) != PurchasePlan.CONSUMABLE) return
        if (client.connect() == null) client.consume(transaction.signed)
    }

    private suspend fun consumeEnded(productId: String) {
        if (!serverSaysEnded) return
        PlayBillingRules.ended(client.purchases().second, productId, catalog(), now())
            .filter { it.token !in unchecked }
            .forEach { client.consume(it.token) }
    }

    private fun delivered(code: Int, purchases: List<PlayPurchase>) {
        val waiting = inFlight
        if (code != PlayBillingRules.OK) {
            waiting?.result?.complete(PlayBillingRules.launchOutcome(code) ?: PurchaseOutcome.Failed(PurchaseFailure.Store("empty")))
            return
        }
        if (waiting != null && purchases.isEmpty()) waiting.result.complete(PurchaseOutcome.Failed(PurchaseFailure.Store("empty")))
        if (waiting != null && purchases.any { waiting.pkg.productId in it.updatesTo }) waiting.result.complete(PurchaseOutcome.Pending)
        val mine = waiting?.takeUnless { it.result.isCompleted }?.let { w -> purchases.firstOrNull { w.pkg.productId in it.products } }
        mine?.let { purchase -> waiting.pkg.basePlan?.let { client.keepBoughtPlan(purchase.token, it) } }
        if (purchases.any { it.state == PlayPurchase.PURCHASED }) serverSaysEnded = false
        for (purchase in purchases) {
            val target = waiting.takeIf { purchase === mine }
            when (purchase.state) {
                PlayPurchase.PENDING -> target?.result?.complete(PurchaseOutcome.Pending)
                PlayPurchase.PURCHASED ->
                    if (purchase.acknowledged) finish(purchase, target) else client.acknowledge(purchase.token) { finish(purchase, target) }
            }
        }
    }

    private fun finish(purchase: PlayPurchase, waiting: InFlight?) {
        if (waiting != null) {
            waiting.result.complete(PurchaseOutcome.Purchased(PlayBillingRules.transaction(purchase, waiting.pkg.productId, waiting.pkg.basePlan)))
        } else {
            updates.tryEmit(transaction(purchase))
        }
    }

    private suspend fun acknowledge(purchase: PlayPurchase) {
        if (purchase.acknowledged) return
        suspendCancellableCoroutine { continuation -> client.acknowledge(purchase.token) { continuation.resume(Unit) } }
    }
}

public fun Purchasing.Companion.playBilling(
    context: Context,
    activity: () -> Activity?,
    retiredSubscriptions: Set<String> = emptySet(),
): Purchasing = Purchasing { purchasing ->
    if (context.isDebuggable) purchasing.catalog().passProblem(readsPassLengths = true)?.let(::error)
    PlayBillingPurchasing(context, activity, purchasing.installId, purchasing.catalog, purchasing.now, retiredSubscriptions)
}

private val Context.isDebuggable: Boolean get() = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

package com.appgrowstack.stack.purchases

import com.appgrowstack.purchases.AppEntitlementReading
import com.appgrowstack.purchases.EntitlementCache
import com.appgrowstack.purchases.EntitlementChange
import com.appgrowstack.purchases.EntitlementOverriding
import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.EntitlementSending
import com.appgrowstack.purchases.EntitlementServer
import com.appgrowstack.purchases.EntitlementStore
import com.appgrowstack.purchases.PostponedTransaction
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseSimulating
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.PurchasesSdk
import com.appgrowstack.purchases.Purchasing
import com.appgrowstack.purchases.PurchasingContext
import com.appgrowstack.purchases.RejectedTransaction
import com.appgrowstack.purchases.ServerEntitlement
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.purchases.StoreTransaction
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackMePart
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.findMergedPeople
import com.appgrowstack.stack.onPersonChange
import com.appgrowstack.stack.personHeaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

public class AppGrowStackEntitlementServer(private val stack: AppGrowStack) : EntitlementServer {
    override suspend fun read(): ServerEntitlement? =
        if (AppGrowStackMePart.ENTITLEMENT in stack.me.refresh(force = true)) latest?.entitlement else null

    override val latest: EntitlementCache?
        get() = stack.me.saved[AppGrowStackMePart.ENTITLEMENT]?.let { saved ->
            ServerEntitlement.parse(saved.value.toString())?.let { EntitlementCache(it, saved.readAt) }
        }

    override val changes: Flow<Unit>
        get() = stack.me.updates.map { it[AppGrowStackMePart.ENTITLEMENT] }.distinctUntilChanged().drop(1).map { }

    override fun forget(): Unit = stack.me.forget(setOf(AppGrowStackMePart.ENTITLEMENT))

    override val person: String? get() = stack.adoptedPerson()

    override val readsPurchases: Boolean get() = stack.personHeaders().isEmpty()

    override suspend fun mergedPeople(from: Set<String>): Set<String> = withContext(Dispatchers.IO) { stack.findMergedPeople(from) }

    override suspend fun send(transactions: List<StoreTransaction>, person: String?, taken: List<StoreTransaction>): EntitlementSending {
        val header = stack.personHeaders()
        if (stack.adoptedPerson() != person) return EntitlementSending(null, transactions + taken)
        val batches = batches(transactions, isRefresh = false) + batches(taken, isRefresh = true)
        if (batches.isEmpty()) return read().let { EntitlementSending(it, if (it == null) transactions + taken else emptyList()) }
        val later = mutableListOf<StoreTransaction>()
        val postponed = mutableListOf<PostponedTransaction>()
        val rejected = mutableListOf<RejectedTransaction>()
        val answers = mutableListOf<JsonObject>()
        for ((number, batch) in batches.withIndex()) {
            val received = when (val reply = call(batch, header)) {
                is Reply.Received -> reply
                Reply.Refused -> {
                    later += batch.transactions
                    continue
                }
                Reply.Unreachable -> {
                    later += batches.drop(number).flatMap { it.transactions }
                    break
                }
            }
            answers += received.answer
            batch.transactions.forEachIndexed { index, transaction ->
                when (val result = received.results.getOrNull(index) ?: Result.RetryLater("unknown")) {
                    Result.Accepted -> Unit
                    is Result.Rejected -> rejected += RejectedTransaction(transaction, result.reason)
                    is Result.RetryLater -> postponed += PostponedTransaction(transaction, result.reason)
                }
            }
        }
        val decisive = if (header.isEmpty()) answers.lastOrNull() else answers.maxByOrNull(::strength)
        if (decisive != null && header == stack.personHeaders()) stack.me.put(entitlement = decisive)
        return EntitlementSending(decisive?.let(ServerEntitlement::of), later, postponed, rejected)
    }

    private class Batch(val transactions: List<StoreTransaction>, val isRefresh: Boolean) {
        val headers: Map<String, String> get() = if (isRefresh) mapOf(RESULTS_HEADER to "1", REFRESH_HEADER to "1") else mapOf(RESULTS_HEADER to "1")
    }

    private fun batches(transactions: List<StoreTransaction>, isRefresh: Boolean): List<Batch> =
        transactions.filter { it.signed.isNotEmpty() }.groupBy { it.store }.values.flatMap { it.chunked(BATCH) }.map { Batch(it, isRefresh) }

    private fun strength(answer: JsonObject): Instant {
        val entitlement = ServerEntitlement.of(answer)?.takeIf { it.active } ?: return Instant.MIN
        return entitlement.graceUntil ?: entitlement.expiresAt ?: Instant.MAX
    }

    private sealed interface Result {
        data object Accepted : Result
        data class Rejected(val reason: String) : Result
        data class RetryLater(val reason: String) : Result

        companion object {
            fun of(json: JsonElement): Result {
                fun text(key: String) = ((json as? JsonObject)?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
                return when (text("status")) {
                    "accepted" -> Accepted
                    "rejected" -> Rejected(text("reason") ?: "unknown")
                    else -> RetryLater(text("reason") ?: "unknown")
                }
            }
        }
    }

    private sealed interface Reply {
        class Received(val answer: JsonObject, val results: List<Result>) : Reply
        data object Refused : Reply
        data object Unreachable : Reply
    }

    private fun post(store: PurchaseStore, chunk: List<StoreTransaction>): AppGrowStackRequest {
        val (path, body) = when (store) {
            PurchaseStore.PLAY_STORE -> "/v1/entitlements/google/purchases" to buildJsonObject {
                put(
                    "purchases",
                    JsonArray(chunk.map { buildJsonObject { put("purchase_token", it.signed); put("product_id", it.productId) } }),
                )
            }
            PurchaseStore.APP_STORE -> "/v1/entitlements/transactions" to buildJsonObject {
                put("transactions", JsonArray(chunk.map { JsonPrimitive(it.signed) }))
            }
        }
        return stack.request(
            "POST", path, PurchasesSdk.NAME, PurchasesSdk.VERSION,
            body = body.toString().toByteArray(Charsets.UTF_8), contentType = "application/json",
        )
    }

    private suspend fun call(batch: Batch, person: Map<String, String>): Reply = withContext(Dispatchers.IO) {
        if (person != stack.personHeaders()) return@withContext Reply.Unreachable
        val response = try {
            val base = post(batch.transactions.first().store, batch.transactions)
            stack.send(AppGrowStackRequest(base.method, base.url, base.headers + person + batch.headers, base.body))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withContext Reply.Unreachable
        }
        when {
            person != stack.personHeaders() -> Reply.Unreachable
            response.status in 200..299 -> received(response.body.toString(Charsets.UTF_8)) ?: Reply.Refused
            else -> Reply.Refused
        }
    }

    private fun received(text: String): Reply.Received? {
        val answer = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
        if (ServerEntitlement.of(answer) == null) return null
        return Reply.Received(JsonObject(answer - "results"), (answer["results"] as? JsonArray).orEmpty().map(Result::of))
    }

    public companion object {
        public const val BATCH: Int = 20
        private const val RESULTS_HEADER = "AppGrowStack-Purchase-Results"
        private const val REFRESH_HEADER = "AppGrowStack-Purchase-Refresh"
    }
}

public class AppGrowStackPurchases(
    stack: AppGrowStack,
    purchasing: Purchasing,
    store: EntitlementStore,
    catalog: () -> PurchaseCatalog,
    overriding: EntitlementOverriding? = null,
    simulating: PurchaseSimulating? = null,
    app: AppEntitlementReading? = null,
    grace: Duration = EntitlementResolver.GRACE,
    server: EntitlementServer = AppGrowStackEntitlementServer(stack),
    onRejected: (RejectedTransaction) -> Unit = {},
    onChange: (EntitlementChange) -> Unit = {},
) {
    public val purchasing: StorePurchasing = purchasing.make(stack.purchasingContext(catalog))

    public val entitlements: EntitlementResolver = EntitlementResolver(
        purchasing = this.purchasing,
        server = server,
        store = store,
        now = { stack.clock.instant() },
        catalog = catalog,
        overriding = overriding,
        simulating = simulating,
        app = app,
        grace = grace,
        appVersion = "${stack.app.version} (${stack.app.build})",
        onRejected = onRejected,
        onChange = onChange,
    ).also { resolver -> stack.onPersonChange(resolver::personChanged) }
}

public fun AppGrowStack.purchasingContext(catalog: () -> PurchaseCatalog): PurchasingContext =
    PurchasingContext(installId = installId, now = { clock.instant() }, catalog = catalog)

public fun AppGrowStack.purchases(
    purchasing: Purchasing,
    store: EntitlementStore,
    catalog: () -> PurchaseCatalog,
    overriding: EntitlementOverriding? = null,
    simulating: PurchaseSimulating? = null,
    app: AppEntitlementReading? = null,
    grace: Duration = EntitlementResolver.GRACE,
    onRejected: (RejectedTransaction) -> Unit = {},
    onChange: (EntitlementChange) -> Unit = {},
): AppGrowStackPurchases =
    AppGrowStackPurchases(this, purchasing, store, catalog, overriding, simulating, app, grace, onRejected = onRejected, onChange = onChange)

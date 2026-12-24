package com.appgrowstack.stack.purchases

import com.appgrowstack.purchases.EntitlementCache
import com.appgrowstack.purchases.EntitlementChange
import com.appgrowstack.purchases.EntitlementOverriding
import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.EntitlementServer
import com.appgrowstack.purchases.EntitlementStore
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseSimulating
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.PurchasesSdk
import com.appgrowstack.purchases.Purchasing
import com.appgrowstack.purchases.PurchasingContext
import com.appgrowstack.purchases.ServerEntitlement
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.purchases.StoreTransaction
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackMePart
import com.appgrowstack.stack.AppGrowStackRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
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

    override suspend fun send(transactions: List<StoreTransaction>): ServerEntitlement? {
        var last: ServerEntitlement? = null
        for ((store, group) in transactions.groupBy { it.store }) {
            for (chunk in group.chunked(BATCH)) {
                last = call(post(store, chunk)) ?: return null
            }
        }
        return last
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

    private suspend fun call(request: AppGrowStackRequest): ServerEntitlement? = withContext(Dispatchers.IO) {
        try {
            val response = stack.send(request)
            if (response.status !in 200..299) null else kept(response.body.toString(Charsets.UTF_8))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun kept(text: String): ServerEntitlement? = ServerEntitlement.parse(text)?.also {
        stack.me.put(entitlement = Json.parseToJsonElement(text).jsonObject)
    }

    public companion object {
        public const val BATCH: Int = 20
    }
}

public class AppGrowStackPurchases(
    stack: AppGrowStack,
    purchasing: Purchasing,
    store: EntitlementStore,
    catalog: () -> PurchaseCatalog,
    overriding: EntitlementOverriding? = null,
    simulating: PurchaseSimulating? = null,
    server: EntitlementServer = AppGrowStackEntitlementServer(stack),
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
        onChange = onChange,
    )
}

public fun AppGrowStack.purchasingContext(catalog: () -> PurchaseCatalog): PurchasingContext =
    PurchasingContext(installId = installId, now = { clock.instant() }, catalog = catalog)

public fun AppGrowStack.purchases(
    purchasing: Purchasing,
    store: EntitlementStore,
    catalog: () -> PurchaseCatalog,
    overriding: EntitlementOverriding? = null,
    simulating: PurchaseSimulating? = null,
    onChange: (EntitlementChange) -> Unit = {},
): AppGrowStackPurchases = AppGrowStackPurchases(this, purchasing, store, catalog, overriding, simulating, onChange = onChange)

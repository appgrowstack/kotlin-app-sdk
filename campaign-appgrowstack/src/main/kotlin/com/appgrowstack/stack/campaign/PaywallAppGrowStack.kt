package com.appgrowstack.stack.campaign

import com.appgrowstack.campaign.CampaignEngine
import com.appgrowstack.campaign.CampaignRuntime
import com.appgrowstack.campaign.CampaignSdk
import com.appgrowstack.campaign.CampaignSet
import com.appgrowstack.campaign.MemoryOfferWindowStorage
import com.appgrowstack.campaign.OfferWindow
import com.appgrowstack.campaign.OfferWindowPurchase
import com.appgrowstack.campaign.OfferWindowServer
import com.appgrowstack.campaign.OfferWindowState
import com.appgrowstack.campaign.OfferWindowStorage
import com.appgrowstack.campaign.OfferWindows
import com.appgrowstack.campaign.Paywall
import com.appgrowstack.campaign.RemoteScreenEvent
import com.appgrowstack.campaign.RemoteScreenHost
import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackMePart
import com.appgrowstack.stack.AppGrowStackRequest
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

public class AppGrowStackOfferWindowServer(private val stack: AppGrowStack) : OfferWindowServer {
    override suspend fun start(offerId: String, startedAt: Instant): OfferWindow? =
        call("PUT", "/v1/pricing/offer-windows/$offerId", buildJsonObject { put("started_at", startedAt.toEpochMilli()) })?.let(::windowOf)

    override suspend fun list(): List<OfferWindow>? {
        stack.me.refresh()
        return latest
    }

    override val latest: List<OfferWindow>?
        get() = (stack.me.saved[AppGrowStackMePart.OFFER_WINDOWS]?.value as? JsonArray)?.mapNotNull(::windowOf)

    override fun forget(): Unit = stack.me.forget(setOf(AppGrowStackMePart.OFFER_WINDOWS))

    override suspend fun use(offerId: String, purchase: OfferWindowPurchase, purchasedAt: Instant): OfferWindow? =
        call("POST", "/v1/pricing/offer-windows/$offerId/use", buildJsonObject {
            put("product_id", purchase.productId)
            if (purchase.store == PurchaseStore.PLAY_STORE) purchase.basePlan?.let { put("base_plan", it) }
            put("purchased_at", purchasedAt.toEpochMilli())
        })?.let(::windowOf)

    override suspend fun clear(): Boolean = send("DELETE", "/v1/pricing/offer-windows", null)?.status == 204

    private suspend fun call(method: String, path: String, body: JsonObject?): JsonElement? {
        val response = send(method, path, body) ?: return null
        if (response.status !in 200..299) return null
        return runCatching { Json.parseToJsonElement(response.body.toString(Charsets.UTF_8)) }.getOrNull()
    }

    private suspend fun send(method: String, path: String, body: JsonObject?) = withContext(Dispatchers.IO) {
        try {
            val request: AppGrowStackRequest = if (body == null) {
                stack.request(method, path, CampaignSdk.NAME, CampaignSdk.VERSION)
            } else {
                stack.request(method, path, CampaignSdk.NAME, CampaignSdk.VERSION, body = body.toString().toByteArray(Charsets.UTF_8), contentType = "application/json")
            }
            stack.send(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    public companion object {
        public fun windowOf(element: JsonElement): OfferWindow? {
            val o = element as? JsonObject ?: return null
            val id = (o["offer_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val started = (o["started_at"] as? JsonPrimitive)?.longOrNull ?: return null
            val ends = (o["ends_at"] as? JsonPrimitive)?.longOrNull ?: return null
            val state = OfferWindowState.of((o["state"] as? JsonPrimitive)?.content) ?: return null
            val used = (o["used_at"] as? JsonPrimitive)?.longOrNull
            return OfferWindow(id, Instant.ofEpochMilli(started), Instant.ofEpochMilli(ends), state, used?.let(Instant::ofEpochMilli))
        }
    }
}

public fun CampaignSet.purchaseCatalog(): PurchaseCatalog = catalog?.let(PurchaseCatalog::of) ?: PurchaseCatalog.EMPTY

public const val BUNDLED_CAMPAIGNS_FILE: String = "appgrowstack-campaigns.json"

public fun AppGrowStack.offerWindows(
    engine: CampaignEngine,
    storage: OfferWindowStorage = MemoryOfferWindowStorage(),
): OfferWindows = OfferWindows(
    storage = storage,
    server = AppGrowStackOfferWindowServer(this),
    now = { clock.instant() },
    offers = { engine.set?.offers.orEmpty() },
    catalog = { engine.set?.purchaseCatalog() ?: PurchaseCatalog.EMPTY },
)

public fun AppGrowStack.paywall(
    runtime: CampaignRuntime,
    host: RemoteScreenHost,
    entitlements: EntitlementResolver,
    record: (RemoteScreenEvent) -> Unit,
    offerWindows: OfferWindows = offerWindows(runtime.engine),
    bundled: () -> String? = { null },
): Paywall = Paywall(
    runtime = runtime,
    presenter = host,
    purchases = host.purchases,
    entitlements = entitlements,
    offerWindows = offerWindows,
    bundled = bundled,
    record = record,
    clock = clock,
)

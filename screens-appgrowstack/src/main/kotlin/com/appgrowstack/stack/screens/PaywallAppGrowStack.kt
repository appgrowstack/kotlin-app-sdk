package com.appgrowstack.stack.screens

import com.appgrowstack.campaign.CampaignEngine
import com.appgrowstack.campaign.CampaignPlacementDecision
import com.appgrowstack.campaign.CampaignScreenRef
import com.appgrowstack.campaign.CampaignSet
import com.appgrowstack.campaign.CampaignSetLoader
import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.PurchasesSdk
import com.appgrowstack.screens.MemoryOfferWindowStorage
import com.appgrowstack.screens.OfferWindow
import com.appgrowstack.screens.OfferWindowPurchase
import com.appgrowstack.screens.OfferWindowServer
import com.appgrowstack.screens.OfferWindowState
import com.appgrowstack.screens.OfferWindowStorage
import com.appgrowstack.screens.OfferWindows
import com.appgrowstack.screens.Paywall
import com.appgrowstack.screens.PaywallBundled
import com.appgrowstack.screens.PaywallGate
import com.appgrowstack.screens.PaywallLegal
import com.appgrowstack.screens.PaywallOffer
import com.appgrowstack.screens.PaywallPlacement
import com.appgrowstack.screens.RemoteScreens
import com.appgrowstack.screens.ScreenBundleSource
import com.appgrowstack.screens.ScreenDecision
import com.appgrowstack.screens.ScreenEvent
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackRequest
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
import java.time.Instant
import java.util.Base64
import kotlin.coroutines.cancellation.CancellationException

public class AppGrowStackOfferWindowServer(private val stack: AppGrowStack) : OfferWindowServer {
    override suspend fun start(offerId: String, startedAt: Instant): OfferWindow? =
        call("PUT", "/v1/pricing/offer-windows/$offerId", buildJsonObject { put("started_at", startedAt.toEpochMilli()) })?.let(::windowOf)

    override suspend fun list(): List<OfferWindow>? =
        call("GET", "/v1/pricing/offer-windows", null)?.let { root ->
            ((root as? JsonObject)?.get("windows") as? JsonArray)?.mapNotNull(::windowOf)
        }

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
                stack.request(method, path, PurchasesSdk.NAME, PurchasesSdk.VERSION)
            } else {
                stack.request(method, path, PurchasesSdk.NAME, PurchasesSdk.VERSION, body = body.toString().toByteArray(Charsets.UTF_8), contentType = "application/json")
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

public fun CampaignSet.paywallPlacement(name: String): PaywallPlacement =
    PaywallPlacement(name, PaywallGate.of(placements[name]?.fallbackGate) ?: PaywallGate.NONE)

public fun CampaignSet.paywallOffers(): List<PaywallOffer> =
    offers.map { PaywallOffer(it.id, it.offering, it.windowMinutes, it.storeOfferIos, it.storeOfferAndroid) }

public fun CampaignSet.paywallLegal(): PaywallLegal? = legal?.let { PaywallLegal(it.terms, it.privacy) }

public fun CampaignSet.offerStep(offerId: String): ScreenDecision.Show? {
    for (campaign in campaigns) {
        val step = campaign.screen?.flow?.steps?.entries?.firstOrNull { it.value.offer == offerId } ?: continue
        return screenDecision(campaign.id, step.key)
    }
    return null
}

public fun CampaignSet.placementDecision(placement: String): ScreenDecision.Show? {
    val campaign = campaigns.firstOrNull { it.status == "active" && it.screen?.placements?.contains(placement) == true } ?: return null
    return screenDecision(campaign.id)
}

public fun CampaignSet.screenDecision(campaignId: String, step: String? = null): ScreenDecision.Show? {
    val campaign = campaigns.firstOrNull { it.id == campaignId } ?: return null
    val spec = campaign.screen ?: return null
    val flow = spec.flow
    val ref = if (flow == null) spec.screen else flow.steps[step ?: flow.start]?.screen ?: return null
    val bundle = screens[(ref as? CampaignScreenRef.Id)?.id] ?: return null
    val flowScreens = flow?.steps.orEmpty().mapNotNull { (id, s) -> (s.screen as? CampaignScreenRef.Id)?.let { screens[it.id] }?.let { id to it } }.toMap()
    val show = CampaignPlacementDecision.Show(
        campaign.id, bundle, version, 1.0, screens, paywall = spec.paywall, flow = flow?.copy(start = step ?: flow.start), flowScreens = flowScreens,
    )
    return show.toScreenDecision(pricing) { null } as? ScreenDecision.Show
}

public fun CampaignSet.screenDecisionFor(screenId: String, campaignId: String = DEBUG_CAMPAIGN): ScreenDecision.Show? {
    val bundle = screens[screenId] ?: return null
    return CampaignPlacementDecision.Show(campaignId, bundle, version, 1.0, screens).toScreenDecision(pricing) { null } as? ScreenDecision.Show
}

public const val DEBUG_CAMPAIGN: String = "debug"

public class BundledPaywallFile(
    public val set: CampaignSet,
    public val bundles: Map<String, ByteArray>,
) : ScreenBundleSource {
    override suspend fun fetch(sha256: String): ByteArray = bundles[sha256] ?: throw IllegalStateException("not bundled")

    public fun decision(placement: String): ScreenDecision.Show? {
        val campaign = set.campaigns.firstOrNull { c ->
            val spec = c.screen ?: return@firstOrNull false
            c.status == "active" && placement in spec.placements && c.audience == null && spec.screen is CampaignScreenRef.Id
        } ?: return null
        val spec = campaign.screen!!
        val bundle = set.screens[(spec.screen as CampaignScreenRef.Id).id] ?: return null
        val flowScreens = spec.flow?.steps.orEmpty().mapNotNull { (id, s) -> (s.screen as? CampaignScreenRef.Id)?.let { set.screens[it.id] }?.let { id to it } }.toMap()
        val show = CampaignPlacementDecision.Show(campaign.id, bundle, set.version, 1.0, set.screens, paywall = spec.paywall, flow = spec.flow, flowScreens = flowScreens)
        return show.toScreenDecision(set.pricing) { null } as? ScreenDecision.Show
    }

    public companion object {
        public const val RESOURCE: String = "appgrowstack-campaigns.json"

        public fun parse(text: String, engine: CampaignEngine, verify: ((String) -> Boolean)?): BundledPaywallFile? {
            val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
            val setText = when (val raw = root["set"]) {
                is JsonPrimitive -> raw.takeIf { it.isString }?.content
                is JsonObject -> raw.toString()
                else -> null
            } ?: return null
            if (verify != null && !verify(setText)) return null
            val set = (CampaignSetLoader.load(setText, engine.registry) as? CampaignSetLoader.Result.Loaded)?.set ?: return null
            val decoder = Base64.getDecoder()
            val bundles = (root["bundles"] as? JsonObject).orEmpty().mapNotNull { (sha, value) ->
                val encoded = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
                runCatching { decoder.decode(encoded) }.getOrNull()?.let { sha to it }
            }.toMap()
            return BundledPaywallFile(set, bundles)
        }
    }
}

public class AppGrowStackBundledPaywall(
    private val screens: RemoteScreens,
    private val load: () -> BundledPaywallFile?,
) : PaywallBundled {
    public val file: BundledPaywallFile? by lazy { runCatching(load).getOrNull() }

    override suspend fun decision(placement: String): ScreenDecision.Show? {
        val file = file ?: return null
        val decision = file.decision(placement) ?: return null
        val hashes = (listOf(decision.screen) + decision.flowScreens.values).map { it.sha256 }.toSet()
        screens.bundles.prefetch(hashes, file)
        return decision
    }
}

public fun AppGrowStack.offerWindows(
    engine: CampaignEngine,
    storage: OfferWindowStorage = MemoryOfferWindowStorage(),
): OfferWindows = OfferWindows(
    storage = storage,
    server = AppGrowStackOfferWindowServer(this),
    now = { clock.instant() },
    offers = { engine.set?.paywallOffers().orEmpty() },
    catalog = { engine.set?.purchaseCatalog() ?: PurchaseCatalog.EMPTY },
)

public fun AppGrowStack.paywall(
    screens: RemoteScreens,
    engine: CampaignEngine,
    entitlements: EntitlementResolver,
    offerWindows: OfferWindows = offerWindows(engine),
    bundled: (() -> String?)? = null,
    facts: suspend () -> Map<String, JsonPrimitive> = { emptyMap() },
    record: (ScreenEvent) -> Unit = {},
): Paywall {
    val file = bundled?.let { read -> AppGrowStackBundledPaywall(screens) { read()?.let { BundledPaywallFile.parse(it, engine, setVerifier) } } }
    val set = { engine.set ?: file?.file?.set }
    return Paywall(
        screens = screens,
        entitlements = entitlements,
        offerWindows = offerWindows,
        placements = { name -> set()?.paywallPlacement(name) ?: PaywallPlacement(name) },
        legal = { set()?.paywallLegal() },
        bundled = file,
        offerStep = { offerId -> engine.set?.offerStep(offerId) },
        unconditional = { placement -> engine.set?.placementDecision(placement) },
        facts = { entitlements.current.facts() + facts() },
        record = record,
        clock = clock,
    )
}

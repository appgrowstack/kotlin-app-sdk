package com.appgrowstack.stack.screens

import com.appgrowstack.campaign.CampaignDismissal
import com.appgrowstack.campaign.CampaignEngine
import com.appgrowstack.campaign.CampaignFlow
import com.appgrowstack.campaign.CampaignPaywall
import com.appgrowstack.campaign.CampaignScreenRef
import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.screens.PaywallCloseButton
import com.appgrowstack.screens.PaywallGate
import com.appgrowstack.screens.PaywallValues
import com.appgrowstack.screens.ScreenFlow
import com.appgrowstack.screens.ScreenPurchases
import java.util.Locale
import com.appgrowstack.campaign.CampaignPreview
import com.appgrowstack.campaign.CampaignPlacementDecision
import com.appgrowstack.campaign.CampaignPriceTier
import com.appgrowstack.campaign.CampaignScreenBundle
import com.appgrowstack.campaign.CampaignScreenPresented
import com.appgrowstack.campaign.CampaignValue
import com.appgrowstack.config.RemoteConfigValues
import com.appgrowstack.screens.RemoteScreens
import com.appgrowstack.screens.ScreenAction
import com.appgrowstack.screens.ScreenBundleRef
import com.appgrowstack.screens.ScreenBundleSource
import com.appgrowstack.screens.ScreenBundleStore
import com.appgrowstack.screens.ScreenClose
import com.appgrowstack.screens.ScreenCloseHow
import com.appgrowstack.screens.ScreenDecider
import com.appgrowstack.screens.ScreenDeclineSignal
import com.appgrowstack.screens.ScreenDecision
import com.appgrowstack.screens.ScreenEvent
import com.appgrowstack.screens.ScreenKind
import com.appgrowstack.screens.ScreenPlacement
import com.appgrowstack.screens.ScreenPresentationStyle
import com.appgrowstack.screens.ScreenPresented
import com.appgrowstack.screens.ScreensSdk
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.onPreview
import com.appgrowstack.stack.AppGrowStackRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

public class ScreenBundleFetchFailure(public val status: Int) : Exception("bundle fetch failed with $status")

public class AppGrowStackScreenBundleSource(private val stack: AppGrowStack) : ScreenBundleSource {
    override suspend fun fetch(sha256: String): ByteArray = withContext(Dispatchers.IO) {
        val base = stack.request("GET", "/v1/screens/bundles/${stack.publicKey}/$sha256", ScreensSdk.NAME, ScreensSdk.VERSION)
        val headers = base.headers.filterKeys { it == "AppGrowStack-Client" }
        val response = stack.send(AppGrowStackRequest(base.method, base.url, headers, null))
        if (response.status != 200) throw ScreenBundleFetchFailure(response.status)
        response.body
    }
}

public fun AppGrowStack.screenBundleSource(): AppGrowStackScreenBundleSource = AppGrowStackScreenBundleSource(this)

public fun CampaignScreenBundle.toScreenBundle(): ScreenBundleRef? {
    val kind = ScreenKind.of(kind) ?: return null
    return ScreenBundleRef(
        id, sha256, kind, scriptSha256, fallback, minHost["android"], facts, swipeToDismiss, ScreenPresentationStyle.of(presentation), ScreenClose.of(close),
        dismissAfterSeconds,
    )
}

public fun List<CampaignPriceTier>.offeringFor(tier: String?): String? =
    (firstOrNull { it.id == tier } ?: firstOrNull { it.default })?.offering

public fun CampaignPaywall.toPaywallValues(): PaywallValues =
    PaywallValues(PaywallGate.of(gate), PaywallCloseButton.of(closeButton), offering)

public fun CampaignFlow.toScreenFlow(): ScreenFlow = ScreenFlow(
    start,
    steps.mapValues { (_, step) ->
        val screen = when (val ref = step.screen) {
            is CampaignScreenRef.Id -> ref.id
            is CampaignScreenRef.Param -> ref.key
        }
        ScreenFlow.Step(screen, step.offering, step.offer, step.next)
    },
)

public fun CampaignPlacementDecision.Show.toScreenDecision(pricing: List<CampaignPriceTier>, priceTier: () -> String?): ScreenDecision {
    val bundle = screen.toScreenBundle() ?: return ScreenDecision.Skip("unknown_kind")
    val fixed = paywall?.offering
    val tier = if (fixed == null) priceTier() else null
    return ScreenDecision.Show(
        campaign = campaign,
        screen = bundle,
        screens = screens.values.mapNotNull { it.toScreenBundle() }.associateBy { it.id },
        setVersion = setVersion,
        priceTier = tier,
        offering = fixed ?: pricing.offeringFor(tier),
        params = params,
        paywall = paywall?.toPaywallValues(),
        flow = flow?.toScreenFlow(),
        flowScreens = flowScreens.mapNotNull { (id, b) -> b.toScreenBundle()?.let { id to it } }.toMap(),
    )
}

public class CampaignScreenDecider(
    private val engine: CampaignEngine,
    private val priceTier: () -> String? = { null },
    private val priceExposure: () -> ScreenEvent? = { null },
) : ScreenDecider {
    override suspend fun decide(placement: String): ScreenDecision = screen(engine.place(placement))

    override suspend fun decide(placement: String, signal: Map<String, JsonPrimitive>): ScreenDecision =
        screen(engine.place(placement, signal.mapValues { (_, v) -> v.signalValue() }))

    override suspend fun peek(placement: String): ScreenDecision = screen(engine.peek(placement))

    override suspend fun peek(placement: String, signal: Map<String, JsonPrimitive>): ScreenDecision =
        screen(engine.peek(placement, signal.mapValues { (_, v) -> v.signalValue() }))

    private fun screen(decided: CampaignPlacementDecision): ScreenDecision = when (val decision = decided) {
        is CampaignPlacementDecision.Skip -> ScreenDecision.Skip(decision.reason)
        is CampaignPlacementDecision.Show -> decision.toScreenDecision(engine.set?.pricing.orEmpty(), priceTier)
    }

    override suspend fun shown(decision: ScreenDecision.Show, placement: String): List<ScreenEvent> {
        engine.screenShown(decision.campaign, placement, popup = !decision.screen.isInline, exposed = decision.params)
        val pricedPaywall = decision.screen.kind == ScreenKind.PAYWALL && decision.priceTier != null
        return listOfNotNull(if (pricedPaywall) priceExposure() else null)
    }

    override suspend fun closed(decision: ScreenDecision.Show, placement: String, how: ScreenCloseHow) {
        engine.screenClosed(decision.campaign, decision.setVersion, placement, how.dismissal)
    }

    override suspend fun presented(decision: ScreenDecision.Show, placement: String, presented: ScreenPresented) {
        engine.screenPresented(decision.campaign, decision.setVersion, placement, presented.toCampaign())
    }

    override suspend fun declined(signal: ScreenDeclineSignal) {
        engine.paywallDeclined()
    }

    override val declines: Int get() = engine.paywallDeclines
}

private fun JsonPrimitive.signalValue(): CampaignValue = when {
    isString -> CampaignValue.of(content)
    content == "true" || content == "false" -> CampaignValue.of(content.toBoolean())
    content.toLongOrNull() != null -> CampaignValue.of(content.toLong())
    else -> content.toDoubleOrNull()?.let(CampaignValue::of) ?: CampaignValue.of(content)
}

internal val ScreenCloseHow.dismissal: CampaignDismissal?
    get() = when (this) {
        ScreenCloseHow.CLOSE_BUTTON -> CampaignDismissal.CLOSE_BUTTON
        ScreenCloseHow.SWIPE -> CampaignDismissal.SWIPE_DOWN
        ScreenCloseHow.ACTION -> CampaignDismissal.SECONDARY
        ScreenCloseHow.PURCHASED -> null
    }

public fun ScreenPresented.toCampaign(): CampaignScreenPresented = CampaignScreenPresented(
    screen = screen,
    render = CampaignScreenPresented.Render.entries.first { it.code == render.code },
    miss = CampaignScreenPresented.Miss.entries.first { it.code == miss.code },
    fallbackReason = fallbackReason?.let { reason -> CampaignScreenPresented.FallbackReason.entries.first { it.code == reason.code } },
    registerMs = registerMs,
    decideMs = decideMs,
    factsMs = factsMs,
    readyMs = readyMs,
    presentMs = presentMs,
    presentedMs = presentedMs,
)

public fun AppGrowStack.remoteScreens(
    engine: CampaignEngine,
    placements: List<ScreenPlacement>,
    purchasing: StorePurchasing,
    directory: File,
    record: (ScreenEvent) -> Unit,
    actions: Map<String, ScreenAction> = emptyMap(),
    urlHosts: Set<String> = emptySet(),
    onAction: suspend (name: String, args: JsonObject) -> Unit = { _, _ -> },
    config: RemoteConfigValues? = null,
    paywallCount: (() -> Int)? = null,
    entitlements: EntitlementResolver? = null,
): RemoteScreens {
    record(startEvent())
    onPreview { link -> engine.preview = CampaignPreview(link.campaigns.map { CampaignPreview.Entry(it.campaign, it.screen) }) }
    val screens = RemoteScreens(
        decider = CampaignScreenDecider(
            engine,
            priceTier = { segments.priceTier() },
            priceExposure = { segments.priceExposure(config?.setVersion ?: 0)?.let { ScreenEvent(it.name, it.params) } },
        ),
        placements = placements,
        bundles = ScreenBundleStore(directory),
        purchases = ScreenPurchases(purchasing, entitlements, locale = { Locale.forLanguageTag(app.lang) }),
        record = record,
        lang = { app.lang },
        region = { app.region },
        actions = actions,
        urlHosts = urlHosts,
        onAction = onAction,
        clock = clock,
        paywallCount = paywallCount,
        bundleSource = screenBundleSource(),
    )
    engine.screenOpener = { placement, signal -> screens.registerAfter(placement, signal.mapValues { it.value.toJson() }) }
    return screens
}

public fun AppGrowStack.startEvent(): ScreenEvent =
    ScreenEvent("sdk_start", buildJsonObject { put("sdk", "appgrowstack"); put("ms", startMs) })

public suspend fun RemoteScreens.prefetch(engine: CampaignEngine, source: ScreenBundleSource): Set<String> {
    val hashes = engine.set?.screens?.values?.map { it.sha256 }?.toSet() ?: return emptySet()
    val kept = bundles.prefetch(hashes, source)
    bundles.prune(hashes)
    if (engine.set != null) dropStale(keeping = hashes)
    return kept
}

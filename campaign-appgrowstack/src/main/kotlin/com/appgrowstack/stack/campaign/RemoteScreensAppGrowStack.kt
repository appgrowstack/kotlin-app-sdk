package com.appgrowstack.stack.campaign

import com.appgrowstack.campaign.AiSurfaces
import com.appgrowstack.campaign.CampaignEngine
import com.appgrowstack.campaign.CampaignFacts
import com.appgrowstack.campaign.CampaignPreview
import com.appgrowstack.campaign.CampaignPricing
import com.appgrowstack.campaign.CampaignRuntime
import com.appgrowstack.campaign.CampaignSdk
import com.appgrowstack.campaign.RemoteScreenAppAction
import com.appgrowstack.campaign.RemoteScreenApply
import com.appgrowstack.campaign.RemoteScreenApplyResult
import com.appgrowstack.campaign.RemoteScreenBundleFetching
import com.appgrowstack.campaign.RemoteScreenBundles
import com.appgrowstack.campaign.RemoteScreenEvent
import com.appgrowstack.campaign.RemoteScreenHost
import com.appgrowstack.campaign.RemoteScreenPurchases
import com.appgrowstack.config.RemoteConfigValues
import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackMisconfiguration
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.onPersonChange
import com.appgrowstack.stack.onPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.Locale

public class AppGrowStackScreenBundleFailure(public val status: Int) : Exception("bundle fetch failed with $status")

public class AppGrowStackScreenBundleFetcher(private val stack: AppGrowStack) : RemoteScreenBundleFetching {
    override suspend fun fetch(sha256: String): ByteArray = withContext(Dispatchers.IO) {
        val base = stack.request("GET", "/v1/screens/bundles/${stack.publicKey}/$sha256", CampaignSdk.NAME, CampaignSdk.VERSION)
        val headers = base.headers.filterKeys { it == "AppGrowStack-Client" }
        val response = stack.send(AppGrowStackRequest(base.method, base.url, headers, null))
        if (response.status != 200) throw AppGrowStackScreenBundleFailure(response.status)
        response.body
    }
}

public fun AppGrowStack.startEvent(): RemoteScreenEvent =
    RemoteScreenEvent("sdk_start", buildJsonObject { put("sdk", "appgrowstack"); put("ms", startMs) })

private fun misconfiguredEvent(reason: AppGrowStackMisconfiguration): RemoteScreenEvent =
    RemoteScreenEvent("sdk_misconfigured", buildJsonObject { put("sdk", "appgrowstack"); put("reason", reason.wire) })

public fun AppGrowStack.campaignPricing(
    record: (RemoteScreenEvent) -> Unit,
    config: RemoteConfigValues? = null,
): CampaignPricing = CampaignPricing(
    personTier = { segments.priceTier() },
    assignmentSource = assignmentSource,
    storefront = storefront,
    refresh = { me.refresh() },
    exposed = { segments.priceExposure(config?.setVersion ?: 0)?.let { record(RemoteScreenEvent(it.name, it.params)) } },
)

public fun AppGrowStack.remoteScreenHost(
    purchasing: StorePurchasing,
    directory: File,
    record: (RemoteScreenEvent) -> Unit,
    entitlements: EntitlementResolver? = null,
    actions: Map<String, RemoteScreenAppAction> = emptyMap(),
    urlHosts: Set<String> = emptySet(),
    onAction: suspend (name: String, args: JsonObject) -> Unit = { _, _ -> },
    paywallCount: (() -> Int)? = null,
    aiSurfaces: AiSurfaces? = null,
    applies: Map<String, RemoteScreenAppAction> = emptyMap(),
    onApply: suspend (RemoteScreenApply) -> RemoteScreenApplyResult = { RemoteScreenApplyResult.FAILED },
): RemoteScreenHost {
    record(startEvent())
    misconfiguration?.let { record(misconfiguredEvent(it)) }
    return RemoteScreenHost(
        bundles = RemoteScreenBundles(directory),
        purchases = RemoteScreenPurchases(purchasing, entitlements, locale = { Locale.forLanguageTag(app.lang) }),
        record = record,
        lang = { app.lang },
        region = { app.region },
        actions = actions,
        urlHosts = urlHosts,
        onAction = onAction,
        clock = clock,
        paywallCount = paywallCount,
        bundleFetcher = AppGrowStackScreenBundleFetcher(this),
        aiSurfaces = aiSurfaces,
        applies = applies,
        onApply = onApply,
    ).also { host -> onPersonChange(host::personChanged) }
}

public fun AppGrowStack.campaignRuntime(
    campaigns: CampaignEngine,
    host: RemoteScreenHost,
    record: (RemoteScreenEvent) -> Unit,
    facts: CampaignFacts = CampaignFacts(),
    config: RemoteConfigValues? = null,
): CampaignRuntime {
    val runtime = CampaignRuntime(campaigns, host, facts, campaignPricing(record, config))
    onPreview { link -> runtime.preview(CampaignPreview(link.campaigns.map { CampaignPreview.Entry(it.campaign, it.screen) })) }
    return runtime
}

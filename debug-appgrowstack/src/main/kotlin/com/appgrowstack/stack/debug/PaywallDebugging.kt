package com.appgrowstack.stack.debug

import com.appgrowstack.campaign.CampaignEngine
import com.appgrowstack.campaign.CampaignType
import com.appgrowstack.debug.DebugCampaignRow
import com.appgrowstack.debug.DebugCampaigns
import com.appgrowstack.debug.DebugOfferRow
import com.appgrowstack.debug.DebugOffers
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.screens.OfferWindows
import com.appgrowstack.screens.Paywall
import com.appgrowstack.screens.PaywallPreview
import com.appgrowstack.screens.PaywallTrace
import com.appgrowstack.stack.screens.DEBUG_CAMPAIGN
import com.appgrowstack.stack.screens.screenDecision
import com.appgrowstack.stack.screens.screenDecisionFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

public class PaywallDebugging private constructor(
    private val base: CampaignEngineDebugging,
    private val engine: CampaignEngine,
    private val paywall: Paywall,
    private val scope: CoroutineScope,
) : DebugCampaigns by base {
    public constructor(engine: CampaignEngine, paywall: Paywall, publication: AppEnvironment.Value, scope: CoroutineScope) :
        this(CampaignEngineDebugging(engine, publication), engine, paywall, scope)

    override fun campaigns(): List<DebugCampaignRow> {
        val specs = engine.set?.campaigns.orEmpty().associateBy { it.id }
        val last = paywall.traces.value.filter { it.campaign != null }.associateBy { it.campaign }
        return base.campaigns().map { row ->
            val spec = specs[row.id]?.screen
            row.copy(
                paywall = spec?.paywall?.gate ?: row.paywall,
                lastOutcome = last[row.id]?.outcome?.wire ?: row.lastOutcome,
            )
        }
    }

    override fun steps(campaign: String): List<String> =
        engine.set?.campaigns?.firstOrNull { it.id == campaign }?.screen?.flow?.steps?.keys?.toList().orEmpty()

    override fun traces(): List<JsonObject> = paywall.traces.value.reversed().map(::json)

    override suspend fun explain(trigger: String): List<JsonObject> = listOf(json(trigger, paywall.presentationResult(trigger)))

    override suspend fun presentPlacement(placement: String): Boolean {
        if (!paywall.presentationResult(placement).shows) return base.presentPlacement(placement)
        scope.launch { paywall.recommend(placement) }
        return true
    }

    override suspend fun presentCampaign(campaign: String, step: String?): Boolean {
        val found = engine.set?.campaigns?.firstOrNull { it.id == campaign } ?: return false
        if (found.type != CampaignType.SCREEN) return base.presentCampaign(campaign, step)
        val decision = engine.set?.screenDecision(campaign, step) ?: return false
        val placement = found.screen?.placements?.firstOrNull() ?: return false
        scope.launch { paywall.presentUnconditionally(placement, decision) }
        return true
    }

    override suspend fun presentScreen(screen: String, placement: String?): Boolean {
        val decision = engine.set?.screenDecisionFor(screen) ?: return false
        scope.launch { paywall.presentUnconditionally(placement ?: DEBUG_CAMPAIGN, decision) }
        return true
    }

    private companion object {
        fun json(trace: PaywallTrace): JsonObject = buildJsonObject {
            put("placement", trace.placement)
            put("campaign", trace.campaign)
            put("shown", trace.shown.wire)
            put("gate", trace.gate?.wire)
            put("close_button_shown", trace.closeButtonShown)
            put("outcome", trace.outcome.wire)
            put("feature_called", trace.featureCalled)
            put("at", trace.at.toString())
            put("ms", trace.ms)
        }

        fun json(placement: String, preview: PaywallPreview): JsonObject = buildJsonObject {
            put("placement", placement)
            put("campaign", preview.campaign)
            put("shown", preview.shown.wire)
            put("gate", preview.gate?.wire)
            put("close_button_shown", preview.closeButtonShown)
        }
    }
}

public class OfferWindowsDebugging(private val windows: OfferWindows) : DebugOffers {
    override fun offers(): List<DebugOfferRow> {
        val unsent = windows.unsent
        return windows.all.map { w -> DebugOfferRow(w.offerId, w.state.wire, w.startedAt, w.endsAt, synced = w.offerId !in unsent) }
    }

    override suspend fun clear(server: Boolean) {
        if (server) windows.clear() else windows.forget()
    }
}

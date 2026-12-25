package com.appgrowstack.stack

import com.appgrowstack.campaign.AiSurfaceRequest
import com.appgrowstack.campaign.OfferWindowPurchase
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.stack.campaign.AppGrowStackOfferWindowServer
import com.appgrowstack.stack.campaign.AppGrowStackScreenBundleFetcher
import com.appgrowstack.stack.campaign.aiSurfaceSource
import com.appgrowstack.stack.campaign.campaignSource
import com.appgrowstack.stack.config.configSource
import kotlinx.coroutines.flow.collect

internal val campaignConnectorCalls: List<ConnectorCall> = listOf(
    ConnectorCall("getCampaignSet") { it.campaignSource().fetch(null) },
    ConnectorCall("getConfigSet") { it.configSource().fetch(null) },
    ConnectorCall("getScreenBundle") { AppGrowStackScreenBundleFetcher(it).fetch(DIGEST) },
    ConnectorCall("startOfferWindow") { AppGrowStackOfferWindowServer(it).start("year_one", START) },
    ConnectorCall("getMe", "offer windows") { AppGrowStackOfferWindowServer(it).list() },
    ConnectorCall("useOfferWindow") { AppGrowStackOfferWindowServer(it).use("year_one", OfferWindowPurchase(PurchaseStore.PLAY_STORE, "p"), START) },
    ConnectorCall("createAiSurface") { it.aiSurfaceSource { null }.compose(AiSurfaceRequest("home_week", "ja", emptyMap(), emptySet()), "user").collect() },
    ConnectorCall("createAiFeedback") { it.aiSurfaceSource { null }.reportBad("aic_A1b2C3d4E5f6G7h8I9j0", "user") },
    ConnectorCall("clearOfferWindows") { AppGrowStackOfferWindowServer(it).clear() },
)

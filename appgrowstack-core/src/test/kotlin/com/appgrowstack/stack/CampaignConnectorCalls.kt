package com.appgrowstack.stack

import com.appgrowstack.campaign.OfferWindowPurchase
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.stack.campaign.AppGrowStackOfferWindowServer
import com.appgrowstack.stack.campaign.AppGrowStackScreenBundleFetcher
import com.appgrowstack.stack.campaign.campaignSource
import com.appgrowstack.stack.config.configSource

internal val campaignConnectorCalls: List<ConnectorCall> = listOf(
    ConnectorCall("getCampaignSet") { it.campaignSource().fetch(null) },
    ConnectorCall("getConfigSet") { it.configSource().fetch(null) },
    ConnectorCall("getScreenBundle") { AppGrowStackScreenBundleFetcher(it).fetch(DIGEST) },
    ConnectorCall("startOfferWindow") { AppGrowStackOfferWindowServer(it).start("year_one", START) },
    ConnectorCall("getMe", "offer windows") { AppGrowStackOfferWindowServer(it).list() },
    ConnectorCall("useOfferWindow") { AppGrowStackOfferWindowServer(it).use("year_one", OfferWindowPurchase(PurchaseStore.PLAY_STORE, "p"), START) },
    ConnectorCall("clearOfferWindows") { AppGrowStackOfferWindowServer(it).clear() },
)

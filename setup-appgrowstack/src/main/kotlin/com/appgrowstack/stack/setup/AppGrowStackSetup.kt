package com.appgrowstack.stack.setup

import com.appgrowstack.analytics.AnalyticsClient
import com.appgrowstack.campaign.CampaignEngine
import com.appgrowstack.campaign.CampaignEvent
import com.appgrowstack.campaign.RemoteScreenEvent
import com.appgrowstack.config.ConfigEvent
import com.appgrowstack.links.AppLinks
import com.appgrowstack.links.AppLinksStorage
import com.appgrowstack.links.AppRoutes
import com.appgrowstack.links.AttributionReporter
import com.appgrowstack.sessions.AppSessions
import com.appgrowstack.stack.AppGrowStack
import java.util.concurrent.atomic.AtomicBoolean

public class AppGrowStackSetup(
    public val stack: AppGrowStack?,
    public val sessions: AppSessions? = null,
    public val attribution: AttributionReporter? = null,
    private val startCapture: () -> Unit = {},
) {
    public val tap: AppGrowStackEventTap = AppGrowStackEventTap().also { tap -> sessions?.let(tap::connect) }

    private val startedOnce = AtomicBoolean(false)

    public val started: Boolean get() = startedOnce.get()

    @Volatile
    private var links: AppLinks? = null

    public fun connect(campaigns: CampaignEngine): Unit = tap.connect(campaigns::observe, stack?.activity)

    public fun campaignRecord(analytics: AnalyticsClient): (CampaignEvent) -> Unit = { event ->
        analytics.track(CampaignAnalyticsEvent(event))
        stack?.activity?.recordShown(event)
    }

    public fun remoteScreenRecord(analytics: AnalyticsClient): (RemoteScreenEvent) -> Unit = { analytics.track(RemoteScreenAnalyticsEvent(it)) }

    public fun configRecord(analytics: AnalyticsClient): (ConfigEvent) -> Unit = { analytics.track(ConfigAnalyticsEvent(it)) }

    public suspend fun start() {
        if (!startedOnce.compareAndSet(false, true)) return
        startCapture()
        reportAttribution()
    }

    public suspend fun refresh() {
        if (started) reportAttribution()
    }

    public fun noteOpenedUrl(url: String) {
        attribution?.noteOpenedUrl(url)
    }

    public fun links(
        routes: AppRoutes,
        analytics: AnalyticsClient,
        storage: AppLinksStorage,
        openStart: () -> Unit = {},
    ): AppLinks = AppLinks(routes, attribution, storage, openStart, record = { analytics.track(LinkAnalyticsEvent(it)) }).also { links = it }

    private suspend fun reportAttribution() {
        val answer = attribution?.reportIfNeeded() ?: return
        links?.deliver(answer)
    }
}

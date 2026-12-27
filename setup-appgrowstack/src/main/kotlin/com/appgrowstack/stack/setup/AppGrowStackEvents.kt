package com.appgrowstack.stack.setup

import com.appgrowstack.analytics.AnalyticsClient
import com.appgrowstack.analytics.AnalyticsEvent
import com.appgrowstack.analytics.AnalyticsValue
import com.appgrowstack.campaign.CampaignEvent
import com.appgrowstack.campaign.CampaignValue
import com.appgrowstack.campaign.RemoteScreenEvent
import com.appgrowstack.config.ConfigEvent
import com.appgrowstack.links.AppLinks
import com.appgrowstack.links.LinkEvent
import com.appgrowstack.links.LinkEventValue
import com.appgrowstack.links.LinkFactValue
import com.appgrowstack.sessions.AppSessions
import com.appgrowstack.sessions.SessionValue
import com.appgrowstack.stack.AppGrowStackActivity
import com.appgrowstack.stack.sessions.sessionEventProps
import kotlinx.serialization.json.JsonElement
import java.time.Instant

public data class CampaignAnalyticsEvent(val event: CampaignEvent) : AnalyticsEvent {
    override val name: String get() = event.name
    override val parameters: Map<String, AnalyticsValue> get() = event.params.mapValues { it.value.toAnalytics() }
}

public data class RemoteScreenAnalyticsEvent(val event: RemoteScreenEvent) : AnalyticsEvent {
    override val name: String get() = event.name
    override val parameters: Map<String, AnalyticsValue>
        get() = scalars(event.params).mapValues { (key, value) ->
            if (key == "nth" && value is AnalyticsValue.Count) occurrenceBand(value.value.toLong()) else value
        }
}

private const val LAST_OCCURRENCE_BAND = 11L

private fun occurrenceBand(nth: Long): AnalyticsValue = AnalyticsValue.Text(
    when {
        nth < 1 -> "0"
        nth >= LAST_OCCURRENCE_BAND -> "${LAST_OCCURRENCE_BAND}_plus"
        else -> "${nth}_$nth"
    },
)

public data class ConfigAnalyticsEvent(val event: ConfigEvent) : AnalyticsEvent {
    override val name: String get() = event.name
    override val parameters: Map<String, AnalyticsValue> get() = scalars(event.params)
}

public data class LinkAnalyticsEvent(val event: LinkEvent) : AnalyticsEvent {
    override val name: String get() = event.name
    override val parameters: Map<String, AnalyticsValue>
        get() = event.parameters.mapValues { (_, value) ->
            when (value) {
                is LinkEventValue.Text -> AnalyticsValue.Text(value.value)
                is LinkEventValue.Flag -> AnalyticsValue.Flag(value.value)
            }
        }
}

public val AppLinks.campaignFacts: Map<String, CampaignValue>
    get() = facts.mapValues { (_, value) ->
        when (value) {
            is LinkFactValue.Text -> CampaignValue.of(value.value)
            is LinkFactValue.Count -> CampaignValue.of(value.value)
        }
    }

public object AppGrowStackEventKinds {
    private val PREFIXES = listOf("campaign", "survey_", "screen_", "sdk_")
    private val APP_LINK_KINDS = setOf("app", "deferred")
    private const val LINK_OPENED = "link_opened"

    public fun isMadeBySdk(name: String): Boolean = PREFIXES.any(name::startsWith) || name == "app_updated" || name == LINK_OPENED

    public fun isMadeBySdk(event: AnalyticsEvent): Boolean {
        val kind = (event.parameters["kind"] as? AnalyticsValue.Text)?.value
        return isMadeBySdk(event.name) && !(event.name == LINK_OPENED && kind in APP_LINK_KINDS)
    }
}

public class AppGrowStackEventTap(private val now: () -> Instant = Instant::now) : AnalyticsClient {
    private class Campaigns(val observe: (String, Map<String, CampaignValue>) -> Unit, val activity: AppGrowStackActivity?)

    @Volatile
    private var campaigns: Campaigns? = null

    @Volatile
    private var sessions: AppSessions? = null

    public fun connect(observe: (name: String, props: Map<String, CampaignValue>) -> Unit, activity: AppGrowStackActivity?) {
        campaigns = Campaigns(observe, activity)
    }

    public fun connect(sessions: AppSessions) {
        this.sessions = sessions
    }

    public val sessionProps: Map<String, String> get() = sessionEventProps(sessions)

    override fun track(event: AnalyticsEvent) {
        sessions?.observe(event.name, event.parameters.mapValues { it.value.toSession() })
        val campaigns = campaigns ?: return
        val isScreenView = event.name == SCREEN_VIEWED
        if (!isScreenView && AppGrowStackEventKinds.isMadeBySdk(event)) return
        campaigns.observe(event.name, event.parameters.mapValues { it.value.toCampaign() })
        if (isScreenView) return
        campaigns.activity?.record(AppGrowStackActivity.Event(event.name, now(), event.parameters.mapValues { it.value.toActivity() }))
    }

    private companion object {
        const val SCREEN_VIEWED = "screen_viewed"
    }
}

public fun AppGrowStackActivity.recordShown(event: CampaignEvent, at: Instant = Instant.now()) {
    if (event.name != "campaign_shown") return
    val campaign = (event.params["campaign"] as? CampaignValue.StringValue)?.value ?: return
    val version = (event.params["set_version"] as? CampaignValue.IntValue)?.value ?: return
    record(AppGrowStackActivity.ShownCampaign(campaign, version.toInt(), at))
}

private fun scalars(params: Map<String, JsonElement>): Map<String, AnalyticsValue> =
    params.mapNotNull { (key, value) -> CampaignValue.fromJson(value)?.let { key to it.toAnalytics() } }.toMap()

private fun CampaignValue.toAnalytics(): AnalyticsValue = when (this) {
    is CampaignValue.StringValue -> AnalyticsValue.Text(value)
    is CampaignValue.IntValue -> AnalyticsValue.Count(value)
    is CampaignValue.DoubleValue -> AnalyticsValue.Number(value)
    is CampaignValue.BoolValue -> AnalyticsValue.Flag(value)
}

private fun AnalyticsValue.toCampaign(): CampaignValue = when (this) {
    is AnalyticsValue.Text -> CampaignValue.of(value)
    is AnalyticsValue.Count -> CampaignValue.of(value)
    is AnalyticsValue.Number -> CampaignValue.of(value)
    is AnalyticsValue.Flag -> CampaignValue.of(value)
}

private fun AnalyticsValue.toSession(): SessionValue = when (this) {
    is AnalyticsValue.Text -> SessionValue.Text(value)
    is AnalyticsValue.Count -> SessionValue.Integer(value)
    is AnalyticsValue.Number -> SessionValue.Decimal(value)
    is AnalyticsValue.Flag -> SessionValue.Flag(value)
}

private fun AnalyticsValue.toActivity(): AppGrowStackActivity.Value = when (this) {
    is AnalyticsValue.Text -> AppGrowStackActivity.Value.Text(value)
    is AnalyticsValue.Count -> AppGrowStackActivity.Value.Integer(value)
    is AnalyticsValue.Number -> AppGrowStackActivity.Value.Decimal(value)
    is AnalyticsValue.Flag -> AppGrowStackActivity.Value.Flag(value)
}

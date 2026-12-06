package com.appgrowstack.stack.campaign

import com.appgrowstack.campaign.CampaignParamType
import com.appgrowstack.campaign.CampaignValue
import com.appgrowstack.config.RemoteConfigValues
import com.appgrowstack.config.BundledConfigSetSource
import com.appgrowstack.config.ConfigEvent
import com.appgrowstack.experiment.Assignment
import com.appgrowstack.experiment.AssignmentSource
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConfigCampaignParamsTest {
    private val set = """
        {"schema_version":1,"project":"gamification-app","version":5,"flags":{
          "paywall.screen":{"type":"string","default":"paywall_current_v1"},
          "trial.headline":{"type":"text","default":{"ja":"2日間、無料で"}},
          "trial.days":{"type":"int","default":2}
        },
        "experiments":[{"id":"paywall-screen","layer":"paywall","variants":[
          {"name":"current","weight":1,"values":{"paywall.screen":"paywall_current_v1"}},
          {"name":"dark_gold","weight":1,"values":{"paywall.screen":"paywall_dark_gold_v1"}}],
          "starts_at":"2026-12-01T00:00:00Z","ends_at":null}]}
    """.trimIndent()

    private suspend fun params(lang: String, events: MutableList<ConfigEvent>) = RemoteConfigValues(
        source = BundledConfigSetSource { set }, bundled = { set },
        assignment = { Assignment("A1B2C3D4-0000-4000-8000-000000000001", AssignmentSource.ANDROID_ID) },
        facts = { mapOf("lang" to JsonPrimitive(lang)) },
        clock = Clock.fixed(Instant.parse("2026-12-10T03:00:00Z"), ZoneOffset.UTC),
        record = { events += it },
    ).also { it.start() }.campaignParams()

    @Test
    fun readsTheConfigValueAndExposesWithTheScreenSurface() = runTest {
        val events = mutableListOf<ConfigEvent>()
        val params = params("ja", events)
        val screen = params.read("paywall.screen", CampaignParamType.STRING) as CampaignValue.StringValue
        assertEquals(true, screen.value in setOf("paywall_current_v1", "paywall_dark_gold_v1"))
        assertEquals(CampaignValue.of("2日間、無料で"), params.read("trial.headline", CampaignParamType.TEXT))
        assertEquals(CampaignValue.of(2), params.read("trial.days", CampaignParamType.INT))
        assertEquals(emptyList(), events)
        params.expose("paywall.screen")
        assertEquals(JsonPrimitive("screen"), events.single().params["surface"])
        assertEquals(JsonPrimitive("paywall.screen"), events.single().params["key"])
    }

    @Test
    fun aMissingKeyOrLanguageGivesNothing() = runTest {
        val params = params("ko", mutableListOf())
        assertNull(params.read("trial.headline", CampaignParamType.TEXT))
        assertNull(params.read("missing", CampaignParamType.STRING))
    }
}

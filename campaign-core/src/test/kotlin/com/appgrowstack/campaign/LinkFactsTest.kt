package com.appgrowstack.campaign

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LinkFactsTest {
    private fun audienceCase(audience: JsonElement, deviceFacts: Map<String, JsonElement>): JsonObject {
        val json = SharedCasesTest.read(File(SharedCasesTest.directory, "inapp/audience-sdk-fact.json"))
        val set = json.getValue("set").jsonObject
        val campaigns = set.getValue("campaigns").jsonArray
        val campaign = JsonObject(campaigns[0].jsonObject + ("audience" to audience))
        val newSet = JsonObject(set + ("campaigns" to JsonArray(listOf(campaign) + campaigns.drop(1))))
        return JsonObject(json + ("set" to newSet) + ("device_facts" to JsonObject(deviceFacts)))
    }

    @Test
    fun linkFactsAreSdkFactsTheAppDoesNotRegister() {
        for (name in listOf("acq_channel", "acq_kind", "acq_campaign", "acq_matched_by", "acq_route", "last_link_channel", "last_link_route")) {
            assertEquals(CampaignRegistry.FactSpec(CampaignFactType.STRING, CampaignFactSource.DEVICE), CampaignRegistry.sdkFacts[name], name)
        }
        assertEquals(CampaignRegistry.FactSpec(CampaignFactType.INT, CampaignFactSource.DEVICE), CampaignRegistry.sdkFacts["days_since_link_open"])
    }

    @Test
    fun anAudienceOnTheAcquisitionKindReadsTheDeviceValue() = runTest {
        val audience = JsonObject(mapOf("fact" to JsonPrimitive("acq_kind"), "eq" to JsonPrimitive("web_search")))
        val manifests = File(SharedCasesTest.directory, "inapp/manifests")
        val matched = CaseRunner.run(audienceCase(audience, mapOf("acq_kind" to JsonPrimitive("web_search"))), manifests)
        val other = CaseRunner.run(audienceCase(audience, mapOf("acq_kind" to JsonPrimitive("social"))), manifests)
        val missing = CaseRunner.run(audienceCase(audience, emptyMap()), manifests)
        assertEquals("trial-2days-after-feature", matched.show)
        assertNull(other.show)
        assertNull(missing.show)
    }
}

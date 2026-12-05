package com.appgrowstack.campaign

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class CampaignSegmentTest {
    private val case = SharedCasesTest.read(File(SharedCasesTest.directory, "inapp/show-after-paywall.json"))
    private val registry = CampaignManifest.registry(File(SharedCasesTest.directory, "inapp/manifests/${case.getValue("manifest").jsonPrimitive.content}.json").readText())

    private fun setWith(audience: JsonElement, where: JsonElement? = null): String {
        val set = case.getValue("set").jsonObject
        val campaign = set.getValue("campaigns").jsonArray[0].jsonObject
        var changed = JsonObject(campaign + ("audience" to audience))
        if (where != null) {
            val trigger = changed.getValue("triggers").jsonArray[0].jsonObject
            changed = JsonObject(changed + ("triggers" to JsonArray(listOf(JsonObject(trigger + ("where" to where))))))
        }
        return JsonObject(set + ("campaigns" to JsonArray(listOf(changed)))).toString()
    }

    private suspend fun shown(audience: JsonElement, segments: Set<String>): String? {
        val set = (CampaignSetLoader.load(setWith(audience), registry) as CampaignSetLoader.Result.Loaded).set
        val now = CampaignTime.parse("2026-12-10T12:00:00+09:00")!!
        val input = CampaignDecisionInput(
            set = set, registry = registry, fetchedAt = now, now = now,
            context = CampaignContext(appVersion = "3.3.0", build = "330", channel = "play", lang = "ja", region = "JP", internalDevice = true),
            person = "user-6", daysSinceFirstSeen = 10, history = CampaignHistory(), sessionShown = 0,
            event = ObservedEvent("paywall_closed", mapOf("result" to CampaignValue.of("continue_free"), "source" to CampaignValue.of("habit_limit"))),
            segments = segments,
        )
        return CampaignRules.decide(input) { null }.shown?.campaign?.id
    }

    private fun segment(id: String, not: Boolean? = null) = JsonObject(buildMap {
        put("segment", JsonPrimitive(id))
        if (not != null) put("not", JsonPrimitive(not))
    })

    @Test
    fun aMemberMatches() = runTest {
        assertEquals("trial-2days-after-feature", shown(segment("power_free"), setOf("power_free")))
        assertNull(shown(segment("power_free"), setOf("interview_2026_12")))
        assertNull(shown(segment("power_free"), emptySet()))
    }

    @Test
    fun notTurnsItAround() = runTest {
        assertNull(shown(segment("power_free", not = true), setOf("power_free")))
        assertEquals("trial-2days-after-feature", shown(segment("power_free", not = true), emptySet()))
        assertEquals("trial-2days-after-feature", shown(segment("power_free", not = false), setOf("power_free")))
    }

    @Test
    fun itGoesInsideAllAndAny() = runTest {
        val audience = JsonObject(mapOf("all" to JsonArray(listOf(
            segment("power_free"),
            JsonObject(mapOf("any" to JsonArray(listOf(segment("churned"), segment("interview_2026_12", not = true))))),
        ))))
        assertEquals("trial-2days-after-feature", shown(audience, setOf("power_free")))
        assertNull(shown(audience, setOf("power_free", "interview_2026_12")))
    }

    @Test
    fun aBrokenSegmentConditionRejectsTheCampaign() {
        for (bad in listOf(
            JsonObject(mapOf("segment" to JsonPrimitive(3))),
            JsonObject(mapOf("segment" to JsonPrimitive("Power Free"))),
            JsonObject(mapOf("segment" to JsonPrimitive("power_free"), "not" to JsonPrimitive("yes"))),
            JsonObject(mapOf("segment" to JsonPrimitive("power_free"), "eq" to JsonPrimitive(true))),
        )) {
            val loaded = assertIs<CampaignSetLoader.Result.Loaded>(CampaignSetLoader.load(setWith(bad), registry))
            assertEquals(listOf(CampaignRejectReason.INVALID), loaded.rejections.map { it.reason }, bad.toString())
        }
    }

    @Test
    fun aSegmentIsNotAnEventProp() {
        val where = segment("power_free")
        val loaded = assertIs<CampaignSetLoader.Result.Loaded>(CampaignSetLoader.load(setWith(segment("power_free"), where), registry))
        assertEquals(listOf(CampaignRejectReason.INVALID), loaded.rejections.map { it.reason })
    }
}

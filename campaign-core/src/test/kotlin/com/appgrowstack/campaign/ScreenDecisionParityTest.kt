package com.appgrowstack.campaign

import com.appgrowstack.campaign.testing.CampaignEventRecorder
import com.appgrowstack.campaign.testing.FakeCampaignClock
import com.appgrowstack.campaign.testing.FakeCampaignSetFetcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals

class ScreenDecisionParityTest {
    private val table = Json.parseToJsonElement(javaClass.getResource("/parity/screen-decisions.json")!!.readText()).jsonObject
    private val compared = setOf("campaign_eligible", "campaign_skipped", "campaign_shown")

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun set(campaigns: JsonElement): String = JsonObject(mapOf(
        "schema_version" to JsonPrimitive(1), "project" to table.getValue("project"), "version" to JsonPrimitive(1), "published_at" to JsonPrimitive(1),
        "policy" to JsonObject(emptyMap()), "targets" to JsonObject(emptyMap()), "campaigns" to JsonArray(emptyList()),
        "screens" to table.getValue("screens"), "screen_campaigns" to campaigns,
    )).toString()

    private fun described(event: CampaignEvent, like: JsonObject?): JsonObject {
        val params = JsonObject(event.params.mapValues { it.value.toJson() })
        return JsonObject(buildMap {
            put("name", JsonPrimitive(event.name))
            put("campaign", params.getValue("campaign"))
            params["reason"]?.let { put("reason", it) }
            if (like?.contains("params") == true) put("params", params)
        })
    }

    @Test
    fun screensAreDecidedAndRecordedAsInTheTableSharedWithSwift() = runTest {
        for (case in table.getValue("cases").jsonArray.map { it.jsonObject }) {
            val name = case.text("name")
            val clock = FakeCampaignClock(1_796_871_600_000)
            val recorder = CampaignEventRecorder()
            val engine = CampaignEngine(
                context = CampaignContext(appVersion = "3.3.0", build = "330", channel = "play", lang = "ja", region = "JP"),
                person = { table.text("person")!! }, placements = emptyList(), storage = InMemoryCampaignStorage(), record = recorder.record,
                fetcher = FakeCampaignSetFetcher().apply { enqueueSet(set(case.getValue("campaigns"))) }, clock = clock, scope = backgroundScope,
            )
            engine.refresh()
            var choice: CampaignScreenChoice? = null
            for (step in case.getValue("steps").jsonArray.map { it.jsonObject }) {
                step["advance_hours"]?.let { clock.advance(it.jsonPrimitive.long * 3_600_000) }
                step.text("event")?.let { engine.receive(ObservedEvent(it)) }
                step.text("decide")?.let { placement ->
                    val signal = step["signal"]?.jsonObject.orEmpty().mapValues { CampaignValue.fromJson(it.value)!! }
                    choice = (engine.decideScreen(placement, signal = signal) as? CampaignScreenDecision.Show)?.choice
                    assertEquals(step.getValue("expect").jsonObject.text("show"), choice?.campaign, name)
                }
                if ("shown" in step) engine.screenShown(choice!!)
            }
            val expected = case.getValue("records").jsonArray.map { it.jsonObject }
            val got = recorder.events.filter { it.name in compared }.mapIndexed { index, event -> described(event, expected.getOrNull(index)) }
            assertEquals(expected, got, name)
        }
    }
}

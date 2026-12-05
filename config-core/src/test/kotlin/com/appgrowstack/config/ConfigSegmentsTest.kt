package com.appgrowstack.config

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ConfigSegmentsTest {
    private val now = Instant.parse("2026-12-10T03:00:00Z")

    private val set = """
        {"schema_version":1,"project":"gamification-app","version":4,"flags":{
          "home_tip":{"type":"string","default":"plain","rules":[
            {"when":{"segment":"power_free"},"value":"power"},
            {"when":{"all":[{"segment":"paid","not":true},{"fact":"lang","eq":"ja"}]},"value":"free_ja"}
          ]},
          "paywall_headline":{"type":"string","default":"a","experiment":{"id":"headline-1","variants":[{"name":"a","weight":1,"value":"a"},{"name":"b","weight":1,"value":"b"}],
            "metric":{"event":"purchase_completed","within_hours":168},"starts_at":"2026-12-01T00:00:00Z","ends_at":null}}
        }}
    """.trimIndent()

    private fun session(segments: Set<String>, source: ConfigAssignmentSource = ConfigAssignmentSource.ANDROID_ID, record: (ConfigEvent) -> Unit = {}) = ConfigSession(
        setText = set, facts = { if (it == "lang") JsonPrimitive("ja") else null },
        assignment = ConfigAssignment("a1b2c3d4e5f60718", source), internal = false, now = now, record = record, segments = segments,
    )

    @Test
    fun segmentRules() {
        assertEquals("power", session(setOf("power_free")).read("home_tip", ConfigFlagType.STRING, JsonPrimitive("app")).value.jsonPrimitive.content)
        assertEquals("free_ja", session(emptySet()).read("home_tip", ConfigFlagType.STRING, JsonPrimitive("app")).value.jsonPrimitive.content)
        assertEquals("plain", session(setOf("paid")).read("home_tip", ConfigFlagType.STRING, JsonPrimitive("app")).value.jsonPrimitive.content)
    }

    @Test
    fun aBrokenSegmentConditionMakesTheFlagInvalid() {
        val bad = set.replace("""{"segment":"power_free"}""", """{"segment":"power_free","eq":true}""")
        val s = ConfigSession(setText = bad, facts = { null }, assignment = ConfigAssignment("x", ConfigAssignmentSource.INSTALL_ID), internal = false, now = now)
        assertEquals(ConfigValueSource.FALLBACK, s.read("home_tip", ConfigFlagType.STRING, JsonPrimitive("app")).source)
    }

    @Test
    fun exposureCarriesTheAssignmentSource() {
        for (source in ConfigAssignmentSource.entries) {
            val events = mutableListOf<ConfigEvent>()
            session(emptySet(), source) { events += it }.read("paywall_headline", ConfigFlagType.STRING, JsonPrimitive("app"))
            assertEquals(JsonPrimitive(source.wire), events.single().params["assignment_source"])
        }
    }

    @Test
    fun theVariantFollowsTheAssignmentId() {
        val expected = ConfigExperiment.variant("gamification-app", "a1b2c3d4e5f60718", "headline-1", listOf(1, 1), false).index
        assertEquals(listOf("a", "b")[expected], session(emptySet()).read("paywall_headline", ConfigFlagType.STRING, JsonPrimitive("app")).variant)
    }

    @Test
    fun aSetThatFailsTheSignatureIsNotStored() = runTest {
        val storage = InMemoryConfigStorage()
        val events = mutableListOf<ConfigEvent>()
        val config = AppConfig(
            source = ConfigSetSource { ConfigFetchResult.Fetched(set, "\"v4\"") }, storage = storage,
            assignment = { ConfigAssignment("x", ConfigAssignmentSource.ANDROID_ID) }, facts = { emptyMap() },
            record = { events += it }, verify = { false },
        )
        assertFalse(config.refresh())
        assertEquals(null, storage.load())
        val rejected = events.single()
        assertEquals(JsonPrimitive("bad_signature"), rejected.params["reason"])
        assertEquals(JsonPrimitive(4), rejected.params["set_version"])
    }
}

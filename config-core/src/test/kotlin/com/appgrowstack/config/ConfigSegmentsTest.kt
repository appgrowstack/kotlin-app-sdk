package com.appgrowstack.config

import com.appgrowstack.config.testing.FakeConfigSetSource
import com.appgrowstack.experiment.Assignment
import com.appgrowstack.experiment.AssignmentSource
import com.appgrowstack.experiment.Experiment
import com.appgrowstack.experiment.ExperimentAssignment
import com.appgrowstack.experiment.ExperimentSpec
import com.appgrowstack.rules.SigningKey
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConfigSegmentsTest {
    private val now = Instant.parse("2026-12-10T03:00:00Z")

    private val set = """
        {"schema_version":1,"project":"gamification-app","version":4,"flags":{
          "home_tip":{"type":"string","default":"plain","rules":[
            {"when":{"segment":"power_free"},"value":"power"},
            {"when":{"all":[{"segment":"paid","not":true},{"fact":"lang","eq":"ja"}]},"value":"free_ja"}
          ]},
          "paywall_headline":{"type":"string","default":"a"}
        },
        "experiments":[{"id":"headline-1","layer":"paywall","variants":[{"name":"a","weight":1,"values":{"paywall_headline":"a"}},{"name":"b","weight":1,"values":{"paywall_headline":"b"}}],
          "starts_at":"2026-12-01T00:00:00Z","ends_at":null}]}
    """.trimIndent()

    private fun session(segments: Set<String>, source: AssignmentSource = AssignmentSource.ANDROID_ID, record: (ConfigEvent) -> Unit = {}) = ConfigSession(
        setText = set, facts = { if (it == "lang") JsonPrimitive("ja") else null },
        assignment = Assignment("a1b2c3d4e5f60718", source), internal = false, now = now, record = record, segments = segments,
    )

    @Test
    fun aWeeklyRotationShowsEveryoneTheSameVariantAndSwitchesItEachWeek() {
        val rotating = set.replace(""""layer":"paywall",""", """"layer":"paywall","rotation":"weekly",""")
        fun read(id: String, at: Instant, text: String = rotating) = ConfigSession(
            setText = text, facts = { null }, assignment = Assignment(id, AssignmentSource.ANDROID_ID), internal = false, now = at,
        ).read("paywall_headline", ConfigFlagType.STRING, JsonPrimitive("app")).value.jsonPrimitive.content
        for (id in listOf("a1", "b2", "c3")) {
            assertEquals("b", read(id, now))
            assertEquals("a", read(id, now.plusSeconds(7L * 24 * 60 * 60)))
        }
        assertEquals("a", read("a1", now, rotating.replace(""""rotation":"weekly"""", """"rotation":"daily"""")))
    }

    @Test
    fun segmentRules() {
        assertEquals("power", session(setOf("power_free")).read("home_tip", ConfigFlagType.STRING, JsonPrimitive("app")).value.jsonPrimitive.content)
        assertEquals("free_ja", session(emptySet()).read("home_tip", ConfigFlagType.STRING, JsonPrimitive("app")).value.jsonPrimitive.content)
        assertEquals("plain", session(setOf("paid")).read("home_tip", ConfigFlagType.STRING, JsonPrimitive("app")).value.jsonPrimitive.content)
    }

    @Test
    fun aBrokenSegmentConditionMakesTheFlagInvalid() {
        val bad = set.replace("""{"segment":"power_free"}""", """{"segment":"power_free","eq":true}""")
        val s = ConfigSession(setText = bad, facts = { null }, assignment = Assignment("x", AssignmentSource.INSTALL_ID), internal = false, now = now)
        assertEquals(ConfigValueSource.FALLBACK, s.read("home_tip", ConfigFlagType.STRING, JsonPrimitive("app")).source)
    }

    @Test
    fun exposureCarriesTheAssignmentSourceAndIsSentOnlyWhenExposed() {
        for (source in AssignmentSource.entries) {
            val events = mutableListOf<ConfigEvent>()
            val s = session(emptySet(), source) { events += it }
            s.read("paywall_headline", ConfigFlagType.STRING, JsonPrimitive("app"))
            assertTrue(events.isEmpty())
            s.expose("paywall_headline")
            s.expose("paywall_headline")
            val exposed = events.single()
            assertEquals(ConfigSession.EXPOSED, exposed.name)
            assertEquals(JsonPrimitive(source.wire), exposed.params["assignment_source"])
            assertEquals(JsonPrimitive("param"), exposed.params["surface"])
        }
    }

    @Test
    fun exposingAKeyThatWasNotReadSendsNothing() {
        val events = mutableListOf<ConfigEvent>()
        session(emptySet()) { events += it }.expose("paywall_headline")
        assertTrue(events.isEmpty())
    }

    @Test
    fun theVariantFollowsTheAssignmentId() {
        val assignment = Assignment("a1b2c3d4e5f60718", AssignmentSource.ANDROID_ID)
        val expected = Experiment.assign("gamification-app", assignment, ExperimentSpec("headline-1", "paywall", listOf(1, 1)), internal = false) as ExperimentAssignment.In
        assertEquals(listOf("a", "b")[expected.index], session(emptySet()).read("paywall_headline", ConfigFlagType.STRING, JsonPrimitive("app")).variant)
    }

    private val keys = listOf(SigningKey("k1", ByteArray(32) { 7 }))

    @Test
    fun aStoredSetThatFailsTheSignatureIsNotUsedAndIsFetchedAgain() = runTest {
        val events = mutableListOf<ConfigEvent>()
        val source = FakeConfigSetSource(ConfigFetchResult.NotModified, signingKeys = keys)
        val config = RemoteConfigValues(
            source = source, storage = InMemoryConfigStorage(set to "\"v4\""),
            assignment = { Assignment("x", AssignmentSource.ANDROID_ID) }, facts = { emptyMap() }, record = { events += it },
        )
        config.start()
        assertEquals(0, config.setVersion)
        assertEquals(JsonPrimitive("bad_signature"), events.single().params["reason"])
        config.refresh()
        assertEquals(listOf<String?>(null), source.asked)
    }

    @Test
    fun aBundledSetWithoutASignatureIsNotStoredAndNotRejected() = runTest {
        val storage = InMemoryConfigStorage()
        val events = mutableListOf<ConfigEvent>()
        val config = RemoteConfigValues(
            source = FakeConfigSetSource(ConfigFetchResult.Bundled(set, "\"b\""), signingKeys = keys), storage = storage,
            assignment = { Assignment("x", AssignmentSource.ANDROID_ID) }, facts = { emptyMap() }, record = { events += it },
        )
        assertFalse(config.refresh())
        assertEquals(null, storage.load())
        assertEquals(emptyList(), events)
    }

    @Test
    fun aSetThatFailsTheSignatureIsNotStored() = runTest {
        val storage = InMemoryConfigStorage()
        val events = mutableListOf<ConfigEvent>()
        val config = RemoteConfigValues(
            source = FakeConfigSetSource(ConfigFetchResult.Fetched(set, "\"v4\""), signingKeys = keys), storage = storage,
            assignment = { Assignment("x", AssignmentSource.ANDROID_ID) }, facts = { emptyMap() },
            record = { events += it },
        )
        assertFalse(config.refresh())
        assertEquals(null, storage.load())
        val rejected = events.single()
        assertEquals(JsonPrimitive("bad_signature"), rejected.params["reason"])
        assertEquals(JsonPrimitive(4), rejected.params["set_version"])
    }
}

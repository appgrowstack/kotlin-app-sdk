package com.appgrowstack.config

import com.appgrowstack.experiment.Assignment
import com.appgrowstack.experiment.AssignmentSource
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConfigPreviewTest {
    private val set = """
        {"schema_version":1,"project":"p","version":4,"global_holdout":true,
         "flags":{"title":{"type":"string","default":"base","rules":[{"when":{"segment":"owner"},"value":"rule"}]},"other":{"type":"string","default":"o"}},
         "experiments":[{"id":"exp-title","layer":"copy","buckets":[0,1],"variants":[
           {"name":"control","weight":1,"values":{"title":"a"}},{"name":"bold","weight":1,"values":{"title":"b"}}],
           "starts_at":"2099-01-01T00:00:00Z","ends_at":null}]}
    """.trimIndent()

    private fun session(segments: Set<String> = emptySet(), record: (ConfigEvent) -> Unit = {}) = ConfigSession(
        setText = set, facts = { null }, assignment = Assignment("p1", AssignmentSource.INSTALL_ID), internal = false,
        now = Instant.parse("2026-12-10T03:00:00Z"), record = record, segments = segments,
    )

    private fun ConfigSession.title() = read("title", ConfigFlagType.STRING, JsonPrimitive("x"))

    @Test
    fun aForcedVariantWinsOverRulesBucketsTheScheduleAndTheGlobalHoldout() {
        val s = session(setOf("owner"))
        assertEquals("rule", s.title().value.jsonPrimitive.content)
        s.preview = ConfigPreview(mapOf("exp-title" to "bold"))
        val read = s.title()
        assertEquals("b", read.value.jsonPrimitive.content)
        assertEquals(ConfigValueSource.EXPERIMENT, read.source)
        assertEquals(ConfigExposure("exp-title", "bold", "copy", 1.0), read.exposure)
        assertEquals("o", s.read("other", ConfigFlagType.STRING, JsonPrimitive("x")).value.jsonPrimitive.content)
    }

    @Test
    fun theForcedVariantIsExposedOnce() {
        val events = mutableListOf<ConfigEvent>()
        val s = session(record = { events += it })
        s.preview = ConfigPreview(mapOf("exp-title" to "control"))
        s.title()
        s.expose("title")
        s.expose("title")
        assertEquals(1, events.size)
        assertEquals("control", events[0].params["variant"]!!.jsonPrimitive.content)
    }

    @Test
    fun anUnknownExperimentOrVariantChangesNothing() {
        val s = session()
        s.preview = ConfigPreview(mapOf("exp-title" to "missing", "exp-other" to "bold"))
        assertEquals("base", s.title().value.jsonPrimitive.content)
        assertTrue(ConfigPreview.None.isEmpty)
    }
}

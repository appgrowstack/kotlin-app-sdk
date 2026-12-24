package com.appgrowstack.stack

import com.appgrowstack.experiment.Assignment
import com.appgrowstack.experiment.AssignmentSource
import com.appgrowstack.config.ConfigFlagType
import com.appgrowstack.config.ConfigSession
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SegmentCasesTest {
    private val files: List<File> =
        File(requireNotNull(SegmentCasesTest::class.java.getResource("/cases/segments")) { "run scripts/sync-cases.sh" }.toURI())
            .listFiles { file -> file.extension == "json" }!!.sortedBy { it.name }

    @Test
    fun thereAreCases() {
        assertTrue(files.size >= 10, "${files.size} cases")
    }

    @TestFactory
    fun segmentCases(): List<DynamicTest> = files.map { file ->
        DynamicTest.dynamicTest(file.nameWithoutExtension) {
            val case = Json.parseToJsonElement(file.readText()).jsonObject
            val segments = AppGrowStackSegments.idsOf(JsonObject(mapOf("ids" to case.getValue("segments"))))
            assertEquals(case.getValue("segments").jsonArray.map { it.jsonPrimitive.content }.toSet(), segments)
            assertEquals(case.getValue("expect").jsonObject.getValue("match").jsonPrimitive.boolean, matches(case, segments))
        }
    }

    private fun matches(case: JsonObject, segments: Set<String>): Boolean {
        val facts = case.getValue("facts").jsonObject.mapValues { it.value.jsonPrimitive }
        val set = """{"schema_version":1,"project":"p","version":1,"published_at":0,"flags":{"hit":{"type":"bool","default":false,
            "rules":[{"when":${case.getValue("condition")},"value":true}]}}}"""
        val session = ConfigSession(
            setText = set, facts = facts::get, assignment = Assignment("i1", AssignmentSource.INSTALL_ID), internal = false, now = START,
            segments = segments,
        )
        return session.read("hit", ConfigFlagType.BOOL, JsonPrimitive(false)).value.jsonPrimitive.boolean
    }
}

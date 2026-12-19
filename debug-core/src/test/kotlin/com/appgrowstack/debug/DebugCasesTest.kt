package com.appgrowstack.debug

import com.appgrowstack.environment.AppEnvironment
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class DebugCasesTest {
    private fun cases(folder: String): List<Pair<String, JsonObject>> =
        File(javaClass.getResource("/cases/debug/$folder")!!.toURI()).listFiles { f -> f.extension == "json" }!!
            .sortedBy { it.name }
            .map { it.name to Json.parseToJsonElement(it.readText()).jsonObject }

    @Test
    fun everyVisibilityCase() {
        val all = cases("visibility")
        assertEquals(10, all.size)
        for ((name, case) in all) {
            val reason = AppEnvironment.Reason.of(case.getValue("reason").jsonPrimitive.content)!!
            val marks = case.getValue("marks").jsonArray.map { it.jsonPrimitive.content }.toSet()
            val expect = case.getValue("expect").jsonObject
            val got = DebugVisibility.of(reason, marks)
            assertEquals(expect.getValue("build").jsonPrimitive.content, got.build.wire, name)
            val groups = expect.getValue("groups").jsonObject
            DebugGroup.entries.forEach { assertEquals(groups.getValue(it.wire).jsonPrimitive.boolean, got.shows(it), "$name ${it.wire}") }
            assertEquals(expect.getValue("reads_overrides").jsonPrimitive.boolean, got.readsOverrides, name)
            val opens = expect.getValue("opens").jsonObject
            DebugOpening.entries.forEach { assertEquals(opens.getValue(it.wire).jsonPrimitive.boolean, got.opens(it), "$name ${it.wire}") }
        }
    }

    @Test
    fun everyClockCase() {
        val all = cases("clock")
        assertEquals(6, all.size)
        for ((name, case) in all) {
            val ops = case.getValue("ops").jsonArray.map { element ->
                val o = element.jsonObject
                when {
                    "add_s" in o -> DebugClockOp.Add(o.getValue("add_s").jsonPrimitive.long)
                    "set_at" in o -> DebugClockOp.SetAt(o.getValue("set_at").jsonPrimitive.long)
                    else -> DebugClockOp.Reset
                }
            }
            val got = DebugClock.answer(
                case.getValue("device_now").jsonPrimitive.long,
                case.getValue("offset_s").jsonPrimitive.long,
                ops,
                case.getValue("reads_overrides").jsonPrimitive.boolean,
            )
            val expect = case.getValue("expect").jsonObject
            assertEquals(expect.getValue("offset_s").jsonPrimitive.long, got.offsetS, name)
            assertEquals(expect.getValue("now").jsonPrimitive.long, got.nowMs, name)
            assertEquals(expect.getValue("event_time").jsonPrimitive.long, got.eventTimeMs, name)
            val offset = expect.getValue("clock_offset_s")
            assertEquals(if (offset is JsonNull) null else offset.jsonPrimitive.long, got.clockOffsetS, name)
        }
    }
}

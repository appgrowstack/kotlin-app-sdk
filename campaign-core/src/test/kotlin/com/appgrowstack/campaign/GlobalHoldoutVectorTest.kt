package com.appgrowstack.campaign

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GlobalHoldoutVectorTest {
    @Test
    fun globalHoldoutMatchesTheSharedVectors() {
        val vectors = Json.parseToJsonElement(File(SharedCasesTest.directory, "experiment/global-holdout.json").readText())
            .jsonObject.getValue("vectors").jsonArray
        assertTrue(vectors.isNotEmpty())
        for (vector in vectors) {
            val obj = vector.jsonObject
            val input = obj.getValue("input").jsonObject
            val expect = obj.getValue("expect").jsonObject
            val unit = Experiment.globalUnit(input.getValue("project").jsonPrimitive.content, input.getValue("person_id").jsonPrimitive.content)
            assertEquals(expect.getValue("unit").jsonPrimitive.double, Experiment.round6(unit), input.toString())
            val heldOut = !input.getValue("internal").jsonPrimitive.boolean && unit < Experiment.GLOBAL_HOLDOUT
            assertEquals(expect.getValue("held_out").jsonPrimitive.boolean, heldOut, input.toString())
        }
    }
}

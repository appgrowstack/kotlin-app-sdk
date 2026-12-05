package com.appgrowstack.config

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HashVectorTest {
    private fun vectors(name: String): JsonArray =
        Json.parseToJsonElement(File(requireNotNull(javaClass.getResource("/cases/experiment/$name.json")).toURI()).readText())
            .jsonObject.getValue("vectors").jsonArray

    @Test
    fun hash32MatchesTheSharedVectors() {
        val all = vectors("hash32")
        assertTrue(all.isNotEmpty())
        for (vector in all) {
            val obj = vector.jsonObject
            val input = obj.getValue("input").jsonPrimitive.content
            assertEquals(obj.getValue("hash32").jsonPrimitive.long, ConfigExperiment.hash32(input), input)
        }
    }

    @Test
    fun globalHoldoutMatchesTheSharedVectors() {
        for (vector in vectors("global-holdout")) {
            val obj = vector.jsonObject
            val input = obj.getValue("input").jsonObject
            val heldOut = obj.getValue("expect").jsonObject.getValue("held_out").jsonPrimitive.boolean
            assertEquals(obj.getValue("hash32").jsonPrimitive.long, ConfigExperiment.hash32(obj.getValue("key").jsonPrimitive.content))
            assertEquals(
                heldOut,
                ConfigExperiment.inGlobalHoldout(
                    input.getValue("project").jsonPrimitive.content,
                    input.getValue("person_id").jsonPrimitive.content,
                    input.getValue("internal").jsonPrimitive.boolean,
                ),
                input.toString(),
            )
        }
    }
}

package com.appgrowstack.experiment

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SharedVectorsTest {
    private fun vectors(name: String): List<JsonObject> {
        val file = File(requireNotNull(javaClass.getResource("/cases/experiment/$name.json")) { "run scripts/sync-cases.sh" }.toURI())
        val all = Json.parseToJsonElement(file.readText()).jsonObject.getValue("vectors").jsonArray.map { it.jsonObject }
        assertTrue(all.isNotEmpty(), name)
        return all
    }

    private fun JsonObject.str(name: String) = getValue(name).jsonPrimitive.content

    @Test
    fun hash32() {
        for (v in vectors("hash32")) assertEquals(v.getValue("hash32").jsonPrimitive.long, Experiment.hash32(v.str("input")), v.toString())
    }

    @Test
    fun layer() {
        for (v in vectors("layer")) {
            val input = v.getValue("input").jsonObject
            val project = input.str("project")
            val id = input.str("assignment_id")
            val layer = input.str("layer")
            assertEquals(v.str("key"), Experiment.layerKey(project, id, layer))
            assertEquals(v.getValue("hash32").jsonPrimitive.long, Experiment.hash32(v.str("key")))
            assertEquals(v.getValue("bucket").jsonPrimitive.int, Experiment.layerBucket(project, id, layer), v.toString())
        }
    }

    @Test
    fun variant() {
        for (v in vectors("variant")) {
            val input = v.getValue("input").jsonObject
            val project = input.str("project")
            val id = input.str("assignment_id")
            val experiment = input.str("experiment")
            assertEquals(v.str("key"), Experiment.variantKey(project, id, experiment))
            assertEquals(v.getValue("hash32").jsonPrimitive.long, Experiment.hash32(v.str("key")))
            val got = Experiment.variant(project, id, experiment, input.getValue("weights").jsonArray.map { it.jsonPrimitive.int }, input.getValue("internal").jsonPrimitive.boolean)
            val expect = v.getValue("expect").jsonObject
            assertEquals(expect.getValue("index").jsonPrimitive.int, got.index, v.toString())
            assertEquals(expect.getValue("unit").jsonPrimitive.double, Experiment.round6(got.unit), v.toString())
        }
    }

    @Test
    fun assign() {
        for (v in vectors("assign")) {
            val input = v.getValue("input").jsonObject
            val a = input.getValue("assignment").jsonObject
            val e = input.getValue("experiment").jsonObject
            val buckets = e["buckets"]?.jsonArray?.map { it.jsonPrimitive.int }?.let { ExperimentBuckets(it[0], it[1]) } ?: ExperimentBuckets.FULL
            val spec = ExperimentSpec(
                id = e.str("id"),
                layer = e.str("layer"),
                weights = e.getValue("weights").jsonArray.map { it.jsonPrimitive.int },
                buckets = buckets,
                priceTest = e["price_test"]?.jsonPrimitive?.boolean ?: false,
                rotation = e["rotation"]?.let { ExperimentRotation(RotationPeriod.of(it.jsonPrimitive.content)!!, OffsetDateTime.parse(e.str("starts_at")).toInstant()) },
            )
            val now = input["now"]?.let { OffsetDateTime.parse(it.jsonPrimitive.content).toInstant() } ?: Instant.now()
            val got = Experiment.assign(input.str("project"), Assignment(a.str("id"), AssignmentSource.of(a.str("source"))!!), spec, input.getValue("internal").jsonPrimitive.boolean, now)
            val expect = v.getValue("expect").jsonObject
            assertEquals(expect.getValue("bucket").jsonPrimitive.int, got.bucket, v.toString())
            if (expect.getValue("in").jsonPrimitive.boolean) {
                val inside = got as ExperimentAssignment.In
                assertEquals(expect.getValue("index").jsonPrimitive.int, inside.index, v.toString())
                assertEquals(expect.getValue("propensity").jsonPrimitive.double, inside.propensity, v.toString())
                assertEquals(expect.getValue("pinned").jsonPrimitive.boolean, inside.pinned, v.toString())
            } else {
                assertTrue(got is ExperimentAssignment.Out, v.toString())
            }
        }
    }

    @Test
    fun globalHoldout() {
        for (v in vectors("global-holdout")) {
            val input = v.getValue("input").jsonObject
            val project = input.str("project")
            val person = input.str("person_id")
            assertEquals(v.str("key"), Experiment.layerKey(project, person, Experiment.GLOBAL_HOLDOUT_LAYER))
            assertEquals(v.getValue("hash32").jsonPrimitive.long, Experiment.hash32(v.str("key")))
            val got = Experiment.globalHoldoutSide(project, person, input.getValue("internal").jsonPrimitive.boolean)
            val expect = v.getValue("expect").jsonObject
            assertEquals(expect.getValue("bucket").jsonPrimitive.int, got.bucket, v.toString())
            assertEquals(expect.str("side"), got.side.wire, v.toString())
        }
    }

    @Test
    fun holdout() {
        for (v in vectors("holdout")) {
            val input = v.getValue("input").jsonObject
            val project = input.str("project")
            val id = input.str("assignment_id")
            val layer = input.str("layer")
            assertEquals(v.str("key"), Experiment.layerKey(project, id, layer))
            assertEquals(v.getValue("hash32").jsonPrimitive.long, Experiment.hash32(v.str("key")))
            val range = (input.getValue("holdout") as? JsonArray)?.map { it.jsonPrimitive.int }?.let { ExperimentBuckets(it[0], it[1]) }
            val got = Experiment.holdoutSide(project, id, layer, range, input.getValue("internal").jsonPrimitive.boolean)
            val expect = v.getValue("expect").jsonObject
            assertEquals(expect.getValue("bucket").jsonPrimitive.int, got.bucket, v.toString())
            assertEquals(expect.str("side"), got.side.wire, v.toString())
        }
    }

    @Test
    fun holdoutShare() {
        assertEquals(0.0, Experiment.share(null))
        assertEquals(0.05, Experiment.GLOBAL_HOLDOUT_BUCKETS.share)
        assertTrue(Experiment.isHoldoutBuckets(0, 500))
        assertTrue(!Experiment.isHoldoutBuckets(0, 501))
        assertTrue(!Experiment.isHoldoutBuckets(10, 10))
    }

    @Test
    fun bucketsOverlap() {
        assertTrue(ExperimentBuckets(0, 500).overlaps(ExperimentBuckets(499, 1000)))
        assertTrue(!ExperimentBuckets(0, 500).overlaps(ExperimentBuckets(500, 1000)))
    }
}

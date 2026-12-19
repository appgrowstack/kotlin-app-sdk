package com.appgrowstack.purchases

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class EntitlementCasesTest {
    private val directory = File(javaClass.getResource("/cases/paywall/entitlement")!!.toURI())

    @Test
    fun everyEntitlementCase() = runTest {
        val files = directory.listFiles { f -> f.extension == "json" }!!.sortedBy { it.name }
        assertEquals(17, files.size)
        for (file in files) check(file)
    }

    private suspend fun check(file: File) {
        val case = Json.parseToJsonElement(file.readText()).jsonObject
        val now = Instant.ofEpochMilli(case.getValue("now").jsonPrimitive.long)
        val readable = case.getValue("override_readable").jsonPrimitive.boolean
        val override = (case["override"] as? JsonObject)?.takeIf { readable }?.let {
            EntitlementOverride(EntitlementOverrideKind.of(it.getValue("kind").jsonPrimitive.content)!!, it.text("product_id"))
        }
        val cache = (case["cache"] as? JsonObject)?.let {
            EntitlementCache(ServerEntitlement.of(it.getValue("entitlement"))!!, Instant.ofEpochMilli(it.getValue("read_at").jsonPrimitive.long))
        }
        val server = (case["server"] as? JsonObject)?.let { ServerEntitlement.of(it)!! }
        val store = (case["store"] as? JsonObject)?.let {
            StoreEntitlement(it.text("product_id")!!, (it["expires_at"] as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.long?.let(Instant::ofEpochMilli))
        }
        val plans = case.getValue("plans").jsonObject.mapValues { PurchasePlan.of(it.value.jsonPrimitive.content)!! }
        var reads = 0
        val resolution = EntitlementRules.resolve(now, override, cache, store, { id, _ -> plans[id] }) {
            reads += 1
            server
        }
        val expect = case.getValue("expect").jsonObject
        assertEquals(expect.getValue("answer"), json(resolution.answer), file.name)
        assertEquals(expect.getValue("reads_server").jsonPrimitive.boolean, resolution.readsServer, "${file.name} reads_server")
        assertEquals(if (resolution.readsServer) 1 else 0, reads, "${file.name} reads")
        assertEquals(expect.getValue("writes_cache").jsonPrimitive.boolean, resolution.writesCache != null, "${file.name} writes_cache")
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun json(e: Entitlement): JsonElement = buildJsonObject {
        put("is_premium", e.isPremium)
        put("state", e.state.wire)
        put("product_id", e.productId)
        put("plan", e.plan?.wire)
        put("expires_at", e.expiresAt?.toEpochMilli())
        put("will_renew", e.willRenew)
        put("source", e.source.wire)
        put(
            "grant",
            e.grant?.let {
                buildJsonObject {
                    put("kind", it.kind.wire)
                    put("reason", it.reason)
                    put("until", it.until?.toEpochMilli())
                    put("by", it.by)
                }
            } ?: JsonNull,
        )
        put("checked_at", e.checkedAt?.toEpochMilli())
    }
}

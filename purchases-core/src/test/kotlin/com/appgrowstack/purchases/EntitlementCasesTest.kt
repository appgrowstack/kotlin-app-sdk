package com.appgrowstack.purchases

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class EntitlementCasesTest {
    private fun files(table: String): List<File> =
        File(javaClass.getResource("/cases/paywall/$table")!!.toURI()).listFiles { f -> f.extension == "json" }!!.sortedBy { it.name }

    @Test
    fun everyEntitlementCase() = runTest {
        val files = files("entitlement")
        assertEquals(45, files.size)
        for (file in files) check(file)
    }

    private fun JsonObject.length(): PurchasePeriod? {
        val json = this["pass_length"] as? JsonObject ?: return null
        val paywall = """{"offerings":{"default":{"packages":[{"id":"p","plan":"pass","ios":"p","pass_length":$json}]}}}"""
        return assertNotNull(PurchaseCatalog.parse(paywall)!!.passLength("p"))
    }

    @Test
    fun everyPassStackCase() {
        val files = files("pass-stack")
        assertEquals(11, files.size)
        for (file in files) {
            val case = Json.parseToJsonElement(file.readText()).jsonObject
            val passes = case.getValue("passes").jsonArray.map { it.jsonObject }.map {
                PurchasedPass(it.text("id")!!, it.length(), it.instant("purchased_at")!!, it.getValue("revoked").jsonPrimitive.boolean)
            }
            assertEquals(case.getValue("expect").jsonArray.map { it.jsonPrimitive.longOrNull }, PurchasedPass.ends(passes).map { it?.toEpochMilli() }, file.name)
        }
    }

    @Test
    fun everyPurchaseEndCase() {
        val files = files("purchase-end")
        assertEquals(10, files.size)
        for (file in files) {
            val case = Json.parseToJsonElement(file.readText()).jsonObject
            val plan = PurchasePlan.of(case.text("plan")!!)!!
            val sold = PurchaseCatalog(mapOf(OfferingID.DEFAULT to listOf(PurchaseCatalogPackage("p", plan, "p", passLength = case.length()))))
            val expect = case.getValue("expect").jsonObject
            val want = when (expect.text("kind")) {
                "never" -> PurchaseEnd.Never
                "unknown" -> PurchaseEnd.Unknown
                else -> PurchaseEnd.At(expect.instant("at")!!)
            }
            assertEquals(want, sold.end("p", purchasedAt = case.instant("purchased_at"), expiresAt = case.instant("expires_at")), file.name)
        }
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
        fun bought(key: String) = (case[key] as? JsonObject)?.let { StoreEntitlement(it.text("product_id")!!, it.instant("expires_at")) }
        val grant = (case["app_grant"] as? JsonObject)?.let {
            EntitlementGrant(EntitlementGrantKind.APP, it.text("reason")!!, it.instant("until"), it.text("by"))
        }
        val plans = case.getValue("plans").jsonObject.mapValues { PurchasePlan.of(it.value.jsonPrimitive.content)!! }
        var reads = 0
        val resolution = EntitlementRules.resolve(
            now, override, cache, bought("store"), { id, _ -> plans[id] },
            grace = Duration.ofMillis(case["grace_ms"]?.jsonPrimitive?.long ?: 0), lastStore = bought("last_store"),
        ) {
            reads += 1
            server
        }
        val expect = case.getValue("expect").jsonObject
        val answer = if (override == null) EntitlementRules.granted(resolution.answer, grant, now) else resolution.answer
        assertEquals(expect.getValue("answer"), json(answer), file.name)
        assertEquals(expect.getValue("reads_server").jsonPrimitive.boolean, resolution.readsServer, "${file.name} reads_server")
        assertEquals(if (resolution.readsServer) 1 else 0, reads, "${file.name} reads")
        assertEquals(expect.getValue("writes_cache").jsonPrimitive.boolean, resolution.writesCache != null, "${file.name} writes_cache")
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.instant(key: String): Instant? = (this[key] as? JsonPrimitive)?.longOrNull?.let(Instant::ofEpochMilli)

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

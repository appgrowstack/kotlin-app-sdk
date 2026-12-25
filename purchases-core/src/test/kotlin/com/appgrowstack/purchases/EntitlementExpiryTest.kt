package com.appgrowstack.purchases

import com.appgrowstack.purchases.testing.FakeAppEntitlement
import com.appgrowstack.purchases.testing.FakeEntitlementServer
import com.appgrowstack.purchases.testing.FakePurchasing
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val start = Instant.ofEpochSecond(1_800_000_000)

private fun at(seconds: JsonElement?): Instant? = (seconds as? JsonPrimitive)?.longOrNull?.let(start::plusSeconds)

private class Device(private val grace: Duration = Duration.ZERO, private val clock: (() -> Instant)? = null) {
    var now: Instant = start
    val purchasing = FakePurchasing()
    val server = FakeEntitlementServer()
    val app = FakeAppEntitlement()
    val premiumChanges = mutableListOf<Boolean>()
    private val catalog = PurchaseCatalog(
        mapOf(
            OfferingID.DEFAULT to listOf(
                PurchaseCatalogPackage("\$rc_annual", PurchasePlan.ANNUAL, "annual"),
                PurchaseCatalogPackage("pass", PurchasePlan.PASS, "pass"),
            ),
        ),
    )
    private val store = MemoryEntitlementStore()
    var resolver = resolver()
        private set

    private fun resolver() = EntitlementResolver(
        purchasing, server, store, clock ?: { now }, { catalog }, app = app, grace = grace,
        onChange = { change -> if (change.from.isPremium != change.to.isPremium) premiumChanges += change.to.isPremium },
    )

    suspend fun launch() {
        resolver = resolver()
        resolver.foreground()
    }

    suspend fun advance(to: Instant, wakes: Boolean) {
        while (wakes) {
            val due = resolver.nextCheck?.takeIf { !it.isAfter(to) } ?: break
            now = maxOf(now, due)
            resolver.check()
        }
        now = to
    }

    fun set(values: JsonObject) {
        values["server"]?.let { value ->
            server.reachable = value is JsonObject
            if (value is JsonObject) server.answer = answer(value)
        }
        values["store"]?.let { value ->
            purchasing.storeEntitlement = (value as? JsonObject)?.let { StoreEntitlement(it.getValue("product_id").jsonPrimitive.content, at(it["expires_at"])) }
        }
        values["app"]?.let { value ->
            app.answer = (value as? JsonObject)?.let { AppEntitlement.Granted("family", at(it["until"])) } ?: AppEntitlement.None
        }
    }

    private fun answer(json: JsonObject): ServerEntitlement = ServerEntitlement(
        active = json.getValue("active").jsonPrimitive.boolean,
        source = json["source"]?.jsonPrimitive?.contentOrNull?.let(EntitlementSource::of),
        productId = json["product_id"]?.jsonPrimitive?.contentOrNull,
        state = EntitlementState.of(json.getValue("state").jsonPrimitive.content)!!,
        expiresAt = at(json["expires_at"]),
        willRenew = json["will_renew"]?.jsonPrimitive?.booleanOrNull,
        grant = null,
        graceUntil = at(json["grace_until"]),
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
class EntitlementExpiryTest {
    private fun answer(active: Boolean, willRenew: Boolean? = false) = ServerEntitlement(
        active, EntitlementSource.STORE.takeIf { active }, "annual", if (active) EntitlementState.ACTIVE else EntitlementState.EXPIRED,
        start.plusSeconds(3600), willRenew, null,
    )

    private fun TestScope.device() = Device(clock = { start.plusMillis(currentTime) }).apply { server.answer = answer(true) }

    @Test
    fun theTableSharedWithSwift() = runTest {
        val cases = Json.parseToJsonElement(javaClass.getResource("/parity/entitlement-expiry.json")!!.readText()).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 23)
        for (row in cases.map { it.jsonObject }) {
            val device = Device(Duration.ofSeconds(row.getValue("grace").jsonPrimitive.long))
            for (step in row.getValue("steps").jsonArray.map { it.jsonObject }) {
                val label = "${row["name"]} ${step["at"]}"
                device.advance(at(step["at"])!!, wakes = step["wakes"]?.jsonPrimitive?.boolean ?: true)
                (step["set"] as? JsonObject)?.let(device::set)
                when (step["do"]?.jsonPrimitive?.content) {
                    "foreground" -> device.resolver.foreground()
                    "refresh" -> device.resolver.refresh()
                    "force" -> device.resolver.refresh(force = true)
                    "launch" -> device.launch()
                }
                val expected = step["expect"] as? JsonObject ?: continue
                val answer = device.resolver.current
                assertEquals(expected.getValue("premium").jsonPrimitive.boolean, answer.isPremium, label)
                assertEquals(expected.getValue("state").jsonPrimitive.content, answer.state.wire, label)
                assertEquals(at(expected["next_check"]), device.resolver.nextCheck, label)
                expected["reads"]?.let { assertEquals(it.jsonPrimitive.int, device.server.reads, label) }
                expected["expires_at"]?.let { assertEquals(at(it), answer.expiresAt, label) }
            }
            assertEquals(row.getValue("premium_changes").jsonArray.map { it.jsonPrimitive.boolean }, device.premiumChanges, "${row["name"]}")
        }
    }

    @Test
    fun aStartedResolverEndsTheSubscriptionByItself() = runTest {
        val device = device()
        device.resolver.start(backgroundScope)
        advanceTimeBy(3_599_999)
        runCurrent()
        device.server.answer = answer(false)
        assertTrue(device.resolver.current.isPremium)
        assertEquals(1, device.server.reads)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(device.resolver.current.isPremium)
        assertEquals(2, device.server.reads)
    }

    @Test
    fun aClockThatWasMovedForwardIsSeenAtTheNextWait() = runTest {
        val device = Device()
        device.server.answer = answer(true)
        device.resolver.start(backgroundScope)
        runCurrent()
        device.now = start.plusSeconds(86_400)
        device.server.answer = answer(false)
        advanceTimeBy(900_000)
        runCurrent()
        assertFalse(device.resolver.current.isPremium)
    }

    @Test
    fun aClockThatWasMovedBackKeepsTheCheck() = runTest {
        val device = Device()
        device.server.answer = answer(true)
        device.resolver.foreground()
        device.now = start.minusSeconds(3600)
        device.resolver.check()
        assertEquals(1, device.server.reads)
        assertEquals(start.plusSeconds(3600), device.resolver.nextCheck)
    }

    @Test
    fun cancellingTheJobCancelsTheCheck() = runTest {
        val device = device()
        val job = device.resolver.start(backgroundScope)
        runCurrent()
        job.cancel()
        advanceTimeBy(7_200_000)
        runCurrent()
        assertEquals(1, device.server.reads)
    }

    @Test
    fun thePremiumOfThePersonBeforeIsNotKeptWhileARenewalIsAwaited() = runTest {
        val device = Device()
        device.server.person = "a"
        device.server.answer = answer(true, willRenew = true)
        device.resolver.foreground()
        device.server.person = "b"
        device.server.answer = answer(false, willRenew = null)
        device.now = start.plusSeconds(3600)
        device.resolver.check()
        assertFalse(device.resolver.current.isPremium)
        assertNull(device.resolver.nextCheck)
    }

    private suspend fun awaitingRenewal(): Device = Device().apply {
        server.answer = answer(true, willRenew = true)
        resolver.foreground()
        server.answer = answer(false, willRenew = null)
        now = start.plusSeconds(3605)
    }

    private val old = FakePurchasing.transaction("annual", originalId = "old", purchasedAt = start)

    @Test
    fun aTransactionThatArrivesWhileARenewalIsAwaitedKeepsPremium() = runTest {
        val device = awaitingRenewal()
        assertTrue(device.resolver.record(listOf(old)).isPremium)
        assertEquals(start.plusSeconds(3630), device.resolver.nextCheck)
    }

    @Test
    fun aTransactionDoesNotKeepThePremiumOfThePersonBefore() = runTest {
        val device = awaitingRenewal()
        device.resolver.personChanged()
        assertFalse(device.resolver.record(listOf(old)).isPremium)
        assertNull(device.resolver.nextCheck)
    }

    @Test
    fun forgetDoesNotKeepPremiumWhileARenewalIsAwaited() = runTest {
        val device = awaitingRenewal()
        device.resolver.forget()
        assertFalse(device.resolver.refresh().isPremium)
        assertNull(device.resolver.nextCheck)
    }
}

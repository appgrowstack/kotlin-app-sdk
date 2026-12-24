package com.appgrowstack.campaign

import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOption
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.purchases.testing.FakePurchasing
import com.appgrowstack.campaign.testing.FakeRemoteScreenPurchasing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

class PaywallParityTest {
    private val fixture = Json.parseToJsonElement(javaClass.getResource("/parity/paywall-events.json")!!.readText()).jsonObject
    private val planJson = fixture.getValue("plan").jsonObject
    private val steps = fixture.getValue("steps").jsonObject
    private fun seconds(key: String): Long = steps.getValue(key).jsonPrimitive.int.toLong()

    private var now = Instant.parse("2026-12-10T03:00:00Z")
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = now
    }

    private val annual = RemoteScreenProduct("\$rc_annual", "pro.annual", "¥6,000", "year")
    private val result: PurchaseOutcome = when (steps.getValue("result").jsonPrimitive.content) {
        "purchased" -> PurchaseOutcome.Purchased(FakePurchasing.transaction("pro.annual"))
        "cancelled" -> PurchaseOutcome.Cancelled
        "pending" -> PurchaseOutcome.Pending
        else -> PurchaseOutcome.Failed(PurchaseFailure.Network)
    }

    private val slowStore = RemoteScreenPurchases(object : StorePurchasing by FakeRemoteScreenPurchasing(products = mapOf(null to listOf(annual))) {
        override suspend fun purchase(pkg: PurchasePackage, option: PurchaseOption?): PurchaseOutcome {
            now = now.plusSeconds(seconds("result_s") - seconds("tapped_s"))
            return result
        }
    })

    private fun plan(source: String?): RemoteScreenPlan {
        val screen = RemoteScreenSpec(planJson.getValue("screen").jsonPrimitive.content, "a".repeat(64), RemoteScreenKind.PAYWALL, "A".repeat(43) + "=")
        val request = RemoteScreenRequest(
            screen, mapOf(screen.id to screen), planJson.getValue("placement").jsonPrimitive.content, source = source, campaign = "c", setVersion = 1,
        )
        return RemoteScreenPlan(request, screen, File(""), CompletableDeferred(listOf(annual)), 0)
    }

    @Test
    fun thePaywallRecordsMatchTheParityFixtureSharedWithSwift() = runTest {
        val nth = planJson.getValue("nth").jsonPrimitive.int
        val session = RemoteScreenHostMachine(
            plan(planJson.getValue("source").jsonPrimitive.content), "ja", "JP", emptyMap(), emptySet(), slowStore,
            paywallNth = { nth }, clock = clock,
        )
        val events = session.step(RemoteScreenHostInput.Message(seconds("shown_s") * 1000, """{"id":1,"method":"ready"}""")).paywallEvents +
            session.step(RemoteScreenHostInput.Message(seconds("tapped_s") * 1000, """{"id":2,"method":"purchase","args":{"packageId":"${'$'}rc_annual"}}""")).paywallEvents
        val expected = fixture.getValue("events").jsonArray.map { event ->
            val props = event.jsonObject.getValue("props").jsonObject.mapValues { (_, value) ->
                if (value == JsonPrimitive("<pw_id>")) JsonPrimitive(session.paywallId) else value
            }
            event.jsonObject.getValue("name").jsonPrimitive.content to props
        }
        assertEquals(expected, events.map { it.name to it.params })
    }

    @Test
    fun withoutASourceThePlacementIsTheSource() = runTest {
        val session = RemoteScreenHostMachine(plan(null), "ja", "JP", emptyMap(), emptySet(), slowStore)
        val shown = session.step(RemoteScreenHostInput.Message(0, """{"id":1,"method":"ready"}""")).paywallEvents.single()
        assertEquals(JsonPrimitive("locked_feature"), shown.params["source"])
    }
}

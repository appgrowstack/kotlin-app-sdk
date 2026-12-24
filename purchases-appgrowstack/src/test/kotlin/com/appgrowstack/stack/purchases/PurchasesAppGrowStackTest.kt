package com.appgrowstack.stack.purchases

import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.purchases.EntitlementSource
import com.appgrowstack.purchases.EntitlementState
import com.appgrowstack.purchases.MemoryEntitlementStore
import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseAndroidProduct
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseCatalogPackage
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.Purchasing
import com.appgrowstack.purchases.testing.FakePurchasing
import com.appgrowstack.purchases.testing.fake
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.AppGrowStackResponse
import com.appgrowstack.stack.AppGrowStackServer
import com.appgrowstack.stack.MemoryAppGrowStackStorage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PurchasesAppGrowStackTest {
    private val app = AppGrowStackApp(version = "1.0.0", build = "10", environment = AppEnvironment(AppEnvironment.Reason.PLAY_STORE), lang = "ja")
    private val clock = Clock.fixed(Instant.ofEpochMilli(1_800_000_000_000), ZoneOffset.UTC)
    private val premium = """{"active":true,"source":"grant","product_id":null,"state":"active","expires_at":1800604800000,"will_renew":null,
        "grant":{"kind":"platform","reason":"tester","until":1800604800000,"by":"owner"}}"""
    private val catalog = PurchaseCatalog(
        mapOf(OfferingID.DEFAULT to listOf(PurchaseCatalogPackage("\$rc_annual", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("premium", "annual")))),
    )

    private val none = """{"active":false,"source":null,"product_id":null,"state":"none","expires_at":null,"will_renew":null,"grant":null}"""

    private fun me(entitlement: String, group: String = "power_free") =
        """{"unread":[],"segments":{"ids":["$group"],"computed_at":1},"price":{"tier":null,"experiment":null},"entitlement":$entitlement,"offer_windows":[]}"""

    private fun answering(vararg answers: Pair<Int, String>): Pair<MutableList<AppGrowStackRequest>, AppGrowStack> {
        val sent = mutableListOf<AppGrowStackRequest>()
        val queue = ArrayDeque(answers.toList())
        return sent to AppGrowStack(
            "pk_KUdMabcdefghijklmnopqrst", emptyList(), AppGrowStackServer.Staging, "A1B2C3D4-0000-4000-8000-00000000000F",
            app = app, clock = clock, storage = MemoryAppGrowStackStorage(),
            http = { request ->
                sent += request
                val (status, body) = queue.removeFirstOrNull() ?: (500 to "")
                AppGrowStackResponse(status, body.toByteArray())
            },
        )
    }

    @Test
    fun readsTheEntitlementOfThisInstall() = runTest {
        val (sent, stack) = answering(200 to me(premium))
        val answer = AppGrowStackEntitlementServer(stack).read()!!
        assertEquals(EntitlementSource.GRANT, answer.source)
        assertEquals("tester", answer.grant!!.reason)
        assertEquals("GET", sent.single().method)
        assertTrue(sent.single().url.endsWith("/v1/people/me"))
        assertEquals("a1b2c3d4-0000-4000-8000-00000000000f", sent.single().headers["AppGrowStack-Install"])
    }

    @Test
    fun failedReadsAreUnreachable() = runTest {
        val (_, stack) = answering(503 to "")
        assertNull(AppGrowStackEntitlementServer(stack).read())
    }

    @Test
    fun playPurchasesGoToRecordGooglePurchasesTwentyAtATime() = runTest {
        val (sent, stack) = answering(200 to premium, 200 to premium)
        val purchases = (1..21).map { FakePurchasing.transaction("premium", originalId = "token$it") }
        assertEquals(EntitlementState.ACTIVE, AppGrowStackEntitlementServer(stack).send(purchases)!!.state)
        assertEquals(listOf(20, 1), sent.map { Json.parseToJsonElement(it.body!!.decodeToString()).jsonObject.getValue("purchases").jsonArray.size })
        assertTrue(sent.all { it.url.endsWith("/v1/entitlements/google/purchases") && it.method == "POST" })
        val first = Json.parseToJsonElement(sent.first().body!!.decodeToString()).jsonObject.getValue("purchases").jsonArray.first().jsonObject
        assertEquals("token1", first.getValue("purchase_token").jsonPrimitive.content)
        assertEquals("premium", first.getValue("product_id").jsonPrimitive.content)
    }

    @Test
    fun appStoreTransactionsGoToTheTransactionsEndpoint() = runTest {
        val (sent, stack) = answering(200 to premium)
        AppGrowStackEntitlementServer(stack).send(listOf(FakePurchasing.transaction("annual", originalId = "jws", store = PurchaseStore.APP_STORE)))
        assertTrue(sent.single().url.endsWith("/v1/entitlements/transactions"))
        assertEquals("jws", Json.parseToJsonElement(sent.single().body!!.decodeToString()).jsonObject.getValue("transactions").jsonArray.single().jsonPrimitive.content)
    }

    @Test
    fun stackBuildsThePurchasingWithItsInstallAndClock() = runTest {
        val (_, stack) = answering(200 to me(premium))
        val fake = FakePurchasing()
        var context: com.appgrowstack.purchases.PurchasingContext? = null
        val purchases = stack.purchases(Purchasing { context = it; fake }, MemoryEntitlementStore(), { catalog })
        assertEquals(stack.installId, context!!.installId)
        assertEquals(clock.instant(), context!!.now())
        assertEquals(catalog, context!!.catalog())
        val answer = purchases.entitlements.refresh()
        assertTrue(answer.isPremium)
        assertEquals(clock.instant(), answer.checkedAt)
        assertEquals(fake, stack.purchases(Purchasing.fake(fake), MemoryEntitlementStore(), { catalog }).purchasing)
    }

    @Test
    fun aReadMadeByAnotherCallerReachesTheResolverWithoutASecondRequest() = runTest {
        val (sent, stack) = answering(200 to me(premium))
        val resolver = stack.purchases(Purchasing.fake(FakePurchasing()), MemoryEntitlementStore(), { catalog }).entitlements
        stack.me.refresh()
        assertEquals(EntitlementSource.GRANT, resolver.refresh().source)
        assertEquals(clock.instant(), resolver.cachedAt)
        assertEquals(1, sent.size)
    }

    @Test
    fun aStartedResolverPublishesAReadMadeByAnotherCaller() = runTest {
        val (_, stack) = answering(200 to me(none), 200 to me(premium))
        val resolver = stack.purchases(Purchasing.fake(FakePurchasing()), MemoryEntitlementStore(), { catalog }).entitlements
        resolver.start(backgroundScope)
        resolver.updates.first { it.checkedAt != null }
        stack.me.refresh(force = true)
        assertEquals(EntitlementSource.GRANT, resolver.updates.first { it.isPremium }.source)
    }

    @Test
    fun anUnreadEntitlementKeepsThePreviousOne() = runTest {
        val (_, stack) = answering(200 to me(premium), 200 to me("null", group = "paid"))
        val resolver = stack.purchases(Purchasing.fake(FakePurchasing()), MemoryEntitlementStore(), { catalog }).entitlements
        resolver.refresh()
        assertEquals(EntitlementSource.GRANT, resolver.refresh(force = true).source)
        assertEquals(setOf("paid"), stack.segments.ids())
    }

    @Test
    fun thePurchaseAnswerIsTheEntitlementAtOnce() = runTest {
        val (sent, stack) = answering(200 to me(none), 200 to premium)
        val resolver = stack.purchases(Purchasing.fake(FakePurchasing()), MemoryEntitlementStore(), { catalog }).entitlements
        assertFalse(resolver.refresh().isPremium)
        assertTrue(resolver.record(listOf(FakePurchasing.transaction("premium", originalId = "token1"))).isPremium)
        assertTrue(AppGrowStackEntitlementServer(stack).latest!!.entitlement.active)
        assertTrue(resolver.refresh().isPremium)
        assertEquals(listOf("GET", "POST"), sent.map { it.method })
    }

    @Test
    fun aForgottenEntitlementIsNotRestoredFromTheSavedAnswer() = runTest {
        val (_, stack) = answering(200 to me(premium))
        val resolver = stack.purchases(Purchasing.fake(FakePurchasing()), MemoryEntitlementStore(), { catalog }).entitlements
        resolver.refresh()
        resolver.forget()
        assertFalse(resolver.refresh().isPremium)
        assertEquals(setOf("power_free"), stack.segments.ids())
    }
}

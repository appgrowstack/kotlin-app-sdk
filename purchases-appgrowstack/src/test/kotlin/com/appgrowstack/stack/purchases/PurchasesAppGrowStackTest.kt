package com.appgrowstack.stack.purchases

import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.purchases.EntitlementSource
import com.appgrowstack.purchases.EntitlementState
import com.appgrowstack.purchases.MemoryEntitlementStore
import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseAndroidProduct
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseCatalogPackage
import com.appgrowstack.purchases.PurchasePeriod
import com.appgrowstack.purchases.PurchasePeriodUnit
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.Purchasing
import com.appgrowstack.purchases.testing.FakePurchasing
import com.appgrowstack.purchases.testing.fake
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackIdentity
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
        mapOf(OfferingID.DEFAULT to listOf(PurchaseCatalogPackage("\$rc_annual", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("premium", "annual")),
            PurchaseCatalogPackage("pass", PurchasePlan.PASS, android = PurchaseAndroidProduct("pass_30d"), passLength = PurchasePeriod(PurchasePeriodUnit.DAY, 30)),
        )),
    )

    private val none = """{"active":false,"source":null,"product_id":null,"state":"none","expires_at":null,"will_renew":null,"grant":null}"""

    private fun me(entitlement: String, group: String = "power_free") =
        """{"unread":[],"segments":{"ids":["$group"],"computed_at":1},"price":{"tier":null,"experiment":null},"entitlement":$entitlement,"offer_windows":[]}"""

    private fun received(body: String, request: AppGrowStackRequest, result: (String) -> String = { ACCEPTED }): String {
        val sent = request.body?.let { Json.parseToJsonElement(it.decodeToString()).jsonObject } ?: return body
        val ids = sent["purchases"]?.jsonArray?.map { it.jsonObject.getValue("purchase_token").jsonPrimitive.content }
            ?: sent.getValue("transactions").jsonArray.map { it.jsonPrimitive.content }
        return body.trimEnd().dropLast(1) + ""","results":[${ids.joinToString(",", transform = result)}]}"""
    }

    private fun answering(vararg answers: Pair<Int, String>): Pair<MutableList<AppGrowStackRequest>, AppGrowStack> {
        val sent = mutableListOf<AppGrowStackRequest>()
        val queue = ArrayDeque(answers.toList())
        return sent to AppGrowStack(
            "pk_KUdMabcdefghijklmnopqrst", emptyList(), AppGrowStackServer.Staging, "A1B2C3D4-0000-4000-8000-00000000000F",
            app = app, clock = clock, storage = MemoryAppGrowStackStorage(),
            http = { request ->
                sent += request
                val (status, body) = queue.removeFirstOrNull() ?: (500 to "")
                AppGrowStackResponse(status, (if (status == 200) received(body, request) else body).toByteArray())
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
        assertEquals(EntitlementState.ACTIVE, AppGrowStackEntitlementServer(stack).send(purchases, null, emptyList()).answer!!.state)
        assertEquals(listOf(20, 1), sent.map { Json.parseToJsonElement(it.body!!.decodeToString()).jsonObject.getValue("purchases").jsonArray.size })
        assertTrue(sent.all { it.url.endsWith("/v1/entitlements/google/purchases") && it.method == "POST" })
        val first = Json.parseToJsonElement(sent.first().body!!.decodeToString()).jsonObject.getValue("purchases").jsonArray.first().jsonObject
        assertEquals("token1", first.getValue("purchase_token").jsonPrimitive.content)
        assertEquals("premium", first.getValue("product_id").jsonPrimitive.content)
    }

    @Test
    fun appStoreTransactionsGoToTheTransactionsEndpoint() = runTest {
        val (sent, stack) = answering(200 to premium)
        AppGrowStackEntitlementServer(stack).send(listOf(FakePurchasing.transaction("annual", originalId = "jws", store = PurchaseStore.APP_STORE)), null, emptyList())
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

    @Test
    fun whenThePersonOfTheStackChangesThePurchasesAreSentForTheNextOne() = runTest {
        val (sent, stack) = answering(200 to premium, 200 to premium, 200 to premium)
        val purchasing = FakePurchasing()
        purchasing.transactions = listOf(FakePurchasing.transaction("premium"))
        val entitlements = stack.purchases(Purchasing.fake(purchasing), MemoryEntitlementStore(), { catalog }).entitlements
        entitlements.foreground()
        entitlements.foreground()
        assertEquals(listOf("POST"), sent.map { it.method })
        stack.adopt(AppGrowStackIdentity("uid:next", merged = false))
        entitlements.foreground()
        assertEquals(listOf("POST", "POST"), sent.map { it.method })
        stack.forgetPerson()
        entitlements.foreground()
        assertEquals(listOf(null, "uid:next", "none"), sent.map { it.headers["AppGrowStack-Person"] })
    }

    private fun judging(status: Int): Pair<MutableList<List<String>>, AppGrowStack> {
        val sent = mutableListOf<List<String>>()
        return sent to AppGrowStack(
            "pk_KUdMabcdefghijklmnopqrst", emptyList(), AppGrowStackServer.Staging, "A1B2C3D4-0000-4000-8000-00000000000F",
            app = app, clock = clock, storage = MemoryAppGrowStackStorage(),
            http = { request ->
                sent += Json.parseToJsonElement(request.body!!.decodeToString()).jsonObject.getValue("purchases").jsonArray
                    .map { it.jsonObject.getValue("purchase_token").jsonPrimitive.content }
                val body = received(premium, request) { token ->
                    when (token) {
                        "bad" -> """{"status":"rejected","reason":"bad_signature"}"""
                        "wait" -> """{"status":"retry_later","reason":"store_unavailable"}"""
                        "new" -> """{"status":"not_known_yet","reason":null}"""
                        else -> ACCEPTED
                    }
                }
                AppGrowStackResponse(status, body.toByteArray())
            },
        )
    }

    @Test
    fun aRefusedPurchaseLeavesAndAWaitingOneStays() = runTest {
        val (sent, stack) = judging(200)
        val store = MemoryEntitlementStore()
        val rejected = mutableListOf<Pair<String, String>>()
        val resolver = stack.purchases(
            Purchasing.fake(FakePurchasing()), store, { catalog }, onRejected = { rejected += it.transaction.originalId to it.reason },
        ).entitlements
        val answer = resolver.record(listOf("good", "bad", "wait", "new", "later").map { FakePurchasing.transaction("premium", originalId = it) })
        assertTrue(answer.isPremium)
        assertEquals(listOf("wait", "new"), store.record.unsent.map { it.signed })
        assertEquals(listOf("bad" to "bad_signature"), rejected)
        assertEquals(listOf(listOf("good", "bad", "wait", "new", "later")), sent)
        assertFalse("results" in stack.me.saved.toJson().toString())
    }

    @Test
    fun aFailedRequestKeepsEveryPurchase() = runTest {
        for (status in listOf(400, 401, 403, 404, 408, 429, 500, 503)) {
            val (sent, stack) = judging(status)
            val store = MemoryEntitlementStore()
            val resolver = stack.purchases(Purchasing.fake(FakePurchasing()), store, { catalog }).entitlements
            resolver.record(listOf("good", "bad").map { FakePurchasing.transaction("premium", originalId = it) })
            assertEquals(listOf("good", "bad"), store.record.unsent.map { it.signed }, "$status")
            assertEquals(1, sent.size, "$status")
        }
    }

    private inner class Shop {
        var status = 200
        var refuses: (String) -> Boolean = { false }
        var online = true
        val requests = mutableListOf<AppGrowStackRequest>()
        val store = MemoryEntitlementStore()
        val purchasing = FakePurchasing()
        val stack = AppGrowStack(
            "pk_KUdMabcdefghijklmnopqrst", emptyList(), AppGrowStackServer.Staging, "A1B2C3D4-0000-4000-8000-00000000000F",
            app = app, clock = clock, storage = MemoryAppGrowStackStorage(),
            http = answer@{ request ->
                requests += request
                if (!online) throw java.io.IOException("offline")
                if (request.body?.decodeToString()?.let(refuses) == true) return@answer AppGrowStackResponse(400, "{}".toByteArray())
                AppGrowStackResponse(status, (if (request.body == null) me(none) else received(premium, request)).toByteArray())
            },
        )
        val entitlements = stack.purchases(Purchasing.fake(purchasing), store, { catalog }).entitlements

        fun adopt(person: String) = stack.adopt(AppGrowStackIdentity(person, merged = false))

        fun sent(person: String): List<String> = requests.filter { it.headers["AppGrowStack-Person"] == person && it.body != null }.flatMap { request ->
            Json.parseToJsonElement(request.body!!.decodeToString()).jsonObject.getValue("purchases").jsonArray
                .map { it.jsonObject.getValue("purchase_token").jsonPrimitive.content }.sorted()
        }

        fun bought(id: String, product: String = "premium") = FakePurchasing.transaction(product, originalId = id)
    }

    @Test
    fun aPurchaseTakenWhileSignedOutIsSentAgainAtTheNextSignInOnly() = runTest {
        val shop = Shop()
        shop.stack.forgetPerson()
        shop.entitlements.record(listOf(shop.bought("pass", "pass_30d")))
        shop.entitlements.foreground()
        assertEquals(listOf("pass"), shop.sent("none"))
        shop.adopt("uid:a")
        shop.entitlements.foreground()
        shop.entitlements.foreground()
        assertEquals(listOf("pass"), shop.sent("uid:a"))
        shop.adopt("uid:b")
        shop.entitlements.foreground()
        assertEquals(emptyList(), shop.sent("uid:b"))
    }

    @Test
    fun aPurchaseTakenBeforeTheFirstSignInIsSentAgainAfterARestart() = runTest {
        val shop = Shop()
        shop.entitlements.record(listOf(shop.bought("pass", "pass_30d")))
        shop.adopt("uid:a")
        shop.stack.purchases(Purchasing.fake(FakePurchasing()), shop.store, { catalog }).entitlements.refresh()
        assertEquals(listOf("pass"), shop.sent("uid:a"))
    }

    @Test
    fun aPurchaseOfThePersonBeforeIsNotSentForAnother() = runTest {
        val shop = Shop()
        shop.adopt("uid:a")
        shop.entitlements.record(listOf(shop.bought("linked")))
        shop.status = 503
        shop.entitlements.record(listOf(shop.bought("waited")))
        shop.status = 200
        shop.stack.forgetPerson()
        shop.purchasing.transactions = listOf(shop.bought("linked"))
        shop.entitlements.foreground()
        shop.purchasing.transactions = emptyList()
        shop.entitlements.record(listOf(shop.bought("guest", "pass_30d")))
        shop.adopt("uid:b")
        shop.entitlements.foreground()
        assertEquals(listOf("guest"), shop.sent("uid:b"))
        shop.adopt("uid:a")
        shop.entitlements.foreground()
        assertEquals(2, shop.sent("uid:a").count { it == "waited" })
        assertFalse("guest" in shop.sent("uid:a"))
    }

    @Test
    fun aPurchaseThatCouldNotBeSentStaysWithThePersonWhoBoughtIt() = runTest {
        val shop = Shop()
        shop.adopt("uid:a")
        shop.status = 503
        shop.entitlements.record(listOf(shop.bought("waited")))
        shop.status = 200
        shop.adopt("uid:b")
        shop.entitlements.foreground()
        assertEquals(emptyList(), shop.sent("uid:b"))
        shop.adopt("uid:a")
        shop.entitlements.foreground()
        assertEquals(2, shop.sent("uid:a").size)
        assertEquals(emptyList(), shop.store.record.unsent)
    }

    private fun batches(shop: Shop): List<Int> = shop.requests.filter { it.body != null }
        .map { Json.parseToJsonElement(it.body!!.decodeToString()).jsonObject.getValue("purchases").jsonArray.size }

    @Test
    fun aRefusedBatchDoesNotStopTheBatchesAfterIt() = runTest {
        val shop = Shop()
        shop.refuses = { "\"t0\"" in it }
        assertTrue(shop.entitlements.record((0..44).map { shop.bought("t$it") }).isPremium)
        assertEquals(listOf(20, 20, 5), batches(shop))
        assertEquals((0..19).map { "t$it" }, shop.store.record.unsent.map { it.signed })
    }

    @Test
    fun aBrokenConnectionStopsTheSendingAndKeepsEveryPurchase() = runTest {
        val shop = Shop()
        shop.online = false
        shop.entitlements.record((0..44).map { shop.bought("t$it") })
        assertEquals(listOf(20), batches(shop))
        assertEquals(45, shop.store.record.unsent.size)
    }

    @Test
    fun purchasesThatWaitAreNotDroppedPastFifty() = runTest {
        val shop = Shop()
        shop.status = 503
        for (id in 0..59) shop.entitlements.record(listOf(shop.bought("t$id")))
        assertEquals((0..59).map { "t$it" }, shop.store.record.unsent.map { it.signed })
        shop.status = 200
        shop.entitlements.foreground()
        assertEquals(emptyList(), shop.store.record.unsent)
    }

    @Test
    fun theRequestSaysThatResultsAreRead() = runTest {
        val shop = Shop()
        shop.entitlements.record(listOf(shop.bought("t")))
        assertEquals("1", shop.requests.first { it.body != null }.headers["AppGrowStack-Purchase-Results"])
        AppGrowStackEntitlementServer(shop.stack).read()
        assertNull(shop.requests.last { it.body == null }.headers["AppGrowStack-Purchase-Results"])
        AppGrowStackEntitlementServer(shop.stack).send(listOf(FakePurchasing.transaction("annual", originalId = "jws", store = PurchaseStore.APP_STORE)), null, emptyList())
        assertEquals("1", shop.requests.last().headers["AppGrowStack-Purchase-Results"])
    }

    private companion object {
        const val ACCEPTED = """{"status":"accepted","reason":null}"""
    }
}

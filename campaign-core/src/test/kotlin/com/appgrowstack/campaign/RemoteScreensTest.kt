package com.appgrowstack.campaign

import kotlinx.serialization.json.JsonObject
import com.appgrowstack.campaign.testing.FakeRemoteScreenBundleFetcher
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.campaign.testing.FakeRemoteScreenPurchasing
import com.appgrowstack.campaign.testing.RecordingRemoteScreenSink
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RemoteScreensTest {
    private val darkGold = "<html>dark gold</html>".toByteArray()
    private val current = "<html>current</html>".toByteArray()
    private val darkSha = RemoteScreenBundles.sha256(darkGold)
    private val currentSha = RemoteScreenBundles.sha256(current)
    private val script = "A".repeat(43) + "="

    private val currentRef = RemoteScreenSpec("paywall_current_v1", currentSha, RemoteScreenKind.PAYWALL, script, "skip", "0.1.0", listOf("habit_name"))
    private val darkRef = RemoteScreenSpec("paywall_dark_gold_v1", darkSha, RemoteScreenKind.PAYWALL, script, "paywall_current_v1", "0.1.0", listOf("habit_name", "feature"))
    private fun show(screen: RemoteScreenSpec = darkRef) = RemoteScreenRequest(
        screen, mapOf(currentRef.id to currentRef, darkRef.id to darkRef), "locked_feature",
        campaign = "paywall-locked-feature", priceTier = "t4800", offering = "tier_4800", setVersion = 9,
    )

    private val annual = RemoteScreenProduct.of(PurchasePackage("\$rc_annual", "gohobi.pro.annual.4800", PurchasePlan.ANNUAL, "¥4,800", 4_800_000_000, "JPY"))!!

    private var now = Instant.parse("2026-12-10T03:00:00Z")
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = now
    }

    private val directory: File = Files.createTempDirectory("screens").toFile()
    private val recorder = RecordingRemoteScreenSink()
    private val book = RequestBook(mapOf("locked_feature" to show()))
    private val store = FakeRemoteScreenPurchasing(products = mapOf("tier_4800" to listOf(annual)))
    private fun screens(bundles: RemoteScreenBundles = RemoteScreenBundles(directory), paywallCount: (() -> Int)? = null) = RemoteScreenHost(
        bundles = bundles, purchases = store.purchases, record = recorder.record,
        lang = { "ja" }, region = { "JP" }, urlHosts = setOf("gohobishukan.com"), clock = clock, paywallCount = paywallCount,
    ).also(book::attach)

    private suspend fun stored(): RemoteScreenBundles = RemoteScreenBundles(directory).also {
        it.prefetch(listOf(darkSha, currentSha), FakeRemoteScreenBundleFetcher(mapOf(darkSha to darkGold, currentSha to current)))
    }


    @Test
    fun bundlesAreKeptOnlyWhenTheirHashMatches() = runTest {
        val store = RemoteScreenBundles(directory)
        val kept = store.prefetch(listOf(darkSha, currentSha, "f".repeat(64)), FakeRemoteScreenBundleFetcher(mapOf(darkSha to darkGold, currentSha to "tampered".toByteArray())))
        assertEquals(setOf(darkSha), kept)
        assertIs<RemoteScreenBundleOpen.Ready>(store.open(darkSha))
        assertEquals(RemoteScreenBundleOpen.Failed(RemoteScreenFailure.BUNDLE_MISSING), store.open(currentSha))
        File(store.directory, "$darkSha.html").writeText("changed")
        assertEquals(RemoteScreenBundleOpen.Failed(RemoteScreenFailure.HASH_MISMATCH), store.open(darkSha))
        assertFalse(store.has(darkSha))
    }

    @Test
    fun aMissingBundleFallsBackToTheNamedScreenThenToTheApp() = runTest {
        val bundles = RemoteScreenBundles(directory).also { it.prefetch(listOf(currentSha), FakeRemoteScreenBundleFetcher(mapOf(currentSha to current))) }
        val plan = assertIs<RemoteScreenOpen.Ready>(screens(bundles).open(book.request("locked_feature"))).plan
        assertEquals("paywall_current_v1", plan.screen.id)
        assertEquals(JsonPrimitive("bundle_missing"), recorder.events.single().params["reason"])

        recorder.events.clear()
        val empty = RemoteScreenBundles(Files.createTempDirectory("empty").toFile())
        assertEquals(RemoteScreenOpen.Skipped, screens(empty).open(book.request("locked_feature")))
        assertEquals(listOf("paywall_dark_gold_v1", "paywall_current_v1"), recorder.events.map { it.params["screen"]!!.jsonPrimitive.content })
    }

    @Test
    fun aHostTooOldFallsBack() = runTest {
        book.requests = mapOf("locked_feature" to show(darkRef.copy(minHost = "9.0.0")))
        val plan = assertIs<RemoteScreenOpen.Ready>(screens(stored()).open(book.request("locked_feature"))).plan
        assertEquals("paywall_current_v1", plan.screen.id)
        assertEquals(JsonPrimitive("host_too_old"), recorder.events.single().params["reason"])
        assertTrue(RemoteScreenHostRules.hostFits("0.0.9", "0.1.0"))
        assertFalse(RemoteScreenHostRules.hostFits("0.2", "0.1.0"))
        assertFalse(RemoteScreenHostRules.hostFits("x", "0.1.0"))
    }

    @Test
    fun aPaywallWithoutProductsIsNeverOpenedAndEndsInTheApp() = runTest {
        store.products = emptyMap()
        assertEquals(RemoteScreenOpen.Skipped, screens(stored()).open(book.request("locked_feature")))
        assertEquals(
            listOf("paywall_dark_gold_v1:no_products", "paywall_current_v1:no_products"),
            recorder.events.map { "${it.params["screen"]!!.jsonPrimitive.content}:${it.params["reason"]!!.jsonPrimitive.content}" },
        )
    }

    @Test
    fun aPaywallWithoutProductsFallsBackToAScreenThatSellsNothing() = runTest {
        store.products = emptyMap()
        val welcome = currentRef.copy(kind = RemoteScreenKind.FULLSCREEN)
        book.requests = mapOf("locked_feature" to show().copy(screens = mapOf(welcome.id to welcome, darkRef.id to darkRef)))
        val plan = assertIs<RemoteScreenOpen.Ready>(screens(stored()).open(book.request("locked_feature"))).plan
        assertEquals("paywall_current_v1", plan.screen.id)
        assertEquals(listOf(JsonPrimitive("no_products")), recorder.events.map { it.params["reason"] })
    }

    @Test
    fun aTimedOutScreenFallsBackOnceAndNeverLoops() = runTest {
        val screens = screens(stored())
        val first = assertIs<RemoteScreenOpen.Ready>(screens.open(book.request("locked_feature"))).plan
        val step = screens.step(screens.session(first), RemoteScreenHostInput.Tick(RemoteScreenHostRules.READY_TIMEOUT_MILLIS))
        assertEquals(listOf<RemoteScreenHostEffect>(RemoteScreenHostEffect.Fallback(RemoteScreenFailure.TIMEOUT)), step.effects)
        val second = assertIs<RemoteScreenOpen.Ready>(screens.fallback(first)).plan
        assertEquals("paywall_current_v1", second.screen.id)
        assertEquals(RemoteScreenOpen.Skipped, screens.fallback(second))
    }

    @Test
    fun aCardOpensWithoutWaitingForPrices() = runTest {
        val cardRef = RemoteScreenSpec("home_card_v1", darkSha, RemoteScreenKind.CARD, script, "skip", "0.1.0", listOf("achieved_count"))
        book.requests = mapOf("home_top" to RemoteScreenRequest(cardRef, mapOf(cardRef.id to cardRef), "home_top", campaign = "home-card", offering = "tier_4800", setVersion = 9))
        val plan = assertIs<RemoteScreenOpen.Ready>(screens(stored()).open(book.request("home_top"))).plan
        assertEquals(emptyList(), plan.products.await())
        assertEquals(emptyList(), store.askedOfferings)
    }

    @Test
    fun theOfferingOfTheRequestIsSoldAndThePageGetsOnlyTheFactsItNames() = runTest {
        val screens = screens(stored())
        val plan = assertIs<RemoteScreenOpen.Ready>(screens.open(book.request("locked_feature", mapOf(
            "habit_name" to JsonPrimitive("読書"), "email" to JsonPrimitive("a@b.c"),
        )))).plan
        assertEquals(listOf(annual), plan.products.await())
        assertEquals(listOf<String?>("tier_4800"), store.askedOfferings)
        assertEquals(JsonObject(mapOf("habit_name" to JsonPrimitive("読書"))), screens.session(plan).contextNow()["facts"])
    }

    @Test
    fun theSourceIsWhereTheAppOpenedThePaywallAndFallsBackToThePlacement() = runTest {
        val screens = screens(stored())
        val plan = assertIs<RemoteScreenOpen.Ready>(screens.open(book.request("locked_feature", source = "limit"))).plan
        assertEquals("limit", plan.source)
        assertEquals("locked_feature", plan.request.placement)
        assertEquals("limit", assertIs<RemoteScreenOpen.Ready>(screens.fallback(plan)).plan.source)
        assertEquals("locked_feature", assertIs<RemoteScreenOpen.Ready>(screens.open(book.request("locked_feature"))).plan.source)
    }

    @Test
    fun theAppCountsTheShownPaywalls() = runTest {
        val screens = screens(stored(), paywallCount = { 12 })
        val session = screens.session(assertIs<RemoteScreenOpen.Ready>(screens.open(book.request("locked_feature"))).plan)
        screens.step(session, RemoteScreenHostInput.Message(200, """{"id":1,"method":"ready"}"""))
        assertEquals(JsonPrimitive(12), recorder.named("paywall_shown").single().params["nth"])
    }

    @Test
    fun aPaywallLeftForTheBackgroundIsRecordedWithHowLongItWasOpen() = runTest {
        val screens = screens(stored())
        val plan = assertIs<RemoteScreenOpen.Ready>(screens.open(book.request("locked_feature"))).plan
        val session = screens.session(plan)
        screens.step(session, RemoteScreenHostInput.Background(100))
        screens.step(session, RemoteScreenHostInput.Message(200, """{"id":1,"method":"ready"}"""))
        screens.step(session, RemoteScreenHostInput.Background(13_200))
        screens.step(session, RemoteScreenHostInput.NativeClose(20_200, RemoteScreenCloseHow.SWIPE))
        val background = recorder.events.filter { it.name == "paywall_backgrounded" }
        assertEquals(1, background.size)
        assertEquals(JsonPrimitive(13L), background.single().params["open_s"])
        assertEquals(listOf<Pair<String?, RemoteScreenCloseHow>>("paywall-locked-feature" to RemoteScreenCloseHow.SWIPE), book.closed)
    }

    @Test
    fun stepsReportTheRequestAndRecordPaywallEvents() = runTest {
        book.onShown = { recorder.record(RemoteScreenEvent("experiment_exposed", JsonObject(emptyMap()))) }
        val screens = screens(stored())
        val plan = assertIs<RemoteScreenOpen.Ready>(screens.open(book.request("locked_feature"))).plan
        val session = screens.session(plan)
        screens.step(session, RemoteScreenHostInput.Message(200, """{"id":1,"method":"ready"}"""))
        screens.step(session, RemoteScreenHostInput.Message(4_200, """{"id":2,"method":"purchase","args":{"packageId":"${'$'}rc_annual"}}"""))
        assertEquals(listOf("\$rc_annual"), store.bought.map { it.id })
        assertEquals(listOf<String?>("paywall-locked-feature"), book.shown)
        assertEquals(listOf<Pair<String?, RemoteScreenCloseHow>>("paywall-locked-feature" to RemoteScreenCloseHow.PURCHASED), book.closed)
        assertEquals(
            listOf("experiment_exposed", "screen_shown", "paywall_shown", "screen_closed", "paywall_purchase_tapped", "paywall_purchase_result", "paywall_closed"),
            recorder.events.map { it.name },
        )
        val closed = recorder.named("paywall_closed").single().params
        assertEquals(JsonPrimitive("purchased"), closed["result"])
        assertEquals(JsonPrimitive("yearly"), closed["product"])
        assertEquals(JsonPrimitive(session.paywallId), closed["pw_id"])
    }
}

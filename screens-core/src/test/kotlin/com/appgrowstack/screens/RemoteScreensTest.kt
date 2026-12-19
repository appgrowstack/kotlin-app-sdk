package com.appgrowstack.screens

import com.appgrowstack.screens.testing.FakeScreenBundleSource
import com.appgrowstack.screens.testing.FakeScreenDecider
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.screens.testing.FakeScreenPurchasing
import com.appgrowstack.screens.testing.ScreenEventRecorder
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.buildJsonObject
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
    private val darkSha = ScreenBundleStore.sha256(darkGold)
    private val currentSha = ScreenBundleStore.sha256(current)
    private val script = "A".repeat(43) + "="

    private val currentRef = ScreenBundleRef("paywall_current_v1", currentSha, ScreenKind.PAYWALL, script, "skip", "0.1.0", listOf("habit_name"))
    private val darkRef = ScreenBundleRef("paywall_dark_gold_v1", darkSha, ScreenKind.PAYWALL, script, "paywall_current_v1", "0.1.0", listOf("habit_name", "feature"))
    private fun show(screen: ScreenBundleRef = darkRef) = ScreenDecision.Show(
        "paywall-locked-feature", screen, mapOf(currentRef.id to currentRef, darkRef.id to darkRef), 9, priceTier = "t4800", offering = "tier_4800",
    )

    private val annual = ScreenProduct.of(PurchasePackage("\$rc_annual", "gohobi.pro.annual.4800", PurchasePlan.ANNUAL, "¥4,800", 4_800_000_000, "JPY"))

    private var now = Instant.parse("2026-12-10T03:00:00Z")
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = now
    }

    private val directory: File = Files.createTempDirectory("screens").toFile()
    private val recorder = ScreenEventRecorder()
    private val decider = FakeScreenDecider(mapOf("locked_feature" to show()))
    private val store = FakeScreenPurchasing(products = mapOf("tier_4800" to listOf(annual)))
    private val placements = listOf(
        ScreenPlacement("locked_feature", setOf(ScreenKind.PAYWALL), setOf("feature", "habit_name")),
        ScreenPlacement("home_top", setOf(ScreenKind.CARD, ScreenKind.BANNER), setOf("achieved_count"), ScreenHeight(64.0, 160.0)),
    )

    private fun screens(bundles: ScreenBundleStore = ScreenBundleStore(directory)) = RemoteScreens(
        decider = decider, placements = placements, bundles = bundles, purchases = store.purchases, record = recorder.record,
        lang = { "ja" }, region = { "JP" }, urlHosts = setOf("gohobishukan.com"), clock = clock,
    )

    private suspend fun stored(): ScreenBundleStore = ScreenBundleStore(directory).also {
        it.prefetch(listOf(darkSha, currentSha), FakeScreenBundleSource(mapOf(darkSha to darkGold, currentSha to current)))
    }


    @Test
    fun bundlesAreKeptOnlyWhenTheirHashMatches() = runTest {
        val store = ScreenBundleStore(directory)
        val kept = store.prefetch(listOf(darkSha, currentSha, "f".repeat(64)), FakeScreenBundleSource(mapOf(darkSha to darkGold, currentSha to "tampered".toByteArray())))
        assertEquals(setOf(darkSha), kept)
        assertIs<ScreenBundleOpen.Ready>(store.open(darkSha))
        assertEquals(ScreenBundleOpen.Failed(ScreenFailure.BUNDLE_MISSING), store.open(currentSha))
        File(store.directory, "$darkSha.html").writeText("changed")
        assertEquals(ScreenBundleOpen.Failed(ScreenFailure.HASH_MISMATCH), store.open(darkSha))
        assertFalse(store.has(darkSha))
    }

    @Test
    fun aMissingBundleFallsBackToTheNamedScreenThenToTheApp() = runTest {
        val bundles = ScreenBundleStore(directory).also { it.prefetch(listOf(currentSha), FakeScreenBundleSource(mapOf(currentSha to current))) }
        val plan = assertIs<ScreenOpen.Ready>(screens(bundles).open("locked_feature")).plan
        assertEquals("paywall_current_v1", plan.screen.id)
        assertEquals(JsonPrimitive("bundle_missing"), recorder.events.single().params["reason"])

        recorder.events.clear()
        val empty = ScreenBundleStore(Files.createTempDirectory("empty").toFile())
        assertEquals(ScreenOpen.Skipped, screens(empty).open("locked_feature"))
        assertEquals(listOf("paywall_dark_gold_v1", "paywall_current_v1"), recorder.events.map { it.params["screen"]!!.jsonPrimitive.content })
    }

    @Test
    fun aHostTooOldFallsBack() = runTest {
        decider.decisions = mapOf("locked_feature" to show(darkRef.copy(minHost = "9.0.0")))
        val plan = assertIs<ScreenOpen.Ready>(screens(stored()).open("locked_feature")).plan
        assertEquals("paywall_current_v1", plan.screen.id)
        assertEquals(JsonPrimitive("host_too_old"), recorder.events.single().params["reason"])
        assertTrue(ScreenHostRules.hostFits("0.0.9", "0.1.0"))
        assertFalse(ScreenHostRules.hostFits("0.2", "0.1.0"))
        assertFalse(ScreenHostRules.hostFits("x", "0.1.0"))
    }

    @Test
    fun aPaywallWithoutProductsIsNeverOpenedAndEndsInTheApp() = runTest {
        store.products = emptyMap()
        assertEquals(ScreenOpen.Skipped, screens(stored()).open("locked_feature"))
        assertEquals(
            listOf("paywall_dark_gold_v1:no_products", "paywall_current_v1:no_products"),
            recorder.events.map { "${it.params["screen"]!!.jsonPrimitive.content}:${it.params["reason"]!!.jsonPrimitive.content}" },
        )
    }

    @Test
    fun aPaywallWithoutProductsFallsBackToAScreenThatSellsNothing() = runTest {
        store.products = emptyMap()
        val welcome = currentRef.copy(kind = ScreenKind.FULLSCREEN)
        decider.decisions = mapOf("locked_feature" to show().copy(screens = mapOf(welcome.id to welcome, darkRef.id to darkRef)))
        val plan = assertIs<ScreenOpen.Ready>(screens(stored()).open("locked_feature")).plan
        assertEquals("paywall_current_v1", plan.screen.id)
        assertEquals(listOf(JsonPrimitive("no_products")), recorder.events.map { it.params["reason"] })
    }

    @Test
    fun aTimedOutScreenFallsBackOnceAndNeverLoops() = runTest {
        val screens = screens(stored())
        val first = assertIs<ScreenOpen.Ready>(screens.open("locked_feature")).plan
        val step = screens.step(screens.session(first), ScreenInput.Tick(1_500))
        assertEquals(listOf<ScreenEffect>(ScreenEffect.Fallback(ScreenFailure.TIMEOUT)), step.effects)
        val second = assertIs<ScreenOpen.Ready>(screens.fallback(first)).plan
        assertEquals("paywall_current_v1", second.screen.id)
        assertEquals(ScreenOpen.Skipped, screens.fallback(second))
    }

    @Test
    fun aCardOpensWithoutWaitingForPrices() = runTest {
        val cardRef = ScreenBundleRef("home_card_v1", darkSha, ScreenKind.CARD, script, "skip", "0.1.0", listOf("achieved_count"))
        decider.decisions = mapOf("home_top" to ScreenDecision.Show("home-card", cardRef, mapOf(cardRef.id to cardRef), 9, offering = "tier_4800"))
        val plan = assertIs<ScreenOpen.Ready>(screens(stored()).open("home_top")).plan
        assertEquals(emptyList(), plan.products.await())
        assertEquals(emptyList(), store.askedOfferings)
    }

    @Test
    fun theOfferingOfTheDecisionIsSoldAndFactsAreThePlacements() = runTest {
        val screens = screens(stored())
        val plan = assertIs<ScreenOpen.Ready>(screens.open("locked_feature", mapOf(
            "habit_name" to JsonPrimitive("読書"), "email" to JsonPrimitive("a@b.c"),
        ))).plan
        assertEquals(listOf(annual), plan.products.await())
        assertEquals(listOf<String?>("tier_4800"), store.askedOfferings)
        assertEquals(setOf("habit_name"), plan.facts.keys)
    }

    @Test
    fun theSourceIsWhereTheAppOpenedThePaywallAndFallsBackToThePlacement() = runTest {
        val screens = screens(stored())
        val plan = assertIs<ScreenOpen.Ready>(screens.open("locked_feature", source = "limit")).plan
        assertEquals("limit", plan.source)
        assertEquals("locked_feature", plan.placement.name)
        assertEquals("limit", assertIs<ScreenOpen.Ready>(screens.fallback(plan)).plan.source)
        assertEquals("locked_feature", assertIs<ScreenOpen.Ready>(screens.open("locked_feature")).plan.source)
    }

    @Test
    fun theAppCountsTheShownPaywalls() = runTest {
        val screens = RemoteScreens(
            decider = decider, placements = placements, bundles = stored(), purchases = store.purchases, record = recorder.record,
            lang = { "ja" }, region = { "JP" }, clock = clock, paywallCount = { 12 },
        )
        val session = screens.session(assertIs<ScreenOpen.Ready>(screens.open("locked_feature")).plan)
        screens.step(session, ScreenInput.Message(200, """{"id":1,"method":"ready"}"""))
        assertEquals(JsonPrimitive(12), recorder.named("paywall_shown").single().params["nth"])
    }

    @Test
    fun noCampaignOrAnUnknownPlacementIsSkipped() = runTest {
        val screens = screens(stored())
        assertEquals(ScreenOpen.Skipped, screens.open("trial_end"))
        decider.decisions = mapOf("home_top" to show())
        assertEquals(ScreenOpen.Skipped, screens.open("home_top"))
    }

    @Test
    fun aPaywallLeftForTheBackgroundIsRecordedWithHowLongItWasOpen() = runTest {
        val screens = screens(stored())
        val plan = assertIs<ScreenOpen.Ready>(screens.open("locked_feature")).plan
        val session = screens.session(plan)
        screens.step(session, ScreenInput.Background(100))
        screens.step(session, ScreenInput.Message(200, """{"id":1,"method":"ready"}"""))
        screens.step(session, ScreenInput.Background(13_200))
        screens.step(session, ScreenInput.NativeClose(20_200, ScreenCloseHow.SWIPE))
        val background = recorder.events.filter { it.name == "paywall_backgrounded" }
        assertEquals(1, background.size)
        assertEquals(JsonPrimitive(13L), background.single().params["open_s"])
        assertEquals(listOf("paywall-locked-feature" to ScreenCloseHow.SWIPE), decider.closed)
    }

    @Test
    fun stepsTellTheDeciderAndRecordPaywallEvents() = runTest {
        decider.exposures = listOf(ScreenEvent("experiment_exposed", buildJsonObject { put("surface", "screen") }))
        val screens = screens(stored())
        val plan = assertIs<ScreenOpen.Ready>(screens.open("locked_feature")).plan
        val session = screens.session(plan)
        screens.step(session, ScreenInput.Message(200, """{"id":1,"method":"ready"}"""))
        screens.step(session, ScreenInput.Message(4_200, """{"id":2,"method":"purchase","args":{"packageId":"${'$'}rc_annual"}}"""))
        assertEquals(listOf("\$rc_annual"), store.bought.map { it.id })
        assertEquals(listOf("paywall-locked-feature"), decider.shown)
        assertEquals(listOf("paywall-locked-feature" to ScreenCloseHow.PURCHASED), decider.closed)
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

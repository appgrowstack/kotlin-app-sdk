package com.appgrowstack.screens

import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.EntitlementSource
import com.appgrowstack.purchases.EntitlementState
import com.appgrowstack.purchases.MemoryEntitlementStore
import com.appgrowstack.purchases.PurchaseAndroidProduct
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseCatalogPackage
import com.appgrowstack.purchases.PurchaseOption
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.ServerEntitlement
import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.EntitlementServer
import com.appgrowstack.purchases.StoreTransaction
import com.appgrowstack.screens.testing.FakeScreenBundleSource
import com.appgrowstack.screens.testing.FakeScreenDecider
import com.appgrowstack.screens.testing.FakeScreenPurchasing
import com.appgrowstack.screens.testing.FakeScreenSurface
import com.appgrowstack.screens.testing.FakeScreenSurface.Behavior
import com.appgrowstack.screens.testing.ScreenEventRecorder
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PaywallTest {
    private val pages = listOf("paywall", "offer", "envelope", "confirm").associateWith { "<html>$it</html>".toByteArray() }
    private val script = "A".repeat(43) + "="
    private fun ref(id: String, kind: ScreenKind = ScreenKind.PAYWALL) =
        ScreenBundleRef(id, ScreenBundleStore.sha256(pages.getValue(id)), kind, script, "skip", "0.1.0")

    private val paywall = ref("paywall")
    private val offer = ref("offer")
    private val envelope = ref("envelope", ScreenKind.FULLSCREEN)
    private val confirm = ref("confirm", ScreenKind.MODAL)
    private val screensById = listOf(paywall, offer, envelope, confirm).associateBy { it.id }
    private val annual = ScreenProduct("\$rc_annual", "premium", "¥6,000", "year")
    private val recorder = ScreenEventRecorder()
    private val decider = FakeScreenDecider()
    private val store = FakeScreenPurchasing(products = mapOf(null to listOf(annual), "default" to listOf(annual), "annual_offer" to listOf(annual)))
    private class Server : EntitlementServer {
        var answer: ServerEntitlement = ServerEntitlement.NONE
        override suspend fun read(): ServerEntitlement = answer
        override suspend fun send(transactions: List<StoreTransaction>): ServerEntitlement {
            transactions.lastOrNull()?.let { answer = ServerEntitlement(true, EntitlementSource.STORE, it.productId, EntitlementState.ACTIVE, null, true, null) }
            return answer
        }
    }

    private val server = Server()
    private var now = Instant.parse("2026-12-19T03:00:00Z")
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = now
    }
    private val made = mutableListOf<FakeScreenSurface>()
    private var failing = emptySet<String>()

    private fun show(campaign: String, screen: ScreenBundleRef, paywall: PaywallValues? = null, flow: ScreenFlow? = null) = ScreenDecision.Show(
        campaign, screen, screensById, 1, offering = "default", paywall = paywall, flow = flow,
        flowScreens = flow?.steps?.mapValues { screensById.getValue(it.value.screen) }.orEmpty(),
    )

    private class Built(val paywall: Paywall, val screens: RemoteScreens, val entitlements: EntitlementResolver)

    private suspend fun TestScope.build(placement: PaywallPlacement? = null, offers: List<PaywallOffer> = emptyList()): Built {
        val bundles = ScreenBundleStore(Files.createTempDirectory("paywall").toFile())
        val stored = pages.filterKeys { it !in failing }.values.associateBy(ScreenBundleStore::sha256)
        bundles.prefetch(stored.keys.toList(), FakeScreenBundleSource(stored))
        val entitlements = EntitlementResolver(store, server, MemoryEntitlementStore(), { now })
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val screens = RemoteScreens(
            decider = decider, placements = listOf(ScreenPlacement("onboarding_end", setOf(ScreenKind.PAYWALL, ScreenKind.FULLSCREEN))), bundles = bundles,
            purchases = ScreenPurchases(store, entitlements), record = recorder.record, lang = { "ja" }, clock = clock,
            callbacks = dispatcher, scope = backgroundScope,
        ).apply {
            surfaces = { FakeScreenSurface(Behavior.Ready()).also { made += it } }
        }
        val catalog = PurchaseCatalog(mapOf(OfferingID("annual_offer") to listOf(PurchaseCatalogPackage("\$rc_annual", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("premium", "annual-intro")))))
        val windows = OfferWindows(now = { now }, offers = { offers }, catalog = { catalog })
        val paywall = Paywall(
            screens, entitlements, windows,
            placements = { name -> placement ?: PaywallPlacement(name) },
            legal = { PaywallLegal("https://example.com/terms", "https://example.com/privacy") },
            record = recorder.record, clock = clock, callbacks = dispatcher, scope = backgroundScope,
        )
        entitlements.refresh()
        return Built(paywall, screens, entitlements)
    }

    private suspend fun RemoteScreens.top(id: String): ScreenPresentation {
        val presentation = presenting.first { it?.plan?.screen?.id == id }!!
        if (!presentation.run.isReady) {
            sheetStarted(presentation)
            assertTrue(awaitReady(presentation))
            sheetUp(presentation)
        }
        return presentation
    }

    private suspend fun ScreenPresentation.send(message: String) {
        run.receive(message, ScreenOrigin(true, ScreenPage.ORIGIN))
    }

    @Test
    fun aPersonWithTheEntitlementGoesOnWithoutAPaywall() = runTest {
        server.answer = ServerEntitlement(true, EntitlementSource.STORE, "premium", EntitlementState.ACTIVE, null, true, null)
        decider.decisions = mapOf("onboarding_end" to show("hard", paywall, PaywallValues(PaywallGate.PURCHASE, PaywallCloseButton.NEVER)))
        val built = build()
        assertEquals(PaywallOutcome.Entitled(EntitlementSource.STORE), built.paywall.recommend("onboarding_end"))
        assertTrue(made.isEmpty())
        assertEquals(JsonPrimitive("entitled"), recorder.named("paywall_gate_resolved").single().params["outcome"])
    }

    @Test
    fun noCampaignAndASoftPlacementSkipsAndStillCallsTheFeature() = runTest {
        val built = build()
        var called = false
        built.paywall.register("onboarding_end") { called = true }.join()
        assertTrue(called)
        assertEquals(PaywallOutcome.Skipped, built.paywall.recommend("onboarding_end"))
    }

    @Test
    fun openingByTapShowsAClosablePaywallWhereRecommendingSkips() = runTest {
        val built = build()
        assertEquals(PaywallOutcome.Skipped, built.paywall.recommend("onboarding_end"))
        val outcome = async { built.paywall.open("onboarding_end") }
        val minimal = built.paywall.minimal.first { it != null }!!
        assertTrue(minimal.closable)
        minimal.close()
        assertEquals(PaywallOpenOutcome.Closed, outcome.await())
        assertEquals(JsonPrimitive("closed"), recorder.named("paywall_gate_resolved").last().params["outcome"])
    }

    @Test
    fun aHardPaywallHasNoCloseButtonAndGoesOnOnlyAfterBuying() = runTest {
        decider.decisions = mapOf("onboarding_end" to show("hard", paywall, PaywallValues(PaywallGate.PURCHASE, PaywallCloseButton.NEVER)))
        val built = build()
        var called = false
        val job = built.paywall.register("onboarding_end") { called = true }
        val shown = built.screens.top("paywall")
        assertFalse(shown.closable)
        assertEquals(JsonPrimitive(false), shown.run.session.contextNow()["closable"])
        assertFalse(called)
        shown.send("""{"id":2,"method":"purchase","args":{"packageId":"${'$'}rc_annual"}}""")
        job.join()
        assertTrue(called)
        assertTrue(built.entitlements.current.isPremium)
        assertNull(built.screens.presenting.value)
    }

    @Test
    fun aHardPaywallShowsTheCloseButtonOnlyWhenAFollowUpWouldShowAndComesBackAfterIt() = runTest {
        decider.decisions = mapOf(
            "onboarding_end" to show("hard", paywall, PaywallValues(PaywallGate.PURCHASE, PaywallCloseButton.IF_FOLLOW_UP)),
            "after_decline" to show("offer-after", offer),
        )
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        val original = built.screens.top("paywall")
        assertTrue(original.closable)
        assertEquals(listOf("after_decline"), decider.peeked)
        original.run.close(ScreenCloseHow.CLOSE_BUTTON)
        val follow = built.screens.top("offer")
        assertEquals(2, built.screens.stack.value.size)
        assertEquals("paywall", built.screens.stack.value.first().plan.screen.id)
        follow.run.close(ScreenCloseHow.CLOSE_BUTTON)
        val back = built.screens.stack.first { it.size == 1 }.single()
        assertEquals("paywall", back.plan.screen.id)
        assertTrue(back.run.isReady)
        back.send("""{"id":3,"method":"purchase","args":{"packageId":"${'$'}rc_annual"}}""")
        assertEquals(PaywallOutcome.Purchased("premium"), outcome.await())
        assertEquals(1, recorder.named("paywall_declined").size)
    }

    @Test
    fun aSoftPaywallClosedWithoutBuyingStillCallsTheFeature() = runTest {
        decider.decisions = mapOf("onboarding_end" to show("soft", paywall))
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.screens.top("paywall").run.close(ScreenCloseHow.CLOSE_BUTTON)
        assertEquals(PaywallOutcome.Closed, outcome.await())
    }

    @Test
    fun theEntitlementArrivingWhileShownClosesThePaywall() = runTest {
        decider.decisions = mapOf("onboarding_end" to show("hard", paywall, PaywallValues(PaywallGate.PURCHASE, PaywallCloseButton.NEVER)))
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.screens.top("paywall")
        server.answer = ServerEntitlement(true, EntitlementSource.GRANT, null, EntitlementState.ACTIVE, null, null, null)
        built.entitlements.refresh(force = true)
        assertEquals(PaywallOutcome.Entitled(EntitlementSource.GRANT), outcome.await())
        assertNull(built.screens.presenting.value)
    }

    @Test
    fun aHardPaywallThatCannotLoadFallsBackToTheMinimalPaywall() = runTest {
        failing = setOf("paywall")
        decider.decisions = mapOf("onboarding_end" to show("hard", paywall, PaywallValues(PaywallGate.PURCHASE, PaywallCloseButton.NEVER)))
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        val minimal = built.paywall.minimal.first { it != null }!!
        assertEquals(listOf("\$rc_annual"), minimal.products.map { it.packageId })
        assertEquals("https://example.com/terms", minimal.legal?.terms)
        assertEquals("purchased", minimal.purchase("\$rc_annual"))
        assertEquals(PaywallOutcome.Purchased("premium"), outcome.await())
        assertNull(built.paywall.minimal.value)
    }

    @Test
    fun noCampaignOnAHardPlacementShowsTheMinimalPaywall() = runTest {
        val built = build(PaywallPlacement("onboarding_end", PaywallGate.PURCHASE))
        val outcome = async { built.paywall.recommend("onboarding_end") }
        val minimal = built.paywall.minimal.first { it != null }!!
        assertEquals("restored", minimal.also { store.restoreOutcome = com.appgrowstack.purchases.RestoreOutcome.Restored(emptyList()) }.restore())
        assertEquals(PaywallOutcome.Restored, outcome.await())
    }

    @Test
    fun theAppCanMakeTheMinimalPaywallClosableForAPlacement() = runTest {
        val built = build(PaywallPlacement("onboarding_end", PaywallGate.PURCHASE))
        built.paywall.closableMinimalPlacements = setOf("onboarding_end")
        assertEquals(PaywallPreview(PaywallShown.MINIMAL, null, PaywallGate.PURCHASE, true), built.paywall.presentationResult("onboarding_end"))
        var called = false
        val job = built.paywall.register("onboarding_end") { called = true }
        val minimal = built.paywall.minimal.first { it != null }!!
        assertTrue(minimal.closable)
        minimal.close()
        job.join()
        assertFalse(called)
        assertNull(built.paywall.minimal.value)
        assertEquals(JsonPrimitive("closed"), recorder.named("paywall_gate_resolved").single().params["outcome"])
    }

    @Test
    fun closingTheMinimalPaywallAfterAHardPaywallFailedToLoadAnswersClosed() = runTest {
        failing = setOf("paywall")
        decider.decisions = mapOf("onboarding_end" to show("hard", paywall, PaywallValues(PaywallGate.PURCHASE, PaywallCloseButton.NEVER)))
        val built = build()
        built.paywall.closableMinimalPlacements = setOf("onboarding_end")
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.paywall.minimal.first { it != null }!!.close()
        assertEquals(PaywallOutcome.Closed, outcome.await())
    }

    @Test
    fun theMinimalPaywallIgnoresCloseUnlessTheAppAllowsIt() = runTest {
        val built = build(PaywallPlacement("onboarding_end", PaywallGate.PURCHASE))
        assertEquals(false, built.paywall.presentationResult("onboarding_end").closeButtonShown)
        val outcome = async { built.paywall.recommend("onboarding_end") }
        val minimal = built.paywall.minimal.first { it != null }!!
        minimal.close()
        assertEquals(minimal, built.paywall.minimal.value)
        assertEquals("purchased", minimal.purchase("\$rc_annual"))
        assertEquals(PaywallOutcome.Purchased("premium"), outcome.await())
    }

    @Test
    fun aFlowOpensTheOfferWindowAndStacksTheConfirmStep() = runTest {
        val flow = ScreenFlow(
            "envelope",
            mapOf(
                "envelope" to ScreenFlow.Step("envelope", next = mapOf("open" to "offer", "close" to "end")),
                "offer" to ScreenFlow.Step("offer", "annual_offer", "annual_first_year", mapOf("close" to "confirm")),
                "confirm" to ScreenFlow.Step("confirm", next = mapOf("back" to "offer", "close" to "end")),
            ),
        )
        decider.decisions = mapOf("onboarding_end" to show("flow", envelope, flow = flow))
        val offers = listOf(PaywallOffer("annual_first_year", "annual_offer", 15, storeOfferAndroid = "first-year"))
        val built = build(offers = offers)
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.screens.top("envelope").send("""{"id":2,"method":"next","args":{"name":"open"}}""")
        val offerStep = built.screens.top("offer")
        assertEquals(OfferWindowState.OPEN, built.paywall.offerWindows.state("annual_first_year"))
        assertEquals(PurchaseOption.PlayOffer("first-year"), offerStep.plan.decision.option)
        assertEquals("annual_offer", offerStep.plan.decision.offering)
        assertEquals(Instant.parse("2026-12-19T03:15:00Z"), offerStep.plan.offer?.endsAt)
        assertEquals("2026-12-19T03:15:00.000Z", offerStep.run.session.contextNow()["offer"]?.let { (it as JsonObject)["ends_at"] }?.let { (it as JsonPrimitive).content })
        offerStep.run.close(ScreenCloseHow.CLOSE_BUTTON)
        val confirmStep = built.screens.top("confirm")
        assertEquals(listOf("offer", "confirm"), built.screens.stack.value.map { it.plan.screen.id })
        confirmStep.send("""{"id":2,"method":"next","args":{"name":"back"}}""")
        val again = built.screens.stack.first { it.size == 1 }.single()
        assertEquals("offer", again.plan.screen.id)
        assertTrue(again.run.isReady)
        again.send("""{"id":3,"method":"purchase","args":{"packageId":"${'$'}rc_annual"}}""")
        assertEquals(PaywallOutcome.Purchased("premium"), outcome.await())
        assertEquals(PurchaseOption.PlayOffer("first-year"), store.boughtFrom.single())
        assertEquals(listOf("envelope", "offer", "confirm"), recorder.named("paywall_step_shown").map { it.params.getValue("flow_step").let { p -> (p as JsonPrimitive).content } })
        assertEquals(1, recorder.named("offer_window_started").size)
    }

    @Test
    fun theDebugMenuShowsACampaignEvenToAPersonWithTheEntitlementAndKeepsATrace() = runTest {
        server.answer = ServerEntitlement(true, EntitlementSource.GRANT, null, EntitlementState.ACTIVE, null, null, null)
        val hard = show("hard", paywall, PaywallValues(PaywallGate.PURCHASE, PaywallCloseButton.NEVER))
        val built = build()
        val outcome = async { built.paywall.presentUnconditionally("onboarding_end", hard) }
        val shown = built.screens.top("paywall")
        assertFalse(shown.closable)
        shown.run.close(ScreenCloseHow.ACTION)
        outcome.await()
        val trace = built.paywall.traces.value.single()
        assertEquals("hard", trace.campaign)
        assertEquals(PaywallShown.CAMPAIGN, trace.shown)
        assertEquals(PaywallGate.PURCHASE, trace.gate)
        assertEquals(false, trace.closeButtonShown)
    }
}

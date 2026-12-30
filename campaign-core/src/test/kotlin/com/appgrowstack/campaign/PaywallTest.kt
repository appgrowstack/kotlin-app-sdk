package com.appgrowstack.campaign

import kotlinx.coroutines.selects.select
import com.appgrowstack.campaign.testing.FakeAiSurfaceSource
import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.EntitlementSource
import com.appgrowstack.purchases.EntitlementState
import com.appgrowstack.purchases.MemoryEntitlementStore
import com.appgrowstack.purchases.PurchaseAndroidProduct
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseCatalogPackage
import com.appgrowstack.purchases.PurchaseOffering
import com.appgrowstack.purchases.PurchaseOption
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.ServerEntitlement
import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.EntitlementSending
import com.appgrowstack.purchases.EntitlementServer
import com.appgrowstack.purchases.StoreEntitlement
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.purchases.StoreTransaction
import com.appgrowstack.campaign.testing.FakeRemoteScreenBundleFetcher
import com.appgrowstack.campaign.testing.FakeRemoteScreenPurchasing
import com.appgrowstack.campaign.testing.FakeRemoteScreenSurface
import com.appgrowstack.campaign.testing.FakeRemoteScreenSurface.Behavior
import com.appgrowstack.campaign.testing.RecordingRemoteScreenSink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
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
    private val pages = listOf("paywall", "offer", "envelope", "confirm", "composed").associateWith { "<html>$it</html>".toByteArray() }
    private val script = "A".repeat(43) + "="
    private fun ref(id: String, kind: RemoteScreenKind = RemoteScreenKind.PAYWALL) =
        RemoteScreenSpec(id, RemoteScreenBundles.sha256(pages.getValue(id)), kind, script, "skip", "0.1.0")

    private val composed = ref("composed").copy(facts = listOf("streak"), surface = AiSurfaceSpec("offer_reason", listOf("streak")))
    private val source = FakeAiSurfaceSource()
    private val paywall = ref("paywall")
    private val offer = ref("offer")
    private val envelope = ref("envelope", RemoteScreenKind.FULLSCREEN)
    private val confirm = ref("confirm", RemoteScreenKind.MODAL)
    private val annual = RemoteScreenProduct("\$rc_annual", "premium", "¥6,000", "year")
    private val recorder = RecordingRemoteScreenSink()
    private val set = ScreenSet(
        listOf(paywall, offer, envelope, confirm, composed),
        emptyList(),
        mapOf(
            "pricing" to """{"tiers":[{"id":"t","offering":"default","default":true}]}""",
            "legal" to """{"terms":"https://example.com/terms","privacy":"https://example.com/privacy"}""",
        ),
    )
    private val hardPaywall = "\"paywall\":{\"gate\":\"purchase\",\"close_button\":\"never\"},\"screen\":\"paywall\""
    private val store = FakeRemoteScreenPurchasing(products = mapOf(null to listOf(annual), "default" to listOf(annual), "annual_offer" to listOf(annual)))
    private class Server : EntitlementServer {
        var answer: ServerEntitlement = ServerEntitlement.NONE
        override suspend fun read(): ServerEntitlement = answer
        override suspend fun send(asked: List<StoreTransaction>, person: String?, refreshing: List<StoreTransaction>): EntitlementSending {
            (asked + refreshing).lastOrNull()?.let { answer = ServerEntitlement(true, EntitlementSource.STORE, it.productId, EntitlementState.ACTIVE, null, true, null) }
            return EntitlementSending(answer)
        }
    }

    private val server = Server()
    private var now = Instant.parse("2026-12-19T03:00:00Z")
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = now
    }
    private val made = mutableListOf<FakeRemoteScreenSurface>()
    private var failing = emptySet<String>()
    private var behavior: Behavior = Behavior.Ready()
    private var firstProductsAnswer: CompletableDeferred<Unit>? = null
    private val storeWithSlowFirstAnswer = object : StorePurchasing by store {
        override suspend fun offering(id: OfferingID): Result<PurchaseOffering> {
            firstProductsAnswer.also { firstProductsAnswer = null }?.await()
            return store.offering(id)
        }
    }
    private val premium = ServerEntitlement(true, EntitlementSource.STORE, "app_premium_annual", EntitlementState.ACTIVE, null, true, null)

    private fun campaigns(vararg contents: Triple<String, String, String>) {
        set.campaigns = contents.map { (id, placement, content) -> ScreenSet.campaign(id, placement, content) }
    }

    private fun onOnboardingEnd(id: String, content: String) = campaigns(Triple(id, "onboarding_end", content))

    private class Built(val paywall: Paywall, val screens: RemoteScreenHost, val entitlements: EntitlementResolver)

    private suspend fun TestScope.build(
        fallbackGate: PaywallGate = PaywallGate.NONE,
        offers: List<CampaignTimedOffer> = emptyList(),
        params: CampaignParams = CampaignParams.None,
        pricing: CampaignPricing = CampaignPricing.NONE,
        knowsEntitlement: Boolean = true,
        setLegal: Boolean = true,
    ): Built {
        val bundles = RemoteScreenBundles(Files.createTempDirectory("paywall").toFile())
        val stored = pages.filterKeys { it !in failing }.values.associateBy(RemoteScreenBundles::sha256)
        bundles.prefetch(stored.keys.toList(), FakeRemoteScreenBundleFetcher(stored))
        val entitlements = EntitlementResolver(store, server, MemoryEntitlementStore(), { now })
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val purchases = RemoteScreenPurchases(storeWithSlowFirstAnswer, entitlements)
        val screens = RemoteScreenHost(
            bundles = bundles, purchases = purchases, record = recorder.record, lang = { "ja" }, clock = clock,
            callbacks = dispatcher, scope = backgroundScope, aiSurfaces = AiSurfaces(source, scope = backgroundScope),
        ).apply {
            surfaces = { FakeRemoteScreenSurface(behavior).also { made += it } }
        }
        val catalog = PurchaseCatalog(mapOf(OfferingID("annual_offer") to listOf(PurchaseCatalogPackage("\$rc_annual", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("premium", "annual-intro")))))
        val windows = OfferWindows(now = { now }, offers = { offers }, catalog = { catalog })
        val placed = ScreenSet(set, "placements" to """{"onboarding_end":{"fallback_gate":"${fallbackGate.wire}"}}""")
        val gated = if (setLegal) placed else ScreenSet(placed, "legal" to "null")
        val paywall = Paywall(
            CampaignRuntime(gated.engine(backgroundScope, params), screens, pricing = pricing), screens, purchases, entitlements, windows,
            record = recorder.record, clock = clock, callbacks = dispatcher, scope = backgroundScope,
        )
        if (knowsEntitlement) entitlements.refresh()
        return Built(paywall, screens, entitlements)
    }

    private suspend fun RemoteScreenHost.top(id: String): RemoteScreenShowing {
        val presentation = presenting.first { it?.plan?.screen?.id == id }!!
        if (presentation.run.isHeld) {
            sheetStarted(presentation)
            assertTrue(awaitReady(presentation))
            sheetUp(presentation)
        }
        return presentation
    }

    private suspend fun RemoteScreenShowing.send(message: String) {
        run.receive(message, RemoteScreenOrigin(true, RemoteScreenPage.ORIGIN))
    }

    @Test
    fun aPersonWithTheEntitlementGoesOnWithoutAPaywall() = runTest {
        server.answer = ServerEntitlement(true, EntitlementSource.STORE, "premium", EntitlementState.ACTIVE, null, true, null)
        onOnboardingEnd("hard", hardPaywall)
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
    fun aScreenThatCannotOpenIsNotAScreenThePersonClosed() = runTest {
        onOnboardingEnd("soft", ScreenSet.screen("paywall"))
        val broken = listOf<() -> Unit>({ failing = setOf("paywall") }, { failing = emptySet(); behavior = Behavior.Silent })
        for (breakIt in broken) {
            breakIt()
            val built = build()
            val screens = built.screens
            backgroundScope.launch { screens.presenting.collect { shown -> shown?.let { screens.sheetStarted(it); screens.awaitReady(it) } } }
            assertEquals(PaywallOutcome.Skipped, built.paywall.recommend("onboarding_end"))
            val gate = recorder.named("paywall_gate_resolved").last().params
            assertEquals(JsonPrimitive("skipped"), gate["outcome"])
            assertEquals(JsonPrimitive(true), gate["feature_called"])
            val opened = async { built.paywall.open("onboarding_end") }
            val minimal = built.paywall.minimal.first { it != null }!!
            assertTrue(minimal.closable)
            minimal.close()
            assertEquals(PaywallOpenOutcome.Closed, opened.await())
        }
    }

    @Test
    fun aPaywallWaitsLongerForItsPageThanAScreenWithAFallbackOfTheApp() = runTest {
        behavior = Behavior.Silent
        onOnboardingEnd("soft", ScreenSet.screen("paywall"))
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        val shown = built.screens.presenting.first { it != null }!!
        built.screens.sheetStarted(shown)
        val ready = async { built.screens.awaitReady(shown) }
        advanceTimeBy(2_500)
        assertFalse(ready.isCompleted)
        shown.send("""{"id":1,"method":"ready"}""")
        assertTrue(ready.await())
        shown.run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        assertEquals(PaywallOutcome.Closed, outcome.await())
    }

    @Test
    fun preparingMakesTheScreenThatOpeningShowsEvenWhenTheConditionsDoNotMatch() = runTest {
        set.campaigns = listOf(ScreenSet.campaign("limited", "onboarding_end", ScreenSet.screen("paywall") + ""","audience":{"fact":"platform","eq":"ios"}"""))
        val built = build()
        assertEquals(PaywallOutcome.Skipped, built.paywall.recommend("onboarding_end"))
        built.paywall.prepare("onboarding_end")
        val outcome = async { built.paywall.open("onboarding_end") }
        built.screens.top("paywall").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        assertEquals(PaywallOpenOutcome.Closed, outcome.await())
        assertEquals(1, made.size)
    }

    @Test
    fun openingSaysThatNothingCouldBeShown() = runTest {
        failing = setOf("paywall")
        for (content in listOf(ScreenSet.screen("paywall"), hardPaywall)) {
            onOnboardingEnd("any", content)
            assertEquals(PaywallOpenOutcome.Unavailable, build().paywall.open("onboarding_end"))
        }
    }

    @Test
    fun aScreenThatBreaksAfterItWasShownAnswersClosed() = runTest {
        onOnboardingEnd("soft", ScreenSet.screen("paywall"))
        val built = build()
        val outcome = async { built.paywall.open("onboarding_end") }
        built.screens.top("paywall").run.gone()
        assertEquals(PaywallOpenOutcome.Closed, outcome.await())
        assertEquals(listOf(JsonPrimitive("closed")), recorder.named("paywall_gate_resolved").map { it.params["outcome"] })
    }

    @Test
    fun aLaterStepThatCannotOpenAnswersClosed() = runTest {
        failing = setOf("offer")
        onOnboardingEnd("flow", """"flow":{"start":"envelope","steps":{"envelope":{"screen":"envelope","next":{"open":"offer","close":"end"}},"offer":{"screen":"offer","next":{"close":"end"}}}}""")
        val built = build()
        val outcome = async { built.paywall.open("onboarding_end") }
        built.screens.top("envelope").next("open")
        assertEquals(PaywallOpenOutcome.Closed, outcome.await())
        assertNull(built.paywall.minimal.value)
    }

    @Test
    fun becomingPremiumWhileTheScreenIsMadeShowsNoMinimalPaywall() = runTest {
        for (content in listOf(ScreenSet.screen("paywall"), hardPaywall)) {
            server.answer = ServerEntitlement.NONE
            behavior = Behavior.Silent
            onOnboardingEnd("any", content)
            val built = build()
            val outcome = async { built.paywall.open("onboarding_end") }
            built.screens.presenting.first { it != null }!!.let {
                server.answer = premium
                built.entitlements.refresh(force = true)
                it.run.gone()
            }
            assertEquals(PaywallOpenOutcome.Entitled(EntitlementSource.STORE), outcome.await())
        }
    }

    @Test
    fun openingDoesNotWaitForeverForAPreparationThatNeverEnds() = runTest {
        firstProductsAnswer = CompletableDeferred()
        onOnboardingEnd("soft", ScreenSet.screen("paywall"))
        val built = build()
        backgroundScope.launch { built.paywall.prepare("onboarding_end") }
        runCurrent()
        val outcome = async { built.paywall.open("onboarding_end") }
        built.paywall.minimal.first { it != null }!!.close()
        assertEquals(PaywallOpenOutcome.Closed, outcome.await())
        assertEquals(RemoteScreenHostRules.READY_TIMEOUT_MILLIS, testScheduler.currentTime)
    }

    @Test
    fun aSecondTapWhileThePaywallOpensAnswersUnavailableAndShowsNothingMore() = runTest {
        failing = setOf("paywall")
        onOnboardingEnd("soft", ScreenSet.screen("paywall"))
        val built = build()
        val first = async { built.paywall.open("onboarding_end") }
        val minimal = built.paywall.minimal.first { it != null }!!
        assertEquals(PaywallOpenOutcome.Unavailable, built.paywall.open("onboarding_end"))
        var called = false
        built.paywall.register("onboarding_end") { called = true }.join()
        assertFalse(called)
        assertEquals(minimal, built.paywall.minimal.value)
        minimal.close()
        assertEquals(PaywallOpenOutcome.Closed, first.await())
    }

    @Test
    fun theMinimalPaywallThatOpeningShowsCanAlwaysBeClosed() = runTest {
        failing = setOf("paywall")
        for (content in listOf(null, hardPaywall)) {
            if (content == null) campaigns() else onOnboardingEnd("hard", content)
            val built = build(PaywallGate.PURCHASE)
            val outcome = async { built.paywall.open("onboarding_end") }
            built.paywall.minimal.first { it != null }!!.close()
            assertEquals(PaywallOpenOutcome.Closed, outcome.await())
        }
    }

    @Test
    fun aPaywallForPremiumPeopleStaysOpenWhenTheirEntitlementIsReadAgain() = runTest {
        server.answer = premium
        set.campaigns = listOf(ScreenSet.campaign("upgrade", "subscriber_monthly", ScreenSet.screen("paywall")))
        val built = build()
        val outcome = async { built.paywall.open("subscriber_monthly") }
        val shown = built.screens.top("paywall")
        built.entitlements.refresh(force = true)
        assertFalse(outcome.isCompleted)
        shown.run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        assertEquals(PaywallOpenOutcome.Closed, outcome.await())
    }

    @Test
    fun preparingMakesNothingWhenOpeningShowsTheMinimalPaywall() = runTest {
        set.campaigns = listOf(ScreenSet.campaign("limited", "onboarding_end", ScreenSet.screen("paywall") + ""","audience":{"fact":"platform","eq":"ios"}"""))
        build(PaywallGate.PURCHASE).paywall.prepare("onboarding_end")
        assertEquals(0, made.size)
    }

    @Test
    fun aPreparedFlowOpensWithThePreparedFirstStep() = runTest {
        onOnboardingEnd("flow", """"flow":{"start":"offer","steps":{"offer":{"screen":"offer","offering":"annual_offer","offer":"annual_first_year","next":{"close":"end"}}}}""")
        val built = build(offers = firstYear)
        built.paywall.prepare("onboarding_end")
        val outcome = async { built.paywall.open("onboarding_end") }
        built.screens.top("offer").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        assertEquals(PaywallOpenOutcome.Closed, outcome.await())
        assertEquals(1, made.size)
    }

    @Test
    fun aHardPaywallHasNoCloseButtonAndGoesOnOnlyAfterBuying() = runTest {
        onOnboardingEnd("hard", hardPaywall)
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
        campaigns(
            Triple("hard", "onboarding_end", hardPaywall.replace("never", "if_follow_up")),
            Triple("offer-after", "after_decline", ScreenSet.screen("offer")),
        )
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        val original = built.screens.top("paywall")
        assertTrue(original.closable)
        original.run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        val follow = built.screens.top("offer")
        assertEquals(2, built.screens.stack.value.size)
        assertEquals("paywall", built.screens.stack.value.first().plan.screen.id)
        follow.run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        val back = built.screens.stack.first { it.size == 1 }.single()
        assertEquals("paywall", back.plan.screen.id)
        assertTrue(back.run.isReady)
        back.send("""{"id":3,"method":"purchase","args":{"packageId":"${'$'}rc_annual"}}""")
        assertEquals(PaywallOutcome.Purchased("premium"), outcome.await())
        assertEquals(1, set.recorder.named("paywall_declined").size)
    }

    @Test
    fun aSoftPaywallClosedWithoutBuyingStillCallsTheFeature() = runTest {
        onOnboardingEnd("soft", ScreenSet.screen("paywall"))
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.screens.top("paywall").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        assertEquals(PaywallOutcome.Closed, outcome.await())
    }

    @Test
    fun theEntitlementArrivingWhileShownClosesThePaywall() = runTest {
        onOnboardingEnd("hard", hardPaywall)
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
        onOnboardingEnd("hard", hardPaywall)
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
        val built = build(PaywallGate.PURCHASE)
        val outcome = async { built.paywall.recommend("onboarding_end") }
        val minimal = built.paywall.minimal.first { it != null }!!
        server.answer = ServerEntitlement(true, EntitlementSource.STORE, "app_premium_annual", EntitlementState.ACTIVE, null, true, null)
        assertEquals("restored", minimal.also { store.restoreOutcome = com.appgrowstack.purchases.RestoreOutcome.Restored(emptyList()) }.restore())
        assertEquals(PaywallOutcome.Restored, outcome.await())
    }

    @Test
    fun theLinksOfTheAppAreUsedOnlyWhenTheSetHasNone() = runTest {
        val own = CampaignLegal("https://app.example/terms", "https://app.example/privacy")
        for ((inSet, given, expected) in listOf(Triple(true, own, "https://example.com/terms"), Triple(false, own, own.terms), Triple(false, null, null))) {
            val built = build(PaywallGate.PURCHASE, setLegal = inSet)
            built.paywall.fallbackLegal = given
            val outcome = async { built.paywall.open("onboarding_end") }
            val minimal = built.paywall.minimal.first { it != null }!!
            assertEquals(expected, minimal.legal?.terms)
            assertEquals(minimal.packages.map { it.id }, minimal.products.map { it.packageId })
            minimal.close()
            assertEquals(PaywallOpenOutcome.Closed, outcome.await())
        }
    }

    @Test
    fun theAppCanMakeTheMinimalPaywallClosableForAPlacement() = runTest {
        val built = build(PaywallGate.PURCHASE)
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
        onOnboardingEnd("hard", hardPaywall)
        val built = build()
        built.paywall.closableMinimalPlacements = setOf("onboarding_end")
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.paywall.minimal.first { it != null }!!.close()
        assertEquals(PaywallOutcome.Closed, outcome.await())
    }

    @Test
    fun theMinimalPaywallIgnoresCloseUnlessTheAppAllowsIt() = runTest {
        val built = build(PaywallGate.PURCHASE)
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
        onOnboardingEnd(
            "flow",
            """
            "flow":{"start":"envelope","steps":{
              "envelope":{"screen":"envelope","next":{"open":"offer","close":"end"}},
              "offer":{"screen":"offer","offering":"annual_offer","offer":"annual_first_year","next":{"close":"confirm"}},
              "confirm":{"screen":"confirm","next":{"back":"offer","close":"end"}}}}
            """.trimIndent(),
        )
        val offers = listOf(CampaignTimedOffer("annual_first_year", "annual_offer", 15, storeOfferAndroid = "first-year"))
        val built = build(offers = offers)
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.screens.top("envelope").send("""{"id":2,"method":"next","args":{"name":"open"}}""")
        val offerStep = built.screens.top("offer")
        assertEquals(OfferWindowState.OPEN, built.paywall.offerWindows.state("annual_first_year"))
        assertEquals(PurchaseOption.PlayOffer("first-year"), offerStep.plan.request.paywall?.purchaseOption)
        assertEquals("annual_offer", offerStep.plan.request.offering)
        assertEquals(Instant.parse("2026-12-19T03:15:00Z"), offerStep.plan.offer?.endsAt)
        assertEquals("2026-12-19T03:15:00.000Z", offerStep.run.session.contextNow()["offer"]?.let { (it as JsonObject)["ends_at"] }?.let { (it as JsonPrimitive).content })
        offerStep.run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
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
        onOnboardingEnd("hard", hardPaywall)
        val built = build()
        val outcome = async { built.paywall.presentUnconditionally("onboarding_end") }
        val shown = built.screens.top("paywall")
        assertFalse(shown.closable)
        shown.run.close(RemoteScreenCloseHow.ACTION)
        outcome.await()
        val trace = built.paywall.traces.value.single()
        assertEquals("hard", trace.campaign)
        assertEquals(PaywallShown.CAMPAIGN, trace.shown)
        assertEquals(PaywallGate.PURCHASE, trace.gate)
        assertEquals(false, trace.closeButtonShown)
    }

    @Test
    fun theDebugMenuCanStartFromAStepAndShowOneScreen() = runTest {
        onOnboardingEnd(
            "flow",
            """
            "flow":{"start":"envelope","steps":{
              "envelope":{"screen":"envelope","next":{"open":"confirm","close":"end"}},
              "confirm":{"screen":"confirm","next":{"close":"end"}}}}
            """.trimIndent(),
        )
        val built = build()
        val step = async { built.paywall.presentUnconditionally("onboarding_end", "flow", "confirm") }
        built.screens.top("confirm").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        assertEquals(PaywallOutcome.Closed, step.await())
        assertEquals(PaywallOutcome.Skipped, built.paywall.presentUnconditionally("onboarding_end", "flow", "missing"))
        val before = set.recorder.events.size
        val screen = async { built.paywall.present("offer") }
        built.screens.top("offer").run.close(RemoteScreenCloseHow.ACTION)
        screen.await()
        assertTrue(set.recorder.events.drop(before).none { it.name.startsWith("campaign_") })
        assertEquals(PaywallOutcome.Skipped, built.paywall.present("missing"))
    }

    @Test
    fun aPaywallIsCountedAndRecordedForItsCampaign() = runTest {
        onOnboardingEnd("soft", ScreenSet.screen("paywall"))
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        val shown = built.screens.top("paywall")
        built.screens.sheetStarted(shown)
        assertTrue(built.screens.awaitReady(shown))
        built.screens.sheetUp(shown)
        shown.run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        outcome.await()
        assertEquals(1, built.paywall.runtime.engine.history.record("soft").shownCount)
        assertEquals(1, set.recorder.named("campaign_presented").size)
        assertEquals(CampaignValue.of("close_button"), set.recorder.named("campaign_dismissed").single().params["via"])
    }

    private val threeSteps = """
        "flow":{"start":"envelope","steps":{
          "envelope":{"screen":"envelope","next":{"open":"offer","close":"end"}},
          "offer":{"screen":"offer","offering":"annual_offer","offer":"annual_first_year","next":{"close":"confirm"}},
          "confirm":{"screen":"confirm","next":{"back":"offer","close":"end"}}}}
    """.trimIndent()
    private val firstYear = listOf(CampaignTimedOffer("annual_first_year", "annual_offer", 15, storeOfferAndroid = "first-year"))

    private fun campaignEvents(name: String) = set.recorder.named(name).map { (it.params["campaign"] as CampaignValue.StringValue).value }

    @Test
    fun aFlowIsCountedOnceAtItsFirstStepAndDismissedOnceAtItsEnd() = runTest {
        onOnboardingEnd("flow", threeSteps)
        val built = build(offers = firstYear)
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.screens.top("envelope").send("""{"id":2,"method":"next","args":{"name":"open"}}""")
        built.screens.top("offer").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        built.screens.top("confirm").send("""{"id":2,"method":"next","args":{"name":"back"}}""")
        built.screens.stack.first { it.size == 1 }.single().run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        built.screens.top("confirm").run.close(RemoteScreenCloseHow.SWIPE)
        assertEquals(PaywallOutcome.Closed, outcome.await())
        assertEquals(1, built.paywall.runtime.engine.history.record("flow").shownCount)
        assertEquals(listOf("flow"), campaignEvents("campaign_shown"))
        assertEquals(CampaignValue.of("swipe_down"), set.recorder.named("campaign_dismissed").single().params["via"])
        val endsAt = recorder.named("offer_window_started").single().params["ends_at"]
        assertEquals(JsonPrimitive(Instant.parse("2026-12-19T03:15:00Z").toEpochMilli()), endsAt)
    }

    @Test
    fun eachStepExposesItsOwnParametersAndPriceWhenItIsShown() = runTest {
        onOnboardingEnd("flow", """
            "flow":{"start":"envelope","steps":{
              "envelope":{"screen":"envelope","next":{"open":"offer","close":"end"}},
              "offer":{"screen":{"param":"offer.screen"},"next":{"close":"end"}}}}
        """.trimIndent())
        val exposed = mutableListOf<String>()
        val params = object : CampaignParams {
            override fun read(key: String, type: CampaignParamType): CampaignValue? = CampaignValue.of("offer").takeIf { key == "offer.screen" }
            override fun expose(key: String) { exposed += key }
        }
        val built = build(params = params, pricing = CampaignPricing(personTier = { "t" }, assignmentSource = "app_set_id", exposed = { exposed += it }))
        val outcome = async { built.paywall.recommend("onboarding_end") }
        val first = built.screens.top("envelope")
        assertEquals(emptyList(), exposed)
        first.send("""{"id":2,"method":"next","args":{"name":"open"}}""")
        built.screens.top("offer").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        outcome.await()
        assertEquals(setOf("offer.screen", "t"), exposed.toSet())
    }

    @Test
    fun aPaywallTheAppReportsClosedLeadsToTheFollowUp() = runTest {
        campaigns(Triple("offer-after", "after_decline", ScreenSet.screen("offer")))
        val built = build()
        val reported = async {
            built.paywall.reportClosed(CampaignPaywallClose("onboarding_end", CampaignPaywallOutcome.Declined, 5.0, screen = "own", via = CampaignPaywallVia.CLOSE_BUTTON))
        }
        built.screens.top("offer").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        reported.await()
        assertEquals(listOf("offer-after"), campaignEvents("campaign_shown"))
        assertEquals(listOf("offer-after"), campaignEvents("campaign_dismissed"))
    }

    @Test
    fun aStoreSubscriptionThatHasExpiredDoesNotSkipThePaywall() = runTest {
        onOnboardingEnd("soft", ScreenSet.screen("paywall"))
        store.storeEntitlement = StoreEntitlement("premium", now.minusSeconds(60))
        val built = build(knowsEntitlement = false)
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.screens.top("paywall").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        assertEquals(PaywallOutcome.Closed, outcome.await())
    }

    @Test
    fun aHardPaywallBackFromItsFollowUpIsStillOneShowing() = runTest {
        campaigns(
            Triple("hard", "onboarding_end", hardPaywall.replace("never", "if_follow_up")),
            Triple("offer-after", "after_decline", ScreenSet.screen("offer")),
        )
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.screens.top("paywall").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        built.screens.top("offer").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        built.screens.stack.first { it.size == 1 }.single().send("""{"id":3,"method":"purchase","args":{"packageId":"${'$'}rc_annual"}}""")
        assertEquals(PaywallOutcome.Purchased("premium"), outcome.await())
        assertEquals(listOf("hard", "offer-after"), campaignEvents("campaign_shown"))
        assertEquals(listOf("offer-after"), campaignEvents("campaign_dismissed"))
        assertEquals(listOf("hard"), campaignEvents("campaign_action_completed"))
    }

    @Test
    fun buyingInTheFollowUpOfASoftPaywallAnswersPurchased() = runTest {
        campaigns(
            Triple("soft", "onboarding_end", ScreenSet.screen("paywall")),
            Triple("offer-after", "after_decline", ScreenSet.screen("offer")),
        )
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.screens.top("paywall").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        built.screens.top("offer").send("""{"id":3,"method":"purchase","args":{"packageId":"${'$'}rc_annual"}}""")
        assertEquals(PaywallOutcome.Purchased("premium"), outcome.await())
    }

    private fun declinedScreens() = set.recorder.named("paywall_declined").map { (it.params["screen"] as CampaignValue.StringValue).value }

    private fun closedPaywalls() = recorder.named("paywall_closed").map { (it.params["screen"] as JsonPrimitive).content }

    private suspend fun RemoteScreenShowing.next(name: String) = send("""{"id":2,"method":"next","args":{"name":"$name"}}""")

    private suspend fun RemoteScreenShowing.buy() = send("""{"id":3,"method":"purchase","args":{"packageId":"${'$'}rc_annual"}}""")

    private val plansThenConfirm = """
        "flow":{"start":"plans","steps":{
          "plans":{"screen":"paywall","next":{"confirm":"confirm","close":"end"}},
          "confirm":{"screen":"envelope","next":{"close":"end"}}}}
    """.trimIndent()

    private suspend fun TestScope.backAtTheHardPaywall(built: Built) {
        built.screens.top("paywall").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        built.screens.top("offer").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        built.screens.top("confirm").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        built.screens.stack.first { it.size == 1 && it.single().plan.screen.id == "paywall" }.single().send("""{"id":4,"method":"openOffer"}""")
    }

    private fun hardPaywallWithAnOfferFlow() = campaigns(
        Triple("hard", "onboarding_end", hardPaywall.replace("never", "if_follow_up")),
        Triple(
            "offer-after", "after_decline",
            """
            "flow":{"start":"offer","steps":{
              "offer":{"screen":"offer","offering":"annual_offer","offer":"annual_first_year","next":{"close":"confirm"}},
              "confirm":{"screen":"confirm","next":{"close":"end"}}}}
            """.trimIndent(),
        ),
    )

    @Test
    fun buyingFromTheOfferBannerCompletesTheOffersCampaignOnce() = runTest {
        hardPaywallWithAnOfferFlow()
        val built = build(offers = firstYear)
        val outcome = async { built.paywall.recommend("onboarding_end") }
        backAtTheHardPaywall(built)
        built.screens.top("offer").buy()
        assertEquals(PaywallOutcome.Purchased("premium"), outcome.await())
        assertEquals(JsonPrimitive("banner"), recorder.named("paywall_step_shown").last().params["via"])
        assertEquals(listOf("offer-after"), campaignEvents("campaign_action_completed").filter { it == "offer-after" })
        assertEquals(listOf("hard", "offer-after"), campaignEvents("campaign_shown"))
        assertEquals(1, campaignEvents("campaign_dismissed").count { it == "offer-after" })
    }

    @Test
    fun closingTheOfferOpenedFromTheBannerIsNotCountedAgain() = runTest {
        hardPaywallWithAnOfferFlow()
        val built = build(offers = firstYear)
        val outcome = async { built.paywall.recommend("onboarding_end") }
        backAtTheHardPaywall(built)
        built.screens.top("offer").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        built.screens.top("confirm").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        built.screens.stack.first { it.size == 1 && it.single().plan.screen.id == "paywall" }.single().buy()
        assertEquals(PaywallOutcome.Purchased("premium"), outcome.await())
        assertEquals(listOf("offer-after"), campaignEvents("campaign_dismissed"))
        assertEquals(listOf("hard"), campaignEvents("campaign_action_completed"))
    }

    @Test
    fun leavingAFlowOnTheScreenAfterItsPaywallDeclinesThePaywallOnceAndRunsTheFollowUp() = runTest {
        campaigns(Triple("flow", "onboarding_end", plansThenConfirm), Triple("offer-after", "after_decline", ScreenSet.screen("offer")))
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.screens.top("paywall").next("confirm")
        val confirmStep = built.screens.top("envelope")
        assertEquals(listOf("paywall"), closedPaywalls())
        assertEquals(emptyList(), declinedScreens())
        confirmStep.run.close(RemoteScreenCloseHow.ACTION)
        built.screens.top("offer").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        assertEquals(PaywallOutcome.Closed, outcome.await())
        assertEquals(listOf("paywall"), declinedScreens())
        assertEquals(listOf("paywall", "offer"), closedPaywalls())
    }

    @Test
    fun eachPaywallOfAFlowIsDeclinedOnce() = runTest {
        onOnboardingEnd("flow", """
            "flow":{"start":"plans","steps":{
              "plans":{"screen":"paywall","next":{"other":"yearly","close":"end"}},
              "yearly":{"screen":"offer","next":{"confirm":"confirm","close":"end"}},
              "confirm":{"screen":"envelope","next":{"close":"end"}}}}
        """.trimIndent())
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.screens.top("paywall").next("other")
        built.screens.top("offer").next("confirm")
        built.screens.top("envelope").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        assertEquals(PaywallOutcome.Closed, outcome.await())
        assertEquals(listOf("paywall", "offer"), declinedScreens())
        assertEquals(listOf("paywall", "offer"), closedPaywalls())
    }

    @Test
    fun aPaywallUnderASheetIsDeclinedWhenTheSheetEndsTheFlow() = runTest {
        onOnboardingEnd("flow", """
            "flow":{"start":"plans","steps":{
              "plans":{"screen":"paywall","next":{"confirm":"confirm","close":"end"}},
              "confirm":{"screen":"confirm","next":{"back":"plans","close":"end"}}}}
        """.trimIndent())
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.screens.top("paywall").next("confirm")
        built.screens.top("confirm").next("back")
        built.screens.stack.first { it.size == 1 }.single().next("confirm")
        built.screens.top("confirm").run.close(RemoteScreenCloseHow.SWIPE)
        assertEquals(PaywallOutcome.Closed, outcome.await())
        assertEquals(listOf("paywall"), declinedScreens())
        assertEquals(listOf("paywall"), closedPaywalls())
    }

    @Test
    fun buyingLaterInAFlowDeclinesNoPaywall() = runTest {
        onOnboardingEnd("flow", plansThenConfirm)
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.screens.top("paywall").next("confirm")
        built.screens.top("envelope").buy()
        assertEquals(PaywallOutcome.Purchased("premium"), outcome.await())
        assertEquals(emptyList(), declinedScreens())
    }

    @Test
    fun aStepThatReplacesAnotherReportsItsOwnTimes() = runTest {
        onOnboardingEnd("flow", plansThenConfirm)
        val built = build()
        val outcome = async { built.paywall.recommend("onboarding_end") }
        built.screens.top("paywall").next("confirm")
        val confirmStep = built.screens.presenting.first { it?.plan?.screen?.id == "envelope" }!!
        now = now.plusMillis(100)
        built.screens.sheetStarted(confirmStep)
        now = now.plusMillis(30)
        assertTrue(built.screens.awaitReady(confirmStep))
        now = now.plusMillis(20)
        built.screens.sheetUp(confirmStep)
        confirmStep.run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        outcome.await()
        val presented = set.recorder.named("campaign_presented").last().params
        assertEquals(CampaignValue.of(100L), presented["present_ms"])
        assertEquals(CampaignValue.of(130L), presented["ready_ms"])
        assertEquals(CampaignValue.of(150L), presented["presented_ms"])
    }

    @Test
    fun thePresentedTimesStartAtTheTapAndTheGateTimeStartsAtTheCall() = runTest {
        onOnboardingEnd("soft", ScreenSet.screen("paywall"))
        val built = build()
        val time = kotlin.time.TestTimeSource()
        val tappedAt = time.markNow()
        time += kotlin.time.Duration.parse("40ms")
        val outcome = async { built.paywall.recommend("onboarding_end", tappedAt = tappedAt) }
        val shown = built.screens.presenting.first { it != null }!!
        now = now.plusMillis(200)
        built.screens.top("paywall")
        shown.run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        outcome.await()
        val presented = set.recorder.named("campaign_presented").single().params
        assertEquals(CampaignValue.of(40L), presented["register_ms"])
        assertEquals(CampaignValue.of(40L), presented["decide_ms"])
        assertEquals(CampaignValue.of(240L), presented["presented_ms"])
        assertEquals(JsonPrimitive(200L), recorder.named("paywall_gate_resolved").single().params["ms"])
    }

    @Test
    fun aHardPaywallMadeForAPersonClosesWithThemWithoutCallingTheFeature() = runTest {
        onOnboardingEnd("hard", hardPaywall.replace("\"screen\":\"paywall\"", "\"screen\":\"composed\""))
        val built = build(fallbackGate = PaywallGate.PURCHASE)
        var called = false
        val job = built.paywall.register("onboarding_end") { called = true }
        built.screens.top("composed")
        source.person = null
        built.screens.personChanged()
        job.join()
        assertFalse(called)
        assertNull(built.screens.presenting.value)
        assertNull(built.paywall.minimal.value)
        assertEquals(emptyList(), set.recorder.named("campaign_dismissed"))
        assertEquals(emptyList(), set.recorder.named("paywall_declined"))
    }

    @Test
    fun aStepMadeForThePersonWhoLeftIsNotReplacedByTheMinimalPaywall() = runTest {
        onOnboardingEnd("flow", """
            "paywall":{"gate":"purchase","close_button":"never"},"flow":{"start":"plans","steps":{
              "plans":{"screen":"composed","next":{"open":"confirm"}},
              "confirm":{"screen":"confirm","next":{"back":"plans","close":"end"}}}}
        """.trimIndent())
        val built = build()
        var called = false
        val job = built.paywall.register("onboarding_end") { called = true }
        built.screens.top("composed").send("""{"id":2,"method":"next","args":{"name":"open"}}""")
        val confirm = built.screens.top("confirm")
        source.person = "uid:u2"
        built.screens.personChanged()
        assertEquals(listOf("confirm"), built.screens.stack.value.map { it.plan.screen.id })
        confirm.send("""{"id":2,"method":"next","args":{"name":"back"}}""")
        val minimal = async { built.paywall.minimal.first { it != null } }
        assertTrue(select { job.onJoin { true }; minimal.onAwait { false } })
        minimal.cancel()
        assertFalse(called)
        assertEquals(emptyList(), built.screens.stack.value)
    }
}

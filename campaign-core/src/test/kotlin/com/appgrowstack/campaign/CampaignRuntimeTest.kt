package com.appgrowstack.campaign

import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import com.appgrowstack.campaign.testing.FakeCampaignScreens
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class CampaignRuntimeTest {
    private val script = "A".repeat(43) + "="
    private val paywall = RemoteScreenSpec("paywall_a", "a".repeat(64), RemoteScreenKind.PAYWALL, script, facts = listOf("habit_count"))
    private val offer = RemoteScreenSpec("paywall_b", "b".repeat(64), RemoteScreenKind.PAYWALL, script, facts = listOf("paywall_declines"))
    private val card = RemoteScreenSpec("card_a", "c".repeat(64), RemoteScreenKind.CARD, script)
    private val set = ScreenSet(
        listOf(paywall, offer, card),
        listOf(
            ScreenSet.campaign("paywall-locked-feature", "locked_feature", ScreenSet.screen("paywall_a")),
            ScreenSet.campaign("offer-after-decline", "after_decline", ScreenSet.screen("paywall_b")),
            ScreenSet.campaign("card-home", "home_card", ScreenSet.screen("card_a")),
        ),
        mapOf("pricing" to """{"tiers":[{"id":"t4800","offering":"tier_4800"},{"id":"t6000","offering":"no_trial","default":true}]}"""),
    )
    private val screens = FakeCampaignScreens()
    private var tier: String? = "t4800"
    private val refreshed = mutableListOf<String?>()
    private val exposed = mutableListOf<String>()
    private val pricing = CampaignPricing({ tier }, "android_id", { "JP" }, { refreshed += it }, { exposed += it })

    private suspend fun TestScope.runtime() = CampaignRuntime(set.engine(backgroundScope), screens, pricing = pricing)

    @Test
    fun aTapShowsTheScreenWithTheProvidedFactsAndThePersonsOffering() = runTest {
        val runtime = runtime()
        runtime.facts.provide("habit_count") { CampaignValue.of(3) }
        val time = TestTimeSource()
        val tapped = time.markNow()
        time += 40.milliseconds
        assertEquals(CampaignPlacementResult.PURCHASED, runtime.register("locked_feature", source = "limit", tappedAt = tapped))
        val shown = screens.presented.single()
        assertEquals("paywall_a", shown.screen.id)
        assertEquals("limit", shown.source)
        assertEquals(mapOf("habit_count" to JsonPrimitive(3L)), shown.facts)
        assertEquals("tier_4800" to "t4800", shown.offering to shown.priceTier)
        assertEquals(listOf("t4800"), exposed)
        val presented = set.recorder.named("campaign_presented").single().params
        assertEquals(CampaignValue.of("prepared"), presented["render"])
        assertEquals(CampaignValue.of(40L), presented["register_ms"])
        assertEquals(1, set.recorder.named("campaign_action_completed").size)
        assertEquals(1, runtime.engine.history.record("paywall-locked-feature").shownCount)
    }

    @Test
    fun aPlacementRegisteredWithoutATapIsHeldBeforeItIsPresented() = runTest {
        runtime().register("locked_feature")
        assertEquals(listOf("hold:paywall_a", "present:paywall_a"), screens.steps.toList())
    }

    @Test
    fun aTappedPlacementIsPresentedWithoutWaitingToHoldIt() = runTest {
        runtime().register("locked_feature", tappedAt = TestTimeSource().markNow())
        assertEquals(listOf("present:paywall_a"), screens.steps.toList())
    }

    @Test
    fun aScreenThatNeverBecomesReadyStillGetsAResult() = runTest {
        screens.holding = { awaitCancellation() }
        assertEquals(CampaignPlacementResult.PURCHASED, runtime().register("locked_feature"))
        assertEquals(CampaignRuntime.HOLD_WAIT_MS, currentTime)
    }

    @Test
    fun aPlacementWithNoScreenIsSkippedWithoutShowingAnything() = runTest {
        val runtime = runtime()
        assertEquals(CampaignPlacementResult.SKIPPED, runtime.register("settings"))
        assertEquals(CampaignPlacementResult.SKIPPED, runtime.register("home_card"))
        screens.isPresenting = true
        assertEquals(CampaignPlacementResult.SKIPPED, runtime.register("locked_feature"))
        assertTrue(screens.presented.isEmpty())
    }

    @Test
    fun aClosedScreenIsRecordedAsDismissedTheWayItWasClosed() = runTest {
        val runtime = runtime()
        for (how in listOf(RemoteScreenCloseHow.SWIPE, RemoteScreenCloseHow.CLOSE_BUTTON, RemoteScreenCloseHow.ACTION)) {
            screens.closes = mapOf("paywall_a" to how)
            assertEquals(CampaignPlacementResult.CLOSED, runtime.register("locked_feature"))
        }
        assertEquals(
            listOf("swipe_down", "close_button", "secondary").map { CampaignValue.of(it) },
            set.recorder.named("campaign_dismissed").map { it.params["via"] },
        )
    }

    @Test
    fun aDeclinedPaywallOpensTheFollowUpWithTheNumberOfDeclines() = runTest {
        screens.closes = mapOf("paywall_a" to RemoteScreenCloseHow.SWIPE)
        screens.paywallCloses = mapOf("paywall_a" to CampaignPaywallClose("locked_feature", CampaignPaywallOutcome.Declined, 2.0))
        assertEquals(CampaignPlacementResult.PURCHASED, runtime().register("locked_feature", source = "limit"))
        val followUp = screens.presented.last()
        assertEquals("after_decline" to "limit", followUp.placement to followUp.source)
        assertEquals(mapOf("paywall_declines" to JsonPrimitive(1L)), followUp.facts)
    }

    @Test
    fun aVisibleButtonHoldsItsScreenAndChangedFactsReachIt() = runTest {
        val runtime = runtime()
        var count = 1
        runtime.facts.provide("habit_count") { CampaignValue.of(count) }
        runtime.visible("locked_feature", source = "limit")
        assertEquals(listOf("paywall_a"), screens.held.map { it.screen.id })
        assertTrue(set.recorder.named("campaign_eligible").isEmpty())
        count = 2
        runtime.facts.invalidate("habit_count")
        assertEquals(mapOf("habit_count" to JsonPrimitive(2L)), screens.held.last().facts)
        runtime.hidden("locked_feature")
        runtime.facts.invalidate("habit_count")
        runtime.visible("home_card")
        assertEquals(2, screens.held.size)
    }

    @Test
    fun cachedFactsAreReadAheadAndOnlyAgainWhenInvalidated() = runTest {
        val runtime = runtime()
        var reads = 0
        runtime.facts.provideCached("habit_count") { CampaignValue.of(++reads) }
        assertTrue(runtime.facts.values.isEmpty())
        runtime.refresh()
        runtime.register("locked_feature")
        assertEquals(mapOf("habit_count" to CampaignValue.of(1)), runtime.facts.values)
        runtime.facts.invalidate("habit_count", "unknown")
        assertEquals(mapOf("habit_count" to CampaignValue.of(2)), runtime.facts.values)
    }

    @Test
    fun refreshingReadsThePricingThenKeepsOnlyTheSetsScreens() = runTest {
        val runtime = runtime()
        runtime.refresh()
        assertEquals(listOf<String?>("JP"), refreshed)
        assertEquals(setOf(paywall.sha256, offer.sha256, card.sha256), screens.kept)
        assertEquals(setOf("paywall_a", "paywall_b", "card_a"), screens.prefetched)
        assertEquals("tier_4800", runtime.priceTier()?.offering)
        tier = null
        assertEquals("no_trial", runtime.priceTier()?.offering)
    }

    @Test
    fun aPersonWithoutATierBuysTheDefaultAndIsNotExposed() = runTest {
        tier = null
        runtime().register("locked_feature")
        assertEquals("no_trial" to "t6000", screens.presented.single().let { it.offering to it.priceTier })
        assertTrue(exposed.isEmpty())
    }

    @Test
    fun aCampaignWithItsOwnOfferingSellsThatOfferingInsteadOfThePersonsTier() = runTest {
        set.campaigns = listOf(ScreenSet.campaign("own", "after_close", "\"paywall\":{\"offering\":\"offer_after_close\"},\"screen\":\"paywall_a\""))
        runtime().register("after_close")
        val shown = screens.presented.single()
        assertEquals("offer_after_close" to null, shown.offering to shown.priceTier)
        assertTrue(exposed.isEmpty())
    }

    @Test
    fun inlineAndVisibleScreensAreResolvedThroughTheScreens() = runTest {
        runtime()
        assertEquals("card_a", screens.inlineResolver("home_card", emptyMap())?.screen?.id)
        assertNull(screens.inlineResolver("locked_feature", emptyMap()))
        assertNull(screens.visibleResolver("home_card", null, emptyMap()))
        assertEquals("paywall_a", screens.visibleResolver("locked_feature", null, emptyMap())?.screen?.id)
    }

    @Test
    fun thePriceTierFallsBackToTheDefaultWhereThePersonCannotBeAssigned() {
        val ladder = listOf(RemoteScreenPriceTier("t4800", "tier_4800"), RemoteScreenPriceTier("t6000", "no_trial", isDefault = true))
        fun offering(source: String?, storefront: String?) = RemoteScreenPricing.tier(ladder, "t4800", source, storefront)?.offering
        assertEquals("tier_4800", offering("android_id", "JP"))
        assertEquals("no_trial", offering("install_id", "JP"))
        assertEquals("no_trial", offering("android_id", "DE"))
        assertEquals("no_trial", offering("android_id", "DEU"))
        assertNull(RemoteScreenPricing.tier(emptyList(), "t4800", null, null))
    }

    @Test
    fun aPresentationCountsEveryStepFromTheTap() {
        val fallback = CampaignScreenMapping.presented(
            RemoteScreenPresented("a", RemoteScreenRender.FALLBACK, RemoteScreenHeldMiss.KEY_MISMATCH, RemoteScreenFallbackReason.NOT_READY, presentAtMs = 1350),
            sinceTapMs = 300, factsMs = 250, tappedAtMs = 1000, decidedAtMs = 1320,
        )
        assertEquals(
            CampaignScreenPresented(
                "a", CampaignScreenPresented.Render.FALLBACK, CampaignScreenPresented.Miss.KEY_MISMATCH, registerMs = 300, decideMs = 320, factsMs = 250,
                presentMs = 350, fallbackReason = CampaignScreenPresented.FallbackReason.NOT_READY,
            ),
            fallback,
        )
        val shown = CampaignScreenMapping.presented(
            RemoteScreenPresented("b", RemoteScreenRender.OPENED, RemoteScreenHeldMiss.NOT_PREPARED, null, 1400, 1410, 1900), 300, 250, 1000, 1320,
        )
        assertEquals(listOf<Long?>(400, 410, 900), listOf(shown.readyMs, shown.presentMs, shown.presentedMs))
    }

    @Test
    fun everyWayAScreenIsPresentedReachesTheCampaign() {
        fun mapped(render: RemoteScreenRender, miss: RemoteScreenHeldMiss, reason: RemoteScreenFallbackReason? = null) =
            CampaignScreenMapping.presented(RemoteScreenPresented("a", render, miss, reason), 0, null, 0, 0)
        for (render in RemoteScreenRender.entries) assertEquals(render.code, mapped(render, RemoteScreenHeldMiss.NONE).render.code)
        for (miss in RemoteScreenHeldMiss.entries) assertEquals(miss.code, mapped(RemoteScreenRender.OPENED, miss).miss.code)
        for (reason in RemoteScreenFallbackReason.entries) {
            assertEquals(reason.code, mapped(RemoteScreenRender.FALLBACK, RemoteScreenHeldMiss.NONE, reason).fallbackReason?.code)
        }
    }

    @Test
    fun factsOfThePersonWhoLeftAreNotUsedEvenWhenTheyArriveLate() = runTest {
        val facts = CampaignFacts()
        val gate = CompletableDeferred<Unit>()
        var person = 1
        facts.provideCached("streak") { val read = person; if (read == 1) gate.await(); CampaignValue.of(read) }
        val late = backgroundScope.launch { runCatching { facts.reload() } }
        runCurrent()
        person = 2
        facts.forget()
        gate.complete(Unit)
        late.join()
        facts.provideCached("broken") { error("offline") }
        assertEquals(emptyMap(), facts.values)
        assertEquals(mapOf("streak" to CampaignValue.of(2)), facts.current())
    }
}

package com.appgrowstack.campaign

import com.appgrowstack.campaign.testing.CampaignEventRecorder
import com.appgrowstack.campaign.testing.FakeCampaignClock
import com.appgrowstack.campaign.testing.FakeCampaignParams
import com.appgrowstack.campaign.testing.FakeCampaignSetFetcher
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CampaignPlacementTest {
    private val registry = CampaignManifest.registry(File(SharedCasesTest.directory, "inapp/manifests/gamification-app.json").readText())
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val script = "A".repeat(43) + "="

    private fun set(campaigns: String) = """
        {"schema_version":1,"project":"gamification-app","version":9,"published_at":1,"policy":{"max_per_session":1},"targets":{},
         "screens":{
           "paywall_current_v1":{"sha256":"$a","kind":"paywall","fallback":"skip","min_host":{"android":"0.1.0"},"facts":["habit_name"],"bytes":100,"script_sha256":"$script"},
           "paywall_dark_gold_v1":{"sha256":"$b","kind":"paywall","fallback":"paywall_current_v1","min_host":{"android":"0.1.0"},"facts":[],"bytes":100,"script_sha256":"$script","presentation":"sheet","close":"end"}
         },
         "pricing":{"tiers":[{"id":"t4800","offering":"tier_4800"},{"id":"t6000","offering":"no_trial","default":true}]},
         "offerings":{"default":{"packages":[{"id":"${'$'}rc_annual","plan":"annual","android":{"product":"premium","base_plan":"annual"}}]}},
         "entitlement":"premium",
         "legal":{"terms":"https://example.com/terms","privacy":"https://example.com/privacy"},
         "placements":{"onboarding_end":{"fallback_gate":"purchase"},"Bad-Name":{"fallback_gate":"purchase"},"locked_feature":{"fallback_gate":"none"}},
         "offers":[{"id":"annual_first_year","offering":"default","window_minutes":15,"store_offer":{"android":"first-year"}}],
         "campaigns":[],"screen_campaigns":[$campaigns]}
    """.trimIndent()

    private val lockedFeature = """
        {"id":"paywall-locked-feature","type":"screen","status":"active","placements":["locked_feature"],
         "audience":{"all":[{"segment":"paid","not":true}]},
         "screen":"paywall_dark_gold_v1",
         "layer":"paywall-locked-feature","holdout":null}
    """.trimIndent()

    private fun loaded(text: String) = assertIs<CampaignSetLoader.Result.Loaded>(CampaignSetLoader.load(text, registry))

    private val fromParam = lockedFeature.replace("\"screen\":\"paywall_dark_gold_v1\"", "\"screen\":{\"param\":\"paywall.screen\"}")

    private fun engine(
        text: String,
        person: String = "user-6",
        segments: Set<String> = emptySet(),
        recorder: CampaignEventRecorder = CampaignEventRecorder(),
        params: CampaignParams = CampaignParams.None,
    ) = CampaignEngine(
        context = CampaignContext(appVersion = "3.3.0", build = "330", channel = "play", lang = "ja", region = "JP", assignmentSource = "android_id"),
        person = { person }, placements = emptyList(), storage = InMemoryCampaignStorage(), record = recorder.record,
        fetcher = FakeCampaignSetFetcher().apply { enqueueSet(text) }, clock = FakeCampaignClock(0), segments = { segments }, params = params,
    )

    @Test
    fun aScreenCampaignReadsItsPlacementsAndScreen() {
        val read = loaded(set(lockedFeature))
        assertEquals(emptyList(), read.rejections)
        val campaign = read.set.campaigns.single()
        assertEquals(CampaignType.SCREEN, campaign.type)
        assertEquals(listOf("locked_feature"), campaign.screen!!.placements)
        assertEquals(CampaignScreenRef.Id("paywall_dark_gold_v1"), campaign.screen!!.screen)
        assertEquals(b, read.set.screens.getValue("paywall_dark_gold_v1").sha256)
        assertEquals(script, read.set.screens.getValue("paywall_dark_gold_v1").scriptSha256)
        assertEquals("sheet", read.set.screens.getValue("paywall_dark_gold_v1").presentation)
        assertEquals("full", read.set.screens.getValue("paywall_current_v1").presentation)
        assertEquals("end", read.set.screens.getValue("paywall_dark_gold_v1").close)
        assertEquals(null, read.set.screens.getValue("paywall_current_v1").close)
        assertEquals(mapOf("onboarding_end" to CampaignSetPlacement("purchase"), "locked_feature" to CampaignSetPlacement("none")), read.set.placements)
        assertEquals(CampaignLegal("https://example.com/terms", "https://example.com/privacy"), read.set.legal)
        assertEquals(listOf(CampaignTimedOffer("annual_first_year", "default", 15, storeOfferAndroid = "first-year")), read.set.offers)
        assertEquals(setOf("offerings", "entitlement"), read.set.catalog?.keys)
        assertEquals(listOf(CampaignPriceTier("t4800", "tier_4800"), CampaignPriceTier("t6000", "no_trial", default = true)), read.set.pricing)
    }

    private val hardFlow = """
        {"id":"onboarding-end-hard","type":"screen","status":"active","placements":["onboarding_end"],
         "audience":null,
         "paywall":{"gate":"purchase","close_button":"if_follow_up","offering":"default"},
         "flow":{"start":"envelope","steps":{
           "envelope":{"screen":"paywall_current_v1","next":{"open":"offer","close":"end"}},
           "offer":{"screen":"paywall_dark_gold_v1","offer":"annual_first_year","next":{"close":"end"}}}},
         "layer":"onboarding-end-hard","holdout":null}
    """.trimIndent()

    @Test
    fun aHardCampaignWithAFlowCarriesItsGateAndStepsToTheDecision() = kotlinx.coroutines.test.runTest {
        val read = loaded(set(hardFlow))
        assertEquals(emptyList(), read.rejections)
        val spec = read.set.campaigns.single().screen!!
        assertEquals(CampaignPaywall("purchase", "if_follow_up", "default"), spec.paywall)
        assertEquals("envelope", spec.flow!!.start)
        assertEquals(CampaignScreenRef.Id("paywall_current_v1"), spec.screen)
        assertEquals(mapOf("open" to "offer", "close" to "end"), spec.flow!!.steps.getValue("envelope").next)
        val engine = engine(set(hardFlow)).also { it.refresh() }
        val show = assertIs<CampaignPlacementDecision.Show>(engine.place("onboarding_end"))
        assertEquals("paywall_current_v1", show.screen.id)
        assertEquals("purchase", show.paywall?.gate)
        assertEquals(setOf("envelope", "offer"), show.flowScreens.keys)
        assertEquals(b, show.flowScreens.getValue("offer").sha256)
    }

    @Test
    fun aCampaignWithBothAScreenAndAFlowOrABadGateIsRejected() {
        val both = hardFlow.replace("\"audience\":null,", "\"audience\":null,\"screen\":\"paywall_current_v1\",")
        assertEquals(listOf(CampaignRejectReason.INVALID), loaded(set(both)).rejections.map { it.reason })
        val badGate = hardFlow.replace("\"gate\":\"purchase\"", "\"gate\":\"always\"")
        assertEquals(listOf(CampaignRejectReason.INVALID), loaded(set(badGate)).rejections.map { it.reason })
        val loop = hardFlow.replace("\"next\":{\"close\":\"end\"}", "\"next\":{\"close\":\"missing step\"}")
        assertEquals(listOf(CampaignRejectReason.INVALID), loaded(set(loop)).rejections.map { it.reason })
    }

    @Test
    fun aScreenThatIsNotInTheSetRejectsTheCampaign() {
        val read = loaded(set(lockedFeature.replace("paywall_dark_gold_v1", "paywall_missing")))
        assertEquals(listOf(CampaignRejectReason.UNKNOWN_VALUE), read.rejections.map { it.reason })
    }

    @Test
    fun aBadParamRejectsTheCampaign() {
        val read = loaded(set(fromParam.replace("paywall.screen", "Paywall Screen")))
        assertEquals(listOf(CampaignRejectReason.INVALID), read.rejections.map { it.reason })
    }

    @Test
    fun placingShowsTheScreenAndRecordsEligibleWithoutAVariant() = runTest {
        val recorder = CampaignEventRecorder()
        val engine = engine(set(lockedFeature), recorder = recorder)
        engine.refresh()
        val show = assertIs<CampaignPlacementDecision.Show>(engine.place("locked_feature"))
        assertEquals(b, show.screen.sha256)
        assertEquals("paywall_current_v1", show.screen.fallback)
        assertEquals(emptyList(), show.params)
        val eligible = recorder.events.single { it.name == "campaign_eligible" }
        assertEquals(setOf("campaign", "set_version", "trigger", "side", "propensity", "policy_version"), eligible.params.keys)
        assertEquals(CampaignValue.of("locked_feature"), eligible.params["trigger"])
        assertEquals(CampaignValue.of(9), eligible.params["policy_version"])
    }

    @Test
    fun aPeekDecidesTheSameScreenWithoutRecordingOrCounting() = runTest {
        val recorder = CampaignEventRecorder()
        val engine = engine(set(lockedFeature), recorder = recorder)
        engine.refresh()
        val before = recorder.events.map { it.name }
        val peeked = assertIs<CampaignPlacementDecision.Show>(engine.peek("locked_feature"))
        assertEquals(peeked, engine.peek("locked_feature"))
        assertEquals(before, recorder.events.map { it.name })
        assertEquals(peeked, engine.place("locked_feature"))
        assertEquals(1, recorder.events.count { it.name == "campaign_eligible" })
    }

    @Test
    fun aPeekAtAHoldoutCountsNothing() = runTest {
        val all = lockedFeature.replace("\"holdout\":null", "\"holdout\":[0,500]")
        val heldOut = CampaignPlacementDecision.Skip(CampaignPlacementDecision.HELD_OUT, "paywall-locked-feature")
        val person = (0 until 40).map { "user-$it" }.first { person ->
            engine(set(all), person = person).let { it.refresh(); it.peek("locked_feature") == heldOut }
        }
        val recorder = CampaignEventRecorder()
        val engine = engine(set(all), person = person, recorder = recorder)
        engine.refresh()
        val before = recorder.events.map { it.name }
        assertEquals(heldOut, engine.peek("locked_feature"))
        assertEquals(before, recorder.events.map { it.name })
        assertEquals(heldOut, engine.place("locked_feature"))
        assertEquals(1, recorder.events.count { it.name == "campaign_eligible" })
    }

    @Test
    fun aScreenFromAParamIsReadFromConfigAndExposedWhenShown() = runTest {
        val params = FakeCampaignParams(mapOf("paywall.screen" to CampaignValue.of("paywall_current_v1")))
        val engine = engine(set(fromParam), params = params)
        engine.refresh()
        val show = assertIs<CampaignPlacementDecision.Show>(engine.place("locked_feature"))
        assertEquals(a, show.screen.sha256)
        assertEquals(listOf("paywall.screen"), show.params)
        assertTrue(params.exposed.isEmpty())
        engine.screenShown(show.campaign, "locked_feature", popup = true, exposed = show.params)
        assertEquals(listOf("paywall.screen"), params.exposed)
    }

    @Test
    fun sdkPlacementsKeepTheVisitAndGapLimitsButNotCountTheDeclinedPaywall() = runTest {
        val afterDecline = lockedFeature.replace("\"placements\":[\"locked_feature\"]", "\"placements\":[\"after_decline\"]")
        val engine = engine(set(afterDecline))
        engine.refresh()
        engine.screenShown("paywall-own", "locked_feature", popup = true)
        val show = assertIs<CampaignPlacementDecision.Show>(engine.place("after_decline"))
        engine.screenShown(show.campaign, "after_decline", popup = true)
        assertEquals(CampaignPlacementDecision.Skip(CampaignPlacementDecision.NO_CAMPAIGN), engine.place("after_decline"))
    }

    @Test
    fun aParamNamingNoScreenSkips() = runTest {
        for (params in listOf(FakeCampaignParams(), FakeCampaignParams(mapOf("paywall.screen" to CampaignValue.of("paywall_missing"))))) {
            val recorder = CampaignEventRecorder()
            val engine = engine(set(fromParam), params = params, recorder = recorder)
            engine.refresh()
            assertEquals(CampaignPlacementDecision.Skip(CampaignPlacementDecision.NO_CAMPAIGN), engine.place("locked_feature"))
            assertTrue(recorder.events.none { it.name == "campaign_eligible" })
        }
    }

    @Test
    fun aPreviewSkipsTheAudienceAndTheHoldout() = runTest {
        val recorder = CampaignEventRecorder()
        val all = lockedFeature.replace("\"holdout\":null", "\"holdout\":[0,500]")
        val engine = engine(set(all), segments = setOf("paid"), recorder = recorder)
        engine.refresh()
        assertIs<CampaignPlacementDecision.Skip>(engine.place("locked_feature"))
        engine.preview = CampaignPreview.parse("paywall-locked-feature")
        val before = recorder.events.count { it.name == "campaign_eligible" }
        val show = assertIs<CampaignPlacementDecision.Show>(engine.place("locked_feature"))
        assertEquals(b, show.screen.sha256)
        assertEquals(before, recorder.events.count { it.name == "campaign_eligible" })
        assertIs<CampaignPlacementDecision.Skip>(engine.place("trial_end"))
    }

    @Test
    fun aPreviewCanSwapTheScreenButOnlyForAScreenInTheSet() = runTest {
        val engine = engine(set(lockedFeature))
        engine.refresh()
        engine.preview = CampaignPreview.parse("paywall-locked-feature=paywall_current_v1")
        assertEquals(a, assertIs<CampaignPlacementDecision.Show>(engine.place("locked_feature")).screen.sha256)
        engine.preview = CampaignPreview.parse("paywall-locked-feature=missing_v1")
        assertEquals(b, assertIs<CampaignPlacementDecision.Show>(engine.place("locked_feature")).screen.sha256)
    }

    @Test
    fun aPreviewIsReadFromAShortList() {
        assertEquals(
            listOf(CampaignPreview.Entry("a"), CampaignPreview.Entry("b", "s_1"), CampaignPreview.Entry("c")),
            CampaignPreview.parse("a,b=s_1, c ").entries,
        )
        assertTrue(CampaignPreview.parse("bad id,=x,a=b=c").isEmpty)
        assertTrue(CampaignPreview.parse(null).isEmpty)
    }

    @Test
    fun aSegmentOrAnotherPlacementSkips() = runTest {
        val paid = engine(set(lockedFeature), segments = setOf("paid"))
        paid.refresh()
        assertEquals(CampaignPlacementDecision.Skip(CampaignPlacementDecision.NO_CAMPAIGN), paid.place("locked_feature"))
        val other = engine(set(lockedFeature))
        other.refresh()
        assertEquals(CampaignPlacementDecision.Skip(CampaignPlacementDecision.NO_CAMPAIGN), other.place("trial_end"))
    }

    @Test
    fun theHeldOutSideSkipsWithTheCampaign() = runTest {
        val all = lockedFeature.replace("\"holdout\":null", "\"holdout\":[0,500]")
        val decisions = (0 until 40).map { i ->
            val e = engine(set(all), person = "user-$i")
            e.refresh()
            e.place("locked_feature")
        }
        assertTrue(decisions.any { it == CampaignPlacementDecision.Skip(CampaignPlacementDecision.HELD_OUT, "paywall-locked-feature") })
        assertTrue(decisions.any { it is CampaignPlacementDecision.Show })
    }

    @Test
    fun eventsDoNotTriggerScreenCampaigns() = runTest {
        val recorder = CampaignEventRecorder()
        val e = engine(set(lockedFeature), recorder = recorder)
        e.refresh()
        e.receive(ObservedEvent("paywall_closed"))
        assertTrue(recorder.events.none { it.name == "campaign_eligible" })
    }

    @Test
    fun aScreenCampaignInCampaignsIsRejected() {
        val text = set("").replace("\"campaigns\":[]", "\"campaigns\":[$lockedFeature]")
        assertEquals(listOf(CampaignRejectReason.INVALID), loaded(text).rejections.map { it.reason })
    }

    @Test
    fun aSetThatFailsTheSignatureIsNotUsed() = runTest {
        val recorder = CampaignEventRecorder()
        val e = CampaignEngine(
            context = CampaignContext(appVersion = "3.3.0", build = "330", channel = "play", lang = "ja", region = "JP"),
            person = { "user-6" }, placements = emptyList(), storage = InMemoryCampaignStorage(), record = recorder.record,
            fetcher = FakeCampaignSetFetcher().apply { enqueueSet(set(lockedFeature)) }, clock = FakeCampaignClock(0), verify = { false },
        )
        e.refresh()
        assertEquals(null, e.set)
        val rejected = recorder.events.single { it.name == "campaign_rejected" }
        assertEquals(CampaignValue.of("bad_signature"), rejected.params["reason"])
        assertEquals(CampaignValue.of(9), rejected.params["set_version"])
    }
}

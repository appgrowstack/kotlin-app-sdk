package com.appgrowstack.campaign

import com.appgrowstack.campaign.testing.CampaignEventRecorder
import com.appgrowstack.campaign.testing.FakeCampaignClock
import com.appgrowstack.campaign.testing.FakeCampaignSetFetcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

    private fun set(campaigns: String, allocations: String = "{}") = """
        {"schema_version":1,"project":"gamification-app","version":9,"published_at":1,"policy":{"max_per_session":1},"targets":{},
         "screens":{
           "paywall_current_v1":{"sha256":"$a","kind":"paywall","fallback":"app","min_host":{"android":"0.1.0"},"facts":["habit_name"],"bytes":100,"script_sha256":"$script"},
           "paywall_dark_gold_v1":{"sha256":"$b","kind":"paywall","fallback":"paywall_current_v1","min_host":{"android":"0.1.0"},"facts":[],"bytes":100,"script_sha256":"$script"}
         },
         "pricing":{"tiers":[{"id":"t4800","offering":"tier_4800"},{"id":"t6000","offering":"no_trial","default":true}]},
         "allocations":$allocations,
         "campaigns":[],"screen_campaigns":[$campaigns]}
    """.trimIndent()

    private val lockedFeature = """
        {"id":"paywall-locked-feature","type":"screen","status":"active","placements":["locked_feature"],
         "audience":{"all":[{"segment":"paid","not":true}]},
         "variants":[{"id":"current","screen":"paywall_current_v1","weight":50},{"id":"dark_gold","screen":"paywall_dark_gold_v1","weight":50}],
         "holdout":0}
    """.trimIndent()

    private fun loaded(text: String) = assertIs<CampaignSetLoader.Result.Loaded>(CampaignSetLoader.load(text, registry))

    private fun engine(text: String, person: String = "user-6", segments: Set<String> = emptySet(), recorder: CampaignEventRecorder = CampaignEventRecorder()) = CampaignEngine(
        context = CampaignContext(appVersion = "3.3.0", build = "330", channel = "play", lang = "ja", region = "JP", assignmentSource = "android_id"),
        person = { person }, placements = emptyList(), storage = InMemoryCampaignStorage(), record = recorder.record,
        fetcher = FakeCampaignSetFetcher().apply { enqueueSet(text) }, clock = FakeCampaignClock(0), segments = { segments },
    )

    @Test
    fun aScreenCampaignReadsItsPlacementsAndVariants() {
        val read = loaded(set(lockedFeature))
        assertEquals(emptyList(), read.rejections)
        val campaign = read.set.campaigns.single()
        assertEquals(CampaignType.SCREEN, campaign.type)
        assertEquals(listOf("locked_feature"), campaign.screen!!.placements)
        assertEquals(listOf(50, 50), read.set.allocations.getValue("paywall-locked-feature").weights)
        assertEquals(b, read.set.screens.getValue("paywall_dark_gold_v1").sha256)
        assertEquals(script, read.set.screens.getValue("paywall_dark_gold_v1").scriptSha256)
        assertEquals(listOf(CampaignPriceTier("t4800", "tier_4800"), CampaignPriceTier("t6000", "no_trial", default = true)), read.set.pricing)
    }

    @Test
    fun aVariantNamingAMissingScreenRejectsTheCampaign() {
        val read = loaded(set(lockedFeature.replace("paywall_dark_gold_v1", "paywall_missing")))
        assertEquals(listOf(CampaignRejectReason.UNKNOWN_VALUE), read.rejections.map { it.reason })
    }

    @Test
    fun theSetAllocationReplacesTheWeights() {
        val read = loaded(set(lockedFeature, """{"paywall-locked-feature":{"weights":[0,100],"policy_version":3}}"""))
        assertEquals(listOf(0, 100), read.set.allocations.getValue("paywall-locked-feature").weights)
    }

    @Test
    fun placingShowsAVariantAndRecordsEligible() = runTest {
        val recorder = CampaignEventRecorder()
        val engine = engine(set(lockedFeature, """{"paywall-locked-feature":{"weights":[0,100],"policy_version":3}}"""), recorder = recorder)
        engine.refresh()
        val show = assertIs<CampaignPlacementDecision.Show>(engine.place("locked_feature"))
        assertEquals("dark_gold", show.variant)
        assertEquals(b, show.screen.sha256)
        assertEquals("paywall_current_v1", show.screen.fallback)
        val eligible = recorder.events.single { it.name == "campaign_eligible" }
        assertEquals(CampaignValue.of("android_id"), eligible.params["assignment_source"])
        assertEquals(CampaignValue.of("locked_feature"), eligible.params["trigger"])
        assertEquals(CampaignValue.of(3), eligible.params["policy_version"])
    }

    @Test
    fun aCampaignWithOneVariantIsShownWithoutAnExperiment() = runTest {
        val one = lockedFeature.replace(""",{"id":"dark_gold","screen":"paywall_dark_gold_v1","weight":50}""", "")
        val read = loaded(set(one))
        assertEquals(emptyList(), read.rejections)
        val engine = engine(set(one))
        engine.refresh()
        val show = assertIs<CampaignPlacementDecision.Show>(engine.place("locked_feature"))
        assertEquals("current", show.variant)
        assertEquals(a, show.screen.sha256)
    }

    @Test
    fun aScreenCampaignFromTheCoreSetIsPlaced() = runTest {
        val shared = kotlinx.serialization.json.Json.parseToJsonElement(File(SharedCasesTest.directory, "inapp/screen-single-variant.json").readText()).jsonObject
        val text = shared.getValue("set").toString()
        val read = loaded(text)
        assertTrue(read.set.campaigns.any { it.id == "paywall-locked-feature" })
        assertTrue(read.rejections.none { it.campaign == "paywall-locked-feature" })
        val engine = engine(text, person = shared.getValue("person").jsonPrimitive.content)
        engine.refresh()
        val show = assertIs<CampaignPlacementDecision.Show>(engine.place("locked_feature"))
        assertEquals("paywall-locked-feature", show.campaign)
        assertEquals("plan_cards", show.variant)
        assertEquals(a, show.screen.sha256)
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
        val all = lockedFeature.replace("\"holdout\":0", "\"holdout\":0.5")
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

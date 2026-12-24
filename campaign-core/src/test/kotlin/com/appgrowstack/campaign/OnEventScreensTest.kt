package com.appgrowstack.campaign

import kotlinx.coroutines.async
import kotlinx.coroutines.Deferred
import com.appgrowstack.campaign.testing.FakeRemoteScreenBundleFetcher
import com.appgrowstack.campaign.testing.FakeRemoteScreenPurchasing
import com.appgrowstack.campaign.testing.FakeRemoteScreenSurface
import com.appgrowstack.campaign.testing.FakeRemoteScreenSurface.Behavior
import com.appgrowstack.campaign.testing.RecordingRemoteScreenSink
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OnEventScreensTest {
    private val page = "<html>banner</html>".toByteArray()
    private val sha = RemoteScreenBundles.sha256(page)
    private val script = "A".repeat(43) + "="
    private val overlay = RemoteScreenSpec("welcome_back_banner_v1", sha, RemoteScreenKind.BANNER, script, presentation = RemoteScreenPresentation.OVERLAY, dismissAfterSeconds = 4)
    private val inline = overlay.copy(id = "home_banner_v1", presentation = RemoteScreenPresentation.FULL)
    private val missing = RemoteScreenSpec("streak_modal_v1", "c".repeat(64), RemoteScreenKind.MODAL, script)
    private val recorder = RecordingRemoteScreenSink()
    private val set = ScreenSet(listOf(overlay, inline, missing), emptyList(), version = 9)

    private class Built(val screens: RemoteScreenHost, val runtime: CampaignRuntime)

    private suspend fun TestScope.build(): Built {
        val bundles = RemoteScreenBundles(Files.createTempDirectory("on-event").toFile())
        bundles.prefetch(listOf(sha), FakeRemoteScreenBundleFetcher(mapOf(sha to page)))
        val screens = RemoteScreenHost(
            bundles = bundles, purchases = FakeRemoteScreenPurchasing().purchases, record = recorder.record, lang = { "ja" },
            callbacks = UnconfinedTestDispatcher(testScheduler), scope = backgroundScope,
        ).apply { surfaces = { FakeRemoteScreenSurface(Behavior.Ready()) } }
        return Built(screens, CampaignRuntime(set.engine(backgroundScope), screens))
    }

    private fun Built.choice(screen: RemoteScreenSpec) =
        CampaignScreenChoice("welcome-back-banner", runtime.engine.set!!.screens.getValue(screen.id), 9, CampaignSetLoader.ON_EVENT)

    @Test
    fun aCampaignOnAnEventShowsAnOverlayBanner() = runTest {
        val built = build()
        val result = async { built.runtime.present(built.choice(overlay)) }
        val presentation = built.screens.presenting.first { it != null }!!
        assertTrue(presentation.plan.screen.isOverlay)
        assertEquals(4, presentation.plan.screen.dismissAfterSeconds)
        assertEquals("on_event", presentation.plan.request.placement)
        built.screens.finish(presentation, RemoteScreenResult.SKIPPED)
        assertEquals(CampaignPlacementResult.SKIPPED, result.await())
    }

    @Test
    fun anInlineBannerIsNotShownOnEvent() = runTest {
        val built = build()
        assertEquals(CampaignPlacementResult.SKIPPED, built.runtime.present(built.choice(inline)))
    }

    @Test
    fun aMissingBundleOnEventRecordsTheFailureAndShowsNothing() = runTest {
        val built = build()
        assertEquals(CampaignPlacementResult.SKIPPED, built.runtime.present(built.choice(missing)))
        assertEquals(JsonPrimitive("bundle_missing"), recorder.named("screen_failed").single().params["reason"])
    }

    private suspend fun TestScope.shownOverlay(built: Built): Pair<RemoteScreenShowing, Deferred<CampaignPlacementResult>> {
        val result = async { built.runtime.present(built.choice(overlay)) }
        val presentation = built.screens.presenting.first { it != null }!!
        assertTrue(built.screens.awaitReady(presentation))
        built.screens.sheetUp(presentation)
        return presentation to result
    }

    @Test
    fun anOverlayClosedByItsTimerIsNotADismissal() = runTest {
        val (presentation, result) = shownOverlay(build())
        presentation.run.expire()
        assertEquals(CampaignPlacementResult.SKIPPED, result.await())
        assertTrue(set.recorder.named("campaign_dismissed").isEmpty())
        assertTrue(recorder.named("screen_closed").isEmpty())
    }

    @Test
    fun anOverlayThePersonClosesIsADismissal() = runTest {
        val (presentation, result) = shownOverlay(build())
        presentation.run.close(RemoteScreenCloseHow.SWIPE)
        assertEquals(CampaignPlacementResult.CLOSED, result.await())
        val dismissed = set.recorder.named("campaign_dismissed").single().params
        assertEquals(CampaignValue.of("welcome-back-banner"), dismissed["campaign"])
        assertEquals(CampaignValue.of("swipe_down"), dismissed["via"])
    }
}

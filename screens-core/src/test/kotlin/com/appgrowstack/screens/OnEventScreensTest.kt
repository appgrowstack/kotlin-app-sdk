package com.appgrowstack.screens

import com.appgrowstack.screens.testing.FakeScreenBundleSource
import com.appgrowstack.screens.testing.FakeScreenDecider
import com.appgrowstack.screens.testing.FakeScreenPurchasing
import com.appgrowstack.screens.testing.FakeScreenSurface
import com.appgrowstack.screens.testing.FakeScreenSurface.Behavior
import com.appgrowstack.screens.testing.ScreenEventRecorder
import kotlinx.coroutines.CompletableDeferred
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
    private val sha = ScreenBundleStore.sha256(page)
    private val script = "A".repeat(43) + "="
    private val overlay = ScreenBundleRef("welcome_back_banner_v1", sha, ScreenKind.BANNER, script, presentation = ScreenPresentationStyle.OVERLAY, dismissAfterSeconds = 4)
    private val inline = overlay.copy(id = "home_banner_v1", presentation = ScreenPresentationStyle.FULL)
    private val missing = ScreenBundleRef("streak_modal_v1", "c".repeat(64), ScreenKind.MODAL, script)
    private val recorder = ScreenEventRecorder()
    private val decider = FakeScreenDecider()

    private suspend fun TestScope.screens(decision: ScreenDecision.Show): RemoteScreens {
        val bundles = ScreenBundleStore(Files.createTempDirectory("on-event").toFile())
        bundles.prefetch(listOf(sha), FakeScreenBundleSource(mapOf(sha to page)))
        return RemoteScreens(
            decider = decider.apply { decisions = mapOf(RemoteScreens.ON_EVENT to decision) }, placements = emptyList(), bundles = bundles,
            purchases = FakeScreenPurchasing().purchases, record = recorder.record, lang = { "ja" },
            callbacks = UnconfinedTestDispatcher(testScheduler), scope = backgroundScope,
        ).apply { surfaces = { FakeScreenSurface(Behavior.Ready()) } }
    }

    private fun show(screen: ScreenBundleRef) = ScreenDecision.Show("welcome-back-banner", screen, mapOf(screen.id to screen), 9)

    @Test
    fun onEventIsRegisteredByTheSdkAndShowsAnOverlayBanner() = runTest {
        val screens = screens(show(overlay))
        assertEquals(RemoteScreens.ON_EVENT_PLACEMENT, screens.placements[RemoteScreens.ON_EVENT])
        screens.registerAfter(RemoteScreens.ON_EVENT, mapOf("habit" to JsonPrimitive("walk")))
        val presentation = screens.presenting.first { it != null }!!
        assertTrue(presentation.plan.screen.isOverlay)
        assertEquals(4, presentation.plan.screen.dismissAfterSeconds)
    }

    @Test
    fun anInlineBannerIsNotShownOnEvent() = runTest {
        val screens = screens(show(inline))
        val result = CompletableDeferred<ScreenResult>()
        screens.registerAfter(RemoteScreens.ON_EVENT, emptyMap()) { result.complete(it) }
        assertEquals(ScreenResult.SKIPPED, result.await())
    }

    @Test
    fun aMissingBundleOnEventRecordsTheFailureAndShowsNothing() = runTest {
        val screens = screens(show(missing))
        val result = CompletableDeferred<ScreenResult>()
        screens.registerAfter(RemoteScreens.ON_EVENT, emptyMap()) { result.complete(it) }
        assertEquals(ScreenResult.SKIPPED, result.await())
        val failed = recorder.named("screen_failed").single().params
        assertEquals(JsonPrimitive("bundle_missing"), failed["reason"])
    }

    private suspend fun TestScope.shownOverlay(result: CompletableDeferred<ScreenResult>): ScreenPresentation {
        val screens = screens(show(overlay))
        screens.registerAfter(RemoteScreens.ON_EVENT, emptyMap()) { result.complete(it) }
        val presentation = screens.presenting.first { it != null }!!
        assertTrue(screens.awaitReady(presentation))
        screens.sheetUp(presentation)
        return presentation
    }

    @Test
    fun anOverlayClosedByItsTimerIsNotADismissal() = runTest {
        val result = CompletableDeferred<ScreenResult>()
        val presentation = shownOverlay(result)
        presentation.run.expire()
        assertEquals(ScreenResult.SKIPPED, result.await())
        assertTrue(decider.closed.isEmpty())
        assertTrue(recorder.named("screen_closed").isEmpty())
    }

    @Test
    fun anOverlayThePersonClosesIsADismissal() = runTest {
        val result = CompletableDeferred<ScreenResult>()
        val presentation = shownOverlay(result)
        presentation.run.close(ScreenCloseHow.SWIPE)
        assertEquals(ScreenResult.CLOSED, result.await())
        assertEquals(listOf("welcome-back-banner" to ScreenCloseHow.SWIPE), decider.closed.toList())
    }
}

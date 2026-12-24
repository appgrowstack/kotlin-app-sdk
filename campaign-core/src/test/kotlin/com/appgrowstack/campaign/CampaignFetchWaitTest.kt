package com.appgrowstack.campaign

import com.appgrowstack.campaign.testing.CampaignEventRecorder
import com.appgrowstack.campaign.testing.FakeCampaignClock
import com.appgrowstack.rules.SigningKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CampaignFetchWaitTest {
    private class HeldFetcher : CampaignSetFetching {
        override val signingKeys: List<SigningKey> = emptyList()
        var answer = CompletableDeferred<CampaignFetchResult>()
        override suspend fun fetch(etag: String?): CampaignFetchResult = answer.await()
    }

    private val screen = RemoteScreenSpec("paywall", "a".repeat(64), RemoteScreenKind.PAYWALL, "A".repeat(43) + "=", "skip", "0.1.0")

    private fun set(id: String) = ScreenSet(listOf(screen), listOf(ScreenSet.campaign(id, "locked", ScreenSet.screen("paywall")))).json

    private val onHabit = ScreenSet(
        listOf(screen.copy(kind = RemoteScreenKind.MODAL)),
        listOf("""{"id":"habit","type":"screen","status":"active","priority":1,"starts_at":null,"ends_at":null,"app_version":{"android":{"min":"0.0","exclude":[]}},"limits":{"max_shown":4,"min_hours_between":0,"after_dismiss_days":0,"after_action_days":null},"placements":["on_event"],"triggers":[{"id":"done","event":"habit_achieved","where":null,"wait_seconds":0}],"screen":"paywall","layer":"habit","holdout":null}"""),
    ).json

    private val fetcher = HeldFetcher()
    private val clock = FakeCampaignClock(1_800_000_000_000)
    private val recorder = CampaignEventRecorder()

    private fun TestScope.engine() = CampaignEngine(
        context = CampaignContext(appVersion = "3.3.0", build = "330", channel = "play", lang = "ja", region = "JP"),
        person = { "user-6" }, placements = emptyList(), storage = InMemoryCampaignStorage(), record = recorder.record, fetcher = fetcher,
        clock = clock, scope = backgroundScope,
    )

    private fun shown(decision: CampaignScreenDecision) = (decision as? CampaignScreenDecision.Show)?.choice?.campaign

    @Test
    fun theSetOnHandDecidesWhileANewOneIsFetched() = runTest {
        val engine = engine()
        fetcher.answer.complete(CampaignFetchResult.Fetched(set("old"), null))
        engine.refresh()
        fetcher.answer = CompletableDeferred()
        val refreshing = launch { engine.refresh() }
        runCurrent()
        assertEquals("old", shown(engine.decideScreen("locked")))
        assertEquals(0, currentTime)
        fetcher.answer.complete(CampaignFetchResult.Fetched(set("new"), null))
        refreshing.join()
        assertEquals("new", shown(engine.decideScreen("locked")))
    }

    @Test
    fun theFirstLaunchWaitsForTheSetForOneSecondAtMost() = runTest {
        val engine = engine()
        val refreshing = launch { engine.refresh() }
        runCurrent()
        val decision = async { engine.decideScreen("locked") }
        runCurrent()
        fetcher.answer.complete(CampaignFetchResult.Fetched(set("first"), null))
        assertEquals("first", shown(decision.await()))
        refreshing.join()

        fetcher.answer = CompletableDeferred()
        val slow = engine()
        val waiting = launch { slow.refresh() }
        runCurrent()
        val before = currentTime
        assertEquals(CampaignScreenDecision.None, slow.decideScreen("locked"))
        assertEquals(1000, currentTime - before)
        waiting.cancel()
    }

    @Test
    fun anEventHeardBeforeTheFirstSetIsDecidedWhenTheSetArrives() = runTest {
        val engine = engine()
        val opened = mutableListOf<String>()
        engine.presentScreen = { opened += it.campaign }
        val refreshing = launch { engine.refresh() }
        runCurrent()
        engine.receive(ObservedEvent("habit_achieved"))
        assertTrue(opened.isEmpty())
        fetcher.answer.complete(CampaignFetchResult.Fetched(onHabit, null))
        refreshing.join()
        runCurrent()
        assertEquals(listOf("habit"), opened)
    }

    @Test
    fun anEventHeardBeforeAFailedFirstFetchIsForgotten() = runTest {
        val engine = engine()
        val opened = mutableListOf<String>()
        engine.presentScreen = { opened += it.campaign }
        val refreshing = launch { engine.refresh() }
        runCurrent()
        engine.receive(ObservedEvent("habit_achieved"))
        fetcher.answer.completeExceptionally(IllegalStateException("offline"))
        refreshing.join()
        fetcher.answer = CompletableDeferred(CampaignFetchResult.Fetched(onHabit, null))
        engine.refresh()
        runCurrent()
        assertTrue(opened.isEmpty())
    }
}

package com.appgrowstack.campaign

import kotlin.test.assertFalse
import kotlinx.coroutines.launch
import com.appgrowstack.campaign.testing.FakeAiSurfaceSource
import com.appgrowstack.campaign.testing.FakeRemoteScreenBundleFetcher
import com.appgrowstack.campaign.testing.FakeRemoteScreenPurchasing
import com.appgrowstack.campaign.testing.FakeRemoteScreenSurface
import com.appgrowstack.campaign.testing.RecordingRemoteScreenSink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AiSurfaceScreensTest {
    private val page = "<html>week</html>".toByteArray()
    private val sha = RemoteScreenBundles.sha256(page)
    private val spec = RemoteScreenSpec(
        "week", sha, RemoteScreenKind.SHEET, "A".repeat(43) + "=", facts = listOf("streak"), surface = AiSurfaceSpec("home_week", listOf("streak")),
    )
    private val source = FakeAiSurfaceSource()
    private val made = mutableListOf<FakeRemoteScreenSurface>()
    private val recorder = RecordingRemoteScreenSink()
    private val origin = RemoteScreenOrigin(true, RemoteScreenPage.ORIGIN)

    private fun request(streak: Int = 3, screen: RemoteScreenSpec = spec) =
        RemoteScreenRequest(screen, mapOf(screen.id to screen), "home", campaign = "c1", facts = mapOf("streak" to JsonPrimitive(streak)))

    private var lang = "ja"

    private suspend fun TestScope.host(composes: Boolean = true, onApply: suspend (RemoteScreenApply) -> RemoteScreenApplyResult = { RemoteScreenApplyResult.DONE }): RemoteScreenHost {
        val bundles = RemoteScreenBundles(Files.createTempDirectory("ai").toFile())
        bundles.prefetch(listOf(sha), FakeRemoteScreenBundleFetcher(mapOf(sha to page)))
        return RemoteScreenHost(
            bundles, FakeRemoteScreenPurchasing(products = mapOf(null to emptyList())).purchases, recorder.record, { lang },
            callbacks = UnconfinedTestDispatcher(testScheduler), scope = backgroundScope,
            aiSurfaces = if (composes) AiSurfaces(source, scope = backgroundScope) else null,
            applies = mapOf("set_week_times" to RemoteScreenAppAction(mapOf("times" to RemoteScreenActionArg(RemoteScreenActionArg.Kind.INT, required = true)))),
            onApply = onApply,
        ).apply { surfaces = { FakeRemoteScreenSurface(FakeRemoteScreenSurface.Behavior.Ready()).also { made += it } } }
    }

    private suspend fun TestScope.show(host: RemoteScreenHost, request: RemoteScreenRequest = request()): RemoteScreenShowing {
        backgroundScope.let { scope -> RequestBook(mapOf("home" to request)).present(scope, host, "home", request.facts) }
        val showing = host.presenting.first { it != null }!!
        host.sheetStarted(showing)
        assertTrue(host.awaitReady(showing))
        host.sheetUp(showing)
        return showing
    }

    private fun TestScope.close(showing: RemoteScreenShowing) {
        showing.run.close(RemoteScreenCloseHow.SWIPE)
        runCurrent()
    }

    private fun state(json: JsonObject?) = json?.get("state")

    private fun FakeRemoteScreenSurface.surfacePushes() = pushes.filter { it["push"] == JsonPrimitive("surface") }

    @Test
    fun whatArrivesGoesToThePageInPieces() = runTest {
        val gate = CompletableDeferred<Unit>()
        source.answer = {
            emit((FakeAiSurfaceSource.STARTED + FakeAiSurfaceSource.FIRST).toByteArray())
            gate.await()
            emit((FakeAiSurfaceSource.NEXT + FakeAiSurfaceSource.FINISHED).toByteArray())
        }
        val showing = show(host())
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        val first = made.single().context!!.getValue("surface").jsonObject
        val pushes = made.single().surfacePushes()
        assertEquals(JsonPrimitive("live"), state(first))
        assertEquals(JsonPrimitive("done"), state(pushes.last()))
        val operations = first.getValue("operations").jsonArray + pushes.flatMap { it.getValue("operations").jsonArray }
        assertEquals(showing.run.session.surface!!.operations, operations)
        assertEquals(2, operations.size)
    }

    @Test
    fun aPreparedSurfaceIsThereBeforeThePageRuns() = runTest {
        val host = host()
        assertTrue(host.prepareSurface(request()))
        show(host)
        runCurrent()
        val surface = made.single().context!!.getValue("surface").jsonObject
        assertEquals(JsonPrimitive("done"), state(surface))
        assertEquals(2, surface.getValue("operations").jsonArray.size)
        assertEquals(emptyList(), made.single().surfacePushes())
        assertEquals(1, source.asked.size)
    }

    @Test
    fun closingStopsReadingAndTheNextOneAsksAgain() = runTest {
        source.answer = { emit((FakeAiSurfaceSource.STARTED + FakeAiSurfaceSource.FIRST).toByteArray()); awaitCancellation() }
        val host = host()
        val showing = show(host)
        runCurrent()
        assertEquals(1, source.openCount)
        close(showing)
        assertEquals(0, source.openCount)
        assertTrue(made.single().destroyed)
        source.answer = { emit(FakeAiSurfaceSource.DONE.toByteArray()) }
        val again = show(host)
        runCurrent()
        assertNotSame(showing.run, again.run)
        assertEquals(AiSurfaceState.DONE, again.run.session.surface!!.state)
    }

    @Test
    fun anUnfinishedPageThatIsOpenedAgainShowsItsOwnContent() = runTest {
        source.answer = { awaitCancellation() }
        val showing = show(host())
        runCurrent()
        val run = showing.run
        run.leave()
        run.reset()
        runCurrent()
        assertEquals(listOf("reset", "surface"), made.single().pushes.map { it.getValue("push").jsonPrimitive.content })
        assertEquals(JsonPrimitive("failed"), state(made.single().surfacePushes().single()))
        assertEquals(1, source.asked.size)
    }

    @Test
    fun aFinishedPageIsShownAgainWithoutLoading() = runTest {
        val host = host()
        val showing = show(host)
        runCurrent()
        close(showing)
        assertSame(showing.run, show(host).run)
        assertEquals(1, source.asked.size)
    }

    @Test
    fun aHeldPageIsReplacedWhenTheSentValuesChange() = runTest {
        val host = host()
        val held = assertNotNull(host.heldRun(request(3)))
        runCurrent()
        assertSame(held, host.heldRun(request(3)))
        assertNotSame(held, host.heldRun(request(4)))
        runCurrent()
        assertTrue(made.first().destroyed)
        assertEquals(1, host.heldKeys.size)
        assertEquals(2, source.asked.size)
    }

    @Test
    fun aHeldPageIsNotShownToAnotherPerson() = runTest {
        val host = host()
        val held = assertNotNull(host.heldRun(request()))
        runCurrent()
        source.person = "uid:u2"
        assertNotSame(held, show(host).run)
        runCurrent()
        assertTrue(made.first().destroyed)
        assertEquals(2, source.asked.size)
    }

    @Test
    fun aHeldPageStaysWhenOnlyTheTokenChanges() = runTest {
        val host = host()
        val held = assertNotNull(host.heldRun(request()))
        runCurrent()
        source.token = { "second-token" }
        assertSame(held, host.heldRun(request()))
        assertSame(held, show(host).run)
        runCurrent()
        assertEquals(1, source.asked.size)
        assertEquals(1, made.size)
    }

    @Test
    fun aFailedPageStaysForATapAndIsMadeAgainWhenPrepared() = runTest {
        source.token = { null }
        val host = host()
        val held = assertNotNull(host.heldRun(request()))
        runCurrent()
        assertEquals(AiSurfaceState.FAILED, held.session.surface!!.state)
        val showing = show(host)
        assertSame(held, showing.run)
        close(showing)
        source.token = { "user" }
        val next = assertNotNull(host.heldRun(request()))
        runCurrent()
        assertNotSame(held, next)
        assertEquals(AiSurfaceState.DONE, next.session.surface!!.state)
    }

    @Test
    fun aFailedPageIsNotMadeAgainWhileNobodyIsSignedIn() = runTest {
        source.person = null
        val host = host()
        val held = assertNotNull(host.heldRun(request()))
        runCurrent()
        assertEquals(AiSurfaceState.FAILED, held.session.surface!!.state)
        assertSame(held, host.heldRun(request()))
        val showing = show(host)
        assertSame(held, showing.run)
        close(showing)
        runCurrent()
        assertSame(held, host.heldRun(request()))
        assertTrue(source.asked.isEmpty())
    }

    @Test
    fun aFailedPageIsNotKeptAfterClosing() = runTest {
        source.token = { null }
        val host = host()
        assertNotNull(host.heldRun(request()))
        runCurrent()
        close(show(host))
        runCurrent()
        assertTrue(host.heldKeys.isEmpty())
    }

    @Test
    fun droppingAHeldPageStopsReading() = runTest {
        source.answer = { awaitCancellation() }
        val host = host()
        host.heldRun(request())
        runCurrent()
        assertEquals(1, source.openCount)
        host.dropHeld()
        runCurrent()
        assertEquals(0, source.openCount)
    }

    @Test
    fun reportSendsTheCallOfWhatIsShown() = runTest {
        val showing = show(host())
        runCurrent()
        val reply = showing.run.receive("""{"id":9,"method":"report"}""", origin)
        runCurrent()
        assertEquals("""{"id":9,"ok":true,"result":null}""", reply)
        assertEquals(listOf(FakeAiSurfaceSource.CALL), source.reported)
    }

    @Test
    fun withoutASourceThePageIsToldItFailed() = runTest {
        show(host(composes = false))
        val surface = made.single().context!!.getValue("surface")
        assertEquals(JsonObject(mapOf("state" to JsonPrimitive("failed"), "operations" to JsonArray(emptyList()))), surface)
    }

    @Test
    fun aScreenWithoutASurfaceAsksForNothing() = runTest {
        val host = host()
        val plain = request(screen = spec.copy(surface = null))
        host.prepareSurface(plain)
        val showing = show(host, plain)
        runCurrent()
        assertNull(made.single().context!!["surface"])
        assertNull(host.heldKeys.single().surface)
        close(showing)
        assertSame(showing.run, show(host, plain).run)
        assertEquals(0, source.asked.size)
    }

    @Test
    fun anInlineScreenStopsWhenItLeaves() = runTest {
        source.answer = { awaitCancellation() }
        val host = host()
        val card = spec.copy(kind = RemoteScreenKind.CARD)
        val plan = (host.open(request(screen = card)) as RemoteScreenOpen.Ready).plan
        val run = assertNotNull(host.load(plan) { FakeRemoteScreenSurface(FakeRemoteScreenSurface.Behavior.Ready()) })
        runCurrent()
        assertEquals(1, source.openCount)
        run.stopComposing()
        runCurrent()
        assertEquals(0, source.openCount)
    }

    @Test
    fun theSetCarriesTheSurfaceOfAScreen() {
        fun surface(written: String): AiSurfaceSpec? {
            val text = """{"schema_version":1,"project":"p","version":1,"published_at":1,"policy":{},"targets":{},"campaigns":[],"screens":{"week":{"sha256":"$sha",
               "kind":"sheet","fallback":"skip","min_host":{"android":"0.31.0"},"facts":["streak","name"],"bytes":10,"script_sha256":"${spec.scriptSha256}","surface":$written}}}"""
            val set = assertIs<CampaignSetLoader.Result.Loaded>(CampaignSetLoader.load(text, CampaignRegistry(emptyMap(), emptyMap(), emptyMap(), emptySet()))).set
            return CampaignScreenMapping.spec(set.screens.getValue("week"))!!.surface
        }
        assertEquals(AiSurfaceSpec("home_week", listOf("streak"), listOf("name")), surface("""{"task":"home_week","send":["streak"],"private":["name"]}"""))
        for (broken in listOf("null", """{"task":"Home","send":["streak"],"private":[]}""", """{"task":"home_week","send":["other"],"private":[]}""", """{"task":"home_week","send":[],"private":[]}""")) {
            assertNull(surface(broken))
        }
    }

    private fun TestScope.leave(host: RemoteScreenHost, next: String?) {
        source.person = next
        host.personChanged()
        runCurrent()
    }

    @Test
    fun aHeldPageIsThrownAwayTheMomentThePersonLeaves() = runTest {
        val host = host()
        host.heldRun(request())
        runCurrent()
        leave(host, null)
        assertTrue(made.single().destroyed)
        assertEquals(emptyList(), host.heldKeys)
    }

    @Test
    fun aPageStillBeingMadeForThePersonWhoLeftIsNotKept() = runTest {
        val host = host()
        host.surfaces = { FakeRemoteScreenSurface(FakeRemoteScreenSurface.Behavior.Ready()).also { made += it; source.person = "uid:u2"; host.personChanged() } }
        assertNull(host.heldRun(request()))
        runCurrent()
        assertTrue(made.single().destroyed)
        assertEquals(emptyList(), host.heldKeys)
    }

    @Test
    fun anOpenScreenClosesWhenThePersonLeaves() = runTest {
        val host = host()
        val results = mutableListOf<RemoteScreenResult>()
        val book = RequestBook(mapOf("home" to request())).also { it.attach(host) }
        book.present(backgroundScope, host, "home", request().facts) { results += it }
        val showing = host.presenting.first { it != null }!!
        assertTrue(host.awaitReady(showing))
        source.person = "uid:u2"
        host.personChanged()
        assertNull(host.presenting.value)
        runCurrent()
        assertEquals(listOf(RemoteScreenResult.CLOSED), results)
        assertEquals(emptyList(), book.closed)
        assertTrue(made.single().destroyed)
        assertEquals(emptyList(), host.heldKeys)
    }

    @Test
    fun aScreenWithoutASurfaceStaysWhenThePersonLeaves() = runTest {
        val host = host()
        val plain = request(screen = spec.copy(surface = null))
        val showing = show(host, plain)
        leave(host, null)
        assertSame(showing, host.presenting.value)
        close(showing)
        leave(host, "uid:u3")
        assertFalse(made.single().destroyed)
        assertSame(showing.run, show(host, plain).run)
    }

    @Test
    fun aRequestMadeForThePersonWhoLeftIsNotShown() = runTest {
        val host = host()
        val old = request().copy(person = host.people.current)
        leave(host, "uid:u2")
        assertEquals(RemoteScreenResult.SKIPPED, host.present(old, 0) {})
        assertNull(host.heldRun(old))
        assertEquals(0, source.asked.size)
    }

    private fun TestScope.card(host: RemoteScreenHost, shown: MutableStateFlow<RemoteScreenRun?>) = backgroundScope.launch {
        host.whileInline(
            "home", 64.0..160.0,
            surface = { FakeRemoteScreenSurface(FakeRemoteScreenSurface.Behavior.Ready()).also { made += it } },
            show = { shown.value = it },
        )
    }

    private suspend fun TestScope.next(shown: MutableStateFlow<RemoteScreenRun?>, before: RemoteScreenRun? = null): RemoteScreenRun =
        shown.first { it != null && it !== before }!!.also { runCurrent() }

    @Test
    fun aCardIsMadeAgainForTheNextPersonAndShowsItsOwnContentForNobody() = runTest {
        val host = host()
        val card = spec.copy(kind = RemoteScreenKind.CARD)
        var decided = 0
        host.inlineResolver = { _, _ -> decided += 1; request(screen = card) }
        host.people.inlineAgain = { last, _ -> last.copy(facts = mapOf("streak" to JsonPrimitive(1)), person = host.people.current) }
        var counted = 0
        host.onShown = { counted += 1 }
        val shown = MutableStateFlow<RemoteScreenRun?>(null)
        val job = card(host, shown)
        val first = next(shown)
        assertEquals(AiSurfaceState.DONE, first.session.surface!!.state)
        leave(host, "uid:u2")
        val second = next(shown, first)
        assertTrue(made.first().destroyed)
        assertEquals(listOf(3, 1), source.asked.map { it.facts.getValue("streak").content.toInt() })
        assertEquals(1, decided)
        leave(host, null)
        val third = next(shown, second)
        assertEquals(AiSurfaceContent(AiSurfaceState.FAILED), third.session.surface)
        assertEquals(2, source.asked.size)
        assertEquals(listOf(true, true, false), made.map { it.destroyed })
        assertEquals(3, counted)
        job.cancel()
        runCurrent()
        assertFalse(made.last().destroyed)
    }

    private class ChangingFacts(first: Int) {
        val streak = MutableStateFlow(first)
        fun now() = facts(streak.value)
        val changes = streak.map(::facts)
        private fun facts(streak: Int) = mapOf<String, CampaignValue>("streak" to CampaignValue.IntValue(streak.toLong()))
    }

    private fun TestScope.cardWith(facts: ChangingFacts, host: RemoteScreenHost, shown: MutableStateFlow<RemoteScreenRun?>, seen: MutableList<RemoteScreenRun?>) =
        backgroundScope.launch {
            host.whileInline(
                "home", 64.0..160.0,
                facts = { facts.now() },
                factChanges = facts.changes,
                surface = { FakeRemoteScreenSurface(FakeRemoteScreenSurface.Behavior.Ready()).also { made += it } },
                show = { seen += it; shown.value = it },
            )
        }

    private suspend fun TestScope.hostWithChangingFacts(surface: AiSurfaceSpec? = spec.surface): RemoteScreenHost {
        val host = host()
        val card = spec.copy(kind = RemoteScreenKind.CARD, surface = surface)
        val given = { facts: Map<String, CampaignValue> -> mapOf("streak" to JsonPrimitive((facts.getValue("streak") as CampaignValue.IntValue).value)) }
        host.inlineResolver = { _, facts -> request(screen = card).copy(facts = given(facts)) }
        host.people.inlineAgain = { last, facts -> last.copy(facts = given(facts), person = host.people.current) }
        return host
    }

    @Test
    fun aCardIsMadeAgainWhenItsFactsChangeAndStaysUntilTheNewOneIsReady() = runTest {
        val facts = ChangingFacts(3)
        val shown = MutableStateFlow<RemoteScreenRun?>(null)
        val seen = mutableListOf<RemoteScreenRun?>()
        val job = cardWith(facts, hostWithChangingFacts(), shown, seen)
        val first = next(shown)
        facts.streak.value = 4
        val second = next(shown, first)
        assertEquals(listOf(3, 4), source.asked.map { it.facts.getValue("streak").content.toInt() })
        assertEquals(listOf<RemoteScreenRun?>(first, second), seen)
        assertEquals(listOf(true, false), made.map { it.destroyed })
        job.cancel()
        runCurrent()
        assertEquals(null, shown.value)
        assertFalse(made.last().destroyed)
    }

    @Test
    fun aCardMadeAgainIsCountedOnce() = runTest {
        val facts = ChangingFacts(3)
        val shown = MutableStateFlow<RemoteScreenRun?>(null)
        val host = hostWithChangingFacts()
        var counted = 0
        host.onShown = { counted += 1 }
        val job = cardWith(facts, host, shown, mutableListOf())
        val first = next(shown)
        facts.streak.value = 4
        next(shown, first)
        assertEquals(1, counted)
        job.cancel()
    }

    @Test
    fun aCardComesBackAsItWasWhenItsSlotReturns() = runTest {
        val facts = ChangingFacts(3)
        val host = hostWithChangingFacts()
        var counted = 0
        host.onShown = { counted += 1 }
        val shown = MutableStateFlow<RemoteScreenRun?>(null)
        val away = cardWith(facts, host, shown, mutableListOf())
        val first = next(shown)
        first.answer()
        away.cancel()
        runCurrent()
        assertEquals(null, shown.value)
        assertFalse(made.single().destroyed)
        host.inlineResolver = { _, _ -> null }
        facts.streak.value = 4
        val back = cardWith(facts, host, shown, mutableListOf())
        assertSame(first, next(shown))
        assertEquals(1, made.size)
        assertEquals(1, counted)
        first.close(RemoteScreenCloseHow.SWIPE)
        runCurrent()
        assertEquals(null, shown.value)
        back.cancel()
        runCurrent()
        assertTrue(made.single().destroyed)
    }

    @Test
    fun aCardThatComesBackIsMadeAgainWithTheNewFacts() = runTest {
        val facts = ChangingFacts(3)
        val host = hostWithChangingFacts()
        val shown = MutableStateFlow<RemoteScreenRun?>(null)
        val away = cardWith(facts, host, shown, mutableListOf())
        val first = next(shown)
        away.cancel()
        runCurrent()
        facts.streak.value = 4
        val seen = mutableListOf<RemoteScreenRun?>()
        val back = cardWith(facts, host, shown, seen)
        val second = next(shown, first)
        assertEquals(listOf<RemoteScreenRun?>(first, second), seen)
        assertEquals(JsonPrimitive(4), second.plan.request.facts["streak"])
        assertEquals(listOf(true, false), made.map { it.destroyed })
        back.cancel()
    }

    @Test
    fun aCardSetAsideIsDestroyedWhenThePersonLeaves() = runTest {
        val host = hostWithChangingFacts()
        val shown = MutableStateFlow<RemoteScreenRun?>(null)
        val away = cardWith(ChangingFacts(3), host, shown, mutableListOf())
        next(shown)
        away.cancel()
        runCurrent()
        leave(host, "uid:u2")
        runCurrent()
        assertTrue(made.single().destroyed)
    }

    @Test
    fun aCardStillBeingComposedComesBack() = runTest {
        source.answer = { awaitCancellation() }
        val host = hostWithChangingFacts()
        val shown = MutableStateFlow<RemoteScreenRun?>(null)
        val facts = ChangingFacts(3)
        val away = cardWith(facts, host, shown, mutableListOf())
        val first = next(shown)
        away.cancel()
        runCurrent()
        assertEquals(1, source.openCount)
        val back = cardWith(facts, host, shown, mutableListOf())
        assertSame(first, next(shown))
        assertEquals(1, source.asked.size)
        back.cancel()
    }

    @Test
    fun aCardInAnotherLanguageIsMadeAgainWithoutBeingCountedAgain() = runTest {
        val host = hostWithChangingFacts()
        var counted = 0
        host.onShown = { counted += 1 }
        val facts = ChangingFacts(3)
        val shown = MutableStateFlow<RemoteScreenRun?>(null)
        val away = cardWith(facts, host, shown, mutableListOf())
        val first = next(shown)
        away.cancel()
        runCurrent()
        host.inlineResolver = { _, _ -> null }
        lang = "en"
        val back = cardWith(facts, host, shown, mutableListOf())
        next(shown, first)
        assertEquals(listOf("ja", "en"), source.asked.map { it.lang })
        assertEquals(listOf(true, false), made.map { it.destroyed })
        assertEquals(1, counted)
        back.cancel()
    }

    @Test
    fun aClosedCardDoesNotComeBack() = runTest {
        val host = hostWithChangingFacts()
        val shown = MutableStateFlow<RemoteScreenRun?>(null)
        val away = cardWith(ChangingFacts(3), host, shown, mutableListOf())
        next(shown).close(RemoteScreenCloseHow.SWIPE)
        runCurrent()
        away.cancel()
        runCurrent()
        assertTrue(made.single().destroyed)
    }

    private suspend fun RemoteScreenRun.send(id: Int, method: String, args: String): String? =
        receive("""{"id":$id,"method":"$method","args":$args}""", origin)

    private suspend fun RemoteScreenRun.turn(id: Int, n: Int, answers: String) = send(id, "turn", """{"n":$n,"step":"pace","answers":$answers}""")

    private suspend fun RemoteScreenRun.apply(id: Int, tap: Int = 1) =
        send(id, "apply", """{"name":"set_week_times","args":{"times":3},"before":{"times":5},"tap":$tap}""")

    private suspend fun RemoteScreenRun.answer() = send(9, "track", """{"name":"surface_answer","props":{"input":"want","option":"easier"}}""")

    private fun call(n: Int) = "aic_" + n.toString().padStart(20, '0')

    private fun answersWithTheirOwnCalls() {
        source.answer = { emit(FakeAiSurfaceSource.DONE.replace(FakeAiSurfaceSource.CALL, call(source.asked.size)).toByteArray()) }
    }

    @Test
    fun aTurnReachesThePageWithItsNumberAndFollowsTheCallItsAnswersCameFrom() = runTest {
        answersWithTheirOwnCalls()
        val run = show(host()).run
        runCurrent()
        run.turn(2, 1, """{"want":"easier"}""")
        runCurrent()
        run.turn(3, 2, """{"want":"easier","times":3}""")
        runCurrent()
        run.turn(4, 3, """{"want":"more"}""")
        runCurrent()
        assertEquals(listOf(null, call(1), call(2), call(1)), source.asked.map { it.turn?.after })
        assertEquals(listOf(null, call(1), call(1), call(1)), source.asked.map { it.turn?.thread })
        val pushed = made.single().surfacePushes().filter { it["turn"] == JsonPrimitive(1) }
        assertEquals(2, pushed.flatMap { it.getValue("operations").jsonArray }.size)
        assertEquals(listOf(AiSurfaceState.DONE, AiSurfaceState.DONE, AiSurfaceState.DONE), run.session.surface!!.turns.values.map { it.state })
        run.send(5, "report", """{"n":2}""")
        runCurrent()
        assertEquals(listOf(call(3)), source.reported.toList())
    }

    @Test
    fun aTurnWithoutAFirstCallFailsAtOnce() = runTest {
        source.token = { null }
        val run = show(host()).run
        runCurrent()
        run.turn(2, 1, """{"want":"easier"}""")
        runCurrent()
        assertEquals(AiSurfaceState.FAILED, run.session.surface!!.turns.getValue(1).state)
    }

    @Test
    fun closingStopsReadingATurn() = runTest {
        val showing = show(host())
        runCurrent()
        source.answer = { awaitCancellation() }
        showing.run.turn(2, 1, """{"want":"easier"}""")
        runCurrent()
        assertEquals(1, source.openCount)
        close(showing)
        assertEquals(0, source.openCount)
    }

    @Test
    fun theSameTapAsksTheAppOnceAndTheCardCanBeClosedMeanwhile() = runTest {
        val applied = mutableListOf<RemoteScreenApply>()
        val answer = CompletableDeferred<RemoteScreenApplyResult>()
        val host = host { applied += it; answer.await() }
        val showing = show(host)
        val replies = mutableListOf<String?>()
        for (id in 2..3) backgroundScope.launch { replies += showing.run.apply(id) }
        runCurrent()
        assertEquals(1, applied.size)
        assertTrue(showing.run.isAnswering)
        close(showing)
        assertEquals(1, recorder.named("screen_closed").size)
        assertFalse(showing.run.session.isApplying)
        answer.complete(RemoteScreenApplyResult.DONE)
        runCurrent()
        assertEquals(setOf<String?>("""{"id":2,"ok":true,"result":"done"}""", """{"id":3,"ok":true,"result":"done"}"""), replies.toSet())
        assertEquals(1, recorder.named("screen_action").count { it.params["action"] == JsonPrimitive("apply") })
        val again = show(host)
        assertSame(showing.run, again.run)
        again.run.apply(4)
        assertEquals(2, applied.size)
    }

    @Test
    fun theResultIsRecordedEvenWhenThePageIsGone() = runTest {
        val answer = CompletableDeferred<RemoteScreenApplyResult>()
        val run = show(host { answer.await() }).run
        val page = backgroundScope.launch { run.apply(2) }
        runCurrent()
        page.cancel()
        answer.complete(RemoteScreenApplyResult.DONE)
        runCurrent()
        assertEquals(JsonPrimitive("done"), recorder.named("screen_action").single().params["result"])
    }

    @Test
    fun anAppThatThrowsFailsAndTheSameTapAsksAgain() = runTest {
        var asked = 0
        val run = show(host { asked += 1; if (asked == 1) error("offline") else RemoteScreenApplyResult.DONE }).run
        assertEquals("""{"id":2,"ok":true,"result":"failed"}""", run.apply(2))
        assertEquals("""{"id":3,"ok":true,"result":"done"}""", run.apply(3))
        assertEquals("""{"id":4,"ok":true,"result":"done"}""", run.apply(4))
        assertEquals(2, asked)
    }

    @Test
    fun aHeldPageChangesNothingAndAsksNothing() = runTest {
        var asked = 0
        val run = assertNotNull(host { asked += 1; RemoteScreenApplyResult.DONE }.heldRun(request()))
        runCurrent()
        assertEquals("""{"id":2,"ok":true,"result":"failed"}""", run.apply(2))
        run.turn(3, 1, """{"want":"easier"}""")
        runCurrent()
        assertEquals(0, asked)
        assertEquals(1, source.asked.size)
    }

    @Test
    fun aCardBeingAnsweredIsNotMadeAgainWhenItsFactsChange() = runTest {
        val facts = ChangingFacts(3)
        val shown = MutableStateFlow<RemoteScreenRun?>(null)
        val job = cardWith(facts, hostWithChangingFacts(), shown, mutableListOf())
        val first = next(shown)
        first.answer()
        facts.streak.value = 4
        runCurrent()
        assertSame(first, shown.value)
        assertEquals(1, made.size)
        assertFalse(made.single().destroyed)
        job.cancel()
    }

    @Test
    fun aCardAnsweredWhileItIsMadeAgainStays() = runTest {
        val ready = CompletableDeferred<Unit>()
        val seen = mutableListOf<RemoteScreenRun?>()
        val (job, first) = cardBeingMadeAgain(ready, ChangingFacts(3), seen, hostWithChangingFacts())
        first.answer()
        ready.complete(Unit)
        runCurrent()
        assertEquals(listOf<RemoteScreenRun?>(first), seen)
        assertFalse(made.first().destroyed)
        assertTrue(made.drop(1).all { it.destroyed })
        job.cancel()
    }

    private suspend fun TestScope.cardBeingMadeAgain(until: CompletableDeferred<Unit>, facts: ChangingFacts, seen: MutableList<RemoteScreenRun?>, host: RemoteScreenHost,
                                                      shown: MutableStateFlow<RemoteScreenRun?> = MutableStateFlow(null)): Pair<Job, RemoteScreenRun> {
        val job = cardWith(facts, host, shown, seen)
        val first = next(shown)
        val again = checkNotNull(host.people.inlineAgain)
        host.people.inlineAgain = { last, given -> until.await(); again(last, given) }
        facts.streak.value = 4
        runCurrent()
        assertEquals(1, made.size)
        return job to first
    }

    @Test
    fun aCardClosedWhileItIsMadeAgainStaysClosed() = runTest {
        val facts = ChangingFacts(3)
        val seen = mutableListOf<RemoteScreenRun?>()
        val (job, first) = cardBeingMadeAgain(CompletableDeferred(), facts, seen, hostWithChangingFacts())
        first.close(RemoteScreenCloseHow.SWIPE)
        runCurrent()
        facts.streak.value = 5
        runCurrent()
        assertEquals(listOf(first, null), seen)
        assertEquals(1, made.size)
        job.cancel()
        runCurrent()
        assertTrue(made.single().destroyed)
    }

    @Test
    fun aCardBeingMadeAgainIsHiddenAtOnceWhenThePersonLeaves() = runTest {
        val facts = ChangingFacts(3)
        val seen = mutableListOf<RemoteScreenRun?>()
        val ready = CompletableDeferred<Unit>()
        val host = hostWithChangingFacts()
        val shown = MutableStateFlow<RemoteScreenRun?>(null)
        val (job, first) = cardBeingMadeAgain(ready, facts, seen, host, shown)
        leave(host, "uid:u2")
        assertEquals(null, seen.last())
        assertTrue(made.first().destroyed)
        ready.complete(Unit)
        val second = next(shown, first)
        assertEquals<RemoteScreenRun?>(second, seen.last())
        assertEquals(listOf(true, false), made.map { it.destroyed })
        job.cancel()
        runCurrent()
        assertFalse(made.last().destroyed)
    }

    @Test
    fun onlyTheCardOnTheScreenIsKeptWhenTheSlotLeavesWhileACardIsMadeAgain() = runTest {
        val ready = CompletableDeferred<Unit>()
        val (job, _) = cardBeingMadeAgain(ready, ChangingFacts(3), mutableListOf(), hostWithChangingFacts())
        ready.complete(Unit)
        job.cancel()
        runCurrent()
        assertFalse(made.first().destroyed)
        assertTrue(made.drop(1).all { it.destroyed })
    }

    @Test
    fun theLatestFactsAreTriedWhenTheOnesBeforeGiveNothing() = runTest {
        val facts = ChangingFacts(3)
        val shown = MutableStateFlow<RemoteScreenRun?>(null)
        val host = hostWithChangingFacts()
        val job = cardWith(facts, host, shown, mutableListOf())
        val first = next(shown)
        val again = checkNotNull(host.people.inlineAgain)
        host.people.inlineAgain = { last, given ->
            if (facts.streak.value == 4) {
                facts.streak.value = 5
                yield()
                null
            } else {
                again(last, given)
            }
        }
        facts.streak.value = 4
        val second = next(shown, first)
        assertEquals(JsonPrimitive(5), second.plan.request.facts["streak"])
        job.cancel()
    }

    @Test
    fun aClosedCardAndACardWithoutASurfaceAreNotMadeAgainWhenFactsChange() = runTest {
        for (surface in listOf(spec.surface, null)) {
            made.clear()
            val facts = ChangingFacts(3)
            val shown = MutableStateFlow<RemoteScreenRun?>(null)
            val job = cardWith(facts, hostWithChangingFacts(surface), shown, mutableListOf())
            val run = next(shown)
            if (surface != null) run.onClose(RemoteScreenResult.CLOSED)
            facts.streak.value = 4
            runCurrent()
            assertEquals(1, made.size)
            job.cancel()
            runCurrent()
            assertTrue(made.single().destroyed)
        }
    }

    @Test
    fun aCardThatWasClosedOrHasNoSurfaceIsNotMadeAgain() = runTest {
        val host = host()
        for (surface in listOf(spec.surface, null)) {
            made.clear()
            val card = spec.copy(kind = RemoteScreenKind.CARD, surface = surface)
            host.inlineResolver = { _, _ -> request(screen = card) }
            val shown = MutableStateFlow<RemoteScreenRun?>(null)
            val job = card(host, shown)
            val run = next(shown)
            if (surface != null) run.close(RemoteScreenCloseHow.SWIPE)
            runCurrent()
            val before = shown.value
            assertEquals(surface == null, before === run)
            leave(host, "uid:" + (surface?.task ?: "plain"))
            assertEquals(1, made.size)
            assertSame(before, shown.value)
            assertEquals(surface == null, job.isActive)
            job.cancel()
            runCurrent()
        }
    }

    @Test
    fun aFailedHeldPageIsMadeAgainForATapWhenTheContentIsReady() = runTest {
        source.token = { null }
        val host = host()
        val held = assertNotNull(host.heldRun(request()))
        runCurrent()
        source.token = { "user" }
        assertTrue(host.prepareSurface(request()))
        val showing = show(host)
        assertNotSame(held, showing.run)
        assertEquals(AiSurfaceState.DONE, showing.run.session.surface!!.state)
        assertEquals(1, source.asked.size)
    }

    @Test
    fun whatArrivesAfterClosingIsNotAdded() = runTest {
        val host = host()
        val plan = (host.open(request()) as RemoteScreenOpen.Ready).plan
        val machine = host.session(plan, AiSurfaceContent(AiSurfaceState.LIVE))
        machine.step(RemoteScreenHostInput.Broken(0))
        val before = machine.surface
        val late = AiSurfaceContent(AiSurfaceState.FAILED, listOf(JsonObject(emptyMap())))
        assertNull(machine.step(RemoteScreenHostInput.Surface(1, late)).push)
        assertEquals(before, machine.surface)
    }

    @Test
    fun theNextPersonsFactsAreReadBeforeAsking() = runTest {
        val host = host()
        val card = spec.copy(kind = RemoteScreenKind.CARD)
        val facts = CampaignFacts()
        facts.provideCached("streak") { CampaignValue.of(if (source.person == "uid:u1") 3 else 8) }
        facts.reload()
        host.people.onChange = facts::forget
        host.inlineResolver = { _, _ -> request(facts.current().getValue("streak").toString().filter(Char::isDigit).toInt(), card) }
        val shown = MutableStateFlow<RemoteScreenRun?>(null)
        card(host, shown)
        val first = next(shown)
        leave(host, "uid:u2")
        next(shown, first)
        assertEquals(listOf(3, 8), source.asked.map { it.facts.getValue("streak").content.toInt() })
    }

    @Test
    fun aPlacementOnScreenIsHeldAgainForTheNextPerson() = runTest {
        val host = host()
        val pages = MutableStateFlow(0)
        host.surfaces = { FakeRemoteScreenSurface(FakeRemoteScreenSurface.Behavior.Ready()).also { made += it; pages.value += 1 } }
        host.visibleResolver = { _, _, _ -> request() }
        backgroundScope.launch { host.whileVisible("home") }
        pages.first { it == 1 }
        runCurrent()
        leave(host, "uid:u2")
        pages.first { it == 2 }
        runCurrent()
        assertEquals(listOf(true, false), made.map { it.destroyed })
        assertEquals(1, host.heldKeys.size)
        assertEquals(2, source.asked.size)
    }

    @Test
    fun onlyACardWithASurfaceGrowsWithTheTextSize() = runTest {
        suspend fun height(surface: AiSurfaceSpec?, textScale: Double): Double? {
            val host = host()
            val card = spec.copy(kind = RemoteScreenKind.CARD, surface = surface)
            host.inlineResolver = { _, _ -> request(screen = card) }
            val shown = MutableStateFlow<RemoteScreenRun?>(null)
            val job = backgroundScope.launch {
                host.whileInline(
                    "home", 64.0..160.0, textScale = { textScale },
                    surface = { FakeRemoteScreenSurface(FakeRemoteScreenSurface.Behavior.Ready(height = 1_000.0)) },
                    show = { shown.value = it },
                )
            }
            return next(shown).height.also { job.cancel() }
        }
        assertEquals(listOf(160.0, 360.0, 640.0), listOf(0.85, 1.5, 2.0).map { height(spec.surface, it) })
        assertEquals(160.0, height(null, 2.0))
        assertEquals(64.0..640.0, spec.inlineHeight(64.0..160.0, 2.0))
    }
}

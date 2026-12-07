package com.appgrowstack.screens

import com.appgrowstack.screens.testing.FakeScreenBundleSource
import com.appgrowstack.screens.testing.FakeScreenDecider
import com.appgrowstack.screens.testing.FakeScreenSurface
import com.appgrowstack.screens.testing.ScreenEventRecorder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ScreenThreadsTest {
    private val page = "<html>pay</html>".toByteArray()
    private val sha = ScreenBundleStore.sha256(page)
    private val ref = ScreenBundleRef("pay_v1", sha, ScreenKind.PAYWALL, "A".repeat(43) + "=", "app", "0.1.0")
    private val decider = FakeScreenDecider(mapOf("locked" to ScreenDecision.Show("c1", ref, mapOf(ref.id to ref), 1, offering = "o")))
    private val annual = ScreenProduct("annual", "pro.annual", "¥4,800", "year")
    private val recorder = ScreenEventRecorder()
    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, "main-for-test") }
    private val main = mainExecutor.asCoroutineDispatcher()

    private suspend fun <T> real(block: suspend () -> T): T = withContext(Dispatchers.Default) { withTimeout(5_000) { block() } }

    private fun onMain(name: String) = name.startsWith("main-for-test")

    @AfterTest
    fun stop() = mainExecutor.shutdown()

    private class SlowStore(private val product: ScreenProduct) : ScreenStore {
        val release = CompletableDeferred<ScreenPurchaseResult>()
        val bought: MutableList<ScreenProduct> = CopyOnWriteArrayList()
        override suspend fun products(offering: String?): List<ScreenProduct> = listOf(product)
        override suspend fun purchase(product: ScreenProduct, offering: String?): ScreenPurchaseResult {
            bought += product
            return release.await()
        }
        override suspend fun restore(): ScreenRestoreResult = ScreenRestoreResult.NOTHING
    }

    private suspend fun screens(store: ScreenStore, onAction: suspend (String, JsonObject) -> Unit = { _, _ -> }): RemoteScreens {
        val bundles = ScreenBundleStore(Files.createTempDirectory("threads").toFile())
        bundles.prefetch(listOf(sha), FakeScreenBundleSource(mapOf(sha to page)))
        return RemoteScreens(
            decider = decider, placements = listOf(ScreenPlacement("locked", setOf(ScreenKind.PAYWALL))), bundles = bundles,
            store = store, record = recorder.record, lang = { "ja" }, onAction = onAction, callbacks = main,
        ).apply { surfaces = { FakeScreenSurface(FakeScreenSurface.Behavior.Ready()) } }
    }

    @Test
    fun registerAnswersOnTheCallbackThread() = runTest {
        val screens = screens(SlowStore(annual))
        val thread = CompletableDeferred<Pair<ScreenResult, Boolean>>()
        screens.register("unknown") { result -> thread.complete(result to onMain(Thread.currentThread().name)) }
        assertEquals(ScreenResult.SKIPPED to true, real { thread.await() })
    }

    @Test
    fun finishAnswersOnceOnTheCallbackThread() = runTest {
        val screens = screens(SlowStore(annual))
        val answers = CopyOnWriteArrayList<Pair<ScreenResult, Boolean>>()
        val done = CompletableDeferred<Unit>()
        screens.register("locked") { result ->
            answers += result to onMain(Thread.currentThread().name)
            done.complete(Unit)
        }
        val presentation = real { screens.presenting.first { it != null }!! }
        screens.finish(presentation, ScreenResult.CLOSED)
        screens.finish(presentation, ScreenResult.PURCHASED)
        real { done.await() }
        assertEquals(listOf(ScreenResult.CLOSED to true), answers.toList())
    }

    @Test
    fun actionsRunOnTheCallbackThread() = runTest {
        val thread = CompletableDeferred<Boolean>()
        val screens = screens(SlowStore(annual)) { _, _ -> thread.complete(onMain(Thread.currentThread().name)) }
        screens.act("start_trial", JsonObject(emptyMap()))
        assertEquals(true, real { thread.await() })
    }

    @Test
    fun aDoubleTapBuysOnceAndRecordsOneResult() = runTest {
        val store = SlowStore(annual)
        val screens = screens(store)
        val plan = (screens.open("locked") as ScreenOpen.Ready).plan
        val session = screens.session(plan)
        screens.step(session, ScreenInput.Message(100, """{"id":1,"method":"ready"}"""))
        val purchase = """{"id":%d,"method":"purchase","args":{"packageId":"annual"}}"""
        val first = async { screens.step(session, ScreenInput.Message(2_000, purchase.format(2))) }
        testScheduler.advanceUntilIdle()
        val second = async { screens.step(session, ScreenInput.Message(2_100, purchase.format(3))) }
        testScheduler.advanceUntilIdle()
        store.release.complete(ScreenPurchaseResult.PURCHASED)
        assertEquals("""{"id":2,"ok":true,"result":"purchased"}""", first.await().reply)
        assertEquals("""{"id":3,"ok":true,"result":"purchased"}""", second.await().reply)
        assertEquals(1, store.bought.size)
        assertEquals(1, recorder.named("paywall_purchase_tapped").size)
        assertEquals(1, recorder.named("paywall_purchase_result").size)
        assertEquals(1, recorder.named("paywall_closed").size)
        assertEquals(JsonPrimitive("purchased"), recorder.named("paywall_purchase_result").single().params["result"])
    }
}

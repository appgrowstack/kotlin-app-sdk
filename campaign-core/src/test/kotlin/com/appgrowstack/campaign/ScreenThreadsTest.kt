package com.appgrowstack.campaign

import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.testing.FakePurchasing
import com.appgrowstack.campaign.testing.FakeRemoteScreenPurchasing

import com.appgrowstack.campaign.testing.FakeRemoteScreenBundleFetcher
import com.appgrowstack.campaign.testing.FakeRemoteScreenSurface
import com.appgrowstack.campaign.testing.RecordingRemoteScreenSink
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
    private val sha = RemoteScreenBundles.sha256(page)
    private val ref = RemoteScreenSpec("pay_v1", sha, RemoteScreenKind.PAYWALL, "A".repeat(43) + "=", "skip", "0.1.0")
    private val book = RequestBook(mapOf("locked" to RemoteScreenRequest(ref, mapOf(ref.id to ref), "locked", campaign = "c1", offering = "o", setVersion = 1)))
    private val annual = RemoteScreenProduct("annual", "pro.annual", "¥4,800", "year")
    private val recorder = RecordingRemoteScreenSink()
    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, "main-for-test") }
    private val main = mainExecutor.asCoroutineDispatcher()

    private suspend fun <T> real(block: suspend () -> T): T = withContext(Dispatchers.Default) { withTimeout(5_000) { block() } }

    private fun onMain(name: String) = name.startsWith("main-for-test")

    @AfterTest
    fun stop() = mainExecutor.shutdown()

    private fun slowStore(product: RemoteScreenProduct) = FakeRemoteScreenPurchasing(products = mapOf("o" to listOf(product))).apply { gate = CompletableDeferred() }

    private suspend fun screens(store: FakeRemoteScreenPurchasing, onAction: suspend (String, JsonObject) -> Unit = { _, _ -> }): RemoteScreenHost {
        val bundles = RemoteScreenBundles(Files.createTempDirectory("threads").toFile())
        bundles.prefetch(listOf(sha), FakeRemoteScreenBundleFetcher(mapOf(sha to page)))
        return RemoteScreenHost(
            bundles = bundles,
            purchases = store.purchases, record = recorder.record, lang = { "ja" }, onAction = onAction, callbacks = main,
        ).apply { surfaces = { FakeRemoteScreenSurface(FakeRemoteScreenSurface.Behavior.Ready()) } }
    }

    @Test
    fun aPresentationAnswersOnceHoweverOftenItIsFinished() = runTest {
        val screens = screens(slowStore(annual))
        val answers = CopyOnWriteArrayList<RemoteScreenResult>()
        val job = book.present(this, screens, "locked") { answers += it }
        val presentation = real { screens.presenting.first { it != null }!! }
        screens.finish(presentation, RemoteScreenResult.CLOSED)
        screens.finish(presentation, RemoteScreenResult.PURCHASED)
        job.join()
        assertEquals(listOf(RemoteScreenResult.CLOSED), answers.toList())
    }

    @Test
    fun actionsRunOnTheCallbackThread() = runTest {
        val thread = CompletableDeferred<Boolean>()
        val screens = screens(slowStore(annual)) { _, _ -> thread.complete(onMain(Thread.currentThread().name)) }
        screens.act("start_trial", JsonObject(emptyMap()))
        assertEquals(true, real { thread.await() })
    }

    @Test
    fun aDoubleTapBuysOnceAndRecordsOneResult() = runTest {
        val store = slowStore(annual)
        val screens = screens(store)
        val plan = (screens.open(book.request("locked")) as RemoteScreenOpen.Ready).plan
        val session = screens.session(plan)
        screens.step(session, RemoteScreenHostInput.Message(100, """{"id":1,"method":"ready"}"""))
        val purchase = """{"id":%d,"method":"purchase","args":{"packageId":"annual"}}"""
        val first = async { screens.step(session, RemoteScreenHostInput.Message(2_000, purchase.format(2))) }
        testScheduler.advanceUntilIdle()
        val second = async { screens.step(session, RemoteScreenHostInput.Message(2_100, purchase.format(3))) }
        testScheduler.advanceUntilIdle()
        store.gate!!.complete(PurchaseOutcome.Purchased(FakePurchasing.transaction("pro.annual")))
        assertEquals("""{"id":2,"ok":true,"result":"purchased"}""", first.await().reply)
        assertEquals("""{"id":3,"ok":true,"result":"purchased"}""", second.await().reply)
        assertEquals(1, store.bought.size)
        assertEquals(1, recorder.named("paywall_purchase_tapped").size)
        assertEquals(1, recorder.named("paywall_purchase_result").size)
        assertEquals(1, recorder.named("paywall_closed").size)
        assertEquals(JsonPrimitive("purchased"), recorder.named("paywall_purchase_result").single().params["result"])
    }
}

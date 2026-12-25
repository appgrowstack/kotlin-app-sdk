package com.appgrowstack.stack.campaign

import java.nio.file.Files
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.appgrowstack.campaign.testing.FakeRemoteScreenPurchasing
import com.appgrowstack.campaign.MemoryAiSurfaceStorage
import com.appgrowstack.campaign.AiSurfaces
import com.appgrowstack.stack.AppGrowStackStream
import com.appgrowstack.campaign.AiSurfaceRequest
import com.appgrowstack.campaign.testing.FakeAiSurfaceSource
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackHttp
import com.appgrowstack.stack.AppGrowStackIdentity
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.AppGrowStackResponse
import com.appgrowstack.stack.AppGrowStackServer
import com.appgrowstack.stack.MemoryAppGrowStackStorage
import com.appgrowstack.stack.UrlConnectionAppGrowStackHttp
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AiSurfacesAppGrowStackTest {
    private val app = AppGrowStackApp(version = "3.3.0", build = "330", environment = AppEnvironment(AppEnvironment.Reason.PLAY_STORE), lang = "ja")
    private val request = AiSurfaceRequest("home_week", "ja", mapOf("achieved_count" to JsonPrimitive(5)), setOf("habit_name"))

    private fun source(http: AppGrowStackHttp, server: AppGrowStackServer = AppGrowStackServer.Staging) =
        AppGrowStack("pk_x", emptyList(), server, installId = "A1", app = app, http = http, storage = MemoryAppGrowStackStorage()).aiSurfaceSource { "user-token" }

    @Test
    fun theRequestCarriesTheUserTokenAndTheContractBody() = runTest {
        val sent = mutableListOf<AppGrowStackRequest>()
        val source = source({ sent += it; AppGrowStackResponse(200, "data".toByteArray()) })
        assertEquals(listOf("data"), source.compose(request, source.userToken()!!).toList().map { it.toString(Charsets.UTF_8) })
        source.reportBad(FakeAiSurfaceSource.CALL, "user-token")
        assertEquals(
            listOf(
                "POST https://api-staging.appgrowstack.com/v1/ai/surfaces",
                "POST https://api-staging.appgrowstack.com/v1/ai/calls/${FakeAiSurfaceSource.CALL}/feedback",
            ),
            sent.map { "${it.method} ${it.url}" },
        )
        assertEquals(listOf("user-token", "user-token"), sent.map { it.headers["AppGrowStack-User"] })
        assertEquals("text/event-stream", sent.first().headers["Accept"])
        assertEquals("""{"task":"home_week","input":{"lang":"ja","facts":{"achieved_count":5},"private":["habit_name"]}}""", sent.first().body!!.toString(Charsets.UTF_8))
        assertEquals("""{"rating":"bad"}""", sent.last().body!!.toString(Charsets.UTF_8))
    }

    @Test
    fun thePersonIsTheOneTheAppAdoptedNotTheInstall() {
        val stack = AppGrowStack("pk_x", emptyList(), AppGrowStackServer.Staging, installId = "a1b2c3d4", app = app, storage = MemoryAppGrowStackStorage())
        val source = stack.aiSurfaceSource { "user-token" }
        assertEquals(null, source.person())
        stack.adopt(AppGrowStackIdentity("uid:u1", merged = false))
        assertEquals("uid:u1", source.person())
        stack.forgetLocalState()
        assertEquals(null, source.person())
    }

    @Test
    fun aRefusalIsAnError() = runTest {
        val source = source({ AppGrowStackResponse(401, "{}".toByteArray()) })
        assertEquals(401, assertFailsWith<AppGrowStackAiSurfaceFailure> { source.compose(request, "user-token").collect() }.status)
        assertEquals(401, assertFailsWith<AppGrowStackAiSurfaceFailure> { source.reportBad(FakeAiSurfaceSource.CALL, "user-token") }.status)
    }

    private fun served(answersAtOnce: Boolean, test: suspend (AppGrowStackAiSurfaceSource, CompletableDeferred<Unit>, CountDownLatch) -> Unit) {
        val asked = CompletableDeferred<Unit>()
        val rest = CountDownLatch(1)
        val threads = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = threads
        server.createContext("/v1/ai/surfaces") { exchange ->
            exchange.requestBody.readBytes()
            asked.complete(Unit)
            runCatching {
                if (!answersAtOnce) rest.await()
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.write(FakeAiSurfaceSource.STARTED.toByteArray())
                exchange.responseBody.flush()
                rest.await()
                exchange.responseBody.write(FakeAiSurfaceSource.FINISHED.toByteArray())
            }
            exchange.close()
        }
        server.start()
        try {
            runBlocking { withTimeout(10_000) { test(source(UrlConnectionAppGrowStackHttp(), AppGrowStackServer.Local("http://127.0.0.1:${server.address.port}")), asked, rest) } }
        } finally {
            rest.countDown()
            server.stop(0)
            threads.shutdownNow()
        }
    }

    @Test
    fun theAnswerIsReadWhileItIsStillBeingWritten() = served(answersAtOnce = true) { source, _, rest ->
        val text = StringBuilder()
        source.compose(request, "user-token").collect {
            text.append(it.toString(Charsets.UTF_8))
            if (text.toString() == FakeAiSurfaceSource.STARTED) rest.countDown()
        }
        assertEquals(FakeAiSurfaceSource.STARTED + FakeAiSurfaceSource.FINISHED, text.toString())
    }

    @Test
    fun stoppingDoesNotWaitForTheServer() {
        served(answersAtOnce = true) { source, _, _ -> source.compose(request, "user-token").first() }
        served(answersAtOnce = false) { source, asked, _ ->
            coroutineScope {
                val reading = launch { source.compose(request, "user-token").collect() }
                asked.await()
                reading.cancelAndJoin()
            }
        }
    }

    @Test
    fun aFastServerWaitsForTheReader() = runTest {
        var reads = 0
        val stream = object : AppGrowStackStream {
            override fun connect(): Int = 200
            override fun read(): ByteArray? = if (reads < 1_000) byteArrayOf(1).also { reads += 1 } else null
            override fun close() {}
        }
        val http = object : AppGrowStackHttp {
            override fun send(request: AppGrowStackRequest) = AppGrowStackResponse(500, ByteArray(0))
            override fun open(request: AppGrowStackRequest) = stream
        }
        val stack = AppGrowStack("pk_x", emptyList(), AppGrowStackServer.Staging, installId = "A1", app = app, http = http, storage = MemoryAppGrowStackStorage())
        val hold = CompletableDeferred<Unit>()
        val reading = backgroundScope.launch { AppGrowStackAiSurfaceSource(stack, { "user-token" }, backgroundScope).compose(request, "user-token").collect { hold.await() } }
        testScheduler.runCurrent()
        assertTrue(reads in 1..AppGrowStackAiSurfaceSource.WAITING_CHUNKS + 2, "$reads")
        hold.complete(Unit)
        reading.join()
        assertEquals(1_000, reads)
    }

    @Test
    fun aPersonChangeReachesTheScreenHostAndErasesWhatWasKept() = runTest {
        val storage = MemoryAiSurfaceStorage("""{"person":"uid:u1","entries":[{"key":"k","screen":"s","call":"c","operations":[{"version":"1.0","createSurface":{}}]}]}""")
        val stack = AppGrowStack("pk_x", emptyList(), AppGrowStackServer.Staging, installId = "A1", app = app, storage = MemoryAppGrowStackStorage())
        stack.adopt(AppGrowStackIdentity("uid:u1", merged = false))
        val surfaces = AiSurfaces(stack.aiSurfaceSource { "user-token" }, storage, backgroundScope)
        stack.remoteScreenHost(FakeRemoteScreenPurchasing(), Files.createTempDirectory("screens").toFile(), {}, aiSurfaces = surfaces)
        stack.forgetPerson()
        testScheduler.runCurrent()
        assertNull(storage.load())
    }
}

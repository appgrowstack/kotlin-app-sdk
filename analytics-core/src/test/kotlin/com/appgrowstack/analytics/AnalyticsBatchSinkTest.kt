package com.appgrowstack.analytics

import com.appgrowstack.environment.AppEnvironment

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AnalyticsBatchSinkTest {
    private val directory: File = Files.createTempDirectory("analytics").toFile()
    private var clock = 1_800_000_000_000L
    private var ids = 0
    private var version = "1.2.0"
    private val sent = mutableListOf<Pair<String, Map<String, String>>>()
    private val answers = ArrayDeque<BatchResponse>()

    private val transport = BatchTransport { _, body, headers ->
        sent += body.decodeToString() to headers
        answers.removeFirstOrNull() ?: BatchResponse(200)
    }

    private fun TestScope.sink(policy: BatchPolicy = BatchPolicy.STANDARD, uid: String? = "u1") = AnalyticsBatchSink(
        app = "gohobi",
        endpoint = "https://api.example.com/v1/app-events",
        directory = directory,
        context = { EnvelopeContext("install-1", version, "45", AppEnvironment(AppEnvironment.Reason.PLAY_STORE), "ja", "JP") },
        authorize = { mapOf("Authorization" to "Bearer t") },
        uid = { uid },
        extraProps = { mapOf("session_id" to "ses_1", "screen" to "") },
        policy = policy,
        transport = transport,
        makeId = { "e${++ids}" },
        now = { clock },
        scope = backgroundScope,
    )

    private fun body(index: Int = 0) = Json.parseToJsonElement(sent[index].first).jsonObject

    @Test
    fun theEnvelopeHasTheFixedShape() = runTest {
        val sink = sink()
        sink.track(AnalyticsRecord("paywall_shown", mapOf("source" to AnalyticsValue.Text("onboarding"), "nth" to AnalyticsValue.Count(2)), occurredAtMs = 1_799_999_999_000))
        val report = sink.flush()
        assertEquals(FlushReport(FlushReport.Status.Emptied, 1, 0, 0), report)
        assertEquals(
            """{"app":"gohobi","app_version":"1.2.0","build":"45","channel":"play","environment":"production","environment_reason":"play_store","install_id":"install-1","lang":"ja","region":"JP","schema_version":1,"sent_at":1800000000000,"uid":"u1","events":[{"id":"e1","name":"paywall_shown","occurred_at":1799999999000,"props":{"nth":2,"session_id":"ses_1","source":"onboarding"}}]}""",
            sent.single().first,
        )
        assertEquals(mapOf("Content-Type" to "application/json", "Authorization" to "Bearer t"), sent.single().second)
    }

    @Test
    fun eventsFromAnotherVersionGoInTheirOwnBatch() = runTest {
        val sink = sink()
        sink.track(AnalyticsRecord("a"))
        version = "1.3.0"
        sink.track(AnalyticsRecord("b"))
        sink.flush()
        assertEquals(listOf("1.2.0", "1.3.0"), sent.indices.map { body(it)["app_version"]!!.jsonPrimitive.content })
    }

    @Test
    fun aRetryLaterKeepsTheEventsAndWaitsForRetryAfter() = runTest {
        val sink = sink()
        sink.track(AnalyticsRecord("a"))
        answers += BatchResponse(503, "120")
        val report = sink.flush()
        assertEquals(FlushReport(FlushReport.Status.Deferred(clock + 120_000), 0, 0, 1), report)
        assertEquals(FlushReport.Status.Throttled(clock + 120_000), sink.flush(ignoringInterval = true).status)
        clock += 120_000
        assertEquals(FlushReport(FlushReport.Status.Emptied, 1, 0, 0), sink.flush())
    }

    @Test
    fun aRejectedBatchIsDropped() = runTest {
        val sink = sink()
        sink.track(AnalyticsRecord("a"))
        answers += BatchResponse(400)
        assertEquals(FlushReport(FlushReport.Status.Emptied, 0, 1, 0), sink.flush())
    }

    @Test
    fun aFailedSendIsKeptForTheNextFlush() = runTest {
        val failing = BatchTransport { _, _, _ -> error("offline") }
        val sink = AnalyticsBatchSink(
            app = "gohobi", endpoint = "https://x", directory = directory,
            context = { EnvelopeContext("i", "1", "1", AppEnvironment(AppEnvironment.Reason.DEBUGGABLE), "en", "US") },
            transport = failing, now = { clock }, scope = backgroundScope,
        )
        sink.track(AnalyticsRecord("a"))
        assertEquals(FlushReport(FlushReport.Status.Deferred(clock + 60_000), 0, 0, 1), sink.flush())
    }

    @Test
    fun eventsSurviveARestartAndOldOnesAreDroppedPastCapacity() = runTest {
        val first = sink(BatchPolicy(capacity = 2))
        first.track(AnalyticsRecord("a"))
        first.track(AnalyticsRecord("b"))
        first.track(AnalyticsRecord("c"))
        first.save()
        assertTrue(File(directory, "events.json").exists())
        assertFalse(File(directory, "events.json.tmp").exists())
        val second = sink(BatchPolicy(capacity = 2))
        assertEquals(2, second.pendingCount)
        second.flush()
        assertEquals(listOf("b", "c"), body()["events"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content })
        assertFalse(File(directory, "events.json").exists())
    }

    @Test
    fun aBatchStopsAtTheByteLimitAndAnOversizedEventIsDiscarded() = runTest {
        val sink = sink(BatchPolicy(maxBytes = 400))
        sink.track(AnalyticsRecord("huge", mapOf("text" to AnalyticsValue.Text("x".repeat(500)))))
        sink.track(AnalyticsRecord("a"))
        sink.track(AnalyticsRecord("b"))
        val report = sink.flush()
        assertEquals(1, report.discarded)
        assertEquals(2, report.delivered)
        assertTrue(sent.all { it.first.toByteArray().size <= 400 })
    }

    @Test
    fun theThresholdStartsAFlushByItself() = runTest {
        val sink = sink(BatchPolicy(flushThreshold = 2))
        sink.track(AnalyticsRecord("a"))
        sink.track(AnalyticsRecord("b"))
        testScheduler.runCurrent()
        assertEquals(1, sent.size)
        assertEquals(0, sink.pendingCount)
    }

    @Test
    fun valuesKeepTheirTypes() = runTest {
        val sink = sink(uid = null)
        sink.track(AnalyticsRecord("a", mapOf("f" to AnalyticsValue.Flag(true), "n" to AnalyticsValue.Number(1.5))))
        sink.flush()
        val props = body()["events"]!!.jsonArray.single().jsonObject["props"]!!.jsonObject
        assertEquals(JsonPrimitive(true), props["f"])
        assertEquals(JsonPrimitive(1.5), props["n"])
        assertFalse("uid" in body())
    }

    @Test
    fun languageTagsFollowTheEnvelope() {
        assertEquals("ja", EnvelopeContext.languageTag(Locale.JAPAN))
        assertEquals("zh-Hans", EnvelopeContext.languageTag(Locale.SIMPLIFIED_CHINESE))
        assertEquals("zh-Hant", EnvelopeContext.languageTag(Locale.TRADITIONAL_CHINESE))
        assertEquals("zh-Hant", EnvelopeContext.languageTag(Locale.forLanguageTag("zh-Hant-CN")))
        assertEquals("sr-Latn", EnvelopeContext.languageTag(Locale.forLanguageTag("sr-Latn-RS")))
    }
}

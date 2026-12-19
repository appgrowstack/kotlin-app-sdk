package com.appgrowstack.analytics

import com.appgrowstack.environment.AppEnvironment
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class EnvelopeDebugTest {
    @Test
    fun eventsSentWhileOverridingCarryContextDebugInTheirOwnBatch() = runTest {
        val bodies = mutableListOf<String>()
        var debug: EnvelopeDebug? = null
        val sink = AnalyticsBatchSink(
            app = "kotoakari",
            endpoint = "https://example.app/v1/events",
            directory = Files.createTempDirectory("envelope-debug").toFile(),
            context = { EnvelopeContext("8c1f", "1.2.0", "45", AppEnvironment(AppEnvironment.Reason.PLAY_TEST), "ja", "JP") },
            debug = { debug },
            policy = BatchPolicy(minimumIntervalMs = 0),
            transport = { _, body, _ -> bodies += body.toString(Charsets.UTF_8); BatchResponse(200) },
            scope = backgroundScope,
        )
        sink.track(AnalyticsRecord("app_opened"))
        debug = EnvelopeDebug(listOf("entitlement", "clock"), 259_200)
        sink.track(AnalyticsRecord("paywall_shown"))
        sink.flush(ignoringInterval = true)
        val first = Json.parseToJsonElement(bodies[0]).jsonObject
        assertFalse("context" in first)
        assertEquals(1, first.getValue("events").jsonArray.size)
        sink.flush(ignoringInterval = true)
        val second = Json.parseToJsonElement(bodies[1]).jsonObject
        assertEquals("""{"debug":{"clock_offset_s":259200,"overrides":["entitlement","clock"]}}""", second.getValue("context").toString())
    }
}

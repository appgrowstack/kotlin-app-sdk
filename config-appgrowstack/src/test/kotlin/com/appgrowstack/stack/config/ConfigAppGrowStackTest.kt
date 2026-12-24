package com.appgrowstack.stack.config

import com.appgrowstack.stack.MemoryAppGrowStackStorage
import com.appgrowstack.environment.AppEnvironment

import com.appgrowstack.config.ConfigEvent
import com.appgrowstack.config.ConfigFetchResult
import com.appgrowstack.config.ConfigFlagType
import com.appgrowstack.config.InMemoryConfigStorage
import com.appgrowstack.rules.SigningKey
import com.appgrowstack.config.ConfigSdk
import com.appgrowstack.config.ConfigSetFetchFailure
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackServer
import com.appgrowstack.stack.AppGrowStackHttp
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.AppGrowStackResponse
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigAppGrowStackTest {
    private val clientPattern = Regex("""^(ios|android)/\d+\.\d+(\.\d+)?/[a-z][a-z0-9-]{1,40}/\d+\.\d+\.\d+(-[0-9A-Za-z.-]+)?$""")

    private val app = AppGrowStackApp(version = "2.1.0", build = "21", environment = AppEnvironment(AppEnvironment.Reason.PLAY_STORE), lang = "ja", region = "JP")

    private fun stack(http: AppGrowStackHttp, clock: Clock = Clock.systemUTC(), firstSeenAt: Instant? = null) =
        AppGrowStack("pk_KUdMabcdefghijklmnopqrst", emptyList(), AppGrowStackServer.Production, "A1", firstSeenAt = firstSeenAt, app = app, clock = clock, http = http, storage = MemoryAppGrowStackStorage())

    @Test
    fun fetchesTheSetWithTheETagAndTheClientHeader() = runTest {
        val sent = mutableListOf<AppGrowStackRequest>()
        val answers = ArrayDeque(listOf(
            AppGrowStackResponse(200, """{"version":4}""".toByteArray(), mapOf("etag" to "\"v4\"")),
            AppGrowStackResponse(304, ByteArray(0)),
        ))
        val source = stack({ sent += it; answers.removeFirst() }).configSource()
        assertEquals(ConfigFetchResult.Fetched("""{"version":4}""", "\"v4\""), source.fetch(null))
        assertEquals(ConfigFetchResult.NotModified, source.fetch("\"v4\""))

        val first = sent[0]
        assertEquals("GET", first.method)
        assertEquals("https://api.appgrowstack.com/v1/config/sets/pk_KUdMabcdefghijklmnopqrst", first.url)
        assertNull(first.headers["Authorization"])
        assertNull(first.headers["If-None-Match"])
        val client = first.headers.getValue("AppGrowStack-Client")
        assertEquals("android/2.1.0/kotlin-app-config/${ConfigSdk.VERSION}", client)
        assertTrue(clientPattern.matches(client))
        assertEquals("\"v4\"", sent[1].headers["If-None-Match"])
    }

    @Test
    fun otherStatusesThrow() = runTest {
        val source = stack({ AppGrowStackResponse(503, ByteArray(0)) }).configSource()
        assertEquals(503, assertFailsWith<ConfigSetFetchFailure> { source.fetch("\"v4\"") }.status)
    }

    @Test
    fun deviceFactsComeFromTheStack() {
        val now = Instant.parse("2026-12-10T00:00:00Z")
        val facts = stack({ error("no network") }, Clock.fixed(now, ZoneOffset.UTC), firstSeenAt = Instant.parse("2026-12-06T23:59:00Z")).configFacts()
        assertEquals(JsonPrimitive("android"), facts["platform"])
        assertEquals(JsonPrimitive("play"), facts["channel"])
        assertEquals(JsonPrimitive("JP"), facts["region"])
        assertEquals(JsonPrimitive(4L), facts["days_since_first_seen"])
    }

    @Test
    fun theAssignmentComesFromTheStack() {
        val withId = AppGrowStack("pk_x", emptyList(), installId = "AB", app = app, deviceId = "9774d56d682e549c", storage = MemoryAppGrowStackStorage()).configAssignment()
        assertEquals(com.appgrowstack.experiment.Assignment("9774d56d682e549c", com.appgrowstack.experiment.AssignmentSource.ANDROID_ID), withId)
        val without = AppGrowStack("pk_x", emptyList(), installId = "AB", app = app, storage = MemoryAppGrowStackStorage()).configAssignment()
        assertEquals(com.appgrowstack.experiment.AssignmentSource.INSTALL_ID, without.source)
        assertEquals("ab", without.id)
    }

    @Test
    fun startConfigReadsWithTheStacksFactsSegmentsAndKeys() = runTest {
        val set = """{"schema_version":1,"project":"p","version":4,"flags":{"tip":{"type":"string","default":"plain","rules":[
            {"when":{"all":[{"segment":"power"},{"fact":"lang","eq":"ja"},{"fact":"plan","eq":"free"}]},"value":"power"}]}}}"""
        val recorded = mutableListOf<ConfigEvent>()
        val stack = AppGrowStack(
            "pk_x", listOf(SigningKey("k1", ByteArray(32) { 7 })), installId = "A1", app = app, http = { AppGrowStackResponse(200, set.toByteArray()) },
            storage = MemoryAppGrowStackStorage(me = """{"segments":{"value":{"ids":["power"],"computed_at":1},"read_at":1}}"""),
        )
        val config = stack.startConfig(InMemoryConfigStorage(), { recorded += it }, bundled = { set }, facts = { mapOf("plan" to JsonPrimitive("free")) })
        assertEquals(JsonPrimitive("power"), config.read("tip", ConfigFlagType.STRING, JsonPrimitive("")).value)
        assertFalse(config.refresh())
        assertEquals(JsonPrimitive("bad_signature"), recorded.single().params["reason"])
    }
}

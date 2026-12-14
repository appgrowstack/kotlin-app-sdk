package com.appgrowstack.stack.media

import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.media.MediaCatalogFetch
import com.appgrowstack.media.MediaHash
import com.appgrowstack.media.MediaLibrary
import com.appgrowstack.media.MediaPrivateUrlError
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.AppGrowStackResponse
import com.appgrowstack.stack.MemoryAppGrowStackStorage
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MediaAppGrowStackTest {
    private val app = AppGrowStackApp(version = "2.4.0", build = "240", environment = AppEnvironment(AppEnvironment.Reason.SIMULATOR), lang = "ja")
    private val catalog = """{"schema_version":1,"project":"demo","version":2,"stage":"sandbox","base_url":"https://media.appgrowstack.com/demo/","media":{}}"""

    private fun stack(signingKeys: List<String> = emptyList(), answer: (AppGrowStackRequest) -> AppGrowStackResponse) =
        AppGrowStack("pk_KUdMabcdefghijklmnopqrst", installId = "a1", app = app, http = { answer(it) }, storage = MemoryAppGrowStackStorage(), signingKeys = signingKeys)

    @Test
    fun fetchesTheCatalogWithTheETagTheEnvironmentAndTheCountry() = runTest {
        val sent = mutableListOf<AppGrowStackRequest>()
        val answers = ArrayDeque(listOf(
            AppGrowStackResponse(200, catalog.toByteArray(), mapOf("etag" to "\"v2-sandbox\"", "appgrowstack-country" to "jp")),
            AppGrowStackResponse(304, ByteArray(0), mapOf("appgrowstack-country" to "XX")),
        ))
        val source = stack { sent += it; answers.removeFirst() }.mediaSource()
        assertEquals(MediaCatalogFetch.Fetched(catalog, "\"v2-sandbox\"", "JP"), source.fetch(null))
        assertEquals(MediaCatalogFetch.NotModified(null), source.fetch("\"v2-sandbox\""))
        val first = sent[0]
        assertEquals("https://api.appgrowstack.com/v1/media/catalogs/pk_KUdMabcdefghijklmnopqrst", first.url)
        assertNull(first.headers["Authorization"])
        assertEquals("sandbox/simulator", first.headers["AppGrowStack-Environment"])
        assertTrue(first.headers.getValue("AppGrowStack-Client").startsWith("android/2.4.0/kotlin-app-media/"))
        assertEquals("\"v2-sandbox\"", sent[1].headers["If-None-Match"])
    }

    @Test
    fun aCatalogWithoutAValidSignatureIsRefused() = runTest {
        val key = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 7 })
        val source = stack(listOf(key)) { AppGrowStackResponse(200, catalog.toByteArray()) }.mediaSource()
        assertFailsWith<MediaCatalogSignatureFailure> { source.fetch(null) }
    }

    @Test
    fun otherStatusesThrow() = runTest {
        val source = stack { AppGrowStackResponse(503, ByteArray(0)) }.mediaSource()
        assertEquals(503, assertFailsWith<MediaCatalogFetchFailure> { source.fetch(null) }.status)
    }

    @Test
    fun privateUrlsSendTheUserTokenInChunksOfFifty() = runTest {
        val shas = (0 until 51).map { "%064x".format(it) }
        val sent = mutableListOf<AppGrowStackRequest>()
        val grant = stack { request ->
            sent += request
            val items = Json.parseToJsonElement(request.body!!.toString(Charsets.UTF_8)).jsonObject.getValue("items").jsonArray.map { it.toString().trim('"') }
            val urls = items.joinToString(",") { "\"$it\":\"https://api.appgrowstack.com/v1/media/private/pk/$it?until=1&sig=ab\"" }
            val until = if (sent.size == 1) 1_800_000_900_000 else 1_800_000_800_000
            AppGrowStackResponse(200, """{"urls":{$urls},"until":$until}""".toByteArray())
        }.mediaPrivateUrls { "ut_1" }.urls(shas)
        assertEquals(51, grant.urls.size)
        assertEquals(1_800_000_800_000, grant.untilMs)
        assertEquals(2, sent.size)
        assertEquals("POST", sent[0].method)
        assertTrue(sent[0].url.endsWith("/v1/media/private-urls"))
        assertEquals("ut_1", sent[0].headers["AppGrowStack-User"])
        assertEquals("Bearer pk_KUdMabcdefghijklmnopqrst", sent[0].headers["Authorization"])
    }

    @Test
    fun privateUrlsWithoutATokenOrEntitlementAreRefused() = runTest {
        assertFailsWith<MediaPrivateUrlError.NotEntitled> { stack { error("not called") }.mediaPrivateUrls { null }.urls(listOf("a")) }
        assertFailsWith<MediaPrivateUrlError.NotEntitled> {
            stack { AppGrowStackResponse(403, """{"error":"media_not_entitled"}""".toByteArray()) }.mediaPrivateUrls { "ut_1" }.urls(listOf("a"))
        }
    }

    @Test
    fun startMediaInstallsTheLibraryAndDownloadsWithoutTheKey() = runTest {
        val file = "hero".toByteArray()
        val sha = MediaHash.sha256(file)
        val body = """{"schema_version":1,"project":"demo","version":5,"stage":"production","base_url":"https://media.appgrowstack.com/demo/","media":{"home.hero":{"kind":"image","access":"public","prefetch":true,"variants":[{"files":[{"sha256":"$sha","type":"image/webp","bytes":4,"width":686}]}]}}}"""
        val sent = mutableListOf<AppGrowStackRequest>()
        val answers = ArrayDeque(listOf(AppGrowStackResponse(200, body.toByteArray(), mapOf("etag" to "\"v5-production\"")), AppGrowStackResponse(200, file)))
        val root = Files.createTempDirectory("media-connector").toFile()
        val media = stack { sent += it; answers.removeFirst() }.startMedia(cacheDir = root.resolve("cache"), filesDir = root.resolve("files"), avif = false, record = {})
        assertSame(MediaLibrary.current, media)
        assertTrue(media.refresh())
        assertEquals(2, sent.size)
        assertEquals("https://media.appgrowstack.com/demo/$sha.webp", sent[1].url)
        assertNull(sent[1].headers["Authorization"])
        assertEquals("$sha.webp", media.cachedFile("home.hero")?.name)
        assertTrue(root.resolve("cache/appgrowstack-media/$sha.webp").isFile)
        assertTrue(root.resolve("files/appgrowstack-media/catalog.json").isFile)
    }
}

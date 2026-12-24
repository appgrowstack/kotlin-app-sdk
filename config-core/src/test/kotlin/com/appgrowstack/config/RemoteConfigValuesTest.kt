package com.appgrowstack.config

import com.appgrowstack.config.testing.FakeConfigSetSource
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import com.appgrowstack.experiment.Assignment
import com.appgrowstack.experiment.AssignmentSource
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RemoteConfigValuesTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-10T03:00:00Z"), ZoneOffset.UTC)
    private val facts = mapOf("platform" to JsonPrimitive("android"), "lang" to JsonPrimitive("ja"))

    private fun set(version: Int, headline: String) = """
        {"schema_version":1,"project":"reading-memory","version":$version,"published_at":1,"flags":{
          "paywall_headline":{"type":"string","default":"$headline","rules":[{"when":{"fact":"lang","eq":"en"},"value":"Keep every book"}]},
          "max_free_books":{"type":"int","default":5},
          "paywall_bullets":{"type":"json","default":["a","b"]}
        }}
    """.trimIndent()


    @Test
    fun readsGiveTheAppDefaultUntilStart() {
        val config = RemoteConfigValues(source = BundledConfigSetSource { set(1, "x") }, assignment = { Assignment("p", AssignmentSource.ANDROID_ID) }, facts = { facts })
        assertEquals("app", config.string("paywall_headline", "app"))
        assertEquals(0, config.setVersion)
    }

    @Test
    fun theBundledSetIsUsedFirstAndAFetchedSetFromTheNextLaunch() = runTest {
        val storage = InMemoryConfigStorage()
        val events = mutableListOf<ConfigEvent>()
        val source = FakeConfigSetSource(ConfigFetchResult.Fetched(set(2, "new"), "\"v2\""), ConfigFetchResult.NotModified)
        val launch1 = RemoteConfigValues(source, storage, bundled = { set(1, "bundled") }, assignment = { Assignment("p", AssignmentSource.ANDROID_ID) }, facts = { facts }, clock = clock, record = { events += it })
        launch1.start()
        assertEquals("bundled", launch1.string("paywall_headline", "app"))
        assertTrue(launch1.refresh())
        assertEquals("bundled", launch1.string("paywall_headline", "app"))
        assertFalse(launch1.refresh())
        assertEquals(listOf(null, "\"v2\""), source.asked)

        val launch2 = RemoteConfigValues(source, storage, bundled = { set(1, "bundled") }, assignment = { Assignment("p", AssignmentSource.ANDROID_ID) }, facts = { facts }, clock = clock)
        launch2.start()
        assertEquals(2, launch2.setVersion)
        assertEquals("new", launch2.string("paywall_headline", "app"))
        assertEquals(5L, launch2.int("max_free_books", 1))
        assertEquals(JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b"))), launch2.json("paywall_bullets", JsonArray(emptyList())))
        assertEquals(true, launch1.bool("max_free_books", true))
        assertEquals(1, events.count { it.name == ConfigSession.REJECTED })
    }

    @Test
    fun aBrokenFetchedSetIsNotStored() = runTest {
        val storage = InMemoryConfigStorage(set(1, "kept") to "\"v1\"")
        val config = RemoteConfigValues(FakeConfigSetSource(ConfigFetchResult.Fetched("{not json", "\"v9\"")), storage, assignment = { Assignment("p", AssignmentSource.ANDROID_ID) }, facts = { facts })
        assertFalse(config.refresh())
        assertEquals("\"v1\"", storage.load()!!.second)
    }

    @Test
    fun theBundledSourceGivesItsTextOnce() = runTest {
        val bundled = BundledConfigSetSource { set(1, "x") }
        val first = bundled.fetch(null) as ConfigFetchResult.Bundled
        assertEquals(bundled.etag, first.etag)
        assertEquals(ConfigFetchResult.NotModified, bundled.fetch(bundled.etag))
    }
}

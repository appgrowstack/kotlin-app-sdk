package com.appgrowstack.media

import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaLibraryTest {
    private val base = "https://media.example.com/demo/"
    private val clock = Clock.fixed(Instant.ofEpochSecond(1_800_000_000), ZoneOffset.UTC)
    private val directory: File = Files.createTempDirectory("media-tests").toFile()
    private val small = "small".toByteArray()
    private val large = "large".toByteArray()
    private val smallSha = MediaHash.sha256(small)
    private val largeSha = MediaHash.sha256(large)

    private class Source(vararg answers: MediaCatalogFetch) : MediaCatalogSource {
        val queue = ArrayDeque(answers.toList())
        val etags = mutableListOf<String?>()
        override suspend fun fetch(etag: String?): MediaCatalogFetch {
            etags += etag
            return queue.removeFirstOrNull() ?: throw java.io.IOException("offline")
        }
    }

    private class Downloader(val bodies: Map<String, ByteArray> = emptyMap()) : MediaDownloader {
        val requested = mutableListOf<String>()
        override suspend fun download(url: String): ByteArray {
            requested += url
            return bodies[url] ?: throw MediaDownloadFailure(404)
        }
    }

    private fun catalog(version: Int, media: String): String =
        """{"schema_version":1,"project":"demo","version":$version,"stage":"production","base_url":"$base","media":{$media}}"""

    private fun image(key: String, files: List<Pair<String, Int>>, prefetch: Boolean = true, `when`: String? = null, type: String = "image/avif"): String {
        val list = files.joinToString(",") { (sha, width) -> """{"sha256":"$sha","type":"$type","bytes":10,"width":$width,"height":${width / 2}}""" }
        val condition = `when`?.let { "\"when\":$it," } ?: ""
        return """"$key":{"kind":"image","access":"public","prefetch":$prefetch,"variants":[{$condition"files":[$list]}]}"""
    }

    private val heroCatalog get() = catalog(3, image("home.hero", listOf(smallSha to 686, largeSha to 1029)))

    private fun library(
        source: MediaCatalogSource,
        storage: MediaCatalogStorage = InMemoryMediaCatalogStorage(),
        downloader: MediaDownloader = Downloader(),
        privateUrls: MediaPrivateUrlSource? = null,
        recorded: MutableList<MediaFailure> = mutableListOf(),
    ) = MediaLibrary(source, storage, MediaFileStore(directory, 1_000_000, clock), downloader, privateUrls, clock,
        context = { MediaContext("ja", "android", scale = 2.0) }, record = { recorded += it })

    @Test
    fun theFirstFetchIsUsedAtOnceAndPrefetchesTheLargestFile() = runTest {
        val downloader = Downloader(mapOf("$base$largeSha.avif" to large))
        val storage = InMemoryMediaCatalogStorage()
        val media = library(Source(MediaCatalogFetch.Fetched(heroCatalog, "\"v3-production\"", "JP")), storage, downloader)
        assertNull(media.catalog)
        assertTrue(media.refresh())
        assertEquals(3, media.catalogVersion)
        assertEquals("JP", media.country)
        assertEquals("\"v3-production\"", storage.load()?.etag)
        assertEquals(listOf("$base$largeSha.avif"), downloader.requested)
        val file = media.file("home.hero", MediaKind.IMAGE, displayWidth = 343.0, scale = 2.0).file
        assertEquals("$largeSha.avif", file?.name)
        assertEquals(1, downloader.requested.size)
    }

    @Test
    fun aSavedCatalogStaysForThisLaunchAndTheNewOneWaits() = runTest {
        val storage = InMemoryMediaCatalogStorage(MediaSavedCatalog(catalog(1, ""), "\"v1\""))
        val source = Source(MediaCatalogFetch.Fetched(heroCatalog, "\"v3\"", "US"), MediaCatalogFetch.NotModified("JP"))
        val media = library(source, storage)
        assertTrue(media.refresh())
        assertEquals(1, media.catalogVersion)
        assertFalse(media.refresh())
        assertEquals<List<String?>>(listOf("\"v1\"", "\"v3\""), source.etags)
        assertEquals("JP", media.country)
        assertEquals(3, library(Source(), storage).catalogVersion)
    }

    @Test
    fun theFallbackReasonsAreRecordedOncePerLaunch() = runTest {
        val dark = MediaHash.sha256("dark".toByteArray())
        val text = catalog(4, image("home.hero", listOf(smallSha to 686), prefetch = false) + "," +
            image("home.dark_only", listOf(dark to 686), prefetch = false, `when` = """{"appearance":"dark"}"""))
        val recorded = mutableListOf<MediaFailure>()
        val media = library(Source(MediaCatalogFetch.Fetched(text, null, null)), recorded = recorded)
        media.refresh()
        assertEquals(MediaResult.Fallback(MediaFailureReason.UNKNOWN_KEY), media.file("home.missing"))
        assertEquals(MediaResult.Fallback(MediaFailureReason.UNKNOWN_KEY), media.file("home.missing"))
        assertEquals(MediaResult.Fallback(MediaFailureReason.KIND_MISMATCH), media.file("home.hero", MediaKind.LOTTIE))
        assertEquals(MediaResult.Fallback(MediaFailureReason.NO_VARIANT), media.file("home.dark_only", appearance = MediaAppearance.LIGHT))
        assertEquals(MediaResult.Fallback(MediaFailureReason.DOWNLOAD_FAILED), media.file("home.hero"))
        assertEquals(
            listOf(MediaFailureReason.UNKNOWN_KEY, MediaFailureReason.KIND_MISMATCH, MediaFailureReason.NO_VARIANT, MediaFailureReason.DOWNLOAD_FAILED),
            recorded.map { it.reason },
        )
        assertEquals("""{"key":"home.missing","reason":"unknown_key","catalog_version":4}""", recorded.first().params.toString())
    }

    @Test
    fun aFileWithTheWrongHashIsNotKept() = runTest {
        val text = catalog(1, image("home.hero", listOf(smallSha to 686), prefetch = false))
        val recorded = mutableListOf<MediaFailure>()
        val media = library(Source(MediaCatalogFetch.Fetched(text, null, null)), downloader = Downloader(mapOf("$base$smallSha.avif" to "tampered".toByteArray())), recorded = recorded)
        media.refresh()
        assertEquals(MediaResult.Fallback(MediaFailureReason.HASH_MISMATCH), media.file("home.hero"))
        assertNull(media.files.file("$smallSha.avif"))
        assertEquals(listOf(MediaFailureReason.HASH_MISMATCH), recorded.map { it.reason })
    }

    @Test
    fun premiumFilesUseTheSignedUrl() = runTest {
        val text = catalog(1, """"sound.rain":{"kind":"audio","access":"premium","prefetch":true,"variants":[{"files":[{"sha256":"$smallSha","type":"audio/mp4","bytes":5,"duration_ms":1000}]}]}""")
        val signed = "https://api.example.com/v1/media/private/pk/$smallSha?until=1&sig=ab"
        val asked = mutableListOf<List<String>>()
        val downloader = Downloader(mapOf(signed to small))
        val media = library(Source(MediaCatalogFetch.Fetched(text, null, null)), downloader = downloader,
            privateUrls = { items -> asked += items; MediaPrivateGrant(mapOf(smallSha to signed), 1_800_000_900_000) })
        media.refresh()
        assertTrue(asked.isEmpty())
        assertEquals("$smallSha.m4a", media.file("sound.rain", MediaKind.AUDIO).file?.name)
        assertEquals(listOf(listOf(smallSha)), asked)
        assertEquals(listOf(signed), downloader.requested)
    }

    @Test
    fun premiumFilesWithoutEntitlementFallBack() = runTest {
        val text = catalog(2, """"sound.rain":{"kind":"audio","access":"premium","prefetch":false,"variants":[{"files":[{"sha256":"$smallSha","type":"audio/mp4","bytes":5}]}]}""")
        val withoutToken = library(Source(MediaCatalogFetch.Fetched(text, null, null)))
        withoutToken.refresh()
        assertEquals(MediaResult.Fallback(MediaFailureReason.NOT_ENTITLED), withoutToken.file("sound.rain"))
        val refused = library(Source(MediaCatalogFetch.Fetched(text, null, null)), privateUrls = { throw MediaPrivateUrlError.NotEntitled() })
        refused.refresh()
        assertEquals(MediaResult.Fallback(MediaFailureReason.NOT_ENTITLED), refused.file("sound.rain"))
    }

    @Test
    fun theCacheDropsFilesOutsideTheCatalogFirst() {
        val store = MediaFileStore(directory, 10, clock)
        store.write(ByteArray(6), "kept.avif")
        store.write(ByteArray(6), "old.avif")
        assertEquals(listOf("old.avif"), store.sweep(setOf("kept.avif")))
        assertNotNull(store.file("kept.avif"))
        assertEquals(emptyList<String>(), store.sweep(emptySet()))
    }

    @Test
    fun aLargerCachedFileOfTheSameVariantIsReused() = runTest {
        val downloader = Downloader(mapOf("$base$largeSha.avif" to large))
        val media = library(Source(MediaCatalogFetch.Fetched(heroCatalog, null, null)), downloader = downloader)
        media.refresh()
        assertEquals("$largeSha.avif", media.cachedFile("home.hero", displayWidth = 300.0, scale = 2.0)?.name)
        assertEquals(1, downloader.requested.size)
    }
}

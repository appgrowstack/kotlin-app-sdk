package com.appgrowstack.campaign

import com.appgrowstack.rules.SetSignature
import com.appgrowstack.rules.SigningKey
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class BundledCampaignsTest {
    private val directory = Files.createTempDirectory("bundled").toFile()
    private val screens = RemoteScreenBundles(directory)

    @AfterTest
    fun clean() {
        directory.deleteRecursively()
    }

    private fun source(text: String?, keys: List<SigningKey> = emptyList()) = BundledCampaigns(keys, screens) { text }

    @Test
    fun theFileTheServerWritesGivesTheSignedSetAndItsScreens() = runTest {
        val text = requireNotNull(javaClass.getResource("/cases/paywall/bundle-file/ios.json")) { "run scripts/sync-cases.sh" }.readText()
        val source = source(text, SharedSigning.keys)
        val read = assertIs<CampaignFetchResult.Bundled>(source.fetch(null))
        assertTrue(SetSignature.verify(read.body, SharedSigning.keys))
        val pages = Json.parseToJsonElement(text).jsonObject.getValue("bundles").jsonObject.keys
        assertTrue(pages.isNotEmpty() && pages.all { screens.open(it) is RemoteScreenBundleOpen.Ready })
        assertEquals(CampaignFetchResult.NotModified, source.fetch(read.etag))
    }

    @Test
    fun aScreenThatDoesNotMatchItsHashIsLeftOut() = runTest {
        val sha = "f".repeat(64)
        source("""{"set":{"version":1},"bundles":{"$sha":"<html></html>"}}""").fetch(null)
        assertFalse(screens.has(sha))
    }

    @Test
    fun aFileThatCannotBeUsedSaysWhy() = runTest {
        suspend fun reason(text: String?, keys: List<SigningKey> = emptyList()) =
            assertFailsWith<BundledCampaigns.Unusable> { source(text, keys).fetch(null) }.reason
        assertEquals(BundledCampaigns.Reason.MISSING, reason(null))
        assertEquals(BundledCampaigns.Reason.MALFORMED, reason("{}"))
        assertEquals(
            BundledCampaigns.Reason.BAD_SIGNATURE,
            reason("""{"set":{"version":1},"bundles":{}}""", listOf(SigningKey("k1", ByteArray(32) { 7 }))),
        )
    }
}

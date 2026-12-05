package com.appgrowstack.campaign

import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class CampaignSdkTest {

    @Test
    fun bundledSetIsGivenOnceThenNotModified() = runTest {
        val json = """{"version":1,"campaigns":[]}"""
        var reads = 0
        val bundled = BundledCampaignSetFetcher { reads += 1; json }
        val etag = bundled.etag
        assertEquals(BundledCampaignSetFetcher { json }.etag, etag)
        assertNotEquals(BundledCampaignSetFetcher { "{}" }.etag, etag)
        assertEquals(CampaignFetchResult.Fetched(json, etag), bundled.fetch(null))
        assertEquals(CampaignFetchResult.Fetched(json, etag), bundled.fetch("\"v3\""))
        assertEquals(CampaignFetchResult.NotModified, bundled.fetch(etag))
        assertEquals(1, reads)
    }
}

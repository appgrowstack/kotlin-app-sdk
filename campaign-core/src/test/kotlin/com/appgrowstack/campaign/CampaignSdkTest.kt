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

    @Test
    fun requestReviewRunsTheAppsPromptAndCompletes() = runTest {
        var asked = 0
        val action = CampaignAction.requestReview { asked += 1 }
        assertEquals(CampaignAction.REQUEST_REVIEW, action.name)
        assertEquals(emptyMap(), action.arguments)
        val result = action.run(CampaignActionRequest("review-ask", 1, "habit_achieved", ObservedEvent("habit_achieved"), emptyMap()))
        assertEquals(CampaignActionResult.COMPLETED, result)
        assertEquals(1, asked)
    }
}

package com.appgrowstack.review

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ReviewTest {
    @Test
    fun aSecondAskWhileThePromptIsUpIsAbandoned() = runTest {
        val release = CompletableDeferred<Unit>()
        var shown = 0
        val requests = ReviewRequests {
            shown += 1
            release.await()
            ReviewAskOutcome.Requested
        }
        val first = async { requests.request() }
        testScheduler.runCurrent()
        assertEquals(ReviewAskOutcome.Abandoned(ReviewAbandonment.ALREADY_PENDING), requests.request())
        release.complete(Unit)
        assertEquals(ReviewAskOutcome.Requested, first.await())
        assertEquals(1, shown)
        assertEquals(ReviewAskOutcome.Requested, requests.request())
    }

    @Test
    fun aFailingPromptIsAbandoned() = runTest {
        assertEquals(ReviewAskOutcome.Abandoned(ReviewAbandonment.FAILED), ReviewRequests { error("play") }.request())
    }

    @Test
    fun theWriteReviewLinksOpenThePlayPage() {
        assertEquals("market://details?id=com.kyoichi.gohobi", WriteReviewLink.market("com.kyoichi.gohobi"))
        assertEquals("https://play.google.com/store/apps/details?id=com.kyoichi.gohobi", WriteReviewLink.web("com.kyoichi.gohobi"))
        assertFailsWith<IllegalArgumentException> { WriteReviewLink.market("bad id&x=1") }
    }
}

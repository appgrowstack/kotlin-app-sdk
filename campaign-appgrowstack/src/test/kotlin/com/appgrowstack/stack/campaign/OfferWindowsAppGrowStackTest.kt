package com.appgrowstack.stack.campaign

import com.appgrowstack.campaign.CampaignTimedOffer
import com.appgrowstack.campaign.OfferWindowState
import com.appgrowstack.campaign.OfferWindows
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.testing.FakePurchasing
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.AppGrowStackResponse
import com.appgrowstack.stack.AppGrowStackServer
import com.appgrowstack.stack.MemoryAppGrowStackStorage
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class OfferWindowsAppGrowStackTest {
    private val now = Instant.ofEpochMilli(1_800_000_000_000)
    private val catalog = PurchaseCatalog.parse(
        """{"entitlement":"premium","offerings":{"annual_offer":{"packages":[{"id":"annual","plan":"annual","android":{"product":"premium","base_plan":"annual"}}]}}}""",
    )!!
    private val sent = mutableListOf<AppGrowStackRequest>()

    private fun me(windows: String) =
        """{"unread":[],"segments":{"ids":[],"computed_at":1},"price":{"tier":null,"experiment":null},"entitlement":null,"offer_windows":$windows}"""

    private fun window(state: String, usedAt: String = "null") =
        """{"offer_id":"annual_first_year","started_at":1799999700000,"ends_at":1800000600000,"state":"$state","used_at":$usedAt}"""

    private fun answering(vararg answers: Pair<Int, String>): Pair<AppGrowStack, OfferWindows> {
        val queue = ArrayDeque(answers.toList())
        val stack = AppGrowStack(
            "pk_x", emptyList(), AppGrowStackServer.Staging, installId = "A1",
            app = AppGrowStackApp("3.3.0", "330", AppEnvironment(AppEnvironment.Reason.PLAY_STORE), "ja", "JP"),
            clock = Clock.fixed(now, ZoneOffset.UTC), storage = MemoryAppGrowStackStorage(),
            http = { request ->
                sent += request
                val (status, body) = queue.removeFirstOrNull() ?: (500 to "")
                AppGrowStackResponse(status, body.toByteArray())
            },
        )
        val windows = OfferWindows(
            server = AppGrowStackOfferWindowServer(stack), now = { now },
            offers = { listOf(CampaignTimedOffer("annual_first_year", "annual_offer", 15)) }, catalog = { catalog },
        )
        return stack to windows
    }

    private fun states(windows: OfferWindows) = windows.all.map { it.offerId to it.state }

    @Test
    fun theWindowsOfAReadMadeByAnotherCallerAreSeenAtOnce() = runTest {
        val (stack, windows) = answering(200 to me("[${window("open")}]"))
        assertTrue(windows.all.isEmpty())
        stack.me.refresh()
        assertEquals(OfferWindowState.OPEN, windows.state("annual_first_year"))
        assertEquals(1, sent.size)
    }

    @Test
    fun anUnreadPartKeepsTheWindows() = runTest {
        val (stack, windows) = answering(200 to me("[${window("open")}]"), 200 to me("null"))
        windows.sync()
        stack.me.refresh(force = true)
        windows.sync()
        assertEquals(listOf("annual_first_year" to OfferWindowState.OPEN), states(windows))
    }

    @Test
    fun anOldReadDoesNotReopenAUsedWindowOrDropAStartedOne() = runTest {
        val (stack, windows) = answering(
            200 to me("[]"), 200 to window("open"), 200 to window("used", usedAt = "1800000000000"), 200 to me("[${window("open")}]"),
        )
        windows.sync()
        windows.open("annual_first_year")
        assertEquals(listOf("annual_first_year" to OfferWindowState.OPEN), states(windows))
        windows.purchased(FakePurchasing.transaction("premium", originalId = "token1", basePlan = "annual"))
        assertEquals(listOf("annual_first_year" to OfferWindowState.USED), states(windows))
        stack.me.refresh(force = true)
        assertEquals(listOf("annual_first_year" to OfferWindowState.USED), states(windows))
        assertEquals(4, sent.size)
    }

    @Test
    fun clearingRemovesTheWindowsOfTheSavedAnswer() = runTest {
        val (_, windows) = answering(200 to me("[${window("open")}]"), 204 to "")
        windows.sync()
        assertTrue(windows.clear())
        assertTrue(windows.all.isEmpty())
        assertEquals(listOf("GET", "DELETE"), sent.map { it.method })
    }
}

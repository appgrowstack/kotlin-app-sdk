package com.appgrowstack.purchases.play

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayPlanChangeTest {
    private fun plan(id: String, period: String, installments: Int? = null, recurrence: Int = PlayPhase.INFINITE_RECURRING) = PlayOffer(
        id, null, emptyList(), "token-$id", listOf(PlayPhase("¥1", 1_000_000, "JPY", period, 0, recurrence)), installments,
    )

    private fun product(id: String, vararg plans: PlayOffer) = PlayProduct(id, subscription = true, offers = plans.toList())

    private fun owned(product: String, suspended: Boolean = false) =
        PlayPurchase(listOf(product), "old", PlayPurchase.PURCHASED, 0, acknowledged = true, suspended = suspended, renews = true)

    private val annual = plan("annual", "P1Y")
    private val monthly = plan("monthly", "P1M")
    private val installments = plan("installments", "P1M", installments = 12)

    @Test
    fun aLongerPlanIsPaidNowAndAShorterOneFromTheNextRenewal() {
        val both = product("premium", annual, monthly)
        val yearly = product("yearly", annual)
        val byMonth = product("by_month", monthly)
        val full = PlayReplacementMode.CHARGE_FULL_PRICE
        val later = PlayReplacementMode.WITHOUT_PRORATION
        assertEquals(PlayReplacement("old", "premium", full), PlayBillingRules.replacement(owned("premium"), both, "monthly", both, "annual"))
        assertEquals(PlayReplacement("old", "premium", later), PlayBillingRules.replacement(owned("premium"), both, "annual", both, "monthly"))
        assertEquals(PlayReplacement("old", "by_month", full), PlayBillingRules.replacement(owned("by_month"), byMonth, null, yearly, "annual"))
        assertEquals(PlayReplacement("old", "yearly", later), PlayBillingRules.replacement(owned("yearly"), yearly, null, byMonth, "monthly"))
        assertEquals(PlayReplacement("old", "retired", later), PlayBillingRules.replacement(owned("retired"), null, null, yearly, "annual"))
    }

    @Test
    fun aPlanPaidInInstallmentsIsReplacedLikeAMonthlyOne() {
        val committed = product("committed", installments)
        val yearly = product("yearly", annual)
        assertEquals(
            PlayReplacement("old", "committed", PlayReplacementMode.CHARGE_FULL_PRICE),
            PlayBillingRules.replacement(owned("committed"), committed, null, yearly, "annual"),
        )
        assertEquals(
            PlayReplacement("old", "yearly", PlayReplacementMode.WITHOUT_PRORATION),
            PlayBillingRules.replacement(owned("yearly"), yearly, null, committed, "installments"),
        )
    }

    @Test
    fun aSuspendedSubscriptionAndAPrepaidPlanArePaidNow() {
        val both = product("premium", annual, monthly)
        val prepaid = product("prepaid", plan("prepaid", "P1M", recurrence = PlayPhase.NON_RECURRING))
        assertEquals(PlayReplacementMode.CHARGE_FULL_PRICE, PlayBillingRules.replacement(owned("premium", suspended = true), both, null, both, "monthly")?.mode)
        assertEquals(PlayReplacementMode.CHARGE_FULL_PRICE, PlayBillingRules.replacement(owned("premium"), both, null, prepaid, "prepaid")?.mode)
    }

    @Test
    fun thePlanAlreadyOwnedIsBoughtWithoutAReplacementAndAnUnknownOneIsNeverPaidNow() {
        val both = product("premium", annual, monthly)
        assertNull(PlayBillingRules.replacement(owned("premium"), both, "annual", both, "annual"))
        assertNull(PlayBillingRules.replacement(owned("premium"), both, "monthly", both, "monthly"))
        for (wanted in listOf("annual", "monthly")) {
            val replacement = PlayBillingRules.replacement(owned("premium"), both, null, both, wanted)
            assertEquals(PlayReplacementMode.WITHOUT_PRORATION, replacement?.mode)
        }
    }

    @Test
    fun theOnlyPlanOfAProductIsBoughtAgainWithoutAReplacement() {
        val yearly = product("yearly", annual)
        assertNull(PlayBillingRules.replacement(owned("yearly"), yearly, null, yearly, "annual"))
    }

    @Test
    fun theAppOpensOnceUntilItLeavesTheScreen() {
        val count = AppOpeningCount()
        count.started()
        assertTrue(count.resumed())
        assertFalse(count.resumed())
        count.started()
        count.stopped(recreating = false)
        assertFalse(count.resumed())
        count.stopped(recreating = true)
        count.started()
        assertFalse(count.resumed())
        count.stopped(recreating = false)
        count.started()
        assertTrue(count.resumed())
    }
}

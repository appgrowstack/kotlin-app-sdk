package com.appgrowstack.campaign.android

import com.appgrowstack.purchases.PurchaseCommitment
import com.appgrowstack.purchases.PurchaseIntroOffer
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePaymentMode
import com.appgrowstack.purchases.PurchasePeriod
import com.appgrowstack.purchases.PurchasePeriodUnit
import com.appgrowstack.purchases.PurchasePlan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MinimalPaywallPlanTest {
    private val year = PurchasePeriod(PurchasePeriodUnit.YEAR, 1)
    private val month = PurchasePeriod(PurchasePeriodUnit.MONTH, 1)
    private val annual = PurchasePackage("annual", "premium", PurchasePlan.ANNUAL, "¥6,000", 6_000_000_000, "JPY", year)

    private fun ja(pkg: PurchasePackage) = MinimalPaywallPlan.of(pkg, MinimalPaywallText.JAPANESE)
    private fun en(pkg: PurchasePackage) = MinimalPaywallPlan.of(pkg, MinimalPaywallText.ENGLISH)

    private fun PurchasePackage.intro(price: String, period: PurchasePeriod, cycles: Int, mode: PurchasePaymentMode, eligible: Boolean = true) =
        copy(introOffer = PurchaseIntroOffer(price, period, period.count, cycles, mode, this.price), introEligible = eligible)

    @Test
    fun `a plan says its name, price, period and what is paid today`() {
        val plan = ja(annual.copy(displayName = "プレミアム"))
        assertEquals(listOf("プレミアム", "¥6,000 / 1年"), listOf(plan.name, plan.price))
        assertEquals(listOf("今日のお支払い：¥6,000"), plan.details)
        assertTrue(plan.renews)
        assertEquals("¥6,000 / 1 year", en(annual).price)
        assertEquals("¥6,000 / 3 months", en(annual.copy(period = month.copy(count = 3))).price)
    }

    @Test
    fun `an intro offer says the first period and the price after it`() {
        val trial = annual.intro("無料", PurchasePeriod(PurchasePeriodUnit.DAY, 7), 1, PurchasePaymentMode.FREE_TRIAL)
        assertEquals(listOf("最初の7日は無料、その後は¥6,000 / 1年", "今日のお支払い：無料"), ja(trial).details)
        val upFront = annual.intro("¥3,000", year, 1, PurchasePaymentMode.PAY_UP_FRONT)
        assertEquals(listOf("First 1 year: ¥3,000. Then ¥6,000 / 1 year.", "Due today: ¥3,000"), en(upFront).details)
        val monthly = annual.intro("¥300", month, 3, PurchasePaymentMode.PAY_AS_YOU_GO)
        assertEquals(listOf("最初の3か月は¥300 / 1か月、その後は¥6,000 / 1年", "今日のお支払い：¥300"), ja(monthly).details)
        val used = annual.intro("¥300", month, 3, PurchasePaymentMode.PAY_AS_YOU_GO, eligible = false)
        assertEquals(listOf("今日のお支払い：¥6,000"), ja(used).details)
    }

    @Test
    fun `a product bought once does not renew`() {
        val lifetime = ja(annual.copy(plan = PurchasePlan.LIFETIME, period = null))
        assertEquals(listOf("買い切り", "¥6,000"), listOf(lifetime.name, lifetime.price))
        assertEquals(listOf("1回だけのお支払い", "今日のお支払い：¥6,000"), lifetime.details)
        assertFalse(lifetime.renews)
        val pass = en(annual.copy(plan = PurchasePlan.PASS, period = null, passLength = PurchasePeriod(PurchasePeriodUnit.DAY, 30)))
        assertEquals("¥6,000 / 30 days", pass.price)
        assertFalse(pass.renews)
    }

    @Test
    fun `monthly payments of a yearly plan say the total`() {
        val plan = ja(annual.copy(price = "¥600", period = month, commitment = PurchaseCommitment("annual", "¥600", 600_000_000, 12, "¥7,200")))
        assertEquals("¥600 / 1か月", plan.price)
        assertEquals(listOf("12回払い、合計¥7,200", "今日のお支払い：¥600"), plan.details)
    }

    @Test
    fun `a discount after the free days is said too`() {
        val discount = PurchaseIntroOffer("¥300", month, 1, 3, PurchasePaymentMode.PAY_AS_YOU_GO, "¥6,000")
        val trial = PurchaseIntroOffer("¥0", PurchasePeriod(PurchasePeriodUnit.DAY, 7), 7, 1, PurchasePaymentMode.FREE_TRIAL, "¥6,000", next = discount)
        val both = annual.copy(introOffer = trial, introEligible = true)
        assertEquals(listOf("最初の7日は無料、その後は¥300 / 1か月（3か月）、次に¥6,000 / 1年", "今日のお支払い：¥0"), ja(both).details)
        assertEquals("First 7 days: free. Then ¥300 / 1 month for 3 months, then ¥6,000 / 1 year.", en(both).details.first())
    }

    @Test
    fun `a prepaid plan does not renew`() {
        val prepaid = ja(annual.copy(prepaid = true))
        assertFalse(prepaid.renews)
        assertEquals("¥6,000 / 1年", prepaid.price)
        assertEquals(listOf("1回だけのお支払い", "今日のお支払い：¥6,000"), prepaid.details)
    }

    @Test
    fun `a trial before monthly payments keeps the total`() {
        val commitment = PurchaseCommitment("annual", "¥600", 600_000_000, 12, "¥7,200")
        val trial = annual.copy(price = "¥600", period = month, commitment = commitment)
            .intro("¥0", PurchasePeriod(PurchasePeriodUnit.DAY, 7), 1, PurchasePaymentMode.FREE_TRIAL)
        assertEquals(listOf("最初の7日は無料、その後は¥600 / 1か月", "12回払い、合計¥7,200", "今日のお支払い：¥0"), ja(trial).details)
    }

    @Test
    fun `a store without a name gets the name of the plan`() {
        for (name in listOf(null, "", " ")) assertEquals("年額プラン", ja(annual.copy(displayName = name)).name)
    }
}

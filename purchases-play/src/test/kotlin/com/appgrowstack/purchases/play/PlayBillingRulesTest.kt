package com.appgrowstack.purchases.play

import com.appgrowstack.purchases.PurchaseAndroidProduct
import com.appgrowstack.purchases.PurchaseCatalogPackage
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOption
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePaymentMode
import com.appgrowstack.purchases.PurchasePeriod
import com.appgrowstack.purchases.PurchasePeriodUnit
import com.appgrowstack.purchases.PurchasePlan
import com.android.billingclient.api.BillingClient.BillingResponseCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayBillingRulesTest {
    private fun phase(micros: Long, period: String = "P1Y", cycles: Int = 0, recurrence: Int = PlayPhase.INFINITE_RECURRING) =
        PlayPhase("¥${micros / 1_000_000}", micros, "JPY", period, cycles, recurrence)

    private val full = phase(6_000_000_000)
    private val product = PlayProduct(
        productId = "premium",
        subscription = true,
        offers = listOf(
            PlayOffer("annual", null, listOf("plan"), "base", listOf(full)),
            PlayOffer("annual", "trial", listOf("plan"), "trial", listOf(phase(0, "P1W", 1, PlayPhase.FINITE_RECURRING), full)),
            PlayOffer("annual", "intro", listOf("plan"), "intro", listOf(phase(3_000_000_000, "P1Y", 1, PlayPhase.FINITE_RECURRING), full)),
            PlayOffer("annual", "winback", listOf("plan", "annual_first_year"), "tagged", listOf(phase(0, "P1M", 1, PlayPhase.FINITE_RECURRING), full)),
            PlayOffer("monthly", null, emptyList(), "monthly-base", listOf(phase(800_000_000, "P1M"))),
        ),
    )

    @Test
    fun theDefaultOfferIsTheCheapestUntaggedOfferThenTheBasePlan() {
        assertEquals("trial", PlayBillingRules.offer(product, "annual", null)!!.token)
        assertEquals("monthly-base", PlayBillingRules.offer(product, "monthly", null)!!.token)
        assertNull(PlayBillingRules.offer(product, "weekly", null))
    }

    @Test
    fun aTaggedOfferIsUsedWhenAskedAndBaseTagsDoNotCount() {
        assertEquals("tagged", PlayBillingRules.offer(product, "annual", PurchaseOption.PlayOffer("annual_first_year"))!!.token)
        assertEquals("trial", PlayBillingRules.offer(product, "annual", PurchaseOption.PlayOffer("missing"))!!.token)
        assertEquals(setOf("annual_first_year"), PlayBillingRules.ownTags(product, product.offers[3]))
    }

    @Test
    fun aPackageCarriesTheFullPriceAndTheDefaultIntroOffer() {
        val pkg = PlayBillingRules.pkg(PurchaseCatalogPackage("\$rc_annual", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("premium", "annual")), product)!!
        assertEquals("¥6000", pkg.price)
        assertEquals(6_000_000_000, pkg.priceAmountMicros)
        assertEquals(PurchasePeriod(PurchasePeriodUnit.YEAR, 1), pkg.period)
        assertEquals(PurchasePaymentMode.FREE_TRIAL, pkg.introOffer!!.paymentMode)
        assertEquals(PurchasePeriod(PurchasePeriodUnit.WEEK, 1), pkg.introOffer!!.period)
        assertEquals(true, pkg.introEligible)
        assertEquals("annual", pkg.basePlan)
        val monthly = PlayBillingRules.pkg(PurchaseCatalogPackage("\$rc_monthly", PurchasePlan.MONTHLY, android = PurchaseAndroidProduct("premium", "monthly")), product)!!
        assertNull(monthly.introOffer)
        assertEquals(false, monthly.introEligible)
        assertNull(PlayBillingRules.pkg(PurchaseCatalogPackage("x", PurchasePlan.WEEKLY, android = PurchaseAndroidProduct("premium", "weekly")), product))
    }

    @Test
    fun aPackageCarriesTheNameFromTheStore() {
        val annual = PurchaseCatalogPackage("\$rc_annual", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("premium", "annual"))
        assertEquals("Premium", PlayBillingRules.pkg(annual, product.copy(name = "Premium"))!!.displayName)
        val lifetime = PlayProduct("lifetime", subscription = false, oneTime = phase(12_000_000_000, "", 1, PlayPhase.NON_RECURRING), name = "Forever")
        assertEquals("Forever", PlayBillingRules.pkg(PurchaseCatalogPackage("lifetime", PurchasePlan.LIFETIME, android = PurchaseAndroidProduct("lifetime")), lifetime)!!.displayName)
    }

    @Test
    fun everyPhaseBeforeTheFullPriceIsKept() {
        val trial = PlayBillingRules.introOffer(
            listOf(phase(0, "P1W", 1, PlayPhase.FINITE_RECURRING), phase(300_000_000, "P1M", 3, PlayPhase.FINITE_RECURRING), full),
        )!!
        assertEquals(PurchasePaymentMode.FREE_TRIAL, trial.paymentMode)
        assertEquals("¥300", trial.next!!.price)
        assertEquals(3, trial.next!!.cycles)
        assertEquals("¥6000", trial.next!!.renewalPrice)
        assertNull(trial.next!!.next)
    }

    @Test
    fun aPrepaidPlanIsMarked() {
        val annual = PurchaseCatalogPackage("\$rc_annual", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("premium", "annual"))
        val prepaid = PlayProduct("premium", true, offers = listOf(PlayOffer("annual", null, emptyList(), "t", listOf(full.copy(recurrenceMode = PlayPhase.NON_RECURRING)))))
        assertEquals(true, PlayBillingRules.pkg(annual, prepaid)!!.prepaid)
        assertEquals(false, PlayBillingRules.pkg(annual, product)!!.prepaid)
    }

    @Test
    fun aOneTimeProductUsesItsPrice() {
        val lifetime = PlayProduct("lifetime", subscription = false, oneTime = phase(12_000_000_000, "", 1, PlayPhase.NON_RECURRING))
        val pkg = PlayBillingRules.pkg(PurchaseCatalogPackage("lifetime", PurchasePlan.LIFETIME, android = PurchaseAndroidProduct("lifetime")), lifetime)!!
        assertEquals(12_000_000_000, pkg.priceAmountMicros)
        assertNull(pkg.basePlan)
    }

    @Test
    fun introOffersReadThePaymentMode() {
        assertEquals(PurchasePaymentMode.PAY_UP_FRONT, PlayBillingRules.introOffer(listOf(phase(3_000_000_000, "P1Y", 1, PlayPhase.FINITE_RECURRING), full))!!.paymentMode)
        assertEquals(PurchasePaymentMode.PAY_AS_YOU_GO, PlayBillingRules.introOffer(listOf(phase(100_000_000, "P1M", 3, PlayPhase.FINITE_RECURRING), full))!!.paymentMode)
        assertNull(PlayBillingRules.introOffer(listOf(full)))
        assertNull(PlayBillingRules.introOffer(listOf(phase(0, "P1W", 1, PlayPhase.FINITE_RECURRING), phase(1, "P1Y", 1, PlayPhase.FINITE_RECURRING))))
    }

    @Test
    fun billingCodesMatchThePlayConstants() {
        assertEquals(BillingResponseCode.OK, PlayBillingRules.OK)
        assertEquals(BillingResponseCode.USER_CANCELED, PlayBillingRules.USER_CANCELED)
        assertEquals(BillingResponseCode.ITEM_ALREADY_OWNED, PlayBillingRules.ITEM_ALREADY_OWNED)
        assertEquals(BillingResponseCode.NETWORK_ERROR, PlayBillingRules.NETWORK_ERROR)
        assertEquals(BillingResponseCode.SERVICE_DISCONNECTED, PlayBillingRules.SERVICE_DISCONNECTED)
        assertEquals(BillingResponseCode.FEATURE_NOT_SUPPORTED, PlayBillingRules.FEATURE_NOT_SUPPORTED)
        assertEquals(BillingResponseCode.BILLING_UNAVAILABLE, PlayBillingRules.BILLING_UNAVAILABLE)
        assertEquals(BillingResponseCode.ITEM_UNAVAILABLE, PlayBillingRules.ITEM_UNAVAILABLE)
    }

    @Test
    fun billingCodesBecomeOutcomes() {
        assertNull(PlayBillingRules.launchOutcome(PlayBillingRules.OK))
        assertEquals(PurchaseOutcome.Cancelled, PlayBillingRules.launchOutcome(PlayBillingRules.USER_CANCELED))
        assertEquals(PurchaseOutcome.Failed(PurchaseFailure.AlreadyOwned), PlayBillingRules.launchOutcome(PlayBillingRules.ITEM_ALREADY_OWNED))
        assertEquals(PurchaseFailure.Network, PlayBillingRules.failure(PlayBillingRules.SERVICE_UNAVAILABLE))
        assertEquals(PurchaseFailure.StoreUnavailable, PlayBillingRules.failure(PlayBillingRules.BILLING_UNAVAILABLE))
        assertEquals(PurchaseFailure.ProductNotFound, PlayBillingRules.failure(PlayBillingRules.ITEM_UNAVAILABLE))
        assertEquals(PurchaseFailure.NotAllowed, PlayBillingRules.failure(PlayBillingRules.FEATURE_NOT_SUPPORTED))
        assertEquals(PurchaseFailure.Store("developer_error"), PlayBillingRules.failure(PlayBillingRules.DEVELOPER_ERROR))
    }

    @Test
    fun purchasesBecomeTransactionsWithTheTokenAsTheOriginalId() {
        val tx = PlayBillingRules.transaction(PlayPurchase(listOf("premium"), "tok", PlayPurchase.PURCHASED, 1_700_000_000_000, true), basePlan = "annual")
        assertEquals("tok", tx.originalId)
        assertEquals("tok", tx.signed)
        assertEquals("premium", tx.productId)
        assertEquals("annual", tx.basePlan)
    }
}

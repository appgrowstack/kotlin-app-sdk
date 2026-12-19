package com.appgrowstack.purchases.revenuecat

import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseCatalogPackage
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePaymentMode
import com.appgrowstack.purchases.PurchasePlan
import com.revenuecat.purchases.PackageType
import com.revenuecat.purchases.PurchasesErrorCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RevenueCatRulesTest {
    @Test
    fun anOfferingThatIsMissingIsNotReplacedByCurrent() {
        val all = mapOf("default" to "D", "annual_offer" to "A")
        assertEquals("A", RevenueCatRules.select(all, OfferingID("annual_offer")))
        assertNull(RevenueCatRules.select(all, OfferingID("winback")))
    }

    @Test
    fun packagesFollowTheCatalogOrder() {
        val entries = listOf(PurchaseCatalogPackage("\$rc_annual", PurchasePlan.ANNUAL), PurchaseCatalogPackage("\$rc_monthly", PurchasePlan.MONTHLY), PurchaseCatalogPackage("gone", PurchasePlan.WEEKLY))
        val ordered = RevenueCatRules.order(listOf("\$rc_monthly", "\$rc_annual", "\$rc_weekly"), entries) { it }
        assertEquals(listOf("\$rc_annual", "\$rc_monthly"), ordered.map { it.second })
        assertEquals(listOf("\$rc_monthly", "\$rc_annual", "\$rc_weekly"), RevenueCatRules.order(listOf("\$rc_monthly", "\$rc_annual", "\$rc_weekly"), null) { it }.map { it.second })
    }

    @Test
    fun errorsBecomeOutcomes() {
        assertEquals(PurchaseOutcome.Cancelled, RevenueCatRules.outcome(PurchasesErrorCode.UnknownError, userCancelled = true))
        assertEquals(PurchaseOutcome.Cancelled, RevenueCatRules.outcome(PurchasesErrorCode.PurchaseCancelledError, userCancelled = false))
        assertEquals(PurchaseOutcome.Pending, RevenueCatRules.outcome(PurchasesErrorCode.PaymentPendingError, userCancelled = false))
        assertEquals(PurchaseOutcome.Failed(PurchaseFailure.AlreadyOwned), RevenueCatRules.outcome(PurchasesErrorCode.ProductAlreadyPurchasedError, false))
        assertEquals(PurchaseFailure.Network, RevenueCatRules.failure(PurchasesErrorCode.NetworkError))
        assertEquals(PurchaseFailure.NotAllowed, RevenueCatRules.failure(PurchasesErrorCode.PurchaseNotAllowedError))
        assertEquals(PurchaseFailure.ProductNotFound, RevenueCatRules.failure(PurchasesErrorCode.ProductNotAvailableForPurchaseError))
        assertEquals(PurchaseFailure.Store("UnknownError"), RevenueCatRules.failure(PurchasesErrorCode.UnknownError))
    }

    @Test
    fun packageTypesBecomePlans() {
        assertEquals(PurchasePlan.ANNUAL, RevenueCatRules.plan(PackageType.ANNUAL))
        assertEquals(PurchasePlan.LIFETIME, RevenueCatRules.plan(PackageType.LIFETIME))
        assertNull(RevenueCatRules.plan(PackageType.CUSTOM))
    }

    @Test
    fun introOffersComeFromTheDefaultOptionPhases() {
        val full = RevenueCatPhase("¥6,000", 6_000_000_000, "P1Y", 1, infinite = true, nonRecurring = false)
        val trial = RevenueCatPhase("¥0", 0, "P1W", 1, infinite = false, nonRecurring = false)
        val intro = RevenueCatRules.introOffer(listOf(trial, full))!!
        assertEquals(PurchasePaymentMode.FREE_TRIAL, intro.paymentMode)
        assertEquals("¥6,000", intro.renewalPrice)
        assertNull(RevenueCatRules.introOffer(listOf(full)))
    }
}

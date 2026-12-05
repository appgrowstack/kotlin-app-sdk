package com.appgrowstack.screens

import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IntroOfferTest {
    private val base = ScreenPricingPhase("¥6,000", 6_000_000_000, "P1Y", 0, ScreenPricingPhase.INFINITE_RECURRING)

    @Test
    fun theFirstYearPriceComesFromTheFirstPhaseAndThePriceFromYearTwoFromTheBasePlan() {
        val firstYear = ScreenPricingPhase("¥5,000", 5_000_000_000, "P1Y", 1, ScreenPricingPhase.FINITE_RECURRING)
        assertEquals(
            ScreenIntroOffer("¥5,000", "year", 1, 1, ScreenIntroOffer.PAY_UP_FRONT, "¥6,000"),
            ScreenIntroOffer.fromPricingPhases(listOf(firstYear, base)),
        )
    }

    @Test
    fun aFreeTrialAndADiscountForSeveralMonths() {
        val trial = ScreenPricingPhase("Free", 0, "P3D", 1, ScreenPricingPhase.FINITE_RECURRING)
        assertEquals(ScreenIntroOffer("Free", "day", 3, 1, ScreenIntroOffer.FREE_TRIAL, "¥6,000"), ScreenIntroOffer.fromPricingPhases(listOf(trial, base)))
        val monthly = ScreenPricingPhase("¥300", 300_000_000, "P1M", 3, ScreenPricingPhase.FINITE_RECURRING)
        assertEquals(ScreenIntroOffer.PAY_AS_YOU_GO, ScreenIntroOffer.fromPricingPhases(listOf(monthly, base))?.paymentMode)
    }

    @Test
    fun onlyTheBasePlanHasNoIntroOffer() {
        assertNull(ScreenIntroOffer.fromPricingPhases(listOf(base)))
    }

    @Test
    fun theProductSendsTheIntroOfferToTheScreen() {
        val offer = ScreenIntroOffer("¥5,000", "year", 1, 1, ScreenIntroOffer.PAY_UP_FRONT, "¥6,000")
        val json = ScreenProduct("\$rc_annual", "gohobi.pro.annual.notrial", "¥6,000", "year", hasIntroOffer = true, introOffer = offer).toJson()
        val intro = json.getValue("intro_offer").jsonObject
        assertEquals("¥5,000", intro.getValue("price").jsonPrimitive.content)
        assertEquals(1, intro.getValue("cycles").jsonPrimitive.int)
        assertEquals("¥6,000", intro.getValue("renewal_price").jsonPrimitive.content)
        assertNull(ScreenProduct("\$rc_monthly", "gohobi.pro.monthly", "¥1,500", "month").toJson()["intro_offer"])
    }
}

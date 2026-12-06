package com.appgrowstack.screens

import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CloseSideAndPassTest {
    @Test
    fun startIsTheLeftInLeftToRightAndTheRightInRightToLeft() {
        assertEquals(ScreenClose.Corner.TOP_LEFT, ScreenClose.corner(ScreenClose.START, "ja"))
        assertEquals(ScreenClose.Corner.TOP_RIGHT, ScreenClose.corner(ScreenClose.END, "en-US"))
        assertEquals(ScreenClose.Corner.TOP_RIGHT, ScreenClose.corner(ScreenClose.START, "ar"))
        assertEquals(ScreenClose.Corner.TOP_LEFT, ScreenClose.corner(ScreenClose.END, "he_IL"))
    }

    @Test
    fun withoutACloseSideTheButtonStaysTopRight() {
        assertEquals(ScreenClose.Corner.TOP_RIGHT, ScreenClose.corner(null, "ja"))
        assertEquals(ScreenClose.Corner.TOP_RIGHT, ScreenClose.corner(null, "ar"))
        assertNull(ScreenClose.of("middle"))
        assertNull(ScreenClose.of(null))
    }

    @Test
    fun aPassCarriesItsLengthAndThePricePerDay() {
        val pass = ScreenProduct("pass_3m", "pro.pass.3m", "¥2,700", ScreenProduct.PASS, pricePerDay = "¥30", passLength = ScreenPassLength("month", 3))
        val json = pass.toJson()
        assertEquals("pass", json["period"]!!.jsonPrimitive.content)
        assertEquals("¥30", json["price_per_day"]!!.jsonPrimitive.content)
        assertEquals("month", json["pass_length"]!!.jsonObject["unit"]!!.jsonPrimitive.content)
        assertEquals(3, json["pass_length"]!!.jsonObject["count"]!!.jsonPrimitive.int)
        assertEquals("pass", pass.planPeriod)
        assertEquals(90, pass.days)
    }

    @Test
    fun aSubscriptionHasNoPassLength() {
        val yearly = ScreenProduct("\$rc_annual", "a", "¥6,000", "year", passLength = ScreenPassLength("month", 3))
        assertNull(yearly.toJson()["pass_length"])
        assertNull(yearly.toJson()["price_per_day"])
        assertEquals(365, yearly.days)
        assertNull(ScreenProduct("life", "b", "¥9,800", "lifetime").days)
    }

    @Test
    fun thePricePerDayIsTheStorePriceSplitOverTheDays() {
        assertEquals("$0.16", ScreenProduct.pricePerDay(59_990_000, "USD", 365, Locale.US))
    }
}

package com.appgrowstack.campaign

import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CloseSideAndPassTest {
    @Test
    fun startIsTheLeftInLeftToRightAndTheRightInRightToLeft() {
        assertEquals(RemoteScreenClose.Corner.TOP_LEFT, RemoteScreenClose.corner(RemoteScreenClose.START, "ja"))
        assertEquals(RemoteScreenClose.Corner.TOP_RIGHT, RemoteScreenClose.corner(RemoteScreenClose.END, "en-US"))
        assertEquals(RemoteScreenClose.Corner.TOP_RIGHT, RemoteScreenClose.corner(RemoteScreenClose.START, "ar"))
        assertEquals(RemoteScreenClose.Corner.TOP_LEFT, RemoteScreenClose.corner(RemoteScreenClose.END, "he_IL"))
    }

    @Test
    fun withoutACloseSideTheButtonStaysTopRight() {
        assertEquals(RemoteScreenClose.Corner.TOP_RIGHT, RemoteScreenClose.corner(null, "ja"))
        assertEquals(RemoteScreenClose.Corner.TOP_RIGHT, RemoteScreenClose.corner(null, "ar"))
        assertNull(RemoteScreenClose.of("middle"))
        assertNull(RemoteScreenClose.of(null))
    }

    @Test
    fun aPassCarriesItsLengthAndThePricePerDay() {
        val pass = RemoteScreenProduct("pass_3m", "pro.pass.3m", "¥2,700", RemoteScreenProduct.PASS, pricePerDay = "¥30", passLength = RemoteScreenPassLength("month", 3))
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
        val yearly = RemoteScreenProduct("\$rc_annual", "a", "¥6,000", "year", passLength = RemoteScreenPassLength("month", 3))
        assertNull(yearly.toJson()["pass_length"])
        assertNull(yearly.toJson()["price_per_day"])
        assertEquals(365, yearly.days)
        assertNull(RemoteScreenProduct("life", "b", "¥9,800", "lifetime").days)
    }

    @Test
    fun theProductCarriesThePriceAmountAndCurrencyForThePage() {
        val monthly = RemoteScreenProduct("\$rc_monthly", "pro.monthly", "¥1,500", "month", priceAmountMicros = 1_500_000_000, currencyCode = "JPY")
        val json = monthly.toJson()
        assertEquals(1_500_000_000L, json["price_amount_micros"]!!.jsonPrimitive.long)
        assertEquals("JPY", json["currency_code"]!!.jsonPrimitive.content)
    }

    @Test
    fun anOldHostOrABrokenCurrencySendsNoAmount() {
        val old = RemoteScreenProduct("\$rc_annual", "a", "¥6,000", "year").toJson()
        assertNull(old["price_amount_micros"])
        assertNull(old["currency_code"])
        assertNull(RemoteScreenProduct("\$rc_annual", "a", "¥6,000", "year", priceAmountMicros = 6_000_000_000, currencyCode = "jpy").toJson()["price_amount_micros"])
        assertNull(RemoteScreenProduct("\$rc_annual", "a", "¥6,000", "year", priceAmountMicros = 6_000_000_000).toJson()["price_amount_micros"])
        assertNull(RemoteScreenProduct("\$rc_annual", "a", "¥6,000", "year", priceAmountMicros = -1, currencyCode = "JPY").toJson()["currency_code"])
    }

    @Test
    fun thePricePerDayIsTheStorePriceSplitOverTheDays() {
        assertEquals("$0.16", RemoteScreenProduct.pricePerDay(59_990_000, "USD", 365, Locale.US))
    }
}

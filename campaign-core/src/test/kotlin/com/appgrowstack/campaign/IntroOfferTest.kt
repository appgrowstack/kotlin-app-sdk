package com.appgrowstack.campaign

import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseCommitment
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseIntroOffer
import com.appgrowstack.purchases.PurchaseOffering
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePaymentMode
import com.appgrowstack.purchases.PurchasePeriod
import com.appgrowstack.purchases.PurchasePeriodUnit
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.testing.FakePurchasing
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IntroOfferTest {
    private val firstYear = PurchaseIntroOffer("¥5,000", PurchasePeriod(PurchasePeriodUnit.YEAR, 1), 1, 1, PurchasePaymentMode.PAY_UP_FRONT, "¥6,000")
    private val annual = PurchasePackage("\$rc_annual", "premium", PurchasePlan.ANNUAL, "¥6,000", 6_000_000_000, "JPY", introOffer = firstYear, basePlan = "annual")

    @Test
    fun theIntroPriceAndWhetherThePersonCanUseItGoToTheScreen() {
        val eligible = RemoteScreenProduct.of(annual.copy(introEligible = true), Locale.JAPAN)!!
        assertEquals(RemoteScreenIntroOffer("¥5,000", "year", 1, 1, "pay_up_front", "¥6,000"), eligible.introOffer)
        assertEquals(true, eligible.hasIntroOffer)
        val used = RemoteScreenProduct.of(annual.copy(introEligible = false), Locale.JAPAN)!!
        assertEquals(false, used.hasIntroOffer)
        assertEquals("¥5,000", used.toJson().getValue("intro_offer").jsonObject.getValue("price").jsonPrimitive.content)
    }

    @Test
    fun thePriceAMonthAndADayComeFromTheStoreAmount() {
        val json = RemoteScreenProduct.of(annual, Locale.JAPAN)!!.toJson()
        assertEquals(JsonPrimitive("￥500"), json["price_per_month"]?.let { JsonPrimitive(it.jsonPrimitive.content.replace('¥', '￥')) })
        assertEquals(JsonPrimitive(6_000_000_000), json["price_amount_micros"])
        assertEquals(JsonPrimitive("year"), json["period"])
        val monthly = RemoteScreenProduct.of(annual.copy(id = "\$rc_monthly", plan = PurchasePlan.MONTHLY, introOffer = null), Locale.JAPAN)!!
        assertNull(monthly.pricePerMonth)
        assertNull(RemoteScreenProduct.of(annual.copy(currencyCode = ""), Locale.JAPAN)!!.toJson()["price_per_month"])
    }

    @Test
    fun theCurrencyDecidesTheDecimalsNotTheRegionOfTheDevice() {
        fun perMonth(micros: Long, currency: String, locale: Locale): String =
            RemoteScreenProduct.of(annual.copy(priceAmountMicros = micros, currencyCode = currency), locale)!!.pricePerMonth.orEmpty()
        val digits = Regex("[^0-9.,]")
        assertEquals("2.50", perMonth(29_990_000, "USD", Locale.JAPAN).replace(digits, ""))
        assertEquals("2.50", perMonth(29_990_000, "USD", Locale.US).replace(digits, ""))
        assertEquals("2.50", perMonth(29_990_000, "EUR", Locale.KOREA).replace(digits, ""))
        assertEquals("2,50", perMonth(29_990_000, "EUR", Locale.GERMANY).replace(digits, ""))
        assertEquals("500", perMonth(6_000_000_000, "JPY", Locale.US).replace(digits, ""))
        assertEquals("500", perMonth(6_000_000_000, "JPY", Locale.JAPAN).replace(digits, ""))
        assertEquals("0.16", RemoteScreenProduct.pricePerDay(59_990_000, "USD", 365, Locale.JAPAN).replace(digits, ""))
    }

    @Test
    fun aCommitmentPlanAndAPassLengthAreKept() {
        val digits = Regex("[^0-9.,]")
        val pkg = annual.copy(commitment = PurchaseCommitment("12mo_commitment", "¥500", 500_000_000, 12, "¥6,000"))
        val commitment = RemoteScreenProduct.of(pkg, Locale.JAPAN)!!
        assertEquals(RemoteScreenCommitment("12mo_commitment", "¥500", 12, "¥6,000"), commitment.commitment)
        assertTrue(commitment.sells("\$rc_annual") && commitment.sells("12mo_commitment") && !commitment.sells("\$rc_monthly"))
        val committed = RemoteScreenProduct.of(pkg.committed!!, Locale.JAPAN)!!
        assertEquals("¥500", committed.price)
        assertEquals("500", committed.pricePerMonth.orEmpty().replace(digits, ""))
        val pass = RemoteScreenProduct.of(
            PurchasePackage("pass_3m", "pro.pass.3m", PurchasePlan.PASS, "¥2,700", 2_700_000_000, "JPY", passLength = PurchasePeriod(PurchasePeriodUnit.MONTH, 3)),
            Locale.JAPAN,
        )!!
        assertEquals(RemoteScreenPassLength("month", 3), pass.passLength)
        assertEquals(90, pass.days)
    }

    @Test
    fun theProductSendsTheIntroOfferToTheScreen() {
        val offer = RemoteScreenIntroOffer("¥5,000", "year", 1, 1, "pay_up_front", "¥6,000")
        val json = RemoteScreenProduct("\$rc_annual", "gohobi.pro.annual.notrial", "¥6,000", "year", hasIntroOffer = true, introOffer = offer).toJson()
        val intro = json.getValue("intro_offer").jsonObject
        assertEquals("¥5,000", intro.getValue("price").jsonPrimitive.content)
        assertEquals(1, intro.getValue("cycles").jsonPrimitive.int)
        assertEquals("¥6,000", intro.getValue("renewal_price").jsonPrimitive.content)
        assertNull(RemoteScreenProduct("\$rc_monthly", "gohobi.pro.monthly", "¥1,500", "month").toJson()["intro_offer"])
    }

    @Test
    fun aConsumableIsNotAProductOfAPaywall() {
        assertNull(RemoteScreenProduct.of(annual.copy(plan = PurchasePlan.CONSUMABLE), Locale.JAPAN))
    }

    @Test
    fun aPaywallCannotBuyAConsumable() = runTest {
        val seat = annual.copy(plan = PurchasePlan.CONSUMABLE)
        val store = FakePurchasing(offerings = mapOf(OfferingID.DEFAULT to PurchaseOffering(OfferingID.DEFAULT, listOf(seat))))
        assertEquals(PurchaseOutcome.Failed(PurchaseFailure.ProductNotFound), RemoteScreenPurchases(store).purchase(seat.id, null))
        assertTrue(store.purchases.isEmpty())
    }
}

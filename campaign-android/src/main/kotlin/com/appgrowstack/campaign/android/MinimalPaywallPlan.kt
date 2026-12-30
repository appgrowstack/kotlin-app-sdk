package com.appgrowstack.campaign.android

import com.appgrowstack.purchases.PurchaseIntroOffer
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePaymentMode
import com.appgrowstack.purchases.PurchasePeriod
import com.appgrowstack.purchases.PurchasePeriodUnit
import com.appgrowstack.purchases.PurchasePlan

internal data class MinimalPaywallPlan(
    val packageId: String,
    val name: String,
    val price: String,
    val details: List<String>,
    val renews: Boolean,
) {
    companion object {
        fun of(pkg: PurchasePackage, text: MinimalPaywallText): MinimalPaywallPlan {
            val renews = pkg.plan in RENEWING && !pkg.prepaid
            val period = pkg.period ?: pkg.passLength ?: RENEWING[pkg.plan]
            val intro = pkg.introOffer?.takeIf { pkg.introEligible }
            val commitment = pkg.commitment?.takeIf { pkg.isCommitment }
            val terms = listOfNotNull(
                intro?.let { text.intro(it, text.price(it.renewalPrice, period)) },
                commitment?.let { text.installments.filled("count" to it.installments.toString(), "total" to it.totalPrice) },
                text.oneTime.takeUnless { renews },
            )
            return MinimalPaywallPlan(
                packageId = pkg.id,
                name = pkg.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: text.name(pkg.plan),
                price = text.price(pkg.price, period),
                details = terms + text.dueToday.filled("price" to (intro?.price ?: pkg.price)),
                renews = renews,
            )
        }

        private val RENEWING = mapOf(
            PurchasePlan.ANNUAL to PurchasePeriod(PurchasePeriodUnit.YEAR, 1),
            PurchasePlan.MONTHLY to PurchasePeriod(PurchasePeriodUnit.MONTH, 1),
            PurchasePlan.WEEKLY to PurchasePeriod(PurchasePeriodUnit.WEEK, 1),
        )
    }
}

private fun MinimalPaywallText.name(plan: PurchasePlan): String = when (plan) {
    PurchasePlan.ANNUAL -> annualPlan
    PurchasePlan.MONTHLY -> monthlyPlan
    PurchasePlan.WEEKLY -> weeklyPlan
    PurchasePlan.LIFETIME, PurchasePlan.CONSUMABLE -> lifetimePlan
    PurchasePlan.PASS -> passPlan
}

private fun MinimalPaywallText.price(price: String, period: PurchasePeriod?): String =
    if (period == null) price else pricePerPeriod.filled("price" to price, "period" to length(period))

private fun MinimalPaywallText.intro(offer: PurchaseIntroOffer, renewal: String): String {
    val then = offer.next?.let { secondIntro.filled("intro" to amount(it), "period" to whole(it), "price" to renewal) } ?: renewal
    val template = if (offer.paymentMode == PurchasePaymentMode.FREE_TRIAL) freeIntro else paidIntro
    return template.filled("period" to whole(offer), "intro" to amount(offer), "price" to then)
}

private fun MinimalPaywallText.amount(offer: PurchaseIntroOffer): String =
    if (offer.paymentMode == PurchasePaymentMode.PAY_AS_YOU_GO) price(offer.price, offer.period) else offer.price

private fun MinimalPaywallText.whole(offer: PurchaseIntroOffer): String =
    length(offer.period.copy(count = offer.period.count * offer.cycles.coerceAtLeast(1)))

private fun MinimalPaywallText.length(period: PurchasePeriod): String {
    val (one, more) = when (period.unit) {
        PurchasePeriodUnit.DAY -> periods.day to periods.days
        PurchasePeriodUnit.WEEK -> periods.week to periods.weeks
        PurchasePeriodUnit.MONTH -> periods.month to periods.months
        PurchasePeriodUnit.YEAR -> periods.year to periods.years
    }
    return (if (period.count == 1) one else more).filled("count" to period.count.toString())
}

private fun String.filled(vararg values: Pair<String, String>): String =
    values.fold(this) { text, (name, value) -> text.replace("{$name}", value) }

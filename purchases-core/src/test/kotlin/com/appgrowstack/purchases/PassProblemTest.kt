package com.appgrowstack.purchases

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertNull

class PassProblemTest {
    private fun catalog(vararg known: String) = PurchaseCatalog(
        mapOf(
            OfferingID.DEFAULT to listOf(
                PurchaseCatalogPackage("annual", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("premium", "annual")),
                PurchaseCatalogPackage("pass_30d", PurchasePlan.PASS, android = PurchaseAndroidProduct("pass_30d"), passLength = month.takeIf { "pass_30d" in known }),
                PurchaseCatalogPackage("pass_90d", PurchasePlan.PASS, android = PurchaseAndroidProduct("pass_90d"), passLength = month.takeIf { "pass_90d" in known }),
                PurchaseCatalogPackage("pass_ios", PurchasePlan.PASS, ios = "pass_ios"),
            ),
        ),
    )
    private val month = PurchasePeriod(PurchasePeriodUnit.DAY, 30)

    @Test
    fun aPassWithoutALengthIsNamed() {
        assertContains(catalog("pass_30d").passProblem(readsPassLengths = true)!!, "end: pass_90d.")
        assertNull(catalog("pass_30d", "pass_90d").passProblem(readsPassLengths = true))
    }

    @Test
    fun everyPassIsNamedWhenTheStoreDoesNotReadLengths() {
        val known = catalog("pass_30d", "pass_90d")
        assertContains(known.passProblem(readsPassLengths = false)!!, "end: pass_30d, pass_90d.")
        assertNull(PurchaseCatalog.EMPTY.passProblem(readsPassLengths = false))
    }
}

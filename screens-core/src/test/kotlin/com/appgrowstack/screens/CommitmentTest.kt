package com.appgrowstack.screens

import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CommitmentTest {
    @Test
    fun theYearlyProductSendsTheMonthlyCommitmentPlan() {
        val plan = ScreenCommitment("12mo_commitment", "¥500", 12, "¥6,000")
        val json = ScreenProduct("\$rc_annual", "gohobi.pro.annual.notrial", "¥6,000", "year", commitment = plan).toJson()
        val commitment = json.getValue("commitment").jsonObject
        assertEquals("12mo_commitment", commitment.getValue("package_id").jsonPrimitive.content)
        assertEquals("month", commitment.getValue("period").jsonPrimitive.content)
        assertEquals(12, commitment.getValue("installments").jsonPrimitive.int)
        assertEquals("¥6,000", commitment.getValue("total_price").jsonPrimitive.content)
        assertNull(ScreenProduct("\$rc_monthly", "gohobi.pro.monthly", "¥1,500", "month").toJson()["commitment"])
    }
}

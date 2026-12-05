package com.appgrowstack.config.compose

import androidx.compose.ui.graphics.Color
import com.appgrowstack.config.ConfigColor
import kotlin.test.Test
import kotlin.test.assertEquals

class ParamColorTest {
    @Test
    fun aConfigColorBecomesTheComposeColorForTheMode() {
        val color = ConfigColor(0xFFE85D00, 0x80FF9A40)
        assertEquals(Color(0xFFE85D00), color.toColor(dark = false))
        assertEquals(Color(0x80FF9A40), color.toColor(dark = true))
    }

    @Test
    fun theAppDefaultRoundTrips() {
        for (color in listOf(Color(0xFFFF7A00), Color(0x33112233), Color.Black)) {
            assertEquals(color, color.toConfigColor().toColor(dark = true))
        }
    }
}

package com.appgrowstack.campaign.android

import kotlin.test.Test
import kotlin.test.assertEquals

class TextZoomTest {
    @Test
    fun `the page is zoomed by the text size of the device`() {
        assertEquals(listOf(85, 100, 130, 200), listOf(0.85f, 1f, 1.3f, 2f).map(::textZoom))
    }
}

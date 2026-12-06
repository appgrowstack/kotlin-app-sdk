package com.appgrowstack.screens

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScreenPresentationStyleTest {
    private fun ref(kind: ScreenKind, presentation: ScreenPresentationStyle = ScreenPresentationStyle.FULL) =
        ScreenBundleRef("p1", "a".repeat(64), kind, "A".repeat(43) + "=", presentation = presentation)

    @Test
    fun anUnknownPresentationIsFull() {
        assertEquals(ScreenPresentationStyle.SHEET, ScreenPresentationStyle.of("sheet"))
        assertEquals(ScreenPresentationStyle.FULL, ScreenPresentationStyle.of("full"))
        assertEquals(ScreenPresentationStyle.FULL, ScreenPresentationStyle.of("drawer"))
    }

    @Test
    fun aPaywallOrFullscreenWithPresentationSheetOpensAsASheet() {
        assertFalse(ref(ScreenKind.PAYWALL).presentsAsSheet)
        assertTrue(ref(ScreenKind.PAYWALL, ScreenPresentationStyle.SHEET).presentsAsSheet)
        assertTrue(ref(ScreenKind.FULLSCREEN, ScreenPresentationStyle.SHEET).presentsAsSheet)
        assertTrue(ref(ScreenKind.SHEET).presentsAsSheet)
        assertFalse(ref(ScreenKind.MODAL, ScreenPresentationStyle.SHEET).presentsAsSheet)
    }
}

package com.appgrowstack.campaign

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScreenPresentationStyleTest {
    private fun ref(kind: RemoteScreenKind, presentation: RemoteScreenPresentation = RemoteScreenPresentation.FULL) =
        RemoteScreenSpec("p1", "a".repeat(64), kind, "A".repeat(43) + "=", presentation = presentation)

    @Test
    fun anUnknownPresentationIsFull() {
        assertEquals(RemoteScreenPresentation.SHEET, RemoteScreenPresentation.of("sheet"))
        assertEquals(RemoteScreenPresentation.FULL, RemoteScreenPresentation.of("full"))
        assertEquals(RemoteScreenPresentation.FULL, RemoteScreenPresentation.of("drawer"))
    }

    @Test
    fun aPaywallOrFullscreenWithPresentationSheetOpensAsASheet() {
        assertFalse(ref(RemoteScreenKind.PAYWALL).presentsAsSheet)
        assertTrue(ref(RemoteScreenKind.PAYWALL, RemoteScreenPresentation.SHEET).presentsAsSheet)
        assertTrue(ref(RemoteScreenKind.FULLSCREEN, RemoteScreenPresentation.SHEET).presentsAsSheet)
        assertTrue(ref(RemoteScreenKind.SHEET).presentsAsSheet)
        assertFalse(ref(RemoteScreenKind.MODAL, RemoteScreenPresentation.SHEET).presentsAsSheet)
    }
}

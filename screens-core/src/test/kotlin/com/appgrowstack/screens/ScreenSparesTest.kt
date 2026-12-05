package com.appgrowstack.screens

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScreenSparesTest {
    @Test
    fun inlineKindsTakeTheInlineSpare() {
        assertEquals(ScreenSpareSlot.INLINE, ScreenSpareSlot.of(ScreenKind.CARD))
        assertEquals(ScreenSpareSlot.INLINE, ScreenSpareSlot.of(ScreenKind.BANNER))
        assertEquals(ScreenSpareSlot.PRESENTED, ScreenSpareSlot.of(ScreenKind.PAYWALL))
        assertEquals(ScreenSpareSlot.PRESENTED, ScreenSpareSlot.of(ScreenKind.SHEET))
    }

    @Test
    fun takingTheInlineSpareKeepsThePaywallSpare() {
        var made = 0
        val spares = ScreenSpares { slot -> "${slot.name}-${++made}" }
        ScreenSpareSlot.entries.forEach(spares::warm)
        assertEquals(ScreenSpares.Taken("INLINE-2", warm = true), spares.take(ScreenSpareSlot.INLINE))
        assertTrue(spares.has(ScreenSpareSlot.PRESENTED))
        assertEquals(ScreenSpares.Taken("PRESENTED-1", warm = true), spares.take(ScreenSpareSlot.PRESENTED))
        val cold = spares.take(ScreenSpareSlot.PRESENTED)
        assertFalse(cold.warm)
        assertEquals("PRESENTED-3", cold.value)
    }

    @Test
    fun warmingTwiceKeepsTheFirstSpare() {
        var made = 0
        val spares = ScreenSpares { ++made }
        spares.warm(ScreenSpareSlot.PRESENTED)
        spares.warm(ScreenSpareSlot.PRESENTED)
        assertEquals(1, made)
    }
}

package com.appgrowstack.campaign

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScreenSparesTest {
    @Test
    fun inlineKindsTakeTheInlineSpare() {
        assertEquals(RemoteScreenSpareSlot.INLINE, RemoteScreenSpareSlot.of(RemoteScreenKind.CARD))
        assertEquals(RemoteScreenSpareSlot.INLINE, RemoteScreenSpareSlot.of(RemoteScreenKind.BANNER))
        assertEquals(RemoteScreenSpareSlot.PRESENTED, RemoteScreenSpareSlot.of(RemoteScreenKind.PAYWALL))
        assertEquals(RemoteScreenSpareSlot.PRESENTED, RemoteScreenSpareSlot.of(RemoteScreenKind.SHEET))
    }

    @Test
    fun takingTheInlineSpareKeepsThePaywallSpare() {
        var made = 0
        val spares = RemoteScreenSpares { slot -> "${slot.name}-${++made}" }
        RemoteScreenSpareSlot.entries.forEach(spares::warm)
        assertEquals(RemoteScreenSpares.Taken("INLINE-2", warm = true), spares.take(RemoteScreenSpareSlot.INLINE))
        assertTrue(spares.has(RemoteScreenSpareSlot.PRESENTED))
        assertEquals(RemoteScreenSpares.Taken("PRESENTED-1", warm = true), spares.take(RemoteScreenSpareSlot.PRESENTED))
        val cold = spares.take(RemoteScreenSpareSlot.PRESENTED)
        assertFalse(cold.warm)
        assertEquals("PRESENTED-3", cold.value)
    }

    @Test
    fun warmingTwiceKeepsTheFirstSpare() {
        var made = 0
        val spares = RemoteScreenSpares { ++made }
        spares.warm(RemoteScreenSpareSlot.PRESENTED)
        spares.warm(RemoteScreenSpareSlot.PRESENTED)
        assertEquals(1, made)
    }
}

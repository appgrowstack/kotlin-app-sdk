package com.appgrowstack.campaign.android

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SystemBarIconsTest {
    private val white = strip(0xFFFFFFFF)
    private val black = strip(0xFF000000)
    private val unpainted = strip(0x00000000)

    private fun strip(color: Long) = IntArray(64) { color.toInt() }

    @Test
    fun `a light page asks for dark icons`() {
        assertEquals(true, needsDarkIcons(white))
        assertEquals(true, needsDarkIcons(strip(0xFFFFF8EC)))
        assertEquals(true, needsDarkIcons(strip(0xFFFF9800)))
    }

    @Test
    fun `a dark page asks for white icons`() {
        assertEquals(false, needsDarkIcons(black))
        assertEquals(false, needsDarkIcons(strip(0xFF0F5C4A)))
    }

    @Test
    fun `a page that is not painted yet does not decide`() {
        assertNull(needsDarkIcons(unpainted))
        assertNull(needsDarkIcons(IntArray(0)))
    }

    @Test
    fun `each bar follows the page behind it on every draw`() = runTest {
        val draws = Channel<Unit>(Channel.CONFLATED)
        val behind = mutableMapOf(SystemBar.STATUS to unpainted, SystemBar.NAVIGATION to unpainted)
        val dark = mutableMapOf<SystemBar, Boolean>()
        val following = launch { followPage(draws, sample = { behind[it] }, setDark = { bar, isDark -> dark[bar] = isDark }) }

        draws.send(Unit)
        advanceUntilIdle()
        assertEquals(emptyMap(), dark)

        behind[SystemBar.STATUS] = white
        behind[SystemBar.NAVIGATION] = black
        draws.send(Unit)
        advanceUntilIdle()
        assertEquals(mapOf(SystemBar.STATUS to true, SystemBar.NAVIGATION to false), dark)

        behind[SystemBar.STATUS] = black
        draws.send(Unit)
        advanceUntilIdle()
        assertEquals(mapOf(SystemBar.STATUS to false, SystemBar.NAVIGATION to false), dark)

        following.cancel()
    }
}

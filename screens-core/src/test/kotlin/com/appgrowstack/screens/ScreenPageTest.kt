package com.appgrowstack.screens

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScreenPageTest {
    private val sha = "a".repeat(64)
    private val script = "n4bQgYhMfWWaL+qgxVrQFaO/TxsrC4Is0V1sFbDwCgg="

    @Test
    fun onlyTheBundlePageIsServed() {
        assertEquals(sha, ScreenPage.shaOf(ScreenPage.url(sha)))
        assertNull(ScreenPage.shaOf("https://appassets.androidplatform.net/ags-screen/$sha/app.js"))
        assertNull(ScreenPage.shaOf("https://appassets.androidplatform.net/ags-screen/../x/index.html"))
        assertNull(ScreenPage.shaOf("https://example.com/ags-screen/$sha/index.html"))
    }

    @Test
    fun theScriptHashOfTheSetGoesIntoScriptSrc() {
        val policy = ScreenHostRules.contentSecurityPolicy(script)
        assertTrue(policy.contains("script-src 'self' 'sha256-$script';"), policy)
        assertTrue(policy.startsWith("default-src 'none'"))
        assertFalse(policy.contains("connect-src") || policy.contains("unsafe-eval"))
        assertFailsWith<IllegalArgumentException> { ScreenHostRules.contentSecurityPolicy("'unsafe-inline'") }
    }

    @Test
    fun fontsAndVideosInsideTheBundleLoadButNothingLeaves() {
        val policy = ScreenHostRules.contentSecurityPolicy(script)
        assertTrue(policy.contains("font-src data:"), policy)
        assertTrue(policy.contains("media-src data: blob:"), policy)
        assertTrue(policy.contains("img-src data: blob:"), policy)
        assertFalse(Regex("https?:|\\*").containsMatchIn(policy), policy)
    }

    @Test
    fun theSafeAreaGoesFirstInTheHead() {
        val page = ScreenPage.page("<html><head><title>x</title></head></html>", ScreenPage.Insets(top = 24, bottom = 16))
        assertTrue(page.startsWith("<html><head><style>:root{--ags-safe-area-inset-top:24px;"))
        assertTrue(page.contains("--ags-safe-area-inset-bottom:16px"))
    }

    @Test
    fun aHeldPagePausesItsAnimationsUntilTheHoldIsTakenAway() {
        val page = ScreenPage.held(ScreenPage.page("<!doctype html><html><head></head><body></body></html>", ScreenPage.Insets()))
        assertTrue(page.startsWith("<!doctype html><html><head><style id=\"ags-hold\">"), page)
        assertTrue(page.contains("animation-play-state:paused!important"))
        assertTrue(ScreenPage.RESUME_SCRIPT.contains("getElementById('ags-hold')"))
    }
}

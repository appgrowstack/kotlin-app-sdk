package com.appgrowstack.campaign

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
        assertEquals(sha, RemoteScreenPage.shaOf(RemoteScreenPage.url(sha)))
        assertNull(RemoteScreenPage.shaOf("https://appassets.androidplatform.net/ags-screen/$sha/app.js"))
        assertNull(RemoteScreenPage.shaOf("https://appassets.androidplatform.net/ags-screen/../x/index.html"))
        assertNull(RemoteScreenPage.shaOf("https://example.com/ags-screen/$sha/index.html"))
    }

    @Test
    fun theScriptHashOfTheSetGoesIntoScriptSrc() {
        val policy = RemoteScreenHostRules.contentSecurityPolicy(script)
        assertTrue(policy.contains("script-src 'self' 'sha256-$script';"), policy)
        assertTrue(policy.startsWith("default-src 'none'"))
        assertFalse(policy.contains("connect-src") || policy.contains("unsafe-eval"))
        assertFailsWith<IllegalArgumentException> { RemoteScreenHostRules.contentSecurityPolicy("'unsafe-inline'") }
    }

    @Test
    fun fontsAndVideosInsideTheBundleLoadButNothingLeaves() {
        val policy = RemoteScreenHostRules.contentSecurityPolicy(script)
        assertTrue(policy.contains("font-src data:"), policy)
        assertTrue(policy.contains("media-src data: blob:"), policy)
        assertTrue(policy.contains("img-src data: blob:"), policy)
        assertFalse(Regex("https?:|\\*").containsMatchIn(policy), policy)
    }

    @Test
    fun theSafeAreaGoesFirstInTheHead() {
        val page = RemoteScreenPage.page("<html><head><title>x</title></head></html>", RemoteScreenPage.Insets(top = 24, bottom = 16))
        assertTrue(page.startsWith("<html><head><style>:root{--ags-safe-area-inset-top:24px;"))
        assertTrue(page.contains("--ags-safe-area-inset-bottom:16px"))
    }

    @Test
    fun aHeldPagePausesItsAnimationsUntilTheHoldIsTakenAway() {
        val page = RemoteScreenPage.held(RemoteScreenPage.page("<!doctype html><html><head></head><body></body></html>", RemoteScreenPage.Insets()))
        assertTrue(page.startsWith("<!doctype html><html><head><style id=\"ags-hold\">"), page)
        assertTrue(page.contains("animation-play-state:paused!important"))
        assertTrue(RemoteScreenPage.RESUME_SCRIPT.contains("getElementById('ags-hold')"))
    }
}

package com.appgrowstack.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MediaLangTest {
    @Test
    fun traditionalChineseIsNotSimplified() {
        assertTrue(MediaLang.matches(listOf("zh-Hant"), "zh-TW"))
        assertFalse(MediaLang.matches(listOf("zh-Hans"), "zh-Hant-HK"))
        assertTrue(MediaLang.matches(listOf("zh-Hans"), "zh"))
    }

    @Test
    fun regionsAndLegacyCodesMatchTheLanguage() {
        assertTrue(MediaLang.matches(listOf("en"), "en-GB"))
        assertTrue(MediaLang.matches(listOf("id"), "in_ID"))
        assertFalse(MediaLang.matches(listOf("ja"), "en"))
        assertFalse(MediaLang.matches(listOf("ja"), null))
    }

    @Test
    fun theBundledNameReplacesDots() {
        assertEquals("media_home_hero", MediaBundled.name("home.hero"))
        assertEquals("media_onboarding_coin_v2", MediaBundled.name("onboarding.coin_v2"))
    }
}

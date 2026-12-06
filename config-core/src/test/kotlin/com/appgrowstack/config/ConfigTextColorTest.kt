package com.appgrowstack.config

import com.appgrowstack.experiment.Assignment
import com.appgrowstack.experiment.AssignmentSource
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConfigTextColorTest {
    private val set = """
        {"schema_version":1,"project":"gamification-app","version":3,"flags":{
          "paywall.cta":{"type":"text","default":{"ja":"続ける","zh-Hant":"繼續"}},
          "theme.accent":{"type":"color","default":{"light":"#E85D00","dark":"#FF9A40"}},
          "paywall.cta_bg":{"type":"color","default":"#11223380"}
        }}
    """.trimIndent()

    private suspend fun config(lang: String) = RemoteConfigValues(
        source = BundledConfigSetSource { set },
        bundled = { set },
        assignment = { Assignment("p", AssignmentSource.ANDROID_ID) },
        facts = { mapOf("lang" to JsonPrimitive(lang)) },
    ).also { it.start() }

    @Test
    fun textPicksTheLanguageThenItsFirstParts() = runTest {
        assertEquals("続ける", config("ja").text("paywall.cta", "app"))
        assertEquals("繼續", config("zh-Hant-TW").text("paywall.cta", "app"))
        assertEquals("app", config("ko").text("paywall.cta", "app"))
        assertEquals(ConfigValueSource.FALLBACK_LANG, config("ko").read("paywall.cta", ConfigFlagType.TEXT, JsonPrimitive("app")).source)
    }

    @Test
    fun colorKeepsLightAndDark() = runTest {
        val config = config("ja")
        assertEquals(ConfigColor(0xFFE85D00, 0xFFFF9A40), config.color("theme.accent", ConfigColor(0xFF000000)))
        assertEquals(ConfigColor(0x80112233), config.color("paywall.cta_bg", ConfigColor(0xFF000000)))
        assertEquals(ConfigColor(0xFF000000), config.color("missing", ConfigColor(0xFF000000)))
    }

    @Test
    fun colorJsonRoundTrips() {
        for (color in listOf(ConfigColor(0xFFE85D00), ConfigColor(0x80112233), ConfigColor(0xFFE85D00, 0xFF000000))) {
            assertEquals(color, ConfigColor.parse(color.toJson()))
        }
        assertNull(ConfigColor.parse(JsonPrimitive("orange")))
        assertNull(ConfigColor.parseHex("#12345"))
    }
}

package com.appgrowstack.campaign

import com.appgrowstack.rules.SigningKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PaywallBundledFileTest {
    private val html = "<!doctype html><html lang=\"ja\"><body>ごほうび</body></html>"
    private val sha = RemoteScreenBundles.sha256(html.toByteArray())
    private val screen = RemoteScreenSpec("paywall_a", sha, RemoteScreenKind.PAYWALL, "A".repeat(43) + "=")
    private val set = ScreenSet(listOf(screen), listOf(ScreenSet.campaign("hard", "onboarding_end", ScreenSet.screen("paywall_a")))).json
    private val registry = CampaignRegistry(emptyMap(), emptyMap(), emptyMap(), emptySet())

    private fun file(bundles: Map<String, String>) =
        JsonObject(mapOf("set" to JsonPrimitive(set), "bundles" to JsonObject(bundles.mapValues { JsonPrimitive(it.value) }))).toString()

    @Test
    fun aBundledScreenIsTheHtmlItself() {
        val read = PaywallBundledFile.parse(file(mapOf(sha to html)), registry, emptyList())!!
        assertEquals(mapOf(sha to html), read.bundles.mapValues { it.value.decodeToString() })
        assertEquals("hard", read.choice("onboarding_end")?.campaign)
        assertNull(read.choice("settings"))
    }

    @Test
    fun aScreenThatDoesNotMatchItsHashOrIsBase64IsLeftOut() {
        val base64 = java.util.Base64.getEncoder().encodeToString(html.toByteArray())
        assertEquals(emptySet(), PaywallBundledFile.parse(file(mapOf(sha to base64)), registry, emptyList())!!.bundles.keys)
        assertEquals(emptySet(), PaywallBundledFile.parse(file(mapOf("f".repeat(64) to html)), registry, emptyList())!!.bundles.keys)
    }

    @Test
    fun aFileWithoutAUsableSetOrSignatureIsNotRead() {
        assertNull(PaywallBundledFile.parse("{}", registry, emptyList()))
        assertNull(PaywallBundledFile.parse(file(mapOf(sha to html)), registry, listOf(SigningKey("k1", ByteArray(32) { 7 }))))
    }

    @Test
    fun theFileTheServerWritesIsRead() {
        val text = requireNotNull(javaClass.getResource("/cases/paywall/bundle-file/ios.json")) { "run scripts/sync-cases.sh" }.readText()
        val file = Json.parseToJsonElement(text).jsonObject
        val read = PaywallBundledFile.parse(text, registry, SharedSigning.keys)!!
        assertEquals(file.getValue("bundles").jsonObject.mapValues { it.value.jsonPrimitive.content }, read.bundles.mapValues { it.value.decodeToString() })
        assertNull(PaywallBundledFile.parse(text.replace("\"max_shown\": 20", "\"max_shown\": 21"), registry, SharedSigning.keys))
        val choice = read.choice("onboarding_end")!!
        assertEquals("onboarding-end-hard", choice.campaign)
        assertEquals(read.bundles.keys, setOf(choice.screen.sha256))
    }
}

package com.appgrowstack.stack

import com.appgrowstack.environment.AppEnvironment
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PreviewLinkTest {
    private val directory = File(requireNotNull(PreviewLinkTest::class.java.getResource("/cases/preview/link")) { "run scripts/sync-cases.sh" }.toURI())
    private val cases = directory.listFiles { f -> f.extension == "json" }!!.sortedBy { it.name }

    private fun stack(reason: AppEnvironment.Reason) = AppGrowStack(
        "pk_KUdMabcdefghijklmnopqrst", emptyList(), installId = "a1",
        app = AppGrowStackApp(version = "3.3.0", build = "120", environment = AppEnvironment(reason), lang = "ja"), deviceId = "abc",
    storage = MemoryAppGrowStackStorage(), )

    private fun expected(expect: JsonObject): AppGrowStackPreviewLink = AppGrowStackPreviewLink(
        expect["campaigns"]!!.jsonArray.map {
            val o = it.jsonObject
            AppGrowStackPreviewLink.Campaign(o["campaign"]!!.jsonPrimitive.content, o["screen"]?.takeIf { s -> s !is JsonNull }?.jsonPrimitive?.content)
        },
        expect["experiments"]!!.jsonArray.map {
            val o = it.jsonObject
            AppGrowStackPreviewLink.Experiment(o["experiment"]!!.jsonPrimitive.content, o["variant"]!!.jsonPrimitive.content)
        },
    )

    @Test
    fun readsTheLinkAsTheSharedCasesSay() {
        assertTrue(cases.size >= 5)
        for (file in cases) {
            val case = Json.parseToJsonElement(file.readText()).jsonObject
            val expect = case["expect"]!!
            val want = if (expect is JsonNull) null else expected(expect.jsonObject)
            assertEquals(want, AppGrowStackPreviewLink.parse(case["url"]!!.jsonPrimitive.content), file.name)
        }
    }

    @Test
    fun onlyASandboxBuildTakesTheLinkAndTellsEveryListener() {
        val url = "https://gohobishukan.com/app/preview/home-card,experiment=exp-title:bold"
        val production = stack(AppEnvironment.Reason.PLAY_STORE)
        assertFalse(production.handlePreview(url))
        assertNull(production.previewLink)

        val s = stack(AppEnvironment.Reason.PLAY_TEST)
        val early = mutableListOf<AppGrowStackPreviewLink>()
        s.onPreview { early += it }
        assertFalse(s.handlePreview("https://gohobishukan.com/app/today"))
        assertTrue(s.handlePreview(url))
        val late = mutableListOf<AppGrowStackPreviewLink>()
        s.onPreview { late += it }
        val want = AppGrowStackPreviewLink(
            listOf(AppGrowStackPreviewLink.Campaign("home-card")), listOf(AppGrowStackPreviewLink.Experiment("exp-title", "bold")),
        )
        assertEquals(want, s.previewLink)
        assertEquals(listOf(want), early)
        assertEquals(listOf(want), late)
        assertEquals(mapOf("exp-title" to "bold"), want.variants)
        assertNull(AppGrowStackPreviewLink.parsePayload("experiment"))
        assertEquals(listOf(AppGrowStackPreviewLink.Experiment("e1", "v1")), AppGrowStackPreviewLink.parsePayload("experiment= e1 : v1 ")?.experiments)
    }
}

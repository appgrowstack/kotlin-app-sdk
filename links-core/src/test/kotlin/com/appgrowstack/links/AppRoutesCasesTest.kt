package com.appgrowstack.links

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Serializable
private data class RouteCases(
    @SerialName("web_domain") val webDomain: String,
    val routes: List<AppRoute>,
    val match: List<Match>,
    val build: List<Build>,
    val preview: List<Preview>,
) {
    @Serializable
    data class Expected(val code: String?, val destination: AppRouteDestination?)

    @Serializable
    data class Match(val description: String, val url: String, val expect: Expected?)

    @Serializable
    data class BuildExpected(val url: String?, val problems: Int)

    @Serializable
    data class Build(val description: String, val destination: AppRouteDestination, val code: String?, val expect: BuildExpected)

    @Serializable
    data class PreviewExpected(val title: String?, val description: String?, val image: String?)

    @Serializable
    data class Preview(val description: String, val destination: AppRouteDestination, val override: LinkPreview?, val expect: PreviewExpected)
}

class AppRoutesCasesTest {
    private val cases: RouteCases = Json { ignoreUnknownKeys = true }.decodeFromString(
        RouteCases.serializer(),
        File(requireNotNull(javaClass.getResource("/cases/links/routes.json")) { "run scripts/sync-cases.sh" }.toURI()).readText(),
    )
    private val routes = AppRoutes(cases.webDomain, routes = cases.routes)

    @Test
    fun theTableHasEveryKind() {
        assertTrue(cases.match.size >= 10)
        assertTrue(cases.build.size >= 5)
        assertTrue(cases.preview.size >= 4)
    }

    @Test
    fun urlsGoToTheSameDestinationAsTheServer() {
        for (item in cases.match) {
            val got = routes.match(item.url)?.let { RouteCases.Expected(it.code, it.destination) }
            assertEquals(item.expect, got, item.description)
        }
    }

    @Test
    fun linksAreBuiltLikeTheServer() {
        for (item in cases.build) {
            assertEquals(item.expect.problems, routes.problems(item.destination).size, item.description)
            assertEquals(item.expect.url, routes.url(item.destination, item.code), item.description)
        }
    }

    @Test
    fun previewsAreFilledLikeTheServer() {
        for (item in cases.preview) {
            val got = routes.preview(item.destination, item.override)
            assertEquals(item.expect, RouteCases.PreviewExpected(got.title, got.description, got.image), item.description)
        }
    }

    @Test
    fun theCustomSchemeOpensTheSameDestination() {
        val withScheme = AppRoutes(cases.webDomain, "gohobi", cases.routes)
        val match = withScheme.match("gohobi://app/habits/new/reading?c=Ab3dEf7h")
        assertEquals(AppRouteDestination("habit_template", mapOf("template" to "reading")), match?.destination)
        assertEquals("Ab3dEf7h", match?.code)
        assertEquals(null, routes.match("gohobi://app/rewards"))
    }
}

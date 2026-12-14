package com.appgrowstack.links

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val testRoutes = AppRoutes(
    "gohobishukan.com", "gohobi",
    listOf(
        AppRoute("habit_template", "habits/new/{template}", params = mapOf("template" to AppRouteParam(AppRouteParam.Kind.ENUM, listOf("reading", "walking")))),
        AppRoute("rewards", "rewards", needs = setOf(AppRouteNeed.ONBOARDED)),
        AppRoute("paywall", "premium", needs = setOf(AppRouteNeed.ONBOARDED, AppRouteNeed.SIGNED_IN)),
    ),
)

private class Harness(
    val storage: AppLinksStorage = InMemoryAppLinksStorage(),
    attribution: AttributionReporter? = null,
) {
    val events = mutableListOf<LinkEvent>()
    val opened = mutableListOf<AppRouteDestination>()
    var starts = 0
    var now = 1_800_000_000_000L
    val links = AppLinks(testRoutes, attribution, storage, openStart = { starts += 1 }, record = { events += it }, clock = { now })

    init {
        for (id in listOf("habit_template", "rewards", "paywall")) links.register(id) { opened += it }
    }
}

private fun opened(kind: String, code: String?, route: String?): LinkEvent = LinkEvent(
    "link_opened",
    buildMap {
        put("kind", LinkEventValue.Text(kind))
        code?.let { put("code", LinkEventValue.Text(it)) }
        if (route != null) put("route", LinkEventValue.Text(route)) else put("unknown_route", LinkEventValue.Flag(true))
    },
)

class AppLinksRoutingTest {
    @Test
    fun aKnownRouteOpensAtOnceAndIsCounted() {
        val h = Harness()
        assertTrue(h.links.handle("https://gohobishukan.com/app/habits/new/reading?c=Ab3dEf7h"))
        assertEquals(listOf(AppRouteDestination("habit_template", mapOf("template" to "reading"))), h.opened)
        assertEquals(listOf(opened("app", "Ab3dEf7h", "habit_template")), h.events)
        assertEquals(LinkFactValue.Text("habit_template"), h.links.facts["last_link_route"])
        assertEquals(LinkFactValue.Count(0), h.links.facts["days_since_link_open"])
    }

    @Test
    fun otherUrlsAreLeftToTheApp() {
        val h = Harness()
        assertFalse(h.links.handle("https://gohobishukan.com/l/Ab3dEf7h"))
        assertFalse(h.links.handle("https://example.com/app/rewards"))
        assertTrue(h.events.isEmpty())
    }

    @Test
    fun aRouteThisVersionDoesNotKnowOpensTheStart() {
        val h = Harness()
        assertTrue(h.links.handle("https://gohobishukan.com/app/new-screen?c=Ab3dEf7h"))
        assertTrue(h.opened.isEmpty())
        assertEquals(1, h.starts)
        assertEquals(listOf(opened("app", "Ab3dEf7h", null)), h.events)
    }

    @Test
    fun aRouteWaitsForItsNeedsAndSurvivesARelaunch() {
        val storage = InMemoryAppLinksStorage()
        val first = Harness(storage)
        assertTrue(first.links.handle("gohobi://app/premium"))
        assertTrue(first.opened.isEmpty())
        assertEquals(AppRouteDestination("paywall"), first.links.pendingDestination)

        val second = Harness(storage)
        assertEquals(AppRouteDestination("paywall"), second.links.pendingDestination)
        second.links.markReady(AppRouteNeed.ONBOARDED)
        assertTrue(second.opened.isEmpty())
        second.links.markReady(AppRouteNeed.SIGNED_IN)
        assertEquals(listOf(AppRouteDestination("paywall")), second.opened)
        assertNull(second.links.pendingDestination)
    }

    @Test
    fun daysSinceTheLastLinkCountWholeDays() {
        val h = Harness()
        h.links.handle("https://gohobishukan.com/app/habits/new/walking")
        h.now += 86_400_000L * 2 + 3_600_000L
        assertEquals(LinkFactValue.Count(2), h.links.facts["days_since_link_open"])
    }

    @Test
    fun theReferrerDestinationOpensOnceWhenReady() {
        val h = Harness()
        val answer = Attribution(Attribution.MatchedBy.PLAY_INSTALL_REFERRER, "x_post", "social", code = "Ab3dEf7h", destination = AppRouteDestination("rewards"))
        h.links.deliver(answer)
        assertTrue(h.opened.isEmpty())
        assertTrue(h.events.isEmpty())
        h.links.markReady(AppRouteNeed.ONBOARDED)
        assertEquals(listOf(AppRouteDestination("rewards")), h.opened)
        assertEquals(listOf(opened("deferred", "Ab3dEf7h", "rewards")), h.events)
        assertEquals(LinkFactValue.Text("x_post"), h.links.facts["last_link_channel"])
        h.links.deliver(answer)
        h.links.markReady(AppRouteNeed.ONBOARDED)
        assertEquals(1, h.opened.size)
    }

    @Test
    fun acquisitionFactsComeFromTheAnswer() = runTest {
        val resolver = AttributionResolver {
            AttributionResolution.Decided(
                Attribution(Attribution.MatchedBy.PLAY_INSTALL_REFERRER, "x_post", "social", "spring", destination = AppRouteDestination("rewards")),
            )
        }
        val reporter = AttributionReporter("i", "1.0.0", resolver, InMemoryAttributionStorage(), urlGraceMillis = 1, sleep = {})
        val h = Harness(attribution = reporter)
        reporter.reportIfNeeded()
        assertEquals(LinkFactValue.Text("x-post"), h.links.facts["acq_channel"])
        assertEquals(LinkFactValue.Text("social"), h.links.facts["acq_kind"])
        assertEquals(LinkFactValue.Text("spring"), h.links.facts["acq_campaign"])
        assertEquals(LinkFactValue.Text("play_referrer"), h.links.facts["acq_matched_by"])
        assertEquals(LinkFactValue.Text("rewards"), h.links.facts["acq_route"])
    }
}

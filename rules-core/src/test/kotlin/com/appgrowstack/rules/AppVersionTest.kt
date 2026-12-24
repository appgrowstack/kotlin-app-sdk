package com.appgrowstack.rules

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppVersionTest {
    @Test
    fun readsOneToFourPartsAndTwoOrThreeInASet() {
        assertEquals(AppVersion(3, 10, 0), AppVersion.parse("3.10"))
        assertEquals(AppVersion(3), AppVersion.parse("3"))
        assertEquals(AppVersion(3, 3, 0), AppVersion.parse("3.3.0.1"))
        for (broken in listOf("", "3.", "3.x", "-1.0", "1.2.3.4.5", "1.2.3.x", "99999999999.0")) assertNull(AppVersion.parse(broken), broken)
        for (broken in listOf("3", "3.3.0.1", "3.x")) assertNull(AppVersion.parseAppVersion(broken), broken)
    }

    @Test
    fun aRangeStartsAtMinAndLeavesOutTheExcluded() {
        val range = AppVersionRange(AppVersion(3, 3), listOf(AppVersion(4)))
        assertEquals(listOf(true, false, true, false), listOf("3.3", "4.0.0", "4.0.1", "3.2.9").map { AppVersion.parse(it)!! in range })
        assertTrue(AppVersion(3, 10) > AppVersion(3, 9, 9))
    }

    @Test
    fun oneBrokenPlatformBreaksTheWholeRange() {
        fun platforms(text: String) = AppVersionRange.platforms(Json.parseToJsonElement(text))
        assertEquals(
            mapOf("android" to AppVersionRange(AppVersion(3, 3), listOf(AppVersion(4)))),
            platforms("""{"android":{"min":"3.3","exclude":["4.0"]}}"""),
        )
        assertNull(platforms("""{"android":{"min":"3.3","exclude":[]},"ios":{"min":"3","exclude":[]}}"""))
        assertNull(platforms("""{"android":{"min":"3.3"}}"""))
        assertNull(platforms("[]"))
    }
}

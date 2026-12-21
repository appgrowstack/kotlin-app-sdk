package com.appgrowstack.sessions

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionLaunchGuardTest {
    private val dir = Files.createTempDirectory("launch").toFile()

    private fun launch(version: String = "1.0.0 7 0.28.0") = SessionLaunchGuard(dir, version)

    @AfterTest
    fun clean() { dir.deleteRecursively() }

    @Test
    fun twoLaunchesInARowThatNeverSettleStopTheRestOfThatVersion() {
        assertTrue(launch().begin())
        assertTrue(launch().begin())
        assertFalse(launch().begin())
        assertFalse(launch().begin())
        assertTrue(launch("1.0.1 8 0.28.0").begin())
        assertEquals(1, launch("1.0.1 8 0.28.0").unfinishedLaunches)
    }

    @Test
    fun aLaunchThatSettlesStartsTheCountAgain() {
        assertTrue(launch().begin())
        assertTrue(launch().begin())
        launch().finish()
        assertTrue(launch().begin())
        assertTrue(launch().begin())
        assertFalse(launch().begin())
    }

    @Test
    fun aBrokenMarkCountsAsNone() {
        for (text in listOf("", "x", "2", "-9\n1.0.0 7 0.28.0", "\n\n", "99999999999999\n1.0.0 7 0.28.0")) {
            launch().file.apply { parentFile.mkdirs() }.writeText(text)
            assertTrue(launch().begin())
            assertEquals(1, launch().unfinishedLaunches)
        }
    }

    @Test
    fun aPlaceThatCannotBeWrittenDoesNotStopTheRecording() {
        File(dir, "sessions").writeText("")
        repeat(3) { assertTrue(launch().begin()) }
        launch().finish()
    }
}

package com.appgrowstack.environment

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppEnvironmentTest {
    @Test
    fun debuggableWinsOverEverything() {
        assertEquals(AppEnvironment.Reason.DEBUGGABLE, AppEnvironment.resolve(debuggable = true, playTest = false, installer = "com.android.vending").reason)
    }

    @Test
    fun aPlayTestBuildIsSandboxEvenFromPlay() {
        val env = AppEnvironment.resolve(debuggable = false, playTest = true, installer = "com.android.vending")
        assertEquals(AppEnvironment.Reason.PLAY_TEST, env.reason)
        assertEquals("play_test", env.channel)
        assertEquals("sandbox/play_test", env.header)
    }

    @Test
    fun onlyAReleaseBuildFromPlayIsProduction() {
        val play = AppEnvironment.resolve(debuggable = false, playTest = false, installer = "com.android.vending")
        assertEquals(AppEnvironment.Value.PRODUCTION, play.value)
        assertEquals("play", play.channel)
        assertEquals(AppEnvironment.Reason.SIDELOADED, AppEnvironment.resolve(debuggable = false, playTest = false, installer = null).reason)
        assertEquals(AppEnvironment.Reason.SIDELOADED, AppEnvironment.resolve(debuggable = false, playTest = false, installer = "com.google.android.packageinstaller").reason)
    }

    @Test
    fun theTableMatchesTheServer() {
        val production = AppEnvironment.Reason.entries.filter { AppEnvironment(it).value == AppEnvironment.Value.PRODUCTION }
        assertEquals(listOf(AppEnvironment.Reason.APP_STORE, AppEnvironment.Reason.PLAY_STORE), production)
        assertTrue(AppEnvironment(AppEnvironment.Reason.SIMULATOR).isSandbox)
        assertEquals(AppEnvironment.Reason.SIMULATOR, AppEnvironment.Reason.of("simulator"))
    }
}

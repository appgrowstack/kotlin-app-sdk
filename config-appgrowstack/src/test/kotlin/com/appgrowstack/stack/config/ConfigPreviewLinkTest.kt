package com.appgrowstack.stack.config

import com.appgrowstack.stack.MemoryAppGrowStackStorage
import com.appgrowstack.config.ConfigFetchResult
import com.appgrowstack.config.ConfigPreview
import com.appgrowstack.config.RemoteConfigValues
import com.appgrowstack.config.testing.FakeConfigSetSource
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackServer
import com.appgrowstack.stack.handlePreview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConfigPreviewLinkTest {
    @Test
    fun aPreviewLinkForcesTheVariantOnTheConfig() {
        val stack = AppGrowStack(
            "pk_KUdMabcdefghijklmnopqrst", emptyList(), AppGrowStackServer.Staging, installId = "a1", deviceId = "abc",
            app = AppGrowStackApp(version = "2.4.0", build = "240", environment = AppEnvironment(AppEnvironment.Reason.DEBUGGABLE), lang = "ja"),
        storage = MemoryAppGrowStackStorage(), )
        val config = RemoteConfigValues(source = FakeConfigSetSource(ConfigFetchResult.NotModified), assignment = { stack.configAssignment() }, facts = { emptyMap() })
        stack.usePreview(config)
        assertTrue(config.preview.isEmpty)
        assertTrue(stack.handlePreview("https://gohobishukan.com/app/preview/experiment=exp-title:bold"))
        assertEquals(ConfigPreview(mapOf("exp-title" to "bold")), config.preview)
    }
}

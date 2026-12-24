package com.appgrowstack.stack.notices

import com.appgrowstack.stack.MemoryAppGrowStackStorage
import com.appgrowstack.environment.AppEnvironment

import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.AppGrowStackResponse
import kotlinx.coroutines.test.runTest
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NoticesAppGrowStackTest {
    private val app = AppGrowStackApp(version = "3.4.0", build = "140", environment = AppEnvironment(AppEnvironment.Reason.PLAY_STORE), lang = "ja")

    private fun stack(answer: (AppGrowStackRequest) -> AppGrowStackResponse) =
        AppGrowStack("pk_KUdMabcdefghijklmnopqrst", emptyList(), installId = "A1B2C3D4-0000-4000-8000-00000000000F", app = app, http = { answer(it) }, storage = MemoryAppGrowStackStorage())

    @Test
    fun feedAsksWithTheDeviceValues() = runTest {
        val sent = mutableListOf<AppGrowStackRequest>()
        val feed = stack { sent += it; AppGrowStackResponse(200, """{"notices":[{"id":"a","kind":"feature","importance":"normal","title":"t","body":"b","image":null,"link":{"kind":"route","route":"weekly","label":null},"published_at":1765000000000,"ends_at":1767600000000,"read":false}],"unread":1,"card":null}""".toByteArray()) }
            .noticeSource().feed()
        assertEquals(listOf("a"), feed.notices.map { it.id })
        val uri = URI(sent.single().url)
        assertEquals("/v1/notices", uri.path)
        assertEquals("lang=ja&platform=android&app_version=3.4.0", uri.rawQuery)
        assertEquals("Bearer pk_KUdMabcdefghijklmnopqrst", sent.single().headers["Authorization"])
        assertEquals("a1b2c3d4-0000-4000-8000-00000000000f", sent.single().headers["AppGrowStack-Install"])
        assertTrue(sent.single().headers.getValue("AppGrowStack-Client").startsWith("android/3.4.0/kotlin-app-notices/"))
    }

    @Test
    fun markReadSendsIdsInChunksOfFifty() = runTest {
        val sent = mutableListOf<AppGrowStackRequest>()
        val unread = stack { sent += it; AppGrowStackResponse(200, """{"unread":4}""".toByteArray()) }
            .noticeSource().markRead((0 until 60).map { "n$it" })
        assertEquals(4, unread)
        assertEquals(2, sent.size)
        assertEquals("application/json", sent[0].headers["Content-Type"])
        assertTrue(sent[1].body!!.toString(Charsets.UTF_8).startsWith("{\"ids\":[\"n50\""))
    }

    @Test
    fun errorsAreTyped() = runTest {
        val e = assertFailsWith<NoticesAppGrowStackException.Rejected> { stack { AppGrowStackResponse(503, ByteArray(0)) }.noticeSource().feed() }
        assertEquals(503, e.status)
        assertFailsWith<NoticesAppGrowStackException.Transport> { stack { error("offline") }.noticeSource().markRead(listOf("a")) }
    }
}

package com.appgrowstack.stack.notifications

import com.appgrowstack.stack.MemoryAppGrowStackStorage
import com.appgrowstack.environment.AppEnvironment

import com.appgrowstack.notifications.InMemoryPendingOpenStore
import com.appgrowstack.notifications.NotificationOpen
import com.appgrowstack.notifications.NotificationsSdk
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackHttp
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.AppGrowStackResponse
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NotificationsAppGrowStackTest {
    private val app = AppGrowStackApp(version = "3.3.0", build = "1", environment = AppEnvironment(AppEnvironment.Reason.PLAY_STORE), lang = "ja")

    @Test
    fun anOpenIsPostedAndARetryLaterIsKept() = runTest {
        val sent = mutableListOf<AppGrowStackRequest>()
        var status = 503
        val stack = AppGrowStack("pk_x", emptyList(), installId = "A1", app = app, http = AppGrowStackHttp { sent += it; AppGrowStackResponse(status, ByteArray(0)) }, storage = MemoryAppGrowStackStorage())
        val store = InMemoryPendingOpenStore()
        val opens = stack.notificationOpens(store)
        opens.opened(NotificationOpen("s1", null))
        assertEquals(listOf("s1"), store.load())
        status = 204
        opens.retryPending()
        assertEquals(emptyList(), store.load())
        val last = sent.last()
        assertEquals("POST", last.method)
        assertTrue(last.url.endsWith("/v1/notify/opened"))
        assertEquals("""{"send_id":"s1"}""", last.body!!.decodeToString())
        assertEquals("android/3.3.0/kotlin-app-notifications/${NotificationsSdk.VERSION}", last.headers["AppGrowStack-Client"])
    }

    @Test
    fun aRejectedOpenIsNotKept() = runTest {
        val stack = AppGrowStack("pk_x", emptyList(), installId = "A1", app = app, http = AppGrowStackHttp { AppGrowStackResponse(400, ByteArray(0)) }, storage = MemoryAppGrowStackStorage())
        val store = InMemoryPendingOpenStore()
        stack.notificationOpens(store).opened(NotificationOpen("s1", null))
        assertEquals(emptyList(), store.load())
    }
}

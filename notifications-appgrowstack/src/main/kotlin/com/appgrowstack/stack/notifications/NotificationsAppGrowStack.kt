package com.appgrowstack.stack.notifications

import com.appgrowstack.notifications.NotificationOpens
import com.appgrowstack.notifications.NotificationsSdk
import com.appgrowstack.notifications.PendingOpenStore
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackAnswer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

public class NotificationOpenFailure(public val status: Int) : Exception("notify opened: HTTP $status")

public class AppGrowStackNotificationOpenReporter(private val stack: AppGrowStack) {
    public suspend fun report(sendId: String): Unit = withContext(Dispatchers.IO) {
        val body = JsonObject(mapOf("send_id" to JsonPrimitive(sendId))).toString().toByteArray(Charsets.UTF_8)
        val response = stack.send(stack.request("POST", "/v1/notify/opened", NotificationsSdk.NAME, NotificationsSdk.VERSION, body = body, contentType = "application/json"))
        if (AppGrowStackAnswer.of(response.status) == AppGrowStackAnswer.RetryLater) throw NotificationOpenFailure(response.status)
    }
}

public fun AppGrowStack.notificationOpenReporter(): AppGrowStackNotificationOpenReporter = AppGrowStackNotificationOpenReporter(this)

public fun AppGrowStack.notificationOpens(store: PendingOpenStore, onFailure: (Exception) -> Unit = {}): NotificationOpens =
    NotificationOpens(notificationOpenReporter()::report, store, onFailure = onFailure)

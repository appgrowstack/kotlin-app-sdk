package com.appgrowstack.stack.notices

import com.appgrowstack.notices.NoticeFeed
import com.appgrowstack.notices.NoticeSource
import com.appgrowstack.notices.NoticesSdk
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.putJsonArray
import kotlin.coroutines.cancellation.CancellationException

public sealed class NoticesAppGrowStackException(message: String) : Exception(message) {
    public class Transport(message: String) : NoticesAppGrowStackException(message)
    public class Rejected(public val status: Int) : NoticesAppGrowStackException("status $status")
    public class Unreadable : NoticesAppGrowStackException("unreadable answer")
}

public class AppGrowStackNoticeSource(private val stack: AppGrowStack) : NoticeSource {
    override suspend fun feed(): NoticeFeed {
        val request = stack.request(
            "GET", "/v1/notices", NoticesSdk.NAME, NoticesSdk.VERSION,
            query = linkedMapOf("lang" to stack.app.lang, "platform" to stack.app.platform, "app_version" to stack.app.version),
        )
        val text = send(request)
        return try { NoticeFeed.decode(text) } catch (e: Exception) { throw NoticesAppGrowStackException.Unreadable() }
    }

    override suspend fun markRead(ids: List<String>): Int {
        var unread = 0
        for (chunk in ids.chunked(50)) {
            val body = buildJsonObject { putJsonArray("ids") { chunk.forEach { add(it) } } }.toString().toByteArray(Charsets.UTF_8)
            val text = send(stack.request("POST", "/v1/notices/read", NoticesSdk.NAME, NoticesSdk.VERSION, body = body, contentType = "application/json"))
            unread = try {
                Json.parseToJsonElement(text).jsonObject.getValue("unread").jsonPrimitive.int
            } catch (e: Exception) {
                throw NoticesAppGrowStackException.Unreadable()
            }
        }
        return unread
    }

    private suspend fun send(request: AppGrowStackRequest): String = withContext(Dispatchers.IO) {
        val response = try {
            stack.send(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw NoticesAppGrowStackException.Transport(e.message ?: e.toString())
        }
        if (response.status !in 200..299) throw NoticesAppGrowStackException.Rejected(response.status)
        response.body.toString(Charsets.UTF_8)
    }
}

public fun AppGrowStack.noticeSource(): AppGrowStackNoticeSource = AppGrowStackNoticeSource(this)

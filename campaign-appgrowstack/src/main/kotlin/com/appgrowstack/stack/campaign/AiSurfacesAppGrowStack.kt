package com.appgrowstack.stack.campaign

import com.appgrowstack.campaign.AiSurfaceRequest
import com.appgrowstack.campaign.AiSurfaceSource
import com.appgrowstack.campaign.AiSurfaceStorage
import com.appgrowstack.campaign.AiSurfaces
import com.appgrowstack.campaign.CampaignSdk
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.AppGrowStackStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

public class AppGrowStackAiSurfaceFailure(public val status: Int) : Exception("ai surface failed with $status")

public class AppGrowStackAiSurfaceSource(
    private val stack: AppGrowStack,
    private val userToken: suspend () -> String?,
    private val connections: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : AiSurfaceSource {
    override fun person(): String? = stack.adoptedPerson()

    override suspend fun userToken(): String? = userToken.invoke()

    override fun compose(request: AiSurfaceRequest, userToken: String): Flow<ByteArray> = flow {
        val stream = stack.open(request("/v1/ai/surfaces", request.toJson().toString(), userToken, accept = "text/event-stream"))
        val chunks = Channel<ByteArray>(WAITING_CHUNKS)
        connections.launch { chunks.close(runCatching { stream.copyTo(chunks) }.exceptionOrNull()) }
        try {
            for (chunk in chunks) emit(chunk)
        } finally {
            chunks.cancel()
            connections.launch { runCatching { stream.close() } }
        }
    }

    override suspend fun reportBad(call: String, userToken: String) {
        val status = withContext(Dispatchers.IO) { stack.send(request("/v1/ai/calls/$call/feedback", """{"rating":"bad"}""", userToken)).status }
        if (status !in 200..299) throw AppGrowStackAiSurfaceFailure(status)
    }

    private suspend fun AppGrowStackStream.copyTo(chunks: Channel<ByteArray>) {
        val status = connect()
        if (status !in 200..299) throw AppGrowStackAiSurfaceFailure(status)
        while (true) {
            chunks.send(read() ?: return)
        }
    }

    private fun request(path: String, json: String, userToken: String, accept: String? = null): AppGrowStackRequest {
        val body = json.toByteArray(Charsets.UTF_8)
        val base = stack.request("POST", path, CampaignSdk.NAME, CampaignSdk.VERSION, body = body, contentType = "application/json")
        val headers = base.headers + listOfNotNull(USER_HEADER to userToken, accept?.let { "Accept" to it })
        return AppGrowStackRequest(base.method, base.url, headers, body)
    }

    public companion object {
        public const val USER_HEADER: String = "AppGrowStack-User"
        internal const val WAITING_CHUNKS = 8
    }
}

public fun AppGrowStack.aiSurfaces(userToken: suspend () -> String?, storage: AiSurfaceStorage): AiSurfaces = AiSurfaces(aiSurfaceSource(userToken), storage)

public fun AppGrowStack.aiSurfaceSource(userToken: suspend () -> String?): AppGrowStackAiSurfaceSource = AppGrowStackAiSurfaceSource(this, userToken)

package com.appgrowstack.stack.sessions

import com.appgrowstack.sessions.AppSessions
import com.appgrowstack.sessions.SessionBatch
import com.appgrowstack.sessions.SessionDiagnostic
import com.appgrowstack.sessions.SessionDiagnosticReply
import com.appgrowstack.sessions.SessionDiagnosticSink
import com.appgrowstack.sessions.SessionJson
import com.appgrowstack.sessions.SessionLiveOffer
import com.appgrowstack.sessions.SessionReplayMode
import com.appgrowstack.sessions.SessionReplaySink
import com.appgrowstack.sessions.SessionReplayUpload
import com.appgrowstack.sessions.SessionReplayUploadReply
import com.appgrowstack.sessions.SessionReplayUploadRules
import com.appgrowstack.sessions.SessionSink
import com.appgrowstack.sessions.SessionSinkReply
import com.appgrowstack.sessions.SessionsSdk
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackAnswer
import com.appgrowstack.stack.AppGrowStackRequest
import java.io.IOException

public const val SESSION_INSTALL_HEADER: String = "X-Session-Install"

public const val SESSION_UPLOAD_HEADER: String = "X-Session-Upload"

public const val SESSION_SEGMENT_CONTENT_TYPE: String = "application/vnd.appgrowstack.replay-segment"

public class AppGrowStackSessionSink(private val stack: AppGrowStack) : SessionSink {
    public class Failure(public val status: Int, call: String = "POST /v1/sessions/batches") : IOException("$call answered $status")

    override fun send(batch: SessionBatch): SessionSinkReply {
        val sent = batch.copy(session = batch.session.copy(installId = stack.installId))
        val request = stack.request(
            "POST",
            "/v1/sessions/batches",
            SessionsSdk.NAME,
            SessionsSdk.VERSION,
            body = sent.jsonText().toByteArray(Charsets.UTF_8),
            contentType = "application/json",
        )
        val response = stack.send(request)
        if (response.status == 204) return SessionSinkReply.Disabled
        return when (AppGrowStackAnswer.of(response.status)) {
            AppGrowStackAnswer.Accepted -> readAnswer(response.body.toString(Charsets.UTF_8)) ?: SessionSinkReply.Accepted()
            AppGrowStackAnswer.Rejected -> SessionSinkReply.Accepted()
            AppGrowStackAnswer.RetryLater -> throw Failure(response.status)
        }
    }

    override fun diagnosticSink(): SessionDiagnosticSink = AppGrowStackDiagnosticSink(stack)

    private fun readAnswer(text: String): SessionSinkReply.Accepted? {
        val json = runCatching { SessionJson.parse(text) }.getOrNull() as? Map<*, *> ?: return null
        var replay = when (json["replay"]) {
            "record" -> SessionReplayMode.RECORD
            "buffer" -> SessionReplayMode.BUFFER
            else -> return null
        }
        val policy = json["policy"] as? Map<*, *>
        if ((policy?.get("replay") as? Map<*, *>)?.get("enabled") == false) replay = SessionReplayMode.NONE
        val keep = (policy?.get("events") as? Map<*, *>)?.get("keep_props") as? Map<*, *>
        val keepProps = keep?.entries?.associate { (name, props) ->
            name.toString() to ((props as? List<*>)?.map { it.toString() } ?: emptyList())
        }
        val uploadToken = (json["upload_token"] as? String)?.takeIf { TOKEN.matches(it) }
        val live = (json["live"] as? Map<*, *>)?.let { offer ->
            val token = (offer["token"] as? String)?.takeIf { TOKEN.matches(it) }
            val url = (offer["url"] as? String)?.takeIf { it.startsWith("wss://") }
            if (token == null || url == null) null else SessionLiveOffer(url, token, liveHeaders())
        }
        return SessionSinkReply.Accepted(replay, keepProps, uploadToken, live)
    }

    private fun liveHeaders(): Map<String, String> =
        stack.request("GET", "/v1/sessions/live", SessionsSdk.NAME, SessionsSdk.VERSION).headers + (SESSION_INSTALL_HEADER to stack.installId)

    private companion object {
        val TOKEN = Regex("^[0-9]{10}\\.[0-9a-f]{64}$")
    }
}

public fun AppGrowStack.sessionSink(): AppGrowStackSessionSink = AppGrowStackSessionSink(this)

public class AppGrowStackDiagnosticSink(private val stack: AppGrowStack) : SessionDiagnosticSink {
    override fun send(diagnostic: SessionDiagnostic): SessionDiagnosticReply {
        val sent = diagnostic.copy(installId = stack.installId)
        val request = stack.request(
            "POST",
            "/v1/sessions/diagnostics",
            SessionsSdk.NAME,
            SessionsSdk.VERSION,
            body = sent.jsonText().toByteArray(Charsets.UTF_8),
            contentType = "application/json",
        )
        val response = stack.send(request)
        return when (AppGrowStackAnswer.of(response.status)) {
            AppGrowStackAnswer.Accepted -> SessionDiagnosticReply.STORED
            AppGrowStackAnswer.Rejected -> SessionDiagnosticReply.DROPPED
            AppGrowStackAnswer.RetryLater -> throw AppGrowStackSessionSink.Failure(response.status, "POST /v1/sessions/diagnostics")
        }
    }
}

public fun AppGrowStack.sessionDiagnosticSink(): AppGrowStackDiagnosticSink = AppGrowStackDiagnosticSink(this)

public class AppGrowStackReplaySink(private val stack: AppGrowStack) : SessionReplaySink {
    override fun upload(segment: SessionReplayUpload): SessionReplayUploadReply {
        val token = segment.uploadToken ?: return SessionReplayUploadReply.FORBIDDEN
        val base = stack.request(
            "PUT",
            "/v1/sessions/${segment.sessionId}/segments/${segment.seq}",
            SessionsSdk.NAME,
            SessionsSdk.VERSION,
            body = segment.bytes,
            contentType = SESSION_SEGMENT_CONTENT_TYPE,
        )
        val request = AppGrowStackRequest(
            base.method, base.url,
            base.headers + mapOf(SESSION_INSTALL_HEADER to stack.installId, SESSION_UPLOAD_HEADER to token),
            base.body,
        )
        val response = stack.send(request)
        return SessionReplayUploadRules.answer(response.status)
            ?: throw AppGrowStackSessionSink.Failure(response.status, "PUT /v1/sessions/:session_id/segments/:seq")
    }
}

public fun AppGrowStack.sessionReplaySink(): AppGrowStackReplaySink = AppGrowStackReplaySink(this)

public const val SESSION_ID_PROP: String = "session_id"

public const val SCREEN_PROP: String = "screen"

public fun sessionEventProps(sessions: AppSessions?): Map<String, String> {
    if (sessions == null) return emptyMap()
    val props = LinkedHashMap<String, String>(2)
    sessions.currentSessionId?.takeIf { it.isNotEmpty() }?.let { props[SESSION_ID_PROP] = it }
    sessions.currentScreen?.takeIf { it.isNotEmpty() }?.let { props[SCREEN_PROP] = it }
    return props
}

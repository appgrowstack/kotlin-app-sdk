package com.appgrowstack.sessions

public class SessionReplayUpload(
    public val sessionId: String,
    public val seq: Int,
    public val installId: String,
    public val uploadToken: String?,
    public val bytes: ByteArray,
) {
    override fun toString(): String = "SessionReplayUpload(sessionId=$sessionId, seq=$seq, bytes=${bytes.size})"
}

public enum class SessionReplayUploadReply {
    UPLOADED,

    REJECTED,

    FORBIDDEN,
}

public fun interface SessionReplaySink {
    public fun upload(segment: SessionReplayUpload): SessionReplayUploadReply
}

public enum class SessionNetworkKind {
    NONE,

    UNMETERED,

    METERED,
}

public fun interface SessionNetwork {
    public fun current(): SessionNetworkKind

    public companion object {
        public val UNMETERED: SessionNetwork = SessionNetwork { SessionNetworkKind.UNMETERED }
    }
}

public data class SessionLiveOffer(val url: String, val token: String, val headers: Map<String, String> = emptyMap())

public fun interface SessionLiveTransport {
    public fun open(offer: SessionLiveOffer, listener: SessionLiveListener): SessionLiveConnection
}

public interface SessionLiveConnection {
    public fun sendText(text: String): Boolean

    public fun sendBinary(bytes: ByteArray): Boolean

    public fun close()
}

public interface SessionLiveListener {
    public fun opened()

    public fun message(text: String)

    public fun closed()
}

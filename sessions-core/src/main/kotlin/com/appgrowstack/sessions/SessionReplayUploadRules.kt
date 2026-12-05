package com.appgrowstack.sessions

public object SessionReplayUploadRules {
    public enum class Step { SEND, SKIP_SESSION, STOP }

    public fun step(record: SessionReplayRecord, network: SessionNetworkKind, meteredUsedToday: Long, segmentBytes: Long, meteredDailyBytes: Long): Step = when {
        network == SessionNetworkKind.NONE -> Step.STOP
        record.uploadToken == null || !record.sends -> Step.SKIP_SESSION
        network == SessionNetworkKind.METERED && meteredUsedToday + segmentBytes > meteredDailyBytes -> Step.STOP
        else -> Step.SEND
    }

    public fun answer(status: Int): SessionReplayUploadReply? = when (status) {
        in 200..299 -> SessionReplayUploadReply.UPLOADED
        403, 404 -> SessionReplayUploadReply.FORBIDDEN
        401, 408, 429 -> null
        in 400..499 -> SessionReplayUploadReply.REJECTED
        else -> null
    }
}

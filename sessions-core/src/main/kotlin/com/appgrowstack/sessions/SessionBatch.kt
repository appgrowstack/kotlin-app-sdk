package com.appgrowstack.sessions

import com.appgrowstack.environment.AppEnvironment

public data class SessionScreen(val w: Double, val h: Double, val scale: Double)

public data class SessionDeviceInfo(
    val installId: String? = null,
    val uid: String? = null,
    val platform: SessionPlatform = SessionPlatform.ANDROID,
    val appVersion: String,
    val build: String,
    val environment: AppEnvironment,
    val lang: String,
    val region: String,
    val timeZone: String,
    val osVersion: String,
    val deviceModel: String,
    val screen: SessionScreen,
    val sdkVersion: String = SessionsSdk.VERSION,
) {
    public companion object
}

public data class SessionDevice(
    val sessionId: String,
    val startedAt: Long,
    val installId: String,
    val info: SessionDeviceInfo,
) {
    public fun toJson(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "session_id" to sessionId,
        "started_at" to startedAt,
        "install_id" to installId,
    ).apply {
        info.uid?.let { put("uid", it) }
        put("platform", info.platform.wire)
        put("app_version", info.appVersion)
        put("build", info.build)
        put("channel", info.environment.channel)
        put("environment", info.environment.value.wire)
        put("environment_reason", info.environment.reason.wire)
        put("lang", info.lang)
        put("region", info.region)
        put("time_zone", info.timeZone)
        put("os_version", info.osVersion)
        put("device_model", info.deviceModel)
        put("screen", mapOf("w" to info.screen.w, "h" to info.screen.h, "scale" to info.screen.scale))
        put("sdk_version", info.sdkVersion)
    }

    public companion object {
        public fun fromJson(json: Map<String, Any?>): SessionDevice {
            val screen = json["screen"].asMap()
            return SessionDevice(
                sessionId = json["session_id"] as String,
                startedAt = json["started_at"].asLong(),
                installId = json["install_id"] as String,
                info = SessionDeviceInfo(
                    uid = json["uid"] as String?,
                    platform = SessionPlatform.of(json["platform"] as String),
                    appVersion = json["app_version"] as String,
                    build = json["build"] as String,
                    environment = AppEnvironment(AppEnvironment.Reason.of(json["environment_reason"] as String?) ?: AppEnvironment.Reason.DEBUGGABLE),
                    lang = json["lang"] as String,
                    region = json["region"] as String,
                    timeZone = json["time_zone"] as String,
                    osVersion = json["os_version"] as String,
                    deviceModel = json["device_model"] as String,
                    screen = SessionScreen(screen["w"].asDouble(), screen["h"].asDouble(), screen["scale"].asDouble()),
                    sdkVersion = json["sdk_version"] as String,
                ),
            )
        }
    }
}

public data class SessionBatch(val session: SessionDevice, val seq: Int, val events: List<SessionEvent>) {
    public fun toJson(): Map<String, Any?> = linkedMapOf(
        "session" to session.toJson(),
        "seq" to seq,
        "events" to events.map { it.toJson() },
    )

    public fun jsonText(): String = SessionJson.encode(toJson())

    public companion object {
        public fun fromJson(json: Map<String, Any?>): SessionBatch = SessionBatch(
            SessionDevice.fromJson(json["session"].asMap()),
            json["seq"].asInt(),
            json["events"].asList().map { SessionEvent.fromJson(it.asMap()) },
        )
    }
}

public sealed interface SessionSinkReply {
    public data class Accepted(
        val replay: SessionReplayMode? = null,
        val keepProps: Map<String, List<String>>? = null,
        val uploadToken: String? = null,
        val live: SessionLiveOffer? = null,
    ) : SessionSinkReply

    public data object Disabled : SessionSinkReply
}

public fun interface SessionSink {
    public fun send(batch: SessionBatch): SessionSinkReply

    public fun diagnosticSink(): SessionDiagnosticSink? = null
}

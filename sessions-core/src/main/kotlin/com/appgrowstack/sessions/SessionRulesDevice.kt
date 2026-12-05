package com.appgrowstack.sessions

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

private val versionPattern = Regex("^\\d+\\.\\d+(\\.\\d+)?$")
private val regionPattern = Regex("^[A-Z0-9]{2,3}$")

public const val TAP_SLOP_DP: Double = 10.0

public fun SessionRules.appVersion(name: String?): String = name?.takeIf { versionPattern.matches(it) } ?: "0.0"

public fun SessionRules.build(code: String?): String = (code ?: "0").take(32)

public fun SessionRules.lang(language: String?, script: String?): String {
    val code = language?.ifEmpty { null } ?: "en"
    return if (code == "zh" && !script.isNullOrEmpty()) "$code-$script" else code
}

public fun SessionRules.region(country: String?): String = country?.uppercase()?.takeIf { regionPattern.matches(it) } ?: "ZZ"

public fun SessionRules.deviceModel(model: String?): String = (model ?: "unknown").take(64)

public fun SessionRules.isMainProcess(api: Int, processName: String?, packageName: String): Boolean =
    api < 28 || processName == packageName

public fun SessionRules.isDrag(dxPx: Double, dyPx: Double, density: Double): Boolean =
    hypot(dxPx, dyPx) / density >= TAP_SLOP_DP

public fun SessionRules.replayRest(thermalSevere: Boolean, batteryPercent: Int, charging: Boolean): SessionReplayStopReason? = when {
    thermalSevere -> SessionReplayStopReason.THERMAL
    batteryPercent in 0 until 20 && !charging -> SessionReplayStopReason.BATTERY
    else -> null
}

public fun SessionRules.networkKind(connected: Boolean, unmetered: Boolean): SessionNetworkKind = when {
    !connected -> SessionNetworkKind.NONE
    unmetered -> SessionNetworkKind.UNMETERED
    else -> SessionNetworkKind.METERED
}

public val SessionRules.unreadableNetwork: SessionNetworkKind get() = SessionNetworkKind.METERED

public const val REPLAY_FRAME_WIDTH: Int = 390

public fun SessionRules.replayFrameSize(wPx: Int, hPx: Int, density: Float): SessionPixelSize? {
    if (wPx <= 0 || hPx <= 0) return null
    val d = density.takeIf { it > 0 } ?: 1f
    val scale = minOf(1f / d, REPLAY_FRAME_WIDTH.toFloat() / wPx)
    return SessionPixelSize(max(1, (wPx * scale).roundToInt()), max(1, (hPx * scale).roundToInt()))
}

public fun SessionRules.columnScroll(value: Int, maxValue: Int, viewportHeight: Int): SessionRules.ScrollSample? {
    val height = viewportHeight.toDouble()
    if (height <= 0) return null
    return SessionRules.ScrollSample(value.toDouble(), height, maxValue + height)
}

public fun SessionRules.listScroll(first: Int?, last: Int?, total: Int): SessionRules.ScrollSample? {
    if (first == null || last == null || total <= 0) return null
    return SessionRules.ScrollSample(first.toDouble(), (last - first + 1).toDouble(), total.toDouble(), last)
}

public class SessionPowerReading(private val everyMs: Long = 10_000) {
    private var checkedAt = Long.MIN_VALUE / 2
    private var last: SessionReplayStopReason? = null

    public fun reason(nowMs: Long, read: () -> SessionReplayStopReason?): SessionReplayStopReason? {
        if (nowMs - checkedAt < everyMs) return last
        checkedAt = nowMs
        last = runCatching(read).getOrNull()
        return last
    }
}

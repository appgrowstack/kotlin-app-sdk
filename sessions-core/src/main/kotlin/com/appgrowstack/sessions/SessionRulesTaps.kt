package com.appgrowstack.sessions

import com.appgrowstack.sessions.SessionRules.After
import com.appgrowstack.sessions.SessionRules.AfterKind
import com.appgrowstack.sessions.SessionRules.NormalizedTap
import com.appgrowstack.sessions.SessionRules.Rage
import com.appgrowstack.sessions.SessionRules.Tap
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

public fun SessionRules.normalizeTap(x: Double, y: Double, window: SessionRect): NormalizedTap {
    val nx = fraction(x - window.x, window.w)
    val ny = fraction(y - window.y, window.h)
    val col = min(GRID_COLUMNS - 1, nx * GRID_COLUMNS / 10000)
    val row = min(GRID_ROWS - 1, ny * GRID_ROWS / 10000)
    return NormalizedTap(nx, ny, window.size.orientation, col, row, row * GRID_COLUMNS + col)
}

internal fun SessionRules.fraction(value: Double, whole: Double): Int {
    if (whole <= 0) return 0
    val scaled = floor(value * 10000 / whole + 0.5)
    return min(10000.0, max(0.0, scaled)).toInt()
}

public fun SessionRules.rage(taps: List<Tap>, window: SessionSize): List<Rage> {
    val detector = RageDetector(window)
    val found = taps.mapNotNull { detector.add(it) }.toMutableList()
    detector.finish()?.let { found.add(it) }
    return found
}

public fun SessionRules.isDead(capturing: Boolean, tapAt: Long, fingerprintBefore: String, after: List<After>): Boolean {
    if (!capturing) return false
    val inWindow = after.filter { it.t > tapAt && it.t <= tapAt + DEAD_WINDOW_MS }
    if (inWindow.any { it.k == AfterKind.SCREEN || it.k == AfterKind.EVENT }) return false
    val frames = inWindow.filter { it.k == AfterKind.FRAME }
    if (frames.isEmpty()) return false
    return frames.all { it.fingerprint == fingerprintBefore }
}

public class RageDetector(public var window: SessionSize) {
    private val cluster = mutableListOf<SessionRules.Tap>()

    public fun add(tap: SessionRules.Tap): SessionRules.Rage? {
        val origin = cluster.firstOrNull()
        if (origin != null && tap.t - origin.t <= SessionRules.RAGE_WINDOW_MS &&
            hypot(tap.x - origin.x, tap.y - origin.y) <= SessionRules.RAGE_RADIUS
        ) {
            cluster.add(tap)
            return null
        }
        val closed = finish()
        cluster.add(tap)
        return closed
    }

    public fun expire(now: Long): SessionRules.Rage? {
        val origin = cluster.firstOrNull() ?: return null
        return if (now - origin.t > SessionRules.RAGE_WINDOW_MS) finish() else null
    }

    public fun finish(): SessionRules.Rage? {
        val taps = cluster.toList()
        cluster.clear()
        if (taps.size < SessionRules.RAGE_MIN_TAPS) return null
        val origin = taps.first()
        return SessionRules.Rage(taps[2].t, SessionRules.fraction(origin.x, window.w), SessionRules.fraction(origin.y, window.h), taps.size)
    }
}

public fun SessionRules.tapTarget(x: Double, y: Double, marks: List<SessionRules.TapMark>): String? {
    val under = marks.filter { it.contains(x, y) }
    var front: List<String> = emptyList()
    for (mark in under) if (mark.name == null && mark.layers.size >= front.size) front = mark.layers
    var best: SessionRules.TapMark? = null
    for (mark in under) {
        if (mark.name == null || mark.layers != front) continue
        val area = mark.frame.w * mark.frame.h
        if (area <= (best?.let { it.frame.w * it.frame.h } ?: Double.MAX_VALUE)) best = mark
    }
    return best?.name
}

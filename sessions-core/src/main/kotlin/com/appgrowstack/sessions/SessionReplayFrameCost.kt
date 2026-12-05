package com.appgrowstack.sessions

public class SessionReplayFrameCost(
    public val slowP95Ms: Double = 16.0,
    public val verySlowP95Ms: Double = 33.0,
    public var stopP95Ms: Double? = 100.0,
    public val warmUpFrames: Int = 3,
    public val window: Int = 30,
    public val minFrames: Int = 10,
) {
    public enum class Verdict {
        NORMAL,
        SLOW,
        VERY_SLOW,
        DEGRADED,
    }

    private var skipped = 0
    private val durations = ArrayDeque<Double>()

    public var verdict: Verdict = Verdict.NORMAL
        private set

    public fun intervalMs(live: Boolean): Long = when {
        live -> 500L
        else -> when (verdict) {
            Verdict.NORMAL -> 1000L
            Verdict.SLOW -> 2000L
            Verdict.VERY_SLOW, Verdict.DEGRADED -> 5000L
        }
    }

    public fun add(ms: Double): Verdict {
        if (verdict == Verdict.DEGRADED) return verdict
        if (!ms.isFinite() || ms < 0) return verdict
        if (skipped < warmUpFrames) {
            skipped++
            return verdict
        }
        durations.addLast(ms)
        while (durations.size > window) durations.removeFirst()
        if (durations.size < minFrames) return verdict
        val sorted = durations.sorted()
        val p95 = sorted[minOf(sorted.size - 1, (sorted.size * 0.95).toInt())]
        val stop = stopP95Ms
        verdict = when {
            stop != null && p95 > stop -> Verdict.DEGRADED
            p95 > verySlowP95Ms -> Verdict.VERY_SLOW
            p95 > slowP95Ms -> Verdict.SLOW
            else -> Verdict.NORMAL
        }
        return verdict
    }

    public val percentiles: Percentiles?
        get() {
            if (durations.isEmpty()) return null
            val sorted = durations.sorted()
            return Percentiles(
                p50 = sorted[minOf(sorted.size - 1, sorted.size / 2)],
                p95 = sorted[minOf(sorted.size - 1, (sorted.size * 0.95).toInt())],
            )
        }

    public data class Percentiles(val p50: Double, val p95: Double)

    public fun reset() {
        skipped = 0
        durations.clear()
        verdict = Verdict.NORMAL
    }
}

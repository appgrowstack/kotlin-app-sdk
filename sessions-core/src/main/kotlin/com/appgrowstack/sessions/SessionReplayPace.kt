package com.appgrowstack.sessions

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

public class SessionReplayPace(
    public val mainThreadShare: Double = 0.03,
    public val burstShare: Double = 0.05,
    public val bytesPerMinute: Long = 600_000,
    public val samples: Int = 20,
) {
    private data class Spend(val atMs: Long, val value: Double)

    public var lowPower: Boolean = false

    private val costs = ArrayDeque<Spend>()
    private val sizes = ArrayDeque<Spend>()

    public fun spent(ms: Double, atMs: Long) {
        if (!ms.isFinite() || ms < 0) return
        keep(costs, Spend(atMs, ms))
    }

    public fun sent(bytes: Long, atMs: Long) {
        keep(sizes, Spend(atMs, max(0L, bytes).toDouble()))
    }

    public fun intervalMs(live: Boolean): Long {
        if (live) return LIVE_MS
        if (lowPower) return LONGEST_MS
        val byCost = medianCost() / max(mainThreadShare, 0.001)
        val byBytes = meanBytes() * 60_000 / max(bytesPerMinute, 1L)
        return clamp(max(IDLE_MS.toDouble(), max(byCost, byBytes)), IDLE_MS, LONGEST_MS)
    }

    public fun eventGapMs(live: Boolean, nowMs: Long): Long {
        if (live) return EVENT_GAP_MS
        val from = nowMs - BUDGET_WINDOW_MS
        val costInWindow = costs.filter { it.atMs > from }.sumOf { it.value }
        val bytesInWindow = sizes.filter { it.atMs > from }.sumOf { it.value }
        val costFits = costInWindow + medianCost() <= burstShare * BUDGET_WINDOW_MS
        val bytesFit = bytesInWindow + meanBytes() <= 2.0 * bytesPerMinute * BUDGET_WINDOW_MS / 60_000
        return if (costFits && bytesFit) EVENT_GAP_MS else intervalMs(false)
    }

    public fun reset() {
        costs.clear()
        sizes.clear()
    }

    private fun medianCost(): Double {
        val recent = costs.takeLast(samples).map { it.value }.sorted()
        return if (recent.isEmpty()) 0.0 else recent[recent.size / 2]
    }

    private fun meanBytes(): Double {
        val recent = sizes.takeLast(samples)
        return if (recent.isEmpty()) 0.0 else recent.sumOf { it.value } / recent.size
    }

    private fun keep(list: ArrayDeque<Spend>, spend: Spend) {
        list.addLast(spend)
        val from = spend.atMs - BUDGET_WINDOW_MS
        while (list.isNotEmpty() && list.first().atMs <= from) list.removeFirst()
        while (list.size > max(samples, 1) * 10) list.removeFirst()
    }

    private fun clamp(ms: Double, low: Long, high: Long): Long = min(high, max(low, (ceil(ms / 100) * 100).toLong()))

    public companion object {
        public const val IDLE_MS: Long = 2000
        public const val LIVE_MS: Long = 500
        public const val EVENT_GAP_MS: Long = 300
        public const val LONGEST_MS: Long = 8000
        public const val BUDGET_WINDOW_MS: Long = 60_000
    }
}

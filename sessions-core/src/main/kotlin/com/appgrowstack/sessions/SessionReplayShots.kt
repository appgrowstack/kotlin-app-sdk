package com.appgrowstack.sessions

import kotlin.math.max

public class SessionReplayShots {
    public sealed interface Step {
        public data object Skip : Step
        public data class Later(val atMs: Long) : Step
        public data object Take : Step
    }

    public var scheduledAt: Long? = null
        private set
    public var lastShotAt: Long = 0
        private set
    public var touching: Boolean = false
        private set
    public var settling: Boolean = false
        private set
    private var lastScreen: String? = null
    private var settleFrom: Long = 0
    private var settleUntil: Long = Long.MAX_VALUE

    public fun attached(nowMs: Long, screen: String?, gaps: Gaps): Long? {
        lastScreen = screen
        return schedule(nowMs, SCREEN_DELAY_MS, gaps.eventMs)
    }

    public fun detached() {
        scheduledAt = null
    }

    public fun touchDown() {
        touching = true
    }

    public fun touchUp(nowMs: Long, dragged: Boolean, gaps: Gaps): Long {
        touching = false
        if (dragged) settle(nowMs, Long.MAX_VALUE)
        return reschedule(nowMs, if (dragged) SETTLE_MS else TAP_DELAY_MS, gaps.eventMs)
    }

    public fun enteredForeground() {
        touching = false
        settling = false
    }

    public fun drawn(nowMs: Long, active: Boolean, screen: String?, gaps: Gaps): Long? {
        if (!active) {
            settling = false
            return null
        }
        if (screen != lastScreen) {
            lastScreen = screen
            settle(nowMs + SCREEN_DELAY_MS, nowMs + LONGEST_TRANSITION_MS)
            return reschedule(nowMs, SCREEN_DELAY_MS, gaps.eventMs)
        }
        if (settling) {
            if (nowMs + SETTLE_MS > settleUntil) return null
            return reschedule(nowMs, max(SETTLE_MS, settleFrom - nowMs), gaps.eventMs)
        }
        return schedule(nowMs, 0, gaps.intervalMs)
    }

    public fun due(nowMs: Long, busy: Boolean, gaps: Gaps): Step {
        scheduledAt = null
        if (touching) return Step.Skip
        if (busy) return schedule(nowMs, SETTLE_MS, gaps.eventMs)?.let { Step.Later(it) } ?: Step.Skip
        settling = false
        return Step.Take
    }

    public fun took(nowMs: Long, gaps: Gaps): Long {
        lastShotAt = nowMs
        scheduledAt = null
        return schedule(nowMs, gaps.intervalMs, gaps.intervalMs)!!
    }

    private fun schedule(nowMs: Long, delayMs: Long, intervalMs: Long): Long? {
        val at = max(nowMs + delayMs, lastShotAt + intervalMs)
        val pending = scheduledAt
        if (pending != null && pending <= at) return null
        scheduledAt = at
        return at
    }

    private fun reschedule(nowMs: Long, delayMs: Long, intervalMs: Long): Long {
        scheduledAt = null
        return schedule(nowMs, delayMs, intervalMs)!!
    }

    private fun settle(from: Long, until: Long) {
        settling = true
        settleFrom = from
        settleUntil = until
    }

    public data class Gaps(val intervalMs: Long, val eventMs: Long)

    public companion object {
        public const val SCREEN_DELAY_MS: Long = 300
        public const val TAP_DELAY_MS: Long = 500
        public const val SETTLE_MS: Long = 200
        public const val LONGEST_TRANSITION_MS: Long = 1000
    }
}

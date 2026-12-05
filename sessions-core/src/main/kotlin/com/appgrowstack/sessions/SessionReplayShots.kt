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

    public fun attached(nowMs: Long, screen: String?, intervalMs: Long): Long? {
        lastScreen = screen
        return schedule(nowMs, SCREEN_DELAY_MS, intervalMs)
    }

    public fun detached() {
        scheduledAt = null
    }

    public fun touchDown() {
        touching = true
    }

    public fun touchUp(nowMs: Long, dragged: Boolean, intervalMs: Long): Long {
        touching = false
        if (dragged) settling = true
        return reschedule(nowMs, if (dragged) SETTLE_MS else TAP_DELAY_MS, intervalMs)
    }

    public fun enteredForeground() {
        touching = false
        settling = false
    }

    public fun drawn(nowMs: Long, active: Boolean, screen: String?, intervalMs: Long): Long? {
        if (!active) {
            settling = false
            return null
        }
        if (screen != lastScreen) {
            lastScreen = screen
            return reschedule(nowMs, SCREEN_DELAY_MS, intervalMs)
        }
        if (settling) return reschedule(nowMs, SETTLE_MS, intervalMs)
        return schedule(nowMs, 0, intervalMs)
    }

    public fun due(nowMs: Long, busy: Boolean, intervalMs: Long): Step {
        scheduledAt = null
        if (touching) return Step.Skip
        if (busy) return schedule(nowMs, SETTLE_MS, intervalMs)?.let { Step.Later(it) } ?: Step.Skip
        settling = false
        return Step.Take
    }

    public fun took(nowMs: Long) {
        lastShotAt = nowMs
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

    public companion object {
        public const val SCREEN_DELAY_MS: Long = 300
        public const val TAP_DELAY_MS: Long = 500
        public const val SETTLE_MS: Long = 200
    }
}

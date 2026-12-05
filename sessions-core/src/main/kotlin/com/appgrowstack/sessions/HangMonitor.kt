package com.appgrowstack.sessions

import java.util.concurrent.atomic.AtomicLong

public class HangMonitor(
    private val postToMain: (Runnable) -> Unit,
    private val store: SessionStateStore,
    private val report: (startedAtMs: Long, ms: Long) -> Unit,
    public val thresholdMs: Long = 2000,
    public val intervalMs: Long = 500,
    private val clock: SessionClock = SystemSessionClock,
) {
    public constructor(sessions: AppSessions, store: SessionStateStore, postToMain: (Runnable) -> Unit, thresholdMs: Long = 2000) :
        this(postToMain, store, { startedAt, ms -> sessions.hang(startedAt, ms) }, thresholdMs)

    @Volatile private var running = false
    private val answeredAt = AtomicLong(NOT_YET)

    public fun start() {
        synchronized(this) {
            if (running) return
            running = true
        }
        Thread({ loop() }, "app-sessions.hang-monitor").apply { isDaemon = true }.start()
    }

    public fun stop() { running = false }

    private fun loop() {
        while (running) {
            val sentAt = clock.nowMs()
            answeredAt.set(NOT_YET)
            postToMain(Runnable { answeredAt.set(clock.nowMs()) })
            Thread.sleep(intervalMs)
            var marked = false
            while (running) {
                val answered = answeredAt.get()
                if (answered != NOT_YET) {
                    val ms = answered - sentAt
                    if (marked || ms >= thresholdMs) postToMain(Runnable { report(sentAt, ms) })
                    break
                }
                if (!marked && clock.nowMs() - sentAt >= thresholdMs) {
                    store.setHangMarker(true)
                    marked = true
                }
                Thread.sleep(50)
            }
        }
    }

    private companion object {
        const val NOT_YET = -1L
    }
}

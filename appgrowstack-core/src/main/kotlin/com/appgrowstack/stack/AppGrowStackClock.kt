package com.appgrowstack.stack

import java.time.Clock
import java.time.Instant
import java.time.ZoneId

public class AppGrowStackClock(private val base: Clock) : Clock() {
    @Volatile
    public var offsetSeconds: Long = 0

    public fun now(): Instant = instant()

    public fun deviceNow(): Instant = base.instant()

    override fun instant(): Instant = base.instant().plusSeconds(offsetSeconds)

    override fun millis(): Long = base.millis() + offsetSeconds * 1000

    override fun getZone(): ZoneId = base.zone

    override fun withZone(zone: ZoneId): Clock = AppGrowStackClock(base.withZone(zone)).also { it.offsetSeconds = offsetSeconds }
}

package com.appgrowstack.debug

public sealed interface DebugClockOp {
    public data class Add(val seconds: Long) : DebugClockOp
    public data class SetAt(val atMs: Long) : DebugClockOp
    public data object Reset : DebugClockOp
}

public data class DebugClockAnswer(val offsetS: Long, val nowMs: Long, val eventTimeMs: Long, val clockOffsetS: Long?)

public object DebugClock {
    public const val HOUR: Long = 3_600
    public const val DAY: Long = 86_400
    public val STEPS: List<Long> = listOf(HOUR, DAY, 7 * DAY, 30 * DAY)

    public fun apply(deviceNowMs: Long, offsetS: Long, op: DebugClockOp): Long = when (op) {
        is DebugClockOp.Add -> offsetS + op.seconds
        is DebugClockOp.SetAt -> (op.atMs - deviceNowMs) / 1000
        DebugClockOp.Reset -> 0
    }

    public fun apply(deviceNowMs: Long, offsetS: Long, ops: List<DebugClockOp>): Long =
        ops.fold(offsetS) { offset, op -> apply(deviceNowMs, offset, op) }

    public fun applied(offsetS: Long, readsOverrides: Boolean): Long = if (readsOverrides) offsetS else 0

    public fun answer(deviceNowMs: Long, offsetS: Long, ops: List<DebugClockOp>, readsOverrides: Boolean): DebugClockAnswer {
        val offset = apply(deviceNowMs, offsetS, ops)
        val used = applied(offset, readsOverrides)
        return DebugClockAnswer(offset, deviceNowMs + used * 1000, deviceNowMs, used.takeIf { it != 0L })
    }
}

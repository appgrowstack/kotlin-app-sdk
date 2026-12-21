package com.appgrowstack.action

public sealed interface ActionReadiness {
    public val reason: ActionReason?

    public data object Ready : ActionReadiness {
        override val reason: ActionReason? get() = null
    }

    public data class Blocked(override val reason: ActionReason) : ActionReadiness
}

public enum class ActionOutcome(public val wire: String) {
    DONE("done"),
    BLOCKED("blocked"),
    FAILED("failed"),
}

public sealed interface ActionResult {
    public val outcome: ActionOutcome
    public val reason: ActionReason?

    public data object Done : ActionResult {
        override val outcome: ActionOutcome get() = ActionOutcome.DONE
        override val reason: ActionReason? get() = null
    }

    public data class Blocked(override val reason: ActionReason) : ActionResult {
        override val outcome: ActionOutcome get() = ActionOutcome.BLOCKED
    }

    public data class Failed(override val reason: ActionReason) : ActionResult {
        override val outcome: ActionOutcome get() = ActionOutcome.FAILED
    }
}

public class ActionFailure(public val reason: ActionReason) : Exception(reason.code)

public data class ActionRecord(
    val id: ActionId,
    val outcome: ActionOutcome,
    val reason: ActionReason?,
    val ms: Long,
) {
    public constructor(id: ActionId, result: ActionResult, ms: Long) : this(id, result.outcome, result.reason, maxOf(0L, ms))

    public val params: Map<String, Any> get() = buildMap {
        put("action", id.code)
        put("result", outcome.wire)
        reason?.let { put("reason", it.code) }
        put("ms", ms)
    }

    public companion object {
        public const val EVENT_NAME: String = "action_result"
    }
}

public fun interface ActionReporter {
    public fun report(record: ActionRecord)

    public operator fun plus(other: ActionReporter): ActionReporter = ActionReporter { record ->
        report(record)
        other.report(record)
    }
}

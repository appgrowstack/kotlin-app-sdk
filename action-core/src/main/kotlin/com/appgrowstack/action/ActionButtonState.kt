package com.appgrowstack.action

public data class ActionButtonState(
    val readiness: ActionReadiness,
    val running: Boolean,
    val lastResult: ActionResult?,
) {
    val blocked: Boolean get() = readiness is ActionReadiness.Blocked

    val shownReason: ActionReason? get() = when {
        running -> null
        readiness is ActionReadiness.Blocked -> readiness.reason
        else -> lastResult?.reason
    }
}

package com.appgrowstack.screens

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.roundToLong

public sealed interface ScreenPaywallOutcome {
    public data object Purchased : ScreenPaywallOutcome
    public data object Pending : ScreenPaywallOutcome
    public data object Declined : ScreenPaywallOutcome
    public data class Abandoned(val plan: String) : ScreenPaywallOutcome
    public data class Failed(val plan: String) : ScreenPaywallOutcome
}

public enum class ScreenPaywallVia(public val wire: String) {
    CLOSE_BUTTON("close_button"), LATER("later"), CONTINUE_FREE("continue_free"), AUTO("auto"), SWIPE_DOWN("swipe_down"),
}

public data class ScreenPaywallClose(
    val placement: String,
    val outcome: ScreenPaywallOutcome,
    val seconds: Double,
    val campaign: String? = null,
    val screen: String? = null,
    val planSelected: Boolean = false,
    val via: ScreenPaywallVia? = null,
) {
    val signal: ScreenDeclineSignal?
        get() {
            val origin = buildMap {
                put("placement", JsonPrimitive(placement))
                campaign?.let { put("campaign", JsonPrimitive(it)) }
                screen?.let { put("screen", JsonPrimitive(it)) }
            }
            return when (outcome) {
                ScreenPaywallOutcome.Purchased, ScreenPaywallOutcome.Pending -> null
                ScreenPaywallOutcome.Declined -> ScreenDeclineSignal(ScreenDeclineSignal.Kind.DECLINED, origin + buildMap {
                    put("plan_selected", JsonPrimitive(planSelected))
                    put("seconds", JsonPrimitive((seconds.coerceAtLeast(0.0) * 10).roundToLong() / 10.0))
                    via?.let { put("via", JsonPrimitive(it.wire)) }
                })
                is ScreenPaywallOutcome.Abandoned -> ScreenDeclineSignal(ScreenDeclineSignal.Kind.ABANDONED, origin + ("product" to JsonPrimitive(outcome.plan)))
                is ScreenPaywallOutcome.Failed -> ScreenDeclineSignal(ScreenDeclineSignal.Kind.FAILED, origin + ("product" to JsonPrimitive(outcome.plan)))
            }
        }
}

public data class ScreenDeclineSignal(val kind: Kind, val props: Map<String, JsonPrimitive>) {
    public enum class Kind(public val event: String, public val placement: String) {
        DECLINED("paywall_declined", "after_decline"),
        ABANDONED("paywall_purchase_abandoned", "after_abandon"),
        FAILED("paywall_purchase_failed", "after_fail"),
    }

    val event: ScreenEvent get() = ScreenEvent(kind.event, JsonObject(props))
    val placement: String get() = kind.placement

    public companion object {
        public const val DECLINES_FACT: String = "paywall_declines"
        public val FOLLOW_UP_PLACEMENTS: Set<String> = Kind.entries.map { it.placement }.toSet() + "after_survey"
        public val FOLLOW_UP_DEFAULTS: List<ScreenPlacement> =
            FOLLOW_UP_PLACEMENTS.map { ScreenPlacement(it, setOf(ScreenKind.PAYWALL), facts = setOf(DECLINES_FACT)) }
    }
}

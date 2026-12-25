package com.appgrowstack.sessions

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

public object SessionRules {
    public const val BACKGROUND_TIMEOUT_MS: Long = 1_800_000
    public const val RAGE_WINDOW_MS: Long = 1000
    public const val RAGE_RADIUS: Double = 30.0
    public const val RAGE_MIN_TAPS: Int = 3
    public const val DEAD_WINDOW_MS: Long = 1500
    public const val QUICK_BACK_MS: Long = 2000
    public const val MAX_PROP_LENGTH: Int = 48
    public const val GRID_COLUMNS: Int = 40
    public const val GRID_ROWS: Int = 80
    public const val FINGERPRINT_COLUMNS: Int = 16
    public const val FINGERPRINT_ROWS: Int = 32

    public enum class LifecycleStep { LAUNCH, BACKGROUND, FOREGROUND }

    public enum class SplitBy(public val wire: String) { BACKGROUND_TIMEOUT("background_timeout"), LAUNCH("launch") }

    public data class SplitSession(val start: Long, val end: Long? = null, val by: SplitBy? = null)

    public data class Split(val sessionOfStep: List<Int>, val sessions: List<SplitSession>)

    public data class NormalizedTap(val x: Int, val y: Int, val orientation: SessionOrientation, val col: Int, val row: Int, val cell: Int)

    public data class TapMark(val name: String?, val frame: SessionRect, val layers: List<String> = emptyList()) {
        internal fun contains(x: Double, y: Double): Boolean =
            x >= frame.x && x < frame.x + frame.w && y >= frame.y && y < frame.y + frame.h
    }

    public data class Tap(val t: Long, val x: Double, val y: Double)

    public data class Rage(val t: Long, val x: Int, val y: Int, val count: Int)

    public enum class AfterKind { SCREEN, EVENT, FRAME }

    public data class After(val t: Long, val k: AfterKind, val fingerprint: String? = null)

    public enum class NavigationOp(public val wire: String) {
        LAUNCH("launch"), PUSH("push"), TAB("tab"), SHEET("sheet"), POP("pop"), DISMISS("dismiss");

        public companion object {
            public fun of(wire: String): NavigationOp = entries.first { it.wire == wire }
        }
    }

    public data class NavigationStep(val t: Long, val op: NavigationOp, val screen: String, val by: SessionBackVia? = null)

    public sealed interface NavigationEvent {
        public data class Screen(val t: Long, val screen: String, val via: SessionScreenVia) : NavigationEvent
        public data class Back(val t: Long, val screen: String, val via: SessionBackVia) : NavigationEvent
        public data class QuickBack(val t: Long, val screen: String, val ms: Long) : NavigationEvent
    }

    public data class EndInput(
        val platform: SessionPlatform,
        val androidApi: Int? = null,
        val previousRecord: Boolean,
        val runningFlag: Boolean,
        val lastEvent: String? = null,
        val metricKitCrash: Boolean = false,
        val lateMetricKitCrash: Boolean = false,
        val exitReason: String? = null,
        val crashHandler: Boolean = false,
    )

    public data class EndDecision(val reason: SessionEndReason, val revised: SessionEndReason? = null)

    public data class ScrollSample(val offsetY: Double, val height: Double, val contentHeight: Double, val row: Int? = null) {
        val ratio: Int
            get() {
                if (contentHeight <= height) return 10000
                val value = floor((offsetY + height) * 10000 / contentHeight)
                return min(10000.0, max(0.0, value)).toInt()
            }
    }

    public data class ScrollDepth(val maxRatio: Int, val maxRow: Int? = null)

    public enum class EventSource(public val wire: String) {
        COMMON("common"),
        APP("app");

        public companion object {
            public fun of(wire: String): EventSource = entries.first { it.wire == wire }
        }
    }

    public val COMMON_CATALOG: Set<String> = setOf(
        "first_open", "internal_device", "session_started", "screen_viewed", "tapped", "onboarding_step",
        "onboarding_completed", "signed_in", "experiment_assigned", "paywall_shown", "paywall_loaded",
        "paywall_scrolled", "paywall_plan_selected", "paywall_purchase_tapped", "paywall_purchase_result",
        "paywall_backgrounded", "paywall_closed", "purchase_completed", "restore_completed", "review_requested",
        "notice_shown", "notice_opened", "notice_link_tapped", "experiment_exposed", "config_rejected", "campaign_eligible",
        "campaign_skipped", "campaign_rejected", "campaigns_stale", "campaigns_loaded", "campaign_shown",
        "campaign_presented", "campaign_tapped", "campaign_dismissed", "campaign_action_completed", "screen_shown",
        "screen_action", "screen_closed", "screen_failed", "paywall_declined", "paywall_purchase_abandoned",
        "paywall_purchase_failed", "paywall_step_shown", "paywall_gate_resolved", "purchase_restored",
        "purchase_rejected", "entitlement_changed", "offer_window_started", "debug_menu_opened", "debug_override_changed", "debug_reset",
        "debug_scenario_applied", "sdk_start", "sdk_misconfigured", "media_failed", "app_updated", "link_opened",
        "link_paste_offered", "link_paste_tapped", "action_result", "startup_stage",
    )

    public data class KeptProps(val props: Map<String, SessionValue>, val propsDropped: Boolean)

    public enum class Feature(public val wire: String) {
        ON("on"), OFF("off"), PAUSED("paused");

        public companion object {
            public fun of(wire: String): Feature = entries.first { it.wire == wire }
        }
    }

    public enum class PriorityReason(public val wire: String) {
        RAGE("rage"), DEAD("dead"), HANG("hang"), TICKET("ticket"),
        CAMPAIGN_QUICK_END("campaign_quick_end"), PAYWALL_NO_PURCHASE("paywall_no_purchase"),
        ONBOARDING_UNFINISHED("onboarding_unfinished"),
    }

    public enum class Upload(public val wire: String) { NONE("none"), ALL("all"), BUFFERED("buffered") }

    public enum class SessionReplayState(public val wire: String) { NONE("none"), BUFFER("buffer"), RECORD("record"), PRIORITY("priority") }

    public data class SamplingInput(
        val project: String,
        val sessionId: String,
        val feature: Feature,
        val replayEnabled: Boolean,
        val sample: Double,
        val dailyCap: Int,
        val internalDevice: Boolean,
        val recordedToday: Int,
        val events: List<SessionEvent>,
    )

    public data class Sampling(
        val accept: Boolean,
        val answer: SessionReplayMode?,
        val capture: Boolean,
        val hash: Long? = null,
        val upload: Upload,
        val uploadFromT: Long? = null,
        val priority: List<PriorityReason>,
        val previousSessionUpload: Boolean,
        val sessionReplay: SessionReplayState?,
    )
}

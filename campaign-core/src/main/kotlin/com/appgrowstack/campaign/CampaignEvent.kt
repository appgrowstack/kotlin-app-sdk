package com.appgrowstack.campaign

public enum class CampaignRejectReason(public val code: String) {
    PARSE_ERROR("parse_error"),
    SCHEMA_TOO_NEW("schema_too_new"),
    INVALID("invalid"),
    UNKNOWN_PLACEMENT("unknown_placement"),
    UNKNOWN_ACTION("unknown_action"),
    UNKNOWN_ASSET("unknown_asset"),
    UNKNOWN_FACT("unknown_fact"),
    UNKNOWN_OPERATOR("unknown_operator"),
    UNKNOWN_TARGET("unknown_target"),
    MISSING_VALUE("missing_value"),
    UNKNOWN_VALUE("unknown_value"),
    TYPE_MISMATCH("type_mismatch"),

    BAD_SIGNATURE("bad_signature"),
}

public enum class CampaignSkipReason(public val code: String) {
    BUSY("busy"),
    LOWER_PRIORITY("lower_priority"),
    MISSING_LOCALE("missing_locale"),
    IMAGE_NOT_READY("image_not_ready"),
    FACT_UNAVAILABLE("fact_unavailable"),
    WITHDRAWN("withdrawn"),
    UNKNOWN_SCREEN("unknown_screen"),
    COUNT_NOT_READY("count_not_ready"),
    MOVED_ON("moved_on"),
    SCREEN_MISSING("screen_missing"),
    LIMITED_MAX_PER_SESSION("limited_max_per_session"),
    LIMITED_MAX_PER_DAY("limited_max_per_day"),
    LIMITED_MIN_MINUTES_BETWEEN("limited_min_minutes_between");

    internal companion object {
        private val PRODUCT_LIMITS = listOf(LIMITED_MAX_PER_SESSION, LIMITED_MAX_PER_DAY, LIMITED_MIN_MINUTES_BETWEEN).associateBy { it.code }

        fun ofProductLimit(limit: String): CampaignSkipReason? = PRODUCT_LIMITS["limited_$limit"]

        fun isProductLimit(code: String?): Boolean = code in PRODUCT_LIMITS
    }
}

internal enum class CampaignsLoadResult(val code: String) {
    FETCHED("fetched"), NOT_MODIFIED("not_modified"), CACHED("cached"), NONE("none")
}

public enum class CampaignDismissal(public val code: String) {
    SECONDARY("secondary"), CLOSE_BUTTON("close_button"), SWIPE_DOWN("swipe_down"), OUTSIDE("outside")
}

public data class CampaignScreenPresented(
    val screen: String,
    val render: Render,
    val miss: Miss,
    val registerMs: Long,
    val decideMs: Long,
    val factsMs: Long? = null,
    val readyMs: Long? = null,
    val presentMs: Long? = null,
    val presentedMs: Long? = null,
    val fallbackReason: FallbackReason? = null,
) {
    public enum class Render(public val code: String) { PREPARED("prepared"), OPENED("opened"), FALLBACK("fallback") }

    public enum class FallbackReason(public val code: String) { NOT_READY("not_ready"), FAILED("failed"), NO_PRESENTER("no_presenter") }

    public enum class Miss(public val code: String) {
        NONE("none"),
        KEY_MISMATCH("key_mismatch"),
        EVICTED("evicted"),
        STALE_SET("stale_set"),
        FAILED("failed"),
        NOT_PREPARED("not_prepared"),
    }
}

public data class CampaignEvent(val name: String, val params: Map<String, CampaignValue>) {
    public companion object {
        private fun base(campaign: String, setVersion: Int, trigger: String): Map<String, CampaignValue> = mapOf(
            "campaign" to CampaignValue.of(campaign),
            "set_version" to CampaignValue.of(setVersion),
            "trigger" to CampaignValue.of(trigger),
        )

        public fun eligible(campaign: String, setVersion: Int, trigger: String, side: CampaignSide, propensity: Double): CampaignEvent =
            CampaignEvent("campaign_eligible", base(campaign, setVersion, trigger) + mapOf(
                "side" to CampaignValue.of(side.code),
                "propensity" to CampaignValue.of(propensity),
                "policy_version" to CampaignValue.of(setVersion),
            ))

        public fun skipped(campaign: String, setVersion: Int, trigger: String, reason: CampaignSkipReason): CampaignEvent =
            CampaignEvent("campaign_skipped", base(campaign, setVersion, trigger) + ("reason" to CampaignValue.of(reason.code)))

        public fun rejected(campaign: String, setVersion: Int, reason: CampaignRejectReason): CampaignEvent =
            CampaignEvent("campaign_rejected", mapOf(
                "campaign" to CampaignValue.of(campaign),
                "set_version" to CampaignValue.of(setVersion),
                "reason" to CampaignValue.of(reason.code),
            ))

        public fun stale(setVersion: Int, hours: Int): CampaignEvent =
            CampaignEvent("campaigns_stale", mapOf("set_version" to CampaignValue.of(setVersion), "hours" to CampaignValue.of(hours)))

        internal fun loaded(setVersion: Int, result: CampaignsLoadResult, ageSeconds: Long): CampaignEvent =
            CampaignEvent("campaigns_loaded", mapOf(
                "set_version" to CampaignValue.of(setVersion),
                "result" to CampaignValue.of(result.code),
                "age_seconds" to CampaignValue.of(ageSeconds),
            ))

        public fun shown(campaign: String, setVersion: Int, trigger: String, placement: String): CampaignEvent =
            CampaignEvent("campaign_shown", base(campaign, setVersion, trigger) + ("placement" to CampaignValue.of(placement)))

        public fun presented(choice: CampaignScreenChoice, presented: CampaignScreenPresented): CampaignEvent {
            val optional = listOf(
                "facts_ms" to presented.factsMs,
                "ready_ms" to presented.readyMs,
                "present_ms" to presented.presentMs,
                "presented_ms" to presented.presentedMs,
            ).mapNotNull { (key, value) -> value?.let { key to CampaignValue.of(it) } }
            val reason = presented.fallbackReason?.takeIf { presented.render == CampaignScreenPresented.Render.FALLBACK }
                ?.let { mapOf("fallback_reason" to CampaignValue.of(it.code)) }.orEmpty()
            return CampaignEvent("campaign_presented", base(choice.campaign, choice.setVersion, choice.trigger) + mapOf(
                "placement" to CampaignValue.of(choice.placement),
                "screen" to CampaignValue.of(presented.screen),
                "render" to CampaignValue.of(presented.render.code),
                "miss" to CampaignValue.of(presented.miss.code),
                "register_ms" to CampaignValue.of(presented.registerMs),
                "decide_ms" to CampaignValue.of(presented.decideMs),
            ) + reason + optional)
        }

        public fun tapped(campaign: String, setVersion: Int, trigger: String, target: String): CampaignEvent =
            CampaignEvent("campaign_tapped", base(campaign, setVersion, trigger) + ("target" to CampaignValue.of(target)))

        public fun dismissed(campaign: String, setVersion: Int, trigger: String, via: CampaignDismissal): CampaignEvent =
            CampaignEvent("campaign_dismissed", base(campaign, setVersion, trigger) + ("via" to CampaignValue.of(via.code)))

        public fun actionCompleted(
            campaign: String,
            setVersion: Int,
            trigger: String,
            action: String,
            result: CampaignActionResult,
        ): CampaignEvent =
            CampaignEvent("campaign_action_completed", base(campaign, setVersion, trigger) + mapOf(
                "action" to CampaignValue.of(action), "result" to CampaignValue.of(result.code),
            ))

        public fun appUpdated(from: String, to: String): CampaignEvent =
            CampaignEvent("app_updated", mapOf("from_version" to CampaignValue.of(from), "to_version" to CampaignValue.of(to)))
    }
}

public sealed interface CampaignOutcome {
    public val code: String

    public data object Stale : CampaignOutcome { override val code: String = "stale" }
    public data class Rejected(val reason: CampaignRejectReason) : CampaignOutcome { override val code: String get() = "rejected:${reason.code}" }
    public data class Inactive(val what: String) : CampaignOutcome { override val code: String get() = "inactive:$what" }
    public data object NoTrigger : CampaignOutcome { override val code: String = "no_trigger" }
    public data class Limited(val what: String) : CampaignOutcome { override val code: String get() = "limited:$what" }
    public data object Audience : CampaignOutcome { override val code: String = "audience" }
    public data object FactUnavailable : CampaignOutcome { override val code: String = "fact_unavailable" }
    public data object GlobalHoldout : CampaignOutcome { override val code: String = "global_holdout" }
    public data object HeldOut : CampaignOutcome { override val code: String = "held_out" }
    public data class Skipped(val reason: CampaignSkipReason) : CampaignOutcome { override val code: String get() = reason.code }
    public data object Show : CampaignOutcome { override val code: String = "show" }
}

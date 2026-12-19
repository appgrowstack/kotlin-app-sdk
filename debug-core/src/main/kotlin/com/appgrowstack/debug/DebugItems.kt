package com.appgrowstack.debug

public data class DebugItem(val id: String, val group: DebugGroup)

public object DebugItems {
    public const val BOARD_STATE: String = "debug.board.state"
    public const val BOARD_ENTITLEMENT: String = "debug.board.entitlement"
    public const val BOARD_SET: String = "debug.board.set"
    public const val BOARD_CAMPAIGNS: String = "debug.board.campaigns"
    public const val BOARD_TRACES: String = "debug.board.traces"
    public const val BOARD_EXPLAIN: String = "debug.board.explain"
    public const val BOARD_EVENTS: String = "debug.board.events"
    public const val BOARD_SESSIONS: String = "debug.board.sessions"
    public const val BOARD_OFFERS: String = "debug.board.offers"
    public const val EXPORT: String = "debug.export"
    public const val INTERNAL_DEVICE: String = "debug.internal_device"
    public const val ENTITLEMENT_OVERRIDE: String = "debug.entitlement.override"
    public const val PURCHASE_SIMULATE: String = "debug.purchase.simulate"
    public const val PRESENT_PLACEMENT: String = "debug.present.placement"
    public const val PRESENT_CAMPAIGN: String = "debug.present.campaign"
    public const val PRESENT_SCREEN: String = "debug.present.screen"
    public const val PRESENT_LINK: String = "debug.present.link"
    public const val RESET_PREFIX: String = "debug.reset."
    public const val RESET_EVERYTHING: String = "debug.reset.everything"
    public const val CLOCK_OFFSET: String = "debug.clock.offset"
    public const val EXPERIMENT_PIN: String = "debug.experiment.pin"
    public const val OFFERS_CLEAR: String = "debug.offers.clear"
    public const val SOURCE: String = "debug.source"
    public const val SCENARIO_PREFIX: String = "debug.scenario."

    private val READS = listOf(
        BOARD_STATE, BOARD_ENTITLEMENT, BOARD_SET, BOARD_CAMPAIGNS, BOARD_TRACES, BOARD_EXPLAIN, BOARD_EVENTS,
        BOARD_SESSIONS, BOARD_OFFERS, EXPORT, INTERNAL_DEVICE,
    )
    private val PRESENTS = listOf(ENTITLEMENT_OVERRIDE, PURCHASE_SIMULATE, PRESENT_PLACEMENT, PRESENT_CAMPAIGN, PRESENT_SCREEN, PRESENT_LINK)
    private val AFTER_RESETS = listOf(CLOCK_OFFSET, EXPERIMENT_PIN, OFFERS_CLEAR)

    public fun reset(id: String): String = RESET_PREFIX + id

    public fun scenario(id: String): String = SCENARIO_PREFIX + id

    public fun all(resets: List<String>, scenarios: List<String>, sessions: Boolean): List<DebugItem> = buildList {
        if (DebugReset.ONBOARDING in resets) add(DebugItem(reset(DebugReset.ONBOARDING), DebugGroup.OVERRIDE))
        READS.filter { sessions || it != BOARD_SESSIONS }.forEach { add(DebugItem(it, DebugGroup.READ)) }
        PRESENTS.forEach { add(DebugItem(it, DebugGroup.OVERRIDE)) }
        (resets.filter { it != DebugReset.ONBOARDING } + DebugReset.SDK).forEach { add(DebugItem(reset(it), DebugGroup.OVERRIDE)) }
        add(DebugItem(RESET_EVERYTHING, DebugGroup.OVERRIDE))
        AFTER_RESETS.forEach { add(DebugItem(it, DebugGroup.OVERRIDE)) }
        add(DebugItem(SOURCE, DebugGroup.DEVELOPMENT))
        scenarios.forEach { add(DebugItem(scenario(it), DebugGroup.DEVELOPMENT)) }
    }

    public fun visible(visibility: DebugVisibility, resets: List<String>, scenarios: List<String>, sessions: Boolean): List<DebugItem> =
        all(resets, scenarios, sessions).filter { visibility.shows(it.group) }
}

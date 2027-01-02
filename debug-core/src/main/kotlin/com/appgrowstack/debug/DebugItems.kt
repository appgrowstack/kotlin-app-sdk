package com.appgrowstack.debug

public enum class DebugSection { MAIN, SHOW, ERASE, DEVICE, INSPECT, DEVELOPMENT }

public data class DebugItem(val id: String, val group: DebugGroup, val section: DebugSection)

public enum class DebugFeature { PURCHASES, EXPERIMENTS, CAMPAIGNS, OFFERS, SESSIONS }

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

    public val ERASED_IN_MENU: List<String> = listOf(
        DebugReset.CAMPAIGN_COUNTS, DebugReset.FIRST_LAUNCH, DebugReset.CAMPAIGN_SIDES, DebugReset.OFFERS, DebugReset.ENTITLEMENT_CACHE,
        DebugReset.CAMPAIGN_SET,
    )
    private val MAIN_AFTER_ONBOARDING = listOf(CLOCK_OFFSET, PURCHASE_SIMULATE, EXPERIMENT_PIN, RESET_PREFIX + DebugReset.OVERRIDES)
    private val SHOWS = listOf(PRESENT_PLACEMENT, PRESENT_SCREEN, PRESENT_CAMPAIGN, PRESENT_LINK)
    private val BOARDS = listOf(
        BOARD_ENTITLEMENT, BOARD_TRACES, BOARD_EXPLAIN, BOARD_EVENTS, BOARD_CAMPAIGNS, BOARD_OFFERS, BOARD_SET, BOARD_SESSIONS, BOARD_STATE,
    )

    private val NEEDS: Map<String, Set<DebugFeature>> = mapOf(
        ENTITLEMENT_OVERRIDE to setOf(DebugFeature.PURCHASES),
        PURCHASE_SIMULATE to setOf(DebugFeature.PURCHASES),
        RESET_PREFIX + DebugReset.ENTITLEMENT_CACHE to setOf(DebugFeature.PURCHASES),
        BOARD_ENTITLEMENT to setOf(DebugFeature.PURCHASES),
        EXPERIMENT_PIN to setOf(DebugFeature.EXPERIMENTS),
        PRESENT_LINK to setOf(DebugFeature.CAMPAIGNS, DebugFeature.EXPERIMENTS),
        PRESENT_PLACEMENT to setOf(DebugFeature.CAMPAIGNS),
        PRESENT_SCREEN to setOf(DebugFeature.CAMPAIGNS),
        PRESENT_CAMPAIGN to setOf(DebugFeature.CAMPAIGNS),
        RESET_PREFIX + DebugReset.CAMPAIGN_COUNTS to setOf(DebugFeature.CAMPAIGNS),
        RESET_PREFIX + DebugReset.CAMPAIGN_SIDES to setOf(DebugFeature.CAMPAIGNS),
        RESET_PREFIX + DebugReset.CAMPAIGN_SET to setOf(DebugFeature.CAMPAIGNS),
        BOARD_TRACES to setOf(DebugFeature.CAMPAIGNS),
        BOARD_EXPLAIN to setOf(DebugFeature.CAMPAIGNS),
        BOARD_CAMPAIGNS to setOf(DebugFeature.CAMPAIGNS),
        OFFERS_CLEAR to setOf(DebugFeature.OFFERS),
        RESET_PREFIX + DebugReset.OFFERS to setOf(DebugFeature.OFFERS),
        BOARD_OFFERS to setOf(DebugFeature.OFFERS),
        BOARD_SESSIONS to setOf(DebugFeature.SESSIONS),
    )

    public fun reset(id: String): String = RESET_PREFIX + id

    public fun scenario(id: String): String = SCENARIO_PREFIX + id

    public fun all(resets: List<String>, scenarios: List<DebugScenario>, features: Set<DebugFeature>): List<DebugItem> = buildList {
        add(DebugItem(ENTITLEMENT_OVERRIDE, DebugGroup.OVERRIDE, DebugSection.MAIN))
        if (DebugReset.ONBOARDING in resets) add(DebugItem(reset(DebugReset.ONBOARDING), DebugGroup.OVERRIDE, DebugSection.MAIN))
        MAIN_AFTER_ONBOARDING.forEach { add(DebugItem(it, DebugGroup.OVERRIDE, DebugSection.MAIN)) }
        SHOWS.forEach { add(DebugItem(it, DebugGroup.OVERRIDE, DebugSection.SHOW)) }
        resets.filter { it != DebugReset.ONBOARDING }.forEach { add(DebugItem(reset(it), DebugGroup.OVERRIDE, DebugSection.ERASE)) }
        add(DebugItem(OFFERS_CLEAR, DebugGroup.OVERRIDE, DebugSection.ERASE))
        ERASED_IN_MENU.forEach { add(DebugItem(reset(it), DebugGroup.OVERRIDE, DebugSection.ERASE)) }
        add(DebugItem(RESET_EVERYTHING, DebugGroup.OVERRIDE, DebugSection.ERASE))
        add(DebugItem(INTERNAL_DEVICE, DebugGroup.READ, DebugSection.DEVICE))
        add(DebugItem(EXPORT, DebugGroup.READ, DebugSection.DEVICE))
        BOARDS.forEach { add(DebugItem(it, DebugGroup.READ, DebugSection.INSPECT)) }
        add(DebugItem(SOURCE, DebugGroup.DEVELOPMENT, DebugSection.DEVELOPMENT))
        scenarios.forEach { add(DebugItem(scenario(it.id), it.builds.group, DebugSection.DEVELOPMENT)) }
    }.filter { item -> NEEDS[item.id]?.any { it in features } ?: true }

    public fun visible(visibility: DebugVisibility, resets: List<String>, scenarios: List<DebugScenario>, features: Set<DebugFeature>): List<DebugItem> =
        all(resets, scenarios, features).filter { visibility.shows(it.group) }
}

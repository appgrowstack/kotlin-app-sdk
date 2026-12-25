package com.appgrowstack.campaign

import com.appgrowstack.rules.AppVersion
import com.appgrowstack.rules.RuleCondition
import com.appgrowstack.rules.RuleOperator
import kotlinx.serialization.json.JsonPrimitive
import com.appgrowstack.experiment.Experiment
import com.appgrowstack.experiment.ExperimentSide
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.time.Instant

public data class CampaignDecisionInput(
    val set: CampaignSet,
    val registry: CampaignRegistry,
    val fetchedAt: Long,
    val now: Long,
    val context: CampaignContext,
    val person: String,
    val daysSinceFirstSeen: Int,
    val history: CampaignHistory,
    val sessionShown: Int,
    val event: ObservedEvent,
    val launchEvents: List<ObservedEvent> = emptyList(),
    val sessionSeconds: Long? = null,
    val texts: (String) -> String? = { null },
    val imagesReady: Set<String> = emptySet(),
    val sides: Map<String, CampaignSide> = emptyMap(),
    val segments: Set<String> = emptySet(),
    val params: CampaignParams = CampaignParams.None,
    val preview: CampaignPreview = CampaignPreview.None,
    val deviceFacts: Map<String, CampaignValue> = emptyMap(),
)

public data class CampaignSelection(
    val campaign: Campaign,
    val trigger: CampaignTrigger,
    val values: Map<String, CampaignResolvedValue>,
    val params: List<String> = emptyList(),
    val screen: String? = null,
)

public data class CampaignDecision(
    val shown: CampaignSelection?,
    val outcomes: Map<String, CampaignOutcome>,
    val records: List<CampaignEvent>,
    val serverFactsRead: List<String>,
    val eligible: List<Eligible>,
) {
    public data class Eligible(val campaign: String, val trigger: String, val side: CampaignSide)
}

public sealed interface CampaignRecheck {
    public data class Show(val selection: CampaignSelection) : CampaignRecheck
    public data class NotShown(val outcome: CampaignOutcome, val records: List<CampaignEvent>) : CampaignRecheck
}

public object CampaignRules {
    public suspend fun decide(input: CampaignDecisionInput, facts: suspend (String) -> CampaignValue?): CampaignDecision {
        val set = input.set
        val version = set.version
        val outcomes = linkedMapOf<String, CampaignOutcome>()
        val records = mutableListOf<CampaignEvent>()
        val eligible = mutableListOf<CampaignDecision.Eligible>()

        val age = input.now - input.fetchedAt
        if (age > set.policy.cacheHours * 3_600_000) {
            set.campaigns.forEach { outcomes[it.id] = CampaignOutcome.Stale }
            records.add(CampaignEvent.stale(version, (age / 3_600_000).toInt()))
            return CampaignDecision(null, outcomes, records, emptyList(), emptyList())
        }

        val reader = FactReader(input, facts)
        val inGlobalHoldout = inGlobalHoldout(input)
        val candidates = mutableListOf<Pair<Campaign, CampaignTrigger>>()
        val counts = CampaignCountReader(input.history.counts, input.event, input.now, input.context.timeZone)
        val reported = input.history.counts?.notReadyReported.orEmpty().toMutableSet()
        fun notReady(campaign: String, trigger: String) {
            outcomes[campaign] = CampaignOutcome.Skipped(CampaignSkipReason.COUNT_NOT_READY)
            if (reported.add(campaign)) records.add(CampaignEvent.skipped(campaign, version, trigger, CampaignSkipReason.COUNT_NOT_READY))
        }

        for (campaign in set.campaigns) {
            if (campaign.type == CampaignType.SCREEN && campaign.triggers.isEmpty()) continue
            inactive(campaign, input)?.let { outcomes[campaign.id] = it; continue }

            val matched = matchTrigger(campaign, input, counts)
            if (matched.mismatch) records.add(CampaignEvent.rejected(campaign.id, version, CampaignRejectReason.TYPE_MISMATCH))
            val trigger = matched.trigger
            if (trigger == null) {
                val unready = matched.unready
                if (unready != null) notReady(campaign.id, unready.id) else outcomes[campaign.id] = CampaignOutcome.NoTrigger
                continue
            }

            limit(campaign, input)?.let { limited ->
                outcomes[campaign.id] = limited
                val reason = if (inGlobalHoldout) null else skipByProductLimit(campaign, limited, input, reader, counts)
                if (reason != null) records.add(CampaignEvent.skipped(campaign.id, version, trigger.id, reason))
                continue
            }

            campaign.audience?.let { audience ->
                val evaluator = Evaluator(emptyMap(), reader, counts)
                var result = evaluator.evaluate(audience, Phase.DEVICE)
                if (result == Match.DEFERRED) result = evaluator.evaluate(audience, Phase.FULL)
                if (evaluator.mismatch) records.add(CampaignEvent.rejected(campaign.id, version, CampaignRejectReason.TYPE_MISMATCH))
                if (result != Match.YES) {
                    when {
                        evaluator.serverUnavailable -> {
                            outcomes[campaign.id] = CampaignOutcome.FactUnavailable
                            records.add(CampaignEvent.skipped(campaign.id, version, trigger.id, CampaignSkipReason.FACT_UNAVAILABLE))
                        }
                        evaluator.countNotReady -> notReady(campaign.id, trigger.id)
                        else -> outcomes[campaign.id] = CampaignOutcome.Audience
                    }
                    continue
                }
            }

            if (inGlobalHoldout) { outcomes[campaign.id] = CampaignOutcome.GlobalHoldout; continue }

            val side = side(campaign, input)
            records.add(CampaignEvent.eligible(campaign.id, version, trigger.id, side, propensity(campaign, side, input)))
            eligible.add(CampaignDecision.Eligible(campaign.id, trigger.id, side))
            if (side == CampaignSide.HOLDOUT) {
                outcomes[campaign.id] = CampaignOutcome.HeldOut
                continue
            }
            candidates.add(campaign to trigger)
        }

        val sorted = candidates.sortedWith { a, b -> compareRank(a.first, b.first) }
        val winner = sorted.firstOrNull()
            ?: return CampaignDecision(null, outcomes, records, reader.serverRead.toList(), eligible)
        for ((loser, loserTrigger) in sorted.drop(1)) {
            outcomes[loser.id] = CampaignOutcome.Skipped(CampaignSkipReason.LOWER_PRIORITY)
            records.add(CampaignEvent.skipped(loser.id, version, loserTrigger.id, CampaignSkipReason.LOWER_PRIORITY))
        }
        val (campaign, trigger) = winner
        var shown: CampaignSelection? = null
        when (val values = resolve(campaign, input)) {
            is Resolved.Values -> {
                outcomes[campaign.id] = CampaignOutcome.Show
                shown = CampaignSelection(campaign, trigger, values.values, values.params, values.screen)
            }
            is Resolved.Skip -> {
                outcomes[campaign.id] = CampaignOutcome.Skipped(values.reason)
                records.add(CampaignEvent.skipped(campaign.id, version, trigger.id, values.reason))
            }
        }
        return CampaignDecision(shown, outcomes, records, reader.serverRead.toList(), eligible)
    }

    public fun recheck(selection: CampaignSelection, input: CampaignDecisionInput): CampaignRecheck {
        val id = selection.campaign.id
        val trigger = selection.trigger.id
        val campaign = input.set.campaigns.firstOrNull { it.id == id }
            ?: return CampaignRecheck.NotShown(
                CampaignOutcome.Skipped(CampaignSkipReason.WITHDRAWN),
                listOf(CampaignEvent.skipped(id, input.set.version, trigger, CampaignSkipReason.WITHDRAWN)),
            )
        inactive(campaign, input)?.let { return CampaignRecheck.NotShown(it, emptyList()) }
        val matched = campaign.triggers.firstOrNull { it.id == trigger } ?: selection.trigger
        limit(campaign, input)?.let { return CampaignRecheck.NotShown(it, emptyList()) }
        return when (val values = resolve(campaign, input)) {
            is Resolved.Values -> CampaignRecheck.Show(CampaignSelection(campaign, matched, values.values, values.params, values.screen))
            is Resolved.Skip -> CampaignRecheck.NotShown(
                CampaignOutcome.Skipped(values.reason),
                listOf(CampaignEvent.skipped(id, input.set.version, matched.id, values.reason)),
            )
        }
    }

    public suspend fun decideScreen(input: CampaignDecisionInput, placement: String, facts: suspend (String) -> CampaignValue?): CampaignScreenRuling {
        val set = input.set
        val version = set.version
        val outcomes = linkedMapOf<String, CampaignOutcome>()
        val records = mutableListOf<CampaignEvent>()
        val eligible = mutableListOf<CampaignDecision.Eligible>()
        previewed(input, placement)?.let { (campaign, choice) ->
            outcomes[campaign.id] = CampaignOutcome.Show
            return CampaignScreenRuling(CampaignScreenDecision.Show(choice(campaign, choice, placement, input.set, input.params)), outcomes, records, eligible)
        }
        if (input.now - input.fetchedAt > set.policy.cacheHours * 3_600_000) return CampaignScreenRuling(CampaignScreenDecision.None, outcomes, records, eligible)
        val reader = FactReader(input, facts)
        val inGlobalHoldout = inGlobalHoldout(input)
        val counts = CampaignCountReader(input.history.counts, input.event, input.now, input.context.timeZone)
        val candidates = mutableListOf<Pair<Campaign, ChosenScreen>>()
        var heldOut: String? = null
        for (campaign in set.campaigns) {
            val spec = campaign.screen ?: continue
            if (placement !in spec.placements) continue
            inactive(campaign, input)?.let { outcomes[campaign.id] = it; continue }
            limit(campaign, input)?.takeIf { placement in SDK_PLACEMENTS || it.what !in PRODUCT_LIMITS }?.let { limited ->
                outcomes[campaign.id] = limited
                val signalled = spec.signalWhere?.let { matchesProps(it, input.event.props) } ?: true
                val reason = if (inGlobalHoldout || !signalled) null else skipByProductLimit(campaign, limited, input, reader, counts)
                if (reason != null) records.add(CampaignEvent.skipped(campaign.id, version, placement, reason))
                continue
            }
            campaign.audience?.let { audience ->
                val evaluator = Evaluator(emptyMap(), reader, counts)
                var result = evaluator.evaluate(audience, Phase.DEVICE)
                if (result == Match.DEFERRED) result = evaluator.evaluate(audience, Phase.FULL)
                if (evaluator.mismatch) records.add(CampaignEvent.rejected(campaign.id, version, CampaignRejectReason.TYPE_MISMATCH))
                if (result != Match.YES) {
                    outcomes[campaign.id] = if (evaluator.serverUnavailable) CampaignOutcome.FactUnavailable else CampaignOutcome.Audience
                    continue
                }
            }
            spec.signalWhere?.let { signalWhere ->
                if (!matchesProps(signalWhere, input.event.props)) {
                    outcomes[campaign.id] = CampaignOutcome.Audience
                    continue
                }
            }
            if (inGlobalHoldout) { outcomes[campaign.id] = CampaignOutcome.GlobalHoldout; continue }
            val choice = screen(spec.screen, set, input.params)
            if (choice == null) {
                outcomes[campaign.id] = CampaignOutcome.Skipped(CampaignSkipReason.UNKNOWN_SCREEN)
                continue
            }
            val side = side(campaign, input)
            records.add(CampaignEvent.eligible(campaign.id, version, placement, side, propensity(campaign, side, input)))
            eligible.add(CampaignDecision.Eligible(campaign.id, placement, side))
            if (side == CampaignSide.HOLDOUT) {
                outcomes[campaign.id] = CampaignOutcome.HeldOut
                heldOut = heldOut ?: campaign.id
                continue
            }
            candidates.add(campaign to choice)
        }
        val sorted = candidates.sortedWith { a, b -> compareRank(a.first, b.first) }
        val winner = sorted.firstOrNull()
        if (winner == null) {
            val none = heldOut?.let(CampaignScreenDecision::Holdout) ?: CampaignScreenDecision.None
            return CampaignScreenRuling(none, outcomes, records, eligible)
        }
        for ((loser, _) in sorted.drop(1)) {
            outcomes[loser.id] = CampaignOutcome.Skipped(CampaignSkipReason.LOWER_PRIORITY)
            records.add(CampaignEvent.skipped(loser.id, version, placement, CampaignSkipReason.LOWER_PRIORITY))
        }
        val (campaign, choice) = winner
        outcomes[campaign.id] = CampaignOutcome.Show
        return CampaignScreenRuling(CampaignScreenDecision.Show(choice(campaign, choice, placement, input.set, input.params)), outcomes, records, eligible)
    }

    public data class ChosenScreen(val screen: CampaignScreen, val params: List<String>)

    private fun choice(campaign: Campaign, chosen: ChosenScreen, placement: String, set: CampaignSet, params: CampaignParams, trigger: String = placement): CampaignScreenChoice {
        val spec = campaign.screen
        return CampaignScreenChoice(
            campaign.id, chosen.screen, set.version, placement, chosen.params, trigger, spec?.paywall, spec?.flow,
        )
    }

    internal fun screenChoice(campaign: Campaign, placement: String, set: CampaignSet, params: CampaignParams): CampaignScreenChoice? =
        campaign.screen?.let { screen(it.screen, set, params) }?.let { choice(campaign, it, placement, set, params) }

    internal fun firstScreenChoice(set: CampaignSet, placement: String, params: CampaignParams, matches: (Campaign) -> Boolean): CampaignScreenChoice? =
        set.campaigns
            .filter { it.screen?.placements?.contains(placement) == true && matches(it) }
            .sortedWith(::compareRank)
            .firstNotNullOfOrNull { screenChoice(it, placement, set, params) }

    internal fun eventChoice(selection: CampaignSelection, screen: CampaignScreen, set: CampaignSet, params: CampaignParams): CampaignScreenChoice =
        choice(selection.campaign, ChosenScreen(screen, selection.params), CampaignSetLoader.ON_EVENT, set, params, selection.trigger.id)

    private fun previewed(input: CampaignDecisionInput, placement: String): Pair<Campaign, ChosenScreen>? {
        val set = input.set
        for (entry in input.preview.entries) {
            val campaign = set.campaigns.firstOrNull { it.id == entry.campaign } ?: continue
            val spec = campaign.screen ?: continue
            if (placement !in spec.placements) continue
            val choice = if (entry.screen != null) {
                set.screens[entry.screen]?.let { ChosenScreen(it, emptyList()) }
            } else {
                screen(spec.screen, set, input.params)
            }
            if (choice != null) return campaign to choice
        }
        return null
    }

    public fun screen(ref: CampaignScreenRef, set: CampaignSet, params: CampaignParams): ChosenScreen? = when (ref) {
        is CampaignScreenRef.Id -> set.screens[ref.id]?.let { ChosenScreen(it, emptyList()) }
        is CampaignScreenRef.Param -> (params.read(ref.key, CampaignParamType.STRING) as? CampaignValue.StringValue)
            ?.let { set.screens[it.value] }
            ?.let { ChosenScreen(it, listOf(ref.key)) }
    }

    private fun inGlobalHoldout(input: CampaignDecisionInput): Boolean =
        input.set.policy.globalHoldout &&
            Experiment.globalHoldoutSide(input.set.project, input.person, input.context.internalDevice).side == ExperimentSide.HOLDOUT

    private fun propensity(campaign: Campaign, side: CampaignSide, input: CampaignDecisionInput): Double =
        propensity(campaign, side, input.context.internalDevice)

    internal fun propensity(campaign: Campaign, side: CampaignSide, internalDevice: Boolean): Double = Experiment.round6(
        when {
            internalDevice -> if (side == CampaignSide.TREATMENT) 1.0 else 0.0
            side == CampaignSide.HOLDOUT -> Experiment.share(campaign.holdout)
            else -> 1 - Experiment.share(campaign.holdout)
        },
    )

    public fun busy(selection: CampaignSelection, setVersion: Int): CampaignRecheck.NotShown = skipped(selection, setVersion, CampaignSkipReason.BUSY)

    public fun movedOn(selection: CampaignSelection, setVersion: Int): CampaignRecheck.NotShown = skipped(selection, setVersion, CampaignSkipReason.MOVED_ON)

    private fun skipped(selection: CampaignSelection, setVersion: Int, reason: CampaignSkipReason) = CampaignRecheck.NotShown(
        CampaignOutcome.Skipped(reason),
        listOf(CampaignEvent.skipped(selection.campaign.id, setVersion, selection.trigger.id, reason)),
    )

    private suspend fun skipByProductLimit(
        campaign: Campaign,
        limited: CampaignOutcome.Limited,
        input: CampaignDecisionInput,
        reader: FactReader,
        counts: CampaignCountReader,
    ): CampaignSkipReason? {
        val reason = CampaignSkipReason.ofProductLimit(limited.what) ?: return null
        if (campaign.id in input.sides || input.history.record(campaign.id).shownCount > 0) return null
        val audience = campaign.audience ?: return reason
        return reason.takeIf { Evaluator(emptyMap(), reader, counts).evaluate(audience, Phase.DEVICE) == Match.YES }
    }

    private val PRODUCT_LIMITS = setOf("max_per_session", "max_per_day", "min_minutes_between")

    public val SDK_PLACEMENTS: Set<String> = setOf("after_decline", "after_abandon", "after_fail", "after_survey", CampaignSetLoader.ON_EVENT)

    public fun compareRank(lhs: Campaign, rhs: Campaign): Int {
        if (lhs.priority != rhs.priority) return rhs.priority.compareTo(lhs.priority)
        val l = lhs.startsAt ?: Long.MIN_VALUE
        val r = rhs.startsAt ?: Long.MIN_VALUE
        if (l != r) return r.compareTo(l)
        return lhs.id.compareTo(rhs.id)
    }

    private fun side(campaign: Campaign, input: CampaignDecisionInput): CampaignSide {
        if (input.context.internalDevice) return CampaignSide.TREATMENT
        input.sides[campaign.id]?.let { return it }
        val assignmentId = input.context.assignmentId ?: input.person
        val got = Experiment.holdoutSide(input.set.project, assignmentId, campaign.layer, campaign.holdout, internal = false)
        return if (got.side == ExperimentSide.HOLDOUT) CampaignSide.HOLDOUT else CampaignSide.TREATMENT
    }

    private class TriggerMatch(val trigger: CampaignTrigger?, val mismatch: Boolean, val unready: CampaignTrigger?)

    private suspend fun matchTrigger(campaign: Campaign, input: CampaignDecisionInput, counts: CampaignCountReader): TriggerMatch {
        val event = input.event
        var mismatch = false
        var unready: CampaignTrigger? = null
        for (trigger in campaign.triggers) {
            if (trigger.event != event.name) continue
            val condition = trigger.condition
            if (condition != null) {
                val evaluator = Evaluator(event.props, null)
                val match = evaluator.evaluate(condition, Phase.DEVICE)
                mismatch = mismatch || evaluator.mismatch
                if (match != Match.YES) continue
            }
            if (trigger.event == APP_UPDATED && !updatedAcross(campaign, input)) continue
            trigger.count?.let { count ->
                val reading = counts.trigger(trigger)
                if (!reading.ready) {
                    unready = unready ?: trigger
                    continue
                }
                if (!count.passes(reading.value ?: 0)) continue
            }
            return TriggerMatch(trigger, mismatch, unready)
        }
        return TriggerMatch(null, mismatch, unready)
    }

    internal fun matchesProps(condition: RuleCondition, props: Map<String, CampaignValue>): Boolean =
        condition.holds(props = { props[it]?.toJson() })

    private const val APP_UPDATED = "app_updated"

    private fun updatedAcross(campaign: Campaign, input: CampaignDecisionInput): Boolean {
        val range = campaign.appVersion[input.context.platform] ?: return false
        val text = (input.event.props["from_version"] as? CampaignValue.StringValue)?.value ?: return false
        val from = AppVersion.parse(text) ?: return false
        return from < range.min
    }

    public fun versionAgeDays(set: CampaignSet, platform: String, appVersion: String, now: Long): Int? {
        val version = AppVersion.parse(appVersion) ?: return null
        val release = set.releases[platform]?.firstOrNull { it.version == version } ?: return null
        if (release.halted) return null
        return maxOf(0L, Math.floorDiv(now - release.releasedAt, 86_400_000L)).toInt()
    }

    private fun inactive(campaign: Campaign, input: CampaignDecisionInput): CampaignOutcome? {
        val context = input.context
        if (campaign.status != "active") return CampaignOutcome.Inactive("status")
        if (context.platform !in campaign.platforms) return CampaignOutcome.Inactive("platform")
        if (campaign.screen?.anyAppVersion != true) {
            val range = campaign.appVersion[context.platform]
            val version = AppVersion.parse(context.appVersion)
            if (range == null || version == null || version !in range) return CampaignOutcome.Inactive("app_version")
        }
        if (context.channel !in campaign.channels) return CampaignOutcome.Inactive("channel")
        campaign.startsAt?.let { if (input.now < it) return CampaignOutcome.Inactive("not_started") }
        campaign.endsAt?.let { if (input.now >= it) return CampaignOutcome.Inactive("ended") }
        return null
    }

    private fun limit(campaign: Campaign, input: CampaignDecisionInput): CampaignOutcome.Limited? {
        val record = input.history.record(campaign.id)
        val limits = campaign.limits
        val now = input.now
        if (record.shownCount >= limits.maxShown) return CampaignOutcome.Limited("max_shown")
        limits.maxPerAppVersion?.let { max ->
            if ((record.shownByAppVersion[input.context.appVersion] ?: 0) >= max) return CampaignOutcome.Limited("max_per_app_version")
        }
        record.lastShownAt?.let { if (limits.minHoursBetween > 0 && now - it < limits.minHoursBetween * 3_600_000) return CampaignOutcome.Limited("min_hours_between") }
        record.dismissedAt?.let { if (limits.afterDismissDays > 0 && now - it < limits.afterDismissDays * 86_400_000) return CampaignOutcome.Limited("after_dismiss") }
        record.actionCompletedAt?.let { completed ->
            val days = limits.afterActionDays ?: return CampaignOutcome.Limited("after_action")
            if (now - completed < days * 86_400_000) return CampaignOutcome.Limited("after_action")
        }
        if (input.launchEvents.any { matches(limits.notAfterInLaunch, it) }) return CampaignOutcome.Limited("not_after_in_launch")
        if (input.sessionShown >= input.set.policy.maxPerSession) return CampaignOutcome.Limited("max_per_session")
        val zone = input.context.timeZone
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val shownToday = input.history.shownAt.count { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() == today }
        if (shownToday >= input.set.policy.maxPerDay) return CampaignOutcome.Limited("max_per_day")
        val last = input.history.lastPopupAt ?: return null
        return if (now - last < input.set.policy.minMinutesBetween * 60_000L) CampaignOutcome.Limited("min_minutes_between") else null
    }

    private sealed interface Resolved {
        data class Values(val values: Map<String, CampaignResolvedValue>, val params: List<String>, val screen: String? = null) : Resolved
        data class Skip(val reason: CampaignSkipReason) : Resolved
    }

    public fun resolveValues(campaign: Campaign, input: CampaignDecisionInput): Map<String, CampaignResolvedValue>? =
        (resolve(campaign, input) as? Resolved.Values)?.values

    private fun resolve(campaign: Campaign, input: CampaignDecisionInput): Resolved {
        campaign.screen?.let { spec ->
            val choice = screen(spec.screen, input.set, input.params) ?: return Resolved.Skip(CampaignSkipReason.SCREEN_MISSING)
            return Resolved.Values(emptyMap(), choice.params, choice.screen.id)
        }
        val placement = input.registry.placements[campaign.placement] ?: return Resolved.Skip(CampaignSkipReason.MISSING_LOCALE)
        val resolved = linkedMapOf<String, CampaignResolvedValue>()
        val used = mutableListOf<String>()
        fun param(raw: JsonElement?, type: CampaignParamType): CampaignValue? {
            val key = CampaignParams.keyOf(raw) ?: return null
            return input.params.read(key, type)?.also { used += key }
        }
        for ((name, field) in placement.fields) {
            val raw = campaign.values[name]
            when (field.type) {
                CampaignFieldType.TEXT -> {
                    val text = (param(raw, CampaignParamType.TEXT) as? CampaignValue.StringValue)?.value
                        ?: pickText(raw as? JsonObject, input.context.lang)
                        ?: campaign.textKey?.let { input.texts("$it.$name") }
                    if (text != null) resolved[name] = CampaignResolvedValue.Text(text)
                    else if (field.required) return Resolved.Skip(CampaignSkipReason.MISSING_LOCALE)
                }
                CampaignFieldType.IMAGE -> {
                    val image = CampaignImage.fromJson(raw) ?: continue
                    if (image is CampaignImage.Url && image.url !in input.imagesReady) return Resolved.Skip(CampaignSkipReason.IMAGE_NOT_READY)
                    resolved[name] = CampaignResolvedValue.Image(image)
                }
                CampaignFieldType.INT -> ((param(raw, CampaignParamType.INT) ?: CampaignValue.fromJson(raw)) as? CampaignValue.IntValue)
                    ?.let { resolved[name] = CampaignResolvedValue.IntValue(it.value) }
                CampaignFieldType.BOOL -> ((param(raw, CampaignParamType.BOOL) ?: CampaignValue.fromJson(raw)) as? CampaignValue.BoolValue)
                    ?.let { resolved[name] = CampaignResolvedValue.BoolValue(it.value) }
                CampaignFieldType.STRING -> ((param(raw, CampaignParamType.STRING) ?: CampaignValue.fromJson(raw)) as? CampaignValue.StringValue)
                    ?.let { resolved[name] = CampaignResolvedValue.StringValue(it.value) }
            }
        }
        return Resolved.Values(resolved, used)
    }

    internal fun pickText(texts: JsonObject?, lang: String): String? {
        if (texts == null || CampaignParams.keyOf(texts) != null) return null
        CampaignSetLoader.string(texts[lang])?.let { return it }
        val base = lang.substringBefore("-")
        return if (base == lang) null else CampaignSetLoader.string(texts[base])
    }

    private enum class Phase { DEVICE, FULL }
    private enum class Match { YES, NO, DEFERRED }

    private class FactReader(private val input: CampaignDecisionInput, private val read: suspend (String) -> CampaignValue?) {
        private val cache = mutableMapOf<String, CampaignValue?>()
        val serverRead = mutableListOf<String>()

        fun isServer(name: String) = input.registry.fact(name)?.source == CampaignFactSource.SERVER

        fun inSegment(id: String) = id in input.segments

        suspend fun lookup(name: String): CampaignValue? {
            if (cache.containsKey(name)) return cache[name]
            val value = sdkFact(name) ?: run {
                if (name in CampaignRegistry.sdkFacts) return@run null
                if (isServer(name)) serverRead.add(name)
                try { read(name) } catch (_: Exception) { null }
            }
            cache[name] = value
            return value
        }

        private fun sdkFact(name: String): CampaignValue? {
            val context = input.context
            return when (name) {
                "platform" -> CampaignValue.of(context.platform)
                "app_version" -> CampaignValue.of(context.appVersion)
                "build" -> CampaignValue.of(context.build)
                "channel" -> CampaignValue.of(context.channel)
                "lang" -> CampaignValue.of(context.lang)
                "region" -> CampaignValue.of(context.region)
                "days_since_first_seen" -> CampaignValue.of(input.daysSinceFirstSeen)
                "session_seconds" -> input.sessionSeconds?.let(CampaignValue::of)
                "version_age_days" -> versionAgeDays(input.set, context.platform, context.appVersion, input.now)?.let(CampaignValue::of)
                else -> input.deviceFacts[name]
            }
        }
    }

    public fun remembersInLaunch(set: CampaignSet, event: ObservedEvent): Boolean =
        set.campaigns.any { matches(it.limits.notAfterInLaunch, event) }

    internal fun matches(forms: List<CampaignLaunchEvent>, event: ObservedEvent): Boolean = forms.any { form ->
        form.event == event.name && (form.condition == null || matchesProps(form.condition, event.props))
    }

    private class Evaluator(
        private val props: Map<String, CampaignValue>,
        private val reader: FactReader?,
        private val counts: CampaignCountReader? = null,
    ) {
        var mismatch = false
        var serverUnavailable = false
        var countNotReady = false

        suspend fun evaluate(condition: RuleCondition, phase: Phase): Match {
            when (condition) {
                is RuleCondition.All -> {
                    var deferred = false
                    for (child in condition.children) {
                        when (evaluate(child, phase)) {
                            Match.NO -> return Match.NO
                            Match.DEFERRED -> deferred = true
                            Match.YES -> Unit
                        }
                    }
                    return if (deferred) Match.DEFERRED else Match.YES
                }
                is RuleCondition.AnyOf -> {
                    var deferred = false
                    for (child in condition.children) {
                        when (evaluate(child, phase)) {
                            Match.YES -> return Match.YES
                            Match.DEFERRED -> deferred = true
                            Match.NO -> Unit
                        }
                    }
                    return if (deferred) Match.DEFERRED else Match.NO
                }
                is RuleCondition.Leaf -> {
                    val subject = condition.subject
                    if (subject is RuleCondition.Subject.Prop) return compare(props[subject.name], condition.operator)
                    val reader = reader ?: return Match.NO
                    val isServer = reader.isServer(subject.name)
                    if (isServer && phase == Phase.DEVICE) return Match.DEFERRED
                    val value = reader.lookup(subject.name)
                    val match = compare(value, condition.operator)
                    if (isServer && value == null && match == Match.NO) serverUnavailable = true
                    return match
                }
                is RuleCondition.Segment -> {
                    val member = reader?.inSegment(condition.id) ?: return Match.NO
                    return if (member != condition.not) Match.YES else Match.NO
                }
                is RuleCondition.Count -> {
                    val reading = counts?.condition(condition.count) ?: CampaignCountReading.NOT_READY
                    if (!reading.ready) {
                        countNotReady = true
                        return Match.NO
                    }
                    return if (condition.count.operator.matches(reading.value?.let(::JsonPrimitive)) == true) Match.YES else Match.NO
                }
            }
        }

        private fun compare(value: CampaignValue?, operator: RuleOperator): Match {
            val result = operator.matches(value?.toJson())
            if (result == null) {
                mismatch = true
                return Match.NO
            }
            return if (result) Match.YES else Match.NO
        }
    }
}

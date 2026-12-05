package com.appgrowstack.campaign

import java.time.Instant

private val CampaignDecisionInput.assignmentSourceInUse: String
    get() = context.assignmentSource ?: "install_id"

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
    val sides: Map<String, Experiment.Side> = emptyMap(),
    val segments: Set<String> = emptySet(),
)

public data class CampaignSelection(
    val campaign: Campaign,
    val trigger: CampaignTrigger,
    val values: Map<String, CampaignResolvedValue>,
    val variant: String? = null,
)

public data class CampaignDecision(
    val shown: CampaignSelection?,
    val outcomes: Map<String, CampaignOutcome>,
    val records: List<CampaignEvent>,
    val serverFactsRead: List<String>,
    val eligible: List<Eligible>,
) {
    public data class Eligible(val campaign: String, val trigger: String, val side: Experiment.Side, val variant: String? = null)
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
        val inGlobalHoldout = set.policy.globalHoldout && !input.context.internalDevice &&
            Experiment.globalUnit(set.project, input.person) < Experiment.GLOBAL_HOLDOUT
        val candidates = mutableListOf<Triple<Campaign, CampaignTrigger, CampaignVariant?>>()

        for (campaign in set.campaigns) {
            if (campaign.type == CampaignType.SCREEN) continue
            inactive(campaign, input)?.let { outcomes[campaign.id] = it; continue }

            val (trigger, triggerMismatch) = matchTrigger(campaign, input)
            if (triggerMismatch) records.add(CampaignEvent.rejected(campaign.id, version, CampaignRejectReason.TYPE_MISMATCH))
            if (trigger == null) { outcomes[campaign.id] = CampaignOutcome.NoTrigger; continue }

            limit(campaign, input)?.let { outcomes[campaign.id] = it; continue }

            campaign.audience?.let { audience ->
                val evaluator = Evaluator(emptyMap(), reader)
                var result = evaluator.evaluate(audience, Phase.DEVICE)
                if (result == Match.DEFERRED) result = evaluator.evaluate(audience, Phase.FULL)
                if (evaluator.mismatch) records.add(CampaignEvent.rejected(campaign.id, version, CampaignRejectReason.TYPE_MISMATCH))
                if (result != Match.YES) {
                    if (evaluator.serverUnavailable) {
                        outcomes[campaign.id] = CampaignOutcome.FactUnavailable
                        records.add(CampaignEvent.skipped(campaign.id, version, trigger.id, CampaignSkipReason.FACT_UNAVAILABLE))
                    } else {
                        outcomes[campaign.id] = CampaignOutcome.Audience
                    }
                    continue
                }
            }

            if (inGlobalHoldout) { outcomes[campaign.id] = CampaignOutcome.GlobalHoldout; continue }

            val side = side(campaign, input)
            val allocation = allocationOf(campaign, set)
            val variants = campaign.variants
            val index = if (side == Experiment.Side.TREATMENT && allocation != null && variants != null) {
                Experiment.variantIndex(set.project, input.context.assignmentId ?: input.person, campaign.id, allocation.weights, input.context.internalDevice)
            } else {
                null
            }
            val variant = if (index != null && variants != null) variants[index] else null
            val propensity = when {
                input.context.internalDevice -> if (side == Experiment.Side.TREATMENT) 1.0 else 0.0
                side == Experiment.Side.HOLDOUT -> campaign.holdout
                index != null && allocation != null -> (1 - campaign.holdout) * allocation.weights[index] / allocation.weights.sum()
                else -> 1 - campaign.holdout
            }
            records.add(CampaignEvent.eligible(
                campaign.id, version, trigger.id, side, Experiment.round6(propensity),
                variant = variant?.id, policyVersion = allocation?.policyVersion ?: version,
                assignmentSource = variant?.let { input.assignmentSourceInUse },
            ))
            eligible.add(CampaignDecision.Eligible(campaign.id, trigger.id, side, variant?.id))
            if (side == Experiment.Side.HOLDOUT) {
                outcomes[campaign.id] = CampaignOutcome.HeldOut
                continue
            }
            candidates.add(Triple(campaign, trigger, variant))
        }

        val sorted = candidates.sortedWith { a, b -> compareRank(a.first, b.first) }
        val winner = sorted.firstOrNull()
            ?: return CampaignDecision(null, outcomes, records, reader.serverRead.toList(), eligible)
        for ((loser, loserTrigger, _) in sorted.drop(1)) {
            outcomes[loser.id] = CampaignOutcome.Skipped(CampaignSkipReason.LOWER_PRIORITY)
            records.add(CampaignEvent.skipped(loser.id, version, loserTrigger.id, CampaignSkipReason.LOWER_PRIORITY))
        }
        val (campaign, trigger, variant) = winner
        var shown: CampaignSelection? = null
        when (val values = resolve(campaign, input, variant)) {
            is Resolved.Values -> {
                outcomes[campaign.id] = CampaignOutcome.Show
                shown = CampaignSelection(campaign, trigger, values.values, variant?.id)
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
        val matched = matchTrigger(campaign, input).first ?: return CampaignRecheck.NotShown(CampaignOutcome.NoTrigger, emptyList())
        limit(campaign, input)?.let { return CampaignRecheck.NotShown(it, emptyList()) }
        val variant = campaign.variants?.firstOrNull { it.id == selection.variant }
        return when (val values = resolve(campaign, input, variant)) {
            is Resolved.Values -> CampaignRecheck.Show(CampaignSelection(campaign, matched, values.values, variant?.id))
            is Resolved.Skip -> CampaignRecheck.NotShown(
                CampaignOutcome.Skipped(values.reason),
                listOf(CampaignEvent.skipped(id, input.set.version, matched.id, values.reason)),
            )
        }
    }

    public data class PlacementResult(
        val decision: CampaignPlacementDecision,
        val outcomes: Map<String, CampaignOutcome>,
        val records: List<CampaignEvent>,
        val eligible: List<CampaignDecision.Eligible>,
    )

    public suspend fun decidePlacement(input: CampaignDecisionInput, placement: String, facts: suspend (String) -> CampaignValue?): PlacementResult {
        val set = input.set
        val version = set.version
        val outcomes = linkedMapOf<String, CampaignOutcome>()
        val records = mutableListOf<CampaignEvent>()
        val eligible = mutableListOf<CampaignDecision.Eligible>()
        val reader = FactReader(input, facts)
        val inGlobalHoldout = set.policy.globalHoldout && !input.context.internalDevice &&
            Experiment.globalUnit(set.project, input.person) < Experiment.GLOBAL_HOLDOUT
        val candidates = mutableListOf<Pair<Campaign, CampaignScreenVariant>>()
        var heldOut: String? = null
        var globalHeld = false
        for (campaign in set.campaigns) {
            val spec = campaign.screen ?: continue
            if (placement !in spec.placements) continue
            inactive(campaign, input)?.let { outcomes[campaign.id] = it; continue }
            screenLimit(campaign, input)?.let { outcomes[campaign.id] = it; continue }
            campaign.audience?.let { audience ->
                val evaluator = Evaluator(emptyMap(), reader)
                var result = evaluator.evaluate(audience, Phase.DEVICE)
                if (result == Match.DEFERRED) result = evaluator.evaluate(audience, Phase.FULL)
                if (evaluator.mismatch) records.add(CampaignEvent.rejected(campaign.id, version, CampaignRejectReason.TYPE_MISMATCH))
                if (result != Match.YES) {
                    outcomes[campaign.id] = if (evaluator.serverUnavailable) CampaignOutcome.FactUnavailable else CampaignOutcome.Audience
                    continue
                }
            }
            if (inGlobalHoldout) { outcomes[campaign.id] = CampaignOutcome.GlobalHoldout; globalHeld = true; continue }
            val side = side(campaign, input)
            val allocation = allocationOf(campaign, set)!!
            val index = if (side == Experiment.Side.TREATMENT) {
                Experiment.variantIndex(set.project, input.context.assignmentId ?: input.person, campaign.id, allocation.weights, input.context.internalDevice)
            } else {
                null
            }
            val variant = index?.let { spec.variants[it] }
            val propensity = when {
                input.context.internalDevice -> if (side == Experiment.Side.TREATMENT) 1.0 else 0.0
                side == Experiment.Side.HOLDOUT -> campaign.holdout
                else -> (1 - campaign.holdout) * allocation.weights[index!!] / allocation.weights.sum()
            }
            records.add(CampaignEvent.eligible(
                campaign.id, version, placement, side, Experiment.round6(propensity),
                variant = variant?.id, policyVersion = allocation.policyVersion, assignmentSource = variant?.let { input.assignmentSourceInUse },
            ))
            eligible.add(CampaignDecision.Eligible(campaign.id, placement, side, variant?.id))
            if (variant == null) {
                outcomes[campaign.id] = CampaignOutcome.HeldOut
                heldOut = heldOut ?: campaign.id
                continue
            }
            candidates.add(campaign to variant)
        }
        val sorted = candidates.sortedWith { a, b -> compareRank(a.first, b.first) }
        val winner = sorted.firstOrNull()
        if (winner == null) {
            val skip = when {
                heldOut != null -> CampaignPlacementDecision.Skip(CampaignPlacementDecision.HELD_OUT, heldOut)
                globalHeld -> CampaignPlacementDecision.Skip(CampaignPlacementDecision.GLOBAL_HOLDOUT)
                else -> CampaignPlacementDecision.Skip(CampaignPlacementDecision.NO_CAMPAIGN)
            }
            return PlacementResult(skip, outcomes, records, eligible)
        }
        for ((loser, _) in sorted.drop(1)) {
            outcomes[loser.id] = CampaignOutcome.Skipped(CampaignSkipReason.LOWER_PRIORITY)
            records.add(CampaignEvent.skipped(loser.id, version, placement, CampaignSkipReason.LOWER_PRIORITY))
        }
        val (campaign, variant) = winner
        outcomes[campaign.id] = CampaignOutcome.Show
        val allocation = allocationOf(campaign, set)!!
        val index = campaign.screen!!.variants.indexOf(variant)
        val propensity = if (input.context.internalDevice) 1.0 else (1 - campaign.holdout) * allocation.weights[index] / allocation.weights.sum()
        return PlacementResult(
            CampaignPlacementDecision.Show(campaign.id, variant.id, set.screens.getValue(variant.screen), version, Experiment.round6(propensity), set.screens),
            outcomes, records, eligible,
        )
    }

    private fun screenLimit(campaign: Campaign, input: CampaignDecisionInput): CampaignOutcome? {
        val record = input.history.record(campaign.id)
        val limits = campaign.limits
        val now = input.now
        if (record.shownCount >= limits.maxShown) return CampaignOutcome.Limited("max_shown")
        limits.maxPerAppVersion?.let { max ->
            if ((record.shownByAppVersion[input.context.appVersion] ?: 0) >= max) return CampaignOutcome.Limited("max_per_app_version")
        }
        record.lastShownAt?.let { if (now - it < limits.minHoursBetween * 3_600_000) return CampaignOutcome.Limited("min_hours_between") }
        record.dismissedAt?.let { if (now - it < limits.afterDismissDays * 86_400_000) return CampaignOutcome.Limited("after_dismiss") }
        record.actionCompletedAt?.let { completed ->
            val days = limits.afterActionDays ?: return CampaignOutcome.Limited("after_action")
            if (now - completed < days * 86_400_000) return CampaignOutcome.Limited("after_action")
        }
        return null
    }

    public fun busy(selection: CampaignSelection, setVersion: Int): CampaignRecheck.NotShown = CampaignRecheck.NotShown(
        CampaignOutcome.Skipped(CampaignSkipReason.BUSY),
        listOf(CampaignEvent.skipped(selection.campaign.id, setVersion, selection.trigger.id, CampaignSkipReason.BUSY)),
    )

    public fun allocationOf(campaign: Campaign, set: CampaignSet): CampaignAllocation? {
        val variants = campaign.variants ?: return null
        return set.allocations[campaign.id] ?: CampaignAllocation(variants.map { 1 }, set.version)
    }

    public fun compareRank(lhs: Campaign, rhs: Campaign): Int {
        if (lhs.priority != rhs.priority) return rhs.priority.compareTo(lhs.priority)
        val l = lhs.startsAt ?: Long.MIN_VALUE
        val r = rhs.startsAt ?: Long.MIN_VALUE
        if (l != r) return r.compareTo(l)
        return lhs.id.compareTo(rhs.id)
    }

    private fun side(campaign: Campaign, input: CampaignDecisionInput): Experiment.Side {
        if (input.context.internalDevice) return Experiment.Side.TREATMENT
        input.sides[campaign.id]?.let { return it }
        return Experiment.assign(input.set.project, input.person, campaign.id, campaign.holdout, internal = false).side
    }

    private fun matchTrigger(campaign: Campaign, input: CampaignDecisionInput): Pair<CampaignTrigger?, Boolean> {
        val event = input.event
        var mismatch = false
        for (trigger in campaign.triggers) {
            if (trigger.event != event.name) continue
            val condition = trigger.condition
            if (condition != null) {
                val evaluator = Evaluator(event.props, null)
                val match = evaluator.evaluateNow(condition)
                mismatch = mismatch || evaluator.mismatch
                if (match != Match.YES) continue
            }
            if (trigger.event == APP_UPDATED && !updatedAcross(campaign, input)) continue
            return trigger to mismatch
        }
        return null to mismatch
    }

    private const val APP_UPDATED = "app_updated"

    private fun updatedAcross(campaign: Campaign, input: CampaignDecisionInput): Boolean {
        val range = campaign.appVersion[input.context.platform] ?: return false
        val text = (input.event.props["from_version"] as? CampaignValue.StringValue)?.value ?: return false
        val from = CampaignVersion.parse(text) ?: return false
        return from < range.min
    }

    public fun versionAgeDays(set: CampaignSet, platform: String, appVersion: String, now: Long): Int? {
        val version = CampaignVersion.parse(appVersion) ?: return null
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
            val version = CampaignVersion.parse(context.appVersion)
            if (range == null || version == null || version !in range) return CampaignOutcome.Inactive("app_version")
        }
        if (context.channel !in campaign.channels) return CampaignOutcome.Inactive("channel")
        campaign.startsAt?.let { if (input.now < it) return CampaignOutcome.Inactive("not_started") }
        campaign.endsAt?.let { if (input.now >= it) return CampaignOutcome.Inactive("ended") }
        return null
    }

    private fun limit(campaign: Campaign, input: CampaignDecisionInput): CampaignOutcome? {
        val record = input.history.record(campaign.id)
        val limits = campaign.limits
        val now = input.now
        if (record.shownCount >= limits.maxShown) return CampaignOutcome.Limited("max_shown")
        limits.maxPerAppVersion?.let { max ->
            if ((record.shownByAppVersion[input.context.appVersion] ?: 0) >= max) return CampaignOutcome.Limited("max_per_app_version")
        }
        record.lastShownAt?.let { if (now - it < limits.minHoursBetween * 3_600_000) return CampaignOutcome.Limited("min_hours_between") }
        record.dismissedAt?.let { if (now - it < limits.afterDismissDays * 86_400_000) return CampaignOutcome.Limited("after_dismiss") }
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
        return null
    }

    private sealed interface Resolved {
        data class Values(val values: Map<String, CampaignResolvedValue>) : Resolved
        data class Skip(val reason: CampaignSkipReason) : Resolved
    }

    public fun resolveValues(campaign: Campaign, input: CampaignDecisionInput, variant: CampaignVariant? = null): Map<String, CampaignResolvedValue>? =
        (resolve(campaign, input, variant) as? Resolved.Values)?.values

    private fun resolve(campaign: Campaign, input: CampaignDecisionInput, variant: CampaignVariant? = null): Resolved {
        val placement = input.registry.placements[campaign.placement] ?: return Resolved.Skip(CampaignSkipReason.MISSING_LOCALE)
        val values = if (variant != null) campaign.values + variant.values else campaign.values
        val textKey = variant?.textKey ?: campaign.textKey
        val resolved = linkedMapOf<String, CampaignResolvedValue>()
        for ((name, field) in placement.fields) {
            val raw = values[name]
            when (field.type) {
                CampaignFieldType.TEXT -> {
                    val text = pickText(raw as? kotlinx.serialization.json.JsonObject, input.context.lang)
                        ?: textKey?.let { input.texts("$it.$name") }
                    if (text != null) resolved[name] = CampaignResolvedValue.Text(text)
                    else if (field.required) return Resolved.Skip(CampaignSkipReason.MISSING_LOCALE)
                }
                CampaignFieldType.IMAGE -> {
                    val image = CampaignImage.fromJson(raw) ?: continue
                    if (image is CampaignImage.Url && image.url !in input.imagesReady) return Resolved.Skip(CampaignSkipReason.IMAGE_NOT_READY)
                    resolved[name] = CampaignResolvedValue.Image(image)
                }
                CampaignFieldType.INT -> (CampaignValue.fromJson(raw) as? CampaignValue.IntValue)?.let { resolved[name] = CampaignResolvedValue.IntValue(it.value) }
                CampaignFieldType.BOOL -> (CampaignValue.fromJson(raw) as? CampaignValue.BoolValue)?.let { resolved[name] = CampaignResolvedValue.BoolValue(it.value) }
                CampaignFieldType.STRING -> (CampaignValue.fromJson(raw) as? CampaignValue.StringValue)?.let { resolved[name] = CampaignResolvedValue.StringValue(it.value) }
            }
        }
        return Resolved.Values(resolved)
    }

    internal fun pickText(texts: kotlinx.serialization.json.JsonObject?, lang: String): String? {
        if (texts == null) return null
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
                else -> null
            }
        }
    }

    public fun remembersInLaunch(set: CampaignSet, event: ObservedEvent): Boolean =
        set.campaigns.any { matches(it.limits.notAfterInLaunch, event) }

    internal fun matches(forms: List<CampaignLaunchEvent>, event: ObservedEvent): Boolean = forms.any { form ->
        form.event == event.name && (form.condition == null || Evaluator(event.props, null).evaluateNow(form.condition) == Match.YES)
    }

    private class Evaluator(private val props: Map<String, CampaignValue>, private val reader: FactReader?) {
        var mismatch = false
        var serverUnavailable = false

        fun evaluateNow(condition: CampaignCondition): Match = when (condition) {
            is CampaignCondition.All -> {
                var result = Match.YES
                for (child in condition.children) if (evaluateNow(child) == Match.NO) { result = Match.NO; break }
                result
            }
            is CampaignCondition.AnyOf -> {
                var result = Match.NO
                for (child in condition.children) if (evaluateNow(child) == Match.YES) { result = Match.YES; break }
                result
            }
            is CampaignCondition.Leaf -> when (condition.subject) {
                is CampaignCondition.Subject.Prop -> compare(props[condition.subject.name], condition.operator)
                is CampaignCondition.Subject.Fact -> Match.NO
            }
            is CampaignCondition.Segment -> Match.NO
        }

        suspend fun evaluate(condition: CampaignCondition, phase: Phase): Match {
            when (condition) {
                is CampaignCondition.All -> {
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
                is CampaignCondition.AnyOf -> {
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
                is CampaignCondition.Leaf -> {
                    val subject = condition.subject
                    if (subject is CampaignCondition.Subject.Prop) return compare(props[subject.name], condition.operator)
                    val reader = reader ?: return Match.NO
                    val isServer = reader.isServer(subject.name)
                    if (isServer && phase == Phase.DEVICE) return Match.DEFERRED
                    val value = reader.lookup(subject.name)
                    val match = compare(value, condition.operator)
                    if (isServer && value == null && match == Match.NO) serverUnavailable = true
                    return match
                }
                is CampaignCondition.Segment -> {
                    val member = reader?.inSegment(condition.id) ?: return Match.NO
                    return if (member != condition.not) Match.YES else Match.NO
                }
            }
        }

        private fun compare(value: CampaignValue?, operator: CampaignCondition.Operator): Match {
            val result = operator.matches(value)
            if (result == null) {
                mismatch = true
                return Match.NO
            }
            return if (result) Match.YES else Match.NO
        }
    }
}

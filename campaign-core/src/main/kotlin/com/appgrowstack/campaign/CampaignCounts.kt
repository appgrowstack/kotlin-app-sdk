package com.appgrowstack.campaign

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

@Serializable
public data class CampaignCountEntry(
    val event: String,
    val where: String = "null",
    val startedAt: Long,
    val lastAt: Long? = null,
    val total: Long = 0,
    val days: Map<String, Long> = emptyMap(),
    val listedAt: Long = startedAt,
)

@Serializable
public data class CampaignCounts(
    val firstSeenAt: Long,
    val keys: List<CampaignCountEntry> = emptyList(),
    val notReadyReported: Set<String> = emptySet(),
) {
    public fun entry(event: String, where: String): CampaignCountEntry? = keys.firstOrNull { it.event == event && it.where == where }

    public companion object {
        public const val KEEP_DAYS: Int = 90
        public const val DROP_DAYS: Int = 30
        public const val START_GRACE_MINUTES: Int = 10
        public const val UNCOUNTED_PREFIX: String = "campaign"
    }
}

public data class CampaignCountReading(val ready: Boolean, val value: Long?) {
    public companion object {
        public val NOT_READY: CampaignCountReading = CampaignCountReading(false, null)
    }
}

internal object CampaignJson {
    fun canonical(json: JsonElement?): String = when (json) {
        null, is JsonNull -> "null"
        is JsonObject -> json.entries.sortedBy { it.key }.joinToString(",", "{", "}") { "${JsonPrimitive(it.key)}:${canonical(it.value)}" }
        is JsonArray -> json.joinToString(",", "[", "]") { canonical(it) }
        is JsonPrimitive -> if (json.isString) json.toString() else when (val value = CampaignValue.fromJson(json)) {
            is CampaignValue.IntValue -> value.value.toString()
            is CampaignValue.DoubleValue -> if (value.value == Math.floor(value.value) && !value.value.isInfinite()) value.value.toLong().toString() else value.value.toString()
            else -> json.content
        }
    }
}

internal class CampaignCountKey(val event: String, val where: String, val condition: CampaignCondition?)

internal class CampaignCountReader(
    private val store: CampaignCounts?,
    private val event: ObservedEvent,
    private val now: Long,
    private val zone: ZoneId,
) {
    private val today: LocalDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()

    private fun matchesNow(key: CampaignCountKey): Boolean =
        event.name == key.event && !event.name.startsWith(CampaignCounts.UNCOUNTED_PREFIX) &&
            (key.condition == null || CampaignRules.matchesProps(key.condition, event.props))

    private fun wholeLife(entry: CampaignCountEntry): Boolean = store != null && entry.startedAt <= store.firstSeenAt

    fun count(key: CampaignCountKey, withinDays: Int?): CampaignCountReading {
        val entry = store?.entry(key.event, key.where) ?: return CampaignCountReading.NOT_READY
        val added = if (matchesNow(key)) 1L else 0L
        if (withinDays == null) return if (wholeLife(entry)) CampaignCountReading(true, entry.total + added) else CampaignCountReading.NOT_READY
        val windowStart = today.minusDays((withinDays - 1).toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
        if (entry.startedAt > windowStart) return CampaignCountReading.NOT_READY
        var sum = added
        for (i in 0 until withinDays) sum += entry.days[today.minusDays(i.toLong()).toString()] ?: 0L
        return CampaignCountReading(true, sum)
    }

    fun daysSince(key: CampaignCountKey): CampaignCountReading {
        val entry = store?.entry(key.event, key.where) ?: return CampaignCountReading.NOT_READY
        if (matchesNow(key)) return CampaignCountReading(true, 0)
        entry.lastAt?.let { last ->
            val day = Instant.ofEpochMilli(last).atZone(zone).toLocalDate()
            return CampaignCountReading(true, ChronoUnit.DAYS.between(day, today))
        }
        return if (wholeLife(entry)) CampaignCountReading(true, null) else CampaignCountReading.NOT_READY
    }

    fun condition(count: CampaignCondition.Count): CampaignCountReading {
        val key = CampaignCountKey(count.event, count.whereJson, count.where)
        return when (count.measure) {
            CampaignCondition.CountMeasure.EVENT_COUNT -> count(key, count.withinDays)
            CampaignCondition.CountMeasure.DAYS_SINCE_EVENT -> daysSince(key)
        }
    }

    fun trigger(trigger: CampaignTrigger): CampaignCountReading {
        val count = trigger.count ?: return CampaignCountReading.NOT_READY
        return count(CampaignCountKey(trigger.event, trigger.whereJson, trigger.condition), count.withinDays)
    }
}

internal object CampaignCounting {
    private const val DAY_MS = 86_400_000L

    fun keysOf(set: CampaignSet): List<CampaignCountKey> {
        val out = linkedMapOf<String, CampaignCountKey>()
        fun add(key: CampaignCountKey) { out.putIfAbsent("${key.event}|${key.where}", key) }
        fun visit(condition: CampaignCondition?) {
            when (condition) {
                is CampaignCondition.All -> condition.children.forEach(::visit)
                is CampaignCondition.AnyOf -> condition.children.forEach(::visit)
                is CampaignCondition.Count -> add(CampaignCountKey(condition.event, condition.whereJson, condition.where))
                else -> Unit
            }
        }
        for (campaign in set.campaigns) {
            campaign.triggers.filter { it.count != null }.forEach { add(CampaignCountKey(it.event, it.whereJson, it.condition)) }
            visit(campaign.audience)
        }
        return out.values.toList()
    }

    fun updated(
        stored: CampaignCounts?,
        set: CampaignSet,
        event: ObservedEvent,
        now: Long,
        zone: ZoneId,
        firstSeenAt: Long,
        reported: Collection<String>,
    ): CampaignCounts {
        val base = stored ?: CampaignCounts(firstSeenAt)
        val keys = keysOf(set)
        val listed = keys.associateBy { "${it.event}|${it.where}" }
        val start = if (now - base.firstSeenAt <= CampaignCounts.START_GRACE_MINUTES * 60_000L) base.firstSeenAt else now
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val oldest = today.minusDays((CampaignCounts.KEEP_DAYS - 1).toLong()).toString()
        val kept = base.keys.mapNotNull { entry ->
            if ("${entry.event}|${entry.where}" in listed) entry.copy(listedAt = now)
            else entry.takeIf { now - it.listedAt < CampaignCounts.DROP_DAYS * DAY_MS }
        }
        val known = kept.map { "${it.event}|${it.where}" }.toSet()
        val added = keys.filter { "${it.event}|${it.where}" !in known }.map { CampaignCountEntry(it.event, it.where, startedAt = start, listedAt = now) }
        val counted = !event.name.startsWith(CampaignCounts.UNCOUNTED_PREFIX)
        val day = today.toString()
        val entries = (kept + added).map { entry ->
            val key = listed["${entry.event}|${entry.where}"]
            val hit = counted && key != null && event.name == entry.event &&
                (key.condition == null || CampaignRules.matchesProps(key.condition, event.props))
            val next = if (hit) entry.copy(total = entry.total + 1, lastAt = now, days = entry.days + (day to (entry.days[day] ?: 0L) + 1)) else entry
            next.copy(days = next.days.filterKeys { it >= oldest })
        }
        return base.copy(keys = entries, notReadyReported = base.notReadyReported + reported)
    }
}

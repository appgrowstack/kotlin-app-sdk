package com.appgrowstack.campaign

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.round
import kotlin.math.sqrt

public object Experiment {
    @Serializable
    public enum class Side(public val code: String) {
        @SerialName("treatment") TREATMENT("treatment"),
        @SerialName("holdout") HOLDOUT("holdout"),
    }

    public data class Assignment(val unit: Double, val side: Side)

    public fun hash32(input: String): Long {
        var hash = 0x811c9dc5.toInt()
        for (unit in input) {
            hash = hash xor unit.code
            hash *= 0x01000193
        }
        hash = hash xor (hash ushr 16)
        hash *= 0x85ebca6b.toInt()
        hash = hash xor (hash ushr 13)
        hash *= 0xc2b2ae35.toInt()
        hash = hash xor (hash ushr 16)
        return hash.toLong() and 0xffffffffL
    }

    public fun holdoutKey(project: String, person: String, campaign: String): String =
        "$project:$person:$campaign:holdout"

    public fun assign(project: String, person: String, campaign: String, holdout: Double, internal: Boolean): Assignment {
        val unit = hash32(holdoutKey(project, person, campaign)) / 4_294_967_296.0
        val side = if (!internal && unit < holdout) Side.HOLDOUT else Side.TREATMENT
        return Assignment(unit, side)
    }

    public fun variantKey(project: String, assignmentId: String, campaign: String): String =
        "$project:$assignmentId:$campaign:variant"

    public fun variantIndex(project: String, assignmentId: String, campaign: String, weights: List<Int>, internal: Boolean): Int {
        if (internal) return weights.indexOfFirst { it > 0 }.coerceAtLeast(0)
        return weightedIndex(hash32(variantKey(project, assignmentId, campaign)), weights)
    }

    internal fun weightedIndex(h: Long, weights: List<Int>): Int {
        val total = weights.sum().toLong()
        var cumulative = 0L
        for ((index, weight) in weights.withIndex()) {
            cumulative += weight
            if (weight > 0 && h * total < (cumulative shl 32)) return index
        }
        return weights.indexOfLast { it > 0 }.coerceAtLeast(0)
    }

    public const val GLOBAL_HOLDOUT: Double = 0.05

    public fun globalUnit(project: String, person: String): Double =
        hash32("$project:$person:global_holdout") / 4_294_967_296.0

    internal data class Reach(val counted: Boolean, val reached: Boolean)

    internal fun reach(firstEligibleAt: Long, withinHours: Double, goalAt: List<Long>, now: Long): Reach {
        val end = firstEligibleAt + withinHours * 3_600_000
        return Reach(
            counted = now >= end,
            reached = goalAt.any { it >= firstEligibleAt && it < end },
        )
    }

    internal data class Arm(val eligible: Int, val reached: Int)

    internal data class Comparison(
        val compared: Boolean,
        val treatmentRate: Double?,
        val holdoutRate: Double?,
        val diff: Double?,
        val low: Double?,
        val high: Double?,
    )

    internal fun compare(treatment: Arm, holdout: Arm, minPerArm: Int = 30): Comparison {
        fun rate(arm: Arm) = if (arm.eligible == 0) null else arm.reached.toDouble() / arm.eligible
        val pt = rate(treatment)
        val ph = rate(holdout)
        if (pt == null || ph == null || treatment.eligible < minPerArm || holdout.eligible < minPerArm) {
            return Comparison(false, pt?.let(::round6), ph?.let(::round6), null, null, null)
        }
        val diff = pt - ph
        val margin = 1.96 * sqrt(pt * (1 - pt) / treatment.eligible + ph * (1 - ph) / holdout.eligible)
        return Comparison(true, round6(pt), round6(ph), round6(diff), round6(diff - margin), round6(diff + margin))
    }

    internal fun round6(value: Double): Double {
        val rounded = round(value * 1_000_000) / 1_000_000
        return if (rounded == 0.0) 0.0 else rounded
    }
}

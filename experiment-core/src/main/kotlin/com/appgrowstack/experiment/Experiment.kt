package com.appgrowstack.experiment

import java.time.Duration
import java.time.Instant
import kotlin.math.round

public enum class AssignmentSource(public val wire: String) {
    APP_TRANSACTION("app_transaction"),
    ANDROID_ID("android_id"),
    INSTALL_ID("install_id");

    public companion object {
        public fun of(wire: String): AssignmentSource? = entries.firstOrNull { it.wire == wire }
    }
}

public data class Assignment(val id: String, val source: AssignmentSource)

public data class ExperimentBuckets(val from: Int, val to: Int) {
    init {
        require(from in 0 until to && to <= Experiment.LAYER_BUCKETS) { "buckets: 0 <= from < to <= ${Experiment.LAYER_BUCKETS}" }
    }

    public operator fun contains(bucket: Int): Boolean = bucket >= from && bucket < to

    public fun overlaps(other: ExperimentBuckets): Boolean = from < other.to && other.from < to

    public val share: Double get() = (to - from).toDouble() / Experiment.LAYER_BUCKETS

    public companion object {
        public val FULL: ExperimentBuckets = ExperimentBuckets(0, Experiment.LAYER_BUCKETS)
    }
}

public data class ExperimentSpec(
    val id: String,
    val layer: String,
    val weights: List<Int>,
    val buckets: ExperimentBuckets = ExperimentBuckets.FULL,
    val priceTest: Boolean = false,
    val rotation: ExperimentRotation? = null,
)

public enum class RotationPeriod(public val wire: String, public val length: Duration) {
    WEEKLY("weekly", Duration.ofDays(7));

    public companion object {
        public fun of(wire: String): RotationPeriod? = entries.firstOrNull { it.wire == wire }
    }
}

public data class ExperimentRotation(val period: RotationPeriod, val startsAt: Instant) {
    public fun round(now: Instant): Long = maxOf(0L, Math.floorDiv(Duration.between(startsAt, now).toMillis(), period.length.toMillis()))

    public fun index(now: Instant, arms: Int): Int = (round(now) % arms).toInt()
}

public sealed interface ExperimentAssignment {
    public val bucket: Int

    public data class Out(override val bucket: Int) : ExperimentAssignment

    public data class In(override val bucket: Int, val index: Int, val propensity: Double, val pinned: Boolean) : ExperimentAssignment
}

public data class VariantPick(val unit: Double, val index: Int)

public enum class ExperimentSide(public val wire: String) {
    TREATMENT("treatment"),
    HOLDOUT("holdout"),
}

public data class HoldoutSide(val bucket: Int, val side: ExperimentSide)

public object Experiment {
    public const val LAYER_BUCKETS: Int = 1000
    public const val MAX_HOLDOUT_BUCKETS: Int = 500
    public const val GLOBAL_HOLDOUT_LAYER: String = "global"
    public val GLOBAL_HOLDOUT_BUCKETS: ExperimentBuckets = ExperimentBuckets(0, 50)
    public val LAYER_NAME: Regex = Regex("^[a-z0-9_-]{1,40}$")
    private const val TWO_32 = 0x1_0000_0000L

    public fun hash32(input: String): Long {
        var h = 0x811c9dc5.toInt()
        for (c in input) {
            h = h xor c.code
            h *= 0x01000193
        }
        h = h xor (h ushr 16)
        h *= 0x85ebca6b.toInt()
        h = h xor (h ushr 13)
        h *= 0xc2b2ae35.toInt()
        h = h xor (h ushr 16)
        return h.toLong() and 0xFFFF_FFFFL
    }

    public fun layerKey(project: String, assignmentId: String, layer: String): String = "$project:$assignmentId:$layer:layer"

    public fun layerBucket(project: String, assignmentId: String, layer: String): Int =
        (hash32(layerKey(project, assignmentId, layer)) * LAYER_BUCKETS / TWO_32).toInt()

    public fun variantKey(project: String, assignmentId: String, experiment: String): String = "$project:$assignmentId:$experiment:variant"

    public fun variant(project: String, assignmentId: String, experiment: String, weights: List<Int>, internal: Boolean): VariantPick {
        require(weights.size in 2..4 && weights.all { it in 1..1000 }) { "weights: 2 to 4 whole numbers from 1 to 1000" }
        val h = hash32(variantKey(project, assignmentId, experiment))
        val unit = h.toDouble() / TWO_32
        if (internal) return VariantPick(unit, 0)
        val total = weights.sum().toLong()
        var cumulative = 0L
        for ((i, w) in weights.withIndex()) {
            cumulative += w
            if (h * total < cumulative * TWO_32) return VariantPick(unit, i)
        }
        return VariantPick(unit, weights.size - 1)
    }

    public fun propensity(weights: List<Int>, index: Int): Double {
        val total = weights.sum()
        if (total <= 0 || index !in weights.indices) return 0.0
        return round6(weights[index].toDouble() / total)
    }

    public fun assign(project: String, assignment: Assignment, experiment: ExperimentSpec, internal: Boolean, now: Instant = Instant.now()): ExperimentAssignment {
        val bucket = layerBucket(project, assignment.id, experiment.layer)
        if (internal) return ExperimentAssignment.In(bucket, 0, 1.0, pinned = true)
        if (bucket !in experiment.buckets) return ExperimentAssignment.Out(bucket)
        if (experiment.priceTest && assignment.source == AssignmentSource.INSTALL_ID) return ExperimentAssignment.In(bucket, 0, 1.0, pinned = true)
        experiment.rotation?.let { return ExperimentAssignment.In(bucket, it.index(now, experiment.weights.size), 1.0, pinned = false) }
        val index = variant(project, assignment.id, experiment.id, experiment.weights, internal = false).index
        return ExperimentAssignment.In(bucket, index, propensity(experiment.weights, index), pinned = false)
    }

    public fun isHoldoutBuckets(from: Int, to: Int): Boolean = from in 0 until to && to <= LAYER_BUCKETS && to - from <= MAX_HOLDOUT_BUCKETS

    public fun share(buckets: ExperimentBuckets?): Double = buckets?.share ?: 0.0

    public fun holdoutSide(project: String, assignmentId: String, layer: String, holdout: ExperimentBuckets?, internal: Boolean): HoldoutSide {
        val bucket = layerBucket(project, assignmentId, layer)
        val held = !internal && holdout != null && bucket in holdout
        return HoldoutSide(bucket, if (held) ExperimentSide.HOLDOUT else ExperimentSide.TREATMENT)
    }

    public fun globalHoldoutSide(project: String, person: String, internal: Boolean): HoldoutSide =
        holdoutSide(project, person, GLOBAL_HOLDOUT_LAYER, GLOBAL_HOLDOUT_BUCKETS, internal)

    public fun round6(value: Double): Double {
        val rounded = round(value * 1_000_000) / 1_000_000
        return if (rounded == 0.0) 0.0 else rounded
    }
}

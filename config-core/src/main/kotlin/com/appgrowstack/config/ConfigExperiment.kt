package com.appgrowstack.config

public data class ConfigVariantResult(val unit: Double, val index: Int)

public object ConfigExperiment {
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

    public fun variantKey(project: String, assignmentId: String, experiment: String): String = "$project:$assignmentId:$experiment:variant"

    public const val GLOBAL_HOLDOUT: Double = 0.05

    public fun inGlobalHoldout(project: String, person: String, internal: Boolean): Boolean =
        !internal && hash32("$project:$person:global_holdout").toDouble() / TWO_32 < GLOBAL_HOLDOUT

    public fun propensity(weights: List<Int>, index: Int, internal: Boolean): Double {
        if (internal) return if (index == 0) 1.0 else 0.0
        val total = weights.sum()
        if (total <= 0 || index !in weights.indices) return 0.0
        return Math.round(weights[index].toDouble() / total * 1_000_000) / 1_000_000.0
    }

    public fun variant(project: String, assignmentId: String, experiment: String, weights: List<Int>, internal: Boolean): ConfigVariantResult {
        require(weights.size in 2..4 && weights.all { it in 1..1000 }) { "weights: 2 to 4 whole numbers from 1 to 1000" }
        val h = hash32(variantKey(project, assignmentId, experiment))
        val unit = h.toDouble() / TWO_32
        if (internal) return ConfigVariantResult(unit, 0)
        val total = weights.sum().toLong()
        var cum = 0L
        for ((i, w) in weights.withIndex()) {
            cum += w
            if (h * total < cum * TWO_32) return ConfigVariantResult(unit, i)
        }
        return ConfigVariantResult(unit, weights.size - 1)
    }
}

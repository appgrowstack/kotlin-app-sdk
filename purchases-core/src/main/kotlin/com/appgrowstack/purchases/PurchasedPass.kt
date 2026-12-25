package com.appgrowstack.purchases

import java.time.Instant

internal data class PurchasedPass(val id: String, val length: PurchasePeriod?, val purchasedAt: Instant, val isRevoked: Boolean = false) {
    companion object {
        fun ends(passes: List<PurchasedPass>): List<Instant?> {
            val ends = arrayOfNulls<Instant>(passes.size)
            var last = Instant.MIN
            for (index in passes.indices.sortedWith(compareBy({ passes[it].purchasedAt }, { passes[it].id }))) {
                val pass = passes[index]
                if (pass.length == null || pass.isRevoked) continue
                last = pass.length.end(maxOf(last, pass.purchasedAt))
                ends[index] = last
            }
            return ends.toList()
        }
    }
}

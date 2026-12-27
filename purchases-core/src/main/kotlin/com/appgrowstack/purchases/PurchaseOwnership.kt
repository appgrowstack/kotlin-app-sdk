package com.appgrowstack.purchases

import java.time.Instant

public data class PurchaseRejection(val transaction: StoreTransaction, val reason: String, val person: String?, val version: String?) {
    internal val isBlocked: Boolean get() = version != null

    internal val isFinal: Boolean get() = reason in FINAL

    internal fun isDue(current: String): Boolean = version != null && version != current && !isFinal

    private companion object {
        val FINAL = setOf("purchase_gone", "test_store")
    }
}

public data class PurchaseOwnership(
    val person: String? = null,
    val unlinked: List<StoreTransaction> = emptyList(),
    val linked: List<String> = emptyList(),
    val waiting: Map<String, List<StoreTransaction>> = emptyMap(),
    val rejected: Map<String, PurchaseRejection> = emptyMap(),
    val held: Set<String> = emptySet(),
    val asked: Set<String> = emptySet(),
    val askedWaiting: Map<String, Set<String>> = emptyMap(),
) {
    internal data class Following(val ownership: PurchaseOwnership, val unsent: List<StoreTransaction>)

    internal fun isBlocked(transaction: StoreTransaction): Boolean = rejected[transaction.key]?.isBlocked == true

    internal fun isRefusedForGood(transaction: StoreTransaction): Boolean = rejected[transaction.key]?.isFinal == true

    internal fun isAsked(transaction: StoreTransaction): Boolean = transaction.key in asked

    internal fun asking(transactions: List<StoreTransaction>): PurchaseOwnership = copy(asked = asked + transactions.map { it.key })

    internal fun retrying(version: String, sendsUnlinked: Boolean, unsent: List<StoreTransaction>): Following {
        val due = rejected.filterValues { it.isDue(version) }
        if (due.isEmpty()) return Following(this, unsent)
        val (others, own) = due.values.partition { it.person != null && it.person != person }
        val (sendable, unsigned) = own.partition { it.person != null || !sendsUnlinked }
        val known = unlinked.map { it.purchaseId }.toSet()
        val next = copy(
            rejected = rejected + due.mapValues { it.value.copy(version = null) },
            unlinked = unlinked + unsigned.map { it.transaction }.filter { it.purchaseId !in known },
            waiting = others.fold(waiting) { all, one ->
                val owner = checkNotNull(one.person)
                all + (owner to EntitlementResolver.merged(all[owner].orEmpty() + one.transaction))
            },
        )
        return Following(next, EntitlementResolver.merged(unsent + sendable.map { it.transaction }))
    }

    internal fun joining(merged: Set<String>, unsent: List<StoreTransaction>): Following {
        val (joined, others) = waiting.entries.partition { it.key in merged }
        val next = copy(waiting = others.associate { it.key to it.value }, asked = asked + askedBy(merged), askedWaiting = askedWaiting - merged)
        return Following(next, EntitlementResolver.merged(joined.flatMap { it.value } + unsent))
    }

    private fun askedBy(people: Set<String>): Set<String> = people.flatMap { askedWaiting[it].orEmpty() }.toSet()

    internal fun become(next: String?, unsent: List<StoreTransaction>): Following {
        if (next == person) return Following(this, unsent)
        val held = if (person != null && unsent.isNotEmpty()) waiting + (person to EntitlementResolver.merged(waiting[person].orEmpty() + unsent)) else waiting
        val carried = if (person == null) unsent else emptyList()
        val askedBefore = if (person != null && asked.isNotEmpty()) askedWaiting + (person to asked) else askedWaiting
        if (next == null) return Following(copy(person = null, waiting = held, asked = emptySet(), askedWaiting = askedBefore), carried)
        val (signed, unsigned) = carried.partition { it.signed.isNotEmpty() }
        val remembered = without(signed) + signed
        val following = copy(
            person = next, unlinked = remembered, waiting = held - next,
            asked = askedBefore[next].orEmpty(), askedWaiting = askedBefore - next,
        )
        return Following(following, EntitlementResolver.merged(held[next].orEmpty() + unsigned))
    }

    internal fun usedUp(owned: List<StoreTransaction>, catalog: PurchaseCatalog): List<StoreTransaction> =
        (missing(owned).filter { catalog.isPass(it) } + unlinked.filter { person != null && catalog.isConsumable(it) }).filter { it.purchaseId !in held }

    internal fun hasAccepted(transaction: StoreTransaction): Boolean {
        if (transaction.purchaseId in linked) return true
        return person == null && transaction.key !in rejected && unlinked.any { it.purchaseId == transaction.purchaseId }
    }

    internal fun waitsForAnotherPerson(transaction: StoreTransaction): Boolean =
        waiting.values.any { kept -> kept.any { it.purchaseId == transaction.purchaseId } }

    internal fun withoutPassesOfAnotherAccount(owned: List<StoreTransaction>, catalog: PurchaseCatalog, now: Instant): PurchaseOwnership {
        val returned = owned.map { it.purchaseId }.toSet()
        val current = if (held.any { it in returned }) copy(held = emptySet()) else this
        val missing = current.missing(owned)
        val products = owned.map { it.productId }.toSet()
        val running = missing.filter { catalog.isRunning(it, now) }
        val gone = running.filter { catalog.isPass(it) }
        val signs = gone + running.filter { !catalog.isPass(it) && it.productId !in products && it.purchaseId !in current.held }
        val isSameAccount = unlinked.any { it.purchaseId in returned }
        val held = if (signs.isEmpty() || isSameAccount) current.held else current.held + missing.filter { catalog.isPass(it) }.map { it.purchaseId } + signs.map { it.purchaseId }
        return current.claimed(gone).copy(held = held)
    }

    internal fun withoutEnded(owned: List<StoreTransaction>, catalog: PurchaseCatalog, now: Instant): PurchaseOwnership =
        claimed(missing(owned).filter { !catalog.isPass(it) && it.expiresAt?.isAfter(now) == false })

    internal fun dated(answer: ServerEntitlement, uncovered: List<StoreTransaction>, catalog: PurchaseCatalog, now: Instant): PurchaseOwnership {
        if (person != null || answer.productId == null) return this
        val hasEnded = answer.state == EntitlementState.EXPIRED || answer.state == EntitlementState.REVOKED
        val end = if (hasEnded) now else answer.graceUntil ?: answer.expiresAt ?: return this
        val skipped = uncovered.map { it.purchaseId }.toSet()
        return copy(
            unlinked = unlinked.map {
                val isKnown = it.productId != answer.productId || it.purchaseId in skipped || catalog.isPass(it) ||
                    (hasEnded && it.expiresAt?.isAfter(now) == false)
                if (isKnown) it else it.copy(expiresAt = end)
            },
        )
    }

    private fun missing(owned: List<StoreTransaction>): List<StoreTransaction> {
        val returned = owned.map { it.purchaseId }.toSet()
        return unlinked.filter { it.purchaseId !in returned }
    }

    private fun PurchaseCatalog.isPass(transaction: StoreTransaction): Boolean =
        plan(transaction.productId, transaction.basePlan) == PurchasePlan.PASS

    private fun PurchaseCatalog.isRunning(transaction: StoreTransaction, now: Instant): Boolean =
        when (val end = end(transaction.productId, transaction.basePlan, transaction.purchasedAt, transaction.expiresAt)) {
            is PurchaseEnd.At -> end.at.isAfter(now)
            else -> plan(transaction.productId, transaction.basePlan) == PurchasePlan.LIFETIME
        }

    internal fun claimed(transactions: List<StoreTransaction>): PurchaseOwnership = copy(unlinked = without(transactions))

    private fun without(transactions: List<StoreTransaction>): List<StoreTransaction> {
        val ids = transactions.map { it.purchaseId }.toSet()
        return unlinked.filter { it.purchaseId !in ids }
    }

    internal fun rejecting(rejections: List<RejectedTransaction>, version: String): PurchaseOwnership =
        claimed(rejections.map { it.transaction })
            .copy(asked = asked - rejections.map { it.transaction.key }.toSet(), rejected = rejected + rejections.associate { it.transaction.key to PurchaseRejection(it.transaction, it.reason, person, version) })

    internal fun accept(transactions: List<StoreTransaction>): PurchaseOwnership {
        val ids = transactions.map { it.purchaseId }.toSet()
        val keys = transactions.map { it.key }.toSet()
        val accepted = copy(rejected = rejected - keys, asked = asked - keys)
        return if (person == null) {
            accepted.copy(unlinked = without(transactions) + transactions.filter { it.signed.isNotEmpty() && it.purchaseId !in linked })
        } else {
            accepted.claimed(transactions).copy(linked = (linked - ids) + ids.sorted())
        }
    }

    internal fun withoutPurchases(): PurchaseOwnership = PurchaseOwnership(person = person, linked = linked)
}

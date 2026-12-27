package com.appgrowstack.purchases

import java.time.Duration
import java.time.Instant

internal object EntitlementDeadline {
    val SETTLE: Duration = Duration.ofSeconds(30)
    val LONGEST_WAIT: Duration = EntitlementRules.FRESH

    fun next(answer: Entitlement, record: EntitlementRecord, store: StoreEntitlement?, grace: Duration, now: Instant): Instant? {
        if (!answer.isPremium || answer.source == EntitlementSource.OVERRIDE) return null
        val server = record.cache?.entitlement?.takeIf { it.active }
        val serverEnd = server?.let { if (it.state == EntitlementState.GRACE) it.graceUntil ?: it.expiresAt else it.expiresAt }
        val appEnd = answer.expiresAt.takeIf { answer.source == EntitlementSource.GRANT && answer.grant?.kind == EntitlementGrantKind.APP }
        val lateStoreEnd = record.lastStore?.expiresAt.takeIf { answer.source == EntitlementSource.LOCAL && answer.state == EntitlementState.GRACE }
        val ended = record.cache?.entitlement?.takeIf { !it.active && it.productId == answer.productId }?.expiresAt
        val staleStoreEnd = ended.takeIf { answer.source == EntitlementSource.LOCAL && answer.expiresAt == null && answer.productId != null }
        val ends = listOfNotNull(serverEnd, store?.expiresAt, appEnd, lateStoreEnd, staleStoreEnd)
        val changes = listOfNotNull(
            server?.graceUntil, record.app?.grant?.until, (server?.graceUntil ?: server?.expiresAt)?.plus(grace), record.lastStore?.expiresAt?.plus(grace),
        )
        val coming = (ends + changes).filter { it.isAfter(now) }.minOrNull()
        val passed = ends.maxOrNull()?.takeIf { !it.isAfter(now) } ?: return coming
        val settled = passed.plus(SETTLE)
        val again = if (now.isBefore(settled)) settled else now.plus(EntitlementRules.FRESH)
        return listOfNotNull(coming, again).min()
    }

    fun awaitedRenewal(previous: Entitlement, next: Entitlement, now: Instant): Instant? {
        val lostPremium = previous.isPremium && !next.isPremium && previous.state == EntitlementState.ACTIVE
        val wasRenewable = (previous.source == EntitlementSource.STORE || previous.source == EntitlementSource.LOCAL) &&
            previous.plan?.needsKnownEnd != true && previous.willRenew != false
        return previous.expiresAt?.takeIf { lostPremium && wasRenewable && mayRenew(next) && !it.isAfter(now) }
    }

    fun mayRenew(ended: Entitlement): Boolean =
        ended.source != EntitlementSource.OVERRIDE && ended.state != EntitlementState.REVOKED && ended.willRenew != false
}

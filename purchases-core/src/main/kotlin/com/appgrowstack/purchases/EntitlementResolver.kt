package com.appgrowstack.purchases

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

public interface EntitlementServer {
    public suspend fun read(): ServerEntitlement?
    public suspend fun send(asked: List<StoreTransaction>, person: String?, refreshing: List<StoreTransaction>): EntitlementSending

    public val person: String? get() = null

    public val readsPurchases: Boolean get() = true

    public suspend fun mergedPeople(from: Set<String>): Set<String> = emptySet()

    public val latest: EntitlementCache? get() = null

    public val changes: Flow<Unit> get() = emptyFlow()

    public fun forget() {}
}

public interface PurchaseSimulating {
    public suspend fun purchase(pkg: PurchasePackage): PurchaseOutcome?
    public suspend fun restore(): RestoreOutcome?
}

public data class EntitlementChange(val from: Entitlement, val to: Entitlement)

public class EntitlementResolver(
    private val purchasing: StorePurchasing,
    private val server: EntitlementServer,
    private val store: EntitlementStore,
    private val now: () -> Instant,
    private val catalog: () -> PurchaseCatalog = { PurchaseCatalog.EMPTY },
    private val overriding: EntitlementOverriding? = null,
    private val simulating: PurchaseSimulating? = null,
    private val app: AppEntitlementReading? = null,
    private val grace: java.time.Duration = GRACE,
    appVersion: String = "",
    private val onRejected: (RejectedTransaction) -> Unit = {},
    private val onChange: (EntitlementChange) -> Unit = {},
) {
    private val version = "$appVersion/${PurchasesSdk.VERSION}"

    private enum class Delivery { NONE, UNDELIVERED, EVERYTHING }

    private val state = MutableStateFlow(Entitlement.INITIAL)
    private val answered = MutableStateFlow(false)
    private val turn = Mutex()
    private val buying = Mutex()
    private var postponed: Map<String, String> = emptyMap()
    private var unchecked: List<StoreTransaction> = emptyList()
    private var acceptedNow: List<StoreTransaction> = emptyList()
    private val personHasChanged = AtomicBoolean(false)
    private val personChanges = Channel<Unit>(Channel.CONFLATED)
    private val alarms = MutableSharedFlow<Instant?>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val rings = Channel<Unit>(Channel.CONFLATED)
    private var forgotAnswers = false
    private var showsAnotherPerson = false
    private val forgetting = AtomicInteger(0)

    @Volatile
    private var sending: CoroutineScope? = null

    @Volatile
    internal var nextCheck: Instant? = null
        private set

    public val updates: StateFlow<Entitlement> = state.asStateFlow()

    public val current: Entitlement get() = state.value

    public var storeAnswer: StoreEntitlement? = null
        private set

    public val cachedAt: Instant? get() = store.record.cache?.readAt

    public suspend fun ready(timeout: Duration = READY_TIMEOUT): Entitlement? =
        withTimeoutOrNull(timeout) { answered.first { it } }?.let { current }

    public fun start(scope: CoroutineScope): Job = scope.launch {
        sending = this
        launch {
            purchasing.transactionUpdates().collect { transaction -> record(listOf(transaction)) }
        }
        launch {
            server.changes.collect { adoptChange() }
        }
        launch {
            for (change in personChanges) foreground()
        }
        launch {
            alarms.collectLatest { due ->
                if (due != null) {
                    waitUntil(due)
                    rings.trySend(Unit)
                }
            }
        }
        launch {
            for (ring in rings) check()
        }
        foreground()
    }

    public suspend fun foreground(): Entitlement = turn.withLock { resolve(force = false, Delivery.EVERYTHING) }

    public suspend fun refresh(force: Boolean = false): Entitlement = turn.withLock { resolve(force, Delivery.UNDELIVERED) }

    internal suspend fun check(): Unit = turn.withLock {
        val due = nextCheck ?: return@withLock
        if (due.isAfter(now())) schedule(due) else resolve(force = true, Delivery.UNDELIVERED)
    }

    private fun schedule(due: Instant?) {
        nextCheck = due
        alarms.tryEmit(due)
    }

    private suspend fun waitUntil(due: Instant) {
        while (true) {
            val at = now()
            if (!due.isAfter(at)) return
            val left = java.time.Duration.between(at, due).coerceAtMost(EntitlementDeadline.LONGEST_WAIT)
            delay(left.toMillis().coerceAtLeast(1))
        }
    }

    public suspend fun record(transactions: List<StoreTransaction>): Entitlement = record(transactions, isAsked = false)

    private suspend fun recordBought(transaction: StoreTransaction, wasPremium: Boolean) {
        val scope = sending?.takeIf { it.isActive && !wasPremium }
        if (scope == null) {
            recordAsked(listOf(transaction))
            return
        }
        val recording = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            recordAsked(listOf(transaction))
        }
        val premium = scope.launch { state.first { it.isPremium } }
        select {
            premium.onJoin {}
            recording.onJoin {}
        }
        premium.cancel()
    }

    private suspend fun recordAsked(transactions: List<StoreTransaction>): Entitlement = withContext(NonCancellable) { record(transactions, isAsked = true) }

    private suspend fun record(arrived: List<StoreTransaction>, isAsked: Boolean): Entitlement = turn.withLock {
        followPerson()
        val ownership = store.record.ownership
        val transactions = arrived.filterNot {
            catalog().isConsumable(it) && (ownership.waitsForAnotherPerson(it) || (isAsked && ownership.hasAccepted(it)))
        }
        save { record ->
            record.copy(
                unsent = merged(record.unsent + transactions.filter { isAsked || !record.ownership.isBlocked(it) }),
                ownership = if (isAsked) record.ownership.asking(transactions) else record.ownership,
            )
        }
        postponed = postponed - transactions.map { it.key }.toSet()
        resolve(force = isAsked && transactions.isEmpty(), Delivery.UNDELIVERED, transactions)
    }

    public suspend fun purchase(pkg: PurchasePackage, option: PurchaseOption? = null): PurchaseOutcome {
        if (!buying.tryLock()) return PurchaseOutcome.Cancelled
        try {
            return buy(pkg, option)
        } finally {
            buying.unlock()
        }
    }

    private suspend fun buy(pkg: PurchasePackage, option: PurchaseOption?): PurchaseOutcome {
        simulating?.purchase(pkg)?.let { simulated ->
            refresh()
            return simulated
        }
        if (pkg.plan == PurchasePlan.CONSUMABLE && isStillOwned(pkg.productId)) foreground()
        val wasPremium = current.isPremium
        val outcome = purchasing.purchase(pkg, option)
        when (outcome) {
            is PurchaseOutcome.Purchased -> recordBought(outcome.transaction, wasPremium)
            PurchaseOutcome.Pending -> refresh(force = true)
            else -> Unit
        }
        return outcome
    }

    private suspend fun isStillOwned(productId: String): Boolean =
        store.record.unsent.any { it.productId == productId } || guarded { purchasing.currentTransactions() }.orEmpty().any { it.productId == productId }

    public suspend fun restore(): RestoreOutcome {
        simulating?.restore()?.let { simulated ->
            refresh()
            return simulated
        }
        return confirmed(purchasing.restore())
    }

    private suspend fun confirmed(outcome: RestoreOutcome): RestoreOutcome = when (outcome) {
        is RestoreOutcome.Restored -> {
            val answer = if (outcome.transactions.isEmpty()) refresh(force = true) else recordAsked(outcome.transactions)
            when {
                answer.isPremium -> outcome
                isUnconfirmed(outcome.transactions) -> RestoreOutcome.Failed(PurchaseFailure.Network)
                else -> RestoreOutcome.NothingToRestore
            }
        }
        RestoreOutcome.NothingToRestore -> {
            val owned = guarded { purchasing.currentTransactions() }.orEmpty()
            if (owned.isEmpty()) {
                refresh(force = true)
                outcome
            } else {
                confirmed(RestoreOutcome.Restored(owned))
            }
        }
        is RestoreOutcome.Failed -> outcome
    }

    private fun isUnconfirmed(transactions: List<StoreTransaction>): Boolean {
        val asked = transactions.map { it.key }.toSet()
        return store.record.unsent.any { waiting ->
            (asked.isEmpty() || waiting.key in asked) && (postponed[waiting.key] ?: PostponedTransaction.STORE_UNAVAILABLE) == PostponedTransaction.STORE_UNAVAILABLE
        }
    }

    public fun personChanged() {
        personHasChanged.set(true)
        personChanges.trySend(Unit)
    }

    public suspend fun forget() {
        forgetting.incrementAndGet()
        try {
            returnToInitial()
            turn.withLock {
                forgotAnswers = true
                server.forget()
                save { it.withoutAnswers().copy(unsent = emptyList(), ownership = it.ownership.withoutPurchases()) }
                storeAnswer = null
                schedule(null)
                returnToInitial()
            }
        } finally {
            forgetting.decrementAndGet()
        }
    }

    private fun returnToInitial() {
        val before = state.value
        answered.value = false
        state.value = Entitlement.INITIAL
        report(before, Entitlement.INITIAL)
    }

    private fun followPerson() {
        val told = personHasChanged.getAndSet(false)
        val person = server.person
        val before = store.record.ownership.person
        val isAnotherPerson = before != null && before != person
        val forgetsAnswers = told || isAnotherPerson
        if (isAnotherPerson) showsAnotherPerson = true
        if (forgetsAnswers) {
            forgotAnswers = true
            server.forget()
        }
        save { record ->
            val followed = record.ownership.become(person, record.unsent)
            val (ownership, unsent) = followed.ownership.retrying(version, sendsUnlinked = !server.readsPurchases, followed.unsent)
            val kept = if (forgetsAnswers) record.withoutAnswers() else record
            kept.copy(unsent = unsent, sentKey = kept.sentKey.takeIf { before == person }, ownership = ownership)
        }
    }

    private suspend fun joinMerged() {
        val person = store.record.ownership.person
        val from = store.record.ownership.waiting.keys
        if (person == null || from.isEmpty()) return
        val merged = guarded { server.mergedPeople(from) }.orEmpty()
        if (merged.isEmpty() || server.person != person) return
        save { record ->
            val (ownership, unsent) = record.ownership.joining(merged, record.unsent)
            record.copy(unsent = unsent, ownership = ownership)
        }
    }

    private fun save(change: (EntitlementRecord) -> EntitlementRecord) {
        val before = store.record
        val next = change(before)
        if (next != before) store.record = next
    }

    private suspend fun adoptChange(): Unit = turn.withLock {
        val latest = server.latest
        if (latest != null && latest != store.record.cache) resolve(force = false, Delivery.NONE)
    }

    private fun keepLinked(transactions: List<StoreTransaction>) {
        val ownership = store.record.ownership
        if (ownership.person == null || store.record.sentKey != sentKey(transactions)) return
        val unsent = store.record.unsent.map { it.key }.toSet()
        val missing = transactions.filter { it.purchaseId !in ownership.linked && it.key !in unsent }
        if (missing.isNotEmpty()) save { it.copy(ownership = ownership.accept(missing)) }
    }

    private fun undelivered(): List<StoreTransaction> = store.record.unsent.filter { it.key !in postponed }

    private suspend fun deliver(
        delivery: Delivery, owned: List<StoreTransaction>, remembered: List<StoreTransaction>, needsAnswer: Boolean, readSeesOwned: Boolean,
    ): Boolean {
        val key = sentKey(owned)
        val isNew = delivery == Delivery.EVERYTHING && owned.isNotEmpty() && key != store.record.sentKey
        val waiting = if (delivery == Delivery.EVERYTHING) store.record.unsent else undelivered()
        val asksAgain = needsAnswer && !readSeesOwned && (owned.isNotEmpty() || remembered.isNotEmpty())
        if (delivery == Delivery.EVERYTHING && !isNew) keepLinked(owned)
        if (!isNew && !asksAgain && waiting.isEmpty()) return false
        if (readSeesOwned) {
            return send(if (isNew) waiting + owned else waiting, taken = emptyList(), marking = if (isNew) owned else emptyList(), readSeesOwned = true)
        }
        val sentKeys = store.record.sentKey.orEmpty().split(SEPARATOR).toSet()
        val (sent, fresh) = owned.partition { it.key in sentKeys }
        return send(store.record.unsent + fresh, taken = remembered + sent, marking = owned, readSeesOwned = false)
    }

    private fun marked(record: EntitlementRecord, owned: List<StoreTransaction>): EntitlementRecord {
        val left = record.unsent.map { it.key }.filter { it !in postponed }.toSet()
        val received = owned.filter { !record.ownership.isBlocked(it) }
        return if (received.isEmpty() || received.any { it.key in left }) record else record.copy(sentKey = sentKey(received))
    }

    private suspend fun send(transactions: List<StoreTransaction>, taken: List<StoreTransaction>, marking: List<StoreTransaction>, readSeesOwned: Boolean): Boolean {
        val inOrder = merged(store.record.unsent + transactions)
        val fresh = merged(transactions)
        val freshKeys = fresh.map { it.key }.toSet()
        val known = merged(taken).filter { it.key !in freshKeys }
        val all = fresh + known
        save { it.copy(unsent = inOrder) }
        val ownership = store.record.ownership
        val (asked, refreshing) = all.partition(ownership::isAsked)
        val sending = guarded { server.send(asked, ownership.person, refreshing) } ?: EntitlementSending(null, unsent = all)
        val later = sending.postponed.map { it.transaction }
        val sent = all.map { it.key }.toSet()
        val left = (sending.unsent + later).map { it.key }.toSet()
        postponed = (postponed - sent) + sending.postponed.associate { it.transaction.key to it.reason }
        unchecked = sending.unsent + later
        val refused = left + sending.rejected.map { it.transaction.key }
        val accepted = all.filter { it.key !in refused }
        acceptedNow = accepted
        val alreadyRejected = store.record.ownership.rejected
        val cache = sending.answer?.let { answer ->
            if (readSeesOwned) {
                (server.latest ?: EntitlementCache(answer, now())).copy(seesPurchases = true)
            } else {
                EntitlementCache(lasting(answer, later), now(), seesPurchases = true)
            }
        }
        save { record ->
            val ownership = if (accepted.isEmpty()) record.ownership else record.ownership.accept(accepted)
            val next = record.copy(
                cache = cache ?: record.cache, unsent = inOrder.filter { it.key !in sent || it.key in left }, ownership = ownership.rejecting(sending.rejected, version),
            )
            marked(next, marking)
        }
        sending.rejected.filter { it.transaction.key !in alreadyRejected }.forEach(onRejected)
        return cache != null
    }

    private fun lasting(answer: ServerEntitlement, postponed: List<StoreTransaction>): ServerEntitlement {
        val known = store.record.cache?.entitlement ?: return answer
        if (answer.active || !known.active || known.hasEnded(now()) || postponed.none { it.productId == known.productId }) return answer
        return known
    }

    private fun isBelieved(read: ServerEntitlement, readSeesOwned: Boolean): Boolean {
        if (readSeesOwned) return true
        val known = store.record.cache?.entitlement
        return read.active && !(known?.active == true && !known.hasEnded(now()))
    }

    private fun adoptLatest(readSeesOwned: Boolean) {
        val latest = server.latest ?: return
        val known = store.record.cache
        if (latest.entitlement == known?.entitlement && latest.readAt == known.readAt) return
        if (isBelieved(latest.entitlement, readSeesOwned)) save { it.copy(cache = latest.copy(seesPurchases = server.readsPurchases)) }
    }

    private suspend fun answerEarly(stored: StoreAnswer, override: EntitlementOverride?) {
        val replacesAnswer = showsAnotherPerson
        showsAnotherPerson = false
        if (personHasChanged.get() || server.person != store.record.ownership.person) {
            if (replacesAnswer) returnToInitial()
            return
        }
        if (answered.value && current.isPremium && !replacesAnswer) return
        val at = now()
        val known = store.record.cache?.entitlement
        val believed = if (override == null && known?.state == EntitlementState.REVOKED) StoreAnswer(null) else stored
        val decided = decide(at, override, believed, fetched = null, force = false).answer
        if (override != null) {
            publish(decided)
            return
        }
        val answer = EntitlementRules.granted(decided, store.record.app?.grant.takeIf { app != null }, at)
        val lasts = believed.entitlement != null || (known?.active == true && !known.hasEnded(at))
        if (answer.isPremium && (answer.state == EntitlementState.ACTIVE || ((replacesAnswer || !answered.value) && lasts))) {
            publish(answer)
        } else if (replacesAnswer) {
            returnToInitial()
        }
    }

    private suspend fun decide(
        at: Instant, override: EntitlementOverride?, stored: StoreAnswer, fetched: ServerEntitlement?, force: Boolean,
    ): EntitlementResolution {
        val known = fetched?.let { EntitlementCache(it, at) } ?: store.record.cache
        return EntitlementRules.resolve(
            now = at,
            override = override,
            cache = store.record.cache,
            store = stored.entitlement.takeUnless { stored.endedAfter(known) },
            plan = catalog()::plan,
            force = force,
            grace = grace,
            lastStore = store.record.lastStore?.takeIf { mayHaveRenewed(it, known) },
        ) { fetched }
    }

    private fun mayHaveRenewed(last: StoreEntitlement, known: EntitlementCache?): Boolean {
        val end = last.expiresAt
        if (known == null || end == null) return true
        val answer = known.entitlement
        if (answer.state == EntitlementState.REVOKED || answer.state == EntitlementState.EXPIRED) return false
        if (answer.productId == last.productId && answer.willRenew == false) return false
        return known.readAt.isBefore(end) || store.record.unsent.any { it.productId == last.productId }
    }

    private suspend fun resolve(force: Boolean, delivery: Delivery, arrived: List<StoreTransaction> = emptyList()): Entitlement {
        followPerson()
        val override = overriding?.entitlementOverride()
        val stored = readStore(arrived)
        val storeOnly = stored.entitlement
        storeAnswer = storeOnly
        answerEarly(stored, override)
        if (delivery == Delivery.EVERYTHING) joinMerged()
        val read = guarded { purchasing.currentTransactions() }
        if (read != null) save { it.copy(ownership = it.ownership.withoutEnded(read, catalog(), now()).withoutPassesOfAnotherAccount(read, catalog(), now())) }
        val (consumables, others) = read.orEmpty().partition(catalog()::isConsumable)
        val owned = others.filter { !store.record.ownership.isBlocked(it) }
        var remembered = if (read == null) emptyList() else store.record.ownership.usedUp(read, catalog())
        if (store.record.ownership.person != null && remembered.isNotEmpty()) {
            val claimed = remembered
            save { it.copy(unsent = merged(it.unsent + claimed), ownership = it.ownership.claimed(claimed)) }
            remembered = emptyList()
        }
        keepUndelivered(consumables)
        val ownsNothing = read != null && owned.isEmpty() && remembered.isEmpty()
        val readSeesOwned = ownsNothing || (server.readsPurchases && owned.all { catalog().owns(it.productId) })
        adoptLatest(readSeesOwned)
        val readsServer = delivery != Delivery.NONE
        val isOld = store.record.cache?.let { !EntitlementRules.isFresh(it, now()) } ?: true
        val needsAnswer = readsServer && override == null && (force || isOld)
        val isAnswered = readsServer && deliver(delivery, owned, remembered, needsAnswer, readSeesOwned)
        finishAccepted(consumables)
        val fetched = if (needsAnswer && !isAnswered) guarded { server.read() }?.takeIf { isBelieved(it, readSeesOwned) } else null
        val at = now()
        val resolution = decide(at, override, stored, fetched, force && !isAnswered)
        resolution.writesCache?.let { written -> save { it.copy(cache = (server.latest ?: written).copy(seesPurchases = server.readsPurchases)) } }
        store.record.cache?.takeIf { it.seesPurchases }?.let { known ->
            val uncovered = merged(store.record.unsent + unchecked)
            save { it.copy(ownership = it.ownership.dated(known.entitlement, uncovered, catalog(), at)) }
            guarded { purchasing.serverAnswered(known.entitlement, uncovered) }
        }
        val answer = if (override == null) withApp(resolution.answer, force, readsServer, at) else resolution.answer
        return settle(answer, storeOnly, at)
    }

    private fun keepUndelivered(consumables: List<StoreTransaction>) {
        val ownership = store.record.ownership
        val kept = store.record.unsent.map { it.key }.toSet()
        val undelivered = consumables.filter { it.key !in kept && !ownership.isBlocked(it) && !ownership.hasAccepted(it) && !ownership.waitsForAnotherPerson(it) }
        if (undelivered.isNotEmpty()) save { it.copy(unsent = merged(it.unsent + undelivered)) }
    }

    private suspend fun finishAccepted(consumables: List<StoreTransaction>) {
        val left = store.record.unsent.map { it.key }.toSet()
        val ownership = store.record.ownership
        val known = consumables.filter { it.key !in left && (ownership.hasAccepted(it) || ownership.isRefusedForGood(it)) }
        val finished = merged(known + acceptedNow.filter(catalog()::isConsumable))
        acceptedNow = emptyList()
        for (transaction in finished) guarded { purchasing.finish(transaction) }
    }

    private fun settle(answer: Entitlement, storeOnly: StoreEntitlement?, at: Instant): Entitlement {
        val previous = current
        val isSamePerson = !forgotAnswers
        forgotAnswers = false
        val awaited = if (isSamePerson) EntitlementDeadline.awaitedRenewal(previous, answer, at) else null
        val settled = awaited?.plus(EntitlementDeadline.SETTLE)
        if (settled != null && at.isBefore(settled)) {
            schedule(settled)
            return previous
        }
        publish(answer)
        if (forgetting.get() > 0) return current
        val keepsCheck = isSamePerson && !previous.isPremium && EntitlementDeadline.mayRenew(answer)
        schedule(
            when {
                answer.isPremium -> EntitlementDeadline.next(answer, store.record, storeOnly, grace, at)
                awaited != null -> at.plus(EntitlementRules.FRESH)
                else -> nextCheck?.takeIf { keepsCheck && it.isAfter(at) }
            },
        )
        return answer
    }

    private class StoreAnswer(val entitlement: StoreEntitlement?, private val keptSince: Instant? = null) {
        fun endedAfter(known: EntitlementCache?): Boolean {
            if (keptSince == null || known == null || known.readAt.isBefore(keptSince)) return false
            val answer = known.entitlement
            return answer.productId == entitlement?.productId && (answer.state == EntitlementState.REVOKED || answer.state == EntitlementState.EXPIRED)
        }
    }

    private suspend fun readStore(arrived: List<StoreTransaction>): StoreAnswer {
        val read = try {
            purchasing.storeEntitlement()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return storeUnread(arrived)
        }
        keep(read, now())
        return StoreAnswer(read)
    }

    private fun storeUnread(arrived: List<StoreTransaction>): StoreAnswer {
        val at = now()
        StoreEntitlement.strongest(arrived, catalog(), at)?.let { keep(it, at) }
        val kept = store.record.storeRead
        return StoreAnswer(kept?.entitlement, kept?.readAt)
    }

    private fun keep(current: StoreEntitlement?, at: Instant) {
        val next = when {
            current != null -> current.takeIf { it.expiresAt != null }
            store.record.lastStore?.expiresAt?.isAfter(at) == true -> null
            else -> store.record.lastStore
        }
        save { it.copy(lastStore = next, storeRead = current?.let { found -> StoreRead(found, at) }) }
    }

    private suspend fun withApp(answer: Entitlement, force: Boolean, reads: Boolean, at: Instant): Entitlement {
        if (app == null || (answer.isPremium && answer.state != EntitlementState.GRACE)) return answer
        val fresh = !force && store.record.app?.let { EntitlementRules.isFresh(it.readAt, at) } == true
        if (reads && !fresh) {
            when (val read = guarded { app.appEntitlement() } ?: AppEntitlement.Unavailable) {
                is AppEntitlement.Granted ->
                    save { it.copy(app = AppEntitlementCache(EntitlementGrant(EntitlementGrantKind.APP, read.reason, read.until, null), at)) }
                AppEntitlement.None -> save { it.copy(app = AppEntitlementCache(null, at)) }
                AppEntitlement.Unavailable -> Unit
            }
        }
        return EntitlementRules.granted(answer, store.record.app?.grant, at)
    }

    private fun publish(answer: Entitlement) {
        if (forgetting.get() > 0) return
        val before = state.value
        state.value = answer
        answered.value = true
        report(before, answer)
    }

    private fun report(before: Entitlement, answer: Entitlement) {
        if (before.isPremium != answer.isPremium || before.state != answer.state || before.source != answer.source ||
            before.productId != answer.productId
        ) {
            onChange(EntitlementChange(before, answer))
        }
    }

    private suspend fun <T> guarded(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    public companion object {
        public val READY_TIMEOUT: Duration = 1500.milliseconds

        private const val SEPARATOR = "|"

        public val GRACE: java.time.Duration = java.time.Duration.ofDays(3)

        public fun sentKey(transactions: List<StoreTransaction>): String =
            transactions.map { it.key }.sorted().joinToString(SEPARATOR)

        public fun merged(transactions: List<StoreTransaction>): List<StoreTransaction> {
            val latest = LinkedHashMap<String, StoreTransaction>()
            for (t in transactions) {
                latest.remove(t.key)
                latest[t.key] = t
            }
            return latest.values.toList()
        }
    }
}

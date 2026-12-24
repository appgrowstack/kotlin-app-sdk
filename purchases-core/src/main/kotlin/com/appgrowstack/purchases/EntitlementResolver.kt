package com.appgrowstack.purchases

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

public interface EntitlementServer {
    public suspend fun read(): ServerEntitlement?
    public suspend fun send(transactions: List<StoreTransaction>): ServerEntitlement?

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
    private val onChange: (EntitlementChange) -> Unit = {},
) {
    private val state = MutableStateFlow(Entitlement.INITIAL)
    private val answered = MutableStateFlow(false)
    private val turn = Mutex()

    public val updates: StateFlow<Entitlement> = state.asStateFlow()

    public val current: Entitlement get() = state.value

    public var storeAnswer: StoreEntitlement? = null
        private set

    public val cachedAt: Instant? get() = store.cache?.readAt

    public suspend fun ready(timeout: Duration = READY_TIMEOUT): Entitlement? =
        withTimeoutOrNull(timeout) { answered.first { it } }?.let { current }

    public fun start(scope: CoroutineScope): Job = scope.launch {
        launch {
            purchasing.transactionUpdates().collect { transaction -> record(listOf(transaction)) }
        }
        launch {
            server.changes.collect { adoptChange() }
        }
        sync()
        refresh()
    }

    public suspend fun foreground(): Entitlement {
        sync()
        return refresh()
    }

    public suspend fun refresh(force: Boolean = false): Entitlement = turn.withLock { resolve(force) }

    public suspend fun record(transactions: List<StoreTransaction>): Entitlement = turn.withLock {
        send(transactions)
        resolve(force = false, flush = false)
    }

    public suspend fun purchase(pkg: PurchasePackage, option: PurchaseOption? = null): PurchaseOutcome {
        simulating?.purchase(pkg)?.let { simulated ->
            refresh()
            return simulated
        }
        val outcome = purchasing.purchase(pkg, option)
        when (outcome) {
            is PurchaseOutcome.Purchased -> record(listOf(outcome.transaction))
            PurchaseOutcome.Pending -> refresh(force = true)
            else -> Unit
        }
        return outcome
    }

    public suspend fun restore(): RestoreOutcome {
        simulating?.restore()?.let { simulated ->
            refresh()
            return simulated
        }
        val outcome = purchasing.restore()
        when (outcome) {
            is RestoreOutcome.Restored -> if (outcome.transactions.isEmpty()) refresh(force = true) else record(outcome.transactions)
            RestoreOutcome.NothingToRestore -> refresh(force = true)
            is RestoreOutcome.Failed -> Unit
        }
        return outcome
    }

    public suspend fun forget(): Unit = turn.withLock {
        store.cache = null
        store.unsent = emptyList()
        store.sentKey = null
        server.forget()
    }

    private suspend fun adoptChange(): Unit = turn.withLock {
        val latest = server.latest
        if (latest != null && latest != store.cache) resolve(force = false, flush = false, readsServer = false)
    }

    private suspend fun sync() {
        val transactions = guarded { purchasing.currentTransactions() } ?: return
        val key = sentKey(transactions)
        if (transactions.isEmpty() || key == store.sentKey) {
            if (store.unsent.isNotEmpty()) turn.withLock { send(emptyList()) }
            return
        }
        turn.withLock {
            if (send(transactions)) store.sentKey = key
        }
    }

    private suspend fun send(transactions: List<StoreTransaction>): Boolean {
        val all = merged(store.unsent + transactions)
        if (all.isEmpty()) return true
        val answer = guarded { server.send(all) }
        if (answer == null) {
            store.unsent = all
            return false
        }
        store.unsent = emptyList()
        store.cache = server.latest ?: EntitlementCache(answer, now())
        return true
    }

    private suspend fun resolve(force: Boolean, flush: Boolean = true, readsServer: Boolean = true): Entitlement {
        if (flush && store.unsent.isNotEmpty()) send(emptyList())
        val storeOnly = guarded { purchasing.storeEntitlement() }
        storeAnswer = storeOnly
        server.latest?.let { if (it != store.cache) store.cache = it }
        val products = catalog()
        val resolution = EntitlementRules.resolve(
            now = now(),
            override = overriding?.entitlementOverride(),
            cache = store.cache,
            store = storeOnly,
            plan = products::plan,
            force = force,
        ) { if (readsServer) guarded { server.read() } else null }
        resolution.writesCache?.let { store.cache = server.latest ?: it }
        publish(resolution.answer)
        return resolution.answer
    }

    private fun publish(answer: Entitlement) {
        val before = state.value
        state.value = answer
        answered.value = true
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
        public const val UNSENT_LIMIT: Int = 50
        public val READY_TIMEOUT: Duration = 1500.milliseconds

        public fun sentKey(transactions: List<StoreTransaction>): String =
            transactions.map { "${it.store.wire}:${it.productId}:${it.originalId}" }.sorted().joinToString("|")

        public fun merged(transactions: List<StoreTransaction>): List<StoreTransaction> {
            val latest = LinkedHashMap<String, StoreTransaction>()
            for (t in transactions) {
                val key = "${t.store.wire}:${t.productId}:${t.originalId}"
                latest.remove(key)
                latest[key] = t
            }
            return latest.values.toList().takeLast(UNSENT_LIMIT)
        }
    }
}

package com.appgrowstack.purchases.testing

import com.appgrowstack.purchases.AppEntitlement
import com.appgrowstack.purchases.AppEntitlementReading
import com.appgrowstack.purchases.EntitlementSending
import com.appgrowstack.purchases.EntitlementServer
import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOffering
import com.appgrowstack.purchases.PurchaseOption
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.Purchasing
import com.appgrowstack.purchases.RestoreOutcome
import com.appgrowstack.purchases.ServerEntitlement
import com.appgrowstack.purchases.StoreEntitlement
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.purchases.StoreTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.time.Instant

public class FakePurchasing(
    public var offerings: Map<OfferingID, PurchaseOffering> = emptyMap(),
    public var purchaseOutcome: (PurchasePackage, PurchaseOption?) -> PurchaseOutcome = { pkg, _ -> PurchaseOutcome.Purchased(transaction(pkg.productId)) },
    public var restoreOutcome: RestoreOutcome = RestoreOutcome.NothingToRestore,
    public var transactions: List<StoreTransaction> = emptyList(),
    public var storeEntitlement: StoreEntitlement? = null,
    public var offeringFailure: PurchaseFailure? = null,
    public var readFailure: PurchaseFailure? = null,
) : StorePurchasing {
    private val updates = MutableSharedFlow<StoreTransaction>(extraBufferCapacity = 64)

    public val purchases: MutableList<Pair<PurchasePackage, PurchaseOption?>> = mutableListOf()

    public val finished: MutableList<StoreTransaction> = mutableListOf()

    public var restores: Int = 0
        private set

    override suspend fun offering(id: OfferingID): Result<PurchaseOffering> {
        offeringFailure?.let { return Result.failure(it) }
        return offerings[id]?.let { Result.success(it) } ?: Result.failure(PurchaseFailure.ProductNotFound)
    }

    override suspend fun purchase(pkg: PurchasePackage, option: PurchaseOption?): PurchaseOutcome {
        purchases += pkg to option
        return purchaseOutcome(pkg, option)
    }

    override suspend fun restore(): RestoreOutcome {
        restores += 1
        return restoreOutcome
    }

    override suspend fun currentTransactions(): List<StoreTransaction> {
        readFailure?.let { throw it }
        return transactions
    }

    override fun transactionUpdates(): Flow<StoreTransaction> = updates.asSharedFlow()

    override suspend fun finish(transaction: StoreTransaction) {
        finished += transaction
    }

    override suspend fun storeEntitlement(): StoreEntitlement? {
        readFailure?.let { throw it }
        return storeEntitlement
    }

    public fun emit(transaction: StoreTransaction) {
        updates.tryEmit(transaction)
    }

    public companion object {
        public fun transaction(
            productId: String,
            originalId: String = "token-$productId",
            purchasedAt: Instant = Instant.EPOCH,
            store: PurchaseStore = PurchaseStore.PLAY_STORE,
            basePlan: String? = null,
        ): StoreTransaction = StoreTransaction(store, productId, originalId, purchasedAt, signed = originalId, basePlan = basePlan)
    }
}

public fun Purchasing.Companion.fake(purchasing: FakePurchasing): Purchasing = Purchasing { purchasing }

public class FakeAppEntitlement(public var answer: AppEntitlement = AppEntitlement.None) : AppEntitlementReading {
    public var reads: Int = 0
        private set

    override suspend fun appEntitlement(): AppEntitlement {
        reads += 1
        return answer
    }
}

public class FakeEntitlementServer(
    public var answer: ServerEntitlement = ServerEntitlement.NONE,
    public var reachable: Boolean = true,
    override var person: String? = null,
) : EntitlementServer {
    public var reads: Int = 0
        private set

    public val sent: MutableList<List<StoreTransaction>> = mutableListOf()

    override suspend fun read(): ServerEntitlement? {
        reads += 1
        return answer.takeIf { reachable }
    }

    override suspend fun send(asked: List<StoreTransaction>, person: String?, refreshing: List<StoreTransaction>): EntitlementSending {
        sent += asked + refreshing
        return if (reachable) EntitlementSending(answer) else EntitlementSending(null, unsent = asked + refreshing)
    }
}

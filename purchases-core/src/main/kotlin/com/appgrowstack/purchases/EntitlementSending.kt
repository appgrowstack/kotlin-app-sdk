package com.appgrowstack.purchases

public data class RejectedTransaction(val transaction: StoreTransaction, val reason: String)

public data class PostponedTransaction(val transaction: StoreTransaction, val reason: String) {
    public companion object {
        public const val STORE_UNAVAILABLE: String = "store_unavailable"
    }
}

public data class EntitlementSending(
    val answer: ServerEntitlement?,
    val unsent: List<StoreTransaction> = emptyList(),
    val postponed: List<PostponedTransaction> = emptyList(),
    val rejected: List<RejectedTransaction> = emptyList(),
)

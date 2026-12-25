package com.appgrowstack.purchases.play

import com.appgrowstack.purchases.PurchaseAndroidProduct
import com.appgrowstack.purchases.PurchaseOutcome

internal interface PlayClient {
    fun listen(delivered: (code: Int, purchases: List<PlayPurchase>) -> Unit)
    suspend fun connect(): Int?
    suspend fun products(wanted: List<PurchaseAndroidProduct>): Pair<Int, List<PlayProduct>>
    suspend fun purchases(): Pair<Int, List<PlayPurchase>>
    suspend fun subscriptionsWithSuspended(): Pair<Int, List<PlayPurchase>>
    suspend fun launch(order: PlayOrder): PurchaseOutcome?
    suspend fun consume(token: String): Int
    fun acknowledge(token: String, done: () -> Unit)
    fun onAppOpened(opened: () -> Unit)
    suspend fun showMessages(): String?
    fun boughtPlan(token: String): String?
    fun keepBoughtPlan(token: String, basePlan: String)
}

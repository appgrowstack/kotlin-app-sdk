package com.appgrowstack.purchases

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.Instant

public data class PurchaseAndroidProduct(val product: String, val basePlan: String? = null)

public data class PurchaseCatalogPackage(
    val id: String,
    val plan: PurchasePlan,
    val ios: String? = null,
    val android: PurchaseAndroidProduct? = null,
    val passLength: PurchasePeriod? = null,
) {
    internal fun sells(productId: String): Boolean = ios == productId || android?.product == productId
}

public sealed interface PurchaseEnd {
    public data object Never : PurchaseEnd
    public data class At(val at: Instant) : PurchaseEnd
    public data object Unknown : PurchaseEnd
}

public data class PurchaseCatalog(
    val offerings: Map<OfferingID, List<PurchaseCatalogPackage>> = emptyMap(),
    val entitlement: String? = null,
) {
    public fun packages(id: OfferingID): List<PurchaseCatalogPackage>? = offerings[id]

    public val allPackages: List<PurchaseCatalogPackage> get() = offerings.values.flatten()

    public val androidProducts: Set<String> get() = allPackages.mapNotNull { it.android?.product }.toSet()

    public val iosProducts: Set<String> get() = allPackages.mapNotNull { it.ios }.toSet()

    public fun plan(productId: String, basePlan: String? = null): PurchasePlan? {
        val packages = allPackages.filter { it.sells(productId) }
        if (basePlan != null) {
            packages.firstOrNull { it.android?.product == productId && it.android.basePlan == basePlan }?.let { return it.plan }
        }
        return packages.map { it.plan }.distinct().singleOrNull()
    }

    public fun passLength(productId: String): PurchasePeriod? =
        allPackages.firstOrNull { it.plan == PurchasePlan.PASS && it.passLength != null && it.sells(productId) }?.passLength

    public fun end(productId: String, basePlan: String? = null, purchasedAt: Instant?, expiresAt: Instant?): PurchaseEnd {
        if (expiresAt != null) return PurchaseEnd.At(expiresAt)
        if (plan(productId, basePlan)?.needsKnownEnd != true) return PurchaseEnd.Never
        val length = passLength(productId)
        return if (length == null || purchasedAt == null) PurchaseEnd.Unknown else PurchaseEnd.At(length.end(purchasedAt))
    }

    public fun dated(transactions: List<StoreTransaction>): List<StoreTransaction> {
        val (passes, others) = transactions.distinctBy { it.key }.filterNot(::isConsumable)
            .partition { it.expiresAt == null && plan(it.productId, it.basePlan) == PurchasePlan.PASS }
        val ends = PurchasedPass.ends(passes.map { PurchasedPass(it.originalId, passLength(it.productId), it.purchasedAt) })
        return others + passes.zip(ends).mapNotNull { (pass, end) -> end?.let { pass.copy(expiresAt = it) } }
    }

    internal fun isConsumable(transaction: StoreTransaction): Boolean = plan(transaction.productId, transaction.basePlan) == PurchasePlan.CONSUMABLE

    public fun passProblem(readsPassLengths: Boolean): String? {
        val passes = allPackages.filter { it.plan == PurchasePlan.PASS }.mapNotNull { it.android?.product }.distinct()
        val endless = if (readsPassLengths) passes.filter { passLength(it) == null } else passes
        if (endless.isEmpty()) return null
        val remedy = if (readsPassLengths) {
            "Write pass_length on them in the paywall of the manifest."
        } else {
            "RevenueCatPurchasing does not read the length of a pass. Use Purchasing.playBilling and write pass_length in the paywall of the manifest."
        }
        return "These passes never become Premium, because the SDK does not know when they end: ${endless.joinToString()}. $remedy"
    }

    public fun owns(productId: String): Boolean = productId in androidProducts || productId in iosProducts

    public companion object {
        public val EMPTY: PurchaseCatalog = PurchaseCatalog()

        public fun parse(json: String): PurchaseCatalog? =
            runCatching { Json.parseToJsonElement(json) }.getOrNull()?.let(::of)

        public fun of(paywall: JsonElement): PurchaseCatalog? {
            val root = paywall as? JsonObject ?: return null
            val offerings = root["offerings"] as? JsonObject ?: return null
            val parsed = linkedMapOf<OfferingID, List<PurchaseCatalogPackage>>()
            for ((name, offering) in offerings) {
                if (!OfferingID.NAME.matches(name)) continue
                val packages = ((offering as? JsonObject)?.get("packages") as? JsonArray) ?: continue
                parsed[OfferingID(name)] = packages.mapNotNull(::pkg)
            }
            return PurchaseCatalog(parsed, root["entitlement"].text())
        }

        private fun pkg(element: JsonElement): PurchaseCatalogPackage? {
            val o = element as? JsonObject ?: return null
            val id = o["id"].text() ?: return null
            val plan = o["plan"].text()?.let(PurchasePlan::of) ?: return null
            val android = (o["android"] as? JsonObject)?.let { a ->
                a["product"].text()?.let { PurchaseAndroidProduct(it, a["base_plan"].text()) }
            }
            return PurchaseCatalogPackage(id, plan, o["ios"].text(), android, if (plan == PurchasePlan.PASS) length(o["pass_length"]) else null)
        }

        private fun length(element: JsonElement?): PurchasePeriod? {
            val o = element as? JsonObject ?: return null
            val unit = o["unit"].text()?.let(PurchasePeriodUnit::of) ?: return null
            val count = (o["count"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 } ?: return null
            return PurchasePeriod(unit, count)
        }

        private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }
    }
}

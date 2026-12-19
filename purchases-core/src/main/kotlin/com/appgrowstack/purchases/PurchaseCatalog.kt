package com.appgrowstack.purchases

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

public data class PurchaseAndroidProduct(val product: String, val basePlan: String? = null)

public data class PurchaseCatalogPackage(
    val id: String,
    val plan: PurchasePlan,
    val ios: String? = null,
    val android: PurchaseAndroidProduct? = null,
)

public data class PurchaseCatalog(
    val offerings: Map<OfferingID, List<PurchaseCatalogPackage>> = emptyMap(),
    val entitlement: String? = null,
) {
    public fun packages(id: OfferingID): List<PurchaseCatalogPackage>? = offerings[id]

    public val allPackages: List<PurchaseCatalogPackage> get() = offerings.values.flatten()

    public val androidProducts: Set<String> get() = allPackages.mapNotNull { it.android?.product }.toSet()

    public val iosProducts: Set<String> get() = allPackages.mapNotNull { it.ios }.toSet()

    public fun plan(productId: String, basePlan: String? = null): PurchasePlan? {
        val packages = allPackages
        if (basePlan != null) {
            packages.firstOrNull { it.android?.product == productId && it.android.basePlan == basePlan }?.let { return it.plan }
        }
        return packages.firstOrNull { it.ios == productId || it.android?.product == productId }?.plan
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
            return PurchaseCatalogPackage(id, plan, o["ios"].text(), android)
        }

        private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }
    }
}

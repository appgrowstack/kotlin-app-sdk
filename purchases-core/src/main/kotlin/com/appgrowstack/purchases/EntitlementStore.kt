package com.appgrowstack.purchases

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant

public data class StoreRead(val entitlement: StoreEntitlement, val readAt: Instant)

public data class EntitlementRecord(
    val cache: EntitlementCache? = null,
    val unsent: List<StoreTransaction> = emptyList(),
    val sentKey: String? = null,
    val lastStore: StoreEntitlement? = null,
    val app: AppEntitlementCache? = null,
    val ownership: PurchaseOwnership = PurchaseOwnership(),
    val storeRead: StoreRead? = null,
) {
    internal fun withoutAnswers(): EntitlementRecord = copy(cache = null, sentKey = null, lastStore = null, app = null, storeRead = null)
}

public interface EntitlementStore {
    public var record: EntitlementRecord
}

public class MemoryEntitlementStore(override var record: EntitlementRecord = EntitlementRecord()) : EntitlementStore

public class FileEntitlementStore(directory: File) : EntitlementStore {
    private val file = File(directory, "purchases-entitlement.json")
    private val lock = Any()
    private val temp = File(directory, file.name + ".tmp")
    private var loaded: EntitlementRecord? = null

    override var record: EntitlementRecord
        get() = synchronized(lock) { loaded ?: read().also { loaded = it } }
        set(value) = synchronized(lock) {
            loaded = value
            write(value)
        }

    private fun write(record: EntitlementRecord) {
        runCatching {
            file.parentFile?.mkdirs()
            temp.writeText(encode(record).toString())
            if (!temp.renameTo(file)) {
                file.delete()
                temp.renameTo(file)
            }
        }
    }

    private fun read(): EntitlementRecord {
        val root = runCatching { Json.parseToJsonElement((if (file.exists()) file else temp).readText()) as? JsonObject }.getOrNull() ?: return EntitlementRecord()
        val cache = (root["cache"] as? JsonObject)?.let { c ->
            val entitlement = c["entitlement"]?.let(ServerEntitlement::of) ?: return@let null
            val readAt = (c["read_at"] as? JsonPrimitive)?.longOrNull?.let(Instant::ofEpochMilli) ?: return@let null
            EntitlementCache(entitlement, readAt, (c["sees_purchases"] as? JsonPrimitive)?.booleanOrNull == true)
        }
        val key = (root["sent_key"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return EntitlementRecord(
            cache, transactions(root["unsent"]), key, (root["last_store"] as? JsonObject)?.let(::storeEntitlement), (root["app"] as? JsonObject)?.let(::app),
            (root["ownership"] as? JsonObject)?.let(::ownership) ?: PurchaseOwnership(), (root["store_read"] as? JsonObject)?.let(::storeRead),
        )
    }

    private fun transactions(json: JsonElement?): List<StoreTransaction> = (json as? JsonArray)?.mapNotNull(::transaction).orEmpty()

    private fun ownership(json: JsonObject): PurchaseOwnership = PurchaseOwnership(
        person = json.text("person"),
        unlinked = transactions(json["unlinked"]),
        linked = strings(json["linked"]),
        waiting = (json["waiting"] as? JsonObject)?.mapValues { transactions(it.value) }.orEmpty(),
        rejected = (json["rejected"] as? JsonArray)?.mapNotNull(::rejection).orEmpty().associateBy { it.transaction.key },
        held = strings(json["held"]).toSet(),
        asked = strings(json["asked"]).toSet(),
        askedWaiting = (json["asked_waiting"] as? JsonObject)?.mapValues { strings(it.value).toSet() }.orEmpty(),
    )

    private fun strings(json: JsonElement?): List<String> = (json as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()

    private fun encode(record: EntitlementRecord): JsonObject = buildJsonObject {
        put(
            "cache",
            record.cache?.let {
                buildJsonObject {
                    put("entitlement", it.entitlement.toJson())
                    put("read_at", it.readAt.toEpochMilli())
                    put("sees_purchases", it.seesPurchases)
                }
            } ?: JsonNull,
        )
        put("unsent", JsonArray(record.unsent.map(::encode)))
        put("sent_key", record.sentKey)
        put("last_store", record.lastStore?.let(::encode) ?: JsonNull)
        put("store_read", record.storeRead?.let(::encode) ?: JsonNull)
        put("app", record.app?.let(::encode) ?: JsonNull)
        put("ownership", encode(record.ownership))
    }

    private fun encode(ownership: PurchaseOwnership): JsonObject = buildJsonObject {
        put("person", ownership.person)
        put("unlinked", JsonArray(ownership.unlinked.map(::encode)))
        put("linked", JsonArray(ownership.linked.map(::JsonPrimitive)))
        put("waiting", JsonObject(ownership.waiting.mapValues { (_, transactions) -> JsonArray(transactions.map(::encode)) }))
        put("rejected", JsonArray(ownership.rejected.values.map(::encode)))
        put("held", JsonArray(ownership.held.map(::JsonPrimitive)))
        put("asked", JsonArray(ownership.asked.map(::JsonPrimitive)))
        put("asked_waiting", JsonObject(ownership.askedWaiting.mapValues { (_, keys) -> JsonArray(keys.map(::JsonPrimitive)) }))
    }

    private fun encode(rejection: PurchaseRejection): JsonObject = buildJsonObject {
        put("transaction", encode(rejection.transaction))
        put("reason", rejection.reason)
        put("person", rejection.person)
        put("version", rejection.version)
    }

    private fun rejection(element: JsonElement): PurchaseRejection? {
        val json = element as? JsonObject ?: return null
        val transaction = json["transaction"]?.let(::transaction) ?: return null
        return PurchaseRejection(transaction, json.text("reason") ?: return null, json.text("person"), json.text("version"))
    }

    private fun encode(entitlement: StoreEntitlement): JsonObject = buildJsonObject {
        put("product_id", entitlement.productId)
        put("expires_at", entitlement.expiresAt?.toEpochMilli())
        put("base_plan", entitlement.basePlan)
    }

    private fun encode(read: StoreRead): JsonObject = buildJsonObject {
        put("entitlement", encode(read.entitlement))
        put("read_at", read.readAt.toEpochMilli())
    }

    private fun storeRead(json: JsonObject): StoreRead? =
        (json["entitlement"] as? JsonObject)?.let(::storeEntitlement)?.let { StoreRead(it, json.time("read_at") ?: return null) }

    private fun encode(app: AppEntitlementCache): JsonObject = buildJsonObject {
        put("grant", app.grant?.toJson() ?: JsonNull)
        put("read_at", app.readAt.toEpochMilli())
    }

    private fun storeEntitlement(json: JsonObject): StoreEntitlement? =
        json.text("product_id")?.let { StoreEntitlement(it, json.time("expires_at"), json.text("base_plan")) }

    private fun app(json: JsonObject): AppEntitlementCache? =
        json.time("read_at")?.let { AppEntitlementCache((json["grant"] as? JsonObject)?.let(EntitlementGrant::of), it) }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.time(key: String): Instant? =
        (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.let(Instant::ofEpochMilli)

    private fun encode(t: StoreTransaction): JsonObject = buildJsonObject {
        put("store", t.store.wire)
        put("product_id", t.productId)
        put("original_id", t.originalId)
        put("purchased_at", t.purchasedAt.toEpochMilli())
        put("expires_at", t.expiresAt?.toEpochMilli())
        put("environment", t.environment)
        put("signed", t.signed)
        put("base_plan", t.basePlan)
    }

    private fun transaction(element: JsonElement): StoreTransaction? {
        val o = element as? JsonObject ?: return null
        return StoreTransaction(
            store = o.text("store")?.let(PurchaseStore::of) ?: return null,
            productId = o.text("product_id") ?: return null,
            originalId = o.text("original_id") ?: return null,
            purchasedAt = o.time("purchased_at") ?: return null,
            expiresAt = o.time("expires_at"),
            environment = o.text("environment"),
            signed = o.text("signed") ?: return null,
            basePlan = o.text("base_plan"),
        )
    }
}

package com.appgrowstack.purchases

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant

public interface EntitlementStore {
    public var cache: EntitlementCache?
    public var unsent: List<StoreTransaction>
    public var sentKey: String?
}

public class MemoryEntitlementStore(
    override var cache: EntitlementCache? = null,
    override var unsent: List<StoreTransaction> = emptyList(),
    override var sentKey: String? = null,
) : EntitlementStore

public class FileEntitlementStore(directory: File) : EntitlementStore {
    private val file = File(directory, "purchases-entitlement.json")
    private val lock = Any()
    private var loaded: Snapshot? = null

    private data class Snapshot(val cache: EntitlementCache?, val unsent: List<StoreTransaction>, val sentKey: String?)

    override var cache: EntitlementCache?
        get() = snapshot().cache
        set(value) = update { it.copy(cache = value) }

    override var unsent: List<StoreTransaction>
        get() = snapshot().unsent
        set(value) = update { it.copy(unsent = value.takeLast(EntitlementResolver.UNSENT_LIMIT)) }

    override var sentKey: String?
        get() = snapshot().sentKey
        set(value) = update { it.copy(sentKey = value) }

    private fun snapshot(): Snapshot = synchronized(lock) { loaded ?: read().also { loaded = it } }

    private fun update(change: (Snapshot) -> Snapshot): Unit = synchronized(lock) {
        val next = change(snapshot())
        loaded = next
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(encode(next).toString())
            if (!temp.renameTo(file)) {
                file.delete()
                temp.renameTo(file)
            }
        }
    }

    private fun read(): Snapshot {
        val root = runCatching { Json.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull() ?: return Snapshot(null, emptyList(), null)
        val cache = (root["cache"] as? JsonObject)?.let { c ->
            val entitlement = c["entitlement"]?.let(ServerEntitlement::of) ?: return@let null
            val readAt = (c["read_at"] as? JsonPrimitive)?.longOrNull?.let(Instant::ofEpochMilli) ?: return@let null
            EntitlementCache(entitlement, readAt)
        }
        val unsent = (root["unsent"] as? JsonArray)?.mapNotNull(::transaction) ?: emptyList()
        val key = (root["sent_key"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return Snapshot(cache, unsent, key)
    }

    private fun encode(snapshot: Snapshot): JsonObject = buildJsonObject {
        put(
            "cache",
            snapshot.cache?.let {
                buildJsonObject {
                    put("entitlement", it.entitlement.toJson())
                    put("read_at", it.readAt.toEpochMilli())
                }
            } ?: JsonNull,
        )
        put("unsent", JsonArray(snapshot.unsent.map(::encode)))
        put("sent_key", snapshot.sentKey)
    }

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
        fun text(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun time(key: String) = (o[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.let(Instant::ofEpochMilli)
        return StoreTransaction(
            store = text("store")?.let(PurchaseStore::of) ?: return null,
            productId = text("product_id") ?: return null,
            originalId = text("original_id") ?: return null,
            purchasedAt = time("purchased_at") ?: return null,
            expiresAt = time("expires_at"),
            environment = text("environment"),
            signed = text("signed") ?: return null,
            basePlan = text("base_plan"),
        )
    }
}

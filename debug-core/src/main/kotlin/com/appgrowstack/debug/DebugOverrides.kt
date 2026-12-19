package com.appgrowstack.debug

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

public enum class DebugEntitlementKind(public val wire: String) {
    PREMIUM("premium"), FREE("free"), EXPIRED("expired");

    public companion object {
        public fun of(wire: String): DebugEntitlementKind? = entries.firstOrNull { it.wire == wire }
    }
}

public data class DebugEntitlementOverride(val kind: DebugEntitlementKind, val productId: String? = null)

public sealed interface DebugSource {
    public val wire: String

    public data object Staging : DebugSource {
        override val wire: String = "staging"
    }

    public data class Local(val url: String) : DebugSource {
        override val wire: String = "local"
    }
}

public enum class DebugOverrideKind(public val wire: String) {
    ENTITLEMENT("entitlement"), PURCHASE("purchase"), CLOCK("clock"), EXPERIMENT("experiment"), SOURCE("source"),
}

public data class DebugOverrides(
    val entitlement: DebugEntitlementOverride? = null,
    val purchaseSimulation: Boolean = false,
    val clockOffsetS: Long = 0,
    val experiments: Map<String, String> = emptyMap(),
    val source: DebugSource? = null,
    val isolated: Boolean = false,
    val bannerHidden: Boolean = false,
) {
    val kinds: List<DebugOverrideKind>
        get() = buildList {
            if (entitlement != null) add(DebugOverrideKind.ENTITLEMENT)
            if (purchaseSimulation) add(DebugOverrideKind.PURCHASE)
            if (clockOffsetS != 0L) add(DebugOverrideKind.CLOCK)
            if (experiments.isNotEmpty()) add(DebugOverrideKind.EXPERIMENT)
            if (source != null) add(DebugOverrideKind.SOURCE)
        }

    val isActive: Boolean get() = kinds.isNotEmpty()

    public fun encode(): String = buildJsonObject {
        put("entitlement", entitlement?.let { buildJsonObject { put("kind", it.kind.wire); put("product_id", it.productId) } } ?: JsonNull)
        put("purchase_simulation", purchaseSimulation)
        put("clock_offset_s", clockOffsetS)
        put("experiments", JsonObject(experiments.toSortedMap().mapValues { JsonPrimitive(it.value) }))
        put("source", source?.let { buildJsonObject { put("kind", it.wire); if (it is DebugSource.Local) put("url", it.url) } } ?: JsonNull)
        put("isolated", isolated)
        put("banner_hidden", bannerHidden)
    }.toString()

    public companion object {
        public val NONE: DebugOverrides = DebugOverrides()

        public fun decode(text: String?): DebugOverrides {
            val o = text?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return NONE
            val entitlement = (o["entitlement"] as? JsonObject)?.let { e ->
                e["kind"].text()?.let(DebugEntitlementKind::of)?.let { DebugEntitlementOverride(it, e["product_id"].text()) }
            }
            val source = (o["source"] as? JsonObject)?.let { s ->
                when (s["kind"].text()) {
                    "staging" -> DebugSource.Staging
                    "local" -> s["url"].text()?.let(DebugSource::Local)
                    else -> null
                }
            }
            return DebugOverrides(
                entitlement = entitlement,
                purchaseSimulation = o["purchase_simulation"].flag(),
                clockOffsetS = (o["clock_offset_s"] as? JsonPrimitive)?.longOrNull ?: 0,
                experiments = (o["experiments"] as? JsonObject)?.mapNotNull { (k, v) -> v.text()?.let { k to it } }?.toMap() ?: emptyMap(),
                source = source,
                isolated = o["isolated"].flag(),
                bannerHidden = o["banner_hidden"].flag(),
            )
        }

        private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonElement?.flag(): Boolean = (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: false
    }
}

public interface DebugStorage {
    public fun read(): String?
    public fun write(text: String?)
}

public class MemoryDebugStorage(private var text: String? = null) : DebugStorage {
    override fun read(): String? = synchronized(this) { text }
    override fun write(text: String?): Unit = synchronized(this) { this.text = text }
}

public class FileDebugStorage(directory: File) : DebugStorage {
    public val file: File = File(directory, "debug/overrides.json")

    override fun read(): String? = synchronized(this) { runCatching { file.takeIf { it.exists() }?.readText() }.getOrNull() }

    override fun write(text: String?): Unit = synchronized(this) {
        if (text == null) {
            file.delete()
            return
        }
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeText(text)
        try {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

package com.appgrowstack.links

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
public enum class LinkOpenKind {
    @SerialName("app") APP,
    @SerialName("deferred") DEFERRED,
    ;

    public val wire: String get() = name.lowercase()
}

@Serializable
public data class PendingLink(
    val destination: AppRouteDestination,
    val kind: LinkOpenKind,
    val code: String? = null,
)

@Serializable
public data class AppLinksState(
    val pending: PendingLink? = null,
    val deferredTaken: Boolean = false,
    val lastLinkRoute: String? = null,
    val lastLinkChannel: String? = null,
    val lastLinkOpenedAt: Long? = null,
)

public interface AppLinksStorage {
    public fun load(): AppLinksState

    public fun save(state: AppLinksState)
}

public class InMemoryAppLinksStorage(private var state: AppLinksState = AppLinksState()) : AppLinksStorage {
    override fun load(): AppLinksState = synchronized(this) { state }

    override fun save(state: AppLinksState): Unit = synchronized(this) { this.state = state }
}

public class FileAppLinksStorage(directory: File) : AppLinksStorage {
    private val file = File(File(directory, "app_links"), "routes.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    override fun load(): AppLinksState = synchronized(lock) {
        file.takeIf { it.exists() }
            ?.let { runCatching { json.decodeFromString(AppLinksState.serializer(), it.readText()) }.getOrNull() }
            ?: AppLinksState()
    }

    override fun save(state: AppLinksState): Unit = synchronized(lock) {
        file.parentFile.mkdirs()
        val temp = File(file.parentFile, "routes.json.tmp")
        temp.writeText(json.encodeToString(AppLinksState.serializer(), state))
        if (!temp.renameTo(file)) file.writeText(temp.readText())
    }
}

public sealed interface LinkEventValue {
    public data class Text(val value: String) : LinkEventValue

    public data class Flag(val value: Boolean) : LinkEventValue
}

public data class LinkEvent(
    val name: String,
    val parameters: Map<String, LinkEventValue> = emptyMap(),
)

public sealed interface LinkFactValue {
    public data class Text(val value: String) : LinkFactValue

    public data class Count(val value: Int) : LinkFactValue
}

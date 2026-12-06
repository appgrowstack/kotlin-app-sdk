package com.appgrowstack.notifications

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

public interface RegistrationStore {
    public var token: String?
    public var account: String?
    public var registered: RegisteredDevice?
    public var tokenToUnregister: String?
}

public class InMemoryRegistrationStore(
    override var token: String? = null,
    override var account: String? = null,
    override var registered: RegisteredDevice? = null,
    override var tokenToUnregister: String? = null,
) : RegistrationStore

public class FileRegistrationStore(directory: File) : RegistrationStore {
    public val file: File = File(directory, "notifications/registration.json")
    private val lock = Any()
    private var values: Map<String, JsonElement> = NotificationFiles.readObject(file)

    override var token: String?
        get() = text("token")
        set(value) = put("token", value?.let(::JsonPrimitive))

    override var account: String?
        get() = text("account")
        set(value) = put("account", value?.let(::JsonPrimitive))

    override var registered: RegisteredDevice?
        get() = synchronized(lock) { values["registered"] as? JsonObject }?.let(NotificationCodec::registered)
        set(value) = put("registered", value?.let(NotificationCodec::json))

    override var tokenToUnregister: String?
        get() = text("token_to_unregister")
        set(value) = put("token_to_unregister", value?.let(::JsonPrimitive))

    private fun text(key: String): String? = synchronized(lock) { (values[key] as? JsonPrimitive)?.contentOrNull }

    private fun put(key: String, value: JsonElement?) {
        synchronized(lock) {
            val next = if (value == null) values - key else values + (key to value)
            if (next == values) return
            values = next
            runCatching { NotificationFiles.write(file, JsonObject(next.toSortedMap()).toString()) }
        }
    }
}

public interface PendingOpenStore {
    public fun load(): List<String>
    public fun save(sendIds: List<String>)
}

public class InMemoryPendingOpenStore(sendIds: List<String> = emptyList()) : PendingOpenStore {
    @Volatile private var sendIds: List<String> = sendIds
    override fun load(): List<String> = sendIds
    override fun save(sendIds: List<String>) {
        this.sendIds = sendIds
    }
}

public class FilePendingOpenStore(directory: File) : PendingOpenStore {
    public val file: File = File(directory, "notifications/pending-opens.json")

    override fun load(): List<String> = runCatching {
        if (!file.exists()) return emptyList()
        Json.parseToJsonElement(file.readText()).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }
    }.getOrDefault(emptyList())

    override fun save(sendIds: List<String>) {
        runCatching {
            if (sendIds.isEmpty()) file.delete() else NotificationFiles.write(file, JsonArray(sendIds.map(::JsonPrimitive)).toString())
        }
    }
}

public object NotificationCodec {
    public const val PLATFORM: String = "android"

    public fun json(registration: DeviceRegistration): JsonObject = JsonObject(mapOf(
        "token" to (registration.token?.let(::JsonPrimitive) ?: JsonNull),
        "platform" to JsonPrimitive(PLATFORM),
        "tz" to JsonPrimitive(registration.timeZone),
        "locale" to JsonPrimitive(registration.locale),
        "appVersion" to JsonPrimitive(registration.appVersion),
        "authorization" to JsonPrimitive(registration.authorization.wire),
    ))

    public fun registration(json: JsonObject): DeviceRegistration? = runCatching {
        DeviceRegistration(
            token = json["token"]?.jsonPrimitive?.contentOrNull,
            timeZone = json.getValue("tz").jsonPrimitive.content,
            locale = json.getValue("locale").jsonPrimitive.content,
            appVersion = json.getValue("appVersion").jsonPrimitive.content,
            authorization = NotificationAuthorization.of(json.getValue("authorization").jsonPrimitive.content) ?: return null,
        )
    }.getOrNull()

    internal fun json(device: RegisteredDevice): JsonObject =
        JsonObject(mapOf("account" to JsonPrimitive(device.account), "registration" to json(device.registration)))

    internal fun registered(json: JsonObject): RegisteredDevice? = runCatching {
        RegisteredDevice(json.getValue("account").jsonPrimitive.content, registration(json.getValue("registration").jsonObject) ?: return null)
    }.getOrNull()

    public fun json(notification: LocalNotification): JsonObject = JsonObject(buildMap {
        put("id", JsonPrimitive(notification.id))
        put("fire_at_ms", JsonPrimitive(notification.fireAtMs))
        put("title", JsonPrimitive(notification.title))
        put("body", JsonPrimitive(notification.body))
        notification.route?.let { put("route", JsonPrimitive(it)) }
        put("data", JsonObject(notification.data.mapValues { JsonPrimitive(it.value) }))
    })

    public fun localNotification(json: JsonObject): LocalNotification? = runCatching {
        LocalNotification(
            id = json.getValue("id").jsonPrimitive.content,
            fireAtMs = json.getValue("fire_at_ms").jsonPrimitive.long,
            title = json.getValue("title").jsonPrimitive.content,
            body = json.getValue("body").jsonPrimitive.content,
            route = json["route"]?.jsonPrimitive?.contentOrNull,
            data = json["data"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content }.orEmpty(),
        )
    }.getOrNull()

    public fun encode(all: List<LocalNotification>): String = JsonArray(all.map(::json)).toString()

    public fun decode(text: String?): List<LocalNotification> = runCatching {
        Json.parseToJsonElement(text ?: return emptyList()).jsonArray.mapNotNull { localNotification(it.jsonObject) }
    }.getOrDefault(emptyList())
}

public object NotificationFiles {
    public fun readObject(file: File): Map<String, JsonElement> = runCatching {
        if (file.exists()) Json.parseToJsonElement(file.readText()).jsonObject.toMap() else emptyMap()
    }.getOrDefault(emptyMap())

    public fun write(file: File, text: String) {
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

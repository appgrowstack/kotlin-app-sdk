package com.appgrowstack.notifications

import java.util.Locale
import java.util.TimeZone

public object NotificationsSdk {
    public const val NAME: String = "kotlin-app-notifications"
    public const val VERSION: String = "0.15.0"
}

public enum class NotificationAuthorization(public val wire: String) {
    NOT_DETERMINED("not_determined"), DENIED("denied"), AUTHORIZED("authorized");

    public val allowsDelivery: Boolean get() = this == AUTHORIZED

    public companion object {
        public fun of(wire: String): NotificationAuthorization? = entries.firstOrNull { it.wire == wire }
    }
}

public interface NotificationPermission {
    public suspend fun authorization(): NotificationAuthorization
    public suspend fun request(): NotificationAuthorization
}

public data class DeviceContext(val timeZone: String, val locale: String, val appVersion: String) {
    public companion object {
        public fun current(appVersion: String): DeviceContext =
            DeviceContext(TimeZone.getDefault().id, Locale.getDefault().toLanguageTag(), appVersion)
    }
}

public data class DeviceRegistration(
    val token: String?,
    val timeZone: String,
    val locale: String,
    val appVersion: String,
    val authorization: NotificationAuthorization,
)

public data class RegisteredDevice(val account: String, val registration: DeviceRegistration)

public sealed class RegistrationFailure(cause: Throwable) : Exception(cause) {
    public class Token(cause: Throwable) : RegistrationFailure(cause)
    public class Send(cause: Throwable) : RegistrationFailure(cause)
    public class Unregister(cause: Throwable) : RegistrationFailure(cause)
}

public data class PayloadKeys(val sendId: String = "send_id", val route: String = "route") {
    public companion object {
        public val STANDARD: PayloadKeys = PayloadKeys()
    }
}

public data class NotificationOpen(val sendId: String?, val route: String?) {
    public companion object {
        public fun of(data: Map<String, String?>, keys: PayloadKeys = PayloadKeys.STANDARD): NotificationOpen =
            NotificationOpen(data[keys.sendId]?.takeIf { it.isNotEmpty() }, data[keys.route]?.takeIf { it.isNotEmpty() })
    }
}

public data class LocalNotification(
    val id: String,
    val fireAtMs: Long,
    val title: String,
    val body: String,
    val route: String? = null,
    val data: Map<String, String> = emptyMap(),
)

public interface LocalNotificationScheduler {
    public suspend fun replace(all: List<LocalNotification>)
}

public class RecordingLocalNotificationScheduler : LocalNotificationScheduler {
    @Volatile public var scheduled: List<LocalNotification> = emptyList()
        private set

    override suspend fun replace(all: List<LocalNotification>) {
        scheduled = all
    }
}

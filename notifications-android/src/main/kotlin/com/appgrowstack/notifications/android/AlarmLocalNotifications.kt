package com.appgrowstack.notifications.android

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.appgrowstack.notifications.LocalNotification
import com.appgrowstack.notifications.LocalNotificationScheduler
import com.appgrowstack.notifications.NotificationCodec
import com.appgrowstack.notifications.NotificationFiles
import com.appgrowstack.notifications.NotificationOpen
import com.appgrowstack.notifications.PayloadKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

public data class LocalNotificationChannel(val id: String, val name: String, val importance: Int = NotificationManager.IMPORTANCE_DEFAULT)

public class AlarmLocalNotifications private constructor(
    context: Context,
    private val channel: LocalNotificationChannel,
    private val smallIcon: Int,
    private val open: (LocalNotification) -> Intent,
    private val windowMs: Long,
    private val keys: PayloadKeys,
) : LocalNotificationScheduler {
    private val app = context.applicationContext
    private val file = File(app.filesDir, "notifications/local.json")
    private val writing = Mutex()

    override suspend fun replace(all: List<LocalNotification>): Unit = writing.withLock {
        withContext(Dispatchers.IO) {
            cancel(saved())
            NotificationFiles.write(file, NotificationCodec.encode(all))
            arm(all)
        }
    }

    public fun saved(): List<LocalNotification> = NotificationCodec.decode(runCatching { file.takeIf { it.exists() }?.readText() }.getOrNull())

    internal fun rearm() = arm(saved())

    internal fun post(id: String) {
        val notification = saved().firstOrNull { it.id == id } ?: return
        val manager = NotificationManagerCompat.from(app)
        if (!manager.areNotificationsEnabled()) return
        app.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(channel.id, channel.name, channel.importance))
        val intent = open(notification).apply {
            notification.data.forEach { (key, value) -> putExtra(key, value) }
            notification.route?.let { putExtra(keys.route, it) }
            putExtra(EXTRA_ID, notification.id)
        }
        val content = PendingIntent.getActivity(app, notification.id.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val built = NotificationCompat.Builder(app, channel.id)
            .setSmallIcon(smallIcon)
            .apply { if (notification.title.isNotEmpty()) setContentTitle(notification.title) }
            .setContentText(notification.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(notification.body))
            .setContentIntent(content)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(notification.id.hashCode(), built) }
    }

    private fun arm(all: List<LocalNotification>, nowMs: Long = System.currentTimeMillis()) {
        val alarms = app.getSystemService(AlarmManager::class.java)
        all.filter { it.fireAtMs > nowMs }.forEach { alarms.setWindow(AlarmManager.RTC_WAKEUP, it.fireAtMs, windowMs, fire(it.id)) }
    }

    private fun cancel(all: List<LocalNotification>) {
        val alarms = app.getSystemService(AlarmManager::class.java)
        all.forEach { alarms.cancel(fire(it.id)) }
    }

    private fun fire(id: String): PendingIntent = PendingIntent.getBroadcast(
        app,
        id.hashCode(),
        Intent(app, LocalNotificationReceiver::class.java).setAction(ACTION_FIRE).putExtra(EXTRA_ID, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    public companion object {
        public const val EXTRA_ID: String = "local_notification_id"
        internal const val ACTION_FIRE: String = "com.appgrowstack.notifications.LOCAL_NOTIFICATION"
        public const val DEFAULT_WINDOW_MS: Long = 15 * 60 * 1000L

        @Volatile internal var installed: AlarmLocalNotifications? = null
            private set

        public fun install(
            context: Context,
            channel: LocalNotificationChannel,
            smallIcon: Int,
            open: (LocalNotification) -> Intent,
            windowMs: Long = DEFAULT_WINDOW_MS,
            keys: PayloadKeys = PayloadKeys.STANDARD,
        ): AlarmLocalNotifications = AlarmLocalNotifications(context, channel, smallIcon, open, windowMs, keys).also { installed = it }
    }
}

public class LocalNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val notifications = AlarmLocalNotifications.installed ?: return
        when (intent.action) {
            AlarmLocalNotifications.ACTION_FIRE -> intent.getStringExtra(AlarmLocalNotifications.EXTRA_ID)?.let(notifications::post)
            else -> notifications.rearm()
        }
    }
}

public fun Intent.notificationOpen(keys: PayloadKeys = PayloadKeys.STANDARD): NotificationOpen? {
    val sendId = getStringExtra(keys.sendId)
    val route = getStringExtra(keys.route)
    if (sendId == null && route == null) return null
    return NotificationOpen.of(mapOf(keys.sendId to sendId, keys.route to route), keys)
}

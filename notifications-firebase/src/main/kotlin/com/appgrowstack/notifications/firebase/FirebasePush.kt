package com.appgrowstack.notifications.firebase

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.appgrowstack.notifications.NotificationRegistration
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

public data class PushChannel(val name: String, val importance: Int = NotificationManager.IMPORTANCE_DEFAULT)

public object FirebasePush {
    public const val CHANNEL_ID: String = "push"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var installed: Installed? = null

    private class Installed(
        val app: Context,
        val registration: NotificationRegistration,
        val smallIcon: Int,
        val open: () -> Intent,
    )

    public fun install(context: Context, registration: NotificationRegistration, channel: PushChannel, smallIcon: Int, open: () -> Intent) {
        val app = context.applicationContext
        app.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL_ID, channel.name, channel.importance))
        installed = Installed(app, registration, smallIcon, open)
    }

    public suspend fun token(): String? = suspendCancellableCoroutine { continuation ->
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            val error = task.exception
            when {
                error != null -> continuation.resumeWithException(error)
                task.isCanceled -> continuation.cancel()
                else -> continuation.resume(task.result)
            }
        }
    }

    internal fun didReceiveToken(token: String) {
        val registration = installed?.registration ?: return
        scope.launch { registration.didReceiveToken(token) }
    }

    internal fun post(message: RemoteMessage) {
        val installed = installed ?: return
        val notification = message.notification ?: return
        val manager = NotificationManagerCompat.from(installed.app)
        if (!manager.areNotificationsEnabled()) return
        val id = (notification.tag ?: message.messageId ?: message.data.toString()).hashCode()
        val intent = installed.open().apply { message.data.forEach { (key, value) -> putExtra(key, value) } }
        val content = PendingIntent.getActivity(installed.app, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val body = notification.body.orEmpty()
        val built = NotificationCompat.Builder(installed.app, CHANNEL_ID)
            .setSmallIcon(installed.smallIcon)
            .apply { notification.title?.takeIf { it.isNotEmpty() }?.let(::setContentTitle) }
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(content)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(notification.tag, id, built) }
    }
}

public class FirebasePushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        FirebasePush.didReceiveToken(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        FirebasePush.post(message)
    }
}

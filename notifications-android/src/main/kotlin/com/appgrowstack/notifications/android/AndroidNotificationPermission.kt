package com.appgrowstack.notifications.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import com.appgrowstack.notifications.NotificationAuthorization
import com.appgrowstack.notifications.NotificationPermission
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

public class AndroidNotificationPermission(context: Context) : NotificationPermission {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("notifications_permission", Context.MODE_PRIVATE)
    private var launcher: ActivityResultLauncher<String>? = null
    private var pending: CompletableDeferred<Unit>? = null

    public fun attach(activity: ComponentActivity) {
        launcher = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            pending?.complete(Unit)
            pending = null
        }
    }

    public fun detach(activity: ComponentActivity) {
        if (activity.isChangingConfigurations) return
        launcher = null
        pending?.complete(Unit)
        pending = null
    }

    override suspend fun authorization(): NotificationAuthorization = when {
        NotificationManagerCompat.from(app).areNotificationsEnabled() && granted() -> NotificationAuthorization.AUTHORIZED
        needsRuntimePermission() && !granted() && !preferences.getBoolean(ASKED, false) -> NotificationAuthorization.NOT_DETERMINED
        else -> NotificationAuthorization.DENIED
    }

    override suspend fun request(): NotificationAuthorization = withContext(Dispatchers.Main.immediate) {
        if (needsRuntimePermission() && !granted()) {
            val launcher = launcher
            if (launcher != null) {
                val answer = pending ?: CompletableDeferred<Unit>().also {
                    pending = it
                    preferences.edit().putBoolean(ASKED, true).apply()
                    launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                answer.await()
            }
        }
        authorization()
    }

    private fun needsRuntimePermission(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    private fun granted(): Boolean = !needsRuntimePermission() ||
        app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val ASKED = "asked"
    }
}

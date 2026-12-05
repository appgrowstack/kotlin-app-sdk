package com.appgrowstack.auth.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import com.appgrowstack.auth.AppleWebReturn
import com.appgrowstack.auth.PendingAppleWebSignIn

public class AppleWebSignInLauncher(
    context: Context,
    baseUrl: String,
    returnUrl: String,
    fileName: String = DEFAULT_FILE_NAME,
) {
    private val pending = PendingAppleWebSignIn(
        file = SharedPreferencesSessionFile(context.applicationContext.getSharedPreferences(fileName, Context.MODE_PRIVATE), fileName),
        baseUrl = baseUrl,
        returnUrl = returnUrl,
    )

    public fun open(activity: Activity, installId: String) {
        CustomTabsIntent.Builder().build().launchUrl(activity, Uri.parse(pending.start(installId)))
    }

    public fun read(intent: Intent?): AppleWebReturn? {
        val data = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return null
        return pending.receive(data.toString())
    }

    public companion object {
        public const val DEFAULT_FILE_NAME: String = "app_auth_apple_web"
    }
}

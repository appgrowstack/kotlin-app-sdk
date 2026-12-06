package com.appgrowstack.environment.android

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import com.appgrowstack.environment.AppEnvironment

public fun AppEnvironment.Companion.current(context: Context, playTest: Boolean = false): AppEnvironment = AppEnvironment.resolve(
    debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
    playTest = playTest,
    installer = installer(context),
)

private fun installer(context: Context): String? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
    } else {
        @Suppress("DEPRECATION")
        context.packageManager.getInstallerPackageName(context.packageName)
    }
}.getOrNull()

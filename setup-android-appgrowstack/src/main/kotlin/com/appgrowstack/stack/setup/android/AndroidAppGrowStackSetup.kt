package com.appgrowstack.stack.setup.android

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.Application
import android.content.Context
import android.os.Build
import android.provider.Settings
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.environment.android.current
import com.appgrowstack.links.AttributionStorage
import com.appgrowstack.links.FileAttributionStorage
import com.appgrowstack.links.InstallReferrerSource
import com.appgrowstack.rules.SigningKey
import com.appgrowstack.sessions.AppSessions
import com.appgrowstack.sessions.FileSessionSink
import com.appgrowstack.sessions.FileSessionStateStore
import com.appgrowstack.sessions.SessionDeviceInfo
import com.appgrowstack.sessions.SessionLiveTransport
import com.appgrowstack.sessions.SessionReplayRecorder
import com.appgrowstack.sessions.compose.SessionCapture
import com.appgrowstack.sessions.compose.SessionReplayOptions
import com.appgrowstack.sessions.compose.current
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackServer
import com.appgrowstack.stack.AppGrowStackStorage
import com.appgrowstack.stack.FileAppGrowStackStorage
import com.appgrowstack.stack.campaign.BUNDLED_CAMPAIGNS_FILE
import com.appgrowstack.stack.links.attributionReporter
import com.appgrowstack.stack.sessions.sessionReplaySink
import com.appgrowstack.stack.sessions.sessionSink
import com.appgrowstack.stack.setup.AppGrowStackSetup
import java.io.FileNotFoundException
import java.time.Instant
import java.util.Locale

public fun appGrowStackSetup(
    application: Application,
    publicKey: String?,
    signingKeys: List<SigningKey>,
    installId: String,
    uid: () -> String? = { null },
    server: AppGrowStackServer = AppGrowStackServer.Production,
    app: AppGrowStackApp = appGrowStackApp(application),
    isInternalDevice: () -> Boolean = { false },
    storefront: suspend () -> String? = { null },
    storage: AppGrowStackStorage = FileAppGrowStackStorage(application.filesDir),
    installReferrer: InstallReferrerSource = InstallReferrerSource.None,
    attributionStorage: AttributionStorage = FileAttributionStorage(application.filesDir),
    replayOptions: SessionReplayOptions = SessionReplayOptions(),
    liveTransport: SessionLiveTransport? = null,
): AppGrowStackSetup {
    val stack = publicKey?.takeIf { it.isNotBlank() }?.let {
        AppGrowStack(
            publicKey = it,
            signingKeys = signingKeys,
            server = server,
            installId = installId,
            firstSeenAt = application.installedAt(),
            app = app,
            isInternalDevice = isInternalDevice,
            storage = storage,
            deviceId = androidId(application),
            storefront = storefront,
        )
    }
    val store = FileSessionStateStore(application.filesDir)
    val sessions = AppSessions(
        sink = stack?.sessionSink() ?: FileSessionSink(application.filesDir),
        deviceInfo = { SessionDeviceInfo.current(application, environment = app.environment, uid = uid(), installId = stack?.installId ?: installId) },
        store = store,
        replay = stack?.let { SessionReplayRecorder(application.noBackupFilesDir, it.sessionReplaySink()) },
        liveTransport = liveTransport,
    )
    return AppGrowStackSetup(stack, sessions, stack?.attributionReporter(attributionStorage, installReferrer)) {
        SessionCapture.install(application, sessions, store, replayOptions = replayOptions)
        if (isInForeground()) sessions.enterForeground()
    }
}

public fun appGrowStackApp(
    context: Context,
    environment: AppEnvironment = AppEnvironment.current(context),
    locale: Locale = Locale.getDefault(),
): AppGrowStackApp {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    return AppGrowStackApp(
        version = info.versionName.orEmpty(),
        build = code.toString(),
        environment = environment,
        lang = locale.language.ifEmpty { "und" },
        region = locale.country.ifEmpty { null },
    )
}

public fun Context.bundledCampaigns(subdirectory: String? = null): () -> String? = {
    assetText(listOfNotNull(subdirectory, BUNDLED_CAMPAIGNS_FILE).joinToString("/"))
}

public fun Context.assetText(name: String): String? = try {
    assets.open(name).bufferedReader().use { it.readText() }
} catch (_: FileNotFoundException) {
    null
}

private fun Context.installedAt(): Instant? =
    runCatching { packageManager.getPackageInfo(packageName, 0).firstInstallTime }.getOrNull()?.let(Instant::ofEpochMilli)

@SuppressLint("HardwareIds")
private fun androidId(context: Context): String? = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)

private fun isInForeground(): Boolean {
    val state = RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
    return state.importance <= RunningAppProcessInfo.IMPORTANCE_VISIBLE
}

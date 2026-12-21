package com.appgrowstack.sessions.compose

import com.appgrowstack.environment.AppEnvironment

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import android.view.WindowManager
import com.appgrowstack.sessions.AppSessions
import com.appgrowstack.sessions.HangMonitor
import com.appgrowstack.sessions.SessionBackVia
import com.appgrowstack.sessions.SessionBlankReason
import com.appgrowstack.sessions.SessionCaptureScene
import com.appgrowstack.sessions.SessionCrashExitRecord
import com.appgrowstack.sessions.SessionCrashRules
import com.appgrowstack.sessions.SessionCrashStore
import com.appgrowstack.sessions.SessionDiagnosticOutbox
import com.appgrowstack.sessions.SessionDeviceInfo
import com.appgrowstack.sessions.SessionExitInfo
import com.appgrowstack.sessions.SessionLaunchGuard
import com.appgrowstack.sessions.SessionPlatform
import com.appgrowstack.sessions.SessionProcessExit
import com.appgrowstack.sessions.SessionRect
import com.appgrowstack.sessions.SessionRules
import com.appgrowstack.sessions.SessionScreen
import com.appgrowstack.sessions.SessionStateStore
import com.appgrowstack.sessions.SessionsSdk
import com.appgrowstack.sessions.appVersion
import com.appgrowstack.sessions.blankReason
import com.appgrowstack.sessions.build
import com.appgrowstack.sessions.deviceModel
import com.appgrowstack.sessions.isDrag
import com.appgrowstack.sessions.isMainProcess
import com.appgrowstack.sessions.lang
import com.appgrowstack.sessions.region
import java.util.Locale
import java.util.TimeZone

public object SessionCapture {
    private val main = Handler(Looper.getMainLooper())

    public fun install(
        application: Application,
        sessions: AppSessions,
        store: SessionStateStore,
        watchHangs: Boolean = true,
        replayOptions: SessionReplayOptions = SessionReplayOptions(),
        launchGuard: SessionLaunchGuard = launchGuard(application),
    ) {
        if (!isMainProcess(application)) return
        if (!launchGuard.begin()) {
            Log.e(SessionsSdk.NAME, "Sessions are not recorded in this version: the app ended within seconds of starting ${SessionLaunchGuard.UNFINISHED_LIMIT} times in a row")
            return
        }
        main.postDelayed({ launchGuard.finish() }, SessionLaunchGuard.SETTLE_MS)
        val legacy = Build.VERSION.SDK_INT < Build.VERSION_CODES.R
        val crashes = SessionCrashStore(application.filesDir)
        val diagnostics = sessions.sink.diagnosticSink()?.let { SessionDiagnosticOutbox(it, application.filesDir) }
        if (legacy || diagnostics != null) {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                if (legacy) runCatching { sessions.recordUncaughtCrash() }
                if (diagnostics != null) runCatching { crashes.write(sessions.crashReport(error)) }
                previous?.uncaughtException(thread, error)
            }
        }
        val replay = sessions.replay?.let {
            sessions.network = AndroidSessionNetwork(application)
            sessions.replayStopsOnSlowFrames = !AndroidEmulator.current
            SessionReplayCapture(application, sessions, replayOptions)
        }
        sessions.closePrevious(exitInfo(application))
        application.registerActivityLifecycleCallbacks(Lifecycle(sessions, replay, launchGuard))
        val tick = object : Runnable {
            override fun run() {
                sessions.tick()
                main.postDelayed(this, 5000)
            }
        }
        main.postDelayed(tick, 5000)
        if (watchHangs) HangMonitor(sessions, store, { main.post(it) }).start()
        if (diagnostics != null) {
            Thread({ runCatching { sendCrashes(application, sessions, crashes, diagnostics) } }, "app-sessions.diagnostics")
                .apply { isDaemon = true }
                .start()
        }
    }

    public fun launchGuard(context: Context): SessionLaunchGuard {
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        val code = info?.let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong() }
        return SessionLaunchGuard(context.filesDir, "${info?.versionName} $code ${SessionsSdk.VERSION} ${info?.lastUpdateTime}")
    }

    private fun sendCrashes(application: Application, sessions: AppSessions, crashes: SessionCrashStore, outbox: SessionDiagnosticOutbox) {
        val binary = application.packageName
        val java = crashes.take()
        java?.let { outbox.add(sessions.crashDiagnostic(it, appBinary = binary)) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val infos = runCatching {
                application.getSystemService(ActivityManager::class.java)
                    ?.getHistoricalProcessExitReasons(application.packageName, 0, EXITS_READ).orEmpty()
                    .filter { it.pid != Process.myPid() && (it.processName == null || it.processName == application.packageName) }
            }.getOrDefault(emptyList())
            val records = infos.map { SessionCrashExitRecord(reasonName(it.reason), it.timestamp, it.status) }
            val seen = crashes.seenUpToMs()
            val fresh = SessionCrashRules.newExits(records, seen, System.currentTimeMillis(), javaCrashReported = java != null)
            for (record in fresh) {
                val info = infos.firstOrNull { it.timestamp == record.timestampMs && reasonName(it.reason) == record.reason } ?: continue
                val trace = if (info.reason == ApplicationExitInfo.REASON_ANR) readTrace(info) else null
                SessionCrashRules.fromExit(record.copy(trace = trace))?.let { outbox.add(sessions.crashDiagnostic(it, appBinary = binary)) }
            }
            records.maxOfOrNull { it.timestampMs }?.let { latest -> crashes.markSeen(maxOf(latest, seen ?: 0L)) }
        }
        outbox.flush()
    }

    private fun readTrace(info: ApplicationExitInfo): String? = runCatching {
        info.traceInputStream?.use { input ->
            val bytes = ByteArray(TRACE_BYTES)
            var read = 0
            while (read < bytes.size) {
                val n = input.read(bytes, read, bytes.size - read)
                if (n < 0) break
                read += n
            }
            String(bytes, 0, read, Charsets.UTF_8)
        }
    }.getOrNull()

    public fun blankReason(window: Window, sessions: AppSessions, noCaptureScreens: Set<String> = emptySet()): SessionBlankReason? {
        val decor = window.peekDecorView()
        val scene = SessionCaptureScene(
            noCaptureHeld = sessions.noCaptureHeld,
            overlayShown = decor == null || !decor.hasWindowFocus(),
            secure = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
            screen = sessions.currentScreen,
        )
        return SessionRules.blankReason(scene, noCaptureScreens)
    }

    public fun exitInfo(context: Context): SessionExitInfo {
        val api = Build.VERSION.SDK_INT
        if (api < Build.VERSION_CODES.R) return SessionExitInfo(androidApi = api)
        val manager = context.getSystemService(ActivityManager::class.java)
        val exits = runCatching {
            manager?.getHistoricalProcessExitReasons(context.packageName, 0, EXITS_READ).orEmpty().map { info ->
                SessionProcessExit(reasonName(info.reason), info.timestamp, info.pid, info.processName)
            }
        }.getOrNull()
        return SessionExitInfo(
            androidApi = api,
            exits = exits,
            currentPid = Process.myPid(),
            currentProcessName = Application.getProcessName(),
        )
    }

    private fun isMainProcess(application: Application): Boolean {
        val api = Build.VERSION.SDK_INT
        return SessionRules.isMainProcess(api, if (api >= Build.VERSION_CODES.P) Application.getProcessName() else null, application.packageName)
    }

    private const val EXITS_READ = 8
    private const val TRACE_BYTES = 512 * 1024

    internal fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_USER_REQUESTED -> "REASON_USER_REQUESTED"
        ApplicationExitInfo.REASON_CRASH -> "REASON_CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "REASON_CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "REASON_ANR"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "REASON_LOW_MEMORY"
        ApplicationExitInfo.REASON_SIGNALED -> "REASON_SIGNALED"
        ApplicationExitInfo.REASON_EXIT_SELF -> "REASON_EXIT_SELF"
        ApplicationExitInfo.REASON_OTHER -> "REASON_OTHER"
        else -> "REASON_UNKNOWN"
    }

    private class Lifecycle(
        private val sessions: AppSessions,
        private val replay: SessionReplayCapture?,
        private val launchGuard: SessionLaunchGuard,
    ) : Application.ActivityLifecycleCallbacks {
        private var started = 0

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = attach(activity)
        override fun onActivityResumed(activity: Activity) {
            attach(activity)
            updateWindow(activity)
            activity.window?.let { window -> runCatching { replay?.attach(window) } }
        }

        override fun onActivityStarted(activity: Activity) {
            started++
            if (started == 1) {
                runCatching { replay?.enterForeground() }
                sessions.enterForeground()
            }
        }

        override fun onActivityStopped(activity: Activity) {
            started = maxOf(0, started - 1)
            if (started == 0 && !activity.isChangingConfigurations) {
                sessions.enterBackground()
                launchGuard.finish()
            }
        }

        override fun onActivityPaused(activity: Activity) {
            activity.window?.let { window -> runCatching { replay?.detach(window) } }
        }
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit

        private fun attach(activity: Activity) {
            val window = activity.window ?: return
            val callback = window.callback ?: return
            if (callback !is SessionWindowCallback) window.callback = SessionWindowCallback(callback, window, sessions, replay)
        }

        private fun updateWindow(activity: Activity) {
            windowFrame(activity.window)?.let(sessions::updateWindow)
        }
    }

    internal fun windowFrame(window: Window?): SessionRect? {
        val decor = window?.peekDecorView() ?: return null
        if (decor.width == 0 || decor.height == 0) return null
        val density = decor.resources.displayMetrics.density
        val location = IntArray(2)
        decor.getLocationOnScreen(location)
        return SessionRect(location[0] / density.toDouble(), location[1] / density.toDouble(), decor.width / density.toDouble(), decor.height / density.toDouble())
    }
}

internal class SessionWindowCallback(
    private val delegate: Window.Callback,
    private val window: Window,
    private val sessions: AppSessions,
    private val replay: SessionReplayCapture? = null,
) : Window.Callback by delegate {
    private var downX = 0f
    private var downY = 0f
    private var downTarget: String? = null

    override fun dispatchTouchEvent(event: MotionEvent?): Boolean {
        if (event != null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    downTarget = runCatching { SessionMarks.target(window, event.x, event.y) }.getOrNull()
                    runCatching { replay?.touchDown() }
                }
                MotionEvent.ACTION_UP -> {
                    runCatching { report(event) }
                    runCatching { replay?.touchUp(dragged = dragged(event)) }
                }
                MotionEvent.ACTION_CANCEL -> runCatching { replay?.touchUp(dragged = true) }
            }
        }
        return delegate.dispatchTouchEvent(event)
    }

    private fun dragged(event: MotionEvent): Boolean {
        val density = window.decorView.resources.displayMetrics.density.toDouble()
        return SessionRules.isDrag((event.x - downX).toDouble(), (event.y - downY).toDouble(), density)
    }

    override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
        if (event != null && event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            sessions.noteBack(SessionBackVia.SYSTEM)
        }
        return delegate.dispatchKeyEvent(event)
    }

    private fun report(event: MotionEvent) {
        val density = window.decorView.resources.displayMetrics.density
        if (dragged(event)) return
        val frame = SessionCapture.windowFrame(window) ?: return
        sessions.tap(frame.x + event.x / density, frame.y + event.y / density, frame, downTarget)
    }
}

public fun SessionDeviceInfo.Companion.current(context: Context, environment: AppEnvironment, uid: String? = null, installId: String? = null): SessionDeviceInfo {
    val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
    val code = info?.let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode.toString() else @Suppress("DEPRECATION") it.versionCode.toString() }
    val locale = Locale.getDefault()
    val metrics = context.resources.displayMetrics
    return SessionDeviceInfo(
        installId = installId, uid = uid, platform = SessionPlatform.ANDROID,
        appVersion = SessionRules.appVersion(info?.versionName), build = SessionRules.build(code),
        environment = environment, lang = SessionRules.lang(locale.language, locale.script), region = SessionRules.region(locale.country),
        timeZone = TimeZone.getDefault().id,
        osVersion = Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString(),
        deviceModel = SessionRules.deviceModel(Build.MODEL),
        screen = SessionScreen(metrics.widthPixels / metrics.density.toDouble(), metrics.heightPixels / metrics.density.toDouble(), metrics.density.toDouble()),
    )
}

package com.appgrowstack.sessions.compose

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.PixelCopy
import android.view.ViewTreeObserver
import android.view.Window
import com.appgrowstack.sessions.AppSessions
import com.appgrowstack.sessions.SessionBlankReason
import com.appgrowstack.sessions.SessionMaskMode
import com.appgrowstack.sessions.SessionMaskPlan
import com.appgrowstack.sessions.SessionNetwork
import com.appgrowstack.sessions.SessionNetworkKind
import com.appgrowstack.sessions.SessionPowerReading
import com.appgrowstack.sessions.SessionReplayShots
import com.appgrowstack.sessions.SessionPixelSize
import com.appgrowstack.sessions.SessionReplayStopReason
import com.appgrowstack.sessions.SessionRules
import com.appgrowstack.sessions.frameFingerprint
import com.appgrowstack.sessions.luma
import com.appgrowstack.sessions.maskRects
import com.appgrowstack.sessions.networkKind
import com.appgrowstack.sessions.replayFrameSize
import com.appgrowstack.sessions.replayRest
import com.appgrowstack.sessions.unreadableNetwork
import java.io.ByteArrayOutputStream

public data class SessionReplayOptions(
    val mask: SessionMaskMode = SessionMaskMode.MARKED,
    val noCaptureScreens: Set<String> = emptySet(),
)

public class AndroidSessionNetwork(context: Context) : SessionNetwork {
    private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    override fun current(): SessionNetworkKind = try {
        val network = manager?.activeNetwork
        val capabilities = network?.let { manager?.getNetworkCapabilities(it) }
        SessionRules.networkKind(capabilities != null, capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true)
    } catch (_: Exception) {
        SessionRules.unreadableNetwork
    }
}

internal class SessionReplayCapture(context: Context, private val sessions: AppSessions, private val options: SessionReplayOptions) {
    private val main = Handler(Looper.getMainLooper())
    private val worker: Handler = Handler(HandlerThread("app-sessions.replay").apply { start() }.looper)
    private val power = PowerCheck(context.applicationContext)
    private val black = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }

    private var window: Window? = null
    private var drawListener: ViewTreeObserver.OnDrawListener? = null
    private val shots = SessionReplayShots()
    @Volatile private var busy = false
    private var full: Bitmap? = null

    private val shot = Runnable { shoot() }

    fun attach(window: Window) {
        if (this.window === window) return
        detach()
        val decor = window.peekDecorView() ?: return
        this.window = window
        val listener = ViewTreeObserver.OnDrawListener { drawn() }
        decor.viewTreeObserver.addOnDrawListener(listener)
        drawListener = listener
        post(shots.attached(now(), sessions.currentScreen, sessions.replayFrameIntervalMs))
    }

    fun detach(window: Window) {
        if (this.window === window) detach()
    }

    fun touchDown() {
        shots.touchDown()
    }

    fun touchUp(dragged: Boolean) {
        post(shots.touchUp(now(), dragged, sessions.replayFrameIntervalMs))
    }

    fun enterForeground() {
        shots.enteredForeground()
    }

    private fun detach() {
        val current = window ?: return
        drawListener?.let { listener ->
            current.peekDecorView()?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnDrawListener(listener)
        }
        drawListener = null
        window = null
        main.removeCallbacks(shot)
        shots.detached()
    }

    private fun drawn() {
        if (!sessions.replayActive) sessions.replayPaused(power.reason())
        post(shots.drawn(now(), sessions.replayActive, sessions.currentScreen, sessions.replayFrameIntervalMs))
    }

    private fun post(atMs: Long?) {
        if (atMs == null) return
        main.removeCallbacks(shot)
        main.postAtTime(shot, atMs)
    }

    private fun now(): Long = SystemClock.uptimeMillis()

    private fun shoot() {
        val window = window ?: return
        when (val step = shots.due(now(), busy, sessions.replayFrameIntervalMs)) {
            SessionReplayShots.Step.Skip -> return
            is SessionReplayShots.Step.Later -> return post(step.atMs)
            SessionReplayShots.Step.Take -> Unit
        }
        val pause = power.reason()
        sessions.replayPaused(pause)
        if (pause != null || !sessions.replayActive) return
        shots.took(now())
        runCatching { take(window) }.onFailure { busy = false }
    }

    private fun take(window: Window) {
        val started = SystemClock.elapsedRealtimeNanos()
        val decor = window.peekDecorView() ?: return
        val wPx = decor.width
        val hPx = decor.height
        val out = SessionRules.replayFrameSize(wPx, hPx, decor.resources.displayMetrics.density) ?: return
        val outW = out.w
        val outH = out.h
        val blank = SessionCapture.blankReason(window, sessions, options.noCaptureScreens)
        if (blank != null) {
            sessions.replayBlank(outW, outH, blank, ms(started))
            return
        }
        val plan: SessionMaskPlan = SessionRules.maskRects(1.0, SessionPixelSize(wPx, hPx), nowMs = { SystemClock.elapsedRealtimeNanos() / 1_000_000.0 }) {
            SessionMaskFinder.rects(window, options.mask)
        }
        if (plan.drop) {
            sessions.replayBlank(outW, outH, SessionBlankReason.MASKING_FAILED, ms(started))
            return
        }
        val bitmap = full?.takeIf { it.width == wPx && it.height == hPx && !it.isRecycled }
            ?: Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888).also { full?.recycle(); full = it }
        busy = true
        val mainMs = ms(started)
        try {
            PixelCopy.request(window, bitmap, { result -> developed(result, bitmap, plan, outW, outH, mainMs) }, worker)
        } catch (_: IllegalArgumentException) {
            busy = false
        }
    }

    private fun developed(result: Int, bitmap: Bitmap, plan: SessionMaskPlan, outW: Int, outH: Int, mainMs: Double) {
        try {
            if (result != PixelCopy.SUCCESS) {
                sessions.replayBlank(outW, outH, SessionBlankReason.UNSUPPORTED, mainMs)
                return
            }
            try {
                val canvas = Canvas(bitmap)
                for (r in plan.rects) canvas.drawRect(r.x.toFloat(), r.y.toFloat(), (r.x + r.w).toFloat(), (r.y + r.h).toFloat(), black)
            } catch (_: Throwable) {
                sessions.replayBlank(outW, outH, SessionBlankReason.MASKING_FAILED, mainMs)
                return
            }
            val small = Bitmap.createScaledBitmap(bitmap, outW, outH, true)
            try {
                val fingerprint = fingerprint(small)
                sessions.replayImage(outW, outH, plan.rects.isNotEmpty(), fingerprint, mainMs, "image/webp") { webp(small) }
            } finally {
                if (small !== bitmap) small.recycle()
            }
        } catch (_: Throwable) {
        } finally {
            busy = false
        }
    }

    private fun fingerprint(bitmap: Bitmap): String {
        val grid = Bitmap.createScaledBitmap(bitmap, SessionRules.FINGERPRINT_COLUMNS, SessionRules.FINGERPRINT_ROWS, true)
        val pixels = IntArray(SessionRules.FINGERPRINT_COLUMNS * SessionRules.FINGERPRINT_ROWS)
        grid.getPixels(pixels, 0, SessionRules.FINGERPRINT_COLUMNS, 0, 0, SessionRules.FINGERPRINT_COLUMNS, SessionRules.FINGERPRINT_ROWS)
        if (grid !== bitmap) grid.recycle()
        return SessionRules.frameFingerprint(IntArray(pixels.size) { SessionRules.luma(pixels[it]) })
    }

    private fun webp(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
        check(bitmap.compress(format, WEBP_QUALITY, out)) { "WebP did not encode" }
        return out.toByteArray()
    }

    private fun ms(startedNanos: Long): Double = (SystemClock.elapsedRealtimeNanos() - startedNanos) / 1_000_000.0

    private companion object {
        const val WEBP_QUALITY = 35
    }
}

private class PowerCheck(private val context: Context) {
    private val reading = SessionPowerReading()

    fun reason(): SessionReplayStopReason? = reading.reason(SystemClock.uptimeMillis(), ::read)

    private fun read(): SessionReplayStopReason? {
        val power = context.getSystemService(PowerManager::class.java)
        val thermalSevere = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            (power?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_SEVERE
        val battery = context.getSystemService(BatteryManager::class.java)
        return SessionRules.replayRest(
            powerSave = power?.isPowerSaveMode == true,
            thermalSevere = thermalSevere,
            batteryPercent = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1,
            charging = battery?.isCharging ?: true,
        )
    }
}

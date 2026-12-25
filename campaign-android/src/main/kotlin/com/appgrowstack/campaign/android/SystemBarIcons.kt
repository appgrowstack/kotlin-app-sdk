package com.appgrowstack.campaign.android

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.ViewTreeObserver
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val WHITE_ICONS_MAX_LUMINANCE = 0.3
private const val PAINTED_MIN_ALPHA = 128
private const val SAMPLE_WIDTH = 32
private const val SAMPLE_HEIGHT = 4
private const val SAMPLE_INTERVAL_MILLIS = 250L

internal enum class SystemBar { STATUS, NAVIGATION }

internal fun needsDarkIcons(pixels: IntArray): Boolean? {
    val painted = pixels.filter { it ushr 24 >= PAINTED_MIN_ALPHA }
    if (painted.size * 2 <= pixels.size) return null
    return painted.map { Color(it).luminance() }.average() > WHITE_ICONS_MAX_LUMINANCE
}

internal suspend fun followPage(
    draws: ReceiveChannel<Unit>,
    sample: suspend (SystemBar) -> IntArray?,
    setDark: (SystemBar, Boolean) -> Unit,
) {
    for (draw in draws) {
        for (bar in SystemBar.entries) {
            sample(bar)?.let(::needsDarkIcons)?.let { setDark(bar, it) }
        }
        delay(SAMPLE_INTERVAL_MILLIS)
    }
}

@Composable
internal fun SystemBarIcons() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    LaunchedEffect(window) {
        val icons = WindowCompat.getInsetsController(window, window.decorView)
        val draws = Channel<Unit>(Channel.CONFLATED).apply { trySend(Unit) }
        val listener = ViewTreeObserver.OnDrawListener { draws.trySend(Unit) }
        window.decorView.viewTreeObserver.addOnDrawListener(listener)
        try {
            followPage(draws, sample = { pixelsBehind(window, it) }, setDark = icons::setDark)
        } finally {
            window.decorView.viewTreeObserver.removeOnDrawListener(listener)
        }
    }
}

private fun WindowInsetsControllerCompat.setDark(bar: SystemBar, dark: Boolean) {
    when (bar) {
        SystemBar.STATUS -> if (isAppearanceLightStatusBars != dark) isAppearanceLightStatusBars = dark
        SystemBar.NAVIGATION -> if (isAppearanceLightNavigationBars != dark) isAppearanceLightNavigationBars = dark
    }
}

private fun Window.areaOf(bar: SystemBar): Rect? {
    val insets = ViewCompat.getRootWindowInsets(decorView) ?: return null
    val width = decorView.width
    val height = decorView.height
    val area = when (bar) {
        SystemBar.STATUS -> Rect(0, 0, width, insets.getInsets(WindowInsetsCompat.Type.statusBars()).top)
        SystemBar.NAVIGATION -> insets.getInsets(WindowInsetsCompat.Type.navigationBars()).let {
            when {
                it.bottom > 0 -> Rect(0, height - it.bottom, width, height)
                it.left > 0 -> Rect(0, 0, it.left, height)
                else -> Rect(width - it.right, 0, width, height)
            }
        }
    }
    return area.takeUnless { it.isEmpty }
}

private suspend fun pixelsBehind(window: Window, bar: SystemBar): IntArray? {
    val area = window.areaOf(bar) ?: return null
    val copy = Bitmap.createBitmap(SAMPLE_WIDTH, SAMPLE_HEIGHT, Bitmap.Config.ARGB_8888)
    val copied = suspendCancellableCoroutine { waiting ->
        runCatching {
            PixelCopy.request(window, area, copy, { waiting.resume(it == PixelCopy.SUCCESS) }, Handler(Looper.getMainLooper()))
        }.onFailure { waiting.resume(false) }
    }
    if (!copied) return null
    return IntArray(SAMPLE_WIDTH * SAMPLE_HEIGHT).also { copy.getPixels(it, 0, SAMPLE_WIDTH, 0, 0, SAMPLE_WIDTH, SAMPLE_HEIGHT) }
}

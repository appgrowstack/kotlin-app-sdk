package com.appgrowstack.debug.compose

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.appgrowstack.debug.DebugMenu
import com.appgrowstack.debug.DebugOpening
import com.appgrowstack.debug.DebugText
import kotlin.math.sqrt

public object DebugMenuTags {
    public const val BANNER: String = "debug.banner"
    public const val MENU: String = "debug.menu"
    public const val QUESTION: String = "debug.question"
}

@Composable
public fun DebugMenuHost(debug: DebugMenu, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val open by debug.isOpen.collectAsState()
    val overrides by debug.overrides.collectAsState()
    val visibility by debug.visibility.collectAsState()
    val question by debug.question.collectAsState()
    val text = remember { DebugText.of() }
    ShakeEffect(enabled = visibility.opens(DebugOpening.SHAKE)) { debug.openLater(DebugOpening.SHAKE) }
    Box(modifier.fillMaxSize()) {
        content()
        val banner = remember(overrides, visibility) { debug.banner(text) }
        if (banner != null) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                    .fillMaxWidth()
                    .testTag(DebugMenuTags.BANNER)
                    .clickable { debug.openLater(DebugOpening.TAP) },
            ) {
                Text(banner, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            }
        }
    }
    if (open) {
        Dialog(onDismissRequest = debug::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize().testTag(DebugMenuTags.MENU)) { DebugMenuScreen(debug, text) }
        }
    }
    question?.let { asked ->
        AlertDialog(
            onDismissRequest = {},
            modifier = Modifier.testTag(DebugMenuTags.QUESTION),
            title = { Text(if (asked is com.appgrowstack.debug.DebugQuestion.Purchase) "${text.purchaseQuestion}: ${asked.productId}" else text.restoreQuestion) },
            text = {
                Column {
                    asked.answers.forEach { answer ->
                        TextButton(onClick = { debug.answer(answer) }, modifier = Modifier.testTag("${DebugMenuTags.QUESTION}.${answer.wire}")) {
                            Text(text.answer(answer))
                        }
                    }
                }
            },
            confirmButton = {},
        )
    }
}

public fun Modifier.debugMenuTrigger(debug: DebugMenu, taps: Int = 7, withinMillis: Long = 4_000): Modifier = pointerInput(debug) {
    val times = ArrayDeque<Long>()
    detectTapGestures(onTap = {
        val now = System.currentTimeMillis()
        times.addLast(now)
        while (times.isNotEmpty() && now - times.first() > withinMillis) times.removeFirst()
        if (times.size >= taps) {
            times.clear()
            debug.openLater(DebugOpening.TAP)
        }
    })
}

@Composable
private fun ShakeEffect(enabled: Boolean, onShake: () -> Unit) {
    if (!enabled) return
    val context = LocalContext.current
    val shaken by rememberUpdatedState(onShake)
    DisposableEffect(context) {
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val accelerometer = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        var last = 0L
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val (x, y, z) = Triple(event.values[0], event.values[1], event.values[2])
                val force = sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH
                val now = System.currentTimeMillis()
                if (force > SHAKE_FORCE && now - last > SHAKE_GAP_MS) {
                    last = now
                    shaken()
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (accelerometer != null) sensors.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_UI)
        onDispose { sensors?.unregisterListener(listener) }
    }
}

private const val SHAKE_FORCE = 2.7f
private const val SHAKE_GAP_MS = 1_500L

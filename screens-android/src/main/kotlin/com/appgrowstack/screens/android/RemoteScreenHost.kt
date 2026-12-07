package com.appgrowstack.screens.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.appgrowstack.screens.RemoteScreens
import com.appgrowstack.screens.ScreenClose
import com.appgrowstack.screens.ScreenCloseHow
import com.appgrowstack.screens.ScreenOpen
import com.appgrowstack.screens.ScreenPage
import com.appgrowstack.screens.ScreenResult
import com.appgrowstack.screens.ScreenRun
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonPrimitive

@Composable
private fun safeArea(): ScreenPage.Insets {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val insets = WindowInsets.safeDrawing
    return with(density) {
        ScreenPage.Insets(
            top = insets.getTop(this).toDp().value.toInt(),
            right = insets.getRight(this, direction).toDp().value.toInt(),
            bottom = insets.getBottom(this).toDp().value.toInt(),
            left = insets.getLeft(this, direction).toDp().value.toInt(),
        )
    }
}

@Composable
private fun CloseButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.35f), modifier = modifier.size(36.dp)) {
        IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = "Close" }) {
            Text("✕", color = Color.White)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
public fun RemoteScreenHost(screens: RemoteScreens, webViews: ScreenWebViews) {
    val presentation by screens.presenting.collectAsState()
    val insets = safeArea()
    val window = LocalWindowInfo.current.containerSize
    val context = LocalContext.current.applicationContext
    DisposableEffect(screens, webViews, insets, window) {
        screens.surfaces = { plan -> webViews.take(plan.screen.kind, insets, window.width, window.height) }
        val memory = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) screens.dropPrepared()
            }
            override fun onConfigurationChanged(newConfig: Configuration) = screens.dropPrepared()
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = screens.dropPrepared()
        }
        context.registerComponentCallbacks(memory)
        onDispose {
            screens.surfaces = null
            context.unregisterComponentCallbacks(memory)
            screens.dropPrepared()
        }
    }
    val current = presentation ?: return
    var loaded by remember(current) { mutableStateOf<ScreenRun?>(null) }

    LaunchedEffect(current) {
        val run = current.prepared ?: screens.load(current.plan) { plan -> webViews.take(plan.screen.kind, insets, window.width, window.height) }
        if (run == null) {
            screens.finish(current, ScreenResult.SKIPPED)
        } else {
            screens.ready(current, run)
            run.onClose = { closeResult -> screens.finish(current, closeResult) }
            loaded = run
        }
    }
    DisposableEffect(current) { onDispose { loaded?.surface?.destroy() } }

    val up = loaded ?: return
    val web = up.surface as ScreenWebView
    val screen = up.plan.screen
    val closeCorner = if (screens.closeCorner(up.plan) == ScreenClose.Corner.TOP_LEFT) AbsoluteAlignment.TopLeft else AbsoluteAlignment.TopRight
    val page: @Composable (Modifier) -> Unit = { modifier ->
        AndroidView(factory = { web.detach(); web.view }, modifier = modifier)
    }
    if (screen.presentsAsSheet) {
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { screen.swipeToDismiss })
        LaunchedEffect(up) {
            screens.sheetStarted(current)
            snapshotFlow { state.currentValue }.first { it == SheetValue.Expanded }
            screens.sheetUp(current)
        }
        val tall = screen.kind.needsCloseButton
        ModalBottomSheet(onDismissRequest = { up.close(ScreenCloseHow.SWIPE) }, sheetState = state) {
            Box(if (tall) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
                page(if (tall) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                if (tall) {
                    CloseButton(
                        onClick = { up.close(ScreenCloseHow.CLOSE_BUTTON) },
                        modifier = Modifier.align(closeCorner).padding(12.dp),
                    )
                }
            }
        }
    } else {
        val full = screen.kind.needsCloseButton
        LaunchedEffect(up) {
            screens.sheetStarted(current)
            screens.sheetUp(current)
        }
        Dialog(
            onDismissRequest = { up.close(ScreenCloseHow.SWIPE) },
            properties = DialogProperties(
                usePlatformDefaultWidth = !full,
                dismissOnClickOutside = !full && screen.swipeToDismiss,
                decorFitsSystemWindows = false,
            ),
        ) {
            Box(if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
                page(if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                if (full) {
                    CloseButton(
                        onClick = { up.close(ScreenCloseHow.CLOSE_BUTTON) },
                        modifier = Modifier.align(closeCorner).windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp),
                    )
                }
            }
        }
    }
}

@Composable
public fun PrepareRemoteScreen(
    screens: RemoteScreens,
    placement: String,
    facts: Map<String, JsonPrimitive> = emptyMap(),
    source: String = placement,
) {
    LaunchedEffect(screens, placement, facts, source) { screens.prepare(placement, facts, source) }
}

@Composable
public fun RemoteScreenSlot(
    screens: RemoteScreens,
    webViews: ScreenWebViews,
    placement: String,
    modifier: Modifier = Modifier,
    facts: Map<String, JsonPrimitive> = emptyMap(),
) {
    var loaded by remember(placement) { mutableStateOf<ScreenRun?>(null) }
    var gone by remember(placement) { mutableStateOf(false) }
    var width by remember(placement) { mutableIntStateOf(0) }
    val density = LocalDensity.current

    LaunchedEffect(placement, width > 0) {
        if (width <= 0 || loaded != null || gone) return@LaunchedEffect
        val plan = (screens.open(placement, facts) as? ScreenOpen.Ready)?.plan ?: return@LaunchedEffect
        val tallest = with(density) { (plan.placement.inlineHeight?.max ?: 0.0).toFloat().dp.roundToPx() }
        val run = screens.load(plan) { webViews.take(it.screen.kind, ScreenPage.Insets(), width, tallest).apply { fitContent() } } ?: return@LaunchedEffect
        run.onClose = { gone = true }
        loaded = run
    }
    DisposableEffect(placement) { onDispose { loaded?.surface?.destroy() } }

    val up = loaded?.takeUnless { gone }
    Box(
        Modifier
            .collapsedUntil(up != null)
            .then(modifier)
            .fillMaxWidth()
            .onSizeChanged { width = it.width },
    ) {
        if (up != null) {
            val web = up.surface as ScreenWebView
            val range = up.plan.placement.inlineHeight
            val wanted = web.contentHeight ?: up.height ?: range?.min ?: 0.0
            val height = (range?.let { wanted.coerceIn(it.min, it.max) } ?: wanted).toFloat().dp
            AndroidView(factory = { web.detach(); web.view }, modifier = Modifier.fillMaxWidth().height(height))
        }
    }
}

private fun Modifier.collapsedUntil(shown: Boolean): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    if (shown) layout(placeable.width, placeable.height) { placeable.place(0, 0) } else layout(placeable.width, 0) {}
}

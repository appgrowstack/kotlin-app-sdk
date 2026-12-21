package com.appgrowstack.screens.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.appgrowstack.screens.RemoteScreens
import com.appgrowstack.screens.ScreenClose
import com.appgrowstack.screens.ScreenCloseHow
import com.appgrowstack.screens.ScreenOpen
import com.appgrowstack.screens.ScreenPage
import com.appgrowstack.screens.ScreenPresentation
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
internal fun CloseButton(onClick: () -> Unit, modifier: Modifier = Modifier, label: String = "Close") {
    IconButton(onClick = onClick, modifier = modifier.size(48.dp).semantics { contentDescription = label }) {
        Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.35f), modifier = Modifier.size(36.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Text("✕", color = Color.White)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
public fun RemoteScreenHost(screens: RemoteScreens, webViews: ScreenWebViews) {
    val insets = safeArea()
    val window = LocalWindowInfo.current.containerSize
    val context = LocalContext.current.applicationContext
    DisposableEffect(screens, webViews, insets, window) {
        screens.surfaces = { plan ->
            webViews.take(plan.screen.kind, insets, window.width, window.height).apply { if (plan.screen.isOverlay) fitContent() }
        }
        val memory = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) screens.dropHeld()
            }
            override fun onConfigurationChanged(newConfig: Configuration) = screens.dropHeld()
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = screens.dropHeld()
        }
        context.registerComponentCallbacks(memory)
        onDispose {
            screens.surfaces = null
            context.unregisterComponentCallbacks(memory)
            screens.dropHeld()
        }
    }
    val stack by screens.stack.collectAsState()
    for (shown in stack) {
        key(shown) { PresentedScreen(screens, shown) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PresentedScreen(screens: RemoteScreens, current: ScreenPresentation) {
    val up = current.run
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { up.backgrounded() }
    var revealed by remember(current) { mutableStateOf(up.isReady) }
    val web = up.surface as ScreenWebView
    val screen = up.plan.screen
    val closeCorner = if (screens.closeCorner(up.plan) == ScreenClose.Corner.TOP_LEFT) AbsoluteAlignment.TopLeft else AbsoluteAlignment.TopRight
    val shown by animateFloatAsState(if (revealed) 1f else 0f, tween(150), label = "remote-screen")
    val page: @Composable (Modifier) -> Unit = { modifier ->
        AndroidView(factory = { web.detach(); web.view }, modifier = modifier.alpha(shown))
    }
    val reveal: CoroutineScope.() -> Unit = {
        screens.sheetStarted(current)
        launch { revealed = screens.awaitReady(current) }
    }
    if (screen.isOverlay) {
        var entered by remember(current) { mutableStateOf(false) }
        val slide by animateFloatAsState(if (entered && revealed) 0f else -1f, tween(OVERLAY_SLIDE_MILLIS), label = "remote-overlay")
        LaunchedEffect(up) {
            reveal()
            screens.sheetUp(current)
            entered = true
            delay(screen.dismissAfterSeconds * 1000L)
            entered = false
            delay(OVERLAY_SLIDE_MILLIS.toLong())
            up.expire()
        }
        val height = (web.contentHeight ?: up.height ?: 0.0).toFloat().dp
        Popup(
            alignment = Alignment.TopCenter,
            properties = PopupProperties(focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .graphicsLayer { translationY = slide * (size.height + 64.dp.toPx()) },
            ) {
                page(Modifier.fillMaxWidth().height(height))
            }
        }
    } else if (screen.presentsAsSheet) {
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || (screen.swipeToDismiss && current.closable) })
        LaunchedEffect(up) {
            reveal()
            snapshotFlow { state.currentValue }.first { it == SheetValue.Expanded }
            screens.sheetUp(current)
        }
        val tall = screen.kind.needsCloseButton
        ModalBottomSheet(onDismissRequest = { if (current.closable) up.close(ScreenCloseHow.SWIPE) }, sheetState = state) {
            Box(if (tall) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
                page(if (tall) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                if (tall && current.closable) {
                    CloseButton(
                        onClick = { up.close(ScreenCloseHow.CLOSE_BUTTON) },
                        modifier = Modifier.align(closeCorner).padding(6.dp),
                    )
                }
            }
        }
    } else {
        val full = screen.kind.needsCloseButton
        LaunchedEffect(up) {
            reveal()
            screens.sheetUp(current)
        }
        Dialog(
            onDismissRequest = { if (current.closable) up.close(ScreenCloseHow.SWIPE) },
            properties = DialogProperties(
                dismissOnBackPress = current.closable,
                usePlatformDefaultWidth = !full,
                dismissOnClickOutside = !full && screen.swipeToDismiss && current.closable,
                decorFitsSystemWindows = false,
            ),
        ) {
            Box(if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
                page(if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                if (full && current.closable) {
                    CloseButton(
                        onClick = { up.close(ScreenCloseHow.CLOSE_BUTTON) },
                        modifier = Modifier.align(closeCorner).windowInsetsPadding(WindowInsets.safeDrawing).padding(6.dp),
                    )
                }
            }
        }
    }
}

private const val OVERLAY_SLIDE_MILLIS = 250

@Composable
public fun RemoteScreenVisible(
    screens: RemoteScreens,
    placement: String,
    facts: Map<String, JsonPrimitive> = emptyMap(),
    source: String = placement,
) {
    LaunchedEffect(screens, placement, facts, source) { screens.visible(placement, facts, source) }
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
        run.onGone = { gone = true }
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

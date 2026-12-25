package com.appgrowstack.campaign.android

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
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
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.appgrowstack.campaign.CampaignValue
import com.appgrowstack.campaign.RemoteScreenClose
import com.appgrowstack.campaign.RemoteScreenCloseHow
import com.appgrowstack.campaign.RemoteScreenHost
import com.appgrowstack.campaign.RemoteScreenPage
import com.appgrowstack.campaign.RemoteScreenRun
import com.appgrowstack.campaign.RemoteScreenShowing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
private fun safeArea(): RemoteScreenPage.Insets {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val insets = WindowInsets.safeDrawing
    return with(density) {
        RemoteScreenPage.Insets(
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
public fun RemoteScreenHostView(screens: RemoteScreenHost, webViews: RemoteScreenWebViews) {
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
private fun PresentedScreen(screens: RemoteScreenHost, current: RemoteScreenShowing) {
    val up = current.run
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { up.backgrounded() }
    var revealed by remember(current) { mutableStateOf(up.isReady) }
    val web = up.surface as RemoteScreenWebView
    val screen = up.plan.screen
    val closeCorner = if (screens.closeCorner(up.plan) == RemoteScreenClose.Corner.TOP_LEFT) AbsoluteAlignment.TopLeft else AbsoluteAlignment.TopRight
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
        ModalBottomSheet(onDismissRequest = { if (current.closable) up.close(RemoteScreenCloseHow.SWIPE) }, sheetState = state) {
            Box(if (tall) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
                page(if (tall) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                if (tall && current.closable) {
                    CloseButton(
                        onClick = { up.close(RemoteScreenCloseHow.CLOSE_BUTTON) },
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
            onDismissRequest = { if (current.closable) up.close(RemoteScreenCloseHow.SWIPE) },
            properties = DialogProperties(
                dismissOnBackPress = current.closable,
                usePlatformDefaultWidth = !full,
                dismissOnClickOutside = !full && screen.swipeToDismiss && current.closable,
                decorFitsSystemWindows = false,
            ),
        ) {
            if (full) SystemBarIcons()
            Box(if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
                page(if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                if (full && current.closable) {
                    CloseButton(
                        onClick = { up.close(RemoteScreenCloseHow.CLOSE_BUTTON) },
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
    screens: RemoteScreenHost,
    placement: String,
    source: String? = null,
    facts: Map<String, CampaignValue> = emptyMap(),
) {
    LaunchedEffect(screens, placement, source, facts) { screens.whileVisible(placement, source, facts) }
}

@Composable
public fun RemoteScreenSlot(
    screens: RemoteScreenHost,
    webViews: RemoteScreenWebViews,
    placement: String,
    modifier: Modifier = Modifier,
    facts: Map<String, CampaignValue> = emptyMap(),
    heightRange: ClosedFloatingPointRange<Double> = 64.0..160.0,
) {
    var up by remember(placement) { mutableStateOf<RemoteScreenRun?>(null) }
    var width by remember(placement) { mutableIntStateOf(0) }
    val latestFacts by rememberUpdatedState(facts)
    val textZoom = textZoom(LocalConfiguration.current.fontScale)
    val latestTextZoom by rememberUpdatedState(textZoom)
    val density = LocalDensity.current

    LaunchedEffect(screens, placement) {
        snapshotFlow { width }.first { it > 0 }
        var isFirst = true
        screens.whileInline(
            placement,
            heightRange,
            textScale = { latestTextZoom / 100.0 },
            facts = {
                if (!isFirst) withFrameNanos {}
                isFirst = false
                latestFacts
            },
            factChanges = snapshotFlow { latestFacts },
            surface = { plan ->
                val tallest = plan.screen.inlineHeight(heightRange, latestTextZoom / 100.0).endInclusive
                webViews.take(plan.screen.kind, RemoteScreenPage.Insets(), width, with(density) { tallest.toFloat().dp.roundToPx() }).apply {
                    fitContent()
                    if (plan.screen.surface != null) zoomText(latestTextZoom)
                }
            },
            show = { up = it },
        )
    }

    val shown = up
    Box(
        Modifier
            .collapsedUntil(shown != null)
            .then(modifier)
            .fillMaxWidth()
            .onSizeChanged { width = it.width },
    ) {
        if (shown != null) {
            val web = shown.surface as RemoteScreenWebView
            val screen = shown.plan.screen
            val height = (web.contentHeight ?: shown.height ?: heightRange.start).coerceIn(screen.inlineHeight(heightRange, textZoom / 100.0)).toFloat().dp
            if (screen.surface != null) SideEffect { web.zoomText(textZoom) }
            key(shown) {
                val slotHeight by animateDpAsState(height, tween(300))
                Box(Modifier.fillMaxWidth().height(slotHeight).clipToBounds()) {
                    AndroidView(factory = { web.detach(); web.view }, modifier = Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).height(height))
                }
            }
        }
    }
}

private fun Modifier.collapsedUntil(shown: Boolean): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    if (shown) layout(placeable.width, placeable.height) { placeable.place(0, 0) } else layout(placeable.width, 0) {}
}

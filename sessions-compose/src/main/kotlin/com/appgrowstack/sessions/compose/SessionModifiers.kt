package com.appgrowstack.sessions.compose

import android.view.View
import android.view.Window
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.appgrowstack.sessions.AppSessions
import com.appgrowstack.sessions.SessionMarkBoard
import com.appgrowstack.sessions.SessionViewMarkKind
import com.appgrowstack.sessions.SessionRect
import com.appgrowstack.sessions.SessionRules
import com.appgrowstack.sessions.columnScroll
import com.appgrowstack.sessions.listScroll
import java.util.UUID

public object SessionMarks {
    internal val board = SessionMarkBoard<View>()

    public fun target(window: Window, x: Float, y: Float): String? {
        val root = window.peekDecorView() ?: return null
        return board.target(root, x.toDouble(), y.toDouble())
    }

    public fun masks(window: Window): List<SessionRect> {
        val root = window.peekDecorView() ?: return emptyList()
        return board.masks(root)
    }
}

private val LocalSessionLayers = compositionLocalOf<List<String>> { emptyList() }

private fun Modifier.sessionMark(kind: SessionViewMarkKind, layers: List<String>? = null): Modifier = composed {
    val key = remember { Any() }
    val order = remember { SessionMarks.board.nextOrder() }
    val view = LocalView.current
    val path = layers ?: LocalSessionLayers.current
    DisposableEffect(key) { onDispose { SessionMarks.board.remove(key) } }
    onGloballyPositioned { coordinates ->
        val b = coordinates.boundsInWindow()
        val bounds = SessionRect(b.left.toDouble(), b.top.toDouble(), b.width.toDouble(), b.height.toDouble())
        SessionMarks.board.put(key, SessionMarkBoard.Placed(kind, view.rootView, bounds, path, order))
    }
}

public fun Modifier.sessionTarget(name: String): Modifier = sessionMark(SessionViewMarkKind.Target(name))

@Composable
public fun SessionLayer(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val id = remember { UUID.randomUUID().toString() }
    val layers = LocalSessionLayers.current + id
    Box(modifier.sessionMark(SessionViewMarkKind.Layer, layers)) {
        CompositionLocalProvider(LocalSessionLayers provides layers) { content() }
    }
}

public fun Modifier.sessionMask(): Modifier = sessionMark(SessionViewMarkKind.Mask)

public fun Modifier.sessionNoCapture(): Modifier = composed {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val hold = AppSessions.current?.holdNoCapture() ?: return@DisposableEffect onDispose {}
        val observer = object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                when (event) {
                    Lifecycle.Event.ON_RESUME -> hold.ownerResumed()
                    Lifecycle.Event.ON_DESTROY -> hold.ownerDestroyed()
                    else -> Unit
                }
                if (hold.ended) source.lifecycle.removeObserver(this)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            hold.left(ownerResumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            if (hold.ended) owner.lifecycle.removeObserver(observer)
        }
    }
    this
}

public fun Modifier.sessionScroll(state: ScrollState, name: String): Modifier = composed {
    val viewport = remember { IntArray(1) }
    LaunchedEffect(state, name) {
        snapshotFlow { state.value to state.maxValue }.collect { (value, max) ->
            SessionRules.columnScroll(value, max, viewport[0])?.let { AppSessions.current?.scroll(it, name) }
        }
    }
    onSizeChanged { viewport[0] = it.height }
}

public fun Modifier.sessionScroll(state: LazyListState, name: String): Modifier = composed {
    LaunchedEffect(state, name) {
        snapshotFlow { state.layoutInfo.let { Triple(it.visibleItemsInfo.firstOrNull()?.index, it.visibleItemsInfo.lastOrNull()?.index, it.totalItemsCount) } }
            .collect { (first, last, total) ->
                SessionRules.listScroll(first, last, total)?.let { AppSessions.current?.scroll(it, name) }
            }
    }
    this
}

package com.appgrowstack.action.compose

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.appgrowstack.action.ActionButtonState
import com.appgrowstack.action.AppAction
import com.appgrowstack.action.ActionReason
import kotlinx.coroutines.launch

public val DefaultActionReasonStyle: TextStyle = TextStyle(fontSize = 13.sp, color = Color(0xFF6B6B6B))

@Composable
public fun ActionButton(
    action: AppAction,
    message: (ActionReason) -> String,
    modifier: Modifier = Modifier,
    horizontalAlignment: Alignment.Horizontal = Alignment.CenterHorizontally,
    reasonStyle: TextStyle = DefaultActionReasonStyle,
    content: @Composable (ActionButtonState) -> Unit,
) {
    val running by action.running.collectAsState()
    val lastResult by action.lastResult.collectAsState()
    val state = ActionButtonState(action.readiness(), running, lastResult)
    val scope = rememberCoroutineScope()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = horizontalAlignment) {
        Box(
            Modifier
                .clickable(enabled = !running, role = Role.Button) { scope.launch { action.run() } }
                .testTag("action.${action.id.code}"),
        ) {
            content(state)
        }
        state.shownReason?.let { reason ->
            BasicText(message(reason), Modifier.testTag("action.${action.id.code}.reason"), style = reasonStyle)
        }
    }
}

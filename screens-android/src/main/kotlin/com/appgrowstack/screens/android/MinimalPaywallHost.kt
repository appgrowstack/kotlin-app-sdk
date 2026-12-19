package com.appgrowstack.screens.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.appgrowstack.screens.MinimalPaywall
import com.appgrowstack.screens.Paywall
import kotlinx.coroutines.launch

public data class MinimalPaywallText(
    val restore: String = "Restore purchases",
    val terms: String = "Terms of Use",
    val privacy: String = "Privacy Policy",
)

@Composable
public fun MinimalPaywallHost(paywall: Paywall, appName: String, text: MinimalPaywallText = MinimalPaywallText()) {
    val minimal by paywall.minimal.collectAsState()
    val shown = minimal ?: return
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MinimalPaywallContent(shown, appName, text)
    }
}

@Composable
private fun MinimalPaywallContent(minimal: MinimalPaywall, appName: String, text: MinimalPaywallText) {
    val busy by minimal.busy.collectAsState()
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(appName, style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            for (product in minimal.products) {
                Button(
                    onClick = { scope.launch { minimal.purchase(product.packageId) } },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("${product.price} / ${product.period}")
                }
            }
            TextButton(onClick = { scope.launch { minimal.restore() } }, enabled = !busy) { Text(text.restore) }
            minimal.legal?.let { legal ->
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    TextButton(onClick = { links.openUri(legal.terms) }) { Text(text.terms) }
                    TextButton(onClick = { links.openUri(legal.privacy) }) { Text(text.privacy) }
                }
            }
        }
    }
}

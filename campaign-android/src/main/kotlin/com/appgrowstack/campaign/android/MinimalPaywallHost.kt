package com.appgrowstack.campaign.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import com.appgrowstack.campaign.MinimalPaywallModel
import com.appgrowstack.campaign.Paywall
import kotlinx.coroutines.launch
import java.util.Locale

public data class MinimalPaywallText(
    val restore: String = "Restore purchases",
    val terms: String = "Terms of Use",
    val privacy: String = "Privacy Policy",
    val close: String = "Close",
) {
    public companion object {
        public val ENGLISH: MinimalPaywallText = MinimalPaywallText()
        public val JAPANESE: MinimalPaywallText = MinimalPaywallText("購入を復元", "利用規約", "プライバシーポリシー", "閉じる")

        public fun preferred(locale: Locale = Locale.getDefault()): MinimalPaywallText =
            if (locale.language == "ja") JAPANESE else ENGLISH
    }
}

@Composable
public fun MinimalPaywallHost(paywall: Paywall, appName: String, text: MinimalPaywallText = MinimalPaywallText()) {
    val minimal by paywall.minimal.collectAsState()
    val shown = minimal ?: return
    Dialog(
        onDismissRequest = shown::close,
        properties = DialogProperties(dismissOnBackPress = shown.closable, dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MinimalPaywallContent(shown, appName, text)
    }
}

@Composable
private fun MinimalPaywallContent(minimal: MinimalPaywallModel, appName: String, text: MinimalPaywallText) {
    val busy by minimal.busy.collectAsState()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            MinimalPaywallBody(minimal, busy, appName, text)
            if (minimal.closable) {
                CloseButton(
                    onClick = minimal::close,
                    label = text.close,
                    modifier = Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.safeDrawing).padding(6.dp),
                )
            }
        }
    }
}

@Composable
private fun MinimalPaywallBody(minimal: MinimalPaywallModel, busy: Boolean, appName: String, text: MinimalPaywallText) {
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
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

package com.appgrowstack.campaign.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.appgrowstack.campaign.CampaignLegal
import com.appgrowstack.campaign.MinimalPaywallModel
import com.appgrowstack.campaign.Paywall
import kotlinx.coroutines.launch
import java.util.Locale

public data class MinimalPaywallText(
    val restore: String = "Restore purchases",
    val terms: String = "Terms of Use",
    val privacy: String = "Privacy Policy",
    val close: String = "Close",
    val annualPlan: String = "Yearly plan",
    val monthlyPlan: String = "Monthly plan",
    val weeklyPlan: String = "Weekly plan",
    val lifetimePlan: String = "Lifetime",
    val passPlan: String = "Pass",
    val pricePerPeriod: String = "{price} / {period}",
    val freeIntro: String = "First {period}: free. Then {price}.",
    val paidIntro: String = "First {period}: {intro}. Then {price}.",
    val secondIntro: String = "{intro} for {period}, then {price}",
    val installments: String = "{count} payments, {total} in total.",
    val oneTime: String = "One-time purchase.",
    val dueToday: String = "Due today: {price}",
    val renewal: String = "Subscriptions renew automatically until you cancel. To stop the next renewal, cancel before the current period ends: " +
        "open the Google Play app, tap your profile icon, then tap Payments & subscriptions and Subscriptions.",
    val periods: MinimalPaywallPeriodText = MinimalPaywallPeriodText(),
) {
    public companion object {
        public val ENGLISH: MinimalPaywallText = MinimalPaywallText()
        public val JAPANESE: MinimalPaywallText = MinimalPaywallText(
            restore = "購入を復元", terms = "利用規約", privacy = "プライバシーポリシー", close = "閉じる",
            annualPlan = "年額プラン", monthlyPlan = "月額プラン", weeklyPlan = "週額プラン", lifetimePlan = "買い切り", passPlan = "パス",
            freeIntro = "最初の{period}は無料、その後は{price}", paidIntro = "最初の{period}は{intro}、その後は{price}",
            secondIntro = "{intro}（{period}）、次に{price}",
            installments = "{count}回払い、合計{total}", oneTime = "1回だけのお支払い", dueToday = "今日のお支払い：{price}",
            renewal = "定期購入は、解約するまで自動で更新されます。次の更新を止めるには、今の期間が終わる前に解約してください。" +
                "解約は、Google Playアプリで右上のアイコンをタップし、「お支払いと定期購入」から「定期購入」を開くとできます。",
            periods = MinimalPaywallPeriodText("1日", "{count}日", "1週間", "{count}週間", "1か月", "{count}か月", "1年", "{count}年"),
        )

        public fun preferred(locale: Locale = Locale.getDefault()): MinimalPaywallText =
            if (locale.language == "ja") JAPANESE else ENGLISH
    }
}

public data class MinimalPaywallPeriodText(
    val day: String = "1 day",
    val days: String = "{count} days",
    val week: String = "1 week",
    val weeks: String = "{count} weeks",
    val month: String = "1 month",
    val months: String = "{count} months",
    val year: String = "1 year",
    val years: String = "{count} years",
)

@Composable
public fun MinimalPaywallHost(paywall: Paywall, appName: String, text: MinimalPaywallText = MinimalPaywallText.preferred()) {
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
    val scope = rememberCoroutineScope()
    val plans = remember(minimal, text) { minimal.packages.map { MinimalPaywallPlan.of(it, text) } }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            MinimalPaywallBody(
                appName, plans, minimal.legal, text, busy,
                purchase = { id -> scope.launch { minimal.purchase(id) } },
                restore = { scope.launch { minimal.restore() } },
            )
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
internal fun MinimalPaywallBody(
    appName: String,
    plans: List<MinimalPaywallPlan>,
    legal: CampaignLegal?,
    text: MinimalPaywallText,
    busy: Boolean,
    purchase: (String) -> Unit,
    restore: () -> Unit,
) {
    val links = LocalUriHandler.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(appName, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        for (plan in plans) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Button(
                    onClick = { purchase(plan.packageId) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(plan.name, Modifier.padding(end = 8.dp))
                        Text(plan.price, fontWeight = FontWeight.Bold)
                    }
                }
                for (detail in plan.details) Note(detail)
            }
        }
        if (plans.any { it.renews }) Note(text.renewal)
        TextButton(onClick = restore, enabled = !busy) { Text(text.restore) }
        if (legal != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)) {
                TextButton(onClick = { links.openUri(legal.terms) }) { Text(text.terms) }
                TextButton(onClick = { links.openUri(legal.privacy) }) { Text(text.privacy) }
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

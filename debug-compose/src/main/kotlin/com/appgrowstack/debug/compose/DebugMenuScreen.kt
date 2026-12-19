package com.appgrowstack.debug.compose

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.appgrowstack.debug.DebugClock
import com.appgrowstack.debug.DebugClockOp
import com.appgrowstack.debug.DebugEntitlementKind
import com.appgrowstack.debug.DebugEntitlementOverride
import com.appgrowstack.debug.DebugItem
import com.appgrowstack.debug.DebugItems
import com.appgrowstack.debug.DebugMenu
import com.appgrowstack.debug.DebugSource
import com.appgrowstack.debug.DebugText
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.time.LocalDateTime
import java.time.ZoneId

@Composable
public fun DebugMenuScreen(debug: DebugMenu, text: DebugText = remember { DebugText.of() }) {
    val overrides by debug.overrides.collectAsState()
    val visibility by debug.visibility.collectAsState()
    var version by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val act: (suspend () -> Unit) -> Unit = { block -> scope.launch { block(); version += 1 } }
    val items = remember(overrides, visibility, version) { debug.items }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Debug", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = debug::close, modifier = Modifier.testTag("debug.close")) { Text(text.close) }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(items, key = { it.id }) { item ->
                Column(Modifier.fillMaxWidth().testTag(item.id).padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(text.title(item.id, debug.resets, debug.scenarios), style = MaterialTheme.typography.titleSmall)
                    DebugItemContent(debug, item, text, version, act)
                }
                HorizontalDivider()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DebugItemContent(debug: DebugMenu, item: DebugItem, text: DebugText, version: Int, act: (suspend () -> Unit) -> Unit) {
    val host = debug.host
    val overrides = debug.overrides.collectAsState().value
    val context = LocalContext.current
    when {
        item.id == DebugItems.BOARD_STATE -> {
            val state = remember(version) { host.state() }
            Lines(
                "build" to "${debug.visibility.value.build.wire} / ${state.reason.wire}",
                "sdk" to host.sdk,
                "app" to "${state.appVersion} (${state.build})",
                "install_id" to state.installId,
                "person_id" to (state.personId ?: "-"),
                "device" to (state.device ?: "-"),
                "marks" to host.marks().filter { it.startsWith("internal_") }.joinToString(),
                "segments" to state.segments.sorted().joinToString(),
                "price_tier" to (state.priceTier ?: "-"),
                "clock" to text.clock(debug.effective.clockOffsetS),
                "source" to (debug.effective.source?.wire ?: "production"),
                text.unknownScenario to (debug.unknownScenario ?: "-"),
            )
        }
        item.id == DebugItems.BOARD_ENTITLEMENT -> {
            val e = remember(version) { host.entitlement() }
            Text(if (e.isPremium) "Premium · ${e.source}" else "${text.free} · ${e.source}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Lines(
                "state" to e.state, "product_id" to (e.productId ?: "-"), "plan" to (e.plan ?: "-"),
                "expires_at" to (e.expiresAt?.toString() ?: "-"), "will_renew" to (e.willRenew?.toString() ?: "-"),
                "checked_at" to (e.checkedAt?.toString() ?: "-"), "cached_at" to (e.cachedAt?.toString() ?: "-"),
                "store" to (e.storeProductId ?: "-"),
                "grant" to (e.grant?.let { "${it.kind} · ${it.reason} · ${it.until ?: "-"} · ${it.by ?: "-"}" } ?: "-"),
            )
            OutlinedButton(onClick = { act { debug.refresh() } }) { Text(text.refresh) }
        }
        item.id == DebugItems.BOARD_SET -> {
            val set = remember(version) { host.campaigns()?.set() }
            if (set == null) Text(text.none) else Lines(
                "version" to set.version.toString(), "source" to set.source.wire, "fetched_at" to (set.fetchedAt?.toString() ?: "-"),
                "etag" to (set.etag ?: "-"), "publication" to set.publication.wire,
            )
            OutlinedButton(onClick = { act { host.campaigns()?.refresh() } }) { Text(text.refresh) }
        }
        item.id == DebugItems.BOARD_CAMPAIGNS -> remember(version) { host.campaigns()?.campaigns().orEmpty() }.forEach { row ->
            Mono("${row.id} · ${row.type} · ${row.status}${row.paywall?.let { " · $it" } ?: ""}${row.lastOutcome?.let { " · $it" } ?: ""}${row.stoppedAt?.let { " @ $it" } ?: ""}")
        }
        item.id == DebugItems.BOARD_TRACES -> remember(version) { host.campaigns()?.traces().orEmpty() }.forEach { Trace(it) }
        item.id == DebugItems.BOARD_EXPLAIN -> {
            var trigger by remember { mutableStateOf("") }
            var results by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
            val placements = remember(version) { host.campaigns()?.placements().orEmpty() }
            Choices(placements, trigger) { trigger = it }
            OutlinedTextField(trigger, { trigger = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { act { results = host.campaigns()?.explain(trigger).orEmpty() } }, enabled = trigger.isNotBlank()) { Text(text.apply) }
            results.forEach { Trace(it) }
        }
        item.id == DebugItems.BOARD_EVENTS -> remember(version) { debug.events.events }.forEach { event ->
            Mono("${if (event.debug) "● " else ""}${event.name} ${java.time.Instant.ofEpochMilli(event.atMs)} ${event.props}")
        }
        item.id == DebugItems.BOARD_SESSIONS -> host.sessions()?.let { sessions ->
            val s = remember(version) { sessions.state() }
            Lines("session_id" to (s.sessionId ?: "-"), "recording" to s.recording, "pending" to "${s.pendingBytes} B", "last_sent_at" to (s.lastSentAt?.toString() ?: "-"))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { act { sessions.send() } }) { Text(text.sendNow) }
                s.liveUrl?.let { url -> OutlinedButton(onClick = { copy(context, url) }) { Text(text.copy) } }
            }
        }
        item.id == DebugItems.BOARD_OFFERS -> remember(version) { host.offers()?.offers().orEmpty() }.forEach { offer ->
            Mono("${offer.id} · ${offer.state} · ${offer.startsAt ?: "-"} → ${offer.endsAt} · ${if (offer.synced) "synced" else "not synced"}")
        }
        item.id == DebugItems.EXPORT -> OutlinedButton(onClick = { copy(context, debug.export()) }) { Text(text.copy) }
        item.id == DebugItems.INTERNAL_DEVICE -> {
            var on by remember(version) { mutableStateOf(host.internalDevice?.isOn ?: false) }
            Switch(checked = on, enabled = host.internalDevice != null, onCheckedChange = { on = it; debug.setInternalDevice(it) })
        }
        item.id == DebugItems.ENTITLEMENT_OVERRIDE -> {
            val current = overrides.entitlement
            val kinds = listOf<DebugEntitlementKind?>(null) + DebugEntitlementKind.entries
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                kinds.forEach { kind ->
                    FilterChip(
                        selected = current?.kind == kind,
                        onClick = { debug.overrideEntitlement(kind?.let { DebugEntitlementOverride(it, current?.productId ?: host.products().firstOrNull()) }) },
                        label = { Text(kindLabel(kind, text)) },
                        modifier = Modifier.testTag("${item.id}.${kind?.wire ?: "actual"}"),
                    )
                }
            }
            if (current != null && current.kind != DebugEntitlementKind.FREE) {
                Choices(host.products(), current.productId) { debug.overrideEntitlement(current.copy(productId = it)) }
            }
        }
        item.id == DebugItems.PURCHASE_SIMULATE -> Switch(checked = overrides.purchaseSimulation, onCheckedChange = { debug.simulatePurchases(it) })
        item.id == DebugItems.PRESENT_PLACEMENT -> Buttons(remember(version) { host.campaigns()?.placements().orEmpty() }) { act { debug.presentPlacement(it) } }
        item.id == DebugItems.PRESENT_CAMPAIGN -> remember(version) { host.campaigns()?.campaigns().orEmpty() }.forEach { row ->
            val steps = remember(row.id, version) { host.campaigns()?.steps(row.id).orEmpty() }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { act { debug.presentCampaign(row.id) } }) { Text(row.id) }
                steps.forEach { step -> TextButton(onClick = { act { debug.presentCampaign(row.id, step) } }) { Text(step) } }
            }
        }
        item.id == DebugItems.PRESENT_SCREEN -> {
            val placements = remember(version) { host.campaigns()?.placements().orEmpty() }
            var placement by remember { mutableStateOf(placements.firstOrNull()) }
            Choices(placements, placement) { placement = it }
            Buttons(remember(version) { host.campaigns()?.screens().orEmpty() }) { screen -> act { debug.presentScreen(screen, placement) } }
        }
        item.id == DebugItems.PRESENT_LINK -> {
            var url by remember { mutableStateOf("") }
            OutlinedTextField(url, { url = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { debug.presentLink(url.trim()) }, enabled = url.isNotBlank()) { Text(text.open) }
        }
        item.id == DebugItems.RESET_EVERYTHING -> Confirmed(text) { act { debug.resetEverything() } }
        item.id.startsWith(DebugItems.RESET_PREFIX) -> Confirmed(text) { act { debug.reset(item.id.removePrefix(DebugItems.RESET_PREFIX)) } }
        item.id == DebugItems.CLOCK_OFFSET -> {
            Text(text.clock(overrides.clockOffsetS))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DebugClock.STEPS.forEach { step ->
                    OutlinedButton(onClick = { debug.moveClock(DebugClockOp.Add(step)) }, modifier = Modifier.testTag("${item.id}.$step")) { Text(text.clock(step)) }
                }
                OutlinedButton(onClick = { debug.moveClock(DebugClockOp.Reset) }) { Text(text.reset) }
            }
            var at by remember { mutableStateOf("") }
            OutlinedTextField(at, { at = it }, singleLine = true, placeholder = { Text("2027-01-01T09:00") }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(
                onClick = {
                    runCatching { LocalDateTime.parse(at.trim()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }
                        .getOrNull()?.let { debug.moveClock(DebugClockOp.SetAt(it)) }
                },
                enabled = at.isNotBlank(),
            ) { Text(text.apply) }
        }
        item.id == DebugItems.EXPERIMENT_PIN -> remember(version) { host.campaigns()?.experiments().orEmpty() }.forEach { (experiment, variants) ->
            Text(experiment, style = MaterialTheme.typography.labelMedium)
            Choices(listOf("") + variants, overrides.experiments[experiment] ?: "", label = { it.ifEmpty { text.actual } }) {
                debug.pinExperiment(experiment, it.ifEmpty { null })
            }
        }
        item.id == DebugItems.OFFERS_CLEAR -> Confirmed(text) { act { debug.clearOffers() } }
        item.id == DebugItems.SOURCE -> {
            var url by remember { mutableStateOf((overrides.source as? DebugSource.Local)?.url ?: "http://10.0.2.2:8787") }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(overrides.source == null, { act { debug.switchSource(null) } }, { Text(text.production) })
                FilterChip(overrides.source == DebugSource.Staging, { act { debug.switchSource(DebugSource.Staging) } }, { Text(text.staging) })
                FilterChip(overrides.source is DebugSource.Local, { act { debug.switchSource(DebugSource.Local(url.trim())) } }, { Text(text.local) })
            }
            OutlinedTextField(url, { url = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        item.id.startsWith(DebugItems.SCENARIO_PREFIX) -> OutlinedButton(onClick = { act { debug.applyScenario(item.id.removePrefix(DebugItems.SCENARIO_PREFIX)) } }) {
            Text(text.apply)
        }
    }
}

@Composable
private fun Lines(vararg lines: Pair<String, String>) {
    lines.forEach { (name, value) -> Mono("$name: $value") }
}

@Composable
private fun Mono(line: String) {
    Text(line, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Trace(trace: JsonObject) {
    var expanded by remember { mutableStateOf(false) }
    val summary = listOfNotNull(trace["campaign"], trace["outcome"]).joinToString(" · ") { it.toString().trim('"') }
    Text(
        if (expanded) trace.toString() else summary.ifEmpty { trace.toString().take(80) },
        fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.clickable { expanded = !expanded },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choices(options: List<String>, selected: String?, label: (String) -> String = { it }, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option -> FilterChip(selected = option == selected, onClick = { onPick(option) }, label = { Text(label(option)) }) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Buttons(options: List<String>, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option -> OutlinedButton(onClick = { onPick(option) }) { Text(option) } }
    }
}

@Composable
private fun Confirmed(text: DebugText, onConfirm: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    Button(onClick = { asking = true }) { Text(text.confirm) }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            text = { Text(text.confirmReset) },
            confirmButton = { TextButton(onClick = { asking = false; onConfirm() }) { Text(text.confirm) } },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(text.cancel) } },
        )
    }
}

private fun kindLabel(kind: DebugEntitlementKind?, text: DebugText): String = when (kind) {
    null -> text.actual
    DebugEntitlementKind.PREMIUM -> text.premium
    DebugEntitlementKind.FREE -> text.free
    DebugEntitlementKind.EXPIRED -> text.expired
}

private fun copy(context: Context, value: String) {
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText("debug", value))
}


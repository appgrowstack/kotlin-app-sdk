package com.appgrowstack.debug.compose

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AccountBox
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.appgrowstack.debug.DebugReset
import com.appgrowstack.debug.DebugSection
import com.appgrowstack.debug.DebugSource
import com.appgrowstack.debug.DebugText
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.time.LocalDateTime
import java.time.ZoneId

private typealias Act = (suspend () -> Unit) -> Unit

@Composable
public fun DebugMenuScreen(debug: DebugMenu, text: DebugText = remember { DebugText.of() }) {
    val overrides by debug.overrides.collectAsState()
    val visibility by debug.visibility.collectAsState()
    var version by remember { mutableIntStateOf(0) }
    var page by remember { mutableStateOf<DebugItem?>(null) }
    val scope = rememberCoroutineScope()
    val act: Act = { block -> scope.launch { block(); version += 1 } }
    val items = remember(overrides, visibility, version) { debug.items }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val shown = page
            if (shown != null) {
                IconButton(onClick = { page = null }, modifier = Modifier.testTag("debug.back")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = text.back)
                }
            }
            Text(
                shown?.let { text.title(it.id, debug.resets, debug.scenarios) } ?: text.menuTitle,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f).padding(start = if (shown == null) 12.dp else 0.dp),
            )
            TextButton(onClick = debug::close, modifier = Modifier.testTag("debug.close")) { Text(text.close) }
        }
        val shown = page
        if (shown == null) {
            MenuList(debug, items, text, version, act) { page = it }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("${shown.id}.page")) {
                DebugPage(debug, shown, text, version, act)
            }
        }
    }
}

@Composable
private fun MenuList(debug: DebugMenu, items: List<DebugItem>, text: DebugText, version: Int, act: Act, open: (DebugItem) -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        item(key = "debug.summary") {
            val changed = debug.isChanged
            Row(
                Modifier.fillMaxWidth().testTag("debug.summary").padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconTile(if (changed) DebugIcon(Icons.Filled.Build, ORANGE) else DebugIcon(Icons.Filled.CheckCircle, GREEN))
                Text(debug.summary(text), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp))
            }
        }
        DebugSection.entries.forEach { section ->
            val inSection = items.filter { it.section == section }
            if (inSection.isEmpty()) return@forEach
            item(key = "section.${section.name}") {
                Text(
                    text.section(section),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp),
                )
            }
            items(inSection, key = { it.id }) { item -> ItemRow(debug, item, text, version, act, open) }
        }
    }
}

@Composable
private fun ItemRow(debug: DebugMenu, item: DebugItem, text: DebugText, version: Int, act: Act, open: (DebugItem) -> Unit) {
    val host = debug.host
    val overrides = debug.overrides.collectAsState().value
    val context = LocalContext.current
    val title = text.title(item.id, debug.resets, debug.scenarios)
    val icon = DebugIcon.of(item)
    when {
        item.id == DebugItems.ENTITLEMENT_OVERRIDE -> {
            val current = overrides.entitlement
            val kinds = listOf<DebugEntitlementKind?>(null) + DebugEntitlementKind.entries
            Picker(item.id, icon, title, text.entitlement(current?.kind), kinds.map { (it?.wire ?: "actual") to text.entitlement(it) }) { wire ->
                val kind = DebugEntitlementKind.of(wire)
                debug.overrideEntitlement(kind?.let { DebugEntitlementOverride(it, current?.productId ?: host.products().firstOrNull()) })
            }
            val products = host.products()
            if (current != null && current.kind != DebugEntitlementKind.FREE && products.isNotEmpty()) {
                Picker("debug.entitlement.product", DebugIcon(Icons.Filled.Check, ORANGE), text.product, current.productId ?: text.none,
                    products.map { it to it }) { debug.overrideEntitlement(current.copy(productId = it)) }
            }
        }
        item.id == DebugItems.PURCHASE_SIMULATE -> MenuRow(item.id, icon, title, onClick = { debug.simulatePurchases(!overrides.purchaseSimulation) }) {
            Switch(checked = overrides.purchaseSimulation, onCheckedChange = { debug.simulatePurchases(it) })
        }
        item.id == DebugItems.INTERNAL_DEVICE -> {
            var on by remember(version) { mutableStateOf(host.internalDevice?.isOn ?: false) }
            MenuRow(item.id, icon, title, onClick = { if (host.internalDevice != null) { on = !on; debug.setInternalDevice(on) } }) {
                Switch(checked = on, enabled = host.internalDevice != null, onCheckedChange = { on = it; debug.setInternalDevice(it) })
            }
        }
        item.id == DebugItems.EXPORT -> {
            var copied by remember { mutableStateOf(false) }
            MenuRow(item.id, icon, title, onClick = { copy(context, debug.export()); copied = true }) {
                if (copied) Text(text.copied, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item.id == DebugItems.RESET_EVERYTHING -> Erase(item.id, icon, title, text, red = true) { act { debug.resetEverything() } }
        item.id == DebugItems.OFFERS_CLEAR -> Erase(item.id, icon, title, text, red = false) { act { debug.clearOffers() } }
        item.id.startsWith(DebugItems.RESET_PREFIX) -> {
            val id = item.id.removePrefix(DebugItems.RESET_PREFIX)
            Erase(item.id, icon, title, text, red = false, enabled = id != DebugReset.OVERRIDES || overrides.isActive) {
                act { debug.reset(id) }
            }
        }
        item.id.startsWith(DebugItems.SCENARIO_PREFIX) -> MenuRow(item.id, icon, title, onClick = {
            act { debug.applyScenario(item.id.removePrefix(DebugItems.SCENARIO_PREFIX)) }
        })
        item.id == DebugItems.CLOCK_OFFSET -> MenuRow(item.id, icon, title, value = text.clock(overrides.clockOffsetS), chevron = true, onClick = { open(item) })
        item.id == DebugItems.SOURCE -> MenuRow(item.id, icon, title, value = text.source(overrides.source), chevron = true, onClick = { open(item) })
        else -> MenuRow(item.id, icon, title, chevron = true, onClick = { open(item) })
    }
}

@Composable
private fun MenuRow(
    tag: String,
    icon: DebugIcon,
    title: String,
    value: String? = null,
    chevron: Boolean = false,
    color: Color = Color.Unspecified,
    enabled: Boolean = true,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(tag).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTile(icon)
        Text(
            title,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) color else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            modifier = Modifier.weight(1f).padding(start = 16.dp),
        )
        value?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp)) }
        trailing()
        if (chevron) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Picker(tag: String, icon: DebugIcon, title: String, value: String, options: List<Pair<String, String>>, onPick: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        MenuRow(tag, icon, title, value = value, onClick = { expanded = true }) {
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (key, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; onPick(key) }, modifier = Modifier.testTag("$tag.$key"))
            }
        }
    }
}

@Composable
private fun Erase(tag: String, icon: DebugIcon, title: String, text: DebugText, red: Boolean, enabled: Boolean = true, onConfirm: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    MenuRow(tag, icon, title, color = if (red) MaterialTheme.colorScheme.error else Color.Unspecified, enabled = enabled, onClick = { asking = true })
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(title) },
            text = { Text(text.cannotUndo) },
            confirmButton = { TextButton(onClick = { asking = false; onConfirm() }, modifier = Modifier.testTag("$tag.confirm")) { Text(text.confirm) } },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(text.cancel) } },
        )
    }
}

@Composable
private fun IconTile(icon: DebugIcon) {
    Box(Modifier.size(32.dp).background(icon.color, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
        Icon(icon.vector, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
    }
}

private data class DebugIcon(val vector: ImageVector, val color: Color) {
    companion object {
        fun of(item: DebugItem): DebugIcon = when {
            item.id == DebugItems.ENTITLEMENT_OVERRIDE -> DebugIcon(Icons.Filled.Star, ORANGE)
            item.id == DebugItems.CLOCK_OFFSET -> DebugIcon(Icons.Filled.DateRange, RED)
            item.id == DebugItems.PURCHASE_SIMULATE -> DebugIcon(Icons.Filled.ShoppingCart, GREEN)
            item.id == DebugItems.EXPERIMENT_PIN -> DebugIcon(Icons.Filled.Edit, PURPLE)
            item.id == DebugItems.PRESENT_PLACEMENT -> DebugIcon(Icons.Filled.Place, INDIGO)
            item.id == DebugItems.PRESENT_SCREEN -> DebugIcon(Icons.Filled.AccountBox, TEAL)
            item.id == DebugItems.PRESENT_CAMPAIGN -> DebugIcon(Icons.Filled.Notifications, PINK)
            item.id == DebugItems.PRESENT_LINK -> DebugIcon(Icons.AutoMirrored.Filled.ExitToApp, BLUE)
            item.id == DebugItems.reset(DebugReset.ONBOARDING) -> DebugIcon(Icons.Filled.Refresh, BLUE)
            item.id == DebugItems.reset(DebugReset.OVERRIDES) -> DebugIcon(Icons.AutoMirrored.Filled.ArrowBack, GRAY)
            item.id == DebugItems.RESET_EVERYTHING -> DebugIcon(Icons.Filled.Warning, RED)
            item.id == DebugItems.OFFERS_CLEAR || item.id.startsWith(DebugItems.RESET_PREFIX) -> DebugIcon(Icons.Filled.Delete, RED)
            item.id == DebugItems.INTERNAL_DEVICE -> DebugIcon(Icons.Filled.Person, GRAY)
            item.id == DebugItems.EXPORT -> DebugIcon(Icons.Filled.Share, GRAY)
            item.id == DebugItems.BOARD_ENTITLEMENT -> DebugIcon(Icons.Filled.Star, ORANGE)
            item.id == DebugItems.BOARD_TRACES -> DebugIcon(Icons.AutoMirrored.Filled.List, BLUE)
            item.id == DebugItems.BOARD_EXPLAIN -> DebugIcon(Icons.Filled.Search, INDIGO)
            item.id == DebugItems.BOARD_EVENTS -> DebugIcon(Icons.AutoMirrored.Filled.Send, GREEN)
            item.id == DebugItems.BOARD_CAMPAIGNS -> DebugIcon(Icons.Filled.Notifications, PINK)
            item.id == DebugItems.BOARD_OFFERS -> DebugIcon(Icons.Filled.DateRange, YELLOW)
            item.id == DebugItems.BOARD_SET -> DebugIcon(Icons.Filled.CheckCircle, TEAL)
            item.id == DebugItems.BOARD_SESSIONS -> DebugIcon(Icons.Filled.PlayArrow, RED)
            item.id == DebugItems.SOURCE -> DebugIcon(Icons.Filled.Settings, GRAY)
            item.id.startsWith(DebugItems.SCENARIO_PREFIX) -> DebugIcon(Icons.Filled.Done, PURPLE)
            else -> DebugIcon(Icons.Filled.Info, GRAY)
        }
    }
}

private val ORANGE = Color(0xFFFF9500)
private val RED = Color(0xFFFF3B30)
private val GREEN = Color(0xFF34C759)
private val BLUE = Color(0xFF007AFF)
private val PURPLE = Color(0xFFAF52DE)
private val INDIGO = Color(0xFF5856D6)
private val TEAL = Color(0xFF30B0C7)
private val PINK = Color(0xFFFF2D55)
private val YELLOW = Color(0xFFFFCC00)
private val GRAY = Color(0xFF8E8E93)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DebugPage(debug: DebugMenu, item: DebugItem, text: DebugText, version: Int, act: Act) {
    val host = debug.host
    val overrides = debug.overrides.collectAsState().value
    val context = LocalContext.current
    when (item.id) {
        DebugItems.BOARD_STATE -> {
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
        DebugItems.BOARD_ENTITLEMENT -> {
            val e = remember(version) { host.entitlement() }
            Text(if (e.isPremium) "Premium · ${e.source}" else "${text.free} · ${e.source}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Lines(
                "state" to e.state, "product_id" to (e.productId ?: "-"), "plan" to (e.plan ?: "-"),
                "expires_at" to (e.expiresAt?.toString() ?: "-"), "will_renew" to (e.willRenew?.toString() ?: "-"),
                "checked_at" to (e.checkedAt?.toString() ?: "-"), "cached_at" to (e.cachedAt?.toString() ?: "-"),
                "store" to (e.storeProductId ?: "-"),
                "grant" to (e.grant?.let { "${it.kind} · ${it.reason} · ${it.until ?: "-"} · ${it.by ?: "-"}" } ?: "-"),
            )
            OutlinedButton(onClick = { act { debug.refresh() } }) { Text(text.reload) }
        }
        DebugItems.BOARD_SET -> {
            val set = remember(version) { host.campaigns()?.set() }
            if (set == null) Text(text.none) else Lines(
                "version" to set.version.toString(), "source" to set.source.wire, "fetched_at" to (set.fetchedAt?.toString() ?: "-"),
                "etag" to (set.etag ?: "-"), "publication" to set.publication.wire,
            )
            OutlinedButton(onClick = { act { host.campaigns()?.refresh() } }) { Text(text.reload) }
        }
        DebugItems.BOARD_CAMPAIGNS -> remember(version) { host.campaigns()?.campaigns().orEmpty() }.forEach { row ->
            Mono("${row.id} · ${row.type} · ${row.status}${row.paywall?.let { " · $it" } ?: ""}${row.lastOutcome?.let { " · $it" } ?: ""}${row.stoppedAt?.let { " @ $it" } ?: ""}")
        }
        DebugItems.BOARD_TRACES -> remember(version) { host.campaigns()?.traces().orEmpty() }.forEach { Trace(it) }
        DebugItems.BOARD_EXPLAIN -> {
            var trigger by remember { mutableStateOf("") }
            var results by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
            val placements = remember(version) { host.campaigns()?.placements().orEmpty() }
            Choices(placements, trigger) { trigger = it }
            OutlinedTextField(trigger, { trigger = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { act { results = host.campaigns()?.explain(trigger).orEmpty() } }, enabled = trigger.isNotBlank()) { Text(text.run) }
            results.forEach { Trace(it) }
        }
        DebugItems.BOARD_EVENTS -> remember(version) { debug.events.events }.forEach { event ->
            Mono("${if (event.debug) "● " else ""}${event.name} ${java.time.Instant.ofEpochMilli(event.atMs)} ${event.props}")
        }
        DebugItems.BOARD_SESSIONS -> host.sessions()?.let { sessions ->
            val s = remember(version) { sessions.state() }
            Lines("session_id" to (s.sessionId ?: "-"), "recording" to s.recording, "pending" to "${s.pendingBytes} B", "last_sent_at" to (s.lastSentAt?.toString() ?: "-"))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { act { sessions.send() } }) { Text(text.sendNow) }
                s.liveUrl?.let { url -> OutlinedButton(onClick = { copy(context, url) }) { Text(text.copy) } }
            }
        }
        DebugItems.BOARD_OFFERS -> remember(version) { host.offers()?.offers().orEmpty() }.forEach { offer ->
            Mono("${offer.id} · ${offer.state} · ${offer.startsAt ?: "-"} → ${offer.endsAt} · ${if (offer.synced) "synced" else "not synced"}")
        }
        DebugItems.PRESENT_PLACEMENT -> Buttons(remember(version) { host.campaigns()?.placements().orEmpty() }) { act { debug.presentPlacement(it) } }
        DebugItems.PRESENT_CAMPAIGN -> remember(version) { host.campaigns()?.campaigns().orEmpty() }.forEach { row ->
            val steps = remember(row.id, version) { host.campaigns()?.steps(row.id).orEmpty() }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { act { debug.presentCampaign(row.id) } }) { Text(row.id) }
                steps.forEach { step -> TextButton(onClick = { act { debug.presentCampaign(row.id, step) } }) { Text(step) } }
            }
        }
        DebugItems.PRESENT_SCREEN -> {
            val placements = remember(version) { host.campaigns()?.placements().orEmpty() }
            var placement by remember { mutableStateOf(placements.firstOrNull()) }
            Choices(placements, placement) { placement = it }
            Buttons(remember(version) { host.campaigns()?.screens().orEmpty() }) { screen -> act { debug.presentScreen(screen, placement) } }
        }
        DebugItems.PRESENT_LINK -> {
            var url by remember { mutableStateOf("") }
            OutlinedTextField(url, { url = it }, singleLine = true, placeholder = { Text("https://…/app/preview/…") }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { debug.presentLink(url.trim()) }, enabled = url.isNotBlank()) { Text(text.open) }
        }
        DebugItems.CLOCK_OFFSET -> {
            Text("${text.date} ${text.clock(overrides.clockOffsetS)}", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DebugClock.STEPS.zip(text.clockSteps).forEach { (step, label) ->
                    OutlinedButton(onClick = { debug.moveClock(DebugClockOp.Add(step)) }, modifier = Modifier.testTag("${item.id}.$step")) { Text(label) }
                }
            }
            var at by remember { mutableStateOf("") }
            OutlinedTextField(at, { at = it }, singleLine = true, placeholder = { Text("2027-01-01T09:00") }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(
                onClick = {
                    runCatching { LocalDateTime.parse(at.trim()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }
                        .getOrNull()?.let { debug.moveClock(DebugClockOp.SetAt(it)) }
                },
                enabled = at.isNotBlank(),
            ) { Text(text.setDate) }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            OutlinedButton(onClick = { debug.moveClock(DebugClockOp.Reset) }, enabled = overrides.clockOffsetS != 0L) { Text(text.resetClock) }
        }
        DebugItems.EXPERIMENT_PIN -> remember(version) { host.campaigns()?.experiments().orEmpty() }.forEach { (experiment, variants) ->
            Text(experiment, style = MaterialTheme.typography.labelMedium)
            Choices(listOf("") + variants, overrides.experiments[experiment] ?: "", label = { it.ifEmpty { text.none } }) {
                debug.pinExperiment(experiment, it.ifEmpty { null })
            }
        }
        DebugItems.SOURCE -> {
            var url by remember { mutableStateOf((overrides.source as? DebugSource.Local)?.url ?: "http://10.0.2.2:8787") }
            var picked by remember { mutableStateOf(overrides.source?.wire ?: "production") }
            Choices(listOf("production", "staging", "local"), picked, label = {
                when (it) {
                    "staging" -> text.staging
                    "local" -> text.local
                    else -> text.production
                }
            }) { picked = it }
            if (picked == "local") OutlinedTextField(url, { url = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = {
                val source = when (picked) {
                    "staging" -> DebugSource.Staging
                    "local" -> DebugSource.Local(url.trim())
                    else -> null
                }
                act { debug.switchSource(source) }
            }) { Text(text.restartNote) }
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

private fun copy(context: Context, value: String) {
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText("debug", value))
}

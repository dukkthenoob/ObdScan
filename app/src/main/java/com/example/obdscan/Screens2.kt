package com.example.obdscan

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import androidx.compose.ui.graphics.Color

import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.obdscan.obd.CodeKind
import com.example.obdscan.obd.FuelType
import com.example.obdscan.obd.Finding
import com.example.obdscan.obd.GuidedCheck
import com.example.obdscan.obd.GuidedStep
import kotlinx.coroutines.launch

/**
 * Shares [text] via the usual Android chooser. Below ~400KB this packs it straight into the
 * Intent as before (so a short report still pastes in as plain text everywhere). Above that, it
 * writes the text to a cache file and shares a content:// URI instead - packing a large string
 * into an Intent extra hits a Binder transaction limit (~1MB, and other things share that budget
 * too) and fails *silently*: startActivity doesn't throw, the chooser just doesn't do anything.
 * That's what was happening with the multi-thousand-line debug log export.
 */
private fun shareText(ctx: Context, text: String, filename: String, chooserTitle: String) {
    val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain" }
    if (text.toByteArray(Charsets.UTF_8).size < 400_000) {
        send.putExtra(Intent.EXTRA_TEXT, text)
    } else {
        val dir = File(ctx.cacheDir, "shared").apply { mkdirs() }
        val file = File(dir, filename).apply { writeText(text) }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        send.putExtra(Intent.EXTRA_STREAM, uri)
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(send, chooserTitle))
}

@Composable
fun okColor() = if (isSystemInDarkTheme()) Color(0xFF81C784) else Color(0xFF2E7D32)

/** One labelled reading with a ✓ / ! mark and an optional explanation. ok = null means informational. */
@Composable
fun FindingRow(label: String, value: String, ok: Boolean?, note: String = "") {
    val bg = if (ok == false) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f) else Color.Transparent
    Column(Modifier.fillMaxWidth().background(bg).padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(0.5f), style = MaterialTheme.typography.bodyMedium)
            Text(value, Modifier.weight(0.38f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(
                when (ok) { true -> "✓"; false -> "!"; null -> "" },
                Modifier.weight(0.12f), textAlign = TextAlign.Center, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium,
                color = if (ok == true) okColor() else MaterialTheme.colorScheme.error,
            )
        }
        if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

// ---------------------------------------------------------------- Overview

@Composable
fun OverviewPage(vm: ObdViewModel) {
    val mil = vm.mil
    val counts = CodeKind.entries.associateWith { vm.codes[it]?.size ?: 0 }
    val total = counts.values.sum()
    val ov = vm.overview
    val attention = mil?.milOn == true || total > 0
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = if (attention) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
            ),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    when {
                        mil == null && vm.codes.isEmpty() -> "Reading…"
                        attention -> "Attention: fault codes reported"
                        else -> "No fault codes reported"
                    },
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    "A summary of what the car reports. It is not a full health check.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Text("Findings", style = MaterialTheme.typography.titleMedium)
        Column {
            if (mil != null) FindingRow("Warning light", if (mil.milOn) "ON" else "off", !mil.milOn)
            for (k in CodeKind.entries) if (vm.codes[k] != null) FindingRow("${k.label} codes", "${counts[k]}", counts[k] == 0)
            ov?.voltage?.let { FindingRow("Battery voltage", "%.1f V".format(it), it in 11.8..15.0, "Measured at the adapter.") }
            ov?.readiness?.let { r ->
                val done = r.monitors.count { it.second }
                FindingRow("Self-test monitors", "$done of ${r.monitors.size} complete", null)
            }
        }
        ov?.readiness?.let { r ->
            if (r.monitors.isNotEmpty()) {
                Text("Emissions readiness", style = MaterialTheme.typography.titleMedium)
                var monitorHelp by remember { mutableStateOf<String?>(null) }
                Column {
                    r.monitors.forEach { (name, complete) ->
                        val desc = com.example.obdscan.obd.MonitorHelp.forMonitor(name)
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = desc != null) { monitorHelp = name },
                        ) {
                            Box(Modifier.weight(1f)) {
                                FindingRow(name + (if (desc != null) " ⓘ" else ""), if (complete) "complete" else "not complete", null)
                            }
                        }
                    }
                }
                monitorHelp?.let { name ->
                    val desc = com.example.obdscan.obd.MonitorHelp.forMonitor(name)
                    if (desc != null) AlertDialog(
                        onDismissRequest = { monitorHelp = null },
                        confirmButton = { TextButton(onClick = { monitorHelp = null }) { Text("Close") } },
                        title = { Text(name) },
                        text = { Text(desc) },
                    )
                }
                Text(
                    "Monitors show \"not complete\" after codes are cleared or the battery is disconnected, and finish again after some normal driving. Tap a monitor for what it checks.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        vm.caps?.let { c ->
            Text("Vehicle", style = MaterialTheme.typography.titleMedium)
            Column {
                FindingRow("VIN", ov?.vin ?: "not provided", null)
                FindingRow("Connection", c.protocol, null)
                FindingRow("Live readings", "${c.liveCount} supported", null)
                FindingRow("Self-test results", if (c.mode06) "available" else "not available", null)
                FindingRow(
                    "Fuel type", when (vm.fuelType) { FuelType.DIESEL -> "diesel"; FuelType.PETROL -> "petrol"; FuelType.UNKNOWN -> "unknown" }, null,
                    when {
                        vm.psaSessionInfo?.confirmed == true -> "Confirmed: the engine ECU's own software reference " +
                            "matches a documented PSA HDI diesel ECU (SID803/SID803A), from the Live tab's PSA session."
                        vm.fuelTypeConfirmed -> "Confirmed via the car's explicit fuel-type PID (0151)."
                        else -> "The car's explicit fuel-type PID (0151) didn't answer, so this isn't shown - " +
                            "an ignition-type flag (PID 0101) exists as a fallback on some cars, but this " +
                            "ECU is known to report it incorrectly, so we don't guess from it. Starting the " +
                            "PSA engine-ECU session on the Live tab may confirm it a different way."
                    },
                )
                ov?.calibrationId?.let { FindingRow("Calibration ID", it, null, "The ECU's own software identifier.") }
                ov?.cvn?.let { FindingRow("Calibration checksum (CVN)", it, null) }
                ov?.ecuName?.let { FindingRow("ECU name", it, null) }
            }
        }
        OutlinedButton(onClick = { vm.loadCodes(); vm.loadOverview() }, enabled = !vm.codesLoading) { Text("Refresh") }
    }
}

// ---------------------------------------------------------------- Tools

enum class Tool { SYSTEMS, BATTERY, REPORT, HISTORY, WATCHLIST, MODE06, VEHICLE, EXTENDED, PIDLIST }

@Composable
fun ToolsHost(vm: ObdViewModel) {
    var tool by rememberSaveable { mutableStateOf<Tool?>(null) }
    BackHandler(enabled = tool != null) { tool = null }
    when (tool) {
        null -> Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (vm.caps?.systemsScan != false) ToolCard("All systems scan", "Find the car's control modules and read their fault codes.") { tool = Tool.SYSTEMS }
            ToolCard("Battery & charging test", "Check resting voltage, the dip while starting, and charging voltage.") { tool = Tool.BATTERY }
            ToolCard("Report for Claude", "Build a summary of this scan and send it to the Claude app to help work out what to check.") { tool = Tool.REPORT }
            ToolCard("Scan history", "Saved scans, codes that came back after clearing, and side-by-side comparison.") { tool = Tool.HISTORY }
            ToolCard("Watchlist", "Codes you are keeping an eye on, with notes on what you checked or repaired.") { tool = Tool.WATCHLIST }
            if (vm.caps?.mode06 == true) ToolCard("Self-test results (Mode 06)", "The car's own emissions-related self-test results with pass or fail.") { tool = Tool.MODE06 }
            ToolCard("Vehicle check", "Clues about recent resets or odometer changes, and how this car's mileage compares with earlier scans.") { tool = Tool.VEHICLE }
            ToolCard("Vehicle-specific data", "Find your exact make and model to unlock extra read-only readings beyond the generic standard, where available.") { tool = Tool.EXTENDED }
            ToolCard("PID list", "Every standard reading this app knows about, and whether this car supports it.") { tool = Tool.PIDLIST }
        }
        Tool.SYSTEMS -> Column(Modifier.fillMaxSize()) { BackRow("All systems scan") { tool = null }; SystemsPage(vm) }
        Tool.BATTERY -> Column(Modifier.fillMaxSize()) { BackRow("Battery & charging test") { tool = null }; BatteryPage(vm) }
        Tool.REPORT -> Column(Modifier.fillMaxSize()) { BackRow("Report for Claude") { tool = null }; ReportPage(vm) }
        Tool.HISTORY -> Column(Modifier.fillMaxSize()) { BackRow("Scan history") { tool = null }; HistoryPage(vm) }
        Tool.WATCHLIST -> Column(Modifier.fillMaxSize()) { BackRow("Watchlist") { tool = null }; WatchlistPage(vm) }
        Tool.MODE06 -> Column(Modifier.fillMaxSize()) { BackRow("Self-test results") { tool = null }; Mode06Page(vm) }
        Tool.VEHICLE -> Column(Modifier.fillMaxSize()) { BackRow("Vehicle check") { tool = null }; VehicleCheckPage(vm) }
        Tool.EXTENDED -> Column(Modifier.fillMaxSize()) { BackRow("Vehicle-specific data") { tool = null }; VehicleProfilePage(vm) }
        Tool.PIDLIST -> Column(Modifier.fillMaxSize()) { BackRow("PID list") { tool = null }; PidListPage(vm) }
    }
}

@Composable
private fun ToolCard(title: String, subtitle: String, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable { onClick() }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun BackRow(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onBack) { Text("‹ Back") }
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
}

private fun moduleName(id: Int) = when (id) {
    0x7E0 -> "Engine (ECM)"
    0x7E1 -> "Transmission (TCM)"
    else -> "Module %03X".format(id)
}

@Composable
fun SystemsPage(vm: ObdViewModel) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var thorough by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Read-only. The app sends each possible module address a harmless \"are you there\" message, then asks the modules you pick for their stored fault codes. Finding modules can take a minute or two.",
            style = MaterialTheme.typography.bodySmall, color = muted,
        )
        if (vm.systemsSupported == false) {
            Text("This car's connection type isn't supported by the all-systems scan yet.", color = MaterialTheme.colorScheme.error)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = thorough, onCheckedChange = { thorough = it }, enabled = !vm.scanBusy)
            Spacer(Modifier.width(12.dp))
            Text("Thorough search (about twice as slow, may find more modules)", style = MaterialTheme.typography.bodyMedium)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.discoverModules(thorough) }, enabled = !vm.scanBusy) {
                Text(if (vm.modules.isEmpty()) "Find modules" else "Find again")
            }
            if (vm.scanBusy) OutlinedButton(onClick = { vm.cancelScan() }) { Text("Cancel") }
        }
        vm.scanProgress?.let {
            LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth())
            Text("Looking for modules… ${(it * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = muted)
        }
        if (vm.modules.isNotEmpty()) {
            Text("Modules found", style = MaterialTheme.typography.titleMedium)
            vm.modules.forEach { m ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = m.selected, onCheckedChange = { vm.toggleModule(m.id) }, enabled = !vm.scanBusy)
                            Column {
                                Text(moduleName(m.id), style = MaterialTheme.typography.titleSmall)
                                if (m.state.isNotBlank()) Text(m.state, style = MaterialTheme.typography.bodySmall, color = muted)
                            }
                        }
                        if (m.log.isNotEmpty() && m.dtcs.isEmpty()) {
                            Text("What the module answered:", Modifier.padding(start = 12.dp, top = 6.dp), style = MaterialTheme.typography.labelSmall, color = muted)
                            m.log.forEach {
                                Text(it, Modifier.padding(start = 12.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = muted)
                            }
                        }
                        m.dtcs.forEach { d ->
                            val title = vm.codeInfo[d.code.substringBefore('-')]?.title
                            Column(Modifier.fillMaxWidth().padding(start = 12.dp, top = 6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(d.code, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.width(12.dp))
                                    (d.kind ?: d.status?.let { st -> if (st and 0x01 != 0) "active" else "stored" })?.let {
                                        Text(it, style = MaterialTheme.typography.bodySmall, color = muted)
                                    }
                                }
                                if (title != null) Text(title, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
            Button(onClick = { vm.readSelectedModules() }, enabled = !vm.scanBusy && vm.modules.any { it.selected }) {
                Text("Read selected")
            }
        }
        vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Text(
            "Only modules that answered are listed. Some brands use their own code numbering, so a code here may not match generic tables.",
            style = MaterialTheme.typography.bodySmall, color = muted,
        )
    }
}

@Composable
fun BatteryPage(vm: ObdViewModel) {
    DisposableEffect(Unit) { onDispose { vm.cancelBattery() } }
    val b = vm.battery
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("1. Turn the ignition on with the engine off.\n2. Tap Start.\n3. When asked, start the engine and let it idle.", style = MaterialTheme.typography.bodyMedium)
        Text(
            "The app only reads the voltage. It is measured at the adapter, so treat it as a guide (about ±0.2 V). Verdicts use general rules of thumb for a 12 V battery.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.startBatteryTest() }, enabled = !vm.batteryRunning) { Text("Start") }
            if (vm.batteryRunning) OutlinedButton(onClick = { vm.cancelBattery() }) { Text("Stop") }
        }
        if (vm.batteryMsg.isNotBlank()) Text(vm.batteryMsg, style = MaterialTheme.typography.titleMedium)
        Column {
            b.resting?.let {
                FindingRow("Resting voltage", "%.2f V".format(it), it >= 12.4,
                    when { it >= 12.4 -> "Good."; it >= 12.0 -> "Low. Charge the battery or have it tested."; else -> "Very low." })
            }
            b.crankMin?.let {
                FindingRow("Lowest while starting", "%.2f V".format(it), it >= 9.6,
                    when { it >= 9.6 -> "Healthy for a normal start."; it >= 9.0 -> "Marginal."; else -> "Weak. The battery or starter circuit may need attention." })
            }
            b.charging?.let {
                FindingRow("Charging voltage (idle)", "%.2f V".format(it), it in 13.2..14.8,
                    when { it < 13.2 -> "Low. The alternator may not be charging properly."; it > 14.8 -> "High. Check the charging system."; else -> "Normal." })
            }
        }
    }
}

// ---------------------------------------------------------------- Guided checks (shown inside a code card)

@Composable
fun GuidedSection(check: GuidedCheck, onSnapshot: suspend (List<Int>) -> Map<Int, Double>) {
    var open by rememberSaveable(check.title) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Guided check: ${check.title}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text(if (open) "▲" else "▼")
        }
        if (open) {
            Text(
                "Only reads values from the car; nothing is changed.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            check.steps.forEachIndexed { i, step -> GuidedStepView(i + 1, step, onSnapshot) }
        }
    }
}

@Composable
private fun GuidedStepView(n: Int, step: GuidedStep, onSnapshot: suspend (List<Int>) -> Map<Int, Double>) {
    val scope = rememberCoroutineScope()
    var findings by remember { mutableStateOf<List<Finding>?>(null) }
    var busy by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("$n. ${step.text}", style = MaterialTheme.typography.bodyMedium)
        if (step.pids.isNotEmpty()) {
            OutlinedButton(
                onClick = {
                    scope.launch {
                        busy = true
                        findings = try { step.evaluate(onSnapshot(step.pids)) } catch (e: Exception) {
                            listOf(Finding("Error", e.message ?: "failed", false))
                        }
                        busy = false
                    }
                },
                enabled = !busy,
            ) { Text(if (busy) "Reading…" else "Check now") }
            Column { findings?.forEach { FindingRow(it.label, it.value, it.ok, it.note) } }
        }
    }
}

// ---------------------------------------------------------------- Top bar (connection status)

@Composable
fun TopBar(vm: ObdViewModel) {
    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (vm.demo != null) "Demo mode" else "Connected",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    vm.deviceName, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            Text(
                "v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 8.dp),
            )
            OutlinedButton(onClick = { vm.disconnect() }) { Text(if (vm.demo != null) "Exit demo" else "Disconnect") }
        }
        if (vm.reconnecting) {
            Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(vm.message ?: "Reconnecting…", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Report for Claude

@Composable
fun ReportPage(vm: ObdViewModel) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var notes by rememberSaveable { mutableStateOf("") }
    var includeVin by rememberSaveable { mutableStateOf(true) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Builds a text summary of this scan (codes, freeze frame, live readings, readiness) and sends it to the Claude app, or copies it, so Claude can help you work out what to check.",
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedTextField(
            value = notes, onValueChange = { notes = it },
            label = { Text("Symptoms or notes (optional)") },
            modifier = Modifier.fillMaxWidth(), minLines = 2,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = includeVin, onCheckedChange = { includeVin = it })
            Spacer(Modifier.width(12.dp))
            Text("Include the VIN (helps identify the car)", style = MaterialTheme.typography.bodyMedium)
        }
        Button(onClick = { vm.buildReport(notes, includeVin) }, enabled = !vm.reportBusy) {
            Text(if (vm.reportBusy) "Building…" else "Build report")
        }
        if (vm.report.isNotBlank()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { shareText(ctx, vm.report, "obdscan-report.txt", "Send report") }) { Text("Share to Claude") }
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(vm.report)) }) { Text("Copy") }
            }
            Card(Modifier.fillMaxWidth()) {
                Text(vm.report, Modifier.padding(12.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }
        vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        var includeVinInDebug by rememberSaveable { mutableStateOf(false) }
        Text("App debug log", style = MaterialTheme.typography.titleMedium)
        Text(
            "A record of every command this app has sent to the adapter and what came back, since it was last opened. " +
                "Not for diagnosing the car - send this instead when something in the app itself looks wrong, so it can " +
                "be worked out from what the app actually sent and received, without needing another Bluetooth capture.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("${vm.debugLogCount} commands recorded", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = includeVinInDebug, onCheckedChange = { includeVinInDebug = it })
            Spacer(Modifier.width(12.dp))
            Text("Include the VIN", style = MaterialTheme.typography.bodyMedium)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                shareText(ctx, vm.exportDebugLog(includeVinInDebug), "obdscan-debug-log.txt", "Send debug log")
            }, enabled = vm.debugLogCount > 0) { Text("Share to Claude") }
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(vm.exportDebugLog(includeVinInDebug))) }, enabled = vm.debugLogCount > 0) {
                Text("Copy")
            }
            OutlinedButton(onClick = { vm.clearDebugLog() }, enabled = vm.debugLogCount > 0) { Text("Clear") }
        }
    }
}

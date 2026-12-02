package com.example.obdscan

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.obdscan.data.SavedScan
import com.example.obdscan.data.WatchItem
import com.example.obdscan.obd.Finding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun fmtTime(t: Long): String = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(t))
fun fmtDate(t: Long): String = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(t))
fun vehicleLabel(v: String): String = when {
    v == "unknown" -> "Unknown vehicle"
    v.startsWith("DEMO") -> "Demo car"
    else -> "VIN $v"
}

// ---------------------------------------------------------------- Scan history

@Composable
fun HistoryPage(vm: ObdViewModel) {
    val selected = remember { mutableStateListOf<Long>() }
    var compare by remember { mutableStateOf<Pair<SavedScan, SavedScan>?>(null) }
    val cmp = compare
    BackHandler(enabled = cmp != null) { compare = null }
    if (cmp != null) {
        CompareView(cmp.first, cmp.second)
    } else {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "A scan is saved automatically each time you connect, and before codes are cleared. Tick two scans to compare them.",
                style = MaterialTheme.typography.bodySmall, color = muted,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (vm.conn == Conn.CONNECTED) OutlinedButton(onClick = { vm.saveScanNow() }) { Text("Save scan now") }
                Button(
                    onClick = { compare = vm.scans.filter { it.id in selected }.sortedBy { it.time }.let { it[0] to it[1] } },
                    enabled = selected.size == 2,
                ) { Text("Compare") }
            }
            vm.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
            if (vm.scans.isEmpty()) Text("No saved scans yet.", color = muted)
            vm.scans.forEach { s ->
                ScanCard(
                    s, s.id in selected,
                    onCheck = { on ->
                        if (on) {
                            if (selected.size < 2) selected.add(s.id)
                        } else {
                            selected.remove(s.id)
                        }
                        Unit
                    },
                    onDelete = { selected.remove(s.id); vm.deleteScan(s.id) },
                )
            }
            if (vm.scans.any { it.demo }) TextButton(onClick = { selected.clear(); vm.deleteDemoScans() }) { Text("Delete all demo scans") }
        }
    }
}

private fun summary(s: SavedScan): String {
    val parts = mutableListOf<String>()
    s.milOn?.let { parts += if (it) "Light ON" else "Light off" }
    if (s.stored.isNotEmpty()) parts += "stored: ${s.stored.joinToString(", ")}"
    if (s.pending.isNotEmpty()) parts += "pending: ${s.pending.joinToString(", ")}"
    if (s.permanent.isNotEmpty()) parts += "permanent: ${s.permanent.joinToString(", ")}"
    if (s.stored.isEmpty() && s.pending.isEmpty() && s.permanent.isEmpty()) parts += "no fault codes"
    return parts.joinToString(" · ")
}

@Composable
private fun ScanCard(s: SavedScan, checked: Boolean, onCheck: (Boolean) -> Unit, onDelete: () -> Unit) {
    var open by rememberSaveable(s.id) { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = checked, onCheckedChange = onCheck)
                Column(Modifier.weight(1f).clickable { open = !open }) {
                    Text(fmtTime(s.time), style = MaterialTheme.typography.titleSmall)
                    Text(
                        vehicleLabel(s.vehicle) + if (s.kind == "clear") " · saved before clearing codes" else "",
                        style = MaterialTheme.typography.bodySmall, color = muted,
                    )
                }
                Text(if (open) "▲" else "▼", Modifier.clickable { open = !open }.padding(8.dp))
            }
            Text(summary(s), style = MaterialTheme.typography.bodyMedium)
            if (open) {
                s.voltage?.let { Text("Battery voltage: ${"%.1f".format(it)} V", style = MaterialTheme.typography.bodySmall, color = muted) }
                if (s.freezeRows.isNotEmpty()) {
                    Text("Freeze frame (${s.freezeDtc ?: "—"})", style = MaterialTheme.typography.titleSmall)
                    s.freezeRows.forEach { (n, v) ->
                        Row(Modifier.fillMaxWidth()) {
                            Text(n, Modifier.weight(0.6f), style = MaterialTheme.typography.bodySmall)
                            Text(v, Modifier.weight(0.4f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        }
                    }
                } else Text("No freeze frame saved.", style = MaterialTheme.typography.bodySmall, color = muted)
                TextButton(onClick = onDelete) { Text("Delete this scan") }
            }
        }
    }
}

// ---------------------------------------------------------------- Comparison (codes + freeze frame)

@Composable
private fun CompareRow(label: String, a: String, b: String, differs: Boolean, note: String = "") {
    val bg = if (differs) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f) else Color.Transparent
    Row(Modifier.fillMaxWidth().background(bg).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(0.4f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(a, Modifier.weight(0.3f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        Text(b, Modifier.weight(0.3f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun CompareHeader() {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text("", Modifier.weight(0.4f))
        Text("A (older)", Modifier.weight(0.3f), style = MaterialTheme.typography.labelMedium, color = muted)
        Text("B (newer)", Modifier.weight(0.3f), style = MaterialTheme.typography.labelMedium, color = muted)
    }
    HorizontalDivider()
}

@Composable
fun CompareView(a: SavedScan, b: SavedScan) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val ca = (a.stored + a.pending + a.permanent).distinct()
    val cb = (b.stored + b.pending + b.permanent).distinct()
    val all = (ca + cb).distinct()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("A: ${fmtTime(a.time)}" + if (a.kind == "clear") " (before clearing)" else "", style = MaterialTheme.typography.bodyMedium)
        Text("B: ${fmtTime(b.time)}" + if (b.kind == "clear") " (before clearing)" else "", style = MaterialTheme.typography.bodyMedium)
        if (a.vehicle != b.vehicle) Text("These scans are from different vehicles.", color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(4.dp))
        Text("Fault codes", style = MaterialTheme.typography.titleMedium)
        if (all.isEmpty()) Text("No fault codes in either scan.", color = muted)
        else {
            CompareHeader()
            all.forEach { c ->
                val inA = c in ca
                val inB = c in cb
                CompareRow(
                    c, if (inA) "present" else "—", if (inB) "present" else "—", inA != inB,
                    note = when { inA && !inB -> "gone in B"; !inA && inB -> "new in B"; else -> "" },
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("Freeze frame", style = MaterialTheme.typography.titleMedium)
        if (a.freezeRows.isEmpty() || b.freezeRows.isEmpty()) {
            Text("At least one of the scans has no freeze frame saved.", color = muted)
        } else {
            Text("Recorded for ${a.freezeDtc ?: "—"} (A) and ${b.freezeDtc ?: "—"} (B)", style = MaterialTheme.typography.bodySmall, color = muted)
            CompareHeader()
            val names = (a.freezeRows.map { it.first } + b.freezeRows.map { it.first }).distinct()
            names.forEach { n ->
                val va = a.freezeRows.firstOrNull { it.first == n }?.second ?: "—"
                val vb = b.freezeRows.firstOrNull { it.first == n }?.second ?: "—"
                CompareRow(n, va, vb, va != vb)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("Other", style = MaterialTheme.typography.titleMedium)
        CompareHeader()
        fun light(s: SavedScan) = when (s.milOn) { true -> "ON"; false -> "off"; null -> "—" }
        CompareRow("Warning light", light(a), light(b), a.milOn != b.milOn)
        CompareRow("Battery voltage", a.voltage?.let { "%.1f V".format(it) } ?: "—", b.voltage?.let { "%.1f V".format(it) } ?: "—", false)
    }
}

// ---------------------------------------------------------------- Watchlist

private val STATUSES = listOf("Watching", "Inspected", "Repaired")

@Composable
fun WatchlistPage(vm: ObdViewModel) {
    var editing by remember { mutableStateOf<WatchItem?>(null) }
    var adding by remember { mutableStateOf(false) }
    LaunchedEffect(vm.watch.size) { vm.loadWatchTitles() }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Keep an eye on codes and note what you checked or repaired. Tap an entry to edit it.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = { adding = true }) { Text("Add code") }
        if (vm.watch.isEmpty()) {
            Text(
                "Nothing on the watchlist yet. Add a code here, or tap \"Add to watchlist\" on a code in the Codes tab.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        vm.watch.forEach { w -> WatchCard(w, vm) { editing = w } }
    }
    editing?.let { w -> WatchEditDialog(w, vm) { editing = null } }
    if (adding) AddWatchDialog(vm) { adding = false }
}

@Composable
private fun WatchCard(w: WatchItem, vm: ObdViewModel, onEdit: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val title = vm.codeInfo[w.code]?.title
    val seen = vm.lastSeen(w)
    val activeNow = vm.conn == Conn.CONNECTED && w.vehicle == vm.vehicleKey() && vm.codes.values.any { w.code in it }
    Card(Modifier.fillMaxWidth().clickable { onEdit() }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(w.code, style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Text(w.status, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            if (title != null) Text(title, style = MaterialTheme.typography.titleSmall)
            Text(vehicleLabel(w.vehicle), style = MaterialTheme.typography.bodySmall, color = muted)
            if (w.note.isNotBlank()) Text(w.note, style = MaterialTheme.typography.bodyMedium)
            Text(
                when {
                    activeNow -> "Present right now"
                    seen != null -> "Last seen in a saved scan: ${fmtDate(seen)}"
                    else -> "Not seen in any saved scan"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (activeNow) MaterialTheme.colorScheme.error else muted,
            )
        }
    }
}

@Composable
private fun WatchEditDialog(w: WatchItem, vm: ObdViewModel, onDismiss: () -> Unit) {
    var note by remember(w.id) { mutableStateOf(w.note) }
    var status by remember(w.id) { mutableStateOf(w.status) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(w.code) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                STATUSES.forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable { status = s }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = status == s, onClick = { status = s })
                        Text(s)
                    }
                }
                OutlinedTextField(
                    value = note, onValueChange = { note = it },
                    label = { Text("Note (what you checked or did)") },
                    modifier = Modifier.fillMaxWidth(), minLines = 2,
                )
                TextButton(onClick = { vm.removeWatch(w.id); onDismiss() }) { Text("Remove from watchlist") }
            }
        },
        confirmButton = { Button(onClick = { vm.updateWatch(w, note, status); onDismiss() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun AddWatchDialog(vm: ObdViewModel, onDismiss: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    val valid = Regex("^[PCBU][0-9A-F]{4}$").matches(code)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add code to watchlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = code, onValueChange = { code = it.uppercase().take(5) },
                    label = { Text("Code, e.g. P0238") }, singleLine = true, isError = code.isNotEmpty() && !valid,
                )
                OutlinedTextField(
                    value = note, onValueChange = { note = it },
                    label = { Text("Note (optional)") }, modifier = Modifier.fillMaxWidth(), minLines = 2,
                )
            }
        },
        confirmButton = { Button(onClick = { vm.addWatchManual(code, note); onDismiss() }, enabled = valid) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------------------------------------------------------------- Safe code clearing

@Composable
fun ClearCodesDialog(vm: ObdViewModel, onDismiss: () -> Unit) {
    var checks by remember { mutableStateOf<List<Finding>?>(null) }
    var understood by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        checks = try { vm.clearChecks() } catch (e: Exception) { listOf(Finding("Safety checks", e.message ?: "failed", false)) }
    }
    val list = checks
    val blocked = list == null || list.any { it.ok == false }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Clear fault codes?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Before anything is cleared, the app saves a snapshot of the current codes and freeze frame (see Scan history).", style = MaterialTheme.typography.bodyMedium)
                Text("Clearing also erases the freeze frame and resets the self-test monitors. They need some normal driving to finish again, so don't clear right before an emissions inspection.", style = MaterialTheme.typography.bodyMedium)
                Text("The warning light goes off, but a fault that is still there will come back. Permanent codes can't be cleared this way.", style = MaterialTheme.typography.bodyMedium)
                Text("Safety checks", style = MaterialTheme.typography.titleSmall)
                if (list == null) Text("Checking…") else Column { list.forEach { FindingRow(it.label, it.value, it.ok, it.note) } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = understood, onCheckedChange = { understood = it })
                    Text("I understand and want to clear the codes", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            Button(onClick = { vm.clearCodes(); onDismiss() }, enabled = !blocked && understood && !vm.clearBusy) { Text("Clear codes") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

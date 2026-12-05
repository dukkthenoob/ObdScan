package com.example.obdscan

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.obdscan.obd.Pids
import com.example.obdscan.obd.UpdateCheck
import com.example.obdscan.obd.midName
import com.example.obdscan.obd.tidName
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- Self-test results (Mode 06)

private fun fmtU(v: Double, unit: String): String {
    val s = if (v == Math.rint(v)) "%.0f".format(v) else "%.3f".format(v).trimEnd('0').trimEnd('.')
    return if (unit.isBlank()) s else "$s $unit"
}

@Composable
fun Mode06Page(vm: ObdViewModel) {
    LaunchedEffect(Unit) { if (vm.mode06 == null) vm.loadMode06() }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val tests = vm.mode06
    val failed = tests?.count { it.pass == false } ?: 0
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = if (failed > 0) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
            ),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    when {
                        tests == null -> "Reading…"
                        tests.isEmpty() -> "The car returned no self-test results"
                        failed > 0 -> "$failed of ${tests.size} tests outside their limits"
                        else -> "All ${tests.size} tests within their limits"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    "Self-tests the car runs on its emissions systems. A result outside its limits can hint at which system is struggling, sometimes before a warning light.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (vm.mode06Busy) {
            LinearProgressIndicator(progress = { vm.mode06Progress }, modifier = Modifier.fillMaxWidth())
        }
        tests?.groupBy { it.mid }?.toSortedMap()?.forEach { (mid, list) ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(midName(mid), style = MaterialTheme.typography.titleSmall)
                    // Failing tests first, then passing ones, then ones with nothing to compare against -
                    // so the entries worth a look aren't buried under rows that carry no signal.
                    list.sortedBy { when (it.pass) { false -> 0; true -> 1; null -> 2 } }.forEach { t ->
                        val limits = when {
                            !t.uasidKnown -> "unrecognized scaling ID %02X - raw numbers, not a verified pass/fail".format(t.uasid)
                            t.scaledMin != null && t.scaledMax != null -> "limits ${fmtU(t.scaledMin!!, t.unit)} to ${fmtU(t.scaledMax!!, t.unit)}"
                            t.scaledMin != null -> "min ${fmtU(t.scaledMin!!, t.unit)}"
                            t.scaledMax != null -> "max ${fmtU(t.scaledMax!!, t.unit)}"
                            else -> "no limit to compare against"
                        }
                        val guess = tidName(t.mid, t.tid)
                        val note = if (guess != null) "$guess · $limits" else limits
                        FindingRow("Test ID %02X".format(t.tid), fmtU(t.scaledValue, t.unit), t.pass, note)
                    }
                }
            }
        }
        vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        OutlinedButton(onClick = { vm.loadMode06() }, enabled = !vm.mode06Busy) {
            Text(if (vm.mode06Busy) "Reading…" else "Read again")
        }
        Text(
            "The group name (e.g. \"Misfire, cylinder 1\") tells you what's being tested. The \"Test ID\" number within " +
                "it is defined by the car's manufacturer rather than a universal standard, so most of them don't have a " +
                "reliable plain-English name the way fault codes do. A few test IDs (marked \"likely\") are labeled anyway, " +
                "because those specific ones are documented the same way across several manufacturers - misfire counting " +
                "in particular is spelled out by regulation, which is why it's consistent. Everything else still shows " +
                "as its raw ID, with the value and limits in real units, which is the part that reliably tells you " +
                "whether a result looks reasonable.",
            style = MaterialTheme.typography.bodySmall, color = muted,
        )
    }
}

// ---------------------------------------------------------------- Vehicle check

@Composable
fun VehicleCheckPage(vm: ObdViewModel) {
    LaunchedEffect(Unit) { if (vm.vehicleCheck == null) vm.runVehicleCheck() }
    val list = vm.vehicleCheck
    val flagged = list?.count { it.ok == false } ?: 0
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = if (flagged > 0) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
            ),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    when {
                        list == null -> "Checking…"
                        flagged > 0 -> "$flagged thing(s) worth a closer look"
                        else -> "Nothing unusual among the checks that could be run"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    "These checks can raise questions. They can't prove an odometer is genuine or that a car has no accident history.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Column { list?.forEach { FindingRow(it.label, it.value, it.ok, it.note) } }
        vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        OutlinedButton(onClick = { vm.runVehicleCheck() }, enabled = !vm.vehicleCheckBusy) {
            Text(if (vm.vehicleCheckBusy) "Checking…" else "Run again")
        }
        Text(
            "Not covered yet: comparing the mileage stored in the car's other modules. If you're buying a car, also use a VIN history report and an inspection.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------- Vehicle-specific data (Mode 22 / OBDb)

@Composable
fun VehicleProfilePage(vm: ObdViewModel) {
    var query by remember { mutableStateOf(vm.guessedMake.orEmpty()) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Some cars expose extra manufacturer-specific readings (per-injector detail, EGR position, " +
                "boost and air temperatures, and more) beyond the standard set every car supports. These come " +
                "from an open, community-contributed database (OBDb) and are only ever read, never written.",
            style = MaterialTheme.typography.bodyMedium,
        )
        val repo = vm.extRepo
        if (repo != null) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Using: $repo", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${vm.extCommands.sumOf { it.signals.size }} extra readings found. They'll appear on the Live page once connected.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = { vm.removeVehicleProfile() }) { Text("Remove") }
                }
            }
        } else {
            Text("No vehicle-specific profile selected yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider()
        Text("Find your vehicle", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = query, onValueChange = { query = it },
            label = { Text("Make (e.g. Toyota, Ford, BMW)") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = { vm.searchVehicleProfiles(query) }, enabled = query.isNotBlank() && !vm.extSearching) {
            Text(if (vm.extSearching) "Searching…" else "Search")
        }
        vm.extError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (vm.extBusy) Text("Downloading…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        vm.extResults.forEach { r ->
            Card(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(r, Modifier.weight(1f))
                    TextButton(onClick = { vm.selectVehicleProfile(r) }, enabled = !vm.extBusy) { Text("Use") }
                }
            }
        }
        if (!vm.extSearching && vm.extResults.isEmpty() && query.isNotBlank()) {
            Text(
                "This covers whichever makes and models the open community database has contributed so far - " +
                    "not every car has an entry, and that's fine: the app works with the standard readings either way.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        HorizontalDivider()
        PsaCmmSection(vm)
    }
}

@Composable
private fun PsaCmmSection(vm: ObdViewModel) {
    Text("PSA engine ECU (experimental)", style = MaterialTheme.typography.titleMedium)
    Text(
        "For Citroën/Peugeot/DS diesels only. Unlike the search above, this doesn't use OBDb - it speaks the " +
            "PSA engine ECU's own protocol directly, using identifiers published by the open PSA-RE project. " +
            "That project only documents two specific ECUs (“SID803” and “SID803A”); if your car's ECU isn't " +
            "one of those two exactly, the same request is still tried as a best guess, but anything it returns " +
            "will be marked unconfirmed rather than shown as verified.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Button(onClick = { vm.readPsaCmm() }, enabled = !vm.psaBusy) {
        Text(if (vm.psaBusy) "Reading…" else "Try PSA engine ECU read")
    }
    vm.psaResult?.let { r ->
        r.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (r.values.isNotEmpty()) {
            if (!r.confirmed) {
                Text(
                    "* Not a confirmed match - part number ${r.softwareReference ?: "unknown"} isn't one PSA-RE " +
                        "documents, so these numbers come from a related ECU's layout and may be wrong for your car.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
            } else {
                Text(
                    "Confirmed - part number ${r.softwareReference} matches a documented SID803/SID803A ECU.",
                    style = MaterialTheme.typography.bodySmall, color = okColor(),
                )
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    r.values.forEach { (name, value, unit) ->
                        val shown = if (value == Math.rint(value)) "%.0f".format(value) else "%.2f".format(value)
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text((if (r.confirmed) "" else "* ") + name, Modifier.weight(1f))
                            Text("$shown $unit", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- App updates

@Composable
fun UpdatesPage() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<UpdateCheck.Update?>(null) }
    var checked by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    fun check() {
        checking = true; failed = false; checked = false
        scope.launch {
            val r = UpdateCheck.latest()
            checking = false; checked = true
            if (r == null) failed = true else result = r
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Installed version", style = MaterialTheme.typography.titleMedium)
                Text(BuildConfig.VERSION_NAME, style = MaterialTheme.typography.bodyMedium)
            }
        }
        val update = result
        if (checked && !failed) {
            val newer = update != null && UpdateCheck.isNewer(update.tag, BuildConfig.VERSION_NAME)
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (newer) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer,
                ),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (newer) "${update!!.tag} is available" else "You're up to date",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (newer) {
                        Button(onClick = {
                            val url = update!!.apkUrl ?: update.htmlUrl
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }) { Text("Open and install") }
                    }
                }
            }
        }
        if (failed) Text("Couldn't check for an update - check your internet connection and try again.", color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = { check() }, enabled = !checking) {
            Text(if (checking) "Checking…" else "Check now")
        }
        Text(
            "The app also checks once a day in the background and shows a notification if there's something new, " +
                "so you don't have to remember to look. This only reads the repository's public release list on " +
                "GitHub - nothing is downloaded or installed without you tapping to do it.",
            style = MaterialTheme.typography.bodySmall, color = muted,
        )
    }
}

// ---------------------------------------------------------------- PID list

private enum class PidFilter { ALL, SUPPORTED, UNSUPPORTED }

@Composable
fun PidListPage(vm: ObdViewModel) {
    val supported = vm.supportedPids
    val all = remember { Pids.all.sortedBy { it.pid } }
    var filter by rememberSaveable { mutableStateOf(PidFilter.ALL) }
    val shown = when (filter) {
        PidFilter.ALL -> all
        PidFilter.SUPPORTED -> all.filter { it.pid in supported }
        PidFilter.UNSUPPORTED -> all.filter { it.pid !in supported }
    }
    val supportedCount = all.count { it.pid in supported }
    val okColor = if (isSystemInDarkTheme()) Color(0xFF81C784) else Color(0xFF2E7D32)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "$supportedCount of ${all.size} standard readings this app knows about are supported by this car.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = filter == PidFilter.ALL, onClick = { filter = PidFilter.ALL }, label = { Text("All (${all.size})") })
            FilterChip(
                selected = filter == PidFilter.SUPPORTED, onClick = { filter = PidFilter.SUPPORTED },
                label = { Text("Supported ($supportedCount)") },
            )
            FilterChip(
                selected = filter == PidFilter.UNSUPPORTED, onClick = { filter = PidFilter.UNSUPPORTED },
                label = { Text("Not (${all.size - supportedCount})") },
            )
        }
        HorizontalDivider()
        LazyColumn(Modifier.weight(1f)) {
            items(shown, key = { it.pid }) { def ->
                val isSupported = def.pid in supported
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "%02X".format(def.pid), Modifier.weight(0.16f),
                        fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Column(Modifier.weight(0.64f)) {
                        Text(def.name, style = MaterialTheme.typography.bodyMedium)
                        if (def.unit.isNotBlank()) Text(def.unit, style = MaterialTheme.typography.bodySmall, color = muted)
                    }
                    Text(
                        if (isSupported) "✓" else "—", Modifier.weight(0.2f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isSupported) okColor else muted,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
        Text(
            "This only covers standard PIDs this app understands (the Mode 01 table plus the few it defines itself). " +
                "A car reporting \"not supported\" for something just means it doesn't expose that particular reading - " +
                "most cars support only a subset, and that's normal.",
            style = MaterialTheme.typography.bodySmall, color = muted,
        )
    }
}

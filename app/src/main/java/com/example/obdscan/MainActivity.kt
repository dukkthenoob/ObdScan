package com.example.obdscan

import android.Manifest
import android.annotation.SuppressLint
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.obdscan.demo.DemoScenario
import com.example.obdscan.obd.CodeInfo
import com.example.obdscan.obd.CodeKind
import com.example.obdscan.obd.Guided
import com.example.obdscan.obd.Status
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: ObdViewModel by viewModels()
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UpdateCheckWorker.schedule(applicationContext)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { AppTheme { Root(vm) } }
    }
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    MaterialTheme(colorScheme = scheme, content = content)
}

enum class Overlay { HISTORY, WATCHLIST, UPDATES }

@Composable
fun Root(vm: ObdViewModel) {
    var overlay by rememberSaveable { mutableStateOf<Overlay?>(null) }
    Surface(Modifier.fillMaxSize()) {
        val o = overlay
        when {
            vm.conn == Conn.CONNECTED -> MainScreen(vm)
            o != null -> OverlayScreen(vm, o) { overlay = null }
            else -> ConnectScreen(vm) { overlay = it }
        }
    }
}

/** Saved data that can be viewed without a connection (opened from the side menu). */
@Composable
fun OverlayScreen(vm: ObdViewModel, which: Overlay, onBack: () -> Unit) {
    BackHandler { onBack() }
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        BackRow(
            when (which) { Overlay.HISTORY -> "Scan history"; Overlay.WATCHLIST -> "Watchlist"; Overlay.UPDATES -> "App updates" },
            onBack,
        )
        when (which) {
            Overlay.HISTORY -> HistoryPage(vm)
            Overlay.WATCHLIST -> WatchlistPage(vm)
            Overlay.UPDATES -> UpdatesPage()
        }
    }
}

// ---------------------------------------------------------------- Connect

@Composable
private fun ScanButton(scanning: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, label = "scanPress")
    Button(
        onClick = onClick, enabled = enabled, interactionSource = interaction,
        modifier = Modifier.fillMaxWidth(0.7f).height(56.dp).graphicsLayer { scaleX = scale; scaleY = scale },
    ) {
        if (scanning) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
            Spacer(Modifier.width(10.dp))
            Text("Scanning…")
        } else Text("Scan for adapter")
    }
}

@SuppressLint("MissingPermission")
@Composable
fun ConnectScreen(vm: ObdViewModel, onOpen: (Overlay) -> Unit) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.all { it }) vm.startScan() else vm.showMessage("Bluetooth permission is needed to find the adapter.")
    }
    val busy = vm.conn == Conn.CONNECTING
    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                Text("OBD Scan", Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
                HorizontalDivider()
                NavigationDrawerItem(
                    label = { Text("Scan history") }, selected = false,
                    onClick = { scope.launch { drawerState.close() }; onOpen(Overlay.HISTORY) },
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                NavigationDrawerItem(
                    label = { Text("Watchlist") }, selected = false,
                    onClick = { scope.launch { drawerState.close() }; onOpen(Overlay.WATCHLIST) },
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                NavigationDrawerItem(
                    label = { Text("App updates") }, selected = false,
                    onClick = { scope.launch { drawerState.close() }; onOpen(Overlay.UPDATES) },
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Demo cars (no adapter needed)", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.titleSmall, color = muted)
                DemoScenario.entries.forEach { sc ->
                    NavigationDrawerItem(
                        label = {
                            Column {
                                Text(sc.label)
                                Text(sc.description, style = MaterialTheme.typography.bodySmall, color = muted)
                            }
                        },
                        selected = false,
                        onClick = { scope.launch { drawerState.close() }; vm.startDemo(sc) },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }
        },
    ) {
        Box(Modifier.fillMaxSize().systemBarsPadding()) {
            IconButton(onClick = { scope.launch { drawerState.open() } }, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
                Icon(Icons.Default.Menu, contentDescription = "Menu")
            }
            Column(Modifier.fillMaxSize().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(72.dp))
                Text("OBD Scan", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Plug the adapter into the car, turn the ignition on, then scan.",
                    style = MaterialTheme.typography.bodyMedium, color = muted, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(28.dp))
                ScanButton(scanning = vm.scanning, enabled = !busy && !vm.scanning) {
                    perms.launch(arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT))
                }
                Spacer(Modifier.height(16.dp))
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(vm.message ?: "Connecting…")
                    }
                } else vm.message?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
                Spacer(Modifier.height(12.dp))
                LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(vm.devices.sortedByDescending { looksLikeAdapter(it.name.orEmpty()) }) { d ->
                        Card(Modifier.fillMaxWidth().clickable(enabled = !busy) { vm.connect(d) }) {
                            Column(Modifier.padding(16.dp)) {
                                Text(d.name.orEmpty(), style = MaterialTheme.typography.titleMedium)
                                Text(d.address, style = MaterialTheme.typography.bodySmall, color = muted)
                            }
                        }
                    }
                }
                Text(
                    "v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall, color = muted,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
    }
}

private fun looksLikeAdapter(name: String): Boolean {
    val n = name.lowercase()
    return listOf("vlink", "v-link", "obd", "elm").any { n.contains(it) }
}

// ---------------------------------------------------------------- Main (after connecting)

enum class Tab(val label: String, val icon: ImageVector) {
    OVERVIEW("Overview", Icons.Default.Home),
    CODES("Codes", Icons.Default.Warning),
    LIVE("Live", Icons.Default.PlayArrow),
    FREEZE("Freeze", Icons.Default.Info),
    TOOLS("Tools", Icons.Default.Build),
}

@Composable
fun MainScreen(vm: ObdViewModel) {
    var tab by rememberSaveable { mutableStateOf(Tab.OVERVIEW) }
    Scaffold(
        topBar = { TopBar(vm) },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t, onClick = { tab = t },
                        icon = { Icon(t.icon, contentDescription = null) }, label = { Text(t.label) },
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                Tab.OVERVIEW -> OverviewPage(vm)
                Tab.CODES -> CodesPage(vm)
                Tab.LIVE -> LivePage(vm)
                Tab.FREEZE -> FreezePage(vm)
                Tab.TOOLS -> ToolsHost(vm)
            }
        }
    }
}

// ---------------------------------------------------------------- Codes

@Composable
fun CodesPage(vm: ObdViewModel) {
    var showClear by remember { mutableStateOf(false) }
    val mil = vm.mil
    val milOn = mil?.milOn == true
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = if (milOn) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
            ),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    when {
                        mil == null && vm.codesLoading -> "Reading…"
                        mil == null -> "Warning light status unavailable"
                        milOn -> "Warning light ON"
                        else -> "Warning light off"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                if (mil != null) Text("${mil.codeCount} code(s) reported by the car", style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (!vm.dbAvailable) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Code definitions aren't installed yet", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "One-time download of the open OBDex database, so codes show plain-English descriptions and common causes.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = { vm.downloadDefinitions() }, enabled = !vm.defsDownloading) {
                        Text(if (vm.defsDownloading) "Downloading…" else "Download definitions")
                    }
                }
            }
        }
        vm.clearMsg?.let { m ->
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                Text(m, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
        val insights = vm.codePatternInsights
        if (insights.isNotEmpty()) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Worth noting", style = MaterialTheme.typography.titleSmall)
                    insights.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
        vm.clearedNotBack()?.let { (time, gone) ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Cleared on ${fmtTime(time)}, not back so far", style = MaterialTheme.typography.titleSmall)
                    Text(gone.joinToString(", "), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    Text(
                        "That doesn't mean they're fixed: a fault only comes back once the car has run its self-tests again.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        for (kind in CodeKind.entries) {
            val list = vm.codes[kind]
            Text("${kind.label} codes", style = MaterialTheme.typography.titleMedium)
            when {
                list == null -> Text("—", color = MaterialTheme.colorScheme.onSurfaceVariant)
                list.isEmpty() -> Text("None", color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> list.forEach { CodeCard(it, vm) }
            }
        }
        vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        OutlinedButton(onClick = { vm.loadCodes() }, enabled = !vm.codesLoading) {
            Text(if (vm.codesLoading) "Reading…" else "Read again")
        }
        OutlinedButton(
            onClick = { showClear = true },
            enabled = !vm.clearBusy && !vm.codesLoading &&
                (vm.codes[CodeKind.STORED].orEmpty().isNotEmpty() || vm.codes[CodeKind.PENDING].orEmpty().isNotEmpty()),
        ) { Text(if (vm.clearBusy) "Clearing…" else "Clear codes…") }
        if (showClear) ClearCodesDialog(vm) { showClear = false }
        if (vm.codeInfo.isNotEmpty()) {
            Text(
                "Code definitions: OBDex (CC0) for generic codes, PSA-RE (Apache-2.0) for PSA/Citroën/Peugeot manufacturer codes",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun CodeCard(code: String, vm: ObdViewModel) {
    val info = vm.codeInfo[code]
    val dbAvailable = vm.dbAvailable
    val loading = vm.defsLoading
    val onSnapshot: suspend (List<Int>) -> Map<Int, Double> = { pids -> vm.snapshot(pids) }
    var open by rememberSaveable(code) { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                code, style = MaterialTheme.typography.headlineSmall,
                fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
            )
            if (info != null) {
                Text(info.title, style = MaterialTheme.typography.titleMedium)
                if (info.manufacturerSpecific) {
                    Text(
                        "Manufacturer-specific (PSA/Citroën/Peugeot) - not an SAE-standard code",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary,
                    )
                }
                if (info.description.isNotBlank()) Text(info.description, style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(
                    when {
                        loading -> "Looking up definition…"
                        !dbAvailable -> "Definitions database not installed."
                        else -> "No generic definition. Manufacturer-specific codes are not in the generic database."
                    },
                    style = MaterialTheme.typography.bodyMedium, color = muted,
                )
            }
            Text(codeInfo(code), style = MaterialTheme.typography.bodySmall, color = muted)
            vm.returnInfo(code)?.let { r ->
                Text(
                    "Came back after being cleared (${r.count}×, last cleared ${fmtDate(r.lastClear)})",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
            }
            val watched = vm.watchItem(code)
            if (watched == null) {
                TextButton(onClick = { vm.addWatch(code) }) { Text("Add to watchlist") }
            } else {
                Text(
                    "On watchlist: ${watched.status}" + if (watched.note.isNotBlank()) " · ${watched.note}" else "",
                    style = MaterialTheme.typography.bodySmall, color = muted,
                )
            }
            if (info != null && info.hasDetails()) {
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Common causes and what to check", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Text(if (open) "▲" else "▼")
                }
                if (open) CodeDetails(info)
            }
            val guided = remember(code) { Guided.forCode(code) }
            if (guided != null) {
                HorizontalDivider()
                GuidedSection(guided, onSnapshot)
            }
        }
    }
}

@Composable
private fun CodeDetails(info: CodeInfo) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    fun yn(b: Boolean) = if (b) "yes" else "no"
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (info.causes.isNotEmpty()) {
            Text("Common causes", style = MaterialTheme.typography.titleSmall)
            info.causes.sortedBy { when (it.likelihood) { "high" -> 0; "medium" -> 1; "low" -> 2; else -> 3 } }.forEach {
                val tag = when (it.likelihood) { "high" -> "  (most common)"; "medium" -> "  (common)"; "low" -> "  (less common)"; else -> "" }
                Text("• ${it.label}$tag", style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (info.symptoms.isNotEmpty()) {
            Text("What you may notice", style = MaterialTheme.typography.titleSmall)
            info.symptoms.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
        }
        val flags = listOfNotNull(
            info.mil?.let { "Warning light: ${yn(it)}" },
            info.emissions?.let { "Emissions-related: ${yn(it)}" },
            info.limpMode?.let { "Can cause limp mode: ${yn(it)}" },
        )
        if (flags.isNotEmpty()) Text(flags.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = muted)
        val repair = listOfNotNull(
            info.difficulty?.let { "Repair difficulty: $it" },
            info.diyPossible?.let { if (it) "DIY possible" else "Usually needs a workshop" },
            if (info.costMin != null && info.costMax != null) "rough cost €${info.costMin.toInt()}–€${info.costMax.toInt()}" else null,
        )
        if (repair.isNotEmpty()) Text(repair.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = muted)
        if (info.related.isNotEmpty()) Text("Related codes: ${info.related.joinToString(", ")}", style = MaterialTheme.typography.bodySmall, color = muted)
        Text(
            "A code points to a symptom, not a confirmed faulty part. Check wiring, connectors and the basics before replacing anything.",
            style = MaterialTheme.typography.bodySmall, color = muted,
        )
    }
}

private fun codeInfo(code: String): String {
    val system = when (code.first()) { 'P' -> "Powertrain"; 'B' -> "Body"; 'C' -> "Chassis"; else -> "Network" }
    val kind = if (code[1] == '0' || code[1] == '2') "generic" else "manufacturer-specific"
    return "$system · $kind"
}

// ---------------------------------------------------------------- Live

@Composable
fun LivePage(vm: ObdViewModel) {
    // Polls only while this page is on screen; leaving the page cancels the loop. While a PSA
    // engine-ECU session is open, this polls that instead of generic PIDs - the two can't run at
    // once (see ObdViewModel.psaSessionActive for why), so this is what makes the PSA reading
    // genuinely live rather than a one-off snapshot, for as long as that session stays open.
    LaunchedEffect(Unit) {
        while (true) {
            if (vm.psaSessionActive) vm.pollPsaLive() else vm.pollLive()
            // The PSA pass itself already takes a while - it reads 7 local identifiers one at a
            // time (this ECU's protocol has no equivalent of the CAN PID-grouping generic polling
            // uses, so there's no way to combine them into fewer requests) - confirmed from a real
            // EOBD Facile capture against this exact car that just those 7 round trips take
            // roughly 450-850ms on their own. 400ms on top of that was overly cautious; nothing
            // points to this ECU needing extra rest between full passes, so this just keeps a
            // small, non-zero gap rather than hammering it back-to-back.
            delay(if (vm.psaSessionActive) 100L else if (vm.error != null) 1000L else 20L)
        }
    }
    val ok = if (isSystemInDarkTheme()) Color(0xFF81C784) else Color(0xFF2E7D32)
    // Replaces the whole page - not shown alongside the normal table, which would otherwise sit
    // there frozen and unreadable for as long as this is open (explicit ask: no leftover data,
    // a clean uncluttered window). Covers starting and stopping too, not just the steady state -
    // psaSessionActive only flips true/false right when open/close actually finish, so gating on
    // psaBusy as well keeps this showing through both transitions instead of flashing the stale
    // table in between.
    if (vm.psaBusy || vm.psaSessionActive) { PsaSessionPage(vm, ok); return }
    var helpRow by remember { mutableStateOf<LiveRow?>(null) }
    var view by rememberSaveable { mutableStateOf("table") } // "table" or "graph"
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(vm.engineState.label, style = MaterialTheme.typography.titleMedium)
            Row {
                TextButton(onClick = { view = "table" }, enabled = view != "table") { Text("Table") }
                TextButton(onClick = { view = "graph" }, enabled = view != "graph") {
                    Text("Graph" + if (vm.graphPids.isNotEmpty()) " (${vm.graphPids.size})" else "")
                }
            }
        }
        Spacer(Modifier.height(4.dp))

        if (view == "table") {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                HeaderCell("Reading", 0.34f); HeaderCell("Now", 0.18f); HeaderCell("Normal", 0.18f); HeaderCell("", 0.10f); HeaderCell("Graph", 0.20f)
            }
            HorizontalDivider()
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                if (vm.live.isEmpty()) Text("Waiting for data…", Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                vm.live.forEach { r ->
                    val bg = if (r.status == Status.CHECK) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f) else Color.Transparent
                    val hasHelp = com.example.obdscan.obd.PidHelp.forPid(r.pid) != null
                    Row(
                        Modifier.fillMaxWidth().background(bg).clickable(enabled = hasHelp) { helpRow = r }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            r.name + (if (hasHelp) " ⓘ" else ""), Modifier.weight(0.34f), style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(r.value, Modifier.weight(0.18f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text(r.normal, Modifier.weight(0.18f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            when (r.status) { Status.OK -> "✓"; Status.CHECK -> "!"; Status.NONE -> "" },
                            Modifier.weight(0.10f), textAlign = TextAlign.Center, fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleMedium,
                            color = if (r.status == Status.OK) ok else MaterialTheme.colorScheme.error,
                        )
                        Box(Modifier.weight(0.20f), contentAlignment = Alignment.Center) {
                            if (r.pid >= 0) {
                                Checkbox(
                                    checked = r.pid in vm.graphPids,
                                    onCheckedChange = { vm.toggleGraph(r.pid) },
                                    modifier = Modifier.size(44.dp),
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            helpRow?.let { r ->
                val desc = com.example.obdscan.obd.PidHelp.forPid(r.pid)
                if (desc != null) AlertDialog(
                    onDismissRequest = { helpRow = null },
                    confirmButton = { TextButton(onClick = { helpRow = null }) { Text("Close") } },
                    title = { Text(r.name) },
                    text = { Text(desc) },
                )
            }
            vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Text(
                "Normal ranges are general guides for a warm engine and vary by car. A flag means look closer, not necessarily a fault. " +
                    "Check a box on the right to add that reading to the Graph tab.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (vm.extCommands.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Text(
                    "Vehicle-specific (${vm.extRepo})", style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                )
                if (vm.extRows.isEmpty()) {
                    Text("Reading…", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                } else {
                    Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                        vm.extRows.forEach { r ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Text(r.name, Modifier.weight(0.6f), style = MaterialTheme.typography.bodySmall)
                                Text(r.value, Modifier.weight(0.4f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
            run {
                // Just the entry point - once a session is starting, open or stopping,
                // PsaSessionPage takes over the whole screen instead (see the gate at the top
                // of LivePage), so nothing here needs to handle that state.
                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                TextButton(onClick = { vm.startPsaSession() }, modifier = Modifier.padding(top = 4.dp)) {
                    Text("Start PSA engine ECU session (experimental)")
                }
                vm.psaSessionInfo?.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        } else {
            if (vm.graphPids.isEmpty()) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Text(
                        "Nothing checked yet. Switch to Table and check a few readings to graph them here.",
                        textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            } else {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    val byPid = vm.live.associateBy { it.pid }
                    vm.graphPids.forEach { pid ->
                        val row = byPid[pid]
                        Spacer(Modifier.height(8.dp))
                        LiveGraphCard(vm, pid, row?.name ?: "PID %02X".format(pid), row?.value)
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { vm.clearGraphs() }) { Text("Clear all") }
                }
            }
        }
    }
}

/**
 * Full-screen view for a PSA engine-ECU session: starting, live, and stopping all land here
 * (see the gate in [LivePage]), so there's never stale generic-PID data left on screen behind
 * it. Kept deliberately minimal - status line, Stop button, the live values, and the one
 * warning/disclaimer line pushed to the very bottom, out of the way, rather than mixed in with
 * the readings.
 */
@Composable
private fun PsaSessionPage(vm: ObdViewModel, ok: Color) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        if (!vm.psaSessionActive) {
            // Starting (before the session is confirmed open) or stopping-and-reconnected-away-
            // from (psaBusy clears only after stopPsaSession's reconnect finishes).
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    if (vm.psaBusy) "Connecting…" else (vm.psaSessionInfo?.error ?: "Reading…"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            val r = vm.psaSessionInfo
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Engine ECU (PSA)", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { vm.stopPsaSession() }, enabled = !vm.psaBusy) {
                    Text(if (vm.psaBusy) "Stopping…" else "Stop")
                }
            }
            Text(
                if (r?.confirmed == true) "Confirmed - part number ${r.softwareReference} matches a documented SID803/SID803A ECU."
                else "* Unconfirmed - part number ${r?.softwareReference ?: "unknown"} isn't one PSA-RE documents, " +
                    "so these numbers come from a related ECU's layout and may be wrong for your car.",
                style = MaterialTheme.typography.bodySmall,
                color = if (r?.confirmed == true) ok else MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            )
            if (vm.psaValues.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("Reading…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    vm.psaValues.forEach { (name, value, unit) ->
                        key(name) {
                            // Each poll reads a fresh raw value, so without this the number just
                            // snaps straight to it every ~1s - noticeably choppier than EOBD
                            // Facile's feel. Tweening it in over roughly one poll interval reads
                            // as a smooth live gauge instead of a sequence of jump-cuts, which is
                            // purely cosmetic - it doesn't change what's actually been read from
                            // the car, only how the number moves on screen. Skipped for unitless
                            // fields (flags/raw codes, e.g. "Cooling fan relay active") since those
                            // are discrete states, not physical quantities - animating 0 into 1
                            // would show a meaningless fractional value partway through.
                            val animated = if (unit.isEmpty()) value else {
                                val a by animateFloatAsState(value.toFloat(), tween(900), label = name)
                                a.toDouble()
                            }
                            val shown = if (animated == Math.rint(animated)) "%.0f".format(animated) else "%.2f".format(animated)
                            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                Text((if (r?.confirmed == true) "" else "* ") + name, Modifier.weight(0.6f))
                                Text("$shown $unit", Modifier.weight(0.4f), fontWeight = FontWeight.SemiBold)
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
        }
        // Pushed to the very bottom, de-emphasized - explicitly requested ("I'll know it's
        // there") rather than removed outright.
        Text(
            "This switches the adapter to this ECU's own mode, so ordinary readings pause while " +
                "it's open. Tap Stop when done - the app reconnects and goes back to normal on its own.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@Composable
private fun RowScope.HeaderCell(text: String, weight: Float) {
    Text(text, Modifier.weight(weight), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A simple in-memory line graph of one Live reading over the last ~2 minutes. Nothing is saved to disk. */
@Composable
private fun LiveGraphCard(vm: ObdViewModel, pid: Int, name: String, currentValueText: String?) {
    val samples = vm.graphSamples[pid].orEmpty()
    val lineColor = MaterialTheme.colorScheme.primary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text(name, style = MaterialTheme.typography.titleSmall)
                    if (currentValueText != null) Text(currentValueText, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                }
                TextButton(onClick = { vm.toggleGraph(pid) }) { Text("Remove") }
            }
            if (samples.size < 2) {
                Text("Collecting readings…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val lo = samples.min(); val hi = samples.max()
                val span = (hi - lo).takeIf { it > 0.0001 } ?: 1.0
                Canvas(Modifier.fillMaxWidth().height(120.dp).padding(vertical = 4.dp)) {
                    val w = size.width; val h = size.height
                    // midline guide
                    drawLine(gridColor, Offset(0f, h / 2), Offset(w, h / 2), strokeWidth = 1f)
                    val stepX = if (samples.size > 1) w / (samples.size - 1) else w
                    val points = samples.mapIndexed { i, v ->
                        val norm = ((v - lo) / span).toFloat() // 0..1, low at bottom
                        Offset(i * stepX, h - norm * h)
                    }
                    for (i in 0 until points.size - 1) {
                        drawLine(lineColor, points[i], points[i + 1], strokeWidth = 4f, cap = StrokeCap.Round)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("min %.1f".format(lo), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("now %.1f".format(samples.last()), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    Text("max %.1f".format(hi), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Freeze frame

@Composable
fun FreezePage(vm: ObdViewModel) {
    LaunchedEffect(Unit) { if (!vm.freezeLoaded) vm.loadFreeze() }
    val dtc = vm.freezeDtc
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            !vm.freezeLoaded -> Text("Reading…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            dtc == null -> Text("No freeze frame stored.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> {
                Text("Recorded when $dtc was set", style = MaterialTheme.typography.titleMedium)
                HorizontalDivider()
                vm.freezeRows.forEach { (name, value) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text(name, Modifier.weight(0.6f))
                        Text(value, Modifier.weight(0.4f), fontWeight = FontWeight.SemiBold)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
        vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        OutlinedButton(onClick = { vm.loadFreeze() }, enabled = !vm.freezeLoading) {
            Text(if (vm.freezeLoading) "Reading…" else "Read again")
        }
    }
}

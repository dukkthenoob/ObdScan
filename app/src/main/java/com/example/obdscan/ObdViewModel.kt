package com.example.obdscan

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.obdscan.ble.BleTransport
import com.example.obdscan.data.SavedScan
import com.example.obdscan.data.Store
import com.example.obdscan.data.WatchItem
import com.example.obdscan.demo.DemoScenario
import com.example.obdscan.demo.SimulatedCar
import com.example.obdscan.obd.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Conn { DISCONNECTED, CONNECTING, CONNECTED }

data class LiveRow(val name: String, val value: String, val normal: String, val status: Status, val pid: Int = -1)

@SuppressLint("MissingPermission") // permissions are requested in the UI before scanning/connecting
class ObdViewModel(app: Application) : AndroidViewModel(app) {
    private val transport = BleTransport(app)
    private var session = ObdSession(transport)
    private var supported: Set<Int> = emptySet()
    private var sim: SimulatedCar? = null
    private var lastDevice: BluetoothDevice? = null
    private var reconnectJob: Job? = null

    /** The demo car in use, or null when connected to a real adapter. */
    var demo by mutableStateOf<DemoScenario?>(null)
        private set
    var reconnecting by mutableStateOf(false)
        private set
    private val liveValues = mutableMapOf<Int, Double?>()
    private var liveCycle = 0

    /**
     * The adapter is a single serial link: only one command sequence may be in flight at a time.
     * Each of [send]'s own calls is already individually safe, but several of our operations are
     * MULTI-command sequences that temporarily repoint the adapter's header/filter state (the PSA
     * probes, the module scan) - if another coroutine's commands land in the middle of one of
     * those sequences, the adapter answers with its state pointed at the wrong module, and once
     * confused can start dumping raw, unfiltered CAN frames instead of normal replies (confirmed
     * from a real debug log: this happened when the just-connected PSA-detect probe raced the
     * Codes/Overview tabs' own loads, and the adapter never recovered for the rest of the drive).
     * Every top-level operation that talks to [session] acquires this before doing so.
     */
    private val opLock = Mutex()

    var conn by mutableStateOf(Conn.DISCONNECTED)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var deviceName by mutableStateOf("")
        private set
    val devices = mutableStateListOf<BluetoothDevice>()

    // Codes page
    var mil by mutableStateOf<MilInfo?>(null)
        private set
    val codes = mutableStateMapOf<CodeKind, List<String>>()
    val codeInfo = mutableStateMapOf<String, CodeInfo>()
    var dbAvailable by mutableStateOf(true)
        private set
    var defsLoading by mutableStateOf(false)
        private set
    var codesLoading by mutableStateOf(false)
        private set

    // Live page
    var live by mutableStateOf<List<LiveRow>>(emptyList())
        private set
    var engineState by mutableStateOf(EngineState.UNKNOWN)
        private set

    // Live data graph: any number of checked readings, each kept in memory only (nothing written to disk).
    var graphPids by mutableStateOf<Set<Int>>(emptySet())
        private set
    var graphSamples by mutableStateOf<Map<Int, List<Double>>>(emptyMap())
        private set

    fun toggleGraph(pid: Int) {
        if (pid in graphPids) {
            graphPids = graphPids - pid
            graphSamples = graphSamples - pid
        } else {
            graphPids = graphPids + pid
            graphSamples = graphSamples + (pid to emptyList())
        }
    }

    fun clearGraphs() { graphPids = emptySet(); graphSamples = emptyMap() }

    // Vehicle-specific data (OBDb / Mode 22), read-only
    var extCommands by mutableStateOf<List<ExtCommand>>(emptyList())
        private set
    var extRows by mutableStateOf<List<LiveRow>>(emptyList())
        private set
    var extRepo by mutableStateOf<String?>(null)
        private set
    var extSearching by mutableStateOf(false)
        private set
    var extResults by mutableStateOf<List<String>>(emptyList())
        private set
    var extBusy by mutableStateOf(false)
        private set
    var extError by mutableStateOf<String?>(null)
        private set

    // Freeze frame page
    var freezeDtc by mutableStateOf<String?>(null)
        private set
    var freezeRows by mutableStateOf<List<Pair<String, String>>>(emptyList())
        private set
    var freezeLoaded by mutableStateOf(false)
        private set
    var freezeLoading by mutableStateOf(false)
        private set

    init {
        transport.onDisconnected = {
            viewModelScope.launch { if (demo == null && conn == Conn.CONNECTED) reconnect() }
        }
    }

    fun showMessage(m: String?) { message = m }

    fun startScan() {
        endScan()
        devices.clear(); message = null
        transport.startScan { d -> if (d.name != null && devices.none { it.address == d.address }) devices.add(d) }
        scanning = true
        scanTimeout = viewModelScope.launch {
            delay(12_000)
            transport.stopScan(); scanning = false
            if (devices.isEmpty()) message = "No adapters found. Make sure it is plugged in with the ignition on, then scan again."
        }
    }

    fun connect(d: BluetoothDevice) = viewModelScope.launch {
        endScan()
        stopDemo()
        conn = Conn.CONNECTING; message = "Connecting…"
        try {
            transport.connect(d)
            lastDevice = d
            bringUp(d.name ?: "Adapter")
        } catch (e: Exception) {
            transport.close(); resetData(); conn = Conn.DISCONNECTED; message = "Could not connect: ${e.message}"
        }
    }

    fun startDemo(scenario: DemoScenario) = viewModelScope.launch {
        endScan()
        stopDemo()
        val car = SimulatedCar(scenario)
        sim = car
        session = ObdSession(car)
        demo = scenario
        conn = Conn.CONNECTING; message = "Starting demo…"
        try {
            bringUp("Demo: ${scenario.label}")
        } catch (e: Exception) {
            stopDemo(); resetData(); conn = Conn.DISCONNECTED; message = "Demo failed: ${e.message}"
        }
    }

    private suspend fun bringUp(name: String) {
        message = "Starting up…"
        session.initialise()
        supported = session.supportedPids()
        session.probeFeatures()
        check(supported.isNotEmpty()) { "The adapter connected but the car didn't answer. Turn the ignition on and try again." }
        caps = Capabilities(
            protocol = runCatching { session.send("ATDP") }.getOrDefault("").lines().firstOrNull().orEmpty()
                .replace("AUTO, ", "").ifBlank { "unknown" },
            liveCount = supported.count { it in Pids.byId },
            mode06 = runCatching { session.supportsMode06() }.getOrDefault(false),
            systemsScan = runCatching { session.isCan11() }.getOrDefault(false),
        )
        deviceName = name
        message = null
        conn = Conn.CONNECTED
        // NOT auto-run here anymore: confirmed from three separate real debug logs that the PSA
        // probe's AT-command burst (header/filter/flow-control reconfiguration) reliably leaves
        // this adapter unresponsive for the commands that follow it, every time it runs - not an
        // occasional bad-connection coincidence. Running it automatically on every single
        // connection meant Codes and Overview (which load right after) paid that cost on every
        // car, PSA or not. It's a manual, explicit action on the Live tab instead now, so the risk
        // only applies when someone actually wants that experimental reading.
        viewModelScope.launch {
            loadCodes().join(); loadOverview().join()
            try { addScan(makeSnapshot("scan")) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { /* history is a bonus; never block the connection */ }
        }
    }

    private fun stopDemo() {
        sim?.stop(); sim = null; demo = null
        session = ObdSession(transport)
    }

    fun disconnect() {
        reconnectJob?.cancel(); reconnecting = false
        transport.close(); stopDemo(); resetData(); conn = Conn.DISCONNECTED; message = null
    }

    /** The Bluetooth link dropped while connected: try to get it back before giving up. */
    private fun reconnect() {
        val d = lastDevice
        if (d == null) { resetData(); conn = Conn.DISCONNECTED; message = "The adapter disconnected."; return }
        reconnectJob?.cancel()
        reconnectJob = viewModelScope.launch {
            reconnecting = true
            var ok = false
            for (attempt in 1..6) {
                message = "Connection lost. Reconnecting ($attempt/6)…"
                delay(2_000)
                try {
                    transport.connect(d)
                    opLock.withLock {
                        session.initialise()
                        supported = session.supportedPids()
                        check(supported.isNotEmpty()) { "no answer from the car" }
                        session.probeFeatures()
                    }
                    ok = true
                    break
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) { transport.close() }
            }
            reconnecting = false
            if (ok) message = null
            else {
                resetData(); conn = Conn.DISCONNECTED
                message = "Could not reconnect. Check that the adapter is still plugged in and the ignition is on."
            }
        }
    }

    private fun resetData() {
        supported = emptySet(); liveValues.clear(); liveCycle = 0; mil = null; codes.clear(); live = emptyList(); error = null
        extRows = emptyList()
        clearGraphs()
        freezeDtc = null; freezeRows = emptyList(); freezeLoaded = false; engineState = EngineState.UNKNOWN
        scanJob?.cancel(); batteryJob?.cancel()
        caps = null; mode06 = null; vehicleCheck = null
        overview = null; modules.clear(); scanProgress = null; scanBusy = false; systemsSupported = null
        battery = BatteryResult(); batteryRunning = false; batteryMsg = ""
        psaSessionInfo = null; psaBusy = false; psaSessionActive = false; psaValues = emptyList()
    }

    fun loadCodes() = viewModelScope.launch {
        codesLoading = true; error = null
        try {
            opLock.withLock {
                mil = session.readMil()
                for (k in CodeKind.entries) codes[k] = session.readCodes(k)
            }
            codesLoading = false
            val all = codes.values.flatten().distinct()
            if (all.isNotEmpty()) {
                defsLoading = true
                codeInfo.putAll(CodeDb.lookup(getApplication<Application>(), all))
                dbAvailable = CodeDb.available
            }
        } catch (e: Exception) { error = e.message } finally { codesLoading = false; defsLoading = false }
    }

    fun loadFreeze() = viewModelScope.launch {
        freezeLoading = true; error = null
        try {
            opLock.withLock {
                val dtc = session.freezeFrameDtc()
                freezeRows = if (dtc == null) emptyList() else Pids.all.filter { it.pid in supported }.mapNotNull { def ->
                    session.readPid(def.pid, freezeFrame = true)?.let { def.name to def.format(it) }
                }
                freezeDtc = dtc; freezeLoaded = true
            }
        } catch (e: Exception) { error = e.message } finally { freezeLoading = false }
    }

    /**
     * One live-data cycle. Every supported reading is read every cycle - PIDs are combined into as
     * few CAN requests as possible (readPids), so this stays fast rather than staggering some
     * readings onto a slower schedule, which was making the page feel laggy and uneven.
     */
    suspend fun pollLive() {
        try {
            val defs = Pids.all.filter { it.pid in supported }
            liveCycle++
            // Confirmed from a real debug log: LivePage's own loop picks pollLive() vs. pollPsaLive()
            // before calling either, but a call already queued on opLock can still be sitting there
            // when a PSA session opens or closes around it, so it's worth a second check once this
            // call actually gets the lock - a few stray generic requests hit the PSA-addressed ECU
            // right after a session opened (harmless: a clean rejection, not corruption, but wasted).
            val got = opLock.withLock { if (psaSessionActive) emptyMap() else session.readPids(defs.map { it.pid }) }
            for (def in defs) liveValues[def.pid] = got[def.pid]?.let { def.value(it) }

            if (graphPids.isNotEmpty()) {
                val updated = graphSamples.toMutableMap()
                for (gp in graphPids) {
                    liveValues[gp]?.let { v -> updated[gp] = ((updated[gp] ?: emptyList()) + v).takeLast(120) }
                }
                graphSamples = updated
            }

            val rpm = liveValues[0x0C]
            val speed = liveValues[0x0D]
            val state = when {
                rpm == null -> EngineState.UNKNOWN
                rpm < 100 -> EngineState.OFF
                speed == null -> EngineState.UNKNOWN
                speed < 1 -> EngineState.IDLE
                else -> EngineState.DRIVING
            }
            engineState = state
            live = defs.map { def ->
                val v = liveValues[def.pid]
                LiveRow(
                    name = def.name,
                    value = v?.let { def.display(it) } ?: "n/a",
                    normal = def.rangeFor(state, fuelType)?.text() ?: "—",
                    status = if (v == null) Status.NONE else def.status(v, state, fuelType),
                    pid = def.pid,
                )
            }
            error = null
            if (extCommands.isNotEmpty() && liveCycle % 25 == 0) pollExtendedOnce()
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) { error = e.message }
    }

    /** One slow pass over the vehicle-specific (Mode 22) signals, if a profile is loaded. Read-only. */
    private suspend fun pollExtendedOnce() {
        val rows = mutableListOf<LiveRow>()
        for (cmd in extCommands) {
            val data = try { opLock.withLock { session.readExtended(cmd.hdr, cmd.did) } } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            for (sig in cmd.signals) {
                rows += LiveRow(
                    name = sig.name,
                    value = if (data != null) ExtendedProfile.display(sig, data) else "n/a",
                    normal = "—",
                    status = Status.NONE,
                )
            }
        }
        extRows = rows
    }


    // ---------------------------------------------------------------- Definitions download
    var defsDownloading by mutableStateOf(false)
        private set

    fun downloadDefinitions() = viewModelScope.launch {
        defsDownloading = true; error = null
        try {
            CodeDb.download(getApplication<Application>())
            dbAvailable = true
            val all = (codes.values.flatten() + modules.flatMap { m -> m.dtcs.map { it.code.substringBefore('-') } }).distinct()
            if (all.isNotEmpty()) codeInfo.putAll(CodeDb.lookup(getApplication<Application>(), all))
        } catch (e: Exception) { error = "Download failed: ${e.message}" } finally { defsDownloading = false }
    }

    // ---------------------------------------------------------------- Overview
    var overview by mutableStateOf<Overview?>(null)
        private set

    fun loadOverview() = viewModelScope.launch {
        try {
            opLock.withLock {
                overview = Overview(
                    session.readVin(), session.readVoltage(), session.readReadiness(),
                    runCatching { session.readCalibrationId() }.getOrNull(),
                    runCatching { session.readCvn() }.getOrNull(),
                    runCatching { session.readEcuName() }.getOrNull(),
                    runCatching { session.readFuelTypePid() }.getOrNull(),
                )
            }
        }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message }
    }

    // ---------------------------------------------------------------- Vehicle-specific data (Mode 22 / OBDb)

    /** Best-effort guess at the car's make from its VIN, to pre-fill the profile search box. */
    val guessedMake: String? get() = Vin.guessMake(overview?.vin)

    fun searchVehicleProfiles(make: String) = viewModelScope.launch {
        extSearching = true; extError = null
        try { extResults = VehicleProfile.search(make) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { extError = e.message; extResults = emptyList() }
        finally { extSearching = false }
    }

    fun selectVehicleProfile(repo: String) = viewModelScope.launch {
        extBusy = true; extError = null
        try {
            extCommands = VehicleProfile.select(getApplication<Application>(), repo)
            extRepo = repo; extRows = emptyList(); extResults = emptyList()
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) { extError = "Could not load that vehicle's data: ${e.message}" }
        finally { extBusy = false }
    }

    fun removeVehicleProfile() {
        VehicleProfile.clearSelection(getApplication<Application>())
        extCommands = emptyList(); extRows = emptyList(); extRepo = null
    }

    // ------------------------------------------------- PSA engine ECU (experimental, see PsaCmm)
    /** True only while opening or closing a PSA session - brief, not the whole time it's open. */
    var psaBusy by mutableStateOf(false)
        private set

    /** Set once, when [startPsaSession] opens the session - identification, not live values. */
    var psaSessionInfo by mutableStateOf<ObdSession.PsaSessionResult?>(null)
        private set

    /**
     * True for as long as a PSA session is open. While this is true, [LivePage]'s own polling loop
     * calls [pollPsaLive] instead of [pollLive] - the two can't run at once, because opening this
     * session repoints the adapter's header/filter/flow-control at a different ECU entirely. This
     * stays true until [stopPsaSession] is called; there's no timeout or automatic cutoff, so the
     * reading is genuinely live for as long as the person is looking at it, same as the Overview
     * tab's live PIDs - just not at the same time as those PIDs, which this car's engine ECU has no
     * way to do (see [stopPsaSession] for how that was confirmed, not assumed).
     */
    var psaSessionActive by mutableStateOf(false)
        private set

    /** Latest live reading from [pollPsaLive], kept from the last successful poll on a transient miss. */
    var psaValues by mutableStateOf<List<Triple<String, Double, String>>>(emptyList())
        private set

    fun startPsaSession() = viewModelScope.launch {
        psaBusy = true; psaSessionInfo = null; psaValues = emptyList()
        try {
            opLock.withLock {
                val r = session.openPsaSession()
                psaSessionInfo = r
                if (r.error == null) {
                    psaSessionActive = true
                    psaValues = session.readPsaLiveOnce()
                }
            }
        }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { psaSessionInfo = ObdSession.PsaSessionResult(false, null, e.message) }
        finally { psaBusy = false }
    }

    /** Called repeatedly by [LivePage] while [psaSessionActive] is true - see its doc for why. */
    suspend fun pollPsaLive() {
        try {
            // Confirmed from a real debug log: a poll queued on opLock just before Stop is tapped
            // can still be waiting when stopPsaSession's own close-and-reconnect finishes and frees
            // the lock, so without this check it goes ahead and sends all seven reads to the
            // now-reconnected, generic-mode adapter - seven clean NO DATA replies, ~1.4 wasted
            // seconds, no corruption, but no reason to let it happen now that it's been seen.
            val got = opLock.withLock { if (!psaSessionActive) emptyList() else session.readPsaLiveOnce() }
            if (got.isNotEmpty()) psaValues = got // keep showing the last good reading on a transient miss
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) { /* same: keep the last good reading rather than blank the section */ }
    }

    fun stopPsaSession() = viewModelScope.launch {
        psaBusy = true
        try {
            opLock.withLock {
                session.closePsaSession()
                reconnectAfterPsa()
                // Flipped here, inside the same lock, rather than in the outer finally below: a
                // pollPsaLive() call queued on this same lock checks this flag the instant it gets
                // in, so it has to already be false by then, not just "probably" set a moment later.
                psaSessionActive = false
            }
        } finally {
            psaBusy = false
        }
    }

    /**
     * A full reconnect, run right after [closePsaSession] - not a dropped-connection recovery (see
     * [reconnect]), a deliberate one. Confirmed from a real debug log AND from a real Bluetooth
     * capture of EOBD Facile hitting the identical wall on the same car: this ECU's manufacturer
     * diagnostic session gives no software way to cleanly resume generic OBD-II reads afterward, in
     * either app - not a bug in this app's teardown, a limitation of the ECU itself. EOBD Facile
     * sidesteps it by never mixing this ECU's readings with generic ones in the same connection (it
     * reconnects when you switch away from that screen); this does the same thing automatically
     * instead of leaving it to the person to notice and reconnect by hand. Runs inside the same
     * opLock as the close, so nothing else can touch the adapter mid-reconnect. Deliberately doesn't
     * touch codes/overview/scan history - only the transport and session need redoing.
     */
    private suspend fun reconnectAfterPsa() {
        val d = lastDevice ?: return
        message = "Reconnecting…"
        for (attempt in 1..3) {
            try {
                transport.close()
                // This 300ms is the only part of the reconnect gap this app controls - checked
                // BleTransport.connect()/close() themselves and neither adds any artificial delay
                // of its own. Android's BLE stack is known to misbehave if a new connectGatt() is
                // issued before the previous disconnect/close has actually settled, so this still
                // leaves it a moment rather than racing it at 0ms. The remaining ~1s or so seen in
                // real logs is genuine GATT negotiation time on the adapter/phone's BLE stack, not
                // something sitting in this app's code to trim further.
                delay(300)
                transport.connect(d)
                session.initialise()
                supported = session.supportedPids()
                session.probeFeatures()
                message = null
                return
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { /* try again */ }
        }
        message = "Reconnected to the adapter, but the car didn't answer afterward. Try Reconnect from the menu."
    }

    // ---------------------------------------------------------------- Guided checks
    /** One-off read of a few live values (only the ones the car supports). */
    suspend fun snapshot(pids: List<Int>): Map<Int, Double> {
        val got = opLock.withLock { session.readPids(pids.filter { it in supported }) }
        return got.mapNotNull { (pid, raw) -> Pids.byId[pid]?.value(raw)?.let { pid to it } }.toMap()
    }

    // ---------------------------------------------------------------- All-systems scan
    val modules = mutableStateListOf<ModuleEntry>()
    var scanProgress by mutableStateOf<Float?>(null)
        private set
    var scanBusy by mutableStateOf(false)
        private set
    var systemsSupported by mutableStateOf<Boolean?>(null)
        private set
    private var scanJob: Job? = null

    fun discoverModules(thorough: Boolean = false) {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            scanBusy = true; error = null; modules.clear()
            try {
                opLock.withLock {
                    if (!session.isCan11()) { systemsSupported = false; return@withLock }
                    systemsSupported = true
                    scanProgress = 0f
                    val found = session.discoverModules(thorough) { i, n -> scanProgress = i.toFloat() / n }
                    modules.addAll(found.map { ModuleEntry(it) })
                    if (found.isEmpty()) error = "No modules answered."
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { error = e.message
            } finally { scanProgress = null; scanBusy = false }
        }
    }

    fun toggleModule(id: Int) {
        val i = modules.indexOfFirst { it.id == id }
        if (i >= 0) modules[i] = modules[i].copy(selected = !modules[i].selected)
    }

    fun readSelectedModules() {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            scanBusy = true; error = null
            try {
                for (i in modules.indices) {
                    val m = modules[i]
                    if (!m.selected) continue
                    modules[i] = m.copy(state = "Reading…", dtcs = emptyList())
                    val r = try { opLock.withLock { session.readModuleDtcs(m.id) } }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { ModuleRead(null, listOf("error: ${e.message}")) }
                    val d = r.dtcs
                    modules[i] = m.copy(
                        state = when {
                            d == null -> "Could not read (the module didn't answer the fault-code requests)"
                            d.isEmpty() -> "No fault codes"
                            else -> "${d.size} fault code(s)"
                        },
                        dtcs = d ?: emptyList(),
                        log = r.log,
                    )
                }
                val base = modules.flatMap { m -> m.dtcs.map { it.code.substringBefore('-') } }.distinct()
                if (base.isNotEmpty()) codeInfo.putAll(CodeDb.lookup(getApplication<Application>(), base))
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { error = e.message
            } finally { scanBusy = false }
        }
    }

    fun cancelScan() { scanJob?.cancel(); scanBusy = false; scanProgress = null }

    // ---------------------------------------------------------------- Battery & charging test
    var battery by mutableStateOf(BatteryResult())
        private set
    var batteryRunning by mutableStateOf(false)
        private set
    var batteryMsg by mutableStateOf("")
        private set
    private var batteryJob: Job? = null

    fun startBatteryTest() {
        batteryJob?.cancel()
        batteryJob = viewModelScope.launch {
            batteryRunning = true; battery = BatteryResult(); error = null
            try {
                batteryMsg = "Measuring resting voltage. Keep the engine off."
                val rest = mutableListOf<Double>()
                repeat(10) { session.readVoltage()?.let { rest += it }; delay(300) }
                if (rest.isEmpty()) { batteryMsg = "Couldn't read the voltage."; return@launch }
                val resting = rest.average()
                battery = BatteryResult(resting = resting)
                batteryMsg = "Now start the engine and let it idle."
                var minV = resting
                var dip = false
                var runningSince = 0L
                val charge = mutableListOf<Double>()
                val t0 = SystemClock.elapsedRealtime()
                while (SystemClock.elapsedRealtime() - t0 < 25_000) {
                    val v = session.readVoltage() ?: continue
                    val now = SystemClock.elapsedRealtime()
                    if (v < minV) minV = v
                    if (!dip && v < resting - 0.4) dip = true
                    if (dip && runningSince == 0L && v > resting + 0.5) runningSince = now
                    if (runningSince != 0L && now - runningSince > 2_000) charge += v
                    battery = BatteryResult(resting, if (dip) minV else null, if (charge.isNotEmpty()) charge.average() else null)
                    if (runningSince != 0L && now - runningSince > 10_000) break
                }
                batteryMsg = when {
                    !dip -> "No engine start detected. Run the test again and start the engine after the prompt."
                    charge.isEmpty() -> "Start detected, but no charging voltage was seen. Let the engine idle a little longer next time."
                    else -> "Done."
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { error = e.message; batteryMsg = ""
            } finally { batteryRunning = false }
        }
    }

    fun cancelBattery() { batteryJob?.cancel(); batteryRunning = false }


    // ---------------------------------------------------------------- Report for Claude
    var report by mutableStateOf("")
        private set
    var reportBusy by mutableStateOf(false)
        private set

    fun buildReport(notes: String, includeVin: Boolean) {
        viewModelScope.launch {
            reportBusy = true; error = null
            try { report = composeReport(notes, includeVin) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message }
            finally { reportBusy = false }
        }
    }

    // ---------------------------------------------------------------- Debug log (for troubleshooting the app itself)
    /** Every command the app has sent this app-run and what came back, for reporting app bugs. */
    val debugLogCount: Int get() = ObdSession.log.size

    fun exportDebugLog(includeVin: Boolean): String =
        ObdSession.exportLog(BuildConfig.VERSION_NAME, if (includeVin) overview?.vin else null)

    fun clearDebugLog() = ObdSession.clearLog()

    private fun describe(code: String): String {
        val i = codeInfo[code] ?: return ""
        val causes = i.causes.take(3).joinToString("; ") { it.label }
        return " - ${i.title}" + if (causes.isNotBlank()) " (common causes: $causes)" else ""
    }

    private suspend fun composeReport(notes: String, includeVin: Boolean): String {
        if (codes.isEmpty()) loadCodes().join()
        if (overview == null) loadOverview().join()
        val sb = StringBuilder()
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        sb.appendLine("I read my car with an OBD-II scan tool. Please explain what the codes and readings suggest, rank the most likely causes, tell me what to check first and what is safe for me to do myself, and say when it needs a workshop.")
        if (notes.isNotBlank()) { sb.appendLine(); sb.appendLine("My notes: ${notes.trim()}") }
        sb.appendLine()
        sb.appendLine("=== Scan report ($date) ===")
        if (demo != null) sb.appendLine("(Simulated demo data, not a real car.)")
        if (includeVin) overview?.vin?.let { sb.appendLine("VIN: $it") }
        overview?.voltage?.let { sb.appendLine("Battery voltage at the adapter: ${"%.1f".format(it)} V") }
        mil?.let { sb.appendLine("Warning light: ${if (it.milOn) "ON" else "off"} (${it.codeCount} code(s) reported)") }

        sb.appendLine(); sb.appendLine("-- Fault codes --")
        for (k in CodeKind.entries) {
            val list = codes[k] ?: continue
            if (list.isEmpty()) { sb.appendLine("${k.label}: none"); continue }
            sb.appendLine("${k.label}:")
            for (c in list) sb.appendLine("  $c" + describe(c))
        }
        if (modules.any { it.state.isNotBlank() }) {
            sb.appendLine(); sb.appendLine("-- Other modules (all-systems scan) --")
            for (m in modules) {
                if (m.state.isBlank()) continue
                sb.appendLine("Module ${"%03X".format(m.id)}: ${m.state}")
                for (d in m.dtcs) sb.appendLine("  ${d.code}" + describe(d.code.substringBefore('-')))
            }
        }

        sb.appendLine(); sb.appendLine("-- Freeze frame --")
        val dtc = session.freezeFrameDtc()
        if (dtc == null) sb.appendLine("none stored") else {
            sb.appendLine("Recorded when $dtc was set:")
            for (def in Pids.all.filter { it.pid in supported }) {
                val raw = session.readPid(def.pid, freezeFrame = true) ?: continue
                sb.appendLine("  ${def.name}: ${def.format(raw)}")
            }
        }

        sb.appendLine(); sb.appendLine("-- Live readings (one snapshot) --")
        val defs = Pids.all.filter { it.pid in supported }
        val got = session.readPids(defs.map { it.pid })
        val vals = defs.associateWith { d -> got[d.pid]?.let { d.value(it) } }
        val rpm = vals.entries.firstOrNull { it.key.pid == 0x0C }?.value
        val speed = vals.entries.firstOrNull { it.key.pid == 0x0D }?.value
        val state = when {
            rpm == null -> EngineState.UNKNOWN
            rpm < 100 -> EngineState.OFF
            speed == null -> EngineState.UNKNOWN
            speed < 1 -> EngineState.IDLE
            else -> EngineState.DRIVING
        }
        sb.appendLine("Engine state: ${state.label}")
        for ((d, v) in vals) {
            if (v == null) continue
            val r = d.rangeFor(state, fuelType)
            val flag = if (d.status(v, state, fuelType) == Status.CHECK) "  [OUTSIDE usual range]" else ""
            sb.appendLine("  ${d.name}: ${d.display(v)}" + (if (r != null) " (usual: ${r.text()})" else "") + flag)
        }

        if (extCommands.isNotEmpty()) {
            sb.appendLine(); sb.appendLine("-- Vehicle-specific readings ($extRepo) --")
            for (cmd in extCommands) {
                val data = try { session.readExtended(cmd.hdr, cmd.did) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                for (sig in cmd.signals) sb.appendLine("  ${sig.name}: " + if (data != null) ExtendedProfile.display(sig, data) else "n/a")
            }
        }

        overview?.readiness?.let { r ->
            sb.appendLine(); sb.appendLine("-- Self-test monitors --")
            r.monitors.forEach { (n, ok) -> sb.appendLine("  $n: ${if (ok) "complete" else "not complete"}") }
        }
        mode06?.filter { it.pass == false }?.takeIf { it.isNotEmpty() }?.let { f ->
            sb.appendLine(); sb.appendLine("-- Self-test results outside their limits (Mode 06) --")
            f.forEach { t ->
                val lim = when {
                    t.scaledMin != null && t.scaledMax != null -> " (limits ${"%.3f".format(t.scaledMin)} to ${"%.3f".format(t.scaledMax)} ${t.unit})"
                    t.scaledMin != null -> " (min ${"%.3f".format(t.scaledMin)} ${t.unit})"
                    t.scaledMax != null -> " (max ${"%.3f".format(t.scaledMax)} ${t.unit})"
                    else -> ""
                }
                sb.appendLine("  ${midName(t.mid)}, test ${"%02X".format(t.tid)}: value ${"%.3f".format(t.scaledValue)} ${t.unit}$lim")
            }
        }
        battery.resting?.let {
            sb.appendLine(); sb.appendLine("-- Battery test --")
            sb.appendLine("  Resting: ${"%.2f".format(it)} V")
            battery.crankMin?.let { v -> sb.appendLine("  Lowest while starting: ${"%.2f".format(v)} V") }
            battery.charging?.let { v -> sb.appendLine("  Charging (idle): ${"%.2f".format(v)} V") }
        }
        return sb.toString()
    }

    // ---------------------------------------------------------------- Saved scans, history, watchlist, clearing
    val scans = mutableStateListOf<SavedScan>()
    val watch = mutableStateListOf<WatchItem>()
    var notice by mutableStateOf<String?>(null)
        private set
    var scanning by mutableStateOf(false)
        private set
    private var scanTimeout: Job? = null
    var clearBusy by mutableStateOf(false)
        private set
    var clearMsg by mutableStateOf<String?>(null)
        private set

    init {
        Pids.load(getApplication<Application>())
        scans.addAll(Store.loadScans(getApplication<Application>()))
        watch.addAll(Store.loadWatch(getApplication<Application>()))
        extRepo = VehicleProfile.selected(getApplication<Application>())
        if (extRepo != null) extCommands = VehicleProfile.loadCached(getApplication<Application>())
    }

    private fun endScan() { scanTimeout?.cancel(); transport.stopScan(); scanning = false }

    /** VIN when the car gives one, otherwise a stand-in so scans of the same demo car still group together. */
    fun vehicleKey(): String = overview?.vin ?: demo?.let { "DEMO-${it.name}" } ?: "unknown"

    private fun persistScans() {
        val snapshot = scans.toList(); val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) { Store.saveScans(app, snapshot) }
    }

    private fun persistWatch() {
        val snapshot = watch.toList(); val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) { Store.saveWatch(app, snapshot) }
    }

    private suspend fun makeSnapshot(kind: String): SavedScan {
        val dtc = session.freezeFrameDtc()
        val rows = if (dtc == null) emptyList() else Pids.all.filter { it.pid in supported }.mapNotNull { def ->
            session.readPid(def.pid, freezeFrame = true)?.let { def.name to def.format(it) }
        }
        val odo = if (0xA6 in supported) session.readPid(0xA6)?.let { Pids.byId[0xA6]?.value(it) } else null
        val now = System.currentTimeMillis()
        return SavedScan(
            id = now, time = now, vehicle = vehicleKey(), demo = demo != null, kind = kind, milOn = mil?.milOn,
            stored = codes[CodeKind.STORED].orEmpty(), pending = codes[CodeKind.PENDING].orEmpty(),
            permanent = codes[CodeKind.PERMANENT].orEmpty(), freezeDtc = dtc, freezeRows = rows, voltage = overview?.voltage, odometerKm = odo,
        )
    }

    private fun addScan(s: SavedScan) {
        scans.add(0, s)
        while (scans.size > 100) scans.removeAt(scans.size - 1)
        persistScans()
    }

    fun saveScanNow() {
        viewModelScope.launch {
            try { addScan(makeSnapshot("scan")); notice = "Scan saved." }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message }
        }
    }

    fun deleteScan(id: Long) { scans.removeAll { it.id == id }; persistScans() }
    fun deleteDemoScans() { scans.removeAll { it.demo }; persistScans() }

    /** Has this code come back after being cleared with this app? */
    fun returnInfo(code: String): ReturnInfo? {
        val v = vehicleKey()
        val ev = scans.filter { it.vehicle == v && it.kind == "clear" && code in (it.stored + it.pending + it.permanent) }
        return if (ev.isEmpty()) null else ReturnInfo(ev.size, ev.maxOf { it.time })
    }

    /** Codes from the last clear that are not present now (time of the clear, codes). */
    fun clearedNotBack(): Pair<Long, List<String>>? {
        val last = scans.filter { it.vehicle == vehicleKey() && it.kind == "clear" }.maxByOrNull { it.time } ?: return null
        val current = codes.values.flatten().toSet()
        val gone = (last.stored + last.pending + last.permanent).distinct().filter { it !in current }
        return if (gone.isEmpty() || codes.isEmpty()) null else last.time to gone
    }

    fun lastSeen(w: WatchItem): Long? =
        scans.filter { it.vehicle == w.vehicle && w.code in (it.stored + it.pending + it.permanent) }.maxOfOrNull { it.time }

    fun watchItem(code: String): WatchItem? = watch.firstOrNull { it.code == code && it.vehicle == vehicleKey() }

    fun addWatch(code: String, note: String = "") {
        val now = System.currentTimeMillis()
        watch.add(0, WatchItem(now, code, vehicleKey(), note.trim(), "Watching", now, now))
        persistWatch()
    }

    fun addWatchManual(code: String, note: String) = addWatch(code, note)

    fun updateWatch(item: WatchItem, note: String, status: String) {
        val i = watch.indexOfFirst { it.id == item.id }
        if (i >= 0) { watch[i] = item.copy(note = note.trim(), status = status, updated = System.currentTimeMillis()); persistWatch() }
    }

    fun removeWatch(id: Long) { watch.removeAll { it.id == id }; persistWatch() }

    fun loadWatchTitles() = viewModelScope.launch {
        val c = watch.map { it.code }.distinct()
        if (c.isNotEmpty()) codeInfo.putAll(CodeDb.lookup(getApplication<Application>(), c))
    }

    /** Safety checks shown in the clear-codes dialog. Any result with ok == false blocks clearing. */
    suspend fun clearChecks(): List<Finding> = opLock.withLock {
        val out = mutableListOf<Finding>()
        val got = session.readPids(listOf(0x0C, 0x0D).filter { it in supported })
        val rpm = got[0x0C]?.let { Pids.byId[0x0C]?.value(it) }
        val speed = got[0x0D]?.let { Pids.byId[0x0D]?.value(it) }
        out += when {
            demo != null -> Finding("Engine off", "demo", true, "Skipped in demo mode: the simulated engine is always running.")
            rpm == null -> Finding("Engine off", "unknown", null, "This car doesn't report engine speed. Make sure the engine is off and the ignition on.")
            else -> Finding("Engine off", "${fmt(rpm)} rpm", rpm < 50, if (rpm < 50) "Engine is off." else "Switch the engine off and leave the ignition on.")
        }
        out += if (speed == null) Finding("Car stationary", "unknown", null, "Make sure the car is parked.")
        else Finding("Car stationary", "${fmt(speed)} km/h", speed < 1, if (speed < 1) "Parked." else "Stop the car first.")
        val v = session.readVoltage()
        out += if (v == null) Finding("Battery voltage", "unknown", null, "Couldn't read the voltage.")
        else Finding("Battery voltage", "%.1f V".format(v), v >= 11.5, if (v >= 11.5) "Fine." else "Too low to clear codes safely. Charge the battery first.")
        out
    }

    fun clearCodes() {
        viewModelScope.launch {
            clearBusy = true; clearMsg = null; error = null
            try {
                if (clearChecks().any { it.ok == false }) { clearMsg = "Conditions changed, so nothing was cleared. Check the car and try again."; return@launch }
                addScan(makeSnapshot("clear")) // saved BEFORE anything is cleared
                if (!opLock.withLock { session.clearCodes() }) { clearMsg = "The car did not confirm the request. Nothing was changed."; return@launch }
                clearMsg = "Codes cleared. A snapshot of the codes and freeze frame was saved first (see Scan history)."
                freezeLoaded = false; freezeDtc = null; freezeRows = emptyList()
                loadCodes().join(); loadOverview().join()
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { error = e.message
            } finally { clearBusy = false }
        }
    }

    // ---------------------------------------------------------------- Capabilities, self-test results, vehicle check
    var caps by mutableStateOf<Capabilities?>(null)
        private set

    /** Every PID number (standard Mode 01 + any from a loaded vehicle profile) the car answered as supported. */
    val supportedPids: Set<Int>
        get() = supported

    /** Petrol/diesel per the explicit SAE J1979-2 PID 0x51, when the car supports it - see [readFuelTypePid]. */
    private val fuelTypeFromPid51: FuelType?
        get() = when (overview?.fuelTypePid) {
            0x01, 0x09, 0x11 -> FuelType.PETROL // gasoline, bifuel gasoline, hybrid gasoline
            0x04, 0x13, 0x17 -> FuelType.DIESEL // diesel, hybrid diesel, bifuel diesel
            else -> null // unsupported PID, or a value (electric, LPG, hybrid...) this app doesn't show
        }

    /**
     * A second, independent diesel signal: the PSA engine-ECU probe's own [PsaSessionResult.confirmed]
     * flag, which is true only when the connected ECU's own reported software part number exactly
     * matches one PSA-RE documents as a SID803 or SID803A ECU - and both of those are specifically
     * the HDI *diesel* engine-control-unit family for this manufacturer (see PsaCmm's file comment
     * for the sourcing). This is a real identity match, not an inference, so it's trusted the same
     * way as PID 0x51 - unlike the PID 0101 "compression ignition" flag below, which is NOT used
     * to assert a value because it's confirmed wrong on this exact car.
     */
    private val fuelTypeFromPsaMatch: FuelType?
        get() = if (psaSessionInfo?.confirmed == true) FuelType.DIESEL else null

    /**
     * Petrol or diesel. Prefers the explicit PID 0x51, then a confirmed PSA SID803/SID803A ECU
     * match. The old fallback - the "compression ignition" flag in the readiness data (PID 0101)
     * - is NOT used to assert a value anymore: confirmed on a real car (PSA/Citroën HDI diesel)
     * reporting that flag as "petrol" despite being a diesel, i.e. it's wrong, not just imprecise.
     * Asserting "petrol" from a signal already known to be unreliable on at least one real car is
     * worse than saying "unknown". See [fuelTypeConfirmed] for whether this came from a reliable
     * source at all.
     */
    val fuelType: FuelType
        get() = fuelTypeFromPid51 ?: fuelTypeFromPsaMatch ?: FuelType.UNKNOWN

    /** True when [fuelType] came from PID 0x51 or a confirmed PSA ECU match, not an inference. */
    val fuelTypeConfirmed: Boolean
        get() = fuelTypeFromPid51 != null || fuelTypeFromPsaMatch != null

    /** One-line insights when the current set of codes together suggests a shared root cause. */
    val codePatternInsights: List<String>
        get() = CodePatterns.insights(codes.values.flatten())

    var mode06 by mutableStateOf<List<Mode06Test>?>(null)
        private set
    var mode06Busy by mutableStateOf(false)
        private set
    var mode06Progress by mutableStateOf(0f)
        private set
    var vehicleCheck by mutableStateOf<List<Finding>?>(null)
        private set
    var vehicleCheckBusy by mutableStateOf(false)
        private set

    fun loadMode06() {
        viewModelScope.launch {
            mode06Busy = true; mode06Progress = 0f; error = null
            try { mode06 = opLock.withLock { session.readMode06 { mode06Progress = it } } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message }
            finally { mode06Busy = false }
        }
    }

    fun runVehicleCheck() {
        viewModelScope.launch {
            vehicleCheckBusy = true; error = null
            try {
                val v = snapshot(listOf(0xA6, 0x31, 0x4E, 0x4D, 0x21, 0x30))
                val out = mutableListOf<Finding>()
                val odo = v[0xA6]
                if (odo == null) {
                    out += Finding("Odometer (standard reading)", "not provided", null, "This car doesn't share its odometer through the standard OBD readings.")
                } else {
                    out += Finding("Odometer (standard reading)", "${fmt(odo)} km", null)
                    val prev = scans.filter { it.vehicle == vehicleKey() }
                        .mapNotNull { s -> s.odometerKm?.let { s.time to it } }.maxByOrNull { it.second }
                    if (prev == null) {
                        out += Finding("Odometer vs saved scans", "no earlier scan", null, "Future scans of this car will be compared with this one.")
                    } else {
                        val ok = odo >= prev.second - 1
                        out += Finding(
                            "Odometer vs saved scans", if (ok) "consistent" else "LOWER", ok,
                            if (ok) "Not lower than the ${fmt(prev.second)} km saved on ${fmtDate(prev.first)}."
                            else "Lower than the ${fmt(prev.second)} km saved on ${fmtDate(prev.first)}. An odometer should never go down.",
                        )
                    }
                }
                val since = v[0x31]
                if (since == null) {
                    out += Finding("Distance since codes cleared", "not provided", null)
                } else {
                    val recent = since < 50
                    out += Finding(
                        "Distance since codes cleared", "${fmt(since)} km", if (recent) false else null,
                        if (recent) "Very little driving since the codes were cleared or the battery was disconnected. Worth asking why." else "",
                    )
                    if (odo != null && since > odo + 1) {
                        out += Finding("Clear distance vs odometer", "inconsistent", false,
                            "The distance since clearing (${fmt(since)} km) is more than the odometer reading. One of the two values is wrong or has been altered.")
                    }
                }
                v[0x4E]?.let { m -> out += Finding("Time since codes cleared", if (m >= 120) "${fmt(m / 60)} h" else "${fmt(m)} min", null) }
                v[0x30]?.let { w -> out += Finding("Warm-ups since codes cleared", fmt(w), null, "A very low number means the codes were cleared or the battery disconnected recently.") }
                v[0x21]?.let { km -> out += Finding("Driven with warning light on", "${fmt(km)} km", null) }
                v[0x4D]?.let { m -> out += Finding("Time with warning light on", if (m >= 120) "${fmt(m / 60)} h" else "${fmt(m)} min", null) }
                overview?.readiness?.let { r ->
                    val inc = r.monitors.count { !it.second }
                    val together = inc > 0 && since != null && since < 200
                    out += Finding(
                        "Self-test monitors", "$inc of ${r.monitors.size} not complete", if (together) false else null,
                        if (together) "Incomplete monitors together with a short distance since clearing is a typical sign of a recent reset." else "",
                    )
                }
                val perm = codes[CodeKind.PERMANENT]?.size
                if (perm != null) {
                    out += Finding("Permanent codes", "$perm", perm == 0, if (perm > 0) "These survive a normal clear, so they can reveal faults someone tried to hide." else "")
                }
                val cleared = scans.count { it.vehicle == vehicleKey() && it.kind == "clear" }
                if (cleared > 0) out += Finding("Cleared with this app", "$cleared time(s)", null)
                vehicleCheck = out
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { error = e.message
            } finally { vehicleCheckBusy = false }
        }
    }

    override fun onCleared() { transport.close(); sim?.stop() }
}

data class Overview(
    val vin: String?, val voltage: Double?, val readiness: Readiness?,
    val calibrationId: String? = null, val cvn: String? = null, val ecuName: String? = null,
    /** Raw value of the explicit Mode 01 PID 0x51 ("Fuel Type"); null if the car didn't answer it. */
    val fuelTypePid: Int? = null,
)
data class ModuleEntry(val id: Int, val selected: Boolean = true, val state: String = "", val dtcs: List<ModuleDtc> = emptyList(), val log: List<String> = emptyList())
data class BatteryResult(val resting: Double? = null, val crankMin: Double? = null, val charging: Double? = null)

data class ReturnInfo(val count: Int, val lastClear: Long)

data class Capabilities(val protocol: String, val liveCount: Int, val mode06: Boolean, val systemsScan: Boolean)

package com.example.obdscan.obd

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

enum class CodeKind(val label: String, val cmd: String, val prefix: String) {
    STORED("Stored", "03", "43"),
    PENDING("Pending", "07", "47"),
    PERMANENT("Permanent", "0A", "4A"),
}

data class MilInfo(val milOn: Boolean, val codeCount: Int)

/**
 * One self-test result (Mode 06). value/min/max are the car's raw 16-bit numbers; uasid says how to
 * scale them into a real value (volts, seconds, a ratio...) - see [Uas]. A raw limit of 0xFFFF means
 * "no limit given" (a normal and common case, not a car fault).
 */
data class Mode06Test(val mid: Int, val tid: Int, val uasid: Int, val value: Int, val min: Int, val max: Int) {
    val scaledValue: Double get() = Uas.scaled(uasid, value)
    val unit: String get() = Uas.unit(uasid)
    /** False for a scaling ID this app doesn't have in its table (see [pass]). */
    val uasidKnown: Boolean get() = Uas.known(uasid)
    private val noLimits: Boolean get() = (min == 0 && max == 0) || (min == 0xFFFF && max == 0xFFFF)
    val scaledMin: Double? get() = if (noLimits || min == 0xFFFF) null else Uas.scaled(uasid, min)
    val scaledMax: Double? get() = if (noLimits || max == 0xFFFF) null else Uas.scaled(uasid, max)

    /**
     * true = inside the limits, false = outside, null = no verdict possible. That includes an
     * undocumented scaling ID: confirmed on two real cars (a Citroën and an Audi) that an
     * unrecognized uasid's raw min/max bytes don't follow the usual "min <= max" convention at all
     * (one read back min=2816, max=0) - without knowing what those bytes actually mean for that ID,
     * calling the result a pass or a fail would be a guess dressed up as a finding.
     */
    val pass: Boolean?
        get() {
            if (!uasidKnown) return null
            val lo = scaledMin; val hi = scaledMax
            if (lo == null && hi == null) return null
            val v = scaledValue
            return (lo == null || v >= lo) && (hi == null || v <= hi)
        }
}

fun midName(mid: Int): String = when (mid) {
    in 0x01..0x10 -> "Oxygen sensor monitor B${(mid - 1) / 4 + 1}S${(mid - 1) % 4 + 1}"
    in 0x21..0x24 -> "Catalyst monitor, bank ${mid - 0x20}"
    in 0x31..0x34 -> "EGR monitor, bank ${mid - 0x30}"
    in 0x35..0x38 -> "Variable valve timing monitor, bank ${mid - 0x34}"
    0x39 -> "EVAP leak test (large)"
    0x3A -> "EVAP leak test (medium)"
    0x3B -> "EVAP leak test (small)"
    0x3C -> "EVAP leak test (very small)"
    0x3D -> "EVAP purge flow"
    in 0x41..0x50 -> "Oxygen sensor heater B${(mid - 0x41) / 4 + 1}S${(mid - 0x41) % 4 + 1}"
    in 0x61..0x64 -> "Heated catalyst, bank ${mid - 0x60}"
    0x71, 0x72 -> "Secondary air system"
    in 0x81..0x84 -> "Fuel system monitor, bank ${mid - 0x80}"
    0xA1 -> "Misfire monitor (general)"
    in 0xA2..0xAD -> "Misfire, cylinder ${mid - 0xA1}"
    else -> "Test group %02X".format(mid)
}

/**
 * A best-effort label for the handful of Mode 06 test IDs that are documented the same way across
 * several manufacturers' own Mode 06 references (misfire counting is federally specified, which is
 * why those two are consistent; most other test IDs are not, and are left unlabeled rather than
 * guessed). Returns null when we don't have real corroboration - most test IDs fall here.
 */
fun tidName(mid: Int, tid: Int): String? = when {
    mid in 0xA1..0xAD && tid == 0x0B -> "likely: misfire counts, weighted over the last 10 driving cycles"
    mid in 0xA1..0xAD && tid == 0x0C -> "likely: misfire counts, current driving cycle"
    mid in 0x01..0x10 && tid == 0x01 -> "likely: rich-to-lean switch threshold voltage"
    mid in 0x01..0x10 && tid == 0x02 -> "likely: lean-to-rich switch threshold voltage"
    else -> null
}

/** Self-test monitors: name to "complete?" (only monitors the car supports are listed). */
data class Readiness(val monitors: List<Pair<String, Boolean>>, val diesel: Boolean, val rawReply: String = "")

/** A fault code read from one control module. status is the UDS status byte when available. */
data class ModuleDtc(val code: String, val status: Int?, val kind: String? = null)

/** Result of reading one module: null dtcs = it never answered a fault-code request; log = raw replies for troubleshooting. */
data class ModuleRead(val dtcs: List<ModuleDtc>?, val log: List<String>)

/**
 * One entry in the debug transcript (see [ObdSession.log]): a command sent and either the raw
 * reply that came back or the error that was thrown instead (timeout, blocked command, ...).
 * tMs is milliseconds since the app started logging, so a shared timeline survives reconnects.
 */
data class LogEntry(val tMs: Long, val sent: String, val reply: String?, val error: String?)

/** One command in flight at a time. Every command passes through the whitelist first. */
class ObdSession(private val transport: ObdTransport) {
    private val mutex = Mutex()
    private var canMode = false
    private var fastSuffix = false
    private var multiOk = true

    /** Optional digit telling the adapter how many replies to expect, so it doesn't wait out its timeout. */
    private fun suffix() = if (fastSuffix) "1" else ""

    suspend fun send(command: String, timeoutMs: Long = 5_000): String = mutex.withLock {
        val cmd = command.trim().uppercase()
        val t = elapsedMs()
        try {
            require(CommandWhitelist.isAllowed(cmd)) { "Blocked command: $cmd" }
            while (transport.incoming.tryReceive().isSuccess) { /* drop stale data */ }
            transport.write("$cmd\r")
            val buf = StringBuilder()
            try {
                withTimeout(timeoutMs) {
                    while (!buf.contains('>')) buf.append(transport.incoming.receive())
                }
            } catch (e: TimeoutCancellationException) {
                // On a weak/laggy Bluetooth link, the reply we gave up on can still be trickling
                // in - with gaps between fragments - after we've already thrown. If we moved
                // straight on to the next command, those stray bytes would land in THAT command's
                // buffer instead of this one's and corrupt it (confirmed from a real debug log
                // taken on a bad connection: a backlog of several stalled replies all got glued
                // together into one garbled mess once the link recovered). Keep absorbing
                // whatever shows up - discarding it, since it was never going to be read in time
                // anyway - until the link has gone properly quiet, not just momentarily empty.
                // Bounded overall, not just per-gap: if the adapter is actually stuck dumping a
                // continuous, unfiltered stream (the failure mode this is meant to clean up
                // after), it could otherwise never go quiet for a full 600ms and this would hang
                // forever instead of surfacing the error.
                withTimeoutOrNull(4_000) {
                    while (withTimeoutOrNull(600) { transport.incoming.receive() } != null) { /* discard straggler */ }
                }
                throw IOException("No answer within ${timeoutMs / 1000.0} s. Check the adapter and that the ignition is on.")
            }
            val reply = buf.toString().replace(">", "").lines().map { it.trim() }
                .filter { it.isNotEmpty() && it != cmd && it != "SEARCHING..." }
                .joinToString("\n")
            logAppend(LogEntry(t, cmd, reply, null))
            reply
        } catch (e: Exception) {
            logAppend(LogEntry(t, cmd, null, e.message ?: e.toString()))
            throw e
        }
    }

    companion object {
        // Shared across every ObdSession instance (a reconnect creates a new one) so a debug
        // session spans a whole drive, not just until the next dropped connection. This is purely
        // diagnostic record-keeping of what was already sent/received - it never changes what the
        // app sends to the car.
        // At the live-data polling rate (several commands per ~300ms), 6,000 entries was only
        // ~6-7 minutes of buffer - nowhere near a commute. 60,000 covers roughly an hour at the
        // same rate, for a modest ~6-9MB of memory (each entry is just a timestamp and two short
        // strings), which is fine for a feature that's only ever active while actually connected.
        private const val MAX_LOG = 60_000
        private val logStart = System.nanoTime()
        private val _log = mutableListOf<LogEntry>()

        private fun elapsedMs() = (System.nanoTime() - logStart) / 1_000_000

        private fun logAppend(entry: LogEntry) = synchronized(_log) {
            _log += entry
            if (_log.size > MAX_LOG) _log.removeAt(0)
        }

        /** A snapshot of every command sent and reply/error received so far, oldest first. */
        val log: List<LogEntry> get() = synchronized(_log) { _log.toList() }

        fun clearLog() = synchronized(_log) { _log.clear() }

        /** Formats [log] as a plain-text transcript to share for troubleshooting. */
        fun exportLog(appVersion: String, vin: String?): String {
            val sb = StringBuilder()
            sb.appendLine("=== ObdScan debug log ===")
            sb.appendLine("App version: $appVersion")
            if (vin != null) sb.appendLine("VIN: $vin")
            val entries = log
            sb.appendLine("${entries.size} commands recorded (oldest first; time is ms since logging started)")
            sb.appendLine()
            for (e in entries) {
                val result = e.error?.let { "ERROR: $it" }
                    ?: e.reply?.replace("\n", " | ")?.ifBlank { "(empty reply)" }
                    ?: ""
                sb.appendLine("+%7dms  %-16s -> %s".format(e.tMs, e.sent, result))
            }
            return sb.toString()
        }
    }

    suspend fun initialise() {
        send("ATZ", 8_000)
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATSP0")) send(c)
    }

    /** Asks the car which mode-01 PIDs it supports (the 0100/0120/0140... bitmask chain). */
    suspend fun supportedPids(): Set<Int> {
        val out = mutableSetOf<Int>()
        var base = 0
        while (base <= 0xC0) {
            val pid = "%02X".format(base)
            val line = send("01$pid", 15_000).lines().map { it.replace(" ", "") }
                .firstOrNull { it.startsWith("41$pid") && it.length >= 12 } ?: break
            val mask = line.substring(4, 12).toLongOrNull(16) ?: break
            for (i in 0 until 32) if (mask and (1L shl (31 - i)) != 0L) out += base + i + 1
            if (mask and 1L == 0L) break
            base += 0x20
        }
        return out
    }


    /** Detects CAN and whether the adapter accepts the expected-response digit. Both only make live data faster. */
    suspend fun probeFeatures() {
        canMode = send("ATDPN").trim().lastOrNull() in listOf('6', '7', '8', '9')
        fastSuffix = canMode && send("01001").lines().any { it.replace(" ", "").startsWith("4100") }
        multiOk = true
    }

    /** Reads several PIDs, combining them into few requests on CAN. Falls back to one-by-one if the car refuses. */
    suspend fun readPids(pids: List<Int>, timeoutMs: Long = 2_000): Map<Int, ByteArray> {
        val out = mutableMapOf<Int, ByteArray>()
        val groups = if (canMode && multiOk) groupPids(pids) else pids.map { listOf(it) }
        for (g in groups) {
            if (g.size == 1) { readPid(g[0])?.let { out[g[0]] = it }; continue }
            val parsed = readGroup(g, timeoutMs)
            if (parsed != null) out.putAll(parsed)
            else { multiOk = false; for (p in g) readPid(p)?.let { out[p] = it } }
        }
        return out
    }

    // Keep each reply inside one CAN frame (7 bytes) so no multi-frame handling is needed.
    private fun groupPids(pids: List<Int>): List<List<Int>> {
        val groups = mutableListOf<List<Int>>()
        var cur = mutableListOf<Int>()
        var size = 0
        for (p in pids) {
            val len = Pids.byId[p]?.bytes ?: 4
            if (cur.isNotEmpty() && (size + 1 + len > 6 || cur.size >= 6)) { groups += cur; cur = mutableListOf(); size = 0 }
            cur += p; size += 1 + len
        }
        if (cur.isNotEmpty()) groups += cur
        return groups
    }

    private suspend fun readGroup(group: List<Int>, timeoutMs: Long): Map<Int, ByteArray>? {
        val cmd = "01" + group.joinToString("") { "%02X".format(it) } + suffix()
        val line = send(cmd, timeoutMs).lines().map { it.replace(" ", "").uppercase() }
            .firstOrNull { it.startsWith("41") } ?: return null
        var i = 2
        val out = mutableMapOf<Int, ByteArray>()
        for (p in group) {
            val len = Pids.byId[p]?.bytes ?: return null
            if (line.length < i + 2 + len * 2) return null
            if (line.substring(i, i + 2).toIntOrNull(16) != p) return null
            i += 2
            out[p] = line.substring(i, i + len * 2).chunked(2).map { (it.toIntOrNull(16) ?: return null).toByte() }.toByteArray()
            i += len * 2
        }
        return out
    }

    suspend fun supportsMode06(): Boolean =
        reassemble(send("0600", 5_000)).any { it.startsWith("4600") }

    /** Every self-test result the car offers (Mode 06). Read-only. */
    suspend fun readMode06(onProgress: (Float) -> Unit): List<Mode06Test> {
        val mids = mutableListOf<Int>()
        var base = 0
        while (base <= 0xE0) {
            val hex = reassemble(send("06%02X".format(base), 5_000)).firstOrNull { it.startsWith("46%02X".format(base)) } ?: break
            val mask = hex.drop(4).take(8).toLongOrNull(16) ?: break
            for (i in 0 until 32) if (mask and (1L shl (31 - i)) != 0L) mids += base + i + 1
            if (mask and 1L == 0L) break
            base += 0x20
        }
        val real = mids.filter { it % 0x20 != 0 }
        val tests = mutableListOf<Mode06Test>()
        for ((n, mid) in real.withIndex()) {
            onProgress(n.toFloat() / real.size)
            val hex = reassemble(send("06%02X".format(mid), 5_000)).firstOrNull { it.startsWith("46%02X".format(mid)) } ?: continue
            hex.drop(4).chunked(16).filter { it.length == 16 }.forEach { e ->
                fun b(i: Int) = e.substring(i * 2, i * 2 + 2).toInt(16)
                tests += Mode06Test(mid, b(0), b(1), b(2) * 256 + b(3), b(4) * 256 + b(5), b(6) * 256 + b(7))
            }
        }
        onProgress(1f)
        return tests
    }

    /** One manufacturer-specific identifier (Mode 22), from the profile matched to this vehicle. Read-only. */
    suspend fun readExtended(hdr: Int, did: String): ByteArray? {
        try {
            send("ATSH%03X".format(hdr))
            for (hex in reassemble(send("22$did", 4_000))) {
                if (hex.startsWith("62$did")) {
                    return hex.drop(6).chunked(2).mapNotNull { it.toIntOrNull(16)?.toByte() }.toByteArray()
                }
            }
            return null
        } finally { withContext(NonCancellable) { runCatching { send("ATSH7DF") } } }
    }

    /** Result of a best-effort PSA engine-ECU read. See [PsaCmm] for what "confirmed" actually means. */
    data class PsaCmmResult(
        val confirmed: Boolean,
        val softwareReference: String?,
        val values: List<Triple<String, Double, String>>,
        val error: String? = null,
    )

    /**
     * Best-effort read from a PSA/Citroën/Peugeot diesel engine ECU using PSA's own proprietary
     * protocol (not SAE J1979). See [PsaCmm] for sourcing and the honesty caveat: this only ever
     * reads, and [PsaCmmResult.confirmed] tells the caller whether the connected ECU's own
     * reported part number actually matches a documented one, or whether this is an untested
     * guess borrowed from a closely related ECU that must be shown to the person as such.
     */
    suspend fun readPsaCmm(): PsaCmmResult {
        try {
            // This exact sequence - CAN mask/filter plus explicit flow control, rather than the
            // simpler ATCRA this app used before - is copied from a real captured session of
            // EOBD Facile reading this exact car, because that is the sequence actually proven to
            // get a reply from this ECU. A short pause after each one: confirmed from three real
            // debug logs that firing these back-to-back as fast as the serial link allows reliably
            // leaves the adapter unresponsive for everything that follows, even though each one
            // acknowledges "OK" immediately - the adapter's firmware likely needs a moment to
            // actually apply a header/filter/flow-control change to its CAN controller, not just
            // echo the command. Each line is one more point where it can get out of sync, so this
            // read stays a deliberate, occasional tap rather than something run on every connection.
            send("ATSH%03X".format(PsaCmm.REQUEST_HDR)); delay(30)
            send("ATCM7FF"); delay(30)
            send("ATCF%03X".format(PsaCmm.RESPONSE_HDR)); delay(30)
            send("ATCAF1"); delay(30)
            send("ATCFC1"); delay(30)
            send("ATFCSD300000"); delay(30)
            send("ATFCSH%03X".format(PsaCmm.REQUEST_HDR)); delay(30)
            send("ATFCSM1"); delay(30)

            // The real EOBD Facile capture sends two throwaway requests before the session
            // command: a legacy bare "81" (StartCommunication - this ECU answers it positively,
            // and apparently needs to see it before it will answer anything else), then "1003"
            // (the standard UDS extended-session request, which this ECU actually *rejects* with
            // a negative response, but still needs to have been asked). Skipping straight to the
            // PSA-specific 10C0 - which is what this app did before - got a clean NO DATA every
            // time, even with the identical header/filter/flow-control setup above. Neither
            // reply is used for anything; this is purely about the ECU having seen them first.
            runCatching { send("81") }
            runCatching { send("1003") }

            val sessionLines = reassemble(send("10%02X".format(PsaCmm.SESSION), 4_000))
            val sessionOk = sessionLines.any { it.startsWith("50%02X".format(PsaCmm.SESSION)) }
            if (!sessionOk) {
                val neg = sessionLines.firstOrNull { it.startsWith("7F10") }
                val msg = if (neg != null) "The ECU refused to start a diagnostic session (code ${neg.takeLast(2)})."
                else "No reply at this address - this car's engine ECU likely uses different addressing than documented."
                return PsaCmmResult(false, null, emptyList(), msg)
            }

            val idLines = reassemble(send("21%02X".format(PsaCmm.LID_IDENTIFICATION), 6_000))
            val idHex = idLines.firstOrNull { it.startsWith("61%02X".format(PsaCmm.LID_IDENTIFICATION)) }
            val softwareRef = idHex?.let { runCatching { PsaCmm.decodeIdentification(hexBytes(it.drop(4))) }.getOrNull() }
            val confirmed = softwareRef != null && PsaCmm.knownPartNumbers.contains(softwareRef)

            // Poll every local identifier confirmed from the real capture (see PsaCmm), in the
            // same order the real app used them, collecting whatever each one decodes to.
            val values = mutableListOf<Triple<String, Double, String>>()
            var anyReply = false
            var lastRefusal: String? = null
            for (record in PsaCmm.liveRecords) {
                val lines = reassemble(send("21%02X".format(record.lid), 6_000))
                val hex = lines.firstOrNull { it.startsWith("61%02X".format(record.lid)) }
                if (hex != null) {
                    anyReply = true
                    runCatching { PsaCmm.decodeLiveRecord(record, hexBytes(hex.drop(4))) }
                        .getOrNull()?.let { values += it }
                } else {
                    lines.firstOrNull { it.startsWith("7F21") }?.let { lastRefusal = it.takeLast(2) }
                }
            }
            if (!anyReply) {
                val msg = if (lastRefusal != null) "The ECU refused the live-data reads (code $lastRefusal)."
                else "The ECU replied but not with any of the expected live-data records."
                return PsaCmmResult(confirmed, softwareRef, emptyList(), msg)
            }
            return PsaCmmResult(confirmed, softwareRef, values)
        } finally {
            withContext(NonCancellable) {
                // ATCAF0 matters as much as the rest of this reset: this adapter defaults to CAN
                // auto-formatting OFF (confirmed from real captures - ordinary live-data replies
                // use the manual multi-frame format this app expects). The probe above turns it ON
                // (ATCAF1) to simplify reading the session reply; without resetting it back here,
                // every normal command after running this probe comes back as raw, garbled frames
                // instead of a clean parsed reply - confirmed from a real session where this ran for
                // over a minute and never recovered on its own.
                // ATCM000/ATCF000 ("reset" the mask/filter to all zeros) was the real bug here,
                // confirmed from a real debug log: a mask of 000 means "don't check any bits",
                // which combined with a filter of 000 is the documented ELM327 way to accept
                // EVERY CAN ID on the bus, not "no custom filter" - it does not restore the
                // adapter's normal automatic filtering. That log showed the probe and its own
                // teardown complete perfectly cleanly, "OK" on every line, and the very next
                // ordinary command still came back as garbage and never recovered - because by
                // then the adapter was wide open to the whole bus with headers off, so any
                // frame from any module could arrive first and get mistaken for the reply.
                // Several earlier fixes attacked this from the adapter side (CAN mask/filter
                // restores, forcing ATSP0 re-detect) and two attacked it by trying to explicitly
                // end the manufacturer diagnostic session the probe starts with "10C0" (UDS
                // "1001", then KWP2000 "20") - all confirmed wrong from real debug logs: the engine
                // ECU keeps answering every ordinary PID request afterward with a clean negative
                // response "7F 04 22" (NRC 0x22, "conditions not correct") then NO DATA, and both
                // "1001" and "20" were themselves flatly rejected ("subfunction/service not
                // supported") - this ECU doesn't implement a session-end service this app can call.
                // The thing none of those attempts changed: this app immediately resumes hammering
                // the ECU with fresh requests (every 90-250ms) right after the probe, every single
                // time, including the rejected teardown commands themselves. KWP2000 ECUs are
                // specified to drop back to their default session on their own after a few seconds
                // of bus silence (the "S3" inactivity timer) with no tester-present keepalive - but
                // only if nothing talks to them in that window. Every attempt so far denied it that
                // window. So instead of guessing another session-end command, stop sending this ECU
                // anything else and give it real silence to time out on its own.
                runCatching {
                    send("ATCFC0"); delay(30)
                    send("ATSP0"); delay(30)
                    send("ATCAF0"); delay(30)
                    send("ATSH7DF"); delay(30)
                }
                // No bus traffic at all for several seconds - long enough to clear the KWP2000
                // spec's default 5 s S3 inactivity timer with margin - before this app (or any other
                // coroutine waiting on opLock, which is still held here) sends the ECU anything else.
                delay(6_000)
            }
        }
    }

    private fun hexBytes(hex: String): ByteArray =
        hex.chunked(2).mapNotNull { it.toIntOrNull(16)?.toByte() }.toByteArray()

    /** Mode 04: clears stored codes, freeze frame and readiness. Only called after the UI guardrails pass. */
    suspend fun clearCodes(): Boolean =
        send("04", 10_000).replace(" ", "").lines().any { it.startsWith("44") }

    /** Warning-light status and the number of stored codes the car reports (PID 0101). */
    suspend fun readMil(): MilInfo? {
        val line = send("0101").lines().map { it.replace(" ", "") }
            .firstOrNull { it.startsWith("4101") && it.length >= 8 } ?: return null
        val a = line.substring(4, 6).toIntOrNull(16) ?: return null
        return MilInfo(milOn = a and 0x80 != 0, codeCount = a and 0x7F)
    }

    /** Reads stored (03), pending (07) or permanent (0A) codes. Read-only. */
    suspend fun readCodes(kind: CodeKind): List<String> {
        val isCan = send("ATDPN").trim().lastOrNull() in listOf('6', '7', '8', '9')
        val raw = send(kind.cmd, 10_000)

        // Split into one response per ECU; multi-frame replies arrive as "0:", "1:", ... lines.
        val responses = mutableListOf<StringBuilder>()
        for (l in raw.lines()) {
            val line = l.replace(" ", "").uppercase()
            val m = Regex("^([0-9A-F]):(.*)$").matchEntire(line)
            when {
                m != null ->
                    if (m.groupValues[1] == "0") responses += StringBuilder(m.groupValues[2])
                    else responses.lastOrNull()?.append(m.groupValues[2])
                line.length == 3 && line.all { it in "0123456789ABCDEF" } -> { /* length header */ }
                line.startsWith(kind.prefix) -> responses += StringBuilder(line)
            }
        }

        val codes = linkedSetOf<String>()
        for (r in responses) {
            var s = r.toString()
            if (!s.startsWith(kind.prefix)) continue
            s = s.drop(2)
            if (isCan) s = s.drop(2) // CAN replies carry a count byte first
            s.chunked(4).filter { it.length == 4 && it != "0000" }.forEach { decodeDtc(it)?.let(codes::add) }
        }
        return codes.toList()
    }

    fun decodeDtc(hex: String): String? {
        val v = hex.toIntOrNull(16) ?: return null
        val letter = "PCBU"[v shr 14]
        val digit = (v shr 12) and 0x3
        return "%c%d%03X".format(letter, digit, v and 0xFFF)
    }

    /** Data bytes of a mode-01 PID, or of a freeze-frame (mode 02, frame 0) PID. Null if the car has no answer. */
    suspend fun readPid(pid: Int, freezeFrame: Boolean = false): ByteArray? {
        val p = "%02X".format(pid)
        val cmd = if (freezeFrame) "02${p}00" else "01$p${suffix()}"
        val prefix = if (freezeFrame) "42${p}00" else "41$p"
        val line = send(cmd).lines().map { it.replace(" ", "").uppercase() }
            .firstOrNull { it.startsWith(prefix) } ?: return null
        return line.drop(prefix.length).chunked(2).filter { it.length == 2 }
            .mapNotNull { it.toIntOrNull(16)?.toByte() }.toByteArray()
    }

    /** The code that triggered the stored freeze frame, or null if there is none. */
    suspend fun freezeFrameDtc(): String? {
        val raw = readPid(0x02, freezeFrame = true) ?: return null
        if (raw.size < 2) return null
        val hex = "%02X%02X".format(raw[0].toInt() and 0xFF, raw[1].toInt() and 0xFF)
        return if (hex == "0000") null else decodeDtc(hex)
    }

    /**
     * Mode 01 PID 0x51 ("Fuel Type"), the explicit SAE J1979-2 fuel-type PID - standard, not
     * manufacturer-specific. More reliable than inferring petrol/diesel from the "compression
     * ignition" bit in PID 0101 (see [readReadiness]): confirmed on a real car (a PSA/Citroën HDI
     * diesel) that that bit is reported as 0 (spark ignition) despite the engine being diesel, an
     * ECU-firmware quirk, not a decode bug. Null means the car didn't answer this PID at all -
     * callers should fall back to the PID 0101 heuristic in that case, not assume petrol.
     */
    suspend fun readFuelTypePid(): Int? = readPid(0x51)?.firstOrNull()?.toInt()?.and(0xFF)

    suspend fun readVoltage(): Double? =
        send("ATRV", 2_000).replace("V", "", ignoreCase = true).trim().toDoubleOrNull()

    /** Emissions-readiness / self-test monitors from PID 0101. */
    suspend fun readReadiness(): Readiness? {
        val line = send("0101").lines().map { it.replace(" ", "") }
            .firstOrNull { it.startsWith("4101") && it.length >= 12 } ?: return null
        val b = line.substring(6, 8).toIntOrNull(16) ?: return null
        val c = line.substring(8, 10).toIntOrNull(16) ?: return null
        val d = line.substring(10, 12).toIntOrNull(16) ?: return null
        val diesel = b and 0x08 != 0
        val out = mutableListOf<Pair<String, Boolean>>()
        val continuous = listOf("Misfire", "Fuel system", "Components")
        for (i in 0..2) if (b and (1 shl i) != 0) out += continuous[i] to (b and (1 shl (i + 4)) == 0)
        val names: List<String?> = if (diesel)
            listOf("NMHC catalyst", "NOx / SCR", null, "Boost pressure", null, "Exhaust gas sensor", "Particulate filter", "EGR / VVT")
        else
            listOf("Catalyst", "Heated catalyst", "EVAP system", "Secondary air", "A/C refrigerant", "O2 sensor", "O2 sensor heater", "EGR")
        for (i in 0..7) {
            val n = names[i] ?: continue
            if (c and (1 shl i) != 0) out += n to (d and (1 shl i) == 0)
        }
        return Readiness(out, diesel, line)
    }

    /**
     * True only for plain ASCII letters/digits. Kotlin's Char.isLetterOrDigit() is Unicode-aware,
     * so a stray high byte used as padding in a fixed-width field (0xFF, say) decodes to a real
     * Unicode letter ('ÿ') and would wrongly pass - confirmed on a real car, where exactly this
     * left a trailing 'ÿ' in the calibration ID.
     */
    private fun isAsciiLetterOrDigit(c: Char) = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9'

    /** VIN from mode 09 (CAN multi-frame reply). Null if the car doesn't provide it. */
    suspend fun readVin(): String? {
        val hex = reassemble(send("0902", 8_000)).firstOrNull { it.startsWith("4902") } ?: return null
        val text = hex.drop(4).chunked(2).mapNotNull { it.toIntOrNull(16) }
            .map { it.toChar() }.filter { isAsciiLetterOrDigit(it) }.joinToString("")
        return text.takeLast(17).takeIf { it.length == 17 }
    }

    /** Mode 09: the calibration ID (software identifier) the ECU reports for itself. Read-only. */
    suspend fun readCalibrationId(): String? {
        val hex = reassemble(send("0904", 6_000)).firstOrNull { it.startsWith("4904") } ?: return null
        val text = hex.drop(4).chunked(2).mapNotNull { it.toIntOrNull(16) }.map { it.toChar() }
            .filter { isAsciiLetterOrDigit(it) || it in ".-_" }.joinToString("").trim()
        return text.ifBlank { null }
    }

    /** Mode 09: the Calibration Verification Number - a checksum of the ECU's calibration, shown as hex. */
    suspend fun readCvn(): String? {
        val hex = reassemble(send("0906", 6_000)).firstOrNull { it.startsWith("4906") } ?: return null
        return hex.drop(4).uppercase().ifBlank { null }
    }

    /** Mode 09: the ECU's own name string, if it reports one. */
    suspend fun readEcuName(): String? {
        val hex = reassemble(send("090A", 6_000)).firstOrNull { it.startsWith("490A") } ?: return null
        val text = hex.drop(4).chunked(2).mapNotNull { it.toIntOrNull(16) }.map { it.toChar() }
            .filter { isAsciiLetterOrDigit(it) || it in ".-_ " }.joinToString("").trim()
        return text.ifBlank { null }
    }

    /** One hex string per ECU reply; multi-frame replies ("0:", "1:" ... lines) are joined. */
    private fun reassemble(raw: String): List<String> {
        val out = mutableListOf<StringBuilder>()
        // When the adapter's CAN Auto Formatting is on (the common default - ours never turns it
        // off), a multi-frame reply isn't shown with "0:", "1:"... frame numbers; it's a 3-hex-digit
        // byte-count line followed by the already-reassembled data, which the adapter still prints
        // wrapped across several display lines. We have to keep appending to the SAME message until
        // we've collected that many bytes, or every wrapped line gets mistaken for its own reply
        // (which truncates anything longer than one line - e.g. a 17-char VIN - to just its first
        // few characters).
        var pendingHexChars = 0
        for (l in raw.lines()) {
            val line = l.replace(" ", "").uppercase()
            if (line.isEmpty()) continue
            val m = Regex("^([0-9A-F]):(.*)$").matchEntire(line)
            when {
                m != null -> {
                    // CAN Auto Formatting off: frame-numbered manual reassembly.
                    if (m.groupValues[1] == "0") out += StringBuilder(m.groupValues[2])
                    else out.lastOrNull()?.append(m.groupValues[2])
                    pendingHexChars = 0
                }
                pendingHexChars > 0 && line.all { it in "0123456789ABCDEF" } -> {
                    // Continuation of the multi-line reply the byte-count header announced.
                    out.lastOrNull()?.append(line)
                    pendingHexChars -= line.length
                }
                line.length == 3 && line.all { it in "0123456789ABCDEF" } -> {
                    // Byte-count header for a multi-line (CAN Auto Formatting on) reply.
                    pendingHexChars = (line.toIntOrNull(16) ?: 0) * 2
                    out += StringBuilder()
                }
                line.all { it in "0123456789ABCDEF" } -> out += StringBuilder(line)
            }
        }
        return out.map { it.toString() }.filter { it.isNotEmpty() }
    }

    /** The all-systems scan only supports 11-bit CAN (protocols 6 and 8). */
    suspend fun isCan11(): Boolean = send("ATDPN").trim().lastOrNull() in listOf('6', '8')

    /**
     * Sweeps the diagnostic address range. Any reply, even a refusal, proves a module lives there.
     * Always restores the normal broadcast address afterwards.
     */
    suspend fun discoverModules(thorough: Boolean, onProgress: (Int, Int) -> Unit): List<Int> {
        val ids = (0x7E0..0x7E7).toList() + (0x700..0x7DE).toList()
        val found = mutableListOf<Int>()
        try {
            for ((i, id) in ids.withIndex()) {
                onProgress(i, ids.size)
                send("ATSH%03X".format(id))
                val r = send("3E00", 1_500).replace(" ", "")
                var hit = r.lines().any { it.startsWith("7E") || it.startsWith("7F") }
                if (!hit && thorough) {
                    val r2 = send("22F190", 1_500).replace(" ", "")
                    hit = r2.lines().any { it.startsWith("62") || it.startsWith("7F") }
                }
                if (hit) found += id
            }
        } finally { withContext(NonCancellable) { runCatching { send("ATSH7DF") } } }
        return found.sorted()
    }

    /**
     * Fault codes of one module. Emissions modules (0x7E0-0x7E7) are first asked with the standard
     * modes 03/07/0A; every module is then asked with UDS and, if that fails, KWP2000.
     */
    suspend fun readModuleDtcs(id: Int): ModuleRead {
        val log = mutableListOf<String>()
        suspend fun ask(cmd: String): String {
            val r = send(cmd, 6_000)
            log += "$cmd → ${r.replace("\n", " | ").ifBlank { "(no reply)" }}"
            return r
        }
        val dtcs = mutableListOf<ModuleDtc>()
        var answered = false
        fun add(code: String, status: Int?, kind: String?) {
            if (dtcs.none { it.code.substringBefore('-') == code.substringBefore('-') }) dtcs += ModuleDtc(code, status, kind)
        }
        try {
            send("ATSH%03X".format(id))
            if (id in 0x7E0..0x7E7) {
                for (kind in CodeKind.entries) {
                    val replies = reassemble(ask(kind.cmd)).filter { it.startsWith(kind.prefix) }
                    if (replies.isNotEmpty()) answered = true
                    for (r in replies) {
                        r.drop(4).chunked(4).filter { it.length == 4 && it != "0000" }
                            .forEach { e -> decodeDtc(e)?.let { c -> add(c, null, kind.label.lowercase()) } }
                    }
                }
            }
            for (mask in listOf("FF", "08")) {
                var hit = false
                for (hex in reassemble(ask("1902$mask"))) {
                    if (!hex.startsWith("5902")) continue
                    hit = true; answered = true
                    hex.drop(6).chunked(8).filter { it.length == 8 && it != "00000000" }.forEach { e ->
                        val base = decodeDtc(e.substring(0, 4)) ?: return@forEach
                        val ftb = e.substring(4, 6)
                        add(if (ftb == "00") base else "$base-$ftb", e.substring(6, 8).toIntOrNull(16), null)
                    }
                }
                if (hit) break
            }
            if (!answered) {
                for (hex in reassemble(ask("1800FF00"))) {
                    if (!hex.startsWith("58")) continue
                    answered = true
                    hex.drop(4).chunked(6).filter { it.length == 6 && it != "000000" }
                        .forEach { e -> decodeDtc(e.substring(0, 4))?.let { c -> add(c, null, null) } }
                }
            }
        } finally { withContext(NonCancellable) { runCatching { send("ATSH7DF") } } }
        return ModuleRead(if (answered) dtcs else null, log)
    }
}

package com.example.obdscan.demo

import com.example.obdscan.obd.ObdTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.sin
import kotlin.random.Random

enum class DemoScenario(val label: String, val description: String) {
    HEALTHY("Healthy car", "Engine idling, no fault codes, everything reads normal."),
    FAULTY("Car with faults", "Warning light on, several fault codes, extra modules, a freeze frame."),
    BASIC("Basic older car", "Only a few readings available and just the engine module."),
}

private class SimModule(val name: String, val uds: List<Triple<String, Int, Int>>? = null, val kwp: List<String>? = null)

private class SimTest(val tid: Int, val uasid: Int, val value: Int, val min: Int, val max: Int)

private class Spec(
    val pids: Set<Int>,
    var stored: List<String>,
    var pending: List<String>,
    val permanent: List<String>,
    val readiness: IntArray,
    val vin: String?,
    var freezeDtc: String?,
    var milKm: Int,
    val mapKpa: Int,
    val modules: Map<Int, SimModule>,
    val mode06: Map<Int, List<SimTest>> = emptyMap(),
    val odometerKm: Int = 0,
) {
    var sinceKm = 4310
    var sinceMin = 5200
    var warmups = 12
    var milMin = 0
}

private val HEALTHY_PIDS = setOf(
    0x01, 0x04, 0x05, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11, 0x1C, 0x21, 0x23, 0x30, 0x31, 0x33, 0x42, 0x4D, 0x4E, 0x5C, 0xA6,
)

private val HEALTHY_06 = mapOf(
    0x01 to listOf(SimTest(0x07, 0x0A, 410, 300, 1000), SimTest(0x08, 0x0A, 520, 100, 900)),
    0x31 to listOf(SimTest(0x84, 0x1B, 850, 0, 2000), SimTest(0x85, 0x1B, 1200, 400, 3000)),
    0xA1 to listOf(SimTest(0x0B, 0x24, 0, 0, 10)),
)
private val FAULTY_06 = HEALTHY_06 + mapOf(
    0x31 to listOf(SimTest(0x84, 0x1B, 2400, 0, 2000), SimTest(0x85, 0x1B, 1200, 400, 3000)),
)

private fun specFor(s: DemoScenario): Spec = when (s) {
    DemoScenario.HEALTHY -> Spec(
        pids = HEALTHY_PIDS, stored = emptyList(), pending = emptyList(), permanent = emptyList(),
        readiness = intArrayOf(0x00, 0x0E, 0x88, 0x00), vin = "DEMOHEALTHY000001", freezeDtc = null, milKm = 0, mapKpa = 101,
        modules = mapOf(
            0x7E0 to SimModule("Engine"), 0x7E1 to SimModule("Transmission"),
            0x7B0 to SimModule("ABS", uds = emptyList()), 0x7C0 to SimModule("Body", uds = emptyList()),
        ),
        mode06 = HEALTHY_06, odometerKm = 148250,
    )
    DemoScenario.FAULTY -> Spec(
        pids = HEALTHY_PIDS, stored = listOf("P0238", "P0299"), pending = listOf("P0238"), permanent = emptyList(),
        readiness = intArrayOf(0x82, 0x4E, 0x88, 0x80), vin = "DEMOFAULTY0000001", freezeDtc = "P0238", milKm = 365, mapKpa = 250,
        modules = mapOf(
            0x7E0 to SimModule("Engine"), 0x7E1 to SimModule("Transmission"),
            0x7B0 to SimModule("ABS", uds = listOf(Triple("C0035", 0x00, 0x2F), Triple("C0265", 0x00, 0x08))),
            0x7B1 to SimModule("Airbag", kwp = listOf("B1318")),
            0x7C0 to SimModule("Body", uds = emptyList()),
        ),
        mode06 = FAULTY_06, odometerKm = 203780,
    ).also { it.milMin = 1800 }
    DemoScenario.BASIC -> Spec(
        pids = setOf(0x01, 0x05, 0x0C, 0x0D, 0x0F, 0x11), stored = emptyList(), pending = emptyList(), permanent = emptyList(),
        readiness = intArrayOf(0x00, 0x07, 0x21, 0x00), vin = null, freezeDtc = null, milKm = 0, mapKpa = 101,
        modules = mapOf(0x7E0 to SimModule("Engine")),
    )
}

private fun encodeDtc(code: String): Int {
    val letter = "PCBU".indexOf(code[0])
    val d1 = code[1].digitToInt()
    return (letter shl 14) or (d1 shl 12) or code.substring(2, 5).toInt(16)
}

/**
 * A pretend adapter plus car. It answers the same text commands a real ELM327 would, so the whole
 * app (parsing, whitelist, module scan, battery test...) runs exactly as it would on a real car.
 */
class SimulatedCar(private val scenario: DemoScenario) : ObdTransport {
    override var incoming = Channel<String>(Channel.UNLIMITED)

    private val spec = specFor(scenario)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val t0 = System.currentTimeMillis()
    private var header = 0x7DF
    private var vStart = 0L
    private var vLast = 0L

    fun stop() { scope.cancel() }

    override fun write(text: String) {
        val cmd = text.trim().uppercase()
        scope.launch {
            delay(25)
            val out = answer(cmd).replace("\n", "\r") + "\r\r>"
            for (chunk in out.chunked(20)) { incoming.trySend(chunk); delay(3) } // like BLE notifications
        }
    }

    private fun answer(cmd: String): String {
        if (cmd.startsWith("AT")) return at(cmd)
        val target = if (header == 0x7DF) 0x7E0 else header
        val module = spec.modules[target]
        when {
            cmd == "3E00" -> return if (module != null) "7E00" else "NO DATA"
            cmd == "22F190" -> return if (module != null) "7F2231" else "NO DATA"
            cmd.startsWith("1902") -> return uds(module)
            cmd == "1800FF00" -> return kwp(module)
        }
        if (module == null || target !in 0x7E0..0x7E7) return "NO DATA"
        val engine = target == 0x7E0
        return when {
            cmd.startsWith("01") -> if (engine) mode01(cmd) else "NO DATA"
            cmd.startsWith("02") -> if (engine) mode02(cmd) else "NO DATA"
            cmd == "03" -> codes(0x43, if (engine) spec.stored else emptyList())
            cmd == "07" -> codes(0x47, if (engine) spec.pending else emptyList())
            cmd == "0A" -> codes(0x4A, if (engine) spec.permanent else emptyList())
            cmd == "0902" -> if (engine) vin() else "NO DATA"
            cmd == "04" -> if (engine) { clearAll(); "44" } else "NO DATA"
            cmd.length == 4 && cmd.startsWith("06") -> if (engine) mode06(cmd) else "NO DATA"
            else -> "?"
        }
    }

    private fun at(cmd: String): String = when {
        cmd == "ATZ" -> { header = 0x7DF; "ELM327 v1.5" }
        cmd == "ATRV" -> voltage()
        cmd == "ATDPN" -> "A6"
        cmd == "ATDP" -> "AUTO, ISO 15765-4 (CAN 11/500)"
        cmd.startsWith("ATSH") -> { header = cmd.drop(4).toIntOrNull(16) ?: 0x7DF; "OK" }
        else -> "OK"
    }

    /** Battery voltage story: resting, then a start (dip), then charging. A new story begins after 3 s of silence. */
    private fun voltage(): String {
        val now = System.currentTimeMillis()
        if (now - vLast > 3_000) vStart = now
        vLast = now
        val t = (now - vStart) / 1000.0
        val v = when {
            t < 4.6 -> 12.45
            t < 6.0 -> 10.1
            t < 7.5 -> 13.2
            else -> 14.25
        } + Random.nextInt(-3, 4) / 100.0
        return "%.1fV".format(v)
    }

    private fun mode01(cmd: String): String {
        var body = cmd.drop(2)
        if (body.length % 2 == 1) body = body.dropLast(1) // optional "expected replies" digit
        val out = mutableListOf(0x41)
        for (p in body.chunked(2).mapNotNull { it.toIntOrNull(16) }) {
            val data = pidData(p) ?: continue
            out += p
            out += data
        }
        return if (out.size == 1) "NO DATA" else formatCan(out)
    }

    private fun pidData(p: Int): List<Int>? {
        if (p % 0x20 == 0 && p <= 0xC0) return maskFor(p)
        if (p !in spec.pids) return null
        val t = (System.currentTimeMillis() - t0) / 1000.0
        val rpm = if (scenario == DemoScenario.BASIC) 760 + 12 * sin(t * 1.7) else 820 + 15 * sin(t * 1.9) + Random.nextInt(-4, 5)
        return when (p) {
            0x01 -> listOf((if (spec.stored.isNotEmpty()) 0x80 else 0) or spec.stored.size, spec.readiness[1], spec.readiness[2], spec.readiness[3])
            0x04 -> listOf(((22 + 3 * sin(t)) * 255 / 100).toInt())
            0x05 -> listOf(88 + 40)
            0x0B -> listOf(spec.mapKpa)
            0x0C -> two((rpm * 4).toInt())
            0x0D -> listOf(0)
            0x0F -> listOf(32 + 40)
            0x10 -> two(((5.0 + 0.3 * sin(t * 1.3)) * 100).toInt())
            0x11 -> listOf((15 * 255 / 100))
            0x1C -> listOf(6)
            0x21 -> two(spec.milKm)
            0x23 -> two(3200)
            0x30 -> listOf(spec.warmups)
            0x31 -> two(spec.sinceKm)
            0x4D -> two(spec.milMin)
            0x4E -> two(spec.sinceMin)
            0xA6 -> { val v = spec.odometerKm * 10; listOf((v shr 24) and 0xFF, (v shr 16) and 0xFF, (v shr 8) and 0xFF, v and 0xFF) }
            0x33 -> listOf(99)
            0x42 -> two(14200 + Random.nextInt(-80, 80))
            0x5C -> listOf(90 + 40)
            else -> null
        }
    }

    /** What a real car does on "clear codes": stored/pending codes and freeze frame go, monitors restart. */
    private fun clearAll() {
        spec.stored = emptyList()
        spec.pending = emptyList()
        spec.freezeDtc = null
        spec.milKm = 0; spec.sinceKm = 0; spec.sinceMin = 0; spec.warmups = 0; spec.milMin = 0
        val r = spec.readiness
        r[3] = r[2]
        r[1] = r[1] or ((r[1] and 0x07) shl 4)
    }

    private fun mode06(cmd: String): String {
        if (spec.mode06.isEmpty()) return "NO DATA"
        val mid = cmd.drop(2).toIntOrNull(16) ?: return "NO DATA"
        if (mid % 0x20 == 0 && mid <= 0xE0) return formatCan(listOf(0x46, mid) + maskOf(mid, spec.mode06.keys))
        val tests = spec.mode06[mid] ?: return "NO DATA"
        val bytes = mutableListOf(0x46, mid)
        for (t in tests) {
            bytes += t.tid; bytes += t.uasid
            bytes += (t.value shr 8) and 0xFF; bytes += t.value and 0xFF
            bytes += (t.min shr 8) and 0xFF; bytes += t.min and 0xFF
            bytes += (t.max shr 8) and 0xFF; bytes += t.max and 0xFF
        }
        return formatCan(bytes)
    }

    private fun two(v: Int) = listOf((v shr 8) and 0xFF, v and 0xFF)

    private fun maskFor(base: Int): List<Int> = maskOf(base, spec.pids)

    private fun maskOf(base: Int, set: Set<Int>): List<Int> {
        var m = 0L
        for (i in 1..32) {
            val p = base + i
            val on = p in set || (i == 32 && set.any { it > base + 32 })
            if (on) m = m or (1L shl (32 - i))
        }
        return listOf(((m shr 24) and 0xFF).toInt(), ((m shr 16) and 0xFF).toInt(), ((m shr 8) and 0xFF).toInt(), (m and 0xFF).toInt())
    }

    private fun mode02(cmd: String): String {
        val body = cmd.drop(2)
        if (body.length < 4) return "NO DATA"
        val p = body.substring(0, 2).toIntOrNull(16) ?: return "NO DATA"
        val data: List<Int>? = when {
            p == 0x02 -> two(spec.freezeDtc?.let { encodeDtc(it) } ?: 0)
            spec.freezeDtc == null -> null
            else -> frozen(p)
        }
        if (data == null) return "NO DATA"
        return formatCan(listOf(0x42, p, 0x00) + data)
    }

    private fun frozen(p: Int): List<Int>? = when (p) {
        0x04 -> listOf(60 * 255 / 100)
        0x05 -> listOf(82 + 40)
        0x0B -> listOf(245)
        0x0C -> two(1850 * 4)
        0x0D -> listOf(54)
        0x0F -> listOf(35 + 40)
        else -> null
    }

    private fun codes(mode: Int, list: List<String>): String {
        val bytes = mutableListOf(mode, list.size)
        for (c in list) { val v = encodeDtc(c); bytes += (v shr 8) and 0xFF; bytes += v and 0xFF }
        return formatCan(bytes)
    }

    private fun vin(): String {
        val v = spec.vin ?: return "NO DATA"
        return formatCan(listOf(0x49, 0x02, 0x01) + v.map { it.code })
    }

    private fun uds(m: SimModule?): String {
        if (m == null) return "NO DATA"
        val list = m.uds ?: return "7F1912"
        val bytes = mutableListOf(0x59, 0x02, 0xFF)
        for ((code, ftb, status) in list) {
            val v = encodeDtc(code)
            bytes += (v shr 8) and 0xFF; bytes += v and 0xFF; bytes += ftb; bytes += status
        }
        return formatCan(bytes)
    }

    private fun kwp(m: SimModule?): String {
        if (m == null) return "NO DATA"
        val list = m.kwp ?: return "7F1811"
        val bytes = mutableListOf(0x58, list.size)
        for (c in list) { val v = encodeDtc(c); bytes += (v shr 8) and 0xFF; bytes += v and 0xFF; bytes += 0x20 }
        return formatCan(bytes)
    }

    /** Formats reply bytes like an ELM327 does with spaces off: one line, or a length line plus "0:", "1:" ... lines. */
    private fun formatCan(bytes: List<Int>): String {
        fun hex(l: List<Int>) = l.joinToString("") { "%02X".format(it) }
        if (bytes.size <= 7) return hex(bytes)
        val lines = mutableListOf("%03X".format(bytes.size))
        lines += "0:" + hex(bytes.take(6))
        var i = 6
        var n = 1
        while (i < bytes.size) {
            lines += (n % 16).toString(16).uppercase() + ":" + hex(bytes.subList(i, minOf(i + 7, bytes.size)))
            i += 7
            n++
        }
        return lines.joinToString("\n")
    }
}

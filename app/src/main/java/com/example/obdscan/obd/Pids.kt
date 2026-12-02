package com.example.obdscan.obd

import android.content.Context
import org.json.JSONArray

enum class EngineState(val label: String) {
    OFF("Ignition on, engine off"),
    IDLE("Engine idling"),
    DRIVING("Driving"),
    UNKNOWN("Engine state unknown"),
}

enum class FuelType { PETROL, DIESEL, UNKNOWN }

enum class Status { OK, CHECK, NONE }

fun fmt(v: Double): String = if (v == Math.rint(v)) "%.0f".format(v) else "%.1f".format(v)

/** A reference range. A null bound means "no limit on that side". */
data class Range(val lo: Double?, val hi: Double?) {
    fun contains(v: Double) = (lo == null || v >= lo) && (hi == null || v <= hi)
    fun text(): String = when {
        lo != null && hi != null && lo == hi -> fmt(lo)
        lo != null && hi != null -> "${fmt(lo)}–${fmt(hi)}"
        hi != null -> "≤ ${fmt(hi)}"
        lo != null -> "≥ ${fmt(lo)}"
        else -> "—"
    }
}

private fun interface Fn { fun at(v: DoubleArray): Double }

/** Tiny formula reader for the table in pids.json: numbers, A-J (data bytes 1-10), + - * / and brackets. */
class Formula(private val src: String) {
    private var pos = 0
    private val root: Fn = parseExpr()

    /** raw must already be the unsigned 0-255 value of each response byte, in order. */
    fun eval(raw: IntArray): Double {
        val v = DoubleArray(10) { i -> if (i < raw.size) raw[i].toDouble() else 0.0 }
        return root.at(v)
    }

    private fun peek(): Char? {
        while (pos < src.length && src[pos] == ' ') pos++
        return if (pos < src.length) src[pos] else null
    }

    private fun parseExpr(): Fn {
        var left = parseTerm()
        while (true) {
            val op = peek()
            if (op != '+' && op != '-') return left
            pos++
            val l = left
            val r = parseTerm()
            left = if (op == '+') Fn { v -> l.at(v) + r.at(v) } else Fn { v -> l.at(v) - r.at(v) }
        }
    }

    private fun parseTerm(): Fn {
        var left = parseFactor()
        while (true) {
            val op = peek()
            if (op != '*' && op != '/') return left
            pos++
            val l = left
            val r = parseFactor()
            left = if (op == '*') Fn { v -> l.at(v) * r.at(v) } else Fn { v -> l.at(v) / r.at(v) }
        }
    }

    private fun parseFactor(): Fn {
        val c = peek() ?: error("Unexpected end of formula: $src")
        return when {
            c == '-' -> { pos++; val f = parseFactor(); Fn { v -> -f.at(v) } }
            c == '(' -> {
                pos++
                val e = parseExpr()
                check(peek() == ')') { "Missing ) in $src" }
                pos++
                e
            }
            c.isDigit() || c == '.' -> {
                val start = pos
                while (pos < src.length && (src[pos].isDigit() || src[pos] == '.')) pos++
                val n = src.substring(start, pos).toDouble()
                Fn { n }
            }
            c in 'A'..'J' -> { pos++; val i = c - 'A'; Fn { v -> v[i] } }
            // S = the first two bytes (A,B) read as a signed 16-bit (two's complement) value.
            // A few PIDs (evap vapor pressure) are defined this way rather than as a plain offset,
            // which plain arithmetic on A/B alone can't express.
            c == 'S' -> {
                pos++
                Fn { v ->
                    val raw = (v[0].toInt() and 0xFF) * 256 + (v[1].toInt() and 0xFF)
                    (if (raw > 32767) raw - 65536 else raw).toDouble()
                }
            }
            else -> error("Unexpected '$c' in formula: $src")
        }
    }
}

class PidDef(
    val pid: Int,
    val name: String,
    val unit: String,
    val bytes: Int,
    private val formula: Formula,
    private val enumMap: Map<Int, String>?,
    private val normal: Map<String, Range>,
) {
    fun value(raw: ByteArray): Double? {
        if (raw.size < bytes) return null
        return formula.eval(IntArray(raw.size) { i -> raw[i].toInt() and 0xFF })
    }

    fun display(v: Double): String = enumMap?.get(v.toInt()) ?: "${fmt(v)} $unit".trim()
    fun format(raw: ByteArray): String = value(raw)?.let { display(it) } ?: "n/a"

    /** Looks for the most specific range: state + fuel type, then state, then "all". */
    fun rangeFor(s: EngineState, fuel: FuelType = FuelType.UNKNOWN): Range? {
        val f = when (fuel) { FuelType.PETROL -> "_petrol"; FuelType.DIESEL -> "_diesel"; FuelType.UNKNOWN -> "" }
        val key = when (s) {
            EngineState.OFF -> "off"
            EngineState.IDLE -> "idle"
            EngineState.DRIVING -> "driving"
            EngineState.UNKNOWN -> return normal["all$f"] ?: normal["all"]
        }
        return normal["$key$f"] ?: normal[key] ?: normal["all$f"] ?: normal["all"]
    }

    fun status(v: Double, s: EngineState, fuel: FuelType = FuelType.UNKNOWN): Status =
        rangeFor(s, fuel)?.let { if (it.contains(v)) Status.OK else Status.CHECK } ?: Status.NONE
}

/**
 * The reading table, loaded from assets/pids.json: name, unit, data length, formula and
 * "normal" ranges per engine state and fuel type. Adding a reading means adding a line to that file.
 */
object Pids {
    var all: List<PidDef> = emptyList()
        private set
    var byId: Map<Int, PidDef> = emptyMap()
        private set

    fun load(ctx: Context) {
        if (all.isNotEmpty()) return
        val text = ctx.assets.open("pids.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val arr = JSONArray(text)
        val list = mutableListOf<PidDef>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            try {
                val enumMap = o.optJSONObject("enum")?.let { e -> e.keys().asSequence().associate { it.toInt() to e.getString(it) } }
                val normal = mutableMapOf<String, Range>()
                o.optJSONObject("normal")?.let { n ->
                    for (k in n.keys()) {
                        val a = n.getJSONArray(k)
                        normal[k] = Range(if (a.isNull(0)) null else a.getDouble(0), if (a.isNull(1)) null else a.getDouble(1))
                    }
                }
                list += PidDef(
                    pid = o.getString("pid").toInt(16), name = o.getString("name"), unit = o.optString("unit", ""),
                    bytes = o.optInt("bytes", 1), formula = Formula(o.optString("formula", "A")),
                    enumMap = enumMap, normal = normal,
                )
            } catch (e: Exception) { /* skip one bad line rather than lose the whole table */ }
        }
        all = list
        byId = list.associateBy { it.pid }
    }
}

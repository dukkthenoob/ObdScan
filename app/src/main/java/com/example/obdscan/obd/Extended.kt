package com.example.obdscan.obd

import org.json.JSONArray
import org.json.JSONObject

data class ExtSignal(
    val id: String,
    val name: String,
    val unit: String,
    val bitIndex: Int,
    val bitLen: Int,
    val mul: Double,
    val div: Double,
    val add: Double,
    val signed: Boolean,
)

data class ExtCommand(val hdr: Int, val did: String, val signals: List<ExtSignal>)

/**
 * Reads an OBDb-format "signalset" JSON and keeps only its Mode 22 (manufacturer-specific,
 * read-only) commands. Standard Mode 01 entries some files also include are skipped, since
 * those are already covered by our own pids.json.
 */
object ExtendedProfile {
    fun parse(json: String): List<ExtCommand> {
        val root = JSONObject(json)
        val commands = root.optJSONArray("commands") ?: JSONArray()
        val out = mutableListOf<ExtCommand>()
        for (i in 0 until commands.length()) {
            val c = commands.optJSONObject(i) ?: continue
            val hdr = c.optString("hdr", "").toIntOrNull(16) ?: continue
            val cmd = c.optJSONObject("cmd") ?: continue
            val did = cmd.optString("22", "")
            if (did.length != 4 || did.toIntOrNull(16) == null) continue // only 2-byte UDS identifiers
            val sigsArr = c.optJSONArray("signals") ?: continue
            var cursor = 0
            val signals = mutableListOf<ExtSignal>()
            for (j in 0 until sigsArr.length()) {
                val s = sigsArr.optJSONObject(j) ?: continue
                val fmt = s.optJSONObject("fmt") ?: continue
                val len = fmt.optInt("len", 8)
                val bix = if (fmt.has("bix")) fmt.optInt("bix") else cursor
                signals += ExtSignal(
                    id = s.optString("id", "SIG$i-$j"),
                    name = s.optString("name", s.optString("id", "Signal")),
                    unit = fmt.optString("unit", ""),
                    bitIndex = bix, bitLen = if (len > 0) len else 8,
                    mul = if (fmt.has("mul")) fmt.optDouble("mul", 1.0) else 1.0,
                    div = if (fmt.has("div")) fmt.optDouble("div", 1.0) else 1.0,
                    add = if (fmt.has("add")) fmt.optDouble("add", 0.0) else 0.0,
                    signed = fmt.optBoolean("sign", false),
                )
                cursor = bix + len
            }
            if (signals.isNotEmpty()) out += ExtCommand(hdr, did, signals)
        }
        return out
    }

    private fun extractBits(data: ByteArray, bitIndex: Int, bitLen: Int): Long {
        var result = 0L
        for (i in 0 until bitLen.coerceAtMost(63)) {
            val pos = bitIndex + i
            val byteIdx = pos / 8
            val bitInByte = 7 - (pos % 8)
            val bit = if (byteIdx in data.indices) (data[byteIdx].toInt() shr bitInByte) and 1 else 0
            result = (result shl 1) or bit.toLong()
        }
        return result
    }

    fun value(sig: ExtSignal, data: ByteArray): Double {
        var raw = extractBits(data, sig.bitIndex, sig.bitLen)
        if (sig.signed && sig.bitLen in 1..62) {
            val signBit = 1L shl (sig.bitLen - 1)
            if (raw and signBit != 0L) raw -= (1L shl sig.bitLen)
        }
        val div = if (sig.div == 0.0) 1.0 else sig.div
        return raw * sig.mul / div + sig.add
    }

    fun display(sig: ExtSignal, data: ByteArray): String {
        val v = value(sig, data)
        val s = if (v == Math.rint(v)) "%.0f".format(v) else "%.2f".format(v)
        return if (sig.unit.isBlank()) s else "$s ${sig.unit}"
    }
}

package com.example.obdscan.obd

/**
 * Mode 06 (SAE J1979) "Unit and Scaling ID" table: each self-test result carries one of these IDs,
 * which says how to turn its raw 16-bit number into a real value (volts, seconds, a ratio, a plain
 * count...). Without this, the raw counts the car sends are meaningless on their own - e.g. a raw
 * value of 9216 under ID 0x0A is actually 9216 * 0.122 mV ≈ 1.12 V, not "9216" of anything.
 * Table taken from the open-source scapy OBD implementation, itself based on SAE J1979-2.
 */
object Uas {
    data class Scale(val mul: Double, val offset: Double = 0.0, val unit: String = "", val signed: Boolean = false)

    private val table: Map<Int, Scale> = mapOf(
        0x01 to Scale(1.0), 0x02 to Scale(0.1), 0x03 to Scale(0.01), 0x04 to Scale(0.001),
        0x05 to Scale(0.0000305), 0x06 to Scale(0.000305),
        0x07 to Scale(0.25, unit = "rpm"), 0x08 to Scale(0.01, unit = "km/h"), 0x09 to Scale(1.0, unit = "km/h"),
        0x0A to Scale(0.122, unit = "mV"), 0x0B to Scale(0.001, unit = "V"), 0x0C to Scale(0.01, unit = "V"),
        0x0D to Scale(0.00390625, unit = "mA"), 0x0E to Scale(0.001, unit = "A"), 0x0F to Scale(0.01, unit = "A"),
        0x10 to Scale(1.0, unit = "ms"), 0x11 to Scale(100.0, unit = "ms"), 0x12 to Scale(1.0, unit = "s"),
        0x13 to Scale(1.0, unit = "mOhm"), 0x14 to Scale(1.0, unit = "Ohm"), 0x15 to Scale(1.0, unit = "kOhm"),
        0x16 to Scale(0.1, offset = -40.0, unit = "°C"),
        0x17 to Scale(0.01, unit = "kPa"), 0x18 to Scale(0.0117, unit = "kPa"), 0x19 to Scale(0.079, unit = "kPa"),
        0x1A to Scale(1.0, unit = "kPa"), 0x1B to Scale(10.0, unit = "kPa"),
        0x1C to Scale(0.01, unit = "deg"), 0x1D to Scale(0.5, unit = "deg"),
        0x1E to Scale(0.0000305), 0x1F to Scale(0.05), 0x20 to Scale(0.0039062),
        0x21 to Scale(1.0, unit = "mHz"), 0x22 to Scale(1.0, unit = "Hz"), 0x23 to Scale(1.0, unit = "kHz"),
        0x24 to Scale(1.0, unit = "counts"), 0x25 to Scale(1.0, unit = "km"),
        0x26 to Scale(0.1, unit = "mV/ms"), 0x27 to Scale(0.01, unit = "g/s"), 0x28 to Scale(1.0, unit = "g/s"),
        0x29 to Scale(0.25, unit = "Pa/s"), 0x2A to Scale(0.001, unit = "kg/h"),
        0x2B to Scale(1.0, unit = "switches"), 0x2C to Scale(0.01, unit = "g/cyl"), 0x2D to Scale(0.01, unit = "mg/stroke"),
        0x2E to Scale(1.0), // true/false enum - handled specially in display()
        0x2F to Scale(0.01, unit = "%"), 0x30 to Scale(0.001526, unit = "%"),
        0x31 to Scale(0.001, unit = "L"), 0x32 to Scale(0.0000305, unit = "in"),
        0x33 to Scale(0.00024414), 0x34 to Scale(1.0, unit = "min"), 0x35 to Scale(10.0, unit = "ms"),
        0x36 to Scale(0.01, unit = "g"), 0x37 to Scale(0.1, unit = "g"), 0x38 to Scale(1.0, unit = "g"),
        0x39 to Scale(0.01, offset = -327.68, unit = "%"),
        0x81 to Scale(1.0, signed = true), 0x82 to Scale(0.1, signed = true), 0x83 to Scale(0.01, signed = true),
        0x84 to Scale(0.001, signed = true), 0x85 to Scale(0.0000305, signed = true), 0x86 to Scale(0.000305, signed = true),
        0x8A to Scale(0.122, unit = "mV", signed = true), 0x8B to Scale(0.001, unit = "V", signed = true),
        0x8C to Scale(0.01, unit = "V", signed = true),
        0x8D to Scale(0.00390625, unit = "mA", signed = true), 0x8E to Scale(0.001, unit = "A", signed = true),
        0x90 to Scale(1.0, unit = "ms", signed = true),
        0x96 to Scale(0.1, unit = "°C", signed = true),
        0x9C to Scale(0.01, unit = "deg", signed = true), 0x9D to Scale(0.5, unit = "deg", signed = true),
        0xA8 to Scale(1.0, unit = "g/s", signed = true), 0xA9 to Scale(0.25, unit = "Pa/s", signed = true),
        0xAF to Scale(0.01, unit = "%", signed = true), 0xB0 to Scale(0.003052, unit = "%", signed = true),
        0xB1 to Scale(2.0, unit = "mV/s", signed = true),
        0xFD to Scale(0.001, unit = "kPa", signed = true), 0xFE to Scale(0.25, unit = "Pa", signed = true),
    )

    private fun toSigned(raw: Int): Int = if (raw > 0x7FFF) raw - 0x10000 else raw

    /** The raw 16-bit number, scaled into its real unit. Unknown scaling IDs are returned unscaled. */
    fun scaled(uasid: Int, raw: Int): Double {
        val s = table[uasid] ?: return raw.toDouble()
        val v = if (s.signed) toSigned(raw) else raw
        return v * s.mul + s.offset
    }

    fun unit(uasid: Int): String = table[uasid]?.unit.orEmpty()
    fun isBoolean(uasid: Int) = uasid == 0x2E
    fun known(uasid: Int) = uasid in table

    fun display(uasid: Int, raw: Int): String {
        if (isBoolean(uasid)) return if (raw != 0) "true" else "false"
        val v = scaled(uasid, raw)
        val text = if (v == Math.rint(v)) "%.0f".format(v) else "%.3f".format(v).trimEnd('0').trimEnd('.')
        val u = unit(uasid)
        return if (u.isBlank()) text else "$text $u"
    }
}

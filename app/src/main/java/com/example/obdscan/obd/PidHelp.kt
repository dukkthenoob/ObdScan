package com.example.obdscan.obd

/**
 * Plain-English, one-paragraph explanations for the standard Mode 01 readings, shown when the
 * person taps a row on the Live page. Keyed by PID (hex, as in pids.json). Not every PID has an
 * entry - readings that are self-explanatory (RPM, speed, temperatures) are left out.
 */
object PidHelp {
    private val text: Map<Int, String> = mapOf(
        0x06 to "How much the engine computer is trimming fuel moment-to-moment on bank 1, based on the oxygen sensor. " +
            "A positive number means it's adding fuel (compensating for a lean condition); negative means it's removing fuel " +
            "(compensating for rich). Small numbers that move around near 0% are normal. A trim that sits consistently " +
            "high (adding a lot of fuel) often points to a vacuum leak, a dirty MAF sensor, or a weak fuel-related sensor; " +
            "consistently negative often points to a fuel system or sensor issue on the rich side.",
        0x07 to "How much the engine computer is trimming fuel moment-to-moment on bank 2, based on the oxygen sensor. See the bank 1 explanation above - same idea, other bank.",
        0x08 to "The engine computer's longer-term fuel correction on bank 1, learned over time and remembered. " +
            "If this sits far from 0% while the short-term trim above also leans the same way, it suggests a lasting issue " +
            "(vacuum leak, injector, MAF, fuel pressure) rather than a momentary blip.",
        0x09 to "The engine computer's longer-term fuel correction on bank 2. Same idea as bank 1, other bank.",
        0x0F to "The temperature of the air entering the engine before it reaches the throttle. Used alongside MAF/MAP to calculate how much fuel to inject.",
        0x10 to "Mass Air Flow: how much air (by mass) is entering the engine right now. One of the main inputs the engine computer uses to decide how much fuel to inject.",
        0x11 to "How far the throttle is open, as a percentage. Follows your right foot (or cruise control) - low at idle, higher under acceleration.",
        0x1F to "How many seconds since the engine was last started.",
        0x21 to "Total distance driven since the warning light was turned on by a fault - resets when the fault clears or codes are cleared.",
        0x2F to "Fuel tank level as a percentage.",
        0x33 to "Barometric (atmospheric) pressure, used by the engine computer as a baseline for other pressure readings.",
        0x42 to "The voltage the engine computer itself is seeing on its power supply - not the same sensor as the standalone battery-voltage reading, but should track it closely.",
        0x43 to "How much of the engine's total available power is being used right now, as a percentage - a load-based figure rather than a simple throttle-position one.",
        0x44 to "The current air/fuel mixture the engine computer is commanding, shown as a ratio to the chemically ideal (stoichiometric) mix. 1.0 means it's targeting the ideal mix.",
        0x45 to "How far the throttle plate is open relative to its learned closed position - a secondary throttle reading some cars use instead of, or alongside, PID 0x11.",
        0x49 to "The accelerator pedal position as the driver is pressing it (before any cruise-control or traction-control adjustment).",
        0x4C to "What percentage the engine computer is electronically commanding the throttle to - on modern drive-by-wire engines this can differ slightly from the physical pedal position above.",
        0x5A to "How far the accelerator pedal is pressed, as a relative percentage of its travel.",
    )

    fun forPid(pid: Int): String? = text[pid]
}

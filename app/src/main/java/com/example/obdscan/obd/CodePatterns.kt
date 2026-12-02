package com.example.obdscan.obd

/**
 * Looks at the current set of codes together, not one at a time, and surfaces a one-line insight
 * when a known combination usually points to one shared root cause rather than unrelated faults.
 * Deliberately conservative: only well-established, widely-documented pairings are included, and
 * every insight is phrased as "often/usually", never a diagnosis.
 */
object CodePatterns {
    private fun has(codes: Set<String>, vararg any: String) = any.any { it in codes }
    private fun hasAll(codes: Set<String>, vararg all: String) = all.all { it in codes }

    fun insights(codes: Collection<String>): List<String> {
        val c = codes.toSet()
        val out = mutableListOf<String>()

        if (hasAll(c, "P0171", "P0174")) {
            out += "P0171 and P0174 together (lean on both banks) usually point to something affecting the whole engine - " +
                "a vacuum leak, a dirty/failing MAF sensor, low fuel pressure, or a bad PCV system - rather than two separate " +
                "bank-specific problems, since a single-bank-only issue would normally only trip one of the two codes."
        }
        if (hasAll(c, "P0172", "P0175")) {
            out += "P0172 and P0175 together (rich on both banks) usually point to something shared - fuel pressure too " +
                "high, a failing MAF under-reporting air flow, or a stuck-open EVAP purge valve - rather than two separate " +
                "injectors failing at once."
        }
        if (has(c, "P0171", "P0174") && has(c, "P0172", "P0175")) {
            out += "Lean and rich codes appearing together is unusual and worth a second look - it can mean the fuel trims " +
                "are oscillating (common with an intermittent vacuum leak or a MAF sensor that's noisy rather than simply " +
                "off) rather than a steady too-lean or too-rich condition."
        }
        if (c.count { it.startsWith("P030") || it == "P0316" } >= 2 && !has(c, "P0300")) {
            out += "Misfire codes on more than one specific cylinder, with no \"random/multiple cylinder\" code, often " +
                "shares one cause across those cylinders - a fuel or vacuum issue affecting that section of the engine, " +
                "a batch of worn spark plugs replaced at the same time, or (on V-engines) an ignition coil pack feeding " +
                "more than one cylinder - rather than coincidental, unrelated failures."
        }
        if (has(c, "P0300") && (has(c, "P0171", "P0174") || has(c, "P0172", "P0175"))) {
            out += "A random/multiple-cylinder misfire code alongside a fuel trim code often share the same root cause - " +
                "an incorrect air/fuel mixture (lean or rich) can itself cause misfires, so it's worth chasing the fuel " +
                "trim cause first rather than treating the misfire as separate."
        }
        if (hasAll(c, "P0420", "P0171")) out += catalystTrimNote("P0420", "bank 1")
        if (hasAll(c, "P0430", "P0174")) out += catalystTrimNote("P0430", "bank 2")
        if ((has(c, "P0130", "P0131", "P0132", "P0133", "P0134", "P0135") && has(c, "P0420")) ||
            (has(c, "P0150", "P0151", "P0152", "P0153", "P0154", "P0155") && has(c, "P0430"))
        ) {
            out += "An upstream O2 sensor code alongside a catalyst efficiency code is worth untangling in that order: " +
                "a failing upstream sensor can feed the ECU bad information and make a perfectly good catalyst look " +
                "inefficient, so fixing the sensor first and re-testing is usually cheaper than replacing the catalyst."
        }
        if (hasAll(c, "P0441", "P0455")) {
            out += "P0441 (incorrect purge flow) and P0455 (large EVAP leak) together often come from the same loose or " +
                "missing fuel cap, or a large disconnected hose in the vapor system - check those before assuming two " +
                "separate faults."
        }
        if (has(c, "P0335", "P0336", "P0337", "P0338", "P0339") && has(c, "P0300")) {
            out += "A crankshaft position sensor code alongside a random misfire code is worth checking together - a " +
                "marginal crank sensor signal can itself look like a misfire to the ECU, even when no cylinder is " +
                "actually misfiring."
        }
        if (has(c, "P0325", "P0326", "P0327", "P0328") && has(c, "P0300", "P0301", "P0302", "P0303", "P0304")) {
            out += "A knock sensor code alongside a misfire code can share a cause: the ECU sometimes misreads knock " +
                "sensor noise from a real misfire, or pulls timing in response to perceived knock in a way that makes " +
                "running rough worse."
        }

        return out
    }

    private fun catalystTrimNote(catCode: String, bank: String) =
        "$catCode alongside a lean fuel trim code on the same $bank is a common pairing: running lean for a while can " +
            "push the catalyst past its efficiency threshold without the catalyst itself being worn out, so it's worth " +
            "resolving the fuel trim cause first and re-checking the catalyst monitor afterward."
}

package com.example.obdscan.obd

import kotlin.math.abs

data class Finding(val label: String, val value: String, val ok: Boolean?, val note: String = "")

class GuidedStep(
    val text: String,
    val pids: List<Int> = emptyList(),
    val evaluate: (Map<Int, Double>) -> List<Finding> = { emptyList() },
)

class GuidedCheck(val title: String, private val ranges: List<IntRange>, val steps: List<GuidedStep>) {
    fun appliesTo(code: String): Boolean {
        if (code.length < 5 || code[0] != 'P') return false
        val n = code.substring(1, 5).toIntOrNull(16) ?: return false
        return ranges.any { n in it }
    }
}

/**
 * Read-only "what to check" flows for common sensor codes. Each step may read a few live values once
 * and compare them with what physics says they should be in that situation. Nothing is written to the car.
 */
object Guided {
    fun forCode(code: String): GuidedCheck? = checks.firstOrNull { it.appliesTo(code) }

    private fun missing(name: String) = Finding(name, "not available", null, "This car doesn't report it.")

    private fun mapEval(v: Map<Int, Double>): List<Finding> {
        val map = v[0x0B]
        val baro = v[0x33]
        if (map == null) return listOf(missing("Manifold pressure"))
        val ok = if (baro != null) abs(map - baro) <= 10 else map in 85.0..105.0
        val out = mutableListOf(
            Finding(
                "Manifold pressure", "${fmt(map)} kPa", ok,
                if (ok) "About atmospheric pressure, as expected with the engine off."
                else "With the engine off this should be about atmospheric pressure (roughly 85-105 kPa). A far-off value points to the sensor, its wiring or its connector.",
            ),
        )
        if (baro != null) out += Finding("Barometric pressure", "${fmt(baro)} kPa", null)
        return out
    }

    private fun tempEval(v: Map<Int, Double>): List<Finding> {
        val c = v[0x05]
        val a = v[0x0F]
        val out = mutableListOf<Finding>()
        fun edge(t: Double) = t <= -39 || t >= 150
        out += if (c == null) missing("Coolant temperature") else
            Finding("Coolant temperature", "${fmt(c)} °C", if (edge(c)) false else null,
                if (edge(c)) "At the very end of the sensor's range, typical of an open or shorted circuit." else "")
        out += if (a == null) missing("Intake air temperature") else
            Finding("Intake air temperature", "${fmt(a)} °C", if (edge(a)) false else null,
                if (edge(a)) "At the very end of the sensor's range, typical of an open or shorted circuit." else "")
        if (c != null && a != null) {
            val d = abs(c - a)
            out += Finding(
                "Difference", "${fmt(d)} °C", d <= 10,
                if (d <= 10) "Close together, as expected on a cold engine."
                else "Large gap. Normal if the engine ran recently; on a fully cold engine it suggests one sensor is off.",
            )
        }
        return out
    }

    private val coldEngineStep = GuidedStep(
        "Let the car stand for several hours so the engine is fully cold, turn the ignition on with the engine off, then tap Check now. Both temperatures should be close to each other.",
        listOf(0x05, 0x0F),
    ) { v -> tempEval(v) }

    private val mapCheck = GuidedCheck(
        "manifold / boost pressure sensor",
        listOf(0x0105..0x0109, 0x0236..0x0239, 0x0069..0x0069, 0x2227..0x2230),
        listOf(
            GuidedStep("Turn the ignition on with the engine off and wait a few seconds.", listOf(0x0B, 0x33)) { v -> mapEval(v) },
            GuidedStep(
                "Still with the engine off: gently wiggle the sensor's connector and wiring, then tap Check now again. A reading that jumps around points to a loose connector or damaged wire.",
                listOf(0x0B, 0x33),
            ) { v -> mapEval(v) },
            GuidedStep("Inspect the sensor connector for corrosion, oil, bent pins or damage, and any hose feeding the sensor for cracks or blockage."),
        ),
    )

    private val coolantCheck = GuidedCheck(
        "coolant temperature sensor",
        listOf(0x0115..0x0119, 0x0125..0x0128),
        listOf(
            coldEngineStep,
            GuidedStep("Inspect the sensor's connector and wiring for damage, corrosion or coolant leaks around the sensor."),
        ),
    )

    private val intakeCheck = GuidedCheck(
        "intake air temperature sensor",
        listOf(0x0110..0x0114),
        listOf(
            coldEngineStep,
            GuidedStep("Inspect the sensor's connector and wiring, and check the intake pipe it sits in for oil or dirt on the sensor tip."),
        ),
    )

    private val mafCheck = GuidedCheck(
        "air flow (MAF) sensor",
        listOf(0x0100..0x0104),
        listOf(
            GuidedStep("Turn the ignition on with the engine off, then tap Check now. Air flow should be near zero.", listOf(0x10)) { v ->
                val maf = v[0x10]
                if (maf == null) listOf(missing("Air flow"))
                else listOf(Finding("Air flow", "${fmt(maf)} g/s", maf <= 3, if (maf <= 3) "Near zero, as expected with the engine off." else "Should be near zero with the engine off."))
            },
            GuidedStep("Check the air filter, the intake pipe between the sensor and the engine for cracks or loose clamps, and the sensor's connector."),
        ),
    )

    private val throttleCheck = GuidedCheck(
        "throttle / pedal position",
        listOf(0x0120..0x0124, 0x0220..0x0224, 0x2135..0x2135),
        listOf(
            GuidedStep("Turn the ignition on with the engine off and your foot off the pedal, then tap Check now.", listOf(0x11)) { v ->
                val t = v[0x11]
                if (t == null) listOf(missing("Throttle position"))
                else listOf(Finding("Throttle position", "${fmt(t)} %", t <= 25, if (t <= 25) "Near closed, as expected." else "Should be near its closed value with your foot off the pedal."))
            },
            GuidedStep("Check the connector and wiring at the throttle body or pedal, and look for dirt or oil build-up in the throttle body."),
        ),
    )

    // ---- Fuel trim (lean / rich) -------------------------------------------------------------

    private fun trimEval(v: Map<Int, Double>, stftPid: Int, ltftPid: Int, bank: String, lean: Boolean): List<Finding> {
        val stft = v[stftPid]
        val ltft = v[ltftPid]
        if (stft == null && ltft == null) return listOf(missing("Fuel trim ($bank)"))
        val out = mutableListOf<Finding>()
        val dir = if (lean) "adding" else "removing"
        val sign = if (lean) "positive" else "negative"
        stft?.let {
            val extreme = abs(it) > 25
            out += Finding(
                "Short-term trim ($bank)", "${fmt(it)} %", if (extreme) false else null,
                "A $sign value means the ECU is $dir fuel moment-to-moment, which fits the code. " +
                    if (extreme) "A swing this large usually points to something sizeable - a vacuum/intake leak, a dirty or failing MAF/airflow sensor, or (for rich) a leaking injector or fuel pressure that's too high."
                    else "Moderate values like this can still come from a sensor that's drifted or aging.",
            )
        }
        ltft?.let {
            val extreme = abs(it) > 15
            out += Finding(
                "Long-term trim ($bank)", "${fmt(it)} %", if (extreme) false else null,
                "The adjustment the ECU has learned over time, as opposed to the moment-to-moment short-term figure above. " +
                    if (extreme) "A large learned value means this isn't a one-off - the car is consistently correcting for something."
                    else "Within a fairly normal learned range.",
            )
        }
        return out
    }

    private val fuelTrimLeanCheck = GuidedCheck(
        "fuel trim (running lean)",
        listOf(0x0171..0x0171, 0x0174..0x0174),
        listOf(
            GuidedStep(
                "Let the engine idle fully warmed up, then tap Check now. Positive trim numbers mean the ECU is adding fuel to compensate for an air/fuel mix it reads as too lean.",
                listOf(0x06, 0x07),
            ) { v -> trimEval(v, 0x06, 0x07, "bank 1", lean = true) },
            GuidedStep(
                "If your code is for bank 2, check bank 2's trims the same way.",
                listOf(0x08, 0x09),
            ) { v -> trimEval(v, 0x08, 0x09, "bank 2", lean = true) },
            GuidedStep(
                "Common causes worth checking by hand: a vacuum or intake leak (listen for a hiss near idle, check hoses and the intake boot), a dirty or failing MAF sensor, a weak fuel pump or clogged fuel filter, or a leaking EVAP purge valve stuck open.",
            ),
        ),
    )

    private val fuelTrimRichCheck = GuidedCheck(
        "fuel trim (running rich)",
        listOf(0x0172..0x0172, 0x0175..0x0175),
        listOf(
            GuidedStep(
                "Let the engine idle fully warmed up, then tap Check now. Negative trim numbers mean the ECU is removing fuel to compensate for an air/fuel mix it reads as too rich.",
                listOf(0x06, 0x07),
            ) { v -> trimEval(v, 0x06, 0x07, "bank 1", lean = false) },
            GuidedStep(
                "If your code is for bank 2, check bank 2's trims the same way.",
                listOf(0x08, 0x09),
            ) { v -> trimEval(v, 0x08, 0x09, "bank 2", lean = false) },
            GuidedStep(
                "Common causes worth checking by hand: a leaking fuel injector, fuel pressure regulator stuck giving too much pressure, a failing MAF sensor that's under-reporting air flow, or a stuck-open secondary air or EVAP purge path drawing in extra fuel vapor.",
            ),
        ),
    )

    // ---- O2 sensor circuit --------------------------------------------------------------------

    private fun o2Eval(v: Map<Int, Double>): List<Finding> {
        val pids = listOf(0x14 to "B1S1", 0x15 to "B1S2", 0x18 to "B2S1", 0x19 to "B2S2")
        val out = mutableListOf<Finding>()
        for ((pid, label) in pids) {
            val value = v[pid] ?: continue
            val stuck = value <= 0.02 || value >= 4.9
            out += Finding(
                "O2 sensor $label", "${fmt(value)} V", if (stuck) false else null,
                if (stuck) "Pinned at the very bottom or top of the range, typical of an open circuit, a short, or a disconnected sensor."
                else "A single snapshot can't show whether it's switching normally (a healthy sensor rides up and down roughly every second) - this just confirms it isn't stuck.",
            )
        }
        return if (out.isEmpty()) listOf(missing("O2 sensor voltages")) else out
    }

    private val o2CircuitCheck = GuidedCheck(
        "O2 sensor circuit",
        listOf(0x0130..0x0167),
        listOf(
            GuidedStep(
                "With the engine running and warmed up, tap Check now. A voltage stuck at (or very near) 0 V or 5 V usually means a wiring or connector fault rather than a worn sensor.",
                listOf(0x14, 0x15, 0x18, 0x19),
            ) { v -> o2Eval(v) },
            GuidedStep(
                "For a better look at whether a sensor is switching normally, add it to the Live page's Graph tab and watch it for 30-60 seconds at idle - it should ride up and down, not sit flat.",
            ),
            GuidedStep("Inspect the sensor's connector and wiring for corrosion, melted insulation (sensors run hot) or a loose pin."),
        ),
    )

    // ---- EVAP system ----------------------------------------------------------------------

    private val evapCheck = GuidedCheck(
        "EVAP (fuel vapor) system",
        listOf(0x0440..0x0457),
        listOf(
            GuidedStep(
                "First, the easy one: make sure the fuel cap is on and clicked/tightened fully - this is by far the most common cause of these codes, especially \"small leak\" ones. Drive for a day or two after retightening it before assuming there's a real fault.",
            ),
            GuidedStep(
                "With the engine running, tap Check now for a couple of readings the system exposes.",
                listOf(0x2E, 0x54, 0x2F),
            ) { v ->
                val out = mutableListOf<Finding>()
                v[0x2E]?.let { out += Finding("Commanded EVAP purge", "${fmt(it)} %", null, "How much the ECU is currently telling the purge valve to open.") }
                v[0x54]?.let { out += Finding("EVAP vapor pressure", "${fmt(it)} Pa", null, "A very small pressure/vacuum here, not a strong one - the system runs close to atmospheric except briefly during a leak test.") }
                v[0x2F]?.let { out += Finding("Fuel level", "${fmt(it)} %", null, "Shown for context: a very full or very empty tank can affect when the car is willing to run its own leak test.") }
                if (out.isEmpty()) listOf(missing("EVAP readings")) else out
            },
            GuidedStep(
                "Beyond the cap: inspect visible fuel vapor hoses, the charcoal canister and the purge/vent valves for cracks or a loose connection. A \"large leak\" code points to something obvious (cap, a disconnected hose); a \"small leak\" code can be as minor as a pinhole or a worn cap seal.",
            ),
        ),
    )

    // ---- Misfire --------------------------------------------------------------------------

    private val misfireCheck = GuidedCheck(
        "misfire",
        listOf(0x0300..0x0316),
        listOf(
            GuidedStep(
                "Misfire codes come from the car counting irregular crankshaft speed, not from a single live reading - there's no PID that says \"cylinder 3 is misfiring\". Tap Check now just for context.",
                listOf(0x0C, 0x0E),
            ) { v ->
                val out = mutableListOf<Finding>()
                v[0x0C]?.let { out += Finding("RPM", "${fmt(it)} rpm", null, "A rough or hunting idle while this is read can itself be a sign of an active misfire.") }
                v[0x0E]?.let { out += Finding("Timing advance", "${fmt(it)} °", null) }
                if (out.isEmpty()) listOf(missing("Engine readings")) else out
            },
            GuidedStep(
                "Open the Self-test results (Mode 06) page and look at the misfire test IDs (0x0B and 0x0C) under each cylinder's group - these are the car's own regulated misfire counters and are labeled \"likely: misfire counts\" since that part is standardized across manufacturers.",
            ),
            GuidedStep(
                "A code naming one specific cylinder points at that cylinder's spark plug, ignition coil, or injector; a \"random/multiple cylinder\" code more often points to something shared - vacuum leak, fuel pressure, or low-quality fuel.",
            ),
        ),
    )

    // ---- Catalyst efficiency ----------------------------------------------------------------

    private val catalystCheck = GuidedCheck(
        "catalyst efficiency",
        listOf(0x0420..0x0420, 0x0430..0x0430),
        listOf(
            GuidedStep(
                "This code compares the oxygen sensor before the catalyst with the one after it, over time - a single reading of each won't show the pattern. Tap Check now for a starting snapshot.",
                listOf(0x14, 0x15, 0x18, 0x19),
            ) { v ->
                val out = mutableListOf<Finding>()
                v[0x14]?.let { out += Finding("O2 sensor B1S1 (pre-cat)", "${fmt(it)} V", null, "Upstream of the catalyst - should swing actively between roughly 0.1 V and 0.9 V.") }
                v[0x15]?.let { out += Finding("O2 sensor B1S2 (post-cat)", "${fmt(it)} V", null, "Downstream of the catalyst - a healthy catalyst keeps this comparatively steady.") }
                v[0x18]?.let { out += Finding("O2 sensor B2S1 (pre-cat)", "${fmt(it)} V", null) }
                v[0x19]?.let { out += Finding("O2 sensor B2S2 (post-cat)", "${fmt(it)} V", null) }
                if (out.isEmpty()) listOf(missing("O2 sensor voltages")) else out
            },
            GuidedStep(
                "For the real test: add the pre-cat and post-cat sensors for the affected bank to the Live page's Graph tab, then drive at a steady speed for a minute or two. A healthy catalyst keeps the post-cat line noticeably flatter than the actively-swinging pre-cat line; if they look almost identical, the catalyst isn't filtering the signal the way it should.",
            ),
            GuidedStep(
                "Before assuming the catalyst itself is worn out: an upstream O2 sensor that's aging or a small exhaust leak ahead of the sensor can produce the same code. Also check for any other codes affecting fuel trim or misfire - fixing those first sometimes clears this one on its own, since a catalyst that's being run rich or lean for a while can show false inefficiency.",
            ),
        ),
    )

    private val checks = listOf(
        mapCheck, coolantCheck, intakeCheck, mafCheck, throttleCheck,
        fuelTrimLeanCheck, fuelTrimRichCheck, o2CircuitCheck, evapCheck, misfireCheck, catalystCheck,
    )
}

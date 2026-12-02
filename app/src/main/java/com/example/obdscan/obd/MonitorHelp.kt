package com.example.obdscan.obd

/**
 * Plain-English explanations of the emissions "readiness" self-test monitors shown on the Overview
 * page. These mirror PidHelp.kt's tap-to-explain pattern but for monitor names rather than PIDs.
 * Text is generic (not vehicle-specific) since the monitor set and exact logic varies by manufacturer.
 */
object MonitorHelp {
    private val petrol = mapOf(
        "Misfire" to "Watches for cylinders that aren't firing properly, using small fluctuations in how fast the crankshaft spins. It runs continuously, not just once per drive cycle.",
        "Fuel system" to "Watches how far the fuel trim values (how much the ECU is adding or removing fuel) have to move to keep the mixture correct. It runs continuously.",
        "Components" to "A catch-all check on sensors and actuators that don't have their own dedicated monitor, mainly circuit continuity and out-of-range checks. It runs continuously.",
        "Catalyst" to "Compares the oxygen sensor readings before and after the catalytic converter to judge how well it's still converting pollutants. Usually needs a drive with some steady highway-speed cruising to complete.",
        "Heated catalyst" to "Checks that the catalytic converter's heater (on vehicles that have one) is bringing it up to operating temperature properly, mainly during cold starts.",
        "EVAP system" to "Pressurizes or draws a vacuum on the fuel vapor system (tank, cap, charcoal canister, hoses) and checks it holds, to catch leaks that let fuel vapor escape to the atmosphere. A loose or missing fuel cap is the single most common reason this fails or won't complete.",
        "Secondary air" to "Checks the system (on vehicles equipped with one) that injects extra air into the exhaust right after a cold start to help the catalyst light off faster.",
        "A/C refrigerant" to "Checks the air conditioning system for refrigerant leaks, on vehicles required to monitor this.",
        "O2 sensor" to "Checks that the oxygen sensors respond quickly and switch properly between rich and lean readings, since a slow sensor makes fuel control less precise.",
        "O2 sensor heater" to "Checks that each oxygen sensor's internal heater (which gets it to operating temperature quickly after startup) is working.",
        "EGR" to "Checks that the exhaust gas recirculation valve opens and closes correctly and that the flow it produces matches what's commanded, since EGR is used to lower combustion temperatures and reduce NOx.",
    )

    private val diesel = mapOf(
        "NMHC catalyst" to "Checks the diesel oxidation catalyst, which reduces unburned hydrocarbons and carbon monoxide in diesel exhaust.",
        "NOx / SCR" to "Checks the NOx after-treatment system - on vehicles with selective catalytic reduction (SCR), this includes the diesel exhaust fluid (DEF/AdBlue) dosing system.",
        "Boost pressure" to "Checks the turbocharger boost control system for leaks or a boost level that doesn't match what's commanded.",
        "Exhaust gas sensor" to "Checks sensors in the exhaust stream (such as NOx or wide-range oxygen sensors) used by the diesel emissions systems.",
        "Particulate filter" to "Checks the diesel particulate filter (DPF) for clogging or a failure to regenerate (the periodic high-temperature burn-off that clears trapped soot).",
        "EGR / VVT" to "Checks the exhaust gas recirculation system and, on engines that have it, variable valve timing.",
    )

    fun forMonitor(name: String): String? = petrol[name] ?: diesel[name]
}

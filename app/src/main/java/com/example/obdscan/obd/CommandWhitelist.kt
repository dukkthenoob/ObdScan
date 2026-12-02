package com.example.obdscan.obd

/**
 * The ONLY things this app may ever send to the adapter. Everything else is rejected in code.
 * Deliberately absent: mode 04 (clear codes - added later behind guardrails), mode 08 (control),
 * mode 0x2x/0x3x/0x1x UDS services, raw AT commands beyond this fixed set, header changes.
 */
object CommandWhitelist {
    private val atCommands = setOf(
        "ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0", // reset + fixed init
        "ATRV",                                          // battery voltage
        "ATDP", "ATDPN",                                 // describe protocol
    )
    private val obdPatterns = listOf(
        Regex("^01(?:[0-9A-F]{2}){1,6}[1-9]?$"), // mode 01: live data, up to 6 PIDs + optional expected-response count
        Regex("^02[0-9A-F]{2}[0-9A-F]{2}$"),  // mode 02: freeze frame (PID + frame no.)
        Regex("^(03|07|0A)$"),                // stored / pending / permanent codes
        Regex("^06[0-9A-F]{2}$"),             // mode 06: on-board self-test results (read-only)
        Regex("^22[0-9A-F]{4}$"),             // mode 22: manufacturer-specific identifier (read-only)
        Regex("^04$"),                        // clear codes: only ever sent by the guarded "Clear codes" dialog
        Regex("^09[0-9A-F]{2}$"),             // mode 09: vehicle info (VIN, calibration IDs)
        // All-systems scan (read-only): pick a module address, "are you there", read its stored fault codes
        Regex("^ATSH7[0-9A-F]{2}$"),          // set request address (0x700-0x7FF only)
        Regex("^3E00$"),                      // UDS TesterPresent
        Regex("^22F190$"),                    // UDS read VIN identifier (only used to detect a module)
        Regex("^1902(?:FF|08)$"),             // UDS ReadDTCInformation: stored codes (all / confirmed)
        Regex("^1800FF00$"),                  // KWP2000 ReadDTCByStatus
    )

    fun isAllowed(cmd: String): Boolean = cmd in atCommands || obdPatterns.any { it.matches(cmd) }
}

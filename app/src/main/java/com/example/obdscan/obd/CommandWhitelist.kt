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

        // PSA/Citroën/Peugeot engine-ECU read (experimental, read-only). Fixed addressing and flow
        // control exactly as confirmed from a real captured session (see PsaCmm) - not a general
        // "any header/any local identifier" allowance.
        Regex("^ATSH6A8$"),                   // PSA engine ECU request header
        Regex("^ATCM7FF$"),                   // CAN mask
        Regex("^ATCF688$"),                   // CAN filter: PSA engine ECU response header
        Regex("^ATCAF1$"),                    // CAN auto-formatting on
        Regex("^ATCAF0$"),                    // CAN auto-formatting off - this adapter's actual
                                               // default; must be restored after the PSA probe
                                               // turns it on, or every normal command afterward
                                               // comes back as raw, unparseable garbage
        Regex("^ATCFC1$"),                    // flow control on
        Regex("^ATCFC0$"),                    // flow control off (cleanup)
        Regex("^ATCM7F8$"),                   // (legacy, unused) CAN mask restore attempt - turned
                                               // out not to match every car's real auto filtering
        Regex("^ATCF7E8$"),                   // (legacy, unused) CAN filter restore attempt - see above
        Regex("^ATCM000$"),                   // (legacy, unused) CAN mask reopened to accept all
        Regex("^ATCF000$"),                   // (legacy, unused) CAN filter reopened to accept all
        Regex("^ATFCSD300000$"),              // flow-control data template
        Regex("^ATFCSH6A8$"),                 // flow-control header
        Regex("^ATFCSM1$"),                   // flow-control mode
        Regex("^81$"),                        // legacy StartCommunication "wake up" - sent before
                                               // the session request; confirmed from the real
                                               // capture that this ECU won't answer 10C0 cold
        Regex("^1003$"),                      // UDS DiagnosticSessionControl (extended session) -
                                               // also sent before 10C0 in the real capture; this
                                               // ECU answers it with a negative response (7F 10 12)
                                               // but still needs to see it first
        Regex("^10C0$"),                      // KWP2000-PSA: start "PSA diagnostic session"
        Regex("^20$"),                        // KWP2000 StopDiagnosticSession (no subfunction) -
                                               // sent in the probe's teardown so the ECU actually
                                               // leaves the session 10C0 put it into. A UDS-style
                                               // "1001" was tried first and rejected with "subfunction
                                               // not supported" - the same rejection 1003 always gets
                                               // - confirming this ECU speaks KWP2000, not UDS, and
                                               // KWP2000's session-end service is 0x20, not SID 0x10
        Regex("^21(?:FE|C8|CC|C6|C5|C4|C0|B0)$"), // KWP2000-PSA ReadDataByLocalIdentifier: only the
                                               // specific identifiers confirmed from the real capture
    )

    fun isAllowed(cmd: String): Boolean = cmd in atCommands || obdPatterns.any { it.matches(cmd) }
}

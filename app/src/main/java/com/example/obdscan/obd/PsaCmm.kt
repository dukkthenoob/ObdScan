package com.example.obdscan.obd

/**
 * A small, hand-verified subset of the PSA/Citroën/Peugeot engine ECU's own proprietary
 * diagnostic protocol (KWP2000-PSA, not SAE J1979/UDS) - for the Siemens/Continental "SID803"
 * and "SID803A" ECUs specifically. Every field here (address, local identifiers, byte positions,
 * scales, units) comes from the PSA-RE project (github.com/prototux/PSA-RE, Apache-2.0 licensed,
 * open reverse-engineering of PSA's own protocol).
 *
 * Unlike the first version of this file, the addressing, the exact ELM327 init sequence, the set
 * of local identifiers (0xFE, 0xC8, 0xCC, 0xC6, 0xC5, 0xC4, 0xC0, 0xB0) and the ENGINE_SPEED and
 * COOLANT_TEMPERATURE fields are no longer just "copied from PSA-RE and hoped to be right" - they
 * were confirmed against a real Bluetooth capture of an actual diagnostic app (EOBD Facile) reading
 * this exact car (a Citroën C2 8HZ 1.4 HDI). The capture showed the app polling precisely these
 * eight local identifiers in this order, at this address, with this flow-control setup, and
 * ENGINE_SPEED/COOLANT_TEMPERATURE came back identical across the different local identifiers that
 * each separately document them (a strong internal cross-check that the byte layout and scaling
 * are right, not a coincidence).
 *
 * One field PSA-RE documents for LID 0xC6, ATMOSPHERIC_PRESSURE, is deliberately left out: decoded
 * exactly as PSA-RE specifies it, it produced a reading of about 4300 mbar - more than four times
 * real atmospheric pressure, and physically impossible. That means PSA-RE's own documentation for
 * that one field (factor or byte position) doesn't hold for this ECU, so rather than show a number
 * that is confirmed-looking but wrong, it's left out entirely. Everything else below passed this
 * same sanity check against the real capture.
 *
 * [PsaCmm.knownPartNumbers] still decides [ObdSession.PsaSessionResult.confirmed]: if the connected
 * ECU's own reported part number matches one of these documented SID803/SID803A variants, the
 * reading is confirmed for that exact ECU; if not, the same request format is still tried (it's a
 * reasonable guess for a closely related ECU, and is now additionally backed by a real capture
 * showing a near-identical ECU responding correctly to it), but the result must still be shown to
 * the person as unconfirmed, not as verified for their specific car's exact ECU part number.
 */
object PsaCmm {
    /** CAN addressing documented for both SID803 and SID803A - reached via the OBD gateway. */
    const val REQUEST_HDR = 0x6A8
    const val RESPONSE_HDR = 0x688

    /** "PSA diagnostic session" - required before local-identifier reads are accepted. */
    const val SESSION = 0xC0

    /** Local identifier for ECU/supplier identification (part number, software reference). */
    const val LID_IDENTIFICATION = 0xFE

    /**
     * One decoded sub-byte field. [byte] is the 1-indexed byte position within the data that
     * follows the "61 <LID>" response header, exactly as PSA-RE documents it (e.g. "4.7-4.0" ->
     * byte = 4, hiBit = 7, loBit = 0). A plain on/off or enum field has factor 1.0, offset 0.0 and
     * an empty unit, and is reported as its raw numeric code rather than a guessed label - PSA-RE's
     * own enum text for a couple of these fields is visibly scrambled (copy-paste errors in that
     * project itself), so repeating it here would be passing along someone else's mistake as if it
     * were ours to vouch for.
     */
    data class LiveField(
        val name: String,
        val byte: Int,
        val hiBit: Int,
        val loBit: Int,
        val factor: Double = 1.0,
        val offset: Double = 0.0,
        val unit: String = "",
    )

    /** One local-identifier record: its fields, decoded from PSA-RE's lids/<LID>.yml. */
    data class LiveRecord(val lid: Int, val fields: List<LiveField>)

    /**
     * The eight local identifiers EOBD Facile was observed polling, in the order it polled them,
     * against the yml files under diag/AEE2004.full/CMM/HDI_SID803/lids/. ATMOSPHERIC_PRESSURE (LID 0xC6) is
     * omitted - see the file comment above.
     */
    val liveRecords: List<LiveRecord> = listOf(
        LiveRecord(
            0xC8, listOf(
                LiveField("Measured injected flow", 4, 7, 0, factor = 1.028, unit = "mg/stroke"),
                LiveField("Pre-injection advance", 7, 7, 0, factor = 1.412, offset = -120.0, unit = "deg"),
                LiveField("Main injection advance", 8, 7, 0, factor = 1.412, offset = -120.0, unit = "deg"),
                LiveField("Injector voltage", 9, 7, 0, factor = 0.378, unit = "V"),
                LiveField("Cylinder 4 injector flow correction", 11, 7, 0, factor = 0.78, unit = "%"),
                LiveField("Cylinder 2 injector flow correction", 12, 7, 0, factor = 0.78, unit = "%"),
                LiveField("Cylinder 1 injector flow correction", 13, 7, 0, factor = 0.78, unit = "%"),
                LiveField("Cylinder 3 injector flow correction", 14, 7, 0, factor = 0.78, unit = "%"),
                LiveField("Pressure regulator duty cycle", 16, 7, 0, factor = 0.4, unit = "%"),
                LiveField("Flow regulator duty cycle", 17, 7, 0, factor = 0.4, unit = "%"),
                LiveField("EGR valve duty cycle", 20, 7, 0, factor = 0.4, unit = "%"),
            )
        ),
        LiveRecord(
            0xCC, listOf(
                LiveField("Engine speed (alt. reading)", 1, 7, 0, factor = 32.0, unit = "rpm"),
                LiveField("Reference fuel pressure", 5, 7, 0, factor = 7.84, unit = "bar"),
                LiveField("Measured fuel pressure", 6, 7, 0, factor = 7.84, unit = "bar"),
                LiveField("Air flow reference", 7, 7, 0, factor = 5.45, unit = "mg/stroke"),
                LiveField("Measured air flow", 8, 7, 0, factor = 5.45, unit = "mg/stroke"),
                LiveField("Injection time", 11, 7, 0, factor = 1.1028, unit = "ms"),
                LiveField("Camshaft/crankshaft synchronised", 13, 4, 4),
            )
        ),
        LiveRecord(
            0xC6, listOf(
                LiveField("Ignition positive voltage", 4, 7, 0, factor = 0.113, unit = "V"),
                LiveField("Engine coolant temperature", 5, 7, 0, offset = -40.0, unit = "°C"),
                LiveField("Air temperature at flow sensor", 6, 7, 0, offset = -40.0, unit = "°C"),
                LiveField("Fuel temperature", 7, 7, 0, offset = -40.0, unit = "°C"),
                LiveField("Accelerator pedal position", 9, 7, 0, factor = 0.3922, unit = "%"),
                LiveField("Accelerator kick-down switch", 10, 0, 0),
            )
        ),
        LiveRecord(
            0xC5, listOf(
                LiveField("Cooling fan relay active", 1, 0, 0),
                LiveField("Cooling fan speed", 2, 7, 0, factor = 0.3922, unit = "%"),
            )
        ),
        LiveRecord(
            0xC4, listOf(
                LiveField("Engine speed", 1, 7, 0, factor = 32.0, unit = "rpm"),
                LiveField("Supply relay active", 16, 0, 0),
                LiveField("Vehicle speed", 19, 7, 0, unit = "km/h"),
                LiveField("Gearbox ratio (raw code)", 21, 7, 0),
            )
        ),
        LiveRecord(
            0xC0, listOf(
                LiveField("Engine speed (alt. reading 2)", 1, 7, 0, factor = 32.0, unit = "rpm"),
                LiveField("Battery voltage", 2, 7, 0, factor = 0.113, unit = "V"),
                LiveField("Turbo pressure reference", 8, 7, 0, factor = 21.3, unit = "mbar"),
                LiveField("Inlet manifold air temperature", 9, 7, 0, offset = -40.0, unit = "°C"),
                LiveField("Coolant temperature (alt. reading)", 10, 7, 0, offset = -40.0, unit = "°C"),
                LiveField("Turbo pressure", 15, 7, 0, factor = 21.309, unit = "mbar"),
                LiveField("Injector programming (raw code)", 16, 7, 0),
            )
        ),
        LiveRecord(
            0xB0, listOf(
                LiveField("Control unit condition (raw code)", 1, 7, 0),
                LiveField("Immobiliser programming status (raw code)", 2, 7, 0),
                LiveField("Unlock-transmission problem flags (raw code)", 3, 7, 0),
                LiveField("App (raw code)", 4, 7, 0),
            )
        ),
    )

    /**
     * Every part number PSA-RE lists as a confirmed SID803 or SID803A variant - copied verbatim
     * from that project's diag/AEE2004.full/CMM/HDI_SID803{,A}/ecu.yml. An ECU whose own reported
     * part number isn't in this set is not one of these two documented ECUs, even if it answers
     * the same requests.
     */
    val knownPartNumbers: Set<String> = (
        "556432,560617,561716,587642,628015,636099,584322,628030,636100,605933,582121,593430,604974,583445,628028,636097,545840,522055,545841,550519,551473,557170,560612,564129,561711,587646,522051,551476,557175,560613,564130,561712,587647,560620,568150,587648,557188,628022,628023,628025,499207,499209,636092,636094,636093,499214,636106,636108,552581,583450,583451,583454,628032,628031,628035,630092,636095,636109,636111,583452,583453,582131,582132,622727,628036,628037,630078,630693,630696,560618,568148,560619,568149,605081,605082,628026,628027,555658,636107,605067,607807,607808,636110,605066,605070,605072,499211,522057,499212,499210,522054,560617,561716,587642,583445,622729,628015,628028,636099,636097,636098,628016,628029,561710,582123,583447,587643,492987,522048,522049,545839,550518,552307,554745,564131,557166,605933,607470,628039,636101," +
            "573036,582126,601860,607810,616174,618354,622728,630143,636080,643954,630079,636067,573037,582128,601864,607809,616176,618351,622740,630149,636082,643956,630091,605068,582129,597736,601861,607811,616175,616177,616178,618350,618352,618355,618362,619361,621480,622734,622736,622741,623312,623313,630085,630087,630147,630150,636086,636079,636070,636071,636081,636068,636083,643955,644474,645012,651516,651517,671629,573040,573038,582131,607807,622727,630693,630078,605066,573039,582132,607808,630696,582138,617631,619560,633839,640938,617948,605081,660888,605072,634670,605091,605090,605087,638627,623317,638628,641990,642299,646266,646502,649799,659558,668116,623316,605086,642311,642301,646114,646112,646110,646113,648074,648073,650037,650038,649607,651004,655263,655264,655288,655289,658004,658005,661720,661721,649608,582145,651003,651520,651521,657475,657476,668118,668117,670295,673226,669311,673233,789134,790486,673230,671153,673228,670296,790493,789132,790492,671152,673227,790491,670908,790489,605085,670905,672841,669310,783378,790490,670467,672842,670353,673232,673509,789135,790487,789133,582121,593430,616173,618358,622733,593429,630080,630144,638845,638851,622729,640665,636072,636089,636073,604974,582135,593431,630081,630145,629070,629071,633374,616182,622730,645340,651451,605080,630084,605078,597734,623311,624688,636075,633841,641444,651432,651452,605089,629348,605083,605084,629401,631551,636078,633842,638629,642300,646111,646109,642298,646265,646503,582144,655265,655998,658003,661722,648075,650036,655290,785119,671151,789565,670294,673231,791696,673229,789564,791695,669309,649796,582141,572921,605075,611146,618360,605076,611147,618361,630089,622738,622739,630090,630141,630142,636090,636076,633656,636976,638858,636077,636091,636977,638859,657823,651453,651454,643959,643960,643359,643360,641445,641446,639641,634644,582134,597724,636074,597728,643958,618359,636088"
        ).split(",").toSet()

    /** Decodes the 3-byte BCD software reference from a LID 0xFE reply (bytes 22-24, 1-indexed). */
    fun decodeIdentification(data: ByteArray): String? {
        if (data.size < 24) return null
        val sb = StringBuilder()
        for (i in 21..23) {
            val v = data[i].toInt() and 0xFF
            val hi = (v shr 4) and 0xF
            val lo = v and 0xF
            if (hi > 9 || lo > 9) return null // not valid packed BCD - don't guess
            sb.append(hi).append(lo)
        }
        return sb.toString()
    }

    /** Decodes every field of one [LiveRecord] from its "61 <LID>" reply data. */
    fun decodeLiveRecord(record: LiveRecord, data: ByteArray): List<Triple<String, Double, String>> =
        record.fields.mapNotNull { f ->
            val idx = f.byte - 1
            if (idx < 0 || idx >= data.size) return@mapNotNull null
            val byteVal = data[idx].toInt() and 0xFF
            val width = f.hiBit - f.loBit + 1
            val mask = (1 shl width) - 1
            val raw = (byteVal shr f.loBit) and mask
            Triple(f.name, raw * f.factor + f.offset, f.unit)
        }
}

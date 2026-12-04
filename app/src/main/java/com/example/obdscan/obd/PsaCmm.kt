package com.example.obdscan.obd

/**
 * A small, hand-verified subset of the PSA/Citroën/Peugeot engine ECU's own proprietary
 * diagnostic protocol (KWP2000-PSA, not SAE J1979/UDS) - for the Siemens/Continental "SID803"
 * and "SID803A" ECUs specifically. Every field here (address, local identifier, byte position,
 * scale, unit) comes from the PSA-RE project (github.com/prototux/PSA-RE, Apache-2.0 licensed,
 * open reverse-engineering of PSA's own protocol), read and cross-checked by hand against that
 * project's source files before being copied here - nothing is guessed or invented.
 *
 * This is explicitly NOT confirmed for every PSA diesel. PSA-RE itself doesn't document the
 * exact ECU some newer or regionally-different cars use (ours included) - only these two
 * documented siblings from the same engine-management generation. [PsaCmm.knownPartNumbers] is
 * how [ObdSession.readPsaCmm] tells the two cases apart: if the connected ECU's own reported
 * part number matches one of these, the data is confirmed for that exact ECU; if not, the same
 * request format is still tried (it's a reasonable guess for a closely related ECU), but the
 * result must be shown to the person as unconfirmed, not as a verified reading.
 */
object PsaCmm {
    /** CAN addressing documented for both SID803 and SID803A - reached via the OBD gateway. */
    const val REQUEST_HDR = 0x6A8
    const val RESPONSE_HDR = 0x688

    /** "PSA diagnostic session" - required before local-identifier reads are accepted. */
    const val SESSION = 0xC0

    /** Local identifier for ECU/supplier identification (part number, software reference). */
    const val LID_IDENTIFICATION = 0xFE

    /** Local identifier for a 29-byte live-data record covering engine/vehicle basics. */
    const val LID_LIVE_DATA = 0x87

    /** One decoded field: 1-indexed byte position (as PSA-RE documents it) and a linear scale. */
    data class Field(val name: String, val byteStart: Int, val byteLen: Int, val factor: Double, val offset: Double, val unit: String)

    /** Fields of LID 0x87, verified against PSA-RE's diag/AEE2004.full/CMM/HDI_SID803/lids/87.yml. */
    val liveDataFields: List<Field> = listOf(
        Field("Engine speed", byteStart = 14, byteLen = 1, factor = 32.0, offset = 0.0, unit = "rpm"),
        Field("Fuel flow injected", byteStart = 15, byteLen = 1, factor = 1.028, offset = 0.0, unit = "mg/stroke"),
        Field("Coolant temperature", byteStart = 16, byteLen = 1, factor = 1.0, offset = -50.0, unit = "°C"),
        Field("Vehicle speed", byteStart = 17, byteLen = 1, factor = 1.0, offset = 0.0, unit = "km/h"),
        Field("Battery voltage", byteStart = 18, byteLen = 1, factor = 0.113, offset = 0.0, unit = "V"),
        Field("Time since ignition on", byteStart = 20, byteLen = 2, factor = 1.0, offset = 0.0, unit = "s"),
        Field("Accelerator pedal (track 1)", byteStart = 22, byteLen = 2, factor = 0.09765, offset = 0.0, unit = "%"),
        Field("Accelerator pedal (track 2)", byteStart = 24, byteLen = 2, factor = 0.09765, offset = 0.0, unit = "%"),
    )

    /**
     * Every part number PSA-RE lists as a confirmed SID803 or SID803A variant - copied verbatim
     * from that project's diag/AEE2004.full/CMM/HDI_SID803{,A}/ecu.yml. An ECU whose own reported
     * part number isn't in this set is not one of these two documented ECUs, even if it answers
     * the same requests.
     */
    val knownPartNumbers: Set<String> = (
        "556432,560617,561716,587642,628015,636099,584322,628030,636100,605933,582121,593430,604974,583445,628028,636097,545840,522055,545841,550519,551473,557170,560612,564129,561711,587646,522051,551476,557175,560613,564130,561712,587647,560620,568150,587648,557188,628022,628023,628025,499207,499209,636092,636094,636093,499214,636106,636108,552581,583450,583451,583454,628032,628031,628035,630092,636095,636109,636111,583452,583453,582131,582132,622727,628036,628037,630078,630693,630696,560618,568148,560619,568149,605081,605082,628026,628027,555658,636107,605067,607807,607808,636110,605066,605070,605072,499211,522057,499212,499210,522054,560617,561716,587642,583445,622729,628015,628028,636099,636097,636098,628016,628029,561710,582123,583447,587643,492987,522048,522049,545839,550518,552307,554745,564131,557166,605933,607470,628039,636101," +
            "573036,582126,601860,607810,616174,618354,622728,630143,636080,643954,630079,636067,573037,582128,601864,607809,616176,618351,622740,630149,636082,643956,630091,605068,582129,582143,597736,601861,607811,616175,616177,616178,618350,618352,618355,618362,619361,621480,622734,622736,622741,623312,623313,630085,630087,630147,630150,636086,636079,636070,636071,636081,636068,636083,643955,644474,645012,651516,651517,671629,573040,573038,582131,607807,622727,630693,630078,605066,573039,582132,607808,630696,582138,617631,619560,633839,640938,617948,605081,660888,605072,634670,605091,605090,605087,638627,623317,638628,641990,642299,646266,646502,649799,659558,668116,623316,605086,642311,642301,646114,646112,646110,646113,648074,648073,650037,650038,649607,651004,655263,655264,655288,655289,658004,658005,661720,661721,649608,582145,651003,651520,651521,657475,657476,668118,668117,670295,673226,669311,673233,789134,790486,673230,671153,673228,670296,790493,789132,790492,671152,673227,790491,670908,790489,605085,670905,672841,669310,783378,790490,670467,672842,670353,673232,673509,789135,790487,789133,582121,593430,616173,618358,622733,593429,630080,630144,638845,638851,622729,640665,636072,636089,636073,604974,582135,593431,630081,630145,629070,629071,633374,616182,622730,645340,651451,605080,630084,605078,597734,623311,624688,636075,633841,641444,651432,651452,605089,629348,605083,605084,629401,631551,636078,633842,638629,642300,646111,646109,642298,646265,646503,582144,655265,655998,658003,661722,648075,650036,655290,785119,671151,789565,670294,673231,791696,673229,789564,791695,669309,649796,582141,572921,605075,611146,618360,605076,611147,618361,630089,622738,622739,630090,630141,630142,636090,636076,633656,636976,638858,636077,636091,636977,638859,657823,651453,651454,643959,643960,643359,643360,641445,641446,639641,634644,582134,597724,636074,597728,643958,618359,636088"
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

    /** Decodes every field of [liveDataFields] from a LID 0x87 reply. */
    fun decodeLiveData(data: ByteArray): List<Triple<String, Double, String>> {
        if (data.size < 29) return emptyList()
        return liveDataFields.mapNotNull { f ->
            val start = f.byteStart - 1
            if (start < 0 || start + f.byteLen > data.size) return@mapNotNull null
            var raw = 0L
            for (i in 0 until f.byteLen) raw = (raw shl 8) or (data[start + i].toLong() and 0xFF)
            Triple(f.name, raw * f.factor + f.offset, f.unit)
        }
    }
}

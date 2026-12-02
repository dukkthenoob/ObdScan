package com.example.obdscan.obd

/**
 * A best-effort guess at the manufacturer from a VIN's first three characters (the World
 * Manufacturer Identifier). This is only ever used to pre-fill a search box for vehicle-specific
 * data profiles — never to change what the app reads from the car — so an approximate or missing
 * match is fine; the person can always type a different make themselves.
 */
object Vin {
    // Common WMI prefixes. Far from exhaustive - many manufacturers use several codes across
    // plants and regions - but covers the brands most people are likely to own.
    private val wmi: Map<String, String> = mapOf(
        "1G1" to "Chevrolet", "1G6" to "Cadillac", "1GC" to "Chevrolet", "1GT" to "GMC",
        "1FA" to "Ford", "1FM" to "Ford", "1FT" to "Ford", "1FD" to "Ford",
        "1C3" to "Chrysler", "1C4" to "Jeep", "1C6" to "Ram", "1D4" to "Dodge", "1D7" to "Dodge",
        "1J4" to "Jeep", "1J8" to "Jeep", "2C3" to "Chrysler", "2C4" to "Chrysler",
        "1HG" to "Honda", "2HG" to "Honda", "19X" to "Honda", "JHM" to "Honda", "SHS" to "Honda",
        "1N4" to "Nissan", "3N1" to "Nissan", "JN1" to "Nissan", "JN8" to "Nissan", "VSK" to "Nissan", "SJN" to "Nissan",
        "4T1" to "Toyota", "4T3" to "Toyota", "5TD" to "Toyota", "JTD" to "Toyota", "JT2" to "Toyota", "JTE" to "Toyota", "JTM" to "Toyota", "VNK" to "Toyota",
        "JTH" to "Lexus", "JTJ" to "Lexus", "2T2" to "Lexus",
        "JM1" to "Mazda", "JM3" to "Mazda", "4F2" to "Mazda",
        "JF1" to "Subaru", "JF2" to "Subaru", "4S3" to "Subaru", "4S4" to "Subaru",
        "KL4" to "Buick", "KL8" to "Chevrolet", "KMH" to "Hyundai", "KM8" to "Hyundai",
        "KNA" to "Kia", "KND" to "Kia",
        "5YJ" to "Tesla", "7SA" to "Tesla",
        "WBA" to "BMW", "WBS" to "BMW", "WBX" to "BMW", "4US" to "BMW", "5UX" to "BMW",
        "WDB" to "Mercedes-Benz", "WDC" to "Mercedes-Benz", "WDD" to "Mercedes-Benz", "4JG" to "Mercedes-Benz",
        "WAU" to "Audi", "TRU" to "Audi", "WA1" to "Audi",
        "WVW" to "Volkswagen", "WV1" to "Volkswagen", "WV2" to "Volkswagen", "3VW" to "Volkswagen", "9BW" to "Volkswagen", "1VW" to "Volkswagen",
        "TMB" to "Skoda", "VSS" to "SEAT",
        "YV1" to "Volvo", "YV4" to "Volvo", "7JR" to "Volvo",
        "VF1" to "Renault", "VF3" to "Peugeot", "VF7" to "Citroen", "VR1" to "Peugeot", "VR3" to "Citroen",
        "ZFA" to "Fiat", "ZFF" to "Ferrari", "ZAR" to "Alfa Romeo", "ZLA" to "Lancia", "ZAM" to "Maserati",
        "SAL" to "Land Rover", "SAJ" to "Jaguar", "SCC" to "Lotus", "SCF" to "Aston Martin",
        "SB1" to "Toyota", "VF9" to "Bugatti",
        "LSG" to "Volkswagen", "LFV" to "Chevrolet", "LVS" to "Ford", "LJD" to "Dongfeng",
        "LGX" to "BYD", "LGB" to "Dongfeng", "LVV" to "MG",
        "NM0" to "Ford", "NMT" to "Toyota",
    )

    /** Returns a guessed make name from the VIN, or null if nothing matches or the VIN is too short. */
    fun guessMake(vin: String?): String? {
        val v = vin?.trim()?.uppercase() ?: return null
        if (v.length < 3) return null
        return wmi[v.take(3)]
    }
}

package com.example.obdscan.obd

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class Cause(val label: String, val likelihood: String?)

data class CodeInfo(
    val code: String,
    val title: String,
    val description: String,
    val causes: List<Cause>,
    val symptoms: List<String>,
    val difficulty: String?,
    val diyPossible: Boolean?,
    val costMin: Double?,
    val costMax: Double?,
    val mil: Boolean?,
    val emissions: Boolean?,
    val limpMode: Boolean?,
    val related: List<String>,
    /** True when this came from [PsaDtcNames], not the generic SAE-standard database. */
    val manufacturerSpecific: Boolean = false,
) {
    fun hasDetails() = causes.isNotEmpty() || symptoms.isNotEmpty() || difficulty != null || related.isNotEmpty()
}

/**
 * Looks codes up in the bundled OBDex database (app/src/main/assets/generic.min.json, CC0).
 * The file is streamed, so only the requested codes are kept in memory. Results are cached.
 */
object CodeDb {
    private const val FILE = "generic.min.json"
    private const val URL_JSON = "https://foerbsnavi.github.io/OBDex/generic.min.json"
    private val cache = mutableMapOf<String, CodeInfo?>()

    /** False when the database file is not in the app's assets. */
    var available = true
        private set

    suspend fun lookup(ctx: Context, codes: Collection<String>): Map<String, CodeInfo> = withContext(Dispatchers.IO) {
        val wanted = codes.filter { it !in cache }.toSet()
        if (wanted.isNotEmpty()) {
            try {
                openDb(ctx).use { stream ->
                    val r = JsonReader(BufferedReader(InputStreamReader(stream, Charsets.UTF_8), 64 * 1024))
                    r.beginArray()
                    var found = 0
                    while (r.hasNext() && found < wanted.size) {
                        val info = readEntry(r, wanted)
                        if (info != null) { cache[info.code] = info; found++ }
                    }
                }
                for (c in wanted) if (c !in cache) cache[c] = null
                available = true
            } catch (e: FileNotFoundException) {
                available = false
            } catch (e: Exception) {
                // Malformed file or similar: show no definitions rather than crash.
            }
            // For anything the generic (SAE-standard) database doesn't have, see if it's a known
            // PSA/Citroën/Peugeot manufacturer-specific code instead (see PsaDtcNames for why this
            // is kept separate rather than merged into the cache as if it were a generic result).
            for (c in wanted) {
                if (cache[c] == null) {
                    PsaDtcNames.names[c]?.let { name ->
                        cache[c] = CodeInfo(
                            code = c, title = name,
                            description = "PSA/Citroën/Peugeot manufacturer-specific code - not an SAE-standard " +
                                "definition. Documented by the PSA-RE project for the HDI SID803/SID803A engine " +
                                "ECU family; may not match this car's exact ECU revision.",
                            causes = emptyList(), symptoms = emptyList(), difficulty = null, diyPossible = null,
                            costMin = null, costMax = null, mil = null, emissions = null, limpMode = null,
                            related = emptyList(), manufacturerSpecific = true,
                        )
                    }
                }
            }
        }
        codes.mapNotNull { c -> cache[c]?.let { c to it } }.toMap()
    }


    /** The downloaded copy wins; otherwise a copy bundled in the app's assets. Throws FileNotFoundException if neither exists. */
    private fun openDb(ctx: Context): InputStream {
        val f = File(ctx.filesDir, FILE)
        return if (f.exists()) f.inputStream() else ctx.assets.open(FILE)
    }

    /** One-time download of the open OBDex database into the app's private storage. */
    suspend fun download(ctx: Context) = withContext(Dispatchers.IO) {
        val tmp = File(ctx.filesDir, "$FILE.tmp")
        val conn = URL(URL_JSON).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        try {
            check(conn.responseCode == 200) { "server answered ${conn.responseCode}" }
            conn.inputStream.use { input -> tmp.outputStream().use { out -> input.copyTo(out) } }
        } finally { conn.disconnect() }
        check(tmp.length() > 100_000) { "the downloaded file looks too small" }
        val target = File(ctx.filesDir, FILE)
        target.delete()
        check(tmp.renameTo(target)) { "could not save the file" }
        cache.clear()
        available = true
    }

    private fun readEntry(r: JsonReader, wanted: Set<String>): CodeInfo? {
        var code = ""; var title = ""; var desc = ""
        val causes = mutableListOf<Cause>()
        val symptoms = mutableListOf<String>()
        val related = mutableListOf<String>()
        var difficulty: String? = null; var diy: Boolean? = null
        var cmin: Double? = null; var cmax: Double? = null
        var mil: Boolean? = null; var emis: Boolean? = null; var limp: Boolean? = null

        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "code" -> code = r.nextString()
                "title" -> title = readEn(r)
                "description" -> desc = readEn(r)
                "common_causes" -> if (r.peek() == JsonToken.BEGIN_ARRAY) {
                    r.beginArray()
                    while (r.hasNext()) {
                        var label = ""; var likelihood: String? = null
                        r.beginObject()
                        while (r.hasNext()) {
                            when (r.nextName()) {
                                "label" -> label = readEn(r)
                                "likelihood" -> likelihood = r.stringOrNull()
                                else -> r.skipValue()
                            }
                        }
                        r.endObject()
                        if (label.isNotBlank()) causes += Cause(label, likelihood)
                    }
                    r.endArray()
                } else r.skipValue()
                "symptoms" -> if (r.peek() == JsonToken.BEGIN_ARRAY) {
                    r.beginArray()
                    while (r.hasNext()) readEn(r).let { if (it.isNotBlank()) symptoms += it }
                    r.endArray()
                } else r.skipValue()
                "repair" -> if (r.peek() == JsonToken.BEGIN_OBJECT) {
                    r.beginObject()
                    while (r.hasNext()) {
                        when (r.nextName()) {
                            "difficulty" -> difficulty = r.stringOrNull()
                            "diy_possible" -> diy = r.boolOrNull()
                            "estimated_cost_eur" -> if (r.peek() == JsonToken.BEGIN_ARRAY) {
                                val v = mutableListOf<Double>()
                                r.beginArray(); while (r.hasNext()) v += r.nextDouble(); r.endArray()
                                cmin = v.getOrNull(0); cmax = v.getOrNull(1)
                            } else r.skipValue()
                            else -> r.skipValue()
                        }
                    }
                    r.endObject()
                } else r.skipValue()
                "flags" -> if (r.peek() == JsonToken.BEGIN_OBJECT) {
                    r.beginObject()
                    while (r.hasNext()) {
                        when (r.nextName()) {
                            "mil" -> mil = r.boolOrNull()
                            "emissions_relevant" -> emis = r.boolOrNull()
                            "limp_mode_possible" -> limp = r.boolOrNull()
                            else -> r.skipValue()
                        }
                    }
                    r.endObject()
                } else r.skipValue()
                "related_codes" -> if (r.peek() == JsonToken.BEGIN_ARRAY) {
                    r.beginArray(); while (r.hasNext()) related += r.nextString(); r.endArray()
                } else r.skipValue()
                else -> r.skipValue() // sources, references, affected_components, ...
            }
        }
        r.endObject()
        return if (code in wanted) CodeInfo(code, title, desc, causes, symptoms, difficulty, diy, cmin, cmax, mil, emis, limp, related) else null
    }

    /** Reads a {"en": ..., "de": ...} object (or a plain string) and returns the English text. */
    private fun readEn(r: JsonReader): String {
        when (r.peek()) {
            JsonToken.NULL -> { r.nextNull(); return "" }
            JsonToken.STRING -> return r.nextString()
            else -> {}
        }
        var en = ""
        r.beginObject()
        while (r.hasNext()) { if (r.nextName() == "en") en = r.stringOrNull().orEmpty() else r.skipValue() }
        r.endObject()
        return en
    }

    private fun JsonReader.stringOrNull(): String? = if (peek() == JsonToken.NULL) { nextNull(); null } else nextString()
    private fun JsonReader.boolOrNull(): Boolean? = if (peek() == JsonToken.NULL) { nextNull(); null } else nextBoolean()
}

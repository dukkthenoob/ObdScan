package com.example.obdscan.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One saved reading of the car. kind = "scan", or "clear" for the snapshot taken right before codes were cleared. */
data class SavedScan(
    val id: Long,
    val time: Long,
    val vehicle: String,
    val demo: Boolean,
    val kind: String,
    val milOn: Boolean?,
    val stored: List<String>,
    val pending: List<String>,
    val permanent: List<String>,
    val freezeDtc: String?,
    val freezeRows: List<Pair<String, String>>,
    val voltage: Double?,
    val odometerKm: Double? = null,
)

data class WatchItem(
    val id: Long,
    val code: String,
    val vehicle: String,
    val note: String,
    val status: String,
    val added: Long,
    val updated: Long,
)

object Store {
    private const val SCANS = "scans.json"
    private const val WATCH = "watchlist.json"

    private fun write(ctx: Context, name: String, text: String) {
        val tmp = File(ctx.filesDir, "$name.tmp")
        tmp.writeText(text)
        tmp.renameTo(File(ctx.filesDir, name))
    }

    private fun read(ctx: Context, name: String): JSONArray? {
        val f = File(ctx.filesDir, name)
        return if (f.exists()) JSONArray(f.readText()) else null
    }

    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }

    fun loadScans(ctx: Context): List<SavedScan> = try {
        val arr = read(ctx, SCANS)
        if (arr == null) emptyList() else (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            SavedScan(
                id = o.getLong("id"), time = o.getLong("time"),
                vehicle = o.optString("vehicle", "unknown"), demo = o.optBoolean("demo", false),
                kind = o.optString("kind", "scan"),
                milOn = if (o.has("mil")) o.getBoolean("mil") else null,
                stored = strings(o.optJSONArray("stored")), pending = strings(o.optJSONArray("pending")),
                permanent = strings(o.optJSONArray("permanent")),
                freezeDtc = if (o.has("freezeDtc")) o.getString("freezeDtc") else null,
                freezeRows = o.optJSONArray("freeze")?.let { a ->
                    (0 until a.length()).map { j -> val r = a.getJSONArray(j); r.getString(0) to r.getString(1) }
                } ?: emptyList(),
                voltage = if (o.has("voltage")) o.getDouble("voltage") else null,
                odometerKm = if (o.has("odometer")) o.getDouble("odometer") else null,
            )
        }
    } catch (e: Exception) { emptyList() }

    fun saveScans(ctx: Context, list: List<SavedScan>) {
        val arr = JSONArray()
        for (s in list) {
            arr.put(JSONObject().apply {
                put("id", s.id); put("time", s.time); put("vehicle", s.vehicle); put("demo", s.demo); put("kind", s.kind)
                s.milOn?.let { put("mil", it) }
                put("stored", JSONArray(s.stored)); put("pending", JSONArray(s.pending)); put("permanent", JSONArray(s.permanent))
                s.freezeDtc?.let { put("freezeDtc", it) }
                put("freeze", JSONArray().apply { s.freezeRows.forEach { (n, v) -> put(JSONArray().put(n).put(v)) } })
                s.voltage?.let { put("voltage", it) }
                s.odometerKm?.let { put("odometer", it) }
            })
        }
        write(ctx, SCANS, arr.toString())
    }

    fun loadWatch(ctx: Context): List<WatchItem> = try {
        val arr = read(ctx, WATCH)
        if (arr == null) emptyList() else (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            WatchItem(
                id = o.getLong("id"), code = o.getString("code"), vehicle = o.optString("vehicle", "unknown"),
                note = o.optString("note", ""), status = o.optString("status", "Watching"),
                added = o.optLong("added", 0L), updated = o.optLong("updated", 0L),
            )
        }
    } catch (e: Exception) { emptyList() }

    fun saveWatch(ctx: Context, list: List<WatchItem>) {
        val arr = JSONArray()
        for (w in list) {
            arr.put(JSONObject().apply {
                put("id", w.id); put("code", w.code); put("vehicle", w.vehicle); put("note", w.note)
                put("status", w.status); put("added", w.added); put("updated", w.updated)
            })
        }
        write(ctx, WATCH, arr.toString())
    }
}

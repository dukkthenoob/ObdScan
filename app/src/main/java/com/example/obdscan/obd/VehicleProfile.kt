package com.example.obdscan.obd

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Finds and downloads an open, read-only "signalset" for a specific vehicle from the OBDb project
 * (github.com/OBDb) - manufacturer-specific Mode 22 identifiers contributed by that community,
 * licensed CC BY-SA 4.0. Only ever used to decide which identifiers to *read*; nothing here can
 * write anything to the car.
 */
object VehicleProfile {
    private const val PREF_FILE = "ext_selected.txt"
    private var repoCache: List<String>? = null

    /** The repo name (e.g. "Toyota-Corolla") the person has selected, if any. */
    fun selected(ctx: Context): String? {
        val f = File(ctx.filesDir, PREF_FILE)
        return if (f.exists()) f.readText().trim().ifBlank { null } else null
    }

    fun clearSelection(ctx: Context) {
        val repo = selected(ctx)
        File(ctx.filesDir, PREF_FILE).delete()
        if (repo != null) File(ctx.filesDir, cacheFileName(repo)).delete()
    }

    private fun cacheFileName(repo: String) = "ext_${repo.replace('/', '_')}.json"

    /** All repo names under the OBDb GitHub org (cached in memory for the session). */
    private suspend fun allRepos(): List<String> = withContext(Dispatchers.IO) {
        repoCache?.let { return@withContext it }
        val names = mutableListOf<String>()
        var page = 1
        while (page <= 6) { // generous upper bound; OBDb has a few hundred repos
            val url = URL("https://api.github.com/orgs/OBDb/repos?per_page=100&page=$page")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000; conn.readTimeout = 15_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            try {
                if (conn.responseCode != 200) break
                val body = conn.inputStream.bufferedReader().readText()
                val arr = JSONArray(body)
                if (arr.length() == 0) break
                for (i in 0 until arr.length()) names += arr.getJSONObject(i).getString("name")
                if (arr.length() < 100) break
            } finally { conn.disconnect() }
            page++
        }
        repoCache = names
        names
    }

    /** Repos whose name contains the given text (case-insensitive), e.g. "Toyota" -> "Toyota-RAV4", "Toyota-Corolla"... */
    suspend fun search(make: String): List<String> {
        val q = make.trim()
        if (q.isBlank()) return emptyList()
        return allRepos().filter { it.contains(q, ignoreCase = true) }.sorted()
    }

    /** Downloads and caches a repo's default signalset, then remembers it as the selected profile. */
    suspend fun select(ctx: Context, repo: String): List<ExtCommand> = withContext(Dispatchers.IO) {
        val json = fetchSignalset(repo)
        val commands = ExtendedProfile.parse(json)
        check(commands.isNotEmpty()) { "that vehicle's data has no manufacturer-specific (Mode 22) signals we can read" }
        val tmp = File(ctx.filesDir, "${cacheFileName(repo)}.tmp")
        tmp.writeText(json)
        val target = File(ctx.filesDir, cacheFileName(repo))
        target.delete(); tmp.renameTo(target)
        File(ctx.filesDir, PREF_FILE).writeText(repo)
        commands
    }

    /** Loads the already-downloaded signalset for the currently selected repo, if any. */
    fun loadCached(ctx: Context): List<ExtCommand> {
        val repo = selected(ctx) ?: return emptyList()
        val f = File(ctx.filesDir, cacheFileName(repo))
        if (!f.exists()) return emptyList()
        return runCatching { ExtendedProfile.parse(f.readText()) }.getOrDefault(emptyList())
    }

    private fun fetchSignalset(repo: String): String {
        var lastError: Exception? = null
        // OBDb reorganized its signalsets under a versioned "v3/" folder at some point; "default.json"
        // directly under signalsets/ no longer exists in any current repo. Try the current layout first,
        // but keep the old path as a fallback in case an older or differently-structured repo still uses it.
        for (branch in listOf("main", "master")) {
            for (path in listOf("signalsets/v3/default.json", "signalsets/default.json")) {
                try {
                    val conn = URL("https://raw.githubusercontent.com/OBDb/$repo/$branch/$path")
                        .openConnection() as HttpURLConnection
                    conn.connectTimeout = 10_000; conn.readTimeout = 20_000
                    try {
                        if (conn.responseCode == 200) return conn.inputStream.bufferedReader().readText()
                    } finally { conn.disconnect() }
                } catch (e: Exception) { lastError = e }
            }
        }
        throw lastError ?: IllegalStateException("could not find a signalset for $repo")
    }
}

package com.example.obdscan.obd

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks GitHub's public releases API for a newer ObdScan build than the one currently installed.
 * No account or token needed - this is the same information the repo's public Releases page shows.
 */
object UpdateCheck {
    private const val API_URL = "https://api.github.com/repos/dukkthenoob/ObdScan/releases/latest"

    data class Update(val tag: String, val htmlUrl: String, val apkUrl: String?)

    /** Null means "couldn't check" (offline, rate-limited, etc.), not "no update". */
    suspend fun latest(): Update? = withContext(Dispatchers.IO) {
        try {
            val conn = URL(API_URL).openConnection() as HttpURLConnection
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            if (conn.responseCode != 200) return@withContext null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name").ifBlank { return@withContext null }
            val htmlUrl = json.optString("html_url")
            var apkUrl: String? = null
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name").endsWith(".apk")) {
                        apkUrl = a.optString("browser_download_url")
                        break
                    }
                }
            }
            Update(tag, htmlUrl, apkUrl)
        } catch (e: Exception) {
            null
        }
    }

    /** True if `remoteTag` (e.g. "v0.1.1") names a newer version than `localVersionName` (e.g. "0.1.1"). */
    fun isNewer(remoteTag: String, localVersionName: String): Boolean {
        fun parts(s: String) = s.removePrefix("v").split(".").mapNotNull { it.toIntOrNull() }
        val remote = parts(remoteTag)
        val local = parts(localVersionName)
        for (i in 0 until maxOf(remote.size, local.size)) {
            val r = remote.getOrElse(i) { 0 }
            val l = local.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }
}

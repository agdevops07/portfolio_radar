package com.portfolioradar.app

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Reads and commits one file through the GitHub Contents API. */
class GitHubHoldings(
    private val owner: String,
    private val repo: String,
    private val path: String,
    private val token: String,
    private val branch: String = "main"
) {
    data class RemoteFile(val text: String, val sha: String)

    class Conflict : Exception("The file changed on GitHub. Reload, then edit again.")

    private val url = "https://api.github.com/repos/$owner/$repo/contents/$path"

    suspend fun load(): RemoteFile = withContext(Dispatchers.IO) {
        val json = request("GET", "$url?ref=$branch", null)
        val bytes = Base64.decode(json.getString("content"), Base64.DEFAULT)
        RemoteFile(String(bytes, Charsets.UTF_8), json.getString("sha"))
    }

    /** sha must come from the load() the edit started from. Returns the new sha. */
    suspend fun save(text: String, sha: String, message: String): String =
        withContext(Dispatchers.IO) {
            val body = JSONObject()
                .put("message", message)
                .put("content", Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                .put("sha", sha)
                .put("branch", branch)
            request("PUT", url, body).getJSONObject("content").getString("sha")
        }

    private fun request(method: String, address: String, body: JSONObject?): JSONObject {
        val c = URL(address).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = 15_000
            c.useCaches = false
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", "application/vnd.github+json")
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            if (code == 409) throw Conflict()
            check(code in 200..299) { "GitHub returned HTTP $code" }
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally {
            c.disconnect()
        }
    }
}
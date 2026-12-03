package iecxiv.yewdroid

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** The rows under the search bar: earlier searches mixed with what YouTube suggests for the text typed so far. */
object SearchSuggestions {
    class Entry(val text: String, val fromHistory: Boolean)

    private const val MAX_HISTORY = 5
    private const val MAX_TOTAL = 10

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("yewdroid_search", Context.MODE_PRIVATE)

    /** Whether what is typed may be sent to YouTube to get suggestions (on by default). */
    fun enabled(ctx: Context): Boolean = prefs(ctx).getBoolean("suggestions", true)

    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("suggestions", on).apply()
    }

    /** Earlier searches first (most recent first, at most [MAX_HISTORY]), then YouTube's, without repeats. */
    fun merge(history: List<String>, remote: List<String>): List<Entry> {
        val seen = HashSet<String>()
        val result = ArrayList<Entry>()
        for (text in history.take(MAX_HISTORY)) {
            if (seen.add(text.trim().lowercase())) result.add(Entry(text, true))
        }
        for (text in remote) {
            if (result.size >= MAX_TOTAL) break
            if (text.isNotBlank() && seen.add(text.trim().lowercase())) result.add(Entry(text, false))
        }
        return result
    }

    /** YouTube's suggestions for [query]; empty when switched off in Settings or when the request fails. */
    suspend fun fetch(query: String): List<String> = withContext(Dispatchers.IO) {
        val app = DownloadHub.appContext
        if (app != null && !enabled(app)) return@withContext emptyList<String>()
        try {
            val url = "https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&hl=" +
                Locale.getDefault().language + "&q=" + URLEncoder.encode(query, "UTF-8")
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; rv:140.0) Gecko/20100101 Firefox/140.0")
                if (connection.responseCode != 200) return@withContext emptyList<String>()
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val list = JSONArray(body).optJSONArray(1) ?: return@withContext emptyList<String>()
                (0 until list.length()).map { list.optString(it) }.filter { it.isNotBlank() }
            } finally {
                connection.disconnect()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList<String>()
        }
    }
}

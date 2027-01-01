package com.hawez.iptv

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// The films and series of the user's own M3U (file or link, Xtream too), shown in DIDAR VOD beside the server's.
object OwnVod {
    @Volatile var items: List<VodItem> = emptyList()
    @Volatile private var from = ""
    private val main = Handler(Looper.getMainLooper())
    private val film = listOf(".mp4", ".mkv", ".avi", ".mov")
    private val episode = Regex("""^(.*?)[\s._-]*[Ss](\d{1,2})\s*[._-]?\s*[Ee](\d{1,4})""")

    fun load(c: Context, again: Boolean, done: () -> Unit) {
        val url = c.getSharedPreferences("kurdtv", Context.MODE_PRIVATE).getString("url", "") ?: ""
        if (url != "file:own" && url != "mac:portal" && !url.startsWith("http")) { items = emptyList(); from = ""; return }
        val p = c.getSharedPreferences("kurdtv", Context.MODE_PRIVATE)
        val key = if (url == "mac:portal") url + p.getString("portal", "") + p.getString("mac", "") else url
        if (key == from && !again && url != "file:own") { done(); return }
        val app = c.applicationContext
        Thread {
            try {
                val l = if (url == "mac:portal") Sources.vod(app) else if (url == "file:own") File(app.filesDir, "own.m3u").bufferedReader().use { parse(it.lineSequence()) }
                else {
                    val h = URL(url).openConnection() as HttpURLConnection
                    h.connectTimeout = 15_000
                    h.readTimeout = 60_000
                    try { h.inputStream.bufferedReader().use { parse(it.lineSequence()) } } finally { h.disconnect() }
                }
                items = l
                from = key
                main.post { done() }
            } catch (_: Exception) {}
        }.start()
    }

    private fun parse(lines: Sequence<String>): List<VodItem> {
        val films = ArrayList<VodItem>()
        val series = LinkedHashMap<String, Pair<String, ArrayList<Pair<Int, VodEp>>>>()
        var info = ""
        for (raw in lines) {
            val s = raw.trim()
            if (s.startsWith("#EXTINF")) { info = s; continue }
            if (s.isEmpty() || s.startsWith("#") || info.isEmpty()) continue
            val path = s.substringBefore('?').lowercase()
            val isSeries = "/series/" in path
            if (isSeries || "/movie/" in path || film.any { path.endsWith(it) }) {
                val name = info.substringAfterLast("\",", info.substringAfter(',')).trim()
                val logo = info.substringAfter("tvg-logo=\"", "").substringBefore('"')
                val m = episode.find(name)
                if (m != null) {
                    val title = m.groupValues[1].trim().ifEmpty { name }
                    val season = m.groupValues[2].toInt()
                    val n = m.groupValues[3].toInt()
                    series.getOrPut(title) { logo to ArrayList() }.second.add(season * 10000 + n to VodEp("ئەڵقەی $n", s, season))
                } else films.add(VodItem("own:" + s.hashCode(), false, name, logo, "", "ownfilm", 0, false, s, emptyList()))
            }
            info = ""
        }
        return films + series.map { (title, v) ->
            VodItem("own:s:" + title.hashCode(), true, title, v.first, "", "ownseries", 0, false, "", v.second.sortedBy { it.first }.map { it.second })
        }
    }
}

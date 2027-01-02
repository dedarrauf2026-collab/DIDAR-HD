package com.hawez.iptv

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// The films and series shown in DIDAR VOD beside the server's: those of the user's own M3U (file or link, Xtream
// too), those found in the channel list (they are taken out of the channels), and the app's own (assets/films.m3u).
object OwnVod {
    @Volatile private var own: List<VodItem> = emptyList()
    @Volatile private var listed: List<VodItem> = emptyList()
    @Volatile private var builtIn: List<VodItem> = emptyList()
    // One film or series once, wherever it came from.
    val items: List<VodItem> get() = (builtIn + own + listed).distinctBy { if (it.series) "s:" + it.title else it.src }
    @Volatile private var from = ""
    private val main = Handler(Looper.getMainLooper())
    private val film = listOf(".mp4", ".mkv", ".avi", ".mov")
    private val episode = Regex("""^(.*?)[\s._-]*[Ss](\d{1,2})\s*[._-]?\s*[Ee](\d{1,4})""")

    fun isFilm(url: String): Boolean {
        val path = url.substringBefore('?').lowercase()
        return "/movie/" in path || "/series/" in path || film.any { path.endsWith(it) }
    }

    // The channel list as it came: its films and series go to VOD, the channels are given back.
    fun take(ch: List<Channel>): List<Channel> {
        // One link on its own is what the user asked to watch: it stays a channel.
        if (ch.size < 2) { listed = emptyList(); return ch }
        val (films, live) = ch.partition { isFilm(it.url) }
        listed = build(films.map { Found(it.name, it.logo, it.url, groupCat(it.group, "ownfilm")) })
        return live
    }

    // Each section of the user's list is its own category in VOD, under its own name.
    private fun groupCat(group: String, other: String) = if (group.isBlank()) other else "g:$group"

    fun forKids(cat: String) = cat == "kids" || (cat.startsWith("g:") && catOf(cat.drop(2)) == "kids")

    private fun catOf(group: String) = when {
        "منداڵ" in group || group.contains("animation", true) || "ئەنیمەیشن" in group -> "kids"
        "دۆبلاژ" in group -> "dub"
        "ژێرنووس" in group -> "kurdi"
        "کورد" in group -> "kurdi"
        else -> "ownfilm"
    }

    fun load(c: Context, again: Boolean, done: () -> Unit) {
        if (builtIn.isEmpty()) try {
            builtIn = c.assets.open("films.m3u").bufferedReader().use { parse(it.lineSequence(), "kurdi", named = false) }
        } catch (_: Exception) {}
        // VOD opened before the channel list was read: the films of the kept list are taken from it.
        if (listed.isEmpty()) {
            val kept = File(c.filesDir, "playlist.m3u")
            val no = Packs.off(c)
            Thread {
                try {
                    val l = kept.bufferedReader().use { parse(it.lineSequence(), off = no) }
                    if (listed.isEmpty() && l.isNotEmpty()) { listed = l; main.post { done() } }
                } catch (_: Exception) {}
            }.start()
        }
        val url = c.getSharedPreferences("kurdtv", Context.MODE_PRIVATE).getString("url", "") ?: ""
        if (url != "file:own" && url != "mac:portal" && !url.startsWith("http")) { own = emptyList(); from = ""; return }
        val p = c.getSharedPreferences("kurdtv", Context.MODE_PRIVATE)
        val off = Packs.off(c)
        // Another choice of categories: the films are read again.
        val key = (if (url == "mac:portal") url + p.getString("portal", "") + p.getString("mac", "") else url) + off.hashCode()
        if (key == from && !again && url != "file:own") { done(); return }
        val app = c.applicationContext
        Thread {
            try {
                val l = if (url == "mac:portal") Sources.vod(app) else if (url == "file:own") File(app.filesDir, "own.m3u").bufferedReader().use { parse(it.lineSequence(), off = off) }
                else {
                    val h = URL(url).openConnection() as HttpURLConnection
                    h.connectTimeout = 15_000
                    h.readTimeout = 60_000
                    try { h.inputStream.bufferedReader().use { parse(it.lineSequence(), off = off) } } finally { h.disconnect() }
                }
                own = l
                from = key
                main.post { done() }
            } catch (_: Exception) {}
        }.start()
    }

    private class Found(val name: String, val logo: String, val url: String, val cat: String)

    private fun parse(lines: Sequence<String>, cat: String = "ownfilm", off: Set<String> = emptySet(), named: Boolean = true): List<VodItem> {
        val found = ArrayList<Found>()
        var info = ""
        for (raw in lines) {
            val s = raw.trim()
            if (s.startsWith("#EXTINF")) { info = s; continue }
            if (s.isEmpty() || s.startsWith("#") || info.isEmpty()) continue
            if (isFilm(s) && info.substringAfter("group-title=\"", "").substringBefore('"') !in off) {
                val name = info.substringAfterLast("\",", info.substringAfter(',')).trim()
                val logo = info.substringAfter("tvg-logo=\"", "").substringBefore('"')
                val group = info.substringAfter("group-title=\"", "").substringBefore('"')
                val g = catOf(group)
                found.add(Found(name, logo, s, if (named) groupCat(group, cat) else if (g == "kids" || g == "dub" || g == "kurdi") g else cat))
            }
            info = ""
        }
        return build(found)
    }

    private fun build(found: List<Found>): List<VodItem> {
        val films = ArrayList<VodItem>()
        val series = LinkedHashMap<String, Pair<Found, ArrayList<Pair<Int, VodEp>>>>()
        for (f in found) {
            val m = episode.find(f.name)
            if (m != null) {
                val title = m.groupValues[1].trim().ifEmpty { f.name }
                val season = m.groupValues[2].toInt()
                val n = m.groupValues[3].toInt()
                series.getOrPut(title) { f to ArrayList() }.second.add(season * 10000 + n to VodEp("ئەڵقەی $n", f.url, season))
            } else films.add(VodItem("own:" + f.url.hashCode(), false, f.name, f.logo, "", f.cat, 0, false, f.url, emptyList()))
        }
        return films + series.map { (title, v) ->
            VodItem("own:s:" + title.hashCode(), true, title, v.first.logo, "", if (v.first.cat.startsWith("g:")) v.first.cat else "ownseries", 0, false, "", v.second.sortedBy { it.first }.map { it.second })
        }
    }
}

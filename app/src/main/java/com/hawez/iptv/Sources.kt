package com.hawez.iptv

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.UUID

// The user's own sources of channels: an M3U file, Xtream Codes, a MAC portal, or one sent from a phone by QR.
object Sources {
    const val PICK = 7001
    private const val PORT = 8765
    private var server: ServerSocket? = null
    private var token = ""
    private var reload: () -> Unit = {}

    // The MAC portal in use.
    private var api = ""
    private var mac = ""
    private var bearer = ""
    @Volatile
    private var cmds = listOf<String>()

    private fun prefs(c: Context) = c.getSharedPreferences("kurdtv", Context.MODE_PRIVATE)

    // A link or an account is taken in whatever way it was written. The kind asked for (ts, m3u8, mpegts,
    // m3u or m3u_plus) is kept as written; ts is asked for only when no kind is named.
    private fun tidy(text: String): String {
        val parts = text.trim().split(Regex("\\s+"))
        if (parts.size == 3)
            return "${parts[0].trimEnd('/')}/get.php?username=${Uri.encode(parts[1])}&password=${Uri.encode(parts[2])}&type=m3u_plus&output=ts"
        var u = parts.joinToString("").replace("/player_api.php?", "/get.php?", true)
        // rtsp:// and rtmp:// links are not web addresses: the http:// put before them is taken off.
        u = u.replace(Regex("^http://(?=(https?|rtsp|rtmps?)://)", RegexOption.IGNORE_CASE), "")
        if (!u.contains("/get.php?", true)) return u
        u = u.replace(Regex("([?&])action=[^&]*&?", RegexOption.IGNORE_CASE), "$1").trimEnd('&', '?')
        if (!Regex("[?&]type=", RegexOption.IGNORE_CASE).containsMatchIn(u)) u += "&type=m3u_plus"
        if (!Regex("[?&]output=", RegexOption.IGNORE_CASE).containsMatchIn(u)) u += "&output=ts"
        return u
    }

    private fun use(a: Activity, link: String) {
        val url = tidy(link)
        // The code and its end stay: the account card is not emptied by a source of one's own.
        prefs(a).edit().putString("url", url).apply()
        remember(a, url)
        a.runOnUiThread { reload() }
    }

    // Playlist: every source added is kept, with the day it was added and, for Xtream, the day it ends.
    private fun saved(c: Context): List<JSONObject> = try {
        val arr = org.json.JSONArray(prefs(c).getString("playlists", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it) }
    } catch (_: Exception) { emptyList() }

    private fun keep(c: Context, list: List<JSONObject>) =
        prefs(c).edit().putString("playlists", org.json.JSONArray(list).toString()).apply()

    private fun day(ms: Long, pattern: String = "yyyy-MM-dd") =
        java.text.SimpleDateFormat(pattern, java.util.Locale.US).format(java.util.Date(ms))

    private fun remember(c: Context, url: String) {
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val o = JSONObject().put("url", url).put("added", day(now))
        var name = Uri.parse(url).host ?: url
        if (url == "file:own") {
            val copy = "own_$now.m3u"
            File(c.filesDir, "own.m3u").copyTo(File(c.filesDir, copy), true)
            o.put("file", copy)
            name = "فایلی M3U"
        }
        if (url == "mac:portal") {
            o.put("portal", p.getString("portal", "")).put("mac", p.getString("mac", ""))
            name = "MAC " + p.getString("mac", "")
        }
        o.put("name", name)
        fun same(x: JSONObject) = url != "file:own" && x.optString("url") == url && x.optString("mac") == o.optString("mac")
        keep(c, saved(c).filterNot { same(it) } + o)
        expiry(c, url, o.optString("mac"))
    }

    // For Xtream: asks the server when the account ends.
    private fun expiry(c: Context, url: String, mac: String) {
        if (!url.contains("/get.php?", true)) return
        Thread {
            try {
                val link = URL(url.replace("/get.php?", "/player_api.php?", true)).openConnection() as HttpURLConnection
                link.connectTimeout = 15000
                link.readTimeout = 20000
                val end = JSONObject(link.inputStream.bufferedReader().use { it.readText() })
                    .getJSONObject("user_info").optString("exp_date").toLongOrNull()
                if (end != null) keep(c, saved(c).map {
                    if (it.optString("url") == url && it.optString("mac") == mac) it.put("expires", day(end * 1000)) else it
                })
            } catch (_: Exception) {}
        }.start()
    }

    // The playlists as the phone page sees them.
    private fun id(o: JSONObject) =
        listOf("url", "file", "portal", "mac", "added").joinToString("|") { o.optString(it) }.hashCode().toString()

    private fun listJson(c: Context) = org.json.JSONArray(saved(c).reversed().map {
        JSONObject(it.toString()).put("id", id(it))
    }).toString()

    private fun inUse(a: Activity, o: JSONObject): Boolean {
        val p = prefs(a)
        val url = o.optString("url")
        if (p.getString("url", "") != url) return false
        if (url == "mac:portal") return p.getString("portal", "") == o.optString("portal") && p.getString("mac", "") == o.optString("mac")
        if (url == "file:own") return try {
            File(a.filesDir, "own.m3u").readText() == File(a.filesDir, o.optString("file")).readText()
        } catch (_: Exception) { false }
        return true
    }

    private fun remove(a: Activity, key: String): Boolean {
        val list = saved(a)
        val o = list.firstOrNull { id(it) == key } ?: return false
        val current = inUse(a, o)
        keep(a, list.filterNot { id(it) == key })
        o.optString("file").takeIf { it.isNotEmpty() }?.let { File(a.filesDir, it).delete() }
        // The one being watched was deleted: go back to the code's list, or the built-in channels.
        if (current) {
            val back = if (prefs(a).getString("code", "").isNullOrEmpty()) "file:kurdi" else ""
            prefs(a).edit().putString("url", back).apply()
            a.runOnUiThread { reload() }
        }
        return true
    }

    // [first] is the link, or the portal address for MAC; [second] is the MAC address.
    private fun edit(a: Activity, key: String, name: String, first: String, second: String): Boolean {
        val list = saved(a)
        val o = list.firstOrNull { id(it) == key } ?: return false
        val current = inUse(a, o)
        val url = o.optString("url")
        val n = JSONObject(o.toString())
        if (name.isNotEmpty()) n.put("name", name)
        if (url == "mac:portal") {
            if (first.isEmpty() || second.isEmpty()) return false
            n.put("portal", http(first)).put("mac", second.uppercase())
        } else if (url != "file:own") {
            if (first.isEmpty()) return false
            n.put("url", tidy(http(first)))
        }
        val moved = id(n) != id(o)
        if (moved) n.remove("expires")
        keep(a, list.map { if (id(it) == key) n else it })
        if (moved) {
            expiry(a, n.optString("url"), n.optString("mac"))
            if (current) {
                val e = prefs(a).edit().putString("url", n.optString("url"))
                if (url == "mac:portal") e.putString("portal", n.optString("portal")).putString("mac", n.optString("mac"))
                e.apply()
                a.runOnUiThread { reload() }
            }
        }
        return true
    }

    private fun open(a: Activity, o: JSONObject) {
        val url = o.optString("url")
        if (url == "file:own") File(a.filesDir, o.optString("file")).copyTo(File(a.filesDir, "own.m3u"), true)
        val e = prefs(a).edit().putString("url", url)
        if (url == "mac:portal") e.putString("portal", o.optString("portal")).putString("mac", o.optString("mac"))
        e.apply()
        reload()
    }

    fun playlists(a: Activity, done: () -> Unit) {
        reload = done
        val box = column(a)
        val d = glass(a, "Playlist", box)
        // The list of the code, to go back to.
        if (!prefs(a).getString("code", "").isNullOrEmpty()) box.addView(row(a, "لیستی DIDAR (کۆد)") {
            d.dismiss()
            prefs(a).edit().putString("url", "").apply()
            reload()
        }, under(a, 10))
        // The channels built into the app: a list of its own, never mixed with an added source.
        box.addView(row(a, "کەناڵە هەمیشەییەکان") {
            d.dismiss()
            prefs(a).edit().putString("url", "file:kurdi").apply()
            reload()
        }, under(a, 10))
        for (o in saved(a).reversed()) {
            val end = o.optString("expires")
            val left = daysLeft(end, System.currentTimeMillis())
            val until = if (left == null) "بەسەرچوون: نەزانراو"
                else "بەسەرچوون: $end · " + if (left < 0) "بەسەرچووە" else "$left ڕۆژ ماوە"
            val r = row(a, "${o.optString("name")}\nزیادکراوە: ${o.optString("added")}\n$until") {
                d.dismiss()
                open(a, o)
            }
            // A long press takes it off the list.
            r.setOnLongClickListener {
                keep(a, saved(a).filterNot { it.toString() == o.toString() })
                d.dismiss()
                playlists(a, done)
                true
            }
            box.addView(r, under(a, 10))
        }
        box.addView(label(a, "بۆ سڕینەوە، دوگمەی OK ڕابگرە", 13f, "#CCFFFFFF"), under(a, 10))
        box.addView(row(a, a.getString(R.string.cancel), "#99FFFFFF") { d.dismiss() }, under(a, 12))
        d.show()
        fit(a, d)
    }

    private fun say(a: Activity, s: String) = a.runOnUiThread { Toast.makeText(a, s, Toast.LENGTH_LONG).show() }

    private fun isList(t: String) = t.contains("#EXTINF")

    private fun save(a: Activity, text: String): Boolean {
        if (!isList(text)) { say(a, "ئەمە فایلی M3U نییە"); return false }
        File(a.filesDir, "own.m3u").writeText(text)
        use(a, "file:own")
        return true
    }

    fun pick(a: Activity, done: () -> Unit) {
        reload = done
        val i = Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
        try { a.startActivityForResult(i, PICK) } catch (_: Exception) { say(a, "ئەم ئامێرە فایل هەڵبژێری نییە، QR بەکاربهێنە") }
    }

    fun picked(a: Activity, uri: Uri) {
        Thread {
            try {
                save(a, a.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })
            } catch (_: Exception) { say(a, "فایلەکە نەخوێنرایەوە") }
        }.start()
    }

    private fun form(a: Activity, title: String, hints: List<String>, ok: (List<String>) -> Unit) {
        val box = column(a)
        val fields = hints.map { h ->
            val e = EditText(a)
            e.hint = h
            e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            // OK on the remote brings the keyboard up.
            e.setOnClickListener {
                (a.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .showSoftInput(e, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
            e.setSingleLine()
            e.textDirection = View.TEXT_DIRECTION_LTR
            e.setTextColor(android.graphics.Color.WHITE)
            e.setHintTextColor(android.graphics.Color.parseColor("#88FFFFFF"))
            e.setBackgroundResource(R.drawable.glass_row)
            e.setPadding(dp(a, 16), dp(a, 12), dp(a, 16), dp(a, 12))
            box.addView(e, under(a, 10))
            e
        }
        val d = glass(a, title, box)
        box.addView(row(a, "سڕینەوەی نووسراو", "#FFFFFF") {
            (fields.firstOrNull { it.hasFocus() } ?: fields.lastOrNull { it.text.isNotEmpty() })?.setText("")
        }, under(a, 10))
        box.addView(row(a, a.getString(R.string.act_button), "#FFD400") {
            val v = fields.map { it.text.toString().trim() }
            if (v.all { it.isNotEmpty() }) {
                d.dismiss()
                ok(v)
            }
        }, under(a, 16))
        box.addView(row(a, a.getString(R.string.cancel), "#99FFFFFF") { d.dismiss() }, under(a, 10))
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        d.show()
        fit(a, d)
        fields[0].requestFocus()
    }

    private fun http(s: String) = (if (s.startsWith("http", true)) s else "http://$s").trimEnd('/')

    // All the ways to add a source, in one list. [chosen] runs when one of them is picked.
    fun menu(a: Activity, chosen: () -> Unit, done: () -> Unit) {
        val names = listOf("لینکی M3U", "Xtream Codes", "MAC Portal", "فایلی M3U", "ناردن بە QR")
        val box = column(a)
        val d = glass(a, "زیادکردنی سەرچاوە", box)
        val rows = names.mapIndexed { i, name ->
            row(a, name) {
                d.dismiss()
                chosen()
                when (i) {
                    0 -> link(a, done)
                    1 -> xtream(a, done)
                    2 -> portal(a, done)
                    3 -> pick(a, done)
                    else -> qr(a, done)
                }
            }
        }
        rows.forEach { box.addView(it, under(a, 10)) }
        box.addView(row(a, a.getString(R.string.cancel), "#99FFFFFF") { d.dismiss() }, under(a, 16))
        d.show()
        fit(a, d)
        rows[0].requestFocus()
    }

    // The look of the app's own windows: its dark blue, with rows of glass on it.
    private fun dp(a: Activity, v: Int) = (v * a.resources.displayMetrics.density).toInt()

    private fun column(a: Activity): LinearLayout {
        val c = LinearLayout(a)
        c.orientation = LinearLayout.VERTICAL
        return c
    }

    private fun under(a: Activity, top: Int): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        p.topMargin = dp(a, top)
        return p
    }

    private fun label(a: Activity, s: String, sp: Float, color: String): android.widget.TextView {
        val t = android.widget.TextView(a)
        t.text = s
        t.textSize = sp
        t.setTextColor(android.graphics.Color.parseColor(color))
        t.gravity = android.view.Gravity.CENTER
        Fonts.fit(t)
        return t
    }

    private fun row(a: Activity, s: String, color: String = "#FFFFFF", tap: () -> Unit): android.widget.TextView {
        val t = label(a, s, 17f, color)
        t.setBackgroundResource(R.drawable.glass_row)
        t.minHeight = dp(a, 52)
        t.setPadding(dp(a, 16), dp(a, 10), dp(a, 16), dp(a, 10))
        t.isFocusable = true
        t.isClickable = true
        t.setOnClickListener { tap() }
        return t
    }

    private fun glass(a: Activity, title: String, body: LinearLayout): android.app.Dialog {
        val d = android.app.Dialog(a)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val panel = column(a)
        panel.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val back = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            intArrayOf(android.graphics.Color.parseColor("#F207163A"), android.graphics.Color.parseColor("#F20B2F7A"), android.graphics.Color.parseColor("#F20E5A8F"))
        )
        back.cornerRadius = dp(a, 28).toFloat()
        back.setStroke(dp(a, 1), android.graphics.Color.parseColor("#55FFFFFF"))
        panel.background = back
        panel.setPadding(dp(a, 22), dp(a, 18), dp(a, 22), dp(a, 18))
        panel.addView(label(a, title, 20f, "#FFFFFF"), under(a, 0))
        panel.addView(body, under(a, 6))
        val scroll = android.widget.ScrollView(a)
        scroll.addView(panel)
        d.setContentView(scroll)
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        return d
    }

    private fun fit(a: Activity, d: android.app.Dialog) {
        val width = minOf(a.resources.displayMetrics.widthPixels - dp(a, 32), dp(a, 420))
        d.window?.setLayout(width, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun link(a: Activity, done: () -> Unit) {
        reload = done
        form(a, "لینکی M3U", listOf("http://server/list.m3u")) { v -> use(a, http(v[0])) }
    }

    fun xtream(a: Activity, done: () -> Unit) {
        reload = done
        form(a, "Xtream Codes", listOf("http://server:port", "Username", "Password")) { v ->
            use(a, "${http(v[0])}/get.php?username=${Uri.encode(v[1])}&password=${Uri.encode(v[2])}&type=m3u_plus&output=ts")
        }
    }

    fun portal(a: Activity, done: () -> Unit) {
        reload = done
        form(a, "MAC Portal", listOf("http://server:port/c/", "00:1A:79:XX:XX:XX")) { v ->
            prefs(a).edit().putString("portal", http(v[0])).putString("mac", v[1].uppercase()).apply()
            use(a, "mac:portal")
        }
    }

    private fun ask(query: String): JSONObject {
        val c = URL("$api?$query&JsHttpRequest=1-xml").openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3")
        c.setRequestProperty("X-User-Agent", "Model: MAG250; Link: WiFi")
        c.setRequestProperty("Cookie", "mac=${Uri.encode(mac)}; stb_lang=en; timezone=Asia%2FBaghdad")
        if (bearer.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $bearer")
        try { return JSONObject(c.inputStream.bufferedReader().use { it.readText() }) } finally { c.disconnect() }
    }

    private class Film(val cmd: String, val episode: Int)
    private val films = java.util.concurrent.ConcurrentHashMap<String, Film>()

    private fun login(c: Context) {
        val p = prefs(c)
        val base = (p.getString("portal", "") ?: "").trimEnd('/').removeSuffix("/c")
        api = if (base.endsWith("stalker_portal")) "$base/server/load.php" else "$base/portal.php"
        mac = p.getString("mac", "") ?: ""
        bearer = ""
        bearer = ask("type=stb&action=handshake").getJSONObject("js").getString("token")
        ask("type=stb&action=get_profile")
    }

    // Every row of a paged list of the portal, up to "pages" pages.
    private fun rows(query: String, pages: Int): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        for (page in 1..pages) {
            val js = ask("$query&p=$page").optJSONObject("js") ?: break
            val d = js.optJSONArray("data") ?: break
            for (i in 0 until d.length()) d.optJSONObject(i)?.let { out.add(it) }
            if (d.length() == 0 || out.size >= js.optInt("total_items")) break
        }
        return out
    }

    // The films and series of the MAC portal, for DIDAR VOD. Their real links are asked for when they are played.
    fun vod(c: Context): List<VodItem> {
        login(c)
        start()
        val out = ArrayList<VodItem>()
        fun add(o: JSONObject, series: Boolean, src: String, eps: List<VodEp>) = out.add(VodItem(
            "own:mac:${if (series) "s" else "f"}${o.optString("id")}", series, o.optString("name"),
            o.optString("screenshot_uri").takeIf { it.startsWith("http") } ?: "", o.optString("description"),
            if (series) "ownseries" else "ownfilm", o.optString("year").take(4).toIntOrNull() ?: 0, false, src, eps))
        fun link(key: String, cmd: String, episode: Int): String {
            films[key] = Film(cmd, episode)
            return "http://127.0.0.1:$PORT/v/$key"
        }
        for (o in rows("type=vod&action=get_ordered_list&category=*&sortby=added", 100)) {
            val cmd = o.optString("cmd")
            if (cmd.isNotEmpty() && o.optString("is_series") != "1") add(o, false, link("f${o.optString("id")}", cmd, 0), emptyList())
        }
        try {
            for (o in rows("type=series&action=get_ordered_list&category=*&sortby=added", 10)) {
                val id = o.optString("id")
                val eps = ArrayList<VodEp>()
                rows("type=series&action=get_ordered_list&movie_id=${Uri.encode(id)}", 3).reversed().forEachIndexed { s, season ->
                    val numbers = season.optJSONArray("series") ?: return@forEachIndexed
                    for (i in 0 until numbers.length()) {
                        val n = numbers.optInt(i)
                        eps.add(VodEp("ئەڵقەی $n", link("s${s}e${n}_${id.filter { it.isLetterOrDigit() }}", season.optString("cmd"), n), s + 1))
                    }
                }
                if (eps.isNotEmpty()) add(o, true, "", eps)
            }
        } catch (_: Exception) {}   // a portal with no series of its own
        return out
    }

    // The channel list of the MAC portal, as an M3U. Each address points back here, where the real link is asked for.
    fun mac(c: Context): String {
        val p = prefs(c)
        val base = (p.getString("portal", "") ?: "").trimEnd('/').removeSuffix("/c")
        api = if (base.endsWith("stalker_portal")) "$base/server/load.php" else "$base/portal.php"
        mac = p.getString("mac", "") ?: ""
        bearer = ""
        bearer = ask("type=stb&action=handshake").getJSONObject("js").getString("token")
        ask("type=stb&action=get_profile")
        val groups = HashMap<String, String>()
        val g = ask("type=itv&action=get_genres").getJSONArray("js")
        for (i in 0 until g.length()) g.getJSONObject(i).let { groups[it.optString("id")] = it.optString("title") }
        val list = ask("type=itv&action=get_all_channels").getJSONObject("js").getJSONArray("data")
        start()
        val out = StringBuilder("#EXTM3U\n")
        val found = ArrayList<String>()
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i)
            val name = o.optString("name").replace("\n", " ")
            val group = (groups[o.optString("tv_genre_id")] ?: "").replace("\"", "'")
            val logo = o.optString("logo").takeIf { it.startsWith("http") } ?: ""
            out.append("#EXTINF:-1 tvg-logo=\"$logo\" group-title=\"$group\",$name\n")
            out.append("http://127.0.0.1:$PORT/p/${found.size}\n")
            found.add(o.optString("cmd"))
        }
        cmds = found
        return out.toString()
    }

    @Synchronized
    private fun start() {
        if (server != null) return
        val s = ServerSocket(PORT)
        server = s
        Thread {
            while (!s.isClosed) {
                val k = try { s.accept() } catch (_: Exception) { break }
                Thread { try { k.use { serve(it) } } catch (_: Exception) {} }.start()
            }
        }.start()
    }

    private var owner: Activity? = null

    private fun line(i: InputStream): String {
        val b = StringBuilder()
        while (b.length < 8000) {
            val x = i.read()
            if (x < 0 || x == '\n'.code) break
            if (x != '\r'.code) b.append(x.toChar())
        }
        return b.toString()
    }

    private fun serve(k: Socket) {
        k.soTimeout = 30000
        val i = k.getInputStream().buffered()
        val first = line(i).split(" ")
        var length = 0
        while (true) {
            val h = line(i)
            if (h.isEmpty()) break
            if (h.startsWith("content-length:", true)) length = h.substringAfter(':').trim().toIntOrNull() ?: 0
        }
        val path = first.getOrElse(1) { "" }
        fun send(status: String, type: String, body: String, extra: String = "") {
            val b = body.toByteArray()
            k.getOutputStream().write(("HTTP/1.1 $status\r\nContent-Type: $type; charset=utf-8\r\nContent-Length: ${b.size}\r\n${extra}Connection: close\r\n\r\n").toByteArray() + b)
        }
        if (path.startsWith("/p/") && k.inetAddress.isLoopbackAddress) {
            val cmd = cmds.getOrNull(path.substring(3).toIntOrNull() ?: -1) ?: return send("404 Not Found", "text/plain", "")
            val got = ask("type=itv&action=create_link&cmd=${Uri.encode(cmd)}").getJSONObject("js").getString("cmd")
            return send("302 Found", "text/plain", "", "Location: ${got.substringAfterLast(' ')}\r\n")
        }
        if (path.startsWith("/v/") && k.inetAddress.isLoopbackAddress) {
            val film = films[path.substring(3)] ?: return send("404 Not Found", "text/plain", "")
            val got = ask("type=vod&action=create_link&cmd=${Uri.encode(film.cmd)}&series=${if (film.episode > 0) film.episode.toString() else ""}").getJSONObject("js").getString("cmd")
            return send("302 Found", "text/plain", "", "Location: ${got.substringAfterLast(' ')}\r\n")
        }
        val a = owner
        if (a == null || token.isEmpty() || !path.endsWith("t=$token")) return send("403 Forbidden", "text/plain", "403")
        if (first[0] != "POST") return send("200 OK", "text/html", PAGE)
        if (length <= 0 || length > 15_000_000) return send("400 Bad Request", "text/plain", "فایلەکە زۆر گەورەیە یان بەتاڵە")
        val body = ByteArray(length)
        var n = 0
        while (n < length) {
            val r = i.read(body, n, length - n)
            if (r < 0) return
            n += r
        }
        val text = String(body, Charsets.UTF_8).trim()
        val mp = text.split("\n").map { it.trim() }
        if (mp[0] == "LIST") return send("200 OK", "application/json", listJson(a))
        if (mp[0] == "DEL" || mp[0] == "EDIT") {
            val done = if (mp[0] == "DEL") remove(a, mp.getOrElse(1) { "" })
                else edit(a, mp.getOrElse(1) { "" }, mp.getOrElse(2) { "" }, mp.getOrElse(3) { "" }, mp.getOrElse(4) { "" })
            return send("200 OK", "text/plain", if (done) "کرا" else "نەکرا")
        }
        val ok = if (mp.size == 3 && mp[0] == "MAC") {
            prefs(a).edit().putString("portal", mp[1]).putString("mac", mp[2].uppercase()).apply()
            use(a, "mac:portal"); true
        } else if (text.startsWith("http", true)) { use(a, text); true } else save(a, text)
        send("200 OK", "text/plain", if (ok) "نێردرا، سەیری تیڤی بکە" else "M3U یان لینک نییە")
    }

    private const val PAGE = """<!doctype html><html dir=rtl><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1">
<style>body{margin:0;min-height:100vh;background:#07163a linear-gradient(135deg,#07163a,#0b2f7a,#0e5a8f);color:#fff;font-family:sans-serif;padding:20px}
main{max-width:420px;margin:auto;text-align:center}button,input{box-sizing:border-box;width:100%;margin-top:12px;padding:16px;border-radius:18px;border:1px solid #fff5;background:#ffffff1f;color:#fff;font-size:18px}
input{direction:ltr;-webkit-user-select:text;user-select:text}.go{background:#FFD400;color:#07163a;font-weight:bold}form{display:none}</style>
<main><h2>DIDAR HD</h2><p>زیادکردنی سەرچاوە</p>
<button onclick="show(0)">لینکی M3U</button><form><input autocapitalize=off autocorrect=off spellcheck=false placeholder="http://server/list.m3u" required><button class=go>ناردن</button><button type=reset>سڕینەوە</button></form>
<button onclick="show(1)">Xtream Codes</button><form><input autocapitalize=off autocorrect=off spellcheck=false placeholder="http://server:port" required><input autocapitalize=off autocorrect=off spellcheck=false placeholder=Username required><input autocapitalize=off autocorrect=off spellcheck=false placeholder=Password required><button class=go>ناردن</button><button type=reset>سڕینەوە</button></form>
<button onclick="show(2)">MAC Portal</button><form><input autocapitalize=off autocorrect=off spellcheck=false placeholder="http://server:port/c/" required><input autocapitalize=off autocorrect=off spellcheck=false placeholder="00:1A:79:XX:XX:XX" required><button class=go>ناردن</button><button type=reset>سڕینەوە</button></form>
<button onclick="show(3)">فایلی M3U</button><form><input type=file required><button class=go>ناردن</button><button type=reset>سڕینەوە</button></form>
<p id=s></p><h3>پلەیلیستەکانم</h3><div id=pl></div></main>
<script>var F=document.forms;
function show(n){for(var i=0;i<F.length;i++)F[i].style.display=i==n?'block':'none'}
function web(u){u=u.trim();return (/^http/i.test(u)?u:'http://'+u).replace(/[/]+${'$'}/,'')}
[].forEach.call(F,function(f,n){f.onsubmit=async function(e){e.preventDefault();var v=f.querySelectorAll('input'),x;
if(n==0)x=web(v[0].value);
if(n==1)x=web(v[0].value)+'/get.php?username='+encodeURIComponent(v[1].value.trim())+'&password='+encodeURIComponent(v[2].value.trim())+'&type=m3u_plus&output=ts';
if(n==2)x='MAC\n'+web(v[0].value)+'\n'+v[1].value.trim();
if(n==3)x=await v[0].files[0].text();
s.textContent='...';try{var r=await fetch(location.href,{method:'POST',body:x});s.textContent=await r.text();setTimeout(load,500)}catch(err){s.textContent='نەگەیشتە تیڤی، دووبارە هەوڵ بدە'}}})
async function send(b){var r=await fetch(location.href,{method:'POST',body:b});if(!r.ok)throw 0;return r.text()}
function el(t,txt,p){var e=document.createElement(t);if(txt)e.textContent=txt;p.appendChild(e);return e}
async function load(){var box=document.getElementById('pl');try{var list=JSON.parse(await send('LIST'))}catch(e){box.textContent='نەگەیشتە تیڤی';return}
box.textContent='';if(!list.length)el('p','هیچ پلەیلیستێک زیاد نەکراوە',box);
list.forEach(function(o){var c=el('div','',box);c.style.cssText='margin-top:16px;border-top:1px solid #fff5;padding-top:8px';
el('b',o.name,c);el('p',o.added+(o.expires?' · '+o.expires:''),c);
var ed=el('button','دەستکاری',c),del=el('button','سڕینەوە',c),f=el('div','',c);
function field(v,h){var i=el('input','',f);i.value=v||'';i.placeholder=h;i.autocapitalize='off';i.spellcheck=false;return i}
ed.onclick=function(){if(f.firstChild){f.textContent='';return}
var name=field(o.name,'ناو'),a,m;
if(o.url=='mac:portal'){a=field(o.portal,'Portal');m=field(o.mac,'MAC')}else if(o.url!='file:own')a=field(o.url,'Link');
var ok=el('button','پاشەکەوتکردن',f);ok.className='go';
ok.onclick=async function(){try{s.textContent=await send(['EDIT',o.id,name.value,a?a.value:'',m?m.value:''].join('\n'));load()}catch(e){s.textContent='نەگەیشتە تیڤی'}}};
del.onclick=async function(){if(!confirm('دڵنیایت لە سڕینەوەی '+o.name+'؟'))return;try{s.textContent=await send('DEL\n'+o.id);load()}catch(e){s.textContent='نەگەیشتە تیڤی'}}})}
load()</script>"""

    fun qr(a: Activity, done: () -> Unit) {
        reload = done
        owner = a
        val ip = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
        if (ip == null) { say(a, "تیڤییەکە بە Wi-Fi ـەوە ببەستە"); return }
        try { start() } catch (_: Exception) { say(a, "نەکرا، ئەپەکە دابخە و بیکەرەوە"); return }
        token = UUID.randomUUID().toString().take(8)
        val url = "http://$ip:$PORT/?t=$token"
        val m = Qr.make(url) ?: return
        val v = ImageView(a)
        v.setImageDrawable(QrDrawable(m))
        val box = column(a)
        box.gravity = android.view.Gravity.CENTER_HORIZONTAL
        val d = glass(a, "بە مۆبایل بیخوێنەوە", box)
        box.addView(label(a, "مۆبایل و تیڤی لەسەر هەمان Wi-Fi بن", 14f, "#CCFFFFFF"), under(a, 4))
        val side = LinearLayout.LayoutParams(dp(a, 240), dp(a, 240))
        side.topMargin = dp(a, 12)
        box.addView(v, side)
        val cancel = row(a, a.getString(R.string.cancel), "#99FFFFFF") { d.dismiss() }
        box.addView(cancel, under(a, 14))
        d.setOnDismissListener { token = "" }
        d.show()
        fit(a, d)
        cancel.requestFocus()
    }
}

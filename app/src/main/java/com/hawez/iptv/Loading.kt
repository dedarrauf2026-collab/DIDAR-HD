package com.hawez.iptv

// How the channel list comes to the main screen (MainActivity.kt): a new app gets its own code, the code (or a direct
// address) brings the list, and a refused code asks for another.

// A new app gets its own code first (Join.kt).
internal fun MainActivity.join() = Join(this) { c, why ->
    if (c == null) askCode(why) else {
        getSharedPreferences("kurdtv", 0).edit().putString("code", c).putString("url", "").apply()
        load()
    }
}.show()

internal fun MainActivity.askCode(error: String = "") {
    if (isFinishing || isDestroyed) return
    if (fullscreen) setFullscreen(false)
    val p = getSharedPreferences("kurdtv", 0)
    ActivationScreen(this, p.getString("code", "") ?: "", error, shown.isNotEmpty()) { v ->
        val ed = p.edit()
        if (v.startsWith("http", ignoreCase = true)) ed.putString("url", v)
        else ed.putString("code", v).putString("url", "")
        ed.apply()
        load()
    }.show()
}

private fun oneChannel(link: String) = "#EXTM3U\n#EXTINF:-1,LIVE\n$link\n"

private fun isStream(link: String): Boolean {
    if (link.startsWith("rtsp://", true) || link.startsWith("rtmp", true)) return true
    val path = link.substringBefore('?').lowercase()
    if (listOf(".ts", ".mpegts", ".mp4", ".mkv", ".mpd").any { path.endsWith(it) }) return true
    // A provider's live link without an ending: /user/password/number.
    return !link.contains('?') && Regex("^https?://[^/]+/(live/)?[^/]+/[^/]+/[0-9]+$").matches(path)
}

// "first": as the app opens, over the list kept on the device (Quick.kt): when the server's is the same, nothing is drawn again.
internal fun MainActivity.load(first: Boolean = false) {
    val p = getSharedPreferences("kurdtv", 0)
    val direct = p.getString("url", "") ?: ""
    // A source of one's own comes first; the code is kept beside it for the account card.
    val code = if (direct.isEmpty()) p.getString("code", "") ?: "" else ""
    if (code.isEmpty() && direct.isEmpty()) return
    Thread {
        try {
            val own = code.isEmpty() && (direct.startsWith("file:") || direct.startsWith("mac:"))
            val text = when {
                direct == "file:kurdi" -> assets.open("kurdi.m3u").bufferedReader().use { it.readText() }
                own && direct.startsWith("file:") -> java.io.File(filesDir, "own.m3u").readText()
                own -> Sources.mac(this)
                code.isNotEmpty() -> Access.fetch(Access.resolve(this, code))
                // One stream (ts, mpegts, mp4, mpd, rtsp, rtmp) is not a list: it is shown as one channel.
                isStream(direct) -> oneChannel(direct)
                // An .m3u8 may be a list of channels or a single HLS stream; its own lines tell which.
                else -> Access.fromProvider(direct).let { t ->
                    if (t.contains("#EXT-X-TARGETDURATION") || t.contains("#EXT-X-STREAM-INF")) oneChannel(direct) else t
                }
            }
            if (code.isNotEmpty()) p.edit().putString("expires", Access.expires).apply()
            val parsed = if (first && Quick.same(text)) null else {
                cacheFile.writeText(text)
                M3u.parse(text, getString(R.string.other_group))
            }
            runOnUiThread {
                if (parsed != null) setData(parsed)
                // The window of a scan, when one is open (ChannelSearch.kt).
                ChannelSearch.found(this)
                live.loaded()
            }
        } catch (e: CodeException) {
            runOnUiThread {
                ChannelSearch.failed()
                quiet()
                askCode(e.message ?: getString(R.string.code_invalid))
            }
        } catch (e: Exception) {
            runOnUiThread {
                ChannelSearch.failed()
                say(getString(R.string.load_failed) + (e.message?.takeIf { it.startsWith("list:") }?.let { " ($it)" } ?: ""))
                if (shown.isEmpty() && fullscreen) setFullscreen(false)
            }
        }
    }.start()
}

// A channel found by voice (Voice.kt), played on the whole screen.
fun MainActivity.playFound(c: Channel) {
    endSearch()
    if (placeIn(shown, c) < 0) { gi = 0; applyGroup() }
    playChannel(c)
    setFullscreen(true)
}

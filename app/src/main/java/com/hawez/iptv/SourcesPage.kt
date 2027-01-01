package com.hawez.iptv

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID

// The sources page: the QR on one side, every playlist beside it with its dates, edit and delete.
// The QR works for as long as the page is open. The channels are loaded again when the page is closed.

// The end of what is being watched: of the added source in use, else of the code.
internal fun Sources.activeEnd(a: Activity): String {
    val p = prefs(a)
    val url = p.getString("url", "") ?: ""
    if (url.isNotEmpty() && url != "file:kurdi") {
        val o = saved(a).firstOrNull { inUse(a, it) }
        if (o != null) return o.optString("expires")
    }
    if (!p.getString("code", "").isNullOrEmpty()) return p.getString("expires", "") ?: ""
    return if (url == "file:kurdi") "none" else ""
}

private fun leftText(end: String): Pair<String, String> {
    if (end == "none") return "∞ بێ بەسەرچوون" to "#2EE59D"
    val d = daysLeft(end, System.currentTimeMillis()) ?: return "ماوە: نەزانراو" to "#CFD8EE"
    if (d < 0) return "بەسەرچووە" to "#FF4D6D"
    return "${kurdishDigits(d.toString())} ڕۆژ ماوە" to (if (d <= 7) "#FF4D6D" else if (d <= 30) "#FFD400" else "#2EE59D")
}

fun Sources.page(a: Activity, done: () -> Unit) {
    var changed = false
    val mark: () -> Unit = { changed = true }
    reload = mark
    owner = a

    fun px(v: Int) = dp(a, v)
    fun box(color: String, radius: Int, stroke: String) = GradientDrawable().apply {
        setColor(Color.parseColor(color))
        cornerRadius = px(radius).toFloat()
        setStroke(px(1), Color.parseColor(stroke))
    }
    // White frame round whatever the remote is on.
    fun focusable(v: View, color: String, radius: Int) {
        val s = StateListDrawable()
        val on = box(color, radius, "#FFFFFF").apply { setStroke(px(3), Color.WHITE) }
        s.addState(intArrayOf(android.R.attr.state_focused), on)
        s.addState(intArrayOf(android.R.attr.state_pressed), on)
        s.addState(intArrayOf(), box(color, radius, "#5578AAFF"))
        v.background = s
        v.isFocusable = true
        v.isClickable = true
    }
    fun text(s: String, sp: Float, color: String = "#FFFFFF"): TextView = TextView(a).apply {
        this.text = s
        textSize = sp
        setTextColor(Color.parseColor(color))
        Fonts.fit(this)
    }
    fun button(s: String, color: String, ink: String = "#FFFFFF", tap: (TextView) -> Unit): TextView = text(s, 15f, ink).apply {
        gravity = Gravity.CENTER
        setPadding(px(16), px(8), px(16), px(8))
        focusable(this, color, 12)
        setOnClickListener { tap(this) }
    }
    fun column() = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    fun under(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(top) }

    val d = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
    val screen = a.resources.displayMetrics
    val wide = screen.widthPixels > screen.heightPixels

    // The side of the QR.
    val side = column()
    side.gravity = Gravity.CENTER_HORIZONTAL
    side.setPadding(px(16), px(12), px(16), px(12))
    side.background = box("#1FFFFFFF", 22, "#5578AAFF")
    side.addView(text("بە مۆبایل بیخوێنەوە", 18f, "#FFD400"))
    val ip = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    val started = ip != null && try { start(); true } catch (_: Exception) { false }
    token = UUID.randomUUID().toString().take(8)
    val code = if (started) Qr.make("http://$ip:8765/?t=$token") else null
    if (code != null) {
        val image = ImageView(a)
        image.setImageDrawable(QrDrawable(code))
        val size = minOf(px(230), (minOf(screen.widthPixels, screen.heightPixels) * 0.45f).toInt())
        side.addView(image, LinearLayout.LayoutParams(size, size).apply { topMargin = px(10) })
        side.addView(text("مۆبایل و تیڤی لەسەر هەمان Wi-Fi بن", 12f, "#CFD8EE"), LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(8) })
    } else side.addView(text("QR ئامادە نەبوو: Wi-Fi بپشکنە و پەڕەکە دووبارە بکەرەوە", 14f, "#FF4D6D"), under(12))
    val manual = button("زیادکردن بە ریمۆت / فایل", "#FFD400", "#0A1A44") { menu(a, {}, mark) }
    side.addView(manual, under(12))
    side.addView(button("داخستن", "#22FFFFFF") { d.dismiss() }, under(8))

    // The side of the playlists.
    val list = column()
    val scroll = ScrollView(a)
    scroll.addView(list)

    lateinit var draw: () -> Unit

    fun change(o: JSONObject) {
        val url = o.optString("url")
        val hints = mutableListOf("ناو", "بەسەرچوون: 2027-12-31")
        val init = mutableListOf(o.optString("name"), o.optString("expires"))
        if (url == "mac:portal") {
            hints.add(1, "Portal"); hints.add(2, "MAC")
            init.add(1, o.optString("portal")); init.add(2, o.optString("mac"))
        } else if (url != "file:own") {
            hints.add(1, "Link"); init.add(1, url)
        }
        form(a, "دەستکاری", hints, init, hints.size - 1) { v ->
            val first = if (url == "file:own") "" else v[1]
            val second = if (url == "mac:portal") v[2] else ""
            if (!edit(a, id(o), v[0], first, second, v.last()))
                android.widget.Toast.makeText(a, "نەکرا: بەروار وەک 2027-12-31 بنووسە", android.widget.Toast.LENGTH_LONG).show()
            draw()
        }
    }

    fun card(tag: String, title: String, lines: List<String>, end: String, inUseNow: Boolean, use: () -> Unit, o: JSONObject?) {
        val c = column()
        c.setPadding(px(10), px(10), px(10), px(10))
        c.background = box("#16FFFFFF", 16, if (inUseNow) "#FFD400" else "#3378AAFF")
        val info = column()
        info.setPadding(px(10), px(6), px(10), px(6))
        focusable(info, "#00000000", 12)
        info.tag = tag
        info.setOnClickListener { use(); mark(); draw() }
        info.addView(text((if (inUseNow) "✓ " else "") + title, 16f, if (inUseNow) "#FFD400" else "#FFFFFF"))
        for (l in lines) info.addView(text(l, 12f, "#CFD8EE"))
        val (left, color) = leftText(end)
        info.addView(text(left, 14f, color))
        c.addView(info, under(0))
        if (o != null) {
            val row = LinearLayout(a)
            val edit = button("✎ دەستکاری", "#2A5BFF") { change(o) }
            edit.tag = "e$tag"
            var sure = false
            val del = button("🗑 سڕینەوە", "#B3263E") { b ->
                // Pressed twice, so that one slip of the remote deletes nothing.
                if (!sure) { sure = true; b.text = "دڵنیای؟ دووبارە OK" }
                else { remove(a, id(o)); draw() }
            }
            del.tag = "d$tag"
            row.addView(edit, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(del, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(8) })
            c.addView(row, under(6))
        }
        list.addView(c, under(8))
    }

    var shown = ""
    draw = {
        val p = prefs(a)
        val now = p.getString("url", "") ?: ""
        val all = saved(a).reversed()
        shown = all.toString() + now
        val focused = list.findFocus()?.tag
        list.removeAllViews()
        list.addView(text("پلەیلیستەکان: ${kurdishDigits(all.size.toString())}", 18f, "#FFD400"))
        val own = p.getString("code", "") ?: ""
        if (own.isNotEmpty()) {
            val end = p.getString("expires", "") ?: ""
            card("code", "لیستی DIDAR (کۆد)", listOf("بەسەرچوون: " + end.ifEmpty { "نەزانراو" }), end, now.isEmpty(),
                { p.edit().putString("url", "").apply() }, null)
        }
        card("built", "کەناڵە هەمیشەییەکان", emptyList(), "none", now == "file:kurdi",
            { p.edit().putString("url", "file:kurdi").apply() }, null)
        for (o in all) {
            val end = o.optString("expires")
            card(id(o), o.optString("name"),
                listOf("زیادکراوە: " + o.optString("added"), "بەسەرچوون: " + end.ifEmpty { "نەزانراو" }),
                end, inUse(a, o), { open(a, o) }, o)
        }
        if (focused != null) (list.findViewWithTag<View>(focused) ?: manual).requestFocus()
    }

    val page = LinearLayout(a)
    page.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
    page.layoutDirection = View.LAYOUT_DIRECTION_RTL
    page.setPadding(px(24), px(18), px(24), px(18))
    page.background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
        intArrayOf(Color.parseColor("#07163A"), Color.parseColor("#0B2FA8"), Color.parseColor("#1447E6")))
    if (wide) {
        page.addView(side, LinearLayout.LayoutParams(px(300), -1))
        page.addView(scroll, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = px(18) })
    } else {
        page.addView(side, LinearLayout.LayoutParams(-1, -2))
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = px(12) })
    }

    // What the phone sends shows here by itself.
    val clock = Handler(Looper.getMainLooper())
    val watch = object : Runnable {
        override fun run() {
            if (saved(a).reversed().toString() + (prefs(a).getString("url", "") ?: "") != shown) draw()
            clock.postDelayed(this, 2000)
        }
    }

    d.setContentView(page, ViewGroup.LayoutParams(-1, -1))
    d.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    d.setOnDismissListener {
        clock.removeCallbacks(watch)
        token = ""
        if (changed) done()
    }
    draw()
    // Xtream accounts whose end is not known yet are asked again.
    saved(a).filter { it.optString("expires").isEmpty() }.forEach { expiry(a, it.optString("url"), it.optString("mac")) }
    d.show()
    clock.postDelayed(watch, 2000)
    manual.requestFocus()
}

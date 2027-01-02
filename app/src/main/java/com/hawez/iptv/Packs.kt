package com.hawez.iptv

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// «بەشەکانم»: of a big list, only the categories the user ticks are shown. The list itself is kept whole,
// so the choice can be changed later.
object Packs {
    // The channels of the list before the choice was applied.
    @Volatile var all: List<Channel> = emptyList()
    private var open = false
    private const val BIG = 1000

    private fun prefs(c: Context) = c.getSharedPreferences("kurdtv", Context.MODE_PRIVATE)

    // The categories the user has unticked. A category that was never asked about stays in.
    fun off(c: Context): Set<String> = prefs(c).getStringSet("packs_off", null)?.toSet() ?: emptySet()

    fun keep(c: Context, list: List<Channel>): List<Channel> {
        val off = off(c)
        return if (off.isEmpty()) list else list.filter { it.group !in off }
    }

    private fun stamp(l: List<Channel>) = l.map { it.group }.distinct().sorted().hashCode()

    // A big list that has not been asked about yet.
    fun needed(c: Context, l: List<Channel>) =
        l.size > BIG && l.any { it.group != l[0].group } && prefs(c).getInt("packs_for", 0) != stamp(l)

    // "films": null asks about every category; false only the live ones (Hide Live), true only VOD (Hide VOD).
    fun ask(a: Activity, films: Boolean? = null, done: () -> Unit) {
        val list = all
        if (open || list.isEmpty() || a.isFinishing || a.isDestroyed) return
        val count = list.groupingBy { it.group }.eachCount()
        val groups = (if (films == null) list else list.filter { OwnVod.isFilm(it.url) == films }).map { it.group }.distinct()
        if (groups.isEmpty()) return
        val off = off(a)
        val asked = prefs(a).contains("packs_off")
        // The first time, the Kurdish ones are already ticked.
        val on = BooleanArray(groups.size) { i ->
            val g = groups[i]
            if (asked || films != null) g !in off else g.contains("kurd", true) || g.contains("کورد")
        }
        // 🎬 marks the categories of films and series.
        val movies = list.filter { OwnVod.isFilm(it.url) }.map { it.group }.toSet()
        val names = Array(groups.size) { (if (groups[it] in movies) "🎬 " else "📺 ") + "${groups[it]}  (${count[groups[it]]})" }
        fun save(unticked: Set<String>) {
            prefs(a).edit().putInt("packs_for", stamp(list))// The categories this window did not show stay as they were.
                .putStringSet("packs_off", HashSet(off - groups.toSet() + unticked)).apply()
            done()
        }
        open = true
        val title = when (films) { null -> "📂 کام بەشەکانت دەوێت؟"; false -> "📺 Hide Live · ✓ لاببە بۆ شاردنەوە"; else -> "🎬 Hide VOD · ✓ لاببە بۆ شاردنەوە" }
        val isVod = BooleanArray(groups.size) { groups[it] in movies }
        show(a, title, names, on, isVod) { all ->
            // Nothing ticked at all: everything is shown.
            // Every channel category unticked would leave nothing to watch: all are shown. VOD may be hidden whole.
            save(if (all || (films != true && on.none { it })) emptySet() else groups.filterIndexed { i, _ -> !on[i] }.toSet())
        }
    }

    // A wide window in the colours of the app, as the receiver menu (ReceiverMenu.kt): a navy window, a blue
    // title bar with a yellow line under it, and the row under the remote in yellow.
    private fun show(a: Activity, title: String, names: Array<String>, on: BooleanArray, isVod: BooleanArray, done: (Boolean) -> Unit) {
        val dm = a.resources.displayMetrics
        val dp = dm.density
        fun px(v: Float) = (v * dp).toInt()
        val yellow = Color.parseColor("#FFD400")
        val ink = Color.parseColor("#0A1A44")
        fun text(s: String, sp: Float, col: Int = Color.WHITE) = TextView(a).also {
            it.text = s
            it.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            it.setTextColor(col)
            it.gravity = Gravity.CENTER_VERTICAL
            Fonts.fit(it)
        }
        fun round(col: Int, r: Float, edge: Int) = GradientDrawable().also {
            it.setColor(col); it.cornerRadius = r * dp; it.setStroke(px(1f), edge)
        }
        // Yellow with dark words when the remote is on it.
        fun pick(v: LinearLayout, words: List<TextView>, go: () -> Unit) {
            val s = StateListDrawable()
            s.addState(intArrayOf(android.R.attr.state_focused), round(yellow, 10f, Color.WHITE))
            s.addState(intArrayOf(), round(0x12FFFFFF, 10f, 0x4078AAFF))
            v.background = s
            v.isFocusable = true
            v.isClickable = true
            v.setOnFocusChangeListener { _, has -> for (w in words) w.setTextColor(if (has) ink else Color.WHITE) }
            v.setOnClickListener { go() }
        }

        val d = Dialog(a)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val win = LinearLayout(a)
        win.orientation = LinearLayout.VERTICAL
        win.layoutDirection = View.LAYOUT_DIRECTION_RTL
        win.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xF70E1E48.toInt(), 0xFA060E26.toInt())).also {
            it.cornerRadius = 16 * dp; it.setStroke(px(1f), 0x5978AAFF)
        }
        win.clipToOutline = true
        val bar = text(title, 18f)
        bar.setPadding(px(18f), 0, px(18f), 0)
        bar.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.parseColor("#2A5BD7"), Color.parseColor("#173A9A")))
        win.addView(bar, LinearLayout.LayoutParams(-1, px(46f)))
        win.addView(View(a).also { it.setBackgroundColor(yellow) }, LinearLayout.LayoutParams(-1, px(2f)))

        // Live on the left, VOD on the right, each numbered from 1. On a phone VOD goes under Live.
        val wide = dm.widthPixels / dp >= 600
        val list = LinearLayout(a)
        list.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        list.layoutDirection = View.LAYOUT_DIRECTION_LTR
        list.setPadding(px(14f), px(4f), px(14f), px(8f))
        val heads = LinearLayout(a)
        heads.layoutDirection = View.LAYOUT_DIRECTION_LTR
        heads.setPadding(px(14f), px(6f), px(14f), 0)
        var first: View? = null
        fun head(s: String) = text(s, 17f, yellow).also { it.gravity = Gravity.CENTER }
        for (vod in listOf(false, true)) {
            val ids = names.indices.filter { isVod[it] == vod }
            if (ids.isEmpty()) continue
            val col = LinearLayout(a)
            col.orientation = LinearLayout.VERTICAL
            val label = if (vod) "🎬 Hide Vod" else "📺 Hide Live"
            val gap = if (wide && list.childCount > 0) px(10f) else 0
            if (wide) heads.addView(head(label), LinearLayout.LayoutParams(0, px(30f), 1f).also { it.marginStart = gap })
            else col.addView(head(label), LinearLayout.LayoutParams(-1, px(34f)))
            ids.forEachIndexed { n, i ->
                val row = LinearLayout(a)
                row.gravity = Gravity.CENTER_VERTICAL
                row.setPadding(px(12f), 0, px(12f), 0)
                val num = text("${n + 1}.", 15f)
                val mark = text(if (on[i]) "✅" else "⬜", 16f)
                val name = text(names[i], 15f)
                name.maxLines = 1
                name.ellipsize = TextUtils.TruncateAt.END
                name.textDirection = View.TEXT_DIRECTION_LTR
                row.addView(num, LinearLayout.LayoutParams(px(32f), -2))
                row.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(mark, LinearLayout.LayoutParams(-2, -2).also { it.marginStart = px(10f) })
                pick(row, listOf(num, name)) { on[i] = !on[i]; mark.text = if (on[i]) "✅" else "⬜" }
                if (first == null) first = row
                col.addView(row, LinearLayout.LayoutParams(-1, px(40f)).also { it.topMargin = px(5f) })
            }
            list.addView(col, LinearLayout.LayoutParams(if (wide) 0 else -1, -2, if (wide) 1f else 0f).also { it.marginStart = gap })
        }
        if (wide) win.addView(heads, LinearLayout.LayoutParams(-1, -2))
        val scroll = ScrollView(a)
        scroll.addView(list)
        win.addView(scroll, LinearLayout.LayoutParams(-1, (dm.heightPixels * .58f).toInt()))

        val foot = LinearLayout(a)
        foot.setPadding(px(14f), px(8f), px(14f), px(10f))
        foot.setBackgroundColor(0x59000000)
        for ((label, all) in listOf("💾 پاشەکەوت" to false, "هەموو بەشەکان" to true)) {
            val b = LinearLayout(a)
            b.gravity = Gravity.CENTER
            val t = text(label, 16f)
            b.addView(t)
            pick(b, listOf(t)) { d.dismiss(); done(all) }
            foot.addView(b, LinearLayout.LayoutParams(0, px(42f), 1f).also { if (all) it.marginStart = px(10f) })
        }
        win.addView(foot, LinearLayout.LayoutParams(-1, -2))

        val outer = FrameLayout(a)
        outer.setBackgroundColor(0x8C000008.toInt())
        outer.addView(win, FrameLayout.LayoutParams((dm.widthPixels * .92f).toInt(), -2, Gravity.CENTER))
        d.setContentView(outer)
        d.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        d.setOnDismissListener { open = false }
        d.show()
        d.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        first?.requestFocus()
    }
}

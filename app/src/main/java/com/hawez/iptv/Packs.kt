package com.hawez.iptv

import android.app.Activity
import android.app.AlertDialog
import android.content.Context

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

    fun ask(a: Activity, done: () -> Unit) {
        val list = all
        if (open || list.isEmpty() || a.isFinishing || a.isDestroyed) return
        val count = list.groupingBy { it.group }.eachCount()
        val groups = count.keys.toList()
        val off = off(a)
        val asked = prefs(a).contains("packs_off")
        // The first time, the Kurdish ones are already ticked.
        val on = BooleanArray(groups.size) { i ->
            val g = groups[i]
            if (asked) g !in off else g.contains("kurd", true) || g.contains("کورد")
        }
        // 🎬 marks the categories of films and series.
        val films = list.filter { OwnVod.isFilm(it.url) }.map { it.group }.toSet()
        val names = Array(groups.size) { (if (groups[it] in films) "🎬 " else "📺 ") + "${groups[it]}  (${count[groups[it]]})" }
        fun save(unticked: Set<String>) {
            prefs(a).edit().putInt("packs_for", stamp(list)).putStringSet("packs_off", HashSet(unticked)).apply()
            done()
        }
        open = true
        AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("کام بەشەکانت دەوێت؟")
            .setMultiChoiceItems(names, on) { _, i, v -> on[i] = v }
            .setPositiveButton("پاشەکەوت") { _, _ ->
                // Nothing ticked at all: everything is shown.
                save(if (on.none { it }) emptySet() else groups.filterIndexed { i, _ -> !on[i] }.toSet())
            }
            .setNeutralButton("هەموو بەشەکان") { _, _ -> save(emptySet()) }
            .setOnDismissListener { open = false }
            .show()
    }
}

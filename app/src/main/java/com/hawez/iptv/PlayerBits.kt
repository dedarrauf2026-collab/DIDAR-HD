package com.hawez.iptv

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView

// Small parts of the player's screen (PlayerScreen.kt), kept apart so that each file stays short enough to paste
// whole: the space beside a picture, the DIDAR mark, a channel's own logo, the name of a picture's size, and which
// of a channel's links to play.

// The empty space beside (first) and above (second) a picture fitted, centred, into a box (pixels).
fun pictureGap(boxW: Int, boxH: Int, picW: Float, picH: Float): Pair<Int, Int> {
    if (boxW <= 0 || boxH <= 0 || picW <= 0f || picH <= 0f) return Pair(0, 0)
    val scale = minOf(boxW / picW, boxH / picH)
    return Pair(((boxW - picW * scale) / 2).toInt(), ((boxH - picH * scale) / 2).toInt())
}

// Puts the DIDAR mark (logo_h) small, in the top right corner of the screen, close to its edge. It is always there.
// "own" is a picture named my_logo, when the app has one.
fun showWatermark(image: ImageView, own: Int, dp: Float) {
    image.setImageResource(if (own != 0) own else R.drawable.logo_h)
    (image.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
        it.topMargin = (7 * dp).toInt()
        it.rightMargin = (14 * dp).toInt()
        image.layoutParams = it
    }
    flashMark(image)
}

// The DIDAR mark stays on the screen: it is made sure of each time a channel begins to play.
fun flashMark(mark: View) {
    mark.alpha = 0.85f
    mark.visibility = View.VISIBLE
}

// How far a channel's own logo stays from the top or the bottom of the screen (pixels); "gap" is the space
// beside and above the picture. A logo that would touch the DIDAR mark (top right corner) goes below it.
fun markEdge(pos: String, gap: Pair<Int, Int>, dp: Float): Int {
    val edge = gap.second + (12 * dp).toInt()
    val touches = pos == "tr" && gap.first < 28 * dp && gap.second < 20 * dp
    return if (touches) maxOf(edge, (32 * dp).toInt()) else edge
}

// How the size of a picture is written in the info bar: "1080p" (style "p"), or a name such as FHD.
fun resolutionLabel(width: Int, height: Int, style: String): String {
    if (width <= 0 || height <= 0) return ""
    if (style == "p") return height.toString() + "p"
    return when {
        width >= 3800 || height >= 2000 -> "4K"
        width >= 2500 || height >= 1400 -> "2K"
        width >= 1900 || height >= 1000 -> "FHD"
        width >= 1200 || height >= 700 -> "HD"
        else -> "SD"
    }
}

// Which link of a channel to play: its own link first, then its backups in turn,
// and round to the first again after the last.
class LinkTurn(private val links: List<String>) {
    private var at = 0
    private var failed = 0

    val current: String get() = links[at]

    // The link in use has failed after playing for "playedMs" (0 when it never played).
    // Moves on to the next link, or returns false when every link has failed in a row.
    fun next(playedMs: Long): Boolean {
        // A link that played well for a while starts the count again.
        if (playedMs > 10_000) failed = 0
        failed++
        if (failed >= links.size) {
            failed = 0
            return false
        }
        at = (at + 1) % links.size
        return true
    }
}

// As the app opens, the DIDAR mark waits in the middle of the black screen, and slides to its corner
// when the first channel is opened.
object Intro {
    private var mark: View? = null
    private var waiting = false

    fun centre(v: View) {
        waiting = true
        v.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val p = v.parent as? View
                if (waiting && (p == null || v.width == 0)) return true
                v.viewTreeObserver.removeOnPreDrawListener(this)
                if (!waiting || p == null) return true
                v.translationX = p.width / 2f - (v.left + v.width / 2f)
                v.translationY = p.height / 2f - (v.top + v.height / 2f)
                v.scaleX = 3f
                v.scaleY = 3f
                mark = v
                // No channel after this long: it goes to its corner all the same.
                v.postDelayed({ corner() }, 15_000L)
                return true
            }
        })
    }

    fun corner() {
        waiting = false
        mark?.animate()?.translationX(0f)?.translationY(0f)?.scaleX(1f)?.scaleY(1f)?.setDuration(900)?.start()
        mark = null
    }
}

package com.metrokeyboard.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewPropertyAnimator
import android.view.ViewTreeObserver
import android.view.animation.AccelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.ScrollView
import android.widget.TextView
import java.util.WeakHashMap
import kotlin.math.min

/**
 * The Windows Phone 8.1 page transition: a feathered turnstile. Every row of the page swings on a
 * hinge at the left edge of the screen, one after another from the top, like a revolving door:
 * going forward the old page swings away and the new one swings in from the other side; going back
 * the turn runs the other way.
 */
object Turnstile {
    /** how far a page turns as it leaves forward / arrives forward (Windows Phone: 50° / -80°) */
    private const val AWAY = 55f
    private const val TOWARD = -75f

    /** WP's exponential ease-out for arrivals; a plain acceleration for departures */
    val EASE_OUT: TimeInterpolator = PathInterpolator(0.1f, 0.9f, 0.2f, 1f)
    private val EASE_IN: TimeInterpolator = AccelerateInterpolator(1.6f)

    /** the alpha each view had before it was turned out, given back when it turns in */
    private val rest = WeakHashMap<View, Float>()

    fun forwardOut(views: List<View>, root: View, end: () -> Unit) =
        play(views, root, 0f, AWAY, fadeIn = false, duration = 130, stagger = 10, interp = EASE_IN, end = end)

    fun forwardIn(views: List<View>, root: View, end: () -> Unit = {}) =
        play(views, root, TOWARD, 0f, fadeIn = true, duration = 360, stagger = 20, interp = EASE_OUT, end = end)

    fun backwardOut(views: List<View>, root: View, end: () -> Unit) =
        play(views, root, 0f, TOWARD, fadeIn = false, duration = 130, stagger = 10, interp = EASE_IN, end = end)

    fun backwardIn(views: List<View>, root: View, end: () -> Unit = {}) =
        play(views, root, AWAY, 0f, fadeIn = true, duration = 360, stagger = 20, interp = EASE_OUT, end = end)

    /** puts turned-out views back as they were, without animating */
    fun reset(views: List<View>) {
        for (v in views) {
            v.animate().cancel()
            v.rotationY = 0f
            v.alpha = rest.remove(v) ?: 1f
        }
    }

    /** runs [action] once [v] is laid out, before its first frame is drawn */
    fun beforeFirstDraw(v: View, action: () -> Unit) {
        v.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                v.viewTreeObserver.removeOnPreDrawListener(this)
                action()
                return true
            }
        })
    }

    /** the rows of a scrolling page that are on screen now, top to bottom */
    fun visibleRows(scroll: ScrollView): List<View> {
        val col = scroll.getChildAt(0) as? ViewGroup ?: return emptyList()
        val top = scroll.scrollY
        val bottom = top + scroll.height
        val out = ArrayList<View>()
        for (i in 0 until col.childCount) {
            val c = col.getChildAt(i)
            if (c.visibility == View.VISIBLE && c.bottom > top && c.top < bottom) out += c
        }
        return out
    }

    private fun play(
        views: List<View>, root: View, from: Float, to: Float, fadeIn: Boolean,
        duration: Long, stagger: Long, interp: TimeInterpolator, end: () -> Unit,
    ) {
        if (views.isEmpty()) { end(); return }
        val dp = root.resources.displayMetrics.density
        views.forEachIndexed { i, v ->
            v.animate().cancel()
            val restAlpha = rest.getOrPut(v) { v.alpha }
            // the hinge is the left edge of the screen, wherever the row itself starts
            v.pivotX = -leftIn(v, root).toFloat()
            v.pivotY = v.height / 2f
            v.cameraDistance = 4000f * dp
            v.rotationY = from
            if (fadeIn) v.alpha = 0f
            val a = v.animate()
                .rotationY(to)
                .alpha(if (fadeIn) restAlpha else 0f)
                .setStartDelay(min(i, 9) * stagger)
                .setDuration(duration)
                .setInterpolator(interp)
                .withLayer()
            // the last row starts last and so ends last
            if (i == views.lastIndex) a.withEndAction {
                if (fadeIn) for (r in views) rest.remove(r)
                end()
            }
            a.start()
        }
    }

    /** the view's left edge in [root]'s coordinates, ignoring any rotation it carries */
    private fun leftIn(v: View, root: View): Int {
        var x = 0
        var c: View = v
        while (c !== root) {
            x += c.left + c.translationX.toInt()
            val p = c.parent as? View ?: break
            x -= p.scrollX
            c = p
        }
        return x
    }
}

/**
 * The Windows Phone tilt effect: a pressed item leans away under the finger, pushed in where it
 * is touched, and springs back when let go. Clicks still go to the view's own listener.
 */
object Tilt {
    fun attach(v: View) {
        v.setOnTouchListener { view, e ->
            if (!view.isEnabled) return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val w = view.width.toFloat().coerceAtLeast(1f)
                    val h = view.height.toFloat().coerceAtLeast(1f)
                    val nx = (e.x / w - 0.5f).coerceIn(-0.5f, 0.5f)
                    val ny = (e.y / h - 0.5f).coerceIn(-0.5f, 0.5f)
                    view.animate().cancel()
                    view.pivotX = w / 2f
                    view.pivotY = h / 2f
                    view.cameraDistance = 3000f * view.resources.displayMetrics.density
                    // wide rows lean less, or the far end would swing out of the screen
                    val wide = (360f * view.resources.displayMetrics.density / w).coerceIn(0.25f, 1f)
                    view.animate()
                        .rotationY(nx * 14f * wide)
                        .rotationX(-ny * 14f)
                        .scaleX(0.975f).scaleY(0.975f)
                        .setDuration(60).setStartDelay(0).setInterpolator(null)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.animate()
                        .rotationX(0f).rotationY(0f).scaleX(1f).scaleY(1f)
                        .setDuration(180).setStartDelay(0).setInterpolator(Turnstile.EASE_OUT)
                        .start()
                }
            }
            false
        }
    }
}

/**
 * The drill-in between a list and the page it opens, as Windows Phone did it: the name you tapped
 * flies up and grows into the new page's title (and back down into its row on the way back),
 * while the page you left fades back and the new page's content rises in under the title.
 */
object Fly {
    /** a smooth, emphasised ease for the title's flight */
    val EASE: TimeInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
    private val LEAVE: TimeInterpolator = PathInterpolator(0.4f, 0f, 1f, 1f)
    const val FLIGHT_MS = 420L

    /** where a line of text sits on the screen: its text's left edge, its baseline and its size */
    fun spec(t: TextView): FloatArray {
        val loc = IntArray(2)
        t.getLocationOnScreen(loc)
        return floatArrayOf(
            loc[0] + t.paddingLeft * t.scaleX,
            loc[1] + t.baseline * t.scaleY,
            t.textSize * t.scaleY,
        )
    }

    /** the translation and scale that put [title]'s text where [spec] says */
    private fun transformTo(title: TextView, spec: FloatArray): FloatArray {
        title.pivotX = 0f
        title.pivotY = 0f
        val tx0 = title.translationX; val ty0 = title.translationY
        val loc = IntArray(2)
        title.getLocationOnScreen(loc)
        // the title's own place, without whatever transform it has now (pivot at its top left)
        val left = loc[0] - tx0
        val top = loc[1] - ty0
        val s = spec[2] / title.textSize
        title.pivotX = 0f
        title.pivotY = 0f
        return floatArrayOf(
            spec[0] - left - title.paddingLeft * s,
            spec[1] - top - title.baseline * s,
            s,
        )
    }

    /** runs [end] once the animator ends or is cancelled, so callers never stay stuck in busy/leaving */
    private fun ViewPropertyAnimator.onEnd(end: () -> Unit): ViewPropertyAnimator {
        var ran = false
        return setListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                setListener(null)
                if (!ran) { ran = true; end() }
            }
        })
    }

    /** the title starts where the tapped name was and grows into its place */
    fun from(title: TextView, spec: FloatArray, end: () -> Unit = {}) {
        title.animate().cancel()
        title.translationX = 0f; title.translationY = 0f; title.scaleX = 1f; title.scaleY = 1f
        val t = transformTo(title, spec)
        title.translationX = t[0]; title.translationY = t[1]; title.scaleX = t[2]; title.scaleY = t[2]
        title.alpha = 1f
        title.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
            .setStartDelay(0).setDuration(FLIGHT_MS).setInterpolator(EASE)
            .onEnd(end).start()
    }

    /** the title shrinks back down into the row it came from */
    fun to(title: TextView, spec: FloatArray, end: () -> Unit = {}) {
        title.animate().cancel()
        val t = transformTo(title, spec)
        title.animate().translationX(t[0]).translationY(t[1]).scaleX(t[2]).scaleY(t[2])
            .setStartDelay(0).setDuration(FLIGHT_MS - 60).setInterpolator(EASE)
            .onEnd(end).start()
    }

    /** the new page's content rises in under the title */
    fun contentIn(views: List<View>, delay: Long = 140, end: () -> Unit = {}) {
        if (views.isEmpty()) { end(); return }
        val dp = views[0].resources.displayMetrics.density
        views.forEachIndexed { i, v ->
            v.animate().cancel()
            v.alpha = 0f
            v.translationY = 36 * dp
            val a = v.animate().alpha(1f).translationY(0f)
                .setStartDelay(delay + min(i, 6) * 25L).setDuration(340).setInterpolator(EASE)
            if (i == views.lastIndex) a.onEnd(end) else a.setListener(null)
            a.start()
        }
    }

    /** the page's content sinks away (going back) */
    fun contentOut(views: List<View>, end: () -> Unit = {}) {
        if (views.isEmpty()) { end(); return }
        val dp = views[0].resources.displayMetrics.density
        views.forEachIndexed { i, v ->
            v.animate().cancel()
            val a = v.animate().alpha(0f).translationY(28 * dp)
                .setStartDelay(0).setDuration(160).setInterpolator(LEAVE)
            if (i == views.lastIndex) a.onEnd(end) else a.setListener(null)
            a.start()
        }
    }

    /** the page left behind fades back a little and away */
    fun pageOut(v: View, duration: Long = 200, end: () -> Unit = {}) {
        v.animate().cancel()
        v.pivotX = v.width / 2f
        v.pivotY = v.height / 3f
        v.animate().alpha(0f).scaleX(0.95f).scaleY(0.95f)
            .setStartDelay(0).setDuration(duration).setInterpolator(LEAVE).withLayer()
            .onEnd(end).start()
    }

    /** the page gone back to comes forward again */
    fun pageIn(v: View, delay: Long = 80, end: () -> Unit = {}) {
        v.animate().cancel()
        v.pivotX = v.width / 2f
        v.pivotY = v.height / 3f
        v.alpha = 0f
        v.scaleX = 0.95f; v.scaleY = 0.95f
        v.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setStartDelay(delay).setDuration(340).setInterpolator(EASE).withLayer()
            .onEnd(end).start()
    }

    /** a page put back as it was */
    fun settle(v: View) {
        v.animate().cancel()
        v.alpha = 1f; v.scaleX = 1f; v.scaleY = 1f; v.translationX = 0f; v.translationY = 0f
    }
}

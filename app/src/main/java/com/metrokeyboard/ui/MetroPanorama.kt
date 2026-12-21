package com.metrokeyboard.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.util.TypedValue
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The Windows Phone Panorama (the 8.1 Hub), in layers:
 * - a huge lowercase title, wider than the screen, that drifts at about half the speed of the
 *   sections and runs round in a loop with them, so only part of it is ever in view;
 * - sections a little narrower than the screen, side by side: the next one always shows faintly
 *   at the right edge, so there's plainly more to swipe to, and comes up to full strength as it
 *   slides in;
 * - each section has its header over a list that scrolls on its own.
 * The sections follow the finger one to one and, let go, carry on at the finger's speed and settle.
 * Tap the header peeking at the edge to go to it.
 */
class MetroPanorama(
    ctx: Context,
    theme: MetroTheme,
    private val dp: Float,
    title: String,
) : ViewGroup(ctx) {

    private class Section(val box: LinearLayout, val header: TextView, val scroll: ScrollView)

    private val fg = if (theme.dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
    private val side = SIDE * dp
    private val peek = PEEK * dp
    /** the title twice, end to end, so the loop has no seam */
    private val titles = Array(2) { makeTitle(ctx, title) }
    private val sections = ArrayList<Section>()

    /** where the panorama stands, in sections; fractional while moving, unbounded while it loops */
    private var pos = 0f
    private var settle: ValueAnimator? = null
    private var reported = 0

    var onPageChanged: ((Int) -> Unit)? = null
    val currentPage: Int get() = if (sections.isEmpty()) 0 else mod(pos.roundToInt(), sections.size)

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var tracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var dragging = false
    private var downPage = 0

    private val sectionWidth: Float get() = (width - peek).coerceAtLeast(1f)
    private val sectionTop: Int get() = (titles[0].measuredHeight - TITLE_OVERLAP * dp).toInt().coerceAtLeast(0)

    init {
        clipChildren = true
        for (t in titles) addView(t)
        titles[1].importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun makeTitle(ctx: Context, s: String) = TextView(ctx).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, TITLE_SP)
        typeface = Fonts.light(ctx)
        setTextColor(fg)
        includeFontPadding = false
        setSingleLine()
        setPadding(0, 0, 0, 0)
    }

    /** adds a section: a header and its own scrolling list, whose column should pad by [SIDE] on the left */
    fun addSection(header: String, scroll: ScrollView) {
        val index = sections.size
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val head = TextView(context).apply {
            text = header
            setTextSize(TypedValue.COMPLEX_UNIT_SP, HEADER_SP)
            typeface = Fonts.light(context)
            setTextColor(fg)
            includeFontPadding = false
            setSingleLine()
            setPadding(side.toInt(), 0, 0, (10 * dp).toInt())
            setOnClickListener { if (!dragging) selectPage(index, animate = true) }
        }
        box.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        sections += Section(box, head, scroll)
        addView(box)
        place()
    }

    fun selectPage(index: Int, animate: Boolean) {
        if (sections.isEmpty()) return
        val n = sections.size
        val i = mod(index, n)
        if (!animate) {
            settle?.cancel()
            settle = null
            pos = i.toFloat()
            reported = i
            place()
            return
        }
        // forward, the way a tap on the peeking header reads
        val steps = mod(i - currentPage, n)
        if (steps != 0) animateTo(pos.roundToInt() + steps.toFloat(), 0f)
    }

    /** what a page turn swings: the title, the section in front (header and rows on screen), the one peeking */
    fun turnstileTargets(): List<View> {
        if (sections.isEmpty()) return titles.toList()
        val n = sections.size
        val cur = sections[currentPage]
        val out = ArrayList<View>()
        out += titles.filter { it.translationX < width && it.translationX + it.measuredWidth > 0 }
        out += cur.header
        out += Turnstile.visibleRows(cur.scroll)
        if (n > 1) out += sections[mod(currentPage + 1, n)].box
        return out
    }

    // ------------------------------------------------------------------ measuring and placing

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (t in titles) t.measure(any, any)
        val sw = MeasureSpec.makeMeasureSpec((w - peek).toInt().coerceAtLeast(0), MeasureSpec.EXACTLY)
        val sh = MeasureSpec.makeMeasureSpec((h - sectionTop).coerceAtLeast(0), MeasureSpec.EXACTLY)
        for (s in sections) s.box.measure(sw, sh)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (tv in titles) tv.layout(0, 0, tv.measuredWidth, tv.measuredHeight)
        val top = sectionTop
        for (s in sections) s.box.layout(0, top, s.box.measuredWidth, top + s.box.measuredHeight)
        place()
    }

    private fun place() {
        val n = sections.size
        if (n == 0 || width == 0) return
        val w = width.toFloat()
        val sw = sectionWidth
        // the title drifts one whole length (plus a gap) per trip round all the sections
        val cycle = titles[0].measuredWidth + TITLE_GAP * dp
        val p = ((pos % n) + n) % n
        val off = p / n * cycle
        titles[0].translationX = side - TITLE_INSET * dp - off
        titles[1].translationX = side - TITLE_INSET * dp - off + cycle
        for (i in 0 until n) {
            val s = sections[i].box
            val tx = wrap(i - pos, n) * sw
            val shown = tx > -sw && tx < w
            s.visibility = if (shown) VISIBLE else INVISIBLE
            if (shown) {
                s.translationX = tx
                // the section in front is full strength; the one peeking at the edge stays faint,
                // and brightens as it slides in
                val d = abs(tx / sw).coerceAtMost(1f)
                s.alpha = 1f - d * (1f - PEEK_ALPHA)
            }
        }
    }

    // ------------------------------------------------------------------ moving

    /** settles on [target]; [velocity] (px/s) is the finger's, so the motion carries on at its speed */
    private fun animateTo(target: Float, velocity: Float) {
        settle?.cancel()
        val n = sections.size
        val dist = abs(target - pos) * sectionWidth
        if (dist < 1f) { finishAt(target); return }
        val speed = abs(velocity)
        val interp: TimeInterpolator
        val duration: Long
        if (speed > 50f * dp) {
            // a decelerating curve starts at twice its average speed: match that to the finger
            interp = DecelerateInterpolator(1f)
            duration = (2f * dist / speed * 1000f).toLong().coerceIn(150L, 420L)
        } else {
            interp = Turnstile.EASE_OUT
            duration = (260 + 120 * (abs(target - pos) - 1f).coerceAtLeast(0f)).toLong()
        }
        val anim = ValueAnimator.ofFloat(pos, target)
        anim.duration = duration
        anim.interpolator = interp
        anim.addUpdateListener { pos = it.animatedValue as Float; place() }
        anim.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) {
                if (cancelled || settle !== anim) return
                settle = null
                if (n > 0) finishAt(target)
            }
        })
        settle = anim
        anim.start()
    }

    private fun finishAt(target: Float) {
        pos = mod(target.roundToInt(), sections.size).toFloat()
        place()
        val c = currentPage
        if (c != reported) {
            reported = c
            onPageChanged?.invoke(c)
            sections[c].header.announceForAccessibility(sections[c].header.text)
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (sections.size < 2) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startTouch(ev)
                // caught while still gliding: it stops under the finger
                if (settle != null) {
                    settle?.cancel()
                    settle = null
                    downPage = pos.roundToInt()
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(ev)
                if (!dragging) beginDrag(ev)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) release(ev.actionMasked == MotionEvent.ACTION_CANCEL)
                dragging = false
            }
        }
        return dragging
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (sections.size < 2) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startTouch(ev); return true }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(ev)
                if (!dragging && !beginDrag(ev)) return true
                pos = (pos + (lastX - ev.x) / sectionWidth).coerceIn(downPage - 1f, downPage + 1f)
                lastX = ev.x
                place()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tracker?.addMovement(ev)
                if (dragging) release(ev.actionMasked == MotionEvent.ACTION_CANCEL)
                dragging = false
            }
        }
        return true
    }

    private fun startTouch(ev: MotionEvent) {
        downX = ev.x
        downY = ev.y
        lastX = ev.x
        dragging = false
        downPage = pos.roundToInt()
        tracker?.recycle()
        tracker = VelocityTracker.obtain().also { it.addMovement(ev) }
    }

    private fun beginDrag(ev: MotionEvent): Boolean {
        val dx = ev.x - downX
        val dy = ev.y - downY
        if (abs(dx) > slop && abs(dx) > abs(dy)) {
            dragging = true
            // no jump: the sections pick up from where the finger is now
            lastX = ev.x
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return dragging
    }

    private fun release(cancelled: Boolean) {
        val vt = tracker
        var vx = 0f
        if (vt != null && !cancelled) {
            vt.computeCurrentVelocity(1000)
            vx = vt.xVelocity
        }
        vt?.recycle()
        tracker = null
        // a light flick is enough, and so is a fifth of the way
        val flick = FLICK_DP * dp
        val moved = pos - downPage
        val dir = when {
            vx < -flick -> 1
            vx > flick -> -1
            moved > SNAP -> 1
            moved < -SNAP -> -1
            else -> 0
        }
        animateTo(downPage + dir.toFloat(), if (dir == 0) 0f else vx)
    }

    companion object {
        /** the page margin, dp */
        const val SIDE = 20f
        /** how much of the next section shows at the right edge, dp */
        const val PEEK = 52f
        private const val TITLE_SP = 88f
        /** the light face's own side bearing at the title's size: pull it back onto the margin */
        private const val TITLE_INSET = 5f
        private const val TITLE_GAP = 72f
        /** the sections tuck up under the title's descent */
        private const val TITLE_OVERLAP = 6f
        private const val HEADER_SP = 40f
        private const val FLICK_DP = 260f
        /** how strongly a section that isn't in front shows */
        private const val PEEK_ALPHA = 0.4f
        private const val SNAP = 0.2f

        private fun mod(a: Int, n: Int): Int = ((a % n) + n) % n

        /** [x] brought into (-n/2, n/2]: how far a section is from the one in front, the short way round */
        private fun wrap(x: Float, n: Int): Float {
            var r = x % n
            if (r < 0) r += n
            if (r > n / 2f) r -= n
            return r
        }
    }
}

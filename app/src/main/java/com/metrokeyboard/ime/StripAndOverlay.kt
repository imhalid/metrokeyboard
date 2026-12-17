package com.metrokeyboard.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.metrokeyboard.engine.StripItem
import com.metrokeyboard.ui.Fonts
import com.metrokeyboard.ui.MetroTheme

/**
 * Windows Phone's text suggestion bar: plain words in a row, the one that space will insert in
 * semibold, scrolling sideways when there are more than fit.
 */
@SuppressLint("ViewConstructor")
class SuggestionStripView(context: Context) : HorizontalScrollView(context) {
    var onPick: ((StripItem) -> Unit)? = null
    var onLongPick: ((StripItem) -> Unit)? = null
    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val dp = resources.displayMetrics.density
    var theme: MetroTheme? = null
        set(v) { if (field == v) return; field = v; v?.let { setBackgroundColor(it.background) }; render() }
    private var items: List<StripItem> = emptyList()

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        isFillViewport = true
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        contentDescription = "suggestions"
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec((HEIGHT_DP * dp).toInt(), MeasureSpec.EXACTLY))
    }

    fun setItems(list: List<StripItem>) {
        if (list == items) return
        items = list
        render()
        scrollTo(0, 0)
    }

    val shown: List<StripItem> get() = items

    /** word views are kept and re-filled: rebuilding them on every key press re-inflates the whole bar */
    private val pool = ArrayList<TextView>()

    private fun cell(i: Int, t: MetroTheme): TextView {
        if (i < pool.size) return pool[i]
        val tv = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
            isSingleLine = true
            includeFontPadding = false
            setOnClickListener { v -> (v.tag as? StripItem)?.let { onPick?.invoke(it) } }
            setOnLongClickListener { v -> (v.tag as? StripItem)?.let { onLongPick?.invoke(it) }; true }
            setOnTouchListener { v, e ->
                val th = theme
                if (th != null) when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { v.setBackgroundColor(th.accent); (v as TextView).setTextColor(0xFFFFFFFF.toInt()) }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.setBackgroundColor(0); (v as TextView).setTextColor(th.text) }
                }
                false
            }
        }
        pool += tv
        row.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
        return tv
    }

    private fun render() {
        val t = theme ?: return
        row.setPadding((6 * dp).toInt(), 0, (6 * dp).toInt(), 0)
        val bold = Fonts.semibold(context)
        val light = Fonts.semilight(context)
        for ((i, item) in items.withIndex()) {
            val tv = cell(i, t)
            tv.tag = item
            if (tv.text.toString() != item.text) tv.text = item.text
            val face = if (item.bold) bold else light
            if (tv.typeface !== face) tv.typeface = face
            tv.setTextColor(t.text)
            tv.setBackgroundColor(0)
            if (tv.visibility != VISIBLE) tv.visibility = VISIBLE
        }
        for (i in items.size until pool.size) if (pool[i].visibility != GONE) pool[i].visibility = GONE
    }

    companion object {
        const val HEIGHT_DP = 44f
    }
}

/**
 * A milestone reached while typing: a flat accent band over the suggestion bar, white text
 * ("milestone · wordsmith" and what it was), gone after [SHOW_MS]. Any touch on it dismisses it
 * at once, so it never keeps the suggestions from the user for longer than one tap.
 */
@SuppressLint("ViewConstructor")
class MilestoneBanner(context: Context) : LinearLayout(context) {
    private val dp = resources.displayMetrics.density
    private val title = TextView(context)
    private val detail = TextView(context)
    var theme: MetroTheme? = null
        set(v) { field = v; v?.let { setBackgroundColor(it.accent) } }
    private val hideLater = Runnable { hide() }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = GONE
        setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        for (t in listOf(title, detail)) t.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(0xFFFFFFFF.toInt())
            isSingleLine = true
            includeFontPadding = false
        }
        detail.ellipsize = android.text.TextUtils.TruncateAt.END
        detail.setPadding((10 * dp).toInt(), 0, 0, 0)
        addView(title, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(detail, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec((SuggestionStripView.HEIGHT_DP * dp).toInt(), MeasureSpec.EXACTLY))
    }

    /** shows [m]; [more] other milestones reached at the same moment are mentioned as "+n" */
    fun show(m: com.metrokeyboard.engine.Milestone, more: Int = 0) {
        title.typeface = Fonts.semibold(context)
        detail.typeface = Fonts.semilight(context)
        title.text = "milestone · ${m.title}"
        detail.text = m.description + if (more > 0) "  (+$more)" else ""
        contentDescription = "milestone reached: ${m.title}, ${m.description}"
        visibility = VISIBLE
        removeCallbacks(hideLater)
        postDelayed(hideLater, SHOW_MS)
    }

    fun hide() {
        removeCallbacks(hideLater)
        visibility = GONE
    }

    override fun onInterceptTouchEvent(ev: MotionEvent) = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) hide()
        return true
    }

    companion object {
        const val SHOW_MS = 3_500L
    }
}

/** Transparent layer above the strip and keys that draws key previews, accent popups and the Word Flow ink. */
@SuppressLint("ViewConstructor")
class OverlayView(context: Context, private val keyboard: KeyboardView) : View(context) {
    init {
        isClickable = false
        isFocusable = false
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        if (keyboard.visibility != VISIBLE) return
        // the keyboard is a sibling inside the same root: translate into its coordinates
        var x = 0f
        var y = 0f
        var v: View? = keyboard
        while (v != null && v !== parent) {
            x += v.left; y += v.top
            v = v.parent as? View
        }
        canvas.save()
        canvas.translate(x, y)
        keyboard.drawOverlay(canvas)
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent?) = false

    /** never ask for space: the parent sizes us to the strip + keys in its second (exact) pass */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else 0
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
    }
}

/**
 * What the suggestion bar shows when it has no words: tool buttons on the left (clipboard, and
 * whatever is added with [addButton]), the clip copied a moment ago as a tappable chip, and the
 * InPrivate label while nothing is being learned.
 */
@SuppressLint("ViewConstructor")
class StripToolbar(context: Context) : LinearLayout(context) {
    /** draws a line icon centred on ([cx], [cy]), [s] = half its size; [p] is a stroke paint in the right colour */
    fun interface Icon { fun draw(c: Canvas, cx: Float, cy: Float, s: Float, p: android.graphics.Paint) }

    var onClipPick: ((String) -> Unit)? = null
    private val dp = resources.displayMetrics.density
    private val buttons = LinearLayout(context).apply { orientation = HORIZONTAL }
    /** buttons pinned to the right end of the bar */
    private val endButtons = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val chip = TextView(context)
    private val privateLabel = TextView(context)
    private var clipText: String? = null

    var theme: MetroTheme? = null
        set(v) { if (field == v) return; field = v; restyle() }

    /** shows the InPrivate label */
    var incognito = false
        set(v) { if (field != v) { field = v; privateLabel.visibility = if (v) VISIBLE else GONE } }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(buttons, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        chip.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
            maxWidth = (resources.displayMetrics.widthPixels * 0.6f).toInt()
            visibility = GONE
            contentDescription = "paste copied text"
            setOnClickListener { clipText?.let { onClipPick?.invoke(it) } }
            setOnTouchListener { v, e -> pressFeedback(v as TextView, e, theme?.letterKey ?: 0); false }
        }
        addView(chip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply {
            val m = (6 * dp).toInt(); setMargins(m, m, m, m)
        })
        addView(View(context), LayoutParams(0, 1, 1f))
        privateLabel.apply {
            text = "inprivate"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            includeFontPadding = false
            setPadding((8 * dp).toInt(), 0, (12 * dp).toInt(), 0)
            visibility = GONE
        }
        addView(privateLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(endButtons, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec((SuggestionStripView.HEIGHT_DP * dp).toInt(), MeasureSpec.EXACTLY))
    }

    /** a square icon button at the end of the button group; [ToolButton.active] tints it with the accent */
    fun addButton(description: String, icon: Icon, onClick: () -> Unit): ToolButton {
        val b = ToolButton(context, icon)
        b.contentDescription = description
        b.setOnClickListener { onClick() }
        b.theme = theme
        buttons.addView(b, LayoutParams((SuggestionStripView.HEIGHT_DP * dp).toInt(), LayoutParams.MATCH_PARENT))
        return b
    }

    /** like [addButton], but at the right end of the bar */
    fun addEndButton(description: String, icon: Icon, onClick: () -> Unit): ToolButton {
        val b = ToolButton(context, icon)
        b.contentDescription = description
        b.setOnClickListener { onClick() }
        b.theme = theme
        endButtons.addView(b, LayoutParams((SuggestionStripView.HEIGHT_DP * dp).toInt(), LayoutParams.MATCH_PARENT))
        return b
    }

    /** the chip for a just-copied clip; null hides it */
    fun setClip(text: String?) {
        clipText = text
        if (text == null) { chip.visibility = GONE; return }
        val oneLine = text.trim().replace(Regex("\\s+"), " ")
        if (chip.text.toString() != oneLine) chip.text = oneLine
        chip.visibility = VISIBLE
    }

    private fun restyle() {
        val t = theme ?: return
        setBackgroundColor(t.background)
        chip.typeface = Fonts.regular(context)
        chip.setTextColor(t.text)
        chip.setBackgroundColor(t.letterKey)
        privateLabel.typeface = Fonts.semibold(context)
        StripIcons.labelFont = Fonts.semibold(context)
        privateLabel.setTextColor(t.subText)
        for (i in 0 until buttons.childCount) (buttons.getChildAt(i) as? ToolButton)?.theme = t
        for (i in 0 until endButtons.childCount) (endButtons.getChildAt(i) as? ToolButton)?.theme = t
    }

    private fun pressFeedback(v: TextView, e: MotionEvent, idle: Int) {
        val t = theme ?: return
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { v.setBackgroundColor(t.accent); v.setTextColor(0xFFFFFFFF.toInt()) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.setBackgroundColor(idle); v.setTextColor(t.text) }
        }
    }

    @SuppressLint("ViewConstructor")
    class ToolButton(context: Context, icon: Icon) : View(context) {
        var icon: Icon = icon
            set(v) { if (field !== v) { field = v; invalidate() } }
        private val dp = resources.displayMetrics.density
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeCap = android.graphics.Paint.Cap.SQUARE
            strokeJoin = android.graphics.Paint.Join.MITER
        }
        private var down = false
        var theme: MetroTheme? = null
            set(v) { field = v; invalidate() }
        /** the panel this button opens is showing */
        var active = false
            set(v) { if (field != v) { field = v; invalidate() } }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { down = true; invalidate() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { down = false; invalidate() }
            }
            return super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            val t = theme ?: return
            if (down) canvas.drawColor(t.accent)
            paint.color = when {
                down -> 0xFFFFFFFF.toInt()
                active -> t.accent
                else -> t.text
            }
            paint.strokeWidth = 1.5f * dp
            paint.style = android.graphics.Paint.Style.STROKE
            icon.draw(canvas, width / 2f, height / 2f, 9f * dp, paint)
        }
    }
}

/** Line icons for the bar, drawn like the keyboard's own glyphs (no image assets). */
object StripIcons {
    /** a short text label drawn in the icon's colour, for buttons that name what they switch to */
    fun label(text: String) = StripToolbar.Icon { c, cx, cy, s, p ->
        val tp = android.graphics.Paint(p).apply {
            style = android.graphics.Paint.Style.FILL
            textAlign = android.graphics.Paint.Align.CENTER
            textSize = s * 1.45f
            typeface = labelFont
        }
        val fm = tp.fontMetrics
        c.drawText(text, cx, cy - (fm.ascent + fm.descent) / 2f, tp)
    }

    /** set once by the toolbar's owner (Selawik semibold); null falls back to the default face */
    var labelFont: android.graphics.Typeface? = null

    /** letter keys: "t9" switches to the phone keypad, "qwe" back to the full keyboard */
    val toT9 = label("t9")
    val toQwerty = label("qwe")

    /** a clipboard: the board with its clip on top and two lines of text */
    val clipboard = StripToolbar.Icon { c, cx, cy, s, p ->
        val w = s * 0.75f
        val top = cy - s * 0.8f
        val bottom = cy + s
        c.drawRect(cx - w, top, cx + w, bottom, p)
        // the clip
        c.drawRect(cx - w * 0.45f, top - s * 0.25f, cx + w * 0.45f, top + s * 0.2f, p)
        c.drawLine(cx - w * 0.5f, cy + s * 0.05f, cx + w * 0.5f, cy + s * 0.05f, p)
        c.drawLine(cx - w * 0.5f, cy + s * 0.45f, cx + w * 0.2f, cy + s * 0.45f, p)
    }

    /** voice typing: a microphone capsule in its cradle, on a stand */
    val microphone = StripToolbar.Icon { c, cx, cy, s, p ->
        val w = s * 0.38f
        val top = cy - s
        val bottom = cy + s * 0.25f
        c.drawRoundRect(cx - w, top, cx + w, bottom, w, w, p)
        // the cradle: a U around the lower half of the capsule
        val r = s * 0.62f
        val arcTop = cy - s * 0.55f
        c.drawArc(cx - r, arcTop - r * 0.1f, cx + r, bottom + r * 0.45f, 0f, 180f, false, p)
        val stemTop = bottom + r * 0.45f
        c.drawLine(cx, stemTop, cx, cy + s, p)
        c.drawLine(cx - s * 0.4f, cy + s, cx + s * 0.4f, cy + s, p)
    }

    /** text editing: an I-beam cursor between two small arrowheads */
    val textEdit = StripToolbar.Icon { c, cx, cy, s, p ->
        val h = s * 0.85f
        val serif = s * 0.25f
        c.drawLine(cx, cy - h, cx, cy + h, p)
        c.drawLine(cx - serif, cy - h, cx + serif, cy - h, p)
        c.drawLine(cx - serif, cy + h, cx + serif, cy + h, p)
        val a = s * 0.3f
        val lx = cx - s * 0.6f
        c.drawLine(lx, cy - a, lx - a, cy, p)
        c.drawLine(lx - a, cy, lx, cy + a, p)
        val rx = cx + s * 0.6f
        c.drawLine(rx, cy - a, rx + a, cy, p)
        c.drawLine(rx + a, cy, rx, cy + a, p)
    }
}

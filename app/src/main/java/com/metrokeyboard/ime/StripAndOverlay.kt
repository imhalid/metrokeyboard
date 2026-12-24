package com.metrokeyboard.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.metrokeyboard.engine.StripItem
import com.metrokeyboard.ui.ChannelArt
import com.metrokeyboard.ui.Fonts
import com.metrokeyboard.ui.MetroTheme
import com.metrokeyboard.ui.Skin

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
        set(v) {
            if (field == v) return
            field = v
            v?.let { if (Skin.CHANNEL) background = ChannelField(it, dp, hairline = true) else setBackgroundColor(it.background) }
            render()
        }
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (Skin.CHANNEL) 17f else 19f)
            gravity = Gravity.CENTER_VERTICAL
            val side = ((if (Skin.CHANNEL) 16 else 12) * dp).toInt()
            setPadding(side, 0, side, 0)
            isSingleLine = true
            includeFontPadding = false
            setOnClickListener { v -> (v.tag as? StripItem)?.let { onPick?.invoke(it) } }
            setOnLongClickListener { v -> (v.tag as? StripItem)?.let { onLongPick?.invoke(it) }; true }
            setOnTouchListener { v, e ->
                val th = theme
                if (th != null && Skin.CHANNEL) ChannelPill.press(v, e)
                else if (th != null) when (e.actionMasked) {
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
            if (Skin.CHANNEL) {
                // a soft pill per word; the one space will insert gets a faint ring and darker text
                val pill = (tv.background as? ChannelPill)
                    ?: ChannelPill(t, dp, insetX = 4f * dp, insetY = 6f * dp).also { tv.background = it }
                pill.theme = t
                pill.marked = item.bold
                pill.pressed = false
                tv.setTextColor(if (item.bold) ChannelPill.strongText(t) else t.text)
            } else {
                tv.setTextColor(t.text)
                tv.setBackgroundColor(0)
            }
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
        set(v) {
            field = v
            if (v == null) return
            if (Skin.CHANNEL) {
                // a tile card with the pointer ring, lying on the pinstripes
                background = ChannelField(v, dp, hairline = true, card = true)
                setPadding((20 * dp).toInt(), 0, (20 * dp).toInt(), 0)
                title.setTextColor(ChannelPill.strongText(v))
                detail.setTextColor(v.text)
            } else setBackgroundColor(v.accent)
        }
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
    /** the view whose top is where the keyboard's own area begins: dimming stops there */
    var dimTopOf: View? = null

    init {
        isClickable = false
        isFocusable = false
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** where the keyboard sits in this view: it is a sibling inside the same root */
    private fun keyboardOffsetX(): Float {
        var x = 0f
        var v: View? = keyboard
        while (v != null && v !== parent) { x += v.left; v = v.parent as? View }
        return x
    }

    private fun keyboardOffsetY(): Float {
        var y = 0f
        var v: View? = keyboard
        while (v != null && v !== parent) { y += v.top; v = v.parent as? View }
        return y
    }

    override fun onDraw(canvas: Canvas) {
        if (keyboard.visibility != VISIBLE) return
        canvas.save()
        val y = keyboardOffsetY()
        canvas.translate(keyboardOffsetX(), y)
        keyboard.drawOverlay(canvas, dimFrom = y - (dimTopOf?.top ?: 0))
        canvas.restore()
    }

    /**
     * Touches pass through, except while an accent popup stands open waiting for a tap: it reaches
     * up over the suggestion bar, so this layer takes the touch and hands it to the keyboard.
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && !keyboard.popupWaitsForTap()) return false
        val x = keyboardOffsetX()
        val y = keyboardOffsetY()
        event.offsetLocation(-x, -y)
        keyboard.onTouchEvent(event)
        event.offsetLocation(x, y)
        return true
    }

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
    var onCodePick: ((String) -> Unit)? = null
    private val dp = resources.displayMetrics.density
    private val buttons = LinearLayout(context).apply { orientation = HORIZONTAL }
    /** buttons pinned to the right end of the bar */
    private val endButtons = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val chip = TextView(context)
    /** a one-time code from a text message that just arrived */
    private val codeChip = TextView(context)
    private val privateLabel = TextView(context)
    private var clipText: String? = null
    private var codeText: String? = null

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
            setOnTouchListener { v, e ->
                if (Skin.CHANNEL) ChannelPill.press(v, e) else pressFeedback(v as TextView, e, theme?.letterKey ?: 0)
                false
            }
        }
        codeChip.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            isSingleLine = true
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
            visibility = GONE
            setOnClickListener { codeText?.let { onCodePick?.invoke(it) } }
            setOnTouchListener { v, e ->
                if (Skin.CHANNEL) ChannelPill.press(v, e) else pressFeedback(v as TextView, e, theme?.letterKey ?: 0)
                false
            }
        }
        addView(codeChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply {
            val m = (6 * dp).toInt(); setMargins(m, m, 0, m)
        })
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

    /** the chip for a one-time code from a text message; null hides it */
    fun setCode(code: String?) {
        codeText = code
        if (code == null) { codeChip.visibility = GONE; return }
        val label = "code  $code"
        if (codeChip.text.toString() != label) codeChip.text = label
        codeChip.contentDescription = "type the code $code from your messages"
        codeChip.visibility = VISIBLE
    }

    private fun restyle() {
        val t = theme ?: return
        chip.typeface = Fonts.regular(context)
        chip.setTextColor(t.text)
        codeChip.typeface = Fonts.semibold(context)
        codeChip.setTextColor(t.text)
        if (Skin.CHANNEL) {
            background = ChannelField(t, dp, hairline = true)
            val pill = (chip.background as? ChannelPill)
                ?: ChannelPill(t, dp, insetX = 2f * dp, insetY = 2f * dp).also { chip.background = it }
            pill.theme = t
            val codePill = (codeChip.background as? ChannelPill)
                ?: ChannelPill(t, dp, insetX = 2f * dp, insetY = 2f * dp).also { codeChip.background = it }
            codePill.theme = t
        } else {
            setBackgroundColor(t.background)
            chip.setBackgroundColor(t.letterKey)
            codeChip.setBackgroundColor(t.letterKey)
        }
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
            strokeCap = if (Skin.CHANNEL) android.graphics.Paint.Cap.ROUND else android.graphics.Paint.Cap.SQUARE
            strokeJoin = if (Skin.CHANNEL) android.graphics.Paint.Join.ROUND else android.graphics.Paint.Join.MITER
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
            if (Skin.CHANNEL) { drawChannel(canvas, t); return }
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

        private val disc = RectF()

        /** channel look: a small round tile, ringed with the accent while held or while its panel shows */
        private fun drawChannel(canvas: Canvas, t: MetroTheme) {
            val cx = width / 2f
            val cy = height / 2f
            val rad = minOf(width, height) / 2f - 6f * dp
            disc.set(cx - rad, cy - rad, cx + rad, cy + rad)
            val face = if (down) ChannelArt.pressedFace(t, t.letterKey) else t.letterKey
            ChannelArt.tile(canvas, disc, face, t, dp, highlight = if (down || active) 1f else 0f, radius = rad)
            paint.color = if (down || active) t.accent else t.text
            paint.strokeWidth = 2f * dp
            paint.style = android.graphics.Paint.Style.STROKE
            icon.draw(canvas, cx, cy, 7.5f * dp, paint)
        }
    }
}

/**
 * Channel look (Skin.CHANNEL): the pinstriped field behind the bar, with an etched hairline along
 * its bottom so the bar reads apart from the keys; [card] adds a ringed tile card on it (the
 * milestone banner). Metro never builds one.
 */
internal class ChannelField(
    private val theme: MetroTheme, private val dp: Float,
    private val hairline: Boolean = false, private val card: Boolean = false,
    /** the window root: its bottom padding (the navigation bar) is filled in the bar's silver, so the
     *  keyboard's curved bar runs on to the bottom of the screen */
    private val footerOf: View? = null,
) : Drawable() {
    private val p = Paint()
    private val r = RectF()

    override fun draw(c: Canvas) {
        val b = bounds
        val l = b.left.toFloat(); val t = b.top.toFloat(); val rt = b.right.toFloat(); val bt = b.bottom.toFloat()
        ChannelArt.pinstripe(c, l, t, rt, bt, theme, dp)
        val footer = footerOf?.paddingBottom ?: 0
        if (footer > 0) {
            p.color = ChannelArt.barBottom(theme)
            c.drawRect(l, bt - footer, rt, bt, p)
        }
        if (hairline) {
            val h = maxOf(1f, dp)
            p.color = ChannelArt.bevel(theme)
            c.drawRect(l, bt - 2 * h, rt, bt - h, p)
            p.color = ChannelArt.frame(theme)
            c.drawRect(l, bt - h, rt, bt, p)
        }
        if (card) {
            r.set(l + 6f * dp, t + 5f * dp, rt - 6f * dp, bt - 6f * dp)
            ChannelArt.tile(c, r, theme.letterKey, theme, dp, highlight = 1f)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
}

/**
 * Channel look: a soft pill tile behind a word or chip, inset by [insetX]/[insetY] so its ring fits
 * inside the view. [marked] gives it a faint accent ring (the word space will insert); [pressed]
 * tints the face and rings it fully, in place of metro's flat accent fill.
 */
internal class ChannelPill(theme: MetroTheme, private val dp: Float, private val insetX: Float, private val insetY: Float) : Drawable() {
    var theme: MetroTheme = theme
        set(v) { if (field != v) { field = v; invalidateSelf() } }
    var marked = false
        set(v) { if (field != v) { field = v; invalidateSelf() } }
    var pressed = false
        set(v) { if (field != v) { field = v; invalidateSelf() } }
    private val r = RectF()

    override fun draw(c: Canvas) {
        r.set(bounds)
        r.inset(insetX, insetY)
        val face = if (pressed) ChannelArt.pressedFace(theme, theme.letterKey) else theme.letterKey
        ChannelArt.tile(c, r, face, theme, dp, highlight = if (pressed) 1f else if (marked) 0.55f else 0f, radius = r.height() / 2f)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        /** press feedback for a view whose background is a pill */
        fun press(v: View, e: MotionEvent) {
            val pill = v.background as? ChannelPill ?: return
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> pill.pressed = true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pill.pressed = false
            }
        }

        /** the grey label, a step stronger: for the word space will insert and titles */
        fun strongText(t: MetroTheme): Int =
            if (t.dark) ChannelArt.mix(t.text, 0xFFFFFFFF.toInt(), 0.4f) else ChannelArt.mix(t.text, 0xFF000000.toInt(), 0.32f)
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

    /** translation: two arrows, one each way */
    val translate = StripToolbar.Icon { c, cx, cy, s, p ->
        val w = s * 0.95f
        val a = s * 0.38f
        val up = cy - s * 0.42f
        val down = cy + s * 0.42f
        c.drawLine(cx - w, up, cx + w, up, p)
        c.drawLine(cx + w - a, up - a, cx + w, up, p)
        c.drawLine(cx + w - a, up + a, cx + w, up, p)
        c.drawLine(cx - w, down, cx + w, down, p)
        c.drawLine(cx - w + a, down - a, cx - w, down, p)
        c.drawLine(cx - w + a, down + a, cx - w, down, p)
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

/**
 * Sign-ins and passwords from the phone's autofill service (Samsung Pass, Google, Bitwarden …),
 * shown over the suggestion bar when a field asks for them (Android 11+). Each chip is a view the
 * autofill service draws: the keyboard never sees what is in it, a tap fills the field.
 */
@SuppressLint("ViewConstructor")
class AutofillStrip(context: Context) : HorizontalScrollView(context) {
    private val dp = resources.displayMetrics.density
    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    /** the chips by their place in the answer (they are drawn one by one, not in order) */
    private val slots = ArrayList<View?>()
    private var generation = 0
    var theme: MetroTheme? = null
        set(v) {
            field = v
            v?.let { if (Skin.CHANNEL) background = ChannelField(it, dp, hairline = true) else setBackgroundColor(it.background) }
        }

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        visibility = GONE
        contentDescription = "sign-in suggestions"
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec((SuggestionStripView.HEIGHT_DP * dp).toInt(), MeasureSpec.EXACTLY))
    }

    val hasChips: Boolean get() = slots.any { it != null }

    /** a new answer of [count] chips starts; returns its number for [put] */
    fun begin(count: Int): Int {
        generation++
        slots.clear()
        repeat(count) { slots += null }
        row.removeAllViews()
        return generation
    }

    /** chip [index] of answer [gen] has been drawn */
    fun put(gen: Int, index: Int, view: View?) {
        if (gen != generation || index !in slots.indices || view == null) return
        slots[index] = view
        row.removeAllViews()
        val m = (4 * dp).toInt()
        for (v in slots) if (v != null) {
            (v.parent as? android.view.ViewGroup)?.removeView(v)
            row.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT).apply {
                setMargins(m, m + m / 2, m, m + m / 2)
            })
        }
        onChanged?.invoke()
    }

    fun clear() {
        begin(0)
        onChanged?.invoke()
    }

    /** the chips came or went (the bar decides what shows) */
    var onChanged: (() -> Unit)? = null
}

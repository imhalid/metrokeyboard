package com.metrokeyboard.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.metrokeyboard.ui.Fonts
import com.metrokeyboard.ui.ChannelArt
import com.metrokeyboard.ui.MetroTheme
import com.metrokeyboard.ui.Skin

/**
 * The text editing panel, shown in place of the keys like the clipboard panel: a cursor pad
 * (arrows around the "select" toggle, line start / end, word left / right) next to the clipboard
 * and undo keys, and a bar with "abc" and "delete word". Moving keys repeat while held; while
 * "select" is on (accent), every move extends the selection.
 */
@SuppressLint("ViewConstructor")
class EditPanel(context: Context) : LinearLayout(context) {
    enum class Action { LEFT, RIGHT, UP, DOWN, WORD_LEFT, WORD_RIGHT, HOME, END, SELECT_ALL, CUT, COPY, PASTE, DELETE_WORD, UNDO, REDO }

    var onAction: ((Action) -> Unit)? = null
    /** the select toggle was tapped; the owner decides and sets [selecting] */
    var onSelectToggle: (() -> Unit)? = null
    var onBackToLetters: (() -> Unit)? = null
    /** a key went down: haptic / sound feedback */
    var onKeyDown: (() -> Unit)? = null

    var selecting = false
        set(v) { if (field != v) { field = v; selectKey?.invalidate() } }

    var panelHeight = 0
        set(v) { field = v; requestLayout() }

    private val dp = resources.displayMetrics.density
    private val grid = LinearLayout(context).apply { orientation = VERTICAL }
    private val bar = LinearLayout(context).apply { orientation = HORIZONTAL }
    private var theme: MetroTheme? = null
    private var selectKey: Cell? = null

    init {
        orientation = VERTICAL
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, (48 * dp).toInt()))
        build()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = if (panelHeight > 0) MeasureSpec.makeMeasureSpec(panelHeight, MeasureSpec.EXACTLY) else heightMeasureSpec
        super.onMeasure(widthMeasureSpec, h)
    }

    fun applyTheme(t: MetroTheme) {
        if (theme == t) return
        theme = t
        if (Skin.CHANNEL) background = PinstripeDrawable(t, dp) else setBackgroundColor(t.background)
        for (row in listOf(grid, bar)) for (i in 0 until row.childCount) {
            val v = row.getChildAt(i)
            if (v is LinearLayout) for (j in 0 until v.childCount) v.getChildAt(j).invalidate()
            else if (v is TextView) { v.setTextColor(t.subText); v.typeface = Fonts.regular(context) }
            else v.invalidate()
        }
    }

    private fun build() {
        fun row(vararg cells: Cell) {
            val r = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (c in cells) r.addView(c, cellParams(1f))
            grid.addView(r, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }
        fun act(a: Action): () -> Unit = { onAction?.invoke(a) }
        row(
            Cell("line start", EditIcons.home, repeat = false, act(Action.HOME)),
            Cell("up", EditIcons.up, repeat = true, act(Action.UP)),
            Cell("line end", EditIcons.end, repeat = false, act(Action.END)),
            Cell("select all", null, repeat = false, act(Action.SELECT_ALL), functional = true),
            Cell("copy", null, repeat = false, act(Action.COPY), functional = true),
        )
        val select = Cell("select", null, repeat = false, { onSelectToggle?.invoke() }, toggle = true)
        selectKey = select
        row(
            Cell("left", EditIcons.left, repeat = true, act(Action.LEFT)),
            select,
            Cell("right", EditIcons.right, repeat = true, act(Action.RIGHT)),
            Cell("cut", null, repeat = false, act(Action.CUT), functional = true),
            Cell("paste", null, repeat = false, act(Action.PASTE), functional = true),
        )
        row(
            Cell("‹ word", null, repeat = true, act(Action.WORD_LEFT), description = "word left"),
            Cell("down", EditIcons.down, repeat = true, act(Action.DOWN)),
            Cell("word ›", null, repeat = true, act(Action.WORD_RIGHT), description = "word right"),
            Cell("undo", null, repeat = false, act(Action.UNDO), functional = true),
            Cell("redo", null, repeat = false, act(Action.REDO), functional = true),
        )
        bar.addView(Cell("abc", null, repeat = false, { onBackToLetters?.invoke() }, functional = true), cellParams(1.5f))
        bar.addView(TextView(context).apply {
            text = "text editing"
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding((12 * dp).toInt(), 0, 0, 0)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, cellParams(5.5f))
        bar.addView(Cell("delete word", null, repeat = true, act(Action.DELETE_WORD), functional = true), cellParams(3f))
    }

    private fun cellParams(weight: Float): LayoutParams {
        val gap = (2 * dp).toInt()
        return LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply { setMargins(gap, gap, gap, gap) }
    }

    /**
     * One flat key: a label in Selawik or a line icon. Repeating keys act on touch down and again
     * while held (like backspace); the others act on release.
     */
    @SuppressLint("ViewConstructor")
    private inner class Cell(
        private val label: String,
        private val icon: StripToolbar.Icon?,
        private val repeat: Boolean,
        private val fire: () -> Unit,
        private val functional: Boolean = false,
        private val toggle: Boolean = false,
        description: String = label,
    ) : View(context) {
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.SQUARE
            strokeJoin = Paint.Join.MITER
        }
        private var down = false
        private val repeater = object : Runnable {
            override fun run() {
                if (!down) return
                fire()
                postDelayed(this, REPEAT_MS)
            }
        }

        init {
            contentDescription = description
            isClickable = true
            isFocusable = false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    down = true
                    invalidate()
                    onKeyDown?.invoke()
                    if (repeat) {
                        fire()
                        postDelayed(repeater, REPEAT_DELAY_MS)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val inside = event.x >= 0 && event.y >= 0 && event.x <= width && event.y <= height
                    release()
                    if (!repeat && inside) fire()
                }
                MotionEvent.ACTION_CANCEL -> release()
            }
            return true
        }

        /** accessibility services click instead of touching */
        override fun performClick(): Boolean {
            super.performClick()
            fire()
            return true
        }

        private fun release() {
            down = false
            removeCallbacks(repeater)
            invalidate()
        }

        override fun onDetachedFromWindow() {
            release()
            super.onDetachedFromWindow()
        }

        override fun onDraw(c: Canvas) {
            val t = theme ?: return
            if (Skin.CHANNEL) { drawChannel(c, t); return }
            val on = toggle && selecting
            c.drawColor(
                when {
                    down || on -> t.accent
                    functional -> t.functionKey
                    else -> t.letterKey
                },
            )
            val fg = if (down || on) 0xFFFFFFFF.toInt() else t.text
            if (icon != null) {
                stroke.color = fg
                stroke.strokeWidth = 1.5f * dp
                icon.draw(c, width / 2f, height / 2f, minOf(9f * dp, height * 0.28f), stroke)
                return
            }
            text.color = fg
            text.typeface = Fonts.regular(context)
            var size = minOf(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics), height * 0.36f)
            text.textSize = size
            val w = text.measureText(label)
            if (w > width * 0.88f) { size *= width * 0.88f / w; text.textSize = size }
            c.drawText(label, width / 2f, height / 2f - (text.ascent() + text.descent()) / 2f, text)
        }

        private val tileRect = RectF()

        /**
         * channel look: a framed tile on the pinstripes; held = tinted face and the accent ring,
         * "select" on = the ring alone and an accent label. Grey labels, round-capped icons.
         */
        private fun drawChannel(c: Canvas, t: MetroTheme) {
            val on = toggle && selecting
            val face = if (functional) t.functionKey else t.letterKey
            tileRect.set(2f * dp, 3f * dp, width - 2f * dp, height - 3f * dp)
            if (tileRect.width() <= 0f || tileRect.height() <= 0f) return
            ChannelArt.tile(c, tileRect, if (down) ChannelArt.pressedFace(t, face) else face, t, dp,
                highlight = if (down || on) 1f else 0f)
            val fg = if (on) t.accent else t.text
            if (icon != null) {
                channelIconStroke(stroke, fg, dp)
                icon.draw(c, width / 2f, height / 2f, minOf(9f * dp, height * 0.28f), stroke)
                return
            }
            text.color = fg
            text.typeface = Fonts.regular(context)
            var size = minOf(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics), height * 0.36f)
            text.textSize = size
            val w = text.measureText(label)
            if (w > tileRect.width() * 0.84f) { size *= tileRect.width() * 0.84f / w; text.textSize = size }
            c.drawText(label, width / 2f, height / 2f - (text.ascent() + text.descent()) / 2f, text)
        }
    }

    companion object {
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_MS = 60L
    }
}

/** Line icons for the editing panel's cursor pad. */
object EditIcons {
    private fun arrow(c: Canvas, cx: Float, cy: Float, s: Float, p: Paint, dx: Int, dy: Int) {
        val path = android.graphics.Path()
        // shaft along the direction, head at the tip
        val tipX = cx + dx * s
        val tipY = cy + dy * s
        c.drawLine(cx - dx * s, cy - dy * s, tipX, tipY, p)
        val h = s * 0.55f
        // the two barbs: back along the shaft, out to either side
        path.moveTo(tipX - dx * h + dy * h, tipY - dy * h + dx * h)
        path.lineTo(tipX, tipY)
        path.lineTo(tipX - dx * h - dy * h, tipY - dy * h - dx * h)
        c.drawPath(path, p)
    }

    val left = StripToolbar.Icon { c, cx, cy, s, p -> arrow(c, cx, cy, s, p, -1, 0) }
    val right = StripToolbar.Icon { c, cx, cy, s, p -> arrow(c, cx, cy, s, p, 1, 0) }
    val up = StripToolbar.Icon { c, cx, cy, s, p -> arrow(c, cx, cy, s, p, 0, -1) }
    val down = StripToolbar.Icon { c, cx, cy, s, p -> arrow(c, cx, cy, s, p, 0, 1) }

    /** |← : to the start of the line */
    val home = StripToolbar.Icon { c, cx, cy, s, p ->
        arrow(c, cx + s * 0.2f, cy, s * 0.8f, p, -1, 0)
        c.drawLine(cx - s, cy - s * 0.8f, cx - s, cy + s * 0.8f, p)
    }

    /** →| : to the end of the line */
    val end = StripToolbar.Icon { c, cx, cy, s, p ->
        arrow(c, cx - s * 0.2f, cy, s * 0.8f, p, 1, 0)
        c.drawLine(cx + s, cy - s * 0.8f, cx + s, cy + s * 0.8f, p)
    }
}

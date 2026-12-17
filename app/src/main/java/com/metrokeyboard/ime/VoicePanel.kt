package com.metrokeyboard.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.metrokeyboard.ui.Fonts
import com.metrokeyboard.ui.MetroTheme

/**
 * Voice typing, shown in place of the keys like the other panels: what the keyboard is doing
 * ("listening"), an accent stop button framed by a square that grows with the input level, the
 * words heard so far, and a bar with "abc". Tapping anywhere above the bar stops listening (or
 * starts again once it stopped).
 */
@SuppressLint("ViewConstructor")
class VoicePanel(context: Context) : LinearLayout(context) {
    /** the big button (or the panel) was tapped */
    var onButton: (() -> Unit)? = null
    var onBackToLetters: (() -> Unit)? = null

    var panelHeight = 0
        set(v) { field = v; requestLayout() }

    private val dp = resources.displayMetrics.density
    private val stage = Stage()
    private val bar = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val abc = TextView(context)
    private val label = TextView(context)
    private var theme: MetroTheme? = null

    init {
        orientation = VERTICAL
        addView(stage, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, (48 * dp).toInt()))
        val gap = (2 * dp).toInt()
        abc.apply {
            text = "abc"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            contentDescription = "back to the letters"
            setOnClickListener { onBackToLetters?.invoke() }
            setOnTouchListener { v, e -> press(v as TextView, e); false }
        }
        bar.addView(abc, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.5f).apply { setMargins(gap, gap, gap, gap) })
        label.apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding((12 * dp).toInt(), 0, 0, 0)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        bar.addView(label, LayoutParams(0, LayoutParams.MATCH_PARENT, 8.5f))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = if (panelHeight > 0) MeasureSpec.makeMeasureSpec(panelHeight, MeasureSpec.EXACTLY) else heightMeasureSpec
        super.onMeasure(widthMeasureSpec, h)
    }

    fun applyTheme(t: MetroTheme) {
        if (theme == t) return
        theme = t
        setBackgroundColor(t.background)
        abc.setBackgroundColor(t.functionKey)
        abc.setTextColor(t.text)
        abc.typeface = Fonts.regular(context)
        label.setTextColor(t.subText)
        label.typeface = Fonts.regular(context)
        stage.invalidate()
    }

    /** the line in the bar: which model listens */
    fun setModel(name: String) {
        label.text = "voice typing · türkçe · $name"
    }

    /** what the keyboard is doing, in the panel's top line */
    fun setStatus(status: String, listening: Boolean) {
        stage.status = status
        stage.listening = listening
        if (!listening) stage.level = 0f
        stage.contentDescription = if (listening) "stop listening" else "start listening"
        stage.invalidate()
    }

    fun setLevel(level: Float) {
        // rise at once, fall slowly
        stage.level = maxOf(level, stage.level * 0.75f)
        stage.invalidate()
    }

    fun setHeard(text: String) {
        stage.heard = text
        stage.invalidate()
    }

    private fun press(v: TextView, e: MotionEvent) {
        val t = theme ?: return
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { v.setBackgroundColor(t.accent); v.setTextColor(0xFFFFFFFF.toInt()) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.setBackgroundColor(t.functionKey); v.setTextColor(t.text) }
        }
    }

    private inner class Stage : View(context) {
        var status = ""
        var heard = ""
        var listening = false
        var level = 0f
        private var down = false
        private val fill = Paint()
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.SQUARE
            strokeJoin = Paint.Join.MITER
        }
        private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

        init {
            isClickable = true
            isFocusable = false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { down = true; invalidate() }
                MotionEvent.ACTION_UP -> { down = false; invalidate(); performClick() }
                MotionEvent.ACTION_CANCEL -> { down = false; invalidate() }
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            onButton?.invoke()
            return true
        }

        override fun onDraw(c: Canvas) {
            val t = theme ?: return
            val w = width.toFloat()
            val h = height.toFloat()
            val cx = w / 2f
            // the button: a square, a third of the panel high
            val half = minOf(h * 0.17f, 40f * dp)
            val cy = h * 0.52f
            // the level frame around it
            if (listening) {
                stroke.color = t.accent
                stroke.strokeWidth = 2f * dp
                val grow = half * 0.1f + level * half * 0.4f
                c.drawRect(cx - half - grow, cy - half - grow, cx + half + grow, cy + half + grow, stroke)
            }
            fill.color = if (down) t.functionKey else t.accent
            c.drawRect(cx - half, cy - half, cx + half, cy + half, fill)
            stroke.color = 0xFFFFFFFF.toInt()
            stroke.strokeWidth = 2f * dp
            if (listening) {
                // stop: a small filled square
                fill.color = 0xFFFFFFFF.toInt()
                val s = half * 0.32f
                c.drawRect(cx - s, cy - s, cx + s, cy + s, fill)
            } else {
                StripIcons.microphone.draw(c, cx, cy, half * 0.5f, stroke)
            }
            // status above, heard words below
            text.color = t.text
            text.typeface = Fonts.light(context)
            text.textSize = minOf(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 24f, resources.displayMetrics), h * 0.13f)
            c.drawText(status, cx, h * 0.17f - (text.ascent() + text.descent()) / 2f, text)
            if (heard.isNotEmpty()) {
                text.color = t.subText
                text.typeface = Fonts.regular(context)
                text.textSize = minOf(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics), h * 0.09f)
                // the end of what was said is what matters
                val shown = TextUtils.ellipsize(heard, text, w * 0.9f, TextUtils.TruncateAt.START).toString()
                val y = cy + half + (h - cy - half) / 2f
                c.drawText(shown, cx, y - (text.ascent() + text.descent()) / 2f, text)
            }
        }
    }
}

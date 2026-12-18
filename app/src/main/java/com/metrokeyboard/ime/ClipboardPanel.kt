package com.metrokeyboard.ime

import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.metrokeyboard.engine.ClipboardHistory
import com.metrokeyboard.ui.Fonts
import com.metrokeyboard.ui.MetroTheme
import com.metrokeyboard.ui.Skin
import java.io.File

/** The clipboard history, shared by the keyboard and the settings page; kept in app-private storage. */
object ClipStore {
    private var history: ClipboardHistory? = null

    @Synchronized
    fun get(ctx: Context): ClipboardHistory = history ?: ClipboardHistory().also { h ->
        val f = file(ctx)
        if (f.exists()) runCatching { h.deserialize(f.readText()) }
        history = h
    }

    fun save(ctx: Context) {
        val h = get(ctx)
        if (!h.dirty) return
        val text = h.serialize()
        val f = file(ctx)
        Engines.worker.execute { runCatching { f.writeText(text) } }
    }

    /** "remember clipboard history" turned off: only the pinned clips stay */
    fun disable(ctx: Context) {
        get(ctx).clearUnpinned()
        save(ctx)
    }

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "clipboard.txt")
}

/**
 * The clipboard panel, shown in place of the keys like the emoji panel: recent clips as flat tiles
 * (tap pastes, long press offers pin / delete) and a bar with "abc" and "clear".
 */
@SuppressLint("ViewConstructor")
class ClipboardPanel(context: Context, private val history: ClipboardHistory) : LinearLayout(context) {
    var onPaste: ((String) -> Unit)? = null
    var onBackToLetters: (() -> Unit)? = null
    /** the history was edited (pin, delete, clear): save it */
    var onChanged: (() -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val scroll = ScrollView(context)
    private val list = LinearLayout(context).apply { orientation = VERTICAL }
    private val bar = LinearLayout(context).apply { orientation = HORIZONTAL }
    private var theme: MetroTheme? = null
    /** the clip whose pin / delete actions are open */
    private var selected: String? = null
    var panelHeight = 0
        set(v) { field = v; requestLayout() }

    init {
        orientation = VERTICAL
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = OVER_SCROLL_NEVER
        scroll.addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, (48 * dp).toInt()))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = if (panelHeight > 0) MeasureSpec.makeMeasureSpec(panelHeight, MeasureSpec.EXACTLY) else heightMeasureSpec
        super.onMeasure(widthMeasureSpec, h)
    }

    fun applyTheme(t: MetroTheme) {
        if (theme == t) return
        theme = t
        if (visibility == VISIBLE) refresh()
    }

    /** rebuilds the list (also drops clips that expired meanwhile) */
    fun refresh() {
        val t = theme ?: return
        if (Skin.CHANNEL) background = PinstripeDrawable(t, dp) else setBackgroundColor(t.background)
        buildBar(t)
        list.removeAllViews()
        val clips = history.items(System.currentTimeMillis())
        if (selected != null && clips.none { it.text == selected }) selected = null
        if (clips.isEmpty()) {
            list.addView(TextView(context).apply {
                text = "text you copy shows up here"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Fonts.semilight(context)
                setTextColor(t.subText)
                setPadding((16 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt(), 0)
            })
            return
        }
        for (c in clips) list.addView(tile(c, t))
    }

    private fun tile(c: ClipboardHistory.Clip, t: MetroTheme): View {
        val gap = (2 * dp).toInt()
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(t.letterKey)
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { setMargins(gap * 2, gap, gap * 2, gap) }
        }
        // channel: a framed tile inset in the card; the vertical margin moves into the padding so the
        // card takes the same room as the flat one. Pinned or opened clips wear the accent ring.
        val card = if (Skin.CHANNEL) PanelTileDrawable(t, dp, t.letterKey).also {
            it.selected = c.pinned || c.text == selected
            box.background = it
            box.setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            (box.layoutParams as LayoutParams).setMargins(gap * 2, 0, gap * 2, 0)
        } else null
        val body = TextView(context).apply {
            text = c.text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Fonts.regular(context)
            setTextColor(t.text)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        box.addView(body)
        if (c.pinned) box.addView(caption("pinned", t.accent))
        if (c.text == selected) {
            val actions = LinearLayout(context).apply { orientation = HORIZONTAL }
            actions.addView(action(if (c.pinned) "unpin" else "pin", t) {
                history.setPinned(c.text, !c.pinned); selected = null; onChanged?.invoke(); refresh()
            })
            actions.addView(action("delete", t) {
                history.remove(c.text); selected = null; onChanged?.invoke(); refresh()
            })
            box.addView(actions)
        }
        box.setOnClickListener {
            if (selected != null) { selected = null; refresh() } else onPaste?.invoke(c.text)
        }
        box.setOnLongClickListener {
            if (card != null) card.held = false
            else { box.setBackgroundColor(t.letterKey); body.setTextColor(t.text) }
            selected = if (selected == c.text) null else c.text
            refresh()
            true
        }
        box.setOnTouchListener { v, e ->
            if (card != null) when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> card.held = true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> card.held = false
            } else when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.setBackgroundColor(t.accent); body.setTextColor(0xFFFFFFFF.toInt()) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.setBackgroundColor(t.letterKey); body.setTextColor(t.text) }
            }
            false
        }
        return box
    }

    private fun caption(s: String, color: Int) = TextView(context).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Fonts.semibold(context)
        setTextColor(color)
        setPadding(0, (4 * dp).toInt(), 0, 0)
    }

    private fun action(label: String, t: MetroTheme, onClick: () -> Unit) = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = Fonts.semibold(context)
        setTextColor(t.accent)
        setPadding(0, (10 * dp).toInt(), (24 * dp).toInt(), (2 * dp).toInt())
        setOnClickListener { onClick() }
        if (Skin.CHANNEL) {
            // a small borderless-shadow tile on the card, about as tall as the metro text action
            setTextColor(t.text)
            background = PanelTileDrawable(t, dp, t.functionKey, insetX = 2f * dp, insetY = 2f * dp, shadowed = false)
            setPadding((16 * dp).toInt(), (6 * dp).toInt(), (16 * dp).toInt(), (6 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                .apply { setMargins(0, (2 * dp).toInt(), (6 * dp).toInt(), 0) }
        }
    }

    private fun buildBar(t: MetroTheme) {
        bar.removeAllViews()
        val gap = (2 * dp).toInt()
        fun cell(label: String, weight: Float, functional: Boolean, onClick: (() -> Unit)?): TextView =
            TextView(context).apply {
                text = label
                gravity = if (onClick == null) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Fonts.regular(context)
                setTextColor(if (onClick == null) t.subText else t.text)
                if (onClick != null && Skin.CHANNEL) {
                    val tileBg = PanelTileDrawable(t, dp, if (functional) t.functionKey else t.letterKey)
                    background = tileBg
                    setOnClickListener { onClick() }
                    setOnTouchListener { _, e ->
                        when (e.actionMasked) {
                            MotionEvent.ACTION_DOWN -> tileBg.held = true
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> tileBg.held = false
                        }
                        false
                    }
                } else if (onClick != null) {
                    setBackgroundColor(if (functional) t.functionKey else t.letterKey)
                    setOnClickListener { onClick() }
                    setOnTouchListener { v, e ->
                        when (e.actionMasked) {
                            MotionEvent.ACTION_DOWN -> v.setBackgroundColor(t.accent)
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.setBackgroundColor(if (functional) t.functionKey else t.letterKey)
                        }
                        false
                    }
                } else setPadding((12 * dp).toInt(), 0, 0, 0)
                bar.addView(this, LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply { setMargins(gap, gap, gap, gap) })
            }
        cell("abc", 1.5f, true) { onBackToLetters?.invoke() }
        cell("clipboard", 7f, false, null)
        cell("clear", 1.5f, true) {
            history.clearUnpinned(); selected = null; onChanged?.invoke(); refresh()
        }
    }
}

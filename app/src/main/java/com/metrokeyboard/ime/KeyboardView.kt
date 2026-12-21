package com.metrokeyboard.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View
import com.metrokeyboard.engine.ShiftState
import com.metrokeyboard.keyboard.KeyDef
import com.metrokeyboard.keyboard.KeyType
import com.metrokeyboard.keyboard.KeyboardGeometry
import com.metrokeyboard.keyboard.LayoutDef
import com.metrokeyboard.keyboard.PlacedKey
import com.metrokeyboard.ui.ChannelArt
import com.metrokeyboard.ui.Fonts
import com.metrokeyboard.ui.MetroTheme
import com.metrokeyboard.ui.Skin
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class EnterIcon { ENTER, SEARCH, GO, SEND, NEXT, DONE }

/**
 * The Metro keyboard surface: flat rectangular keys with hairline gaps, accent-coloured press
 * feedback, a WP-style accent popup on long press and the Word Flow trace.
 *
 * In the channel look ([Skin.CHANNEL]) the same keys are drawn as rounded tiles on a pinstriped
 * field, held keys get the accent pointer ring, and the row with the space bar sits on the curved
 * bar with round buttons at its ends (see the `channel*` functions and [ChannelArt]).
 */
class KeyboardView(context: Context) : View(context) {

    interface Actions {
        fun onKey(key: KeyDef)
        fun onPopupText(text: String)
        fun onGesture(xs: FloatArray, ys: FloatArray, count: Int)
        fun onSpaceSwipe(direction: Int)
        /** the space bar was held: the caret lifts and follows the finger sideways until [onCursorModeEnd] */
        fun onCursorModeStart()
        /** the finger moved the caret by [steps] characters (negative: left) */
        fun onCursorMove(steps: Int)
        fun onCursorModeEnd()
        /** the globe key was held: the list of keyboards */
        fun onKeyboardPicker()
        fun onKeyDownFeedback(key: KeyDef)
    }

    var actions: Actions? = null
    /** draws the popups that may extend above the keyboard (over the suggestion strip) */
    var overlay: View? = null

    private val dp = resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())

    var theme: MetroTheme = MetroTheme.create(true, 0xFF0050EF.toInt())
        set(v) { if (field != v) { field = v; resetLights(); invalidateAll() } }
    var locale: Locale = Locale.US
    var shift: ShiftState = ShiftState.OFF
        set(v) { if (field != v) { field = v; invalidate() } }
    var enterIcon: EnterIcon = EnterIcon.ENTER
        set(v) { if (field != v) { field = v; invalidate() } }
    var gestureEnabled = true
    var previewEnabled = true
    /** enter in the accent, backspace red, and pressed keys lighting their neighbours; off: plain grey keys as on Windows 10 Mobile */
    var colorKeys = true
        set(v) { if (field != v) { field = v; resetLights(); fades.clear(); invalidateAll() } }
    /** incognito field: a small InPrivate mark on the space bar */
    var incognito = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var rowHeightDp = 54f
        set(v) { if (field != v) { field = v; requestLayout() } }

    var layoutDef: LayoutDef? = null
        set(v) {
            if (v == field && geometry != null) return   // same keys: no re-layout on every field focus
            field = v
            cancelAll()
            geometry = null
            requestLayout()
            rebuildGeometry()
            invalidateAll()
        }

    var geometry: KeyboardGeometry? = null
        private set
    /** called whenever the pixel geometry changes (the gesture decoder needs it) */
    var onGeometry: ((KeyboardGeometry) -> Unit)? = null

    private val gapX get() = 4f * dp
    private val gapY get() = 4f * dp
    private val padX get() = gapX / 2f
    private val padTop get() = gapY / 2f
    private val padBottom get() = gapY / 2f

    // ------------------------------------------------------------------ paints

    private val keyPaint = Paint()
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
        strokeJoin = Paint.Join.MITER
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glowPaint = Paint()
    private val rimPaint = Paint().apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val path = Path()

    // ------------------------------------------------------------------ touch state

    private class Pointer(val id: Int, val key: PlacedKey, val downX: Float, val downY: Float, val downTime: Long) {
        var current: PlacedKey = key
        var gesture = false
        var consumed = false       // already handled (rolled over by a second finger, popup, repeat ...)
        var repeating = false
        var spaceSwipeDone = false
        var cursorMode = false     // space held: the finger drags the caret
        var cursorX = 0f           // x the finger was at on the last move
        var cursorT = 0L           // and when
        var cursorAcc = 0f         // caret steps owed but not yet taken (fractions carry over)
        val xs = FloatArray(MAX_POINTS)
        val ys = FloatArray(MAX_POINTS)
        val ts = LongArray(MAX_POINTS)
        var n = 0
    }

    /** true while a held space bar is dragging the caret */
    private var cursorMode = false
    private fun setCursorMode(on: Boolean) { if (cursorMode != on) { cursorMode = on; invalidate() } }

    private val pointers = SparseArray<Pointer>()
    private val pressed = HashSet<PlacedKey>()
    private var previewKey: PlacedKey? = null
    private var popup: Popup? = null
    private var trail: Pointer? = null
    private var trailFadeStart = 0L

    private class Popup(val key: PlacedKey, val items: List<String>, val pointerId: Int) {
        val cells = ArrayList<RectF>()
        /** the highlighted cell, -1 for none */
        var selected = 0
        val opened = SystemClock.uptimeMillis()
        /** the finger went into the popup or along it: lifting it there picks */
        var moved = false
        /** lifted without choosing: the popup stays open for a tap, the keyboard dimmed under it */
        var sticky = false
        /** the finger tapping a sticky popup */
        var tapId = -1
        /** the letter lit while a sticky popup waits */
        var restSel = 0
    }

    /** a popup fading out after a pick or a dismissal */
    private var closingPopup: Popup? = null
    private var closingStart = 0L

    // ------------------------------------------------------------------ measuring

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val rows = layoutDef?.rows?.size ?: 4
        val h = (rows * rowHeightDp * dp + padTop + padBottom).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        rebuildGeometry()
    }

    private fun rebuildGeometry() {
        val l = layoutDef ?: return
        if (width == 0) return
        val gw = width - 2 * padX
        val gh = l.rows.size * rowHeightDp * dp
        val g = KeyboardGeometry(l, gw, gh, gapX, gapY)
        geometry = g
        resetLights()
        onGeometry?.invoke(g)
    }

    private fun invalidateAll() {
        invalidate()
        overlay?.invalidate()
    }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(canvas: Canvas) {
        if (Skin.CHANNEL) { channelDraw(canvas); return }
        val t = theme
        canvas.drawColor(t.background)
        val g = geometry ?: return
        canvas.save()
        canvas.translate(padX, padTop)
        // faces first, then the light that falls on them, then labels and icons on top
        for (k in g.keys) drawFace(canvas, k, t)
        val statics = staticLights ?: buildStaticLights(g, t).also { staticLights = it }
        for (ls in statics) drawLight(canvas, ls, 1f)
        if (colorKeys && drawFades(canvas, g, t)) postInvalidateOnAnimation()
        for (k in g.keys) drawKey(canvas, k, t)
        canvas.restore()
    }

    // ------------------------------------------------------------------ colour keys and their light

    /**
     * The keys with a colour of their own, by what they do: enter is the accent (the field's action),
     * backspace red. null: an ordinary key.
     */
    private fun keyColor(d: KeyDef, t: MetroTheme): Int? = if (!colorKeys) null else when (d.type) {
        KeyType.ENTER -> t.accent
        KeyType.BACKSPACE -> COLOR_DELETE
        else -> null
    }

    private fun isColorKey(d: KeyDef) = keyColor(d, theme) != null

    /** a coloured face: white label, no light falls on it */
    private fun isLit(k: PlacedKey) =
        k in pressed || isColorKey(k.def) || (k.def.type == KeyType.SHIFT && shift != ShiftState.OFF)

    /** lit for now only (held down, shift on): its light fades in and out */
    private fun isLitForNow(k: PlacedKey) = !isColorKey(k.def) && isLit(k)

    /**
     * The light one key throws on the keys around it. The brightness falls off with the distance from
     * the source's rectangle, not from a point: the plane around the source is cut into four edge bands
     * (linear gradients) and four corners (radial gradients), so a key beside any part of the source's
     * edge is lit as much as one facing its middle. Each region has a soft wash and a brighter rim shader.
     */
    private class LightSource {
        val regions = Array(8) { RectF() }
        val fills = arrayOfNulls<Shader>(8)
        val rims = arrayOfNulls<Shader>(8)
        val receivers = ArrayList<PlacedKey>()
    }

    /** lights of the colour keys; rebuilt when the geometry or theme changes */
    private var staticLights: List<LightSource>? = null
    /** lights of the keys lit for now, built when first needed */
    private val transientLights = HashMap<PlacedKey, LightSource>()

    private class Fade { var level = 0f; var target = 0f; var lastT = 0L }
    private val fades = HashMap<PlacedKey, Fade>()

    private fun resetLights() {
        staticLights = null
        transientLights.clear()
        fades.clear()
    }

    private fun buildStaticLights(g: KeyboardGeometry, t: MetroTheme): List<LightSource> =
        g.keys.mapNotNull { k -> keyColor(k.def, t)?.let { buildLight(k, it, g, t) } }

    private fun buildLight(src: PlacedKey, color: Int, g: KeyboardGeometry, t: MetroTheme): LightSource {
        val ls = LightSource()
        val reach = GLOW_REACH * src.height
        val rimReach = reach * 0.85f
        val l = src.left; val tp = src.top; val r = src.right; val b = src.bottom
        val fillA = if (t.dark) 0x58 else 0x3C
        val rimA = if (t.dark) 0xE6 else 0xB4
        val fillC = intArrayOf(withAlpha(color, fillA), withAlpha(color, fillA / 3), withAlpha(color, 0))
        val fillP = floatArrayOf(0f, 0.4f, 1f)
        val rimC = intArrayOf(withAlpha(color, rimA), withAlpha(color, rimA / 3), withAlpha(color, 0))
        val rimP = floatArrayOf(0f, 0.5f, 1f)
        val clamp = Shader.TileMode.CLAMP
        // (region, gradient origin, outward direction) for the 4 bands; the corners are radial
        fun band(i: Int, region: RectF, x0: Float, y0: Float, ux: Float, uy: Float) {
            ls.regions[i].set(region)
            ls.fills[i] = LinearGradient(x0, y0, x0 + ux * reach, y0 + uy * reach, fillC, fillP, clamp)
            ls.rims[i] = LinearGradient(x0, y0, x0 + ux * rimReach, y0 + uy * rimReach, rimC, rimP, clamp)
        }
        fun corner(i: Int, region: RectF, cx: Float, cy: Float) {
            ls.regions[i].set(region)
            ls.fills[i] = RadialGradient(cx, cy, reach, fillC, fillP, clamp)
            ls.rims[i] = RadialGradient(cx, cy, rimReach, rimC, rimP, clamp)
        }
        band(0, RectF(l, tp - reach, r, tp), l, tp, 0f, -1f)
        band(1, RectF(l, b, r, b + reach), l, b, 0f, 1f)
        band(2, RectF(l - reach, tp, l, b), l, tp, -1f, 0f)
        band(3, RectF(r, tp, r + reach, b), r, tp, 1f, 0f)
        corner(4, RectF(l - reach, tp - reach, l, tp), l, tp)
        corner(5, RectF(r, tp - reach, r + reach, tp), r, tp)
        corner(6, RectF(l - reach, b, l, b + reach), l, b)
        corner(7, RectF(r, b, r + reach, b + reach), r, b)
        val area = RectF(l - reach, tp - reach, r + reach, b + reach)
        for (k in g.keys) {
            if (k === src || isColorKey(k.def)) continue
            if (RectF.intersects(area, RectF(k.left, k.top, k.right, k.bottom))) ls.receivers += k
        }
        return ls
    }

    private val keyRect = RectF()
    private val partRect = RectF()
    private val rimRects = Array(4) { RectF() }

    private fun drawLight(c: Canvas, ls: LightSource, level: Float) {
        val a = (255 * level).toInt().coerceIn(0, 255)
        if (a == 0) return
        val rw = 1.25f * dp
        for (k in ls.receivers) {
            if (isLit(k)) continue
            keyRect.set(k.left, k.top, k.right, k.bottom)
            rimRects[0].set(k.left, k.top, k.right, k.top + rw)
            rimRects[1].set(k.left, k.bottom - rw, k.right, k.bottom)
            rimRects[2].set(k.left, k.top + rw, k.left + rw, k.bottom - rw)
            rimRects[3].set(k.right - rw, k.top + rw, k.right, k.bottom - rw)
            for (i in 0 until 8) {
                val region = ls.regions[i]
                if (!partRect.setIntersect(region, keyRect)) continue
                glowPaint.shader = ls.fills[i]
                glowPaint.alpha = a
                c.drawRect(partRect, glowPaint)
                rimPaint.shader = ls.rims[i]
                rimPaint.alpha = a
                for (rr in rimRects) if (partRect.setIntersect(region, rr)) c.drawRect(partRect, rimPaint)
            }
        }
    }

    /**
     * Light of the keys lit for now, faded in when they light up and out when they go dark.
     * Returns whether a fade is still running (another frame is needed).
     */
    private fun drawFades(c: Canvas, g: KeyboardGeometry, t: MetroTheme): Boolean {
        val now = SystemClock.uptimeMillis()
        for (k in pressed) if (isLitForNow(k)) fades.getOrPut(k) { Fade().also { it.lastT = now } }
        if (shift != ShiftState.OFF) for (k in g.keys) {
            if (k.def.type == KeyType.SHIFT) fades.getOrPut(k) { Fade().also { it.lastT = now } }
        }
        var running = false
        val iter = fades.entries.iterator()
        while (iter.hasNext()) {
            val (k, f) = iter.next()
            val target = if (isLitForNow(k)) 1f else 0f
            if (stepFade(f, target, now)) running = true
            if (f.level <= 0f && target == 0f) { iter.remove(); continue }
            val ls = transientLights.getOrPut(k) { buildLight(k, t.accent, g, t) }
            // ease in-out, so the light neither snaps on nor cuts off
            val e = f.level * f.level * (3f - 2f * f.level)
            drawLight(c, ls, e)
        }
        return running
    }

    /**
     * Moves [f] toward [target]: up quickly; once the key goes dark its light stays a while
     * ([GLOW_HOLD_MS]), like a trace of the touch, then dies away. Returns whether it is still changing.
     */
    private fun stepFade(f: Fade, target: Float, now: Long): Boolean {
        if (target != f.target) {
            f.target = target
            f.lastT = if (target == 0f) now + GLOW_HOLD_MS else now
        }
        if (now < f.lastT) return true   // still holding after the release
        val dt = (now - f.lastT).toFloat()
        f.lastT = now
        f.level = if (f.level < target) min(target, f.level + dt / FADE_IN_MS)
                  else max(target, f.level - dt / FADE_OUT_MS)
        return f.level != target
    }

    private fun withAlpha(color: Int, a: Int) = (color and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

    /** a held colour key goes a shade lighter (dark theme) or darker (light theme) */
    private fun pressedShade(color: Int, t: MetroTheme): Int =
        mix(color, if (t.dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt(), 0.22f)

    /** [color] moved the fraction [f] of the way to [to], opaque */
    private fun mix(color: Int, to: Int, f: Float): Int {
        fun ch(shift: Int) = (((color shr shift) and 0xFF) * (1 - f) + ((to shr shift) and 0xFF) * f).toInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun keyFace(k: PlacedKey, t: MetroTheme): Int {
        val own = keyColor(k.def, t)
        return when {
            own != null -> if (k in pressed) pressedShade(own, t) else own
            k in pressed -> t.accent
            k.def.type == KeyType.SHIFT && shift != ShiftState.OFF -> t.accent
            k.def.isFunctional -> t.functionKey
            else -> t.letterKey
        }
    }

    private fun drawFace(c: Canvas, k: PlacedKey, t: MetroTheme) {
        keyPaint.color = keyFace(k, t)
        rect.set(k.left, k.top, k.right, k.bottom)
        c.drawRect(rect, keyPaint)
    }

    private fun drawKey(c: Canvas, k: PlacedKey, t: MetroTheme) {
        val onAccent = isLit(k)
        val fg = if (onAccent) 0xFFFFFFFF.toInt() else t.text
        val cx = k.centerX
        val cy = k.centerY
        val h = k.height
        when (k.def.type) {
            KeyType.SHIFT -> drawShift(c, cx, cy, h, fg)
            KeyType.BACKSPACE -> drawBackspace(c, cx, cy, h, fg)
            KeyType.ENTER -> drawEnter(c, cx, cy, h, fg)
            KeyType.EMOJI -> drawSmiley(c, cx, cy, h, fg)
            KeyType.GLOBE -> drawGlobe(c, cx, cy, h, fg)
            KeyType.SPACE -> {
                val sub = if (!onAccent) t.subText else fg
                if (cursorMode) {
                    drawLabel(c, CURSOR_LABEL, cx, cy, h * 0.34f, fg, Fonts.regular(context))
                } else if (k.def.label.isNotEmpty()) {
                    drawLabel(c, k.def.label, cx, cy, h * 0.27f, sub, Fonts.regular(context))
                }
                if (incognito) drawIncognito(c, k.right - h * 0.42f, cy, h, sub)
            }
            KeyType.T9 -> {
                // letters large in the middle, the digit small in the corner
                val sub = if (!onAccent) t.subText else fg
                val letters = if (shift != ShiftState.OFF) k.def.label.uppercase(locale) else k.def.label
                drawLabel(c, letters, cx, cy + h * 0.04f, h * 0.32f, fg, Fonts.regular(context))
                textPaint.textAlign = Paint.Align.LEFT
                drawLabel(c, k.def.output, k.left + h * 0.12f, k.top + h * 0.2f, h * 0.2f, sub, Fonts.regular(context))
                textPaint.textAlign = Paint.Align.CENTER
            }
            else -> {
                val label = labelFor(k.def)
                val single = label.length == 1
                val size = if (single) h * 0.40f else h * 0.27f
                drawLabel(c, label, cx, cy, size, fg, Fonts.regular(context))
                // Windows 10 Mobile's three dots: hold the key for the other keyboards
                if (k.def.type == KeyType.SYMBOLS || k.def.type == KeyType.ALPHA) {
                    drawLabel(c, MORE_DOTS, k.left + h * 0.2f, k.top + h * 0.12f, h * 0.24f, if (onAccent) fg else t.subText, Fonts.regular(context))
                }
            }
        }
    }

    private fun labelFor(d: KeyDef): String =
        if (d.isLetter && shift != ShiftState.OFF) d.label.uppercase(locale) else d.label

    private fun drawLabel(c: Canvas, s: String, cx: Float, cy: Float, size: Float, color: Int, tf: android.graphics.Typeface) {
        textPaint.typeface = tf
        textPaint.textSize = size
        textPaint.color = color
        // centre on the x-height so lowercase letters sit where Segoe put them
        val fm = textPaint.fontMetrics
        val y = cy - (fm.ascent + fm.descent) / 2f
        c.drawText(s, cx, y, textPaint)
    }

    private fun icon(color: Int) = iconPaint.apply {
        this.color = color
        strokeWidth = 1.5f * dp
        style = Paint.Style.STROKE
        if (Skin.CHANNEL) {
            // softer, console-like strokes
            strokeWidth = 2f * dp
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    }

    private fun drawShift(c: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        val s = h * 0.18f
        val p = icon(color)
        path.reset()
        // hollow up-arrow, Segoe UI Symbol style
        path.moveTo(cx, cy - s)
        path.lineTo(cx + s, cy)
        path.lineTo(cx + s * 0.45f, cy)
        path.lineTo(cx + s * 0.45f, cy + s)
        path.lineTo(cx - s * 0.45f, cy + s)
        path.lineTo(cx - s * 0.45f, cy)
        path.lineTo(cx - s, cy)
        path.close()
        if (shift != ShiftState.OFF) {
            p.style = Paint.Style.FILL_AND_STROKE
        }
        c.drawPath(path, p)
        if (shift == ShiftState.LOCKED) {
            p.style = Paint.Style.STROKE
            c.drawLine(cx - s * 0.7f, cy + s * 1.45f, cx + s * 0.7f, cy + s * 1.45f, p)
        }
    }

    private fun drawBackspace(c: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        val s = h * 0.15f
        val p = icon(color)
        path.reset()
        val l = cx - s * 1.7f
        val r = cx + s * 1.4f
        path.moveTo(l, cy)
        path.lineTo(l + s, cy - s)
        path.lineTo(r, cy - s)
        path.lineTo(r, cy + s)
        path.lineTo(l + s, cy + s)
        path.close()
        c.drawPath(path, p)
        val xc = (l + s + r) / 2f
        val x = s * 0.45f
        c.drawLine(xc - x, cy - x, xc + x, cy + x, p)
        c.drawLine(xc - x, cy + x, xc + x, cy - x, p)
    }

    private fun drawEnter(c: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        val s = h * 0.17f
        val p = icon(color)
        when (enterIcon) {
            EnterIcon.SEARCH -> {
                c.drawCircle(cx + s * 0.25f, cy - s * 0.25f, s * 0.7f, p)
                c.drawLine(cx - s * 0.25f, cy + s * 0.25f, cx - s, cy + s, p)
            }
            EnterIcon.GO, EnterIcon.NEXT -> {
                c.drawLine(cx - s, cy, cx + s, cy, p)
                c.drawLine(cx + s, cy, cx + s * 0.4f, cy - s * 0.6f, p)
                c.drawLine(cx + s, cy, cx + s * 0.4f, cy + s * 0.6f, p)
            }
            else -> {
                // ↵
                c.drawLine(cx + s, cy - s, cx + s, cy + s * 0.3f, p)
                c.drawLine(cx + s, cy + s * 0.3f, cx - s, cy + s * 0.3f, p)
                c.drawLine(cx - s, cy + s * 0.3f, cx - s * 0.45f, cy - s * 0.25f, p)
                c.drawLine(cx - s, cy + s * 0.3f, cx - s * 0.45f, cy + s * 0.85f, p)
            }
        }
    }

    private fun drawSmiley(c: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        val r = h * 0.17f
        val p = icon(color)
        c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.FILL
        c.drawCircle(cx - r * 0.35f, cy - r * 0.25f, dp * 1.3f, p)
        c.drawCircle(cx + r * 0.35f, cy - r * 0.25f, dp * 1.3f, p)
        p.style = Paint.Style.STROKE
        rect.set(cx - r * 0.5f, cy - r * 0.3f, cx + r * 0.5f, cy + r * 0.5f)
        c.drawArc(rect, 20f, 140f, false, p)
    }

    /** the keyboard switch key: a globe (circle, meridian and equator) */
    private fun drawGlobe(c: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        val r = h * 0.17f
        val p = icon(color)
        c.drawCircle(cx, cy, r, p)
        c.drawLine(cx - r, cy, cx + r, cy, p)
        rect.set(cx - r * 0.5f, cy - r, cx + r * 0.5f, cy + r)
        c.drawOval(rect, p)
        c.drawLine(cx, cy - r, cx, cy + r, p)
    }

    /** InPrivate mark: a hat over a pair of glasses */
    private fun drawIncognito(c: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        val s = h * 0.13f
        val p = icon(color)
        p.strokeWidth = (if (Skin.CHANNEL) 1.6f else 1.2f) * dp
        // brim and crown
        c.drawLine(cx - s * 1.3f, cy - s * 0.15f, cx + s * 1.3f, cy - s * 0.15f, p)
        p.style = Paint.Style.FILL
        path.reset()
        path.moveTo(cx - s * 0.85f, cy - s * 0.15f)
        path.lineTo(cx - s * 0.6f, cy - s * 1.1f)
        path.lineTo(cx + s * 0.6f, cy - s * 1.1f)
        path.lineTo(cx + s * 0.85f, cy - s * 0.15f)
        path.close()
        c.drawPath(path, p)
        p.style = Paint.Style.STROKE
        // glasses
        c.drawCircle(cx - s * 0.6f, cy + s * 0.65f, s * 0.42f, p)
        c.drawCircle(cx + s * 0.6f, cy + s * 0.65f, s * 0.42f, p)
        c.drawLine(cx - s * 0.18f, cy + s * 0.6f, cx + s * 0.18f, cy + s * 0.6f, p)
    }

    /** Drawn by the overlay, in this view's coordinate space. */
    /** [dimFrom]: how far above this view the keyboard's area begins (the suggestion bar's top), px */
    fun drawOverlay(c: Canvas, dimFrom: Float = height * 4f) {
        val t = theme
        c.save()
        c.translate(padX, padTop)
        drawTrail(c, t)
        previewKey?.let { drawPreview(c, it, t) }
        drawPopupLayer(c, t, -dimFrom - padTop)
        c.restore()
    }

    /**
     * The accent popup as Windows Phone had it: the rest of the keyboard sinks into shadow while the
     * popup opens out to the right from the held key; it fades away once used.
     */
    private fun drawPopupLayer(c: Canvas, t: MetroTheme, dimTop: Float) {
        val open = popup
        val shown = open ?: closingPopup ?: return
        val now = SystemClock.uptimeMillis()
        val k = if (open != null) ((now - open.opened) / POPUP_OPEN_MS).coerceIn(0f, 1f) else 1f
        val fade = if (open != null) 1f else 1f - ((now - closingStart) / POPUP_CLOSE_MS).coerceIn(0f, 1f)
        val dim = (if (t.dark) POPUP_DIM_DARK else POPUP_DIM_LIGHT) * min(1f, k * 1.6f) * fade
        keyPaint.color = ((255 * dim).toInt() shl 24)
        // the keyboard and its suggestion bar sink back; the app above them doesn't
        c.drawRect(-padX, dimTop, width.toFloat(), height.toFloat(), keyPaint)
        if (Skin.CHANNEL) { if (open != null) channelPopup(c, shown, t) }
        else drawPopup(c, shown, t, k, fade)
        if (open == null && fade <= 0f) closingPopup = null
        else if (k < 1f || open == null) overlay?.postInvalidateOnAnimation()
    }

    private fun drawPreview(c: Canvas, k: PlacedKey, t: MetroTheme) {
        if (Skin.CHANNEL) { channelPreview(c, k, t); return }
        previewRect(k, previewBox)
        // a hairline frame in the keyboard's background colour, like the gaps between the keys
        val frame = PREVIEW_FRAME_DP * dp
        rect.set(previewBox.left - frame, previewBox.top - frame, previewBox.right + frame, previewBox.bottom + frame)
        keyPaint.color = t.background
        c.drawRect(rect, keyPaint)
        rect.set(previewBox)
        keyPaint.color = t.accent
        c.drawRect(rect, keyPaint)
        drawLabel(c, labelFor(k.def), rect.centerX(), rect.centerY(), k.height * 0.55f, 0xFFFFFFFF.toInt(), Fonts.regular(context))
    }

    private val previewBox = RectF()
    private val popFrame = RectF()
    private val popStart = RectF()
    private val popCell = RectF()

    /** where the key preview of [k] stands: a little bigger than the key, just above it */
    private fun previewRect(k: PlacedKey, out: RectF) {
        val w = k.width * 1.3f
        val h = k.height * 1.15f
        val left = (k.centerX - w / 2f).coerceIn(-padX, (geometry?.width ?: width.toFloat()) + padX - w)
        val bottom = k.top - gapY
        out.set(left, bottom - h, left + w, bottom)
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    private fun ease(x: Float): Float { val u = 1f - x.coerceIn(0f, 1f); return 1f - u * u * u }

    /**
     * Windows 10 Mobile's accent letters: the held key's preview stays where it is, in the accent,
     * and the other letters slide out from behind it, one after another, each a tile of its own in
     * the preview's size and frame. [open] 0..1 as it opens, [fade] 1..0 as it goes.
     */
    private fun drawPopup(c: Canvas, p: Popup, t: MetroTheme, open: Float, fade: Float) {
        val n = p.cells.size
        val first = p.cells.first()
        previewRect(p.key, previewBox)
        val frame = PREVIEW_FRAME_DP * dp
        // the held letter: from the preview's size to its own (the same, unless the row is crowded)
        val e0 = ease(open * 1.4f)
        popFrame.set(
            lerp(previewBox.left, first.left, e0), lerp(previewBox.top, first.top, e0),
            lerp(previewBox.right, first.right, e0), lerp(previewBox.bottom, first.bottom, e0),
        )
        val stagger = if (n > 1) 0.5f / (n - 1) else 0f
        // last first, so each slides out from under the ones before it
        for (i in n - 1 downTo 0) {
            val cell = p.cells[i]
            val a: Float
            if (i == 0) {
                popCell.set(popFrame)
                a = fade
            } else {
                val e = ease((open - stagger * i) / 0.5f)
                if (e <= 0f) continue
                val x = lerp(popFrame.left, cell.left, e)
                val y = lerp(popFrame.top, cell.top, e)
                popCell.set(x, y, x + cell.width(), y + cell.height())
                a = fade * min(1f, e * 2.5f)
            }
            // a frame in the keyboard's background colour round every tile, like the preview's
            keyPaint.color = alpha(t.background, a)
            rect.set(popCell.left - frame, popCell.top - frame, popCell.right + frame, popCell.bottom + frame)
            c.drawRect(rect, keyPaint)
            val sel = i == p.selected
            keyPaint.color = alpha(if (sel) t.accent else t.letterKey, a)
            c.drawRect(popCell, keyPaint)
            val label = p.items[i].let { if (shift != ShiftState.OFF && p.key.def.isLetter) it.uppercase(locale) else it }
            val size = if (label.length == 1) p.key.height * 0.55f else p.key.height * 0.3f
            drawLabel(c, label, popCell.centerX(), popCell.centerY(), size, alpha(if (sel) 0xFFFFFFFF.toInt() else t.text, a), Fonts.regular(context))
        }
    }

    private fun alpha(color: Int, a: Float): Int =
        (color and 0x00FFFFFF) or (((color ushr 24) * a).toInt().coerceIn(0, 255) shl 24)

    private fun drawTrail(c: Canvas, t: MetroTheme) {
        val tr = trail ?: return
        if (tr.n < 2) return
        val now = SystemClock.uptimeMillis()
        val fadeOut = if (trailFadeStart > 0) ((now - trailFadeStart) / TRAIL_FADE_MS.toFloat()).coerceIn(0f, 1f) else 0f
        if (fadeOut >= 1f) { trail = null; return }
        if (Skin.CHANNEL) { channelTrail(c, tr, t, fadeOut); return }
        trailPaint.color = t.accent
        val base = 7f * dp
        val latest = tr.ts[tr.n - 1]
        for (i in 1 until tr.n) {
            // the tail thins and fades out, like Word Flow's ink
            val age = (latest - tr.ts[i]).toFloat()
            val life = (1f - age / TRAIL_LIFE_MS).coerceIn(0f, 1f) * (1f - fadeOut)
            if (life <= 0f) continue
            trailPaint.alpha = (255 * life).toInt()
            trailPaint.strokeWidth = base * (0.35f + 0.65f * life)
            c.drawLine(tr.xs[i - 1], tr.ys[i - 1], tr.xs[i], tr.ys[i], trailPaint)
        }
        overlay?.postInvalidateOnAnimation()
    }

    // ------------------------------------------------------------------ the channel look

    private val channelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tileRect = RectF()
    private val popBounds = RectF()

    /** the curved bar under the row with the space bar, worked out once per geometry */
    private var barGeom: KeyboardGeometry? = null
    private var barRow = -1
    private var barFirst: PlacedKey? = null
    private var barLast: PlacedKey? = null
    private var barRad = 0f
    private var barHigh = 0f
    private var barLow = 0f
    private var barBottom = 0f
    private val barOut = Path()
    private val barEdge = Path()

    private fun channelDraw(c: Canvas) {
        val t = theme
        ChannelArt.pinstripe(c, 0f, 0f, width.toFloat(), height.toFloat(), t, dp)
        val g = geometry ?: return
        c.save()
        c.translate(padX, padTop)
        val running = channelFades(g)
        val bar = channelBar(g)
        if (bar) ChannelArt.bar(c, barOut, barEdge, barHigh, barBottom, t, dp)
        for (k in g.keys) channelKey(c, k, t, bar)
        c.restore()
        if (running) postInvalidateOnAnimation()
    }

    /** held down, or shift while on: the key wears the pointer ring */
    private fun channelLit(k: PlacedKey) =
        k in pressed || (k.def.type == KeyType.SHIFT && shift != ShiftState.OFF)

    /**
     * Steps the ring of every lit key in and out (the metro fades, without the light they throw).
     * Returns whether a fade is still running.
     */
    private fun channelFades(g: KeyboardGeometry): Boolean {
        val now = SystemClock.uptimeMillis()
        for (k in pressed) fades.getOrPut(k) { Fade().also { it.lastT = now } }
        if (shift != ShiftState.OFF) for (k in g.keys) {
            if (k.def.type == KeyType.SHIFT) fades.getOrPut(k) { Fade().also { it.lastT = now } }
        }
        var running = false
        val iter = fades.entries.iterator()
        while (iter.hasNext()) {
            val (k, f) = iter.next()
            val target = if (channelLit(k)) 1f else 0f
            if (stepFade(f, target, now)) running = true
            if (f.level <= 0f && target == 0f) { iter.remove(); continue }
        }
        return running
    }

    /** the eased ring level of [k], 0..1 */
    private fun channelLevel(k: PlacedKey): Float {
        val l = fades[k]?.level ?: return 0f
        return l * l * (3f - 2f * l)
    }

    /**
     * Whether the layout's last row holds the space bar (and a key on each side of it): that row sits
     * on the bar, its first and last keys as round buttons on the raised ends, the rest in the dip.
     */
    private fun channelBar(g: KeyboardGeometry): Boolean {
        if (barGeom === g) return barRow >= 0
        barGeom = g
        barRow = -1
        barFirst = null
        barLast = null
        val last = g.layout.rows.lastIndex
        val row = g.keys.filter { it.row == last }
        if (row.size < 3 || row.none { it.def.type == KeyType.SPACE }) return false
        val first = row.first()
        val end = row.last()
        if (first.def.type == KeyType.SPACE || end.def.type == KeyType.SPACE) return false
        val ins = TILE_INSET_DP * dp
        val rowTop = last * g.rowHeight
        barRow = last
        barFirst = first
        barLast = end
        // one size for both buttons; a narrow end key may let its button reach a little into the gaps
        barRad = min(
            min(first.height, end.height) / 2f - 2f * dp,
            min(first.width, end.width) / 2f + 1.5f * dp,
        )
        barHigh = rowTop + 0.5f * dp
        barLow = rowTop + max(5f * dp, g.rowHeight * 0.17f)
        barBottom = g.height + padBottom
        val dipLeft = row[1].left + ins
        val dipRight = row[row.size - 2].right - ins
        // the edge leaves the high ground behind each button and reaches the dip at the first tile
        val slope = min(min(dipLeft - first.centerX, end.centerX - dipRight), barRad * 1.6f).coerceAtLeast(2f * dp)
        ChannelArt.barPath(barOut, barEdge, -padX, g.width + padX, barHigh, barLow, barBottom, dipLeft, dipRight, slope)
        return true
    }

    private fun channelKey(c: Canvas, k: PlacedKey, t: MetroTheme, bar: Boolean) {
        val level = channelLevel(k)
        if (bar && (k === barFirst || k === barLast)) {
            val cx = k.centerX
            val cy = k.centerY
            ChannelArt.roundButton(c, cx, cy, barRad, t, dp, k in pressed)
            if (level > 0f) {
                // the pointer halo around the whole button
                channelPaint.style = Paint.Style.STROKE
                channelPaint.shader = null
                channelPaint.color = ChannelArt.withAlpha(t.accent, (64 * level).toInt())
                channelPaint.strokeWidth = 5f * dp
                c.drawCircle(cx, cy, barRad + 1.5f * dp, channelPaint)
                channelPaint.color = ChannelArt.withAlpha(t.accent, (255 * level).toInt())
                channelPaint.strokeWidth = 2.4f * dp
                c.drawCircle(cx, cy, barRad + 0.6f * dp, channelPaint)
            }
            channelLabel(c, k, t, cx, cy, k.height, barRad * 1.35f)
            return
        }
        val ins = TILE_INSET_DP * dp
        tileRect.set(k.left + ins, k.top + ins, k.right - ins, k.bottom - ins)
        if (bar && k.row == barRow) tileRect.top = max(tileRect.top, barLow + DIP_MARGIN_DP * dp)
        val base = if (k.def.isFunctional) t.functionKey else t.letterKey
        val face = if (level > 0f) ChannelArt.mix(base, ChannelArt.pressedFace(t, base), level) else base
        ChannelArt.tile(c, tileRect, face, t, dp, highlight = level)
        channelLabel(c, k, t, tileRect.centerX(), tileRect.centerY(), k.height, tileRect.width() - 6f * dp)
    }

    /** a key's label or icon at (cx, cy); [h] sizes it as the key height does, text fits in [maxW] */
    private fun channelLabel(c: Canvas, k: PlacedKey, t: MetroTheme, cx: Float, cy: Float, h: Float, maxW: Float) {
        val fg = t.text
        when (k.def.type) {
            KeyType.SHIFT -> drawShift(c, cx, cy, h, if (shift != ShiftState.OFF) t.accent else fg)
            KeyType.BACKSPACE -> drawBackspace(c, cx, cy, h, CHANNEL_DELETE)
            KeyType.ENTER -> drawEnter(c, cx, cy, h, t.accent)
            KeyType.EMOJI -> drawSmiley(c, cx, cy, h, fg)
            KeyType.GLOBE -> drawGlobe(c, cx, cy, h, fg)
            KeyType.SPACE -> {
                if (cursorMode) channelText(c, CURSOR_LABEL, cx, cy, h * 0.32f, maxW, t.accent)
                else if (k.def.label.isNotEmpty()) channelText(c, k.def.label, cx, cy, h * 0.25f, maxW, t.subText)
                if (incognito) drawIncognito(c, k.right - h * 0.42f, cy, h, t.subText)
            }
            KeyType.T9 -> {
                val letters = if (shift != ShiftState.OFF) k.def.label.uppercase(locale) else k.def.label
                channelText(c, letters, cx, cy + h * 0.04f, h * 0.30f, maxW, fg)
                textPaint.textAlign = Paint.Align.LEFT
                drawLabel(c, k.def.output, k.left + h * 0.14f, k.top + h * 0.22f, h * 0.19f, t.subText, Fonts.regular(context))
                textPaint.textAlign = Paint.Align.CENTER
            }
            else -> {
                val label = labelFor(k.def)
                val size = if (label.length == 1) h * 0.38f else h * 0.25f
                channelText(c, label, cx, cy, size, maxW, fg)
            }
        }
    }

    /** a centred label, shrunk to fit [maxW] */
    private fun channelText(c: Canvas, s: String, cx: Float, cy: Float, size: Float, maxW: Float, color: Int) {
        val tf = Fonts.regular(context)
        textPaint.typeface = tf
        textPaint.textSize = size
        val w = textPaint.measureText(s)
        val fit = if (maxW > 0f && w > maxW) size * maxW / w else size
        drawLabel(c, s, cx, cy, fit, color, tf)
    }

    /** the key preview: a tall white tile over the key with a small tail pointing down at it */
    private fun channelPreview(c: Canvas, k: PlacedKey, t: MetroTheme) {
        val w = k.width * 1.3f
        var left = k.centerX - w / 2f
        left = left.coerceIn(-padX, (geometry?.width ?: width.toFloat()) + padX - w)
        val tail = 6f * dp
        val tip = k.top - 1f * dp
        val bottom = tip - tail
        // over the top row the bubble shrinks to the room the overlay has above it (the bar), so its
        // frame and shadow are never cut off by the window's top edge
        val room = bottom + padTop + overlayOffset() - 2f * dp
        val h = min(k.height * 1.25f, max(room, k.height * 0.8f))
        rect.set(left, bottom - h, left + w, bottom)
        val radius = ChannelArt.tileRadius(h, dp)
        val face = t.letterKey
        ChannelArt.tile(c, rect, face, t, dp, radius = radius)
        // the tail: framed sides, its face covering the tile's frame where they join
        val tw = 5f * dp
        // a narrow key (Turkish Q on a small phone) leaves no straight edge: the tail goes to the middle
        val lo = left + radius + tw
        val hi = left + w - radius - tw
        val tx = if (lo <= hi) k.centerX.coerceIn(lo, hi) else left + w / 2f
        path.reset()
        path.moveTo(tx - tw, bottom - 2f * dp)
        path.lineTo(tx, tip)
        path.lineTo(tx + tw, bottom - 2f * dp)
        channelPaint.shader = null
        channelPaint.style = Paint.Style.STROKE
        channelPaint.strokeJoin = Paint.Join.ROUND
        channelPaint.strokeWidth = 2f * dp
        channelPaint.color = ChannelArt.frame(t)
        c.drawPath(path, channelPaint)
        channelPaint.style = Paint.Style.FILL
        channelPaint.color = face
        c.drawPath(path, channelPaint)
        val ink = if (t.dark) t.accent else ChannelArt.mix(t.accent, 0xFF000000.toInt(), 0.15f)
        drawLabel(c, labelFor(k.def), rect.centerX(), rect.centerY(), k.height * 0.55f, ink, Fonts.regular(context))
    }

    private val locSelf = IntArray(2)
    private val locOverlay = IntArray(2)

    /** how far below the overlay's top this view starts, in pixels */
    private fun overlayOffset(): Float {
        val o = overlay ?: return 0f
        getLocationInWindow(locSelf)
        o.getLocationInWindow(locOverlay)
        return (locSelf[1] - locOverlay[1]).toFloat()
    }

    /** the long-press popup: one framed tile, the selected cell a ringed tile inside it */
    private fun channelPopup(c: Canvas, p: Popup, t: MetroTheme) {
        popBounds.set(p.cells.first())
        for (cell in p.cells) popBounds.union(cell)
        val pad = 3f * dp
        rect.set(popBounds.left - pad, popBounds.top - pad, popBounds.right + pad, popBounds.bottom + pad)
        val cellH = p.cells.first().height()
        ChannelArt.tile(c, rect, t.popupBackground, t, dp, radius = ChannelArt.tileRadius(cellH + 2f * pad, dp))
        val inset = 3f * dp
        p.cells.forEachIndexed { i, cell ->
            val sel = i == p.selected
            if (sel) {
                tileRect.set(cell.left + inset, cell.top + inset, cell.right - inset, cell.bottom - inset)
                ChannelArt.tile(c, tileRect, ChannelArt.pressedFace(t, t.letterKey), t, dp, highlight = 1f, shadowed = false)
            }
            val label = p.items[i].let { if (shift != ShiftState.OFF && p.key.def.isLetter) it.uppercase(locale) else it }
            val size = if (label.length == 1) p.key.height * 0.38f else p.key.height * 0.25f
            channelText(c, label, cell.centerX(), cell.centerY(), size, cell.width() - 2f * inset - 4f * dp, t.text)
        }
    }

    /** the Word Flow trace, glossy: an accent stroke with a lighter core */
    private fun channelTrail(c: Canvas, tr: Pointer, t: MetroTheme, fadeOut: Float) {
        val base = 7f * dp
        val latest = tr.ts[tr.n - 1]
        val core = ChannelArt.mix(t.accent, 0xFFFFFFFF.toInt(), 0.7f)
        for (pass in 0..1) {
            trailPaint.color = if (pass == 0) t.accent else core
            val scale = if (pass == 0) 1f else 0.36f
            for (i in 1 until tr.n) {
                val age = (latest - tr.ts[i]).toFloat()
                val life = (1f - age / TRAIL_LIFE_MS).coerceIn(0f, 1f) * (1f - fadeOut)
                if (life <= 0f) continue
                trailPaint.alpha = (255 * life).toInt()
                trailPaint.strokeWidth = base * (0.35f + 0.65f * life) * scale
                c.drawLine(tr.xs[i - 1], tr.ys[i - 1], tr.xs[i], tr.ys[i], trailPaint)
            }
        }
        overlay?.postInvalidateOnAnimation()
    }

    // ------------------------------------------------------------------ touch

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val g = geometry ?: return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = ev.actionIndex
                val id = ev.getPointerId(idx)
                val x = ev.getX(idx) - padX
                val y = ev.getY(idx) - padTop
                // an open popup takes the next tap: on a cell it picks, anywhere else it closes
                val sp = popup
                if (sp != null && sp.sticky) {
                    if (sp.tapId == -1) {
                        val hit = popupCellAt(sp, x, y)
                        if (hit >= 0) {
                            sp.tapId = id
                            sp.selected = hit
                            actions?.onKeyDownFeedback(sp.key.def)
                            overlay?.invalidate()
                        } else closePopup()
                    }
                    return true
                }
                // rolling: a new finger finishes the keys still held by other fingers
                for (i in 0 until pointers.size()) {
                    val p = pointers.valueAt(i)
                    if (!p.gesture && !p.consumed && popup?.pointerId != p.id) {
                        release(p, fire = true)
                    }
                }
                if (trail != null && pointers.size() > 0) return true
                val k = g.keyAt(x, y) ?: return true
                val p = Pointer(id, k, x, y, ev.eventTime)
                addPoint(p, x, y, ev.eventTime)
                pointers.put(id, p)
                press(k)
                actions?.onKeyDownFeedback(k.def)
                if (k.def.type == KeyType.CHAR && previewEnabled && k.def.label.length == 1) showPreview(k)
                scheduleLongPress(p)
            }
            MotionEvent.ACTION_MOVE -> {
                val sp = popup
                if (sp != null && sp.sticky) {
                    val i = if (sp.tapId >= 0) ev.findPointerIndex(sp.tapId) else -1
                    if (i >= 0) {
                        val hit = popupCellAt(sp, ev.getX(i) - padX, ev.getY(i) - padTop)
                        val sel = if (hit >= 0) hit else sp.restSel
                        if (sel != sp.selected) { sp.selected = sel; overlay?.invalidate() }
                    }
                    return true
                }
                for (i in 0 until ev.pointerCount) {
                    val p = pointers[ev.getPointerId(i)] ?: continue
                    // historical points make a smooth trace
                    for (h in 0 until ev.historySize) {
                        onMove(p, ev.getHistoricalX(i, h) - padX, ev.getHistoricalY(i, h) - padTop, ev.getHistoricalEventTime(h), g)
                    }
                    onMove(p, ev.getX(i) - padX, ev.getY(i) - padTop, ev.eventTime, g)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = ev.getPointerId(ev.actionIndex)
                val sp = popup
                if (sp != null && sp.sticky) {
                    if (id == sp.tapId) {
                        val hit = popupCellAt(sp, ev.getX(ev.actionIndex) - padX, ev.getY(ev.actionIndex) - padTop)
                        if (hit >= 0) commitPopup(sp, hit)
                        else { sp.tapId = -1; sp.selected = sp.restSel; overlay?.invalidate() }
                    }
                    return true
                }
                val p = pointers[id] ?: return true
                pointers.remove(id)
                onUp(p, ev.getX(ev.actionIndex) - padX, ev.getY(ev.actionIndex) - padTop)
            }
            MotionEvent.ACTION_CANCEL -> cancelAll()
        }
        return true
    }

    private fun addPoint(p: Pointer, x: Float, y: Float, t: Long) {
        if (p.n >= MAX_POINTS) return
        p.xs[p.n] = x; p.ys[p.n] = y; p.ts[p.n] = t
        p.n++
    }

    private fun onMove(p: Pointer, x: Float, y: Float, t: Long, g: KeyboardGeometry) {
        val pop = popup
        if (pop != null && pop.pointerId == p.id) {
            updatePopupSelection(pop, x, y)
            if (pop.selected != 0 || y < pop.key.top) pop.moved = true
            return
        }
        if (p.cursorMode) {
            // slow, it steps a letter at a time; quick, it covers words: the faster the finger,
            // the further each millimetre takes the caret
            val dx = x - p.cursorX
            val dt = (t - p.cursorT).coerceAtLeast(1L)
            p.cursorX = x
            p.cursorT = t
            val speed = abs(dx) / dt / dp           // dp per millisecond
            val gain = 1f + ((speed - CURSOR_FAST_FROM) * CURSOR_GAIN).coerceIn(0f, CURSOR_MAX_GAIN)
            p.cursorAcc += dx / (g.unit * CURSOR_STEP) * gain
            val n = p.cursorAcc.toInt()
            if (n != 0) {
                p.cursorAcc -= n
                actions?.onCursorMove(n)
            }
            return
        }
        if (p.consumed) return
        addPoint(p, x, y, t)
        if (p.gesture) {
            overlay?.invalidate()
            return
        }
        val moved = hypot(x - p.downX, y - p.downY)
        if (gestureEnabled && p.key.def.isLetter && pointers.size() == 1 && moved > g.unit * GESTURE_START) {
            p.gesture = true
            cancelKeyLongPress()
            hidePreview()
            unpress(p.key)
            trail = p
            trailFadeStart = 0L
            overlay?.invalidate()
            return
        }
        if (p.key.def.type == KeyType.SPACE && !p.spaceSwipeDone && abs(x - p.downX) > g.unit * 1.5f && abs(y - p.downY) < g.rowHeight) {
            p.spaceSwipeDone = true
            p.consumed = true
            cancelKeyLongPress()
            unpress(p.current)
            actions?.onSpaceSwipe(if (x > p.downX) 1 else -1)
            return
        }
        // without Word Flow the finger may slide to another key
        val k = g.keyAt(x, y) ?: return
        if (k !== p.current && !(gestureEnabled && p.key.def.isLetter)) {
            unpress(p.current)
            p.current = k
            press(k)
            cancelKeyLongPress()
            if (k.def.type == KeyType.CHAR && previewEnabled && k.def.label.length == 1) showPreview(k) else hidePreview()
            scheduleLongPress(p)
        }
    }

    private fun onUp(p: Pointer, x: Float, y: Float) {
        cancelKeyLongPress()
        if (p.cursorMode) { endCursorMode(p); return }
        val pop = popup
        if (pop != null && pop.pointerId == p.id) {
            updatePopupSelection(pop, x, y)
            unpress(p.current)
            hidePreview()
            if (!pop.moved && !Skin.CHANNEL) {
                // let go where it opened: it stays, waiting for a tap, the held letter still lit
                pop.sticky = true
                pop.restSel = pop.selected.coerceAtLeast(0)
                pop.selected = pop.restSel
                overlay?.invalidate()
                // the room above the keyboard now takes touches too
                overlay?.requestLayout()
                return
            }
            if (pop.selected >= 0) commitPopup(pop, pop.selected) else closePopup()
            return
        }
        if (p.gesture) {
            trailFadeStart = SystemClock.uptimeMillis()
            overlay?.invalidate()
            actions?.onGesture(p.xs.copyOf(p.n), p.ys.copyOf(p.n), p.n)
            return
        }
        release(p, fire = !p.consumed)
    }

    private fun release(p: Pointer, fire: Boolean) {
        val k = p.current
        unpress(k)
        if (previewKey === k) handler.postDelayed(hidePreviewRunnable, 60)
        if (p.repeating) stopRepeat()
        val wasConsumed = p.consumed
        p.consumed = true
        if (fire && !wasConsumed) actions?.onKey(k.def)
    }

    private fun endCursorMode(p: Pointer) {
        p.cursorMode = false
        unpress(p.current)
        setCursorMode(false)
        actions?.onCursorModeEnd()
    }

    private fun cancelAll() {
        val wasSticky = popup?.sticky == true
        for (i in 0 until pointers.size()) {
            val p = pointers.valueAt(i)
            if (p.cursorMode) endCursorMode(p)
        }
        cancelKeyLongPress()
        stopRepeat()
        pointers.clear()
        pressed.clear()
        popup = null
        closingPopup = null
        previewKey = null
        trail = null
        if (wasSticky) overlay?.requestLayout()
        invalidateAll()
    }

    private fun press(k: PlacedKey) { pressed += k; invalidate() }
    private fun unpress(k: PlacedKey) { if (pressed.remove(k)) invalidate() }

    private val hidePreviewRunnable = Runnable { hidePreview() }
    private fun showPreview(k: PlacedKey) {
        handler.removeCallbacks(hidePreviewRunnable)
        previewKey = k
        overlay?.invalidate()
    }
    private fun hidePreview() {
        handler.removeCallbacks(hidePreviewRunnable)
        if (previewKey != null) { previewKey = null; overlay?.invalidate() }
    }

    // ------------------------------------------------------------------ long press / repeat

    private var longPressPointer: Pointer? = null
    private val longPressRunnable = Runnable { onLongPress() }

    private fun scheduleLongPress(p: Pointer) {
        handler.removeCallbacks(longPressRunnable)
        longPressPointer = p
        val delay = if (p.current.def.type == KeyType.BACKSPACE) REPEAT_START_MS else LONG_PRESS_MS
        handler.postDelayed(longPressRunnable, delay)
    }

    private fun cancelKeyLongPress() {
        handler.removeCallbacks(longPressRunnable)
        longPressPointer = null
    }

    private fun onLongPress() {
        val p = longPressPointer ?: return
        if (p.consumed || p.gesture) return
        val k = p.current
        when {
            k.def.type == KeyType.BACKSPACE -> {
                p.repeating = true
                p.consumed = true
                repeatCount = 0
                repeatKey = k.def
                actions?.onKey(k.def)
                handler.postDelayed(repeatRunnable, REPEAT_MS)
            }
            // the mode key's three dots: held, it lists the phone's keyboards
            k.def.type == KeyType.GLOBE || k.def.type == KeyType.SYMBOLS || k.def.type == KeyType.ALPHA -> {
                p.consumed = true
                unpress(k)
                actions?.onKeyboardPicker()
            }
            k.def.type == KeyType.SPACE -> {
                // the caret lifts: the held space bar now drags it left and right
                p.consumed = true
                p.cursorMode = true
                p.cursorX = if (p.n > 0) p.xs[p.n - 1] else p.downX
                p.cursorT = SystemClock.uptimeMillis()
                p.cursorAcc = 0f
                setCursorMode(true)
                actions?.onCursorModeStart()
            }
            k.def.popup.isNotEmpty() -> openPopup(p, k)
            k.def.type == KeyType.SHIFT -> {
                // long press on shift = caps lock, like double tap
                p.consumed = true
                actions?.onKey(KeyDef(KeyType.SHIFT, "lock"))
            }
        }
    }

    private var repeatCount = 0
    private var repeatKey: KeyDef? = null
    private val repeatRunnable = object : Runnable {
        override fun run() {
            val k = repeatKey ?: return
            actions?.onKey(k)
            repeatCount++
            handler.postDelayed(this, if (repeatCount > 20) REPEAT_FAST_MS else REPEAT_MS)
        }
    }

    private fun stopRepeat() {
        handler.removeCallbacks(repeatRunnable)
        repeatKey = null
    }

    private fun openPopup(p: Pointer, k: PlacedKey) {
        val g = geometry ?: return
        val items = ArrayList<String>()
        items += k.def.output
        for (s in k.def.popup) if (s !in items) items += s
        val pop = Popup(k, items, p.id)
        // every letter gets a tile the size of the key preview, side by side with one frame between
        previewRect(k, previewBox)
        val frame = PREVIEW_FRAME_DP * dp
        val ch = previewBox.height()
        val cw = previewBox.width().let { if (items.any { it.length > 2 }) it * 1.4f else it }
        // on a split keyboard they stay over the key's own half when they fit there
        val n = items.size
        val (sideL, sideR) = g.sideBounds(k).let { if (it.second - it.first >= n * (cw + frame)) it else -padX to g.width + padX }
        val cx = k.centerX
        // The held letter stays where its preview stood and the others run out to the right of it,
        // or to the left when there's more room there; what doesn't fit goes on a row above.
        val pitch0 = cw + frame
        val roomRight = sideR - (cx - cw / 2f) + frame
        val roomLeft = cx + cw / 2f - sideL + frame
        val fitRight = max(1, (roomRight / pitch0).toInt())
        val fitLeft = max(1, (roomLeft / pitch0).toInt())
        val leftward = fitRight < n && fitLeft > fitRight
        val perRow = min(n, if (leftward) fitLeft else fitRight)
        val pitch = cw + frame
        val firstLeft = (cx - cw / 2f).coerceIn(sideL, sideR - cw)
        val bottom = previewBox.bottom
        for (i in items.indices) {
            val r = i / perRow
            val col = i % perRow
            val x = if (leftward) firstLeft - col * pitch else firstLeft + col * pitch
            // further rows stack upward
            val top = bottom - ch - r * (ch + frame)
            pop.cells += RectF(x, top, x + cw, top + ch)
        }
        pop.selected = 0
        p.consumed = true
        hidePreview()
        popup = pop
        overlay?.invalidate()
    }

    /** an accent popup stays open waiting for a tap (the overlay then passes touches here) */
    fun popupWaitsForTap(): Boolean = popup?.sticky == true

    /** the cell of a sticky popup under ([x], [y]), with a little room around it; -1 for none */
    private fun popupCellAt(pop: Popup, x: Float, y: Float): Int {
        val sx = gapX
        val sy = 6f * dp
        return pop.cells.indexOfFirst { x >= it.left - sx && x <= it.right + sx && y >= it.top - sy && y <= it.bottom + sy }
    }

    private fun commitPopup(pop: Popup, index: Int) {
        val s = pop.items[index]
        closePopup()
        actions?.onPopupText(if (shift != ShiftState.OFF && pop.key.def.isLetter) s.uppercase(locale) else s)
    }

    private fun closePopup() {
        val pop = popup ?: return
        popup = null
        if (pop.sticky) overlay?.requestLayout()
        closingPopup = pop
        closingStart = SystemClock.uptimeMillis()
        overlay?.postInvalidateOnAnimation()
    }

    private fun updatePopupSelection(pop: Popup, x: Float, y: Float) {
        // the finger stays near the key: pick the column under it, rows by height
        var best = -1
        var bestD = Float.MAX_VALUE
        val farBelow = y > pop.key.bottom + pop.key.height * 1.2f
        if (!farBelow) {
            pop.cells.forEachIndexed { i, c ->
                val cy = if (y > c.bottom) c.centerY() + (y - c.bottom) * 0.1f else y
                val dx = if (x < c.left) c.left - x else if (x > c.right) x - c.right else 0f
                val dy = if (pop.cells.size > 1 && pop.cells.any { it.top != c.top }) abs(cy - c.centerY()) else 0f
                val d = dx + dy * 0.5f
                if (d < bestD) { bestD = d; best = i }
            }
        }
        if (best != pop.selected) {
            pop.selected = best
            overlay?.invalidate()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        // the keyboard went away: a popup left open doesn't come back with it
        if (visibility != VISIBLE && (popup != null || closingPopup != null)) cancelAll()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelAll()
    }

    companion object {
        /** thickness of the background-coloured frame around the key preview */
        const val PREVIEW_FRAME_DP = 2.5f
        const val MAX_POINTS = 1024
        /** how far a key's light reaches, in key heights */
        const val GLOW_REACH = 0.95f
        /** a held key's light: quick to come up, slower to die away */
        const val FADE_IN_MS = 90f
        const val FADE_OUT_MS = 450f
        /** after the key is let go its light stays this long before it starts to fade */
        const val GLOW_HOLD_MS = 350L
        /** Windows Phone red: the delete key */
        const val COLOR_DELETE = 0xFFE51400.toInt()
        const val GESTURE_START = 0.6f
        const val LONG_PRESS_MS = 380L
        /** the caret moves one character per this many key units of slow finger travel */
        const val CURSOR_STEP = 0.22f
        /** above this finger speed (dp/ms) the caret speeds up, by this much per dp/ms, up to this many times */
        const val CURSOR_FAST_FROM = 0.15f
        const val CURSOR_GAIN = 3f
        const val CURSOR_MAX_GAIN = 6f
        /** the accent popup: how long it takes to open out and to fade away, and how dark the keys go under it */
        const val POPUP_OPEN_MS = 230f
        const val POPUP_CLOSE_MS = 120f
        const val POPUP_DIM_DARK = 0.55f
        const val POPUP_DIM_LIGHT = 0.35f
        const val MORE_DOTS = "\u2026"
        const val CURSOR_LABEL = "\u2039     \u203A"
        const val REPEAT_START_MS = 400L
        const val REPEAT_MS = 70L
        const val REPEAT_FAST_MS = 35L
        const val TRAIL_LIFE_MS = 450f
        const val TRAIL_FADE_MS = 220L
        /** channel look: how far a tile sits inside its key, and below the bar's dip */
        const val TILE_INSET_DP = 1.5f
        const val DIP_MARGIN_DP = 2.5f
        /** channel look: the backspace icon, a soft red */
        const val CHANNEL_DELETE = 0xFFE0565B.toInt()
    }
}

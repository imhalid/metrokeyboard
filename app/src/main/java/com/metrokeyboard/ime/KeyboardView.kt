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
import com.metrokeyboard.ui.Fonts
import com.metrokeyboard.ui.MetroTheme
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class EnterIcon { ENTER, SEARCH, GO, SEND, NEXT, DONE }

/**
 * The Metro keyboard surface: flat rectangular keys with hairline gaps, accent-coloured press
 * feedback, a WP-style accent popup on long press and the Word Flow trace.
 */
class KeyboardView(context: Context) : View(context) {

    interface Actions {
        fun onKey(key: KeyDef)
        fun onPopupText(text: String)
        fun onGesture(xs: FloatArray, ys: FloatArray, count: Int)
        fun onSpaceSwipe(direction: Int)
        fun onSpaceLongPress()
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
        val xs = FloatArray(MAX_POINTS)
        val ys = FloatArray(MAX_POINTS)
        val ts = LongArray(MAX_POINTS)
        var n = 0
    }

    private val pointers = SparseArray<Pointer>()
    private val pressed = HashSet<PlacedKey>()
    private var previewKey: PlacedKey? = null
    private var popup: Popup? = null
    private var trail: Pointer? = null
    private var trailFadeStart = 0L

    private class Popup(val key: PlacedKey, val items: List<String>, val pointerId: Int) {
        val cells = ArrayList<RectF>()
        var selected = 0
    }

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
        val t = theme
        canvas.drawColor(t.background)
        val g = geometry ?: return
        canvas.save()
        canvas.translate(padX, padTop)
        // faces first, then the light that falls on them, then labels and icons on top
        for (k in g.keys) drawFace(canvas, k, t)
        val statics = staticLights ?: buildStaticLights(g, t).also { staticLights = it }
        for (ls in statics) drawLight(canvas, ls, 1f)
        if (drawFades(canvas, g, t)) postInvalidateOnAnimation()
        for (k in g.keys) drawKey(canvas, k, t)
        canvas.restore()
    }

    // ------------------------------------------------------------------ colour keys and their light

    /**
     * The keys with a colour of their own, by what they do: enter is the accent (the field's action),
     * backspace red. null: an ordinary key.
     */
    private fun keyColor(d: KeyDef, t: MetroTheme): Int? = when (d.type) {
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
            if (target != f.target) { f.target = target; f.lastT = now }
            val dt = (now - f.lastT).toFloat()
            f.lastT = now
            f.level = if (f.level < target) min(target, f.level + dt / FADE_IN_MS)
                      else max(target, f.level - dt / FADE_OUT_MS)
            if (f.level <= 0f && target == 0f) { iter.remove(); continue }
            if (f.level != target) running = true
            val ls = transientLights.getOrPut(k) { buildLight(k, t.accent, g, t) }
            // ease in-out, so the light neither snaps on nor cuts off
            val e = f.level * f.level * (3f - 2f * f.level)
            drawLight(c, ls, e)
        }
        return running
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
            KeyType.SPACE -> {
                val sub = if (!onAccent) t.subText else fg
                if (k.def.label.isNotEmpty()) {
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

    /** InPrivate mark: a hat over a pair of glasses */
    private fun drawIncognito(c: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        val s = h * 0.13f
        val p = icon(color)
        p.strokeWidth = 1.2f * dp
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
    fun drawOverlay(c: Canvas) {
        val t = theme
        c.save()
        c.translate(padX, padTop)
        drawTrail(c, t)
        previewKey?.let { drawPreview(c, it, t) }
        popup?.let { drawPopup(c, it, t) }
        c.restore()
    }

    private fun drawPreview(c: Canvas, k: PlacedKey, t: MetroTheme) {
        val w = k.width * 1.3f
        val h = k.height * 1.15f
        var left = k.centerX - w / 2f
        left = left.coerceIn(-padX, (geometry?.width ?: width.toFloat()) + padX - w)
        val bottom = k.top - gapY
        // a hairline frame in the keyboard's background colour, like the gaps between the keys
        val frame = PREVIEW_FRAME_DP * dp
        rect.set(left - frame, bottom - h - frame, left + w + frame, bottom + frame)
        keyPaint.color = t.background
        c.drawRect(rect, keyPaint)
        rect.set(left, bottom - h, left + w, bottom)
        keyPaint.color = t.accent
        c.drawRect(rect, keyPaint)
        drawLabel(c, labelFor(k.def), rect.centerX(), rect.centerY(), k.height * 0.55f, 0xFFFFFFFF.toInt(), Fonts.regular(context))
    }

    private fun drawPopup(c: Canvas, p: Popup, t: MetroTheme) {
        keyPaint.color = t.popupBorder
        val bounds = RectF(p.cells.first())
        for (cell in p.cells) bounds.union(cell)
        rect.set(bounds.left - dp, bounds.top - dp, bounds.right + dp, bounds.bottom + dp)
        c.drawRect(rect, keyPaint)
        keyPaint.color = t.popupBackground
        c.drawRect(bounds, keyPaint)
        p.cells.forEachIndexed { i, cell ->
            val sel = i == p.selected
            if (sel) {
                keyPaint.color = t.accent
                c.drawRect(cell, keyPaint)
            }
            val label = p.items[i].let { if (shift != ShiftState.OFF && p.key.def.isLetter) it.uppercase(locale) else it }
            val size = if (label.length == 1) p.key.height * 0.40f else p.key.height * 0.27f
            drawLabel(c, label, cell.centerX(), cell.centerY(), size, if (sel) 0xFFFFFFFF.toInt() else t.text, Fonts.regular(context))
        }
    }

    private fun drawTrail(c: Canvas, t: MetroTheme) {
        val tr = trail ?: return
        if (tr.n < 2) return
        val now = SystemClock.uptimeMillis()
        val fadeOut = if (trailFadeStart > 0) ((now - trailFadeStart) / TRAIL_FADE_MS.toFloat()).coerceIn(0f, 1f) else 0f
        if (fadeOut >= 1f) { trail = null; return }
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
        val pop = popup
        if (pop != null && pop.pointerId == p.id) {
            updatePopupSelection(pop, x, y)
            val sel = pop.selected
            popup = null
            unpress(p.current)
            hidePreview()
            overlay?.invalidate()
            if (sel >= 0) {
                val s = pop.items[sel]
                actions?.onPopupText(if (shift != ShiftState.OFF && pop.key.def.isLetter) s.uppercase(locale) else s)
            }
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

    private fun cancelAll() {
        cancelKeyLongPress()
        stopRepeat()
        pointers.clear()
        pressed.clear()
        popup = null
        previewKey = null
        trail = null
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
            k.def.type == KeyType.SPACE -> {
                p.consumed = true
                unpress(k)
                actions?.onSpaceLongPress()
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
        val cw = max(k.width, g.unit - gapX).let { if (items.any { it.length > 2 }) it * 1.6f else it }
        val ch = k.height
        val perRow = max(1, min(items.size, ((g.width) / cw).toInt()))
        val rows = (items.size + perRow - 1) / perRow
        val total = perRow * cw
        // on a split keyboard the popup stays over the key's own half when it fits there
        val (sideL, sideR) = g.sideBounds(k).let { if (it.second - it.first >= total) it else 0f to g.width }
        var left = k.centerX - cw / 2f
        if (left + total > sideR) left = sideR - total
        if (left < sideL) left = sideL
        val bottom = k.top - gapY
        for (i in items.indices) {
            val r = i / perRow
            val col = i % perRow
            val top = bottom - (rows - r) * ch
            pop.cells += RectF(left + col * cw, top, left + (col + 1) * cw, top + ch)
        }
        pop.selected = 0
        p.consumed = true
        hidePreview()
        popup = pop
        overlay?.invalidate()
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
        const val FADE_OUT_MS = 320f
        /** Windows Phone red: the delete key */
        const val COLOR_DELETE = 0xFFE51400.toInt()
        const val GESTURE_START = 0.6f
        const val LONG_PRESS_MS = 380L
        const val REPEAT_START_MS = 400L
        const val REPEAT_MS = 70L
        const val REPEAT_FAST_MS = 35L
        const val TRAIL_LIFE_MS = 450f
        const val TRAIL_FADE_MS = 220L
    }
}

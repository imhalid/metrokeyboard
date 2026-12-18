package com.metrokeyboard.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader

/**
 * The drawing vocabulary of the channel look (Skin.CHANNEL), shared by the keyboard, its bars,
 * panels and the settings screens so they read as one system:
 *
 * - a **pinstriped field**: the background, fine horizontal lines on silver white;
 * - **tiles**: rounded rectangles with a grey hairline frame, a white inner bevel and a soft drop
 *   shadow; a highlighted tile gets the thick accent ring a pointer gets on a console menu;
 * - **round buttons**: a bevelled silver disc with an accent ring, for the keys at the bar's ends;
 * - the **bar**: a silver band whose top edge rises at both ends and dips in the middle,
 *   traced by a thin accent line.
 *
 * Every size is in pixels; callers pass their density as [dp]. Nothing here is used by the metro look.
 */
object ChannelArt {

    // ------------------------------------------------------------------ colours

    /** the hairline frame of a tile */
    fun frame(t: MetroTheme): Int = if (t.dark) 0xFF54585D.toInt() else 0xFFC4C7CB.toInt()
    /** the soft shadow under tiles and the bar's edge */
    fun shadow(t: MetroTheme): Int = if (t.dark) 0x66000000 else 0x1F000000
    /** the bevel: a lighter line just inside a tile's frame */
    fun bevel(t: MetroTheme): Int = if (t.dark) 0x1FFFFFFF else 0xFFFFFFFF.toInt()
    /** the bar's band, top and bottom of its gradient */
    fun barTop(t: MetroTheme): Int = if (t.dark) 0xFF35383C.toInt() else 0xFFE9EAEC.toInt()
    fun barBottom(t: MetroTheme): Int = if (t.dark) 0xFF2C2E31.toInt() else 0xFFD8DADD.toInt()
    /** a pressed or selected tile's face: the accent mixed into the key colour */
    fun pressedFace(t: MetroTheme, face: Int): Int = mix(face, t.accent, if (t.dark) 0.30f else 0.16f)

    fun withAlpha(color: Int, a: Int): Int = (color and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

    /** [color] moved the fraction [f] of the way to [to], opaque */
    fun mix(color: Int, to: Int, f: Float): Int {
        fun ch(shift: Int) = (((color shr shift) and 0xFF) * (1 - f) + ((to shr shift) and 0xFF) * f).toInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    // ------------------------------------------------------------------ pinstripes

    private val stripePaint = Paint()
    private var stripeKey = 0L

    /** The pinstriped field over (l, t, r, b): the theme background with fine horizontal lines. */
    fun pinstripe(c: Canvas, l: Float, t: Float, r: Float, b: Float, theme: MetroTheme, dp: Float) {
        val period = maxOf(3, (2.6f * dp).toInt())
        val key = (period.toLong() shl 32) or (theme.background.toLong() and 0xFFFFFFFFL)
        if (key != stripeKey) {
            val bmp = Bitmap.createBitmap(1, period, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(theme.background)
            val line = if (theme.dark) mix(theme.background, 0xFF000000.toInt(), 0.18f)
                       else mix(theme.background, 0xFF9AA0A6.toInt(), 0.16f)
            for (y in 0 until maxOf(1, period / 3)) bmp.setPixel(0, y, line)
            stripePaint.shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            stripeKey = key
        }
        c.drawRect(l, t, r, b, stripePaint)
    }

    // ------------------------------------------------------------------ tiles

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val r2 = RectF()

    /** The corner radius of a tile [h] pixels tall: generous, as on the console menu. */
    fun tileRadius(h: Float, dp: Float): Float = minOf(h * 0.24f, 14f * dp)

    /**
     * A tile in [r] (pixels) with the face colour [face]. [highlight] 0..1 fades in the accent ring
     * (a held key, a selected cell). [shadowed] draws the soft drop shadow (off for tiles on tiles).
     */
    fun tile(
        c: Canvas, r: RectF, face: Int, theme: MetroTheme, dp: Float,
        highlight: Float = 0f, radius: Float = tileRadius(r.height(), dp), shadowed: Boolean = true,
    ) {
        if (shadowed) {
            fill.shader = null
            fill.color = shadow(theme)
            r2.set(r.left, r.top + 1.2f * dp, r.right, r.bottom + 1.2f * dp)
            c.drawRoundRect(r2, radius, radius, fill)
        }
        // frame, then the face inset by the hairline
        fill.color = frame(theme)
        c.drawRoundRect(r, radius, radius, fill)
        val hair = 1f * dp
        r2.set(r.left + hair, r.top + hair, r.right - hair, r.bottom - hair)
        fill.color = face
        c.drawRoundRect(r2, radius - hair, radius - hair, fill)
        // the bevel: a light line just inside the frame, strongest at the top
        stroke.shader = null
        stroke.color = bevel(theme)
        stroke.strokeWidth = 1f * dp
        r2.inset(0.9f * dp, 0.9f * dp)
        c.drawRoundRect(r2, radius - 2f * dp, radius - 2f * dp, stroke)
        if (highlight > 0f) ring(c, r, radius, theme.accent, highlight, dp)
    }

    /** The accent pointer ring around [r]: a thick line just outside the tile and a soft halo. */
    fun ring(c: Canvas, r: RectF, radius: Float, accent: Int, level: Float, dp: Float) {
        val a = (255 * level.coerceIn(0f, 1f)).toInt()
        if (a == 0) return
        stroke.shader = null
        stroke.color = withAlpha(accent, a / 4)
        stroke.strokeWidth = 5f * dp
        r2.set(r); r2.inset(-1.5f * dp, -1.5f * dp)
        c.drawRoundRect(r2, radius + 1.5f * dp, radius + 1.5f * dp, stroke)
        stroke.color = withAlpha(accent, a)
        stroke.strokeWidth = 2.4f * dp
        r2.set(r); r2.inset(-0.6f * dp, -0.6f * dp)
        c.drawRoundRect(r2, radius + 0.6f * dp, radius + 0.6f * dp, stroke)
    }

    // ------------------------------------------------------------------ round buttons

    private val rimLight = LinearGradient(0f, 0f, 0f, 1f, 0xFFF7F8F9.toInt(), 0xFFCDD0D4.toInt(), Shader.TileMode.CLAMP)
    private val rimDark = LinearGradient(0f, 0f, 0f, 1f, 0xFF4A4E53.toInt(), 0xFF2E3134.toInt(), Shader.TileMode.CLAMP)
    private val rimMatrix = android.graphics.Matrix()

    /**
     * A round button of radius [rad] at (cx, cy): a silver bevelled rim, an accent ring and a face.
     * [pressed] tints the face with the accent. The caller draws the label or icon on top.
     */
    fun roundButton(c: Canvas, cx: Float, cy: Float, rad: Float, theme: MetroTheme, dp: Float, pressed: Boolean) {
        fill.shader = null
        fill.color = shadow(theme)
        c.drawCircle(cx, cy + 1.5f * dp, rad, fill)
        // the rim: lit from above; one unit gradient, scaled and moved to the button (no allocation per frame)
        val rim = if (theme.dark) rimDark else rimLight
        rimMatrix.setScale(1f, 2f * rad)
        rimMatrix.postTranslate(0f, cy - rad)
        rim.setLocalMatrix(rimMatrix)
        fill.shader = rim
        c.drawCircle(cx, cy, rad, fill)
        fill.shader = null
        stroke.shader = null
        stroke.color = frame(theme)
        stroke.strokeWidth = 1f * dp
        c.drawCircle(cx, cy, rad - 0.5f * dp, stroke)
        // the face, sunk into the rim, and the accent ring around it
        val face = rad * 0.80f
        val faceColor = if (theme.dark) 0xFF3B3E42.toInt() else 0xFFFBFBFC.toInt()
        fill.color = if (pressed) pressedFace(theme, faceColor) else faceColor
        c.drawCircle(cx, cy, face, fill)
        stroke.color = theme.accent
        stroke.strokeWidth = 2f * dp
        c.drawCircle(cx, cy, face + 1f * dp, stroke)
    }

    // ------------------------------------------------------------------ the bar

    /**
     * The bar's outline: a band from [left] to [right] down to [bottom] whose top edge sits at [high]
     * over both ends and dips to [low] between [dipLeft] and [dipRight]; each slope is [slope] wide
     * and eased, so the edge flows like the console menu's bottom bar. [edge] gets the top edge alone
     * (for the accent line); [out] the closed band.
     */
    fun barPath(
        out: Path, edge: Path?, left: Float, right: Float, high: Float, low: Float, bottom: Float,
        dipLeft: Float, dipRight: Float, slope: Float,
    ) {
        fun top(p: Path) {
            p.moveTo(left, high)
            p.lineTo(dipLeft - slope, high)
            p.cubicTo(dipLeft - slope * 0.45f, high, dipLeft - slope * 0.55f, low, dipLeft, low)
            p.lineTo(dipRight, low)
            p.cubicTo(dipRight + slope * 0.55f, low, dipRight + slope * 0.45f, high, dipRight + slope, high)
            p.lineTo(right, high)
        }
        out.reset()
        top(out)
        out.lineTo(right, bottom)
        out.lineTo(left, bottom)
        out.close()
        if (edge != null) { edge.reset(); top(edge) }
    }

    private var barShaderKey = 0L
    private var barShader: Shader? = null

    /** Fills a bar outlined by [barPath] (band [out], top [edge]) between [top] and [bottom]. */
    fun bar(c: Canvas, out: Path, edge: Path, top: Float, bottom: Float, theme: MetroTheme, dp: Float) {
        val key = (top.toBits().toLong() shl 32) xor bottom.toBits().toLong() xor theme.background.toLong()
        if (key != barShaderKey || barShader == null) {
            barShader = LinearGradient(0f, top, 0f, bottom, barTop(theme), barBottom(theme), Shader.TileMode.CLAMP)
            barShaderKey = key
        }
        // a soft shadow above the edge, the band, a white highlight under the line, the accent line
        stroke.shader = null
        stroke.color = shadow(theme)
        stroke.strokeWidth = 4f * dp
        c.save(); c.translate(0f, -1.5f * dp); c.drawPath(edge, stroke); c.restore()
        fill.shader = barShader
        c.drawPath(out, fill)
        fill.shader = null
        stroke.color = bevel(theme)
        stroke.strokeWidth = 1.5f * dp
        c.save(); c.translate(0f, 2.2f * dp); c.drawPath(edge, stroke); c.restore()
        stroke.color = theme.accent
        stroke.strokeWidth = 2f * dp
        c.drawPath(edge, stroke)
    }
}

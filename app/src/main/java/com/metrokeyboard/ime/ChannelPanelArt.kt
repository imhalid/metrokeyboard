package com.metrokeyboard.ime

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import com.metrokeyboard.ui.ChannelArt
import com.metrokeyboard.ui.MetroTheme

/*
 * The channel look (Skin.CHANNEL) of the in-keyboard panels (emoji, clipboard, editing, voice):
 * backgrounds and tiles as Drawables, so the panels' views keep their layout and listeners and
 * only their paint changes. Never used by the metro look.
 */

/** The pinstriped field as a view background. */
internal class PinstripeDrawable(private val theme: MetroTheme, private val dp: Float) : Drawable() {
    override fun draw(c: Canvas) {
        val b = bounds
        ChannelArt.pinstripe(c, b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), theme, dp)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/**
 * A rounded tile as a view background, inset from the view's edges by [insetX] / [insetY] pixels so
 * the accent ring stays inside the view. Pressed (the view's pressed state, or [held] for views that
 * track their own touches) tints the face and rings it; [selected] rings it alone. With
 * [onlyWhenPressed] nothing is drawn at rest (emoji cells). [capsule] rounds the ends fully.
 */
internal class PanelTileDrawable(
    val theme: MetroTheme,
    private val dp: Float,
    private val face: Int,
    private val insetX: Float = 2f * dp,
    private val insetY: Float = 3f * dp,
    private val shadowed: Boolean = true,
    private val onlyWhenPressed: Boolean = false,
    private val capsule: Boolean = false,
) : Drawable() {
    var held = false
        set(v) { if (field != v) { field = v; invalidateSelf() } }
    var selected = false
        set(v) { if (field != v) { field = v; invalidateSelf() } }
    private var statePressed = false
    private val r = RectF()

    override fun draw(c: Canvas) {
        val pressed = held || statePressed
        if (onlyWhenPressed && !pressed && !selected) return
        r.set(bounds)
        r.inset(insetX, insetY)
        if (r.width() <= 0f || r.height() <= 0f) return
        ChannelArt.tile(
            c, r, if (pressed) ChannelArt.pressedFace(theme, face) else face, theme, dp,
            highlight = if (pressed || selected) 1f else 0f,
            radius = if (capsule) r.height() / 2f else ChannelArt.tileRadius(r.height(), dp),
            shadowed = shadowed,
        )
    }

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val p = android.R.attr.state_pressed in state
        if (p == statePressed) return false
        statePressed = p
        invalidateSelf()
        return true
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Line icons in the channel look: round caps and joins, ~2dp strokes. */
internal fun channelIconStroke(p: Paint, color: Int, dp: Float) {
    p.style = Paint.Style.STROKE
    p.strokeCap = Paint.Cap.ROUND
    p.strokeJoin = Paint.Join.ROUND
    p.strokeWidth = 2f * dp
    p.color = color
}

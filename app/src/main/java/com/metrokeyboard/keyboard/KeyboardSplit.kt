package com.metrokeyboard.keyboard

import kotlin.math.abs

/**
 * Split keyboard for landscape: the letter and symbol layouts become a left and a right half
 * with an empty band in the middle, so each thumb reaches its half.
 *
 * The keyboard is cut, not redrawn: every row keeps its keys, widths and stagger, and the keys
 * right of the cut move over by the gap ([KeyboardGeometry] does the moving). So the halves are
 * the two sides of the usual layout (q w e r t | y u i o p, a s d f g | h j k l, shift z x c v |
 * b n m backspace; Turkish Q q w e r t y | u ı o p ğ ü, a s d f g h | j k l ş i, shift z x c v b |
 * n m ö ç backspace) and the letters keep their places relative to each other:
 *  - Word Flow decodes on the real key centres, so a trace may cross the gap (one finger flowing
 *    over the middle works; lifting one thumb and going on with the other is two traces);
 *  - autocorrect's key distances are measured as if there were no gap ([KeyboardGeometry.keyDistance]),
 *    so its typo model is the same in both orientations;
 *  - the cursor nub stays between its letters (g/v, Turkish g h v b), which all fall in the left
 *    half, near its inner edge, under the left thumb.
 *
 * T9 and the number / phone / date pads stay one block across the full width: their few big keys
 * already sit under both thumbs, and a split 3x4 grid would only cut the digits apart. The emoji,
 * clipboard and editing panels are scrolling lists and grids that use the whole width.
 */
object Split {
    /** the empty band between the halves, as a fraction of the keyboard width */
    const val GAP = 0.3f

    /**
     * How far (in key widths) the key on either side of the gap reaches into it. A touch deeper in
     * the gap types nothing.
     */
    const val HIT_MARGIN = 0.25f

    /** [layout] cut into two halves; layouts that don't split (T9, keypads) come back unchanged. */
    fun apply(layout: LayoutDef): LayoutDef {
        if (!layout.splittable || layout.splitGap > 0f) return layout
        return layout.copy(rows = layout.rows.map { splitRow(it, layout.columns) }, splitGap = GAP)
    }

    /**
     * Cuts a row at the key boundary nearest the middle of the layout (a tie goes to the right,
     * which keeps g with the left hand). A space bar across the middle becomes a space key on
     * each side.
     */
    fun splitRow(row: RowDef, columns: Float): RowDef {
        if (row.keys.size < 2) return row
        val total = row.keys.sumOf { it.width.toDouble() }.toFloat()
        val scale = if (row.stretch) columns / total else 1f
        val mid = columns / 2f
        var x = (columns - total * scale) / 2f
        val lefts = FloatArray(row.keys.size)
        row.keys.forEachIndexed { i, k -> lefts[i] = x; x += k.width * scale }

        val spaceIdx = row.keys.indices.firstOrNull { i ->
            val k = row.keys[i]
            k.type == KeyType.SPACE && lefts[i] < mid - EPS && lefts[i] + k.width * scale > mid + EPS
        }
        if (spaceIdx != null) {
            val space = row.keys[spaceIdx]
            val half = space.copy(width = space.width / 2f)
            val keys = row.keys.subList(0, spaceIdx) + half + half + row.keys.subList(spaceIdx + 1, row.keys.size)
            return row.copy(keys = keys, splitAt = spaceIdx + 1)
        }
        var best = 1
        for (i in 1 until row.keys.size) {
            val d = abs(lefts[i] - mid)
            val bestD = abs(lefts[best] - mid)
            if (d < bestD - EPS || abs(d - bestD) <= EPS) best = i
        }
        return row.copy(splitAt = best)
    }

    private const val EPS = 0.001f
}

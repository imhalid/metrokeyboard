package com.metrokeyboard.keyboard

import kotlin.math.hypot
import kotlin.math.max

/** A key placed in pixel space. [left]..[bottom] is the visible face, the hit area includes half the gap. */
class PlacedKey(
    val def: KeyDef,
    val row: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val hitLeft: Float,
    val hitTop: Float,
    val hitRight: Float,
    val hitBottom: Float,
    /** split keyboard: 0 = left half, 1 = right half; -1 when the keyboard is one block */
    val side: Int = -1,
) {
    val centerX get() = (left + right) / 2f
    val centerY get() = (top + bottom) / 2f
    val width get() = right - left
    val height get() = bottom - top
    fun hit(x: Float, y: Float) = x >= hitLeft && x < hitRight && y >= hitTop && y < hitBottom
    override fun toString() = "Key(${def.type} '${def.label}' @${centerX.toInt()},${centerY.toInt()})"
}

class KeyboardGeometry(
    val layout: LayoutDef,
    val width: Float,
    val height: Float,
    gapX: Float,
    gapY: Float,
) {
    val keys: List<PlacedKey>
    /** the empty band between the halves of a split keyboard, in pixels (0 when not split) */
    val splitGap: Float = width * layout.splitGap
    val isSplit: Boolean get() = splitGap > 0f
    /** width of one key unit (pitch, including the gap) */
    val unit: Float = (width - splitGap) / layout.columns
    val rowHeight: Float = height / layout.rows.size
    /** key centres for every single-character key, used by the proximity model and the gesture decoder */
    private val charCenters = HashMap<Char, PlacedKey>()

    init {
        val list = ArrayList<PlacedKey>()
        layout.rows.forEachIndexed { r, row ->
            val total = row.keys.sumOf { it.width.toDouble() }.toFloat()
            val scale = if (row.stretch) layout.columns / total else 1f
            val rowWidth = total * scale * unit
            val cut = if (splitGap > 0f) row.splitAt else -1
            var x = (width - rowWidth - (if (cut >= 0) splitGap else 0f)) / 2f
            val top = r * rowHeight
            val bottom = top + rowHeight
            val margin = Split.HIT_MARGIN * unit
            row.keys.forEachIndexed { i, k ->
                if (i == cut) x += splitGap
                val w = k.width * scale * unit
                // the first/last key of a centred row extends its hit area to the screen edge;
                // the keys beside the gap of a split row reach only a little way into it
                val hitL = when {
                    i == 0 -> 0f
                    i == cut -> x - margin
                    else -> x
                }
                val hitR = when {
                    i == row.keys.lastIndex -> width
                    i == cut - 1 -> x + w + margin
                    else -> x + w
                }
                list += PlacedKey(
                    def = k, row = r,
                    left = x + gapX / 2f, top = top + gapY / 2f,
                    right = x + w - gapX / 2f, bottom = bottom - gapY / 2f,
                    hitLeft = hitL, hitTop = if (r == 0) -10_000f else top,
                    hitRight = hitR, hitBottom = if (r == layout.rows.lastIndex) 10_000f else bottom,
                    side = if (cut < 0) -1 else if (i < cut) 0 else 1,
                )
                x += w
            }
        }
        keys = list
        for (k in keys) {
            if (k.def.type == KeyType.CHAR && k.def.output.length == 1) {
                charCenters.putIfAbsent(k.def.output[0], k)
            }
        }
    }

    /**
     * Key under the finger; falls back to the nearest key so a touch is never lost. The gap of a
     * split keyboard is the exception: a touch there (beyond [Split.HIT_MARGIN]) is no key.
     */
    fun keyAt(x: Float, y: Float): PlacedKey? {
        keys.firstOrNull { it.hit(x, y) }?.let { return it }
        // the rows tile the width completely except for the gap
        if (isSplit && x >= 0f && x < width) return null
        return keys.minByOrNull { hypot(it.centerX - x, it.centerY - y) }
    }

    /** The horizontal extent of the half [k] is on (the whole width when not split), for popups. */
    fun sideBounds(k: PlacedKey): Pair<Float, Float> = when (k.side) {
        0 -> 0f to keys.filter { it.side == 0 }.maxOf { it.right }
        1 -> keys.filter { it.side == 1 }.minOf { it.left } to width
        else -> 0f to width
    }

    fun keyFor(c: Char): PlacedKey? = charCenters[c] ?: charCenters[baseLetter(c)]

    fun firstKeyOfType(t: KeyType): PlacedKey? = keys.firstOrNull { it.def.type == t }

    /** Distance between two letters' keys, in key widths. Unknown letters are "far". */
    fun keyDistance(a: Char, b: Char): Float {
        if (a == b) return 0f
        // the optional number row sits above the letters, but a digit is never a mistyped letter
        if (a.isDigit() || b.isDigit()) return 10f
        val ka = keyFor(a) ?: return 10f
        val kb = keyFor(b) ?: return 10f
        // measured as if the halves of a split keyboard touched: the typo model doesn't change
        // with the orientation (and the suggester caches it per layout id)
        val across = if (ka.side >= 0 && kb.side >= 0) (ka.side - kb.side) * splitGap else 0f
        val dx = (ka.centerX - kb.centerX - across) / unit
        val dy = (ka.centerY - kb.centerY) / max(1f, rowHeight)
        return hypot(dx, dy)
    }

    val letterKeys: List<PlacedKey> get() = keys.filter { it.def.isLetter }

    companion object {
        /** strips diacritics for the purpose of finding a key: é -> e, ş -> s ... (ı and i are distinct keys in Turkish) */
        fun baseLetter(c: Char): Char = when (c) {
            'à', 'á', 'â', 'ä', 'ã', 'å', 'ā', 'ą', 'æ' -> 'a'
            'ç', 'ć', 'č' -> 'c'
            'ð', 'ď' -> 'd'
            'è', 'é', 'ê', 'ë', 'ē', 'ę', 'ė', 'ě' -> 'e'
            'ğ' -> 'g'
            'ì', 'í', 'î', 'ï', 'ī', 'į', 'ı' -> 'i'
            'ł' -> 'l'
            'ñ', 'ń', 'ň' -> 'n'
            'ò', 'ó', 'ô', 'ö', 'õ', 'ø', 'ō', 'œ' -> 'o'
            'ř' -> 'r'
            'ş', 'ś', 'š', 'ß' -> 's'
            'ť', 'þ' -> 't'
            'ù', 'ú', 'û', 'ü', 'ū', 'ů' -> 'u'
            'ý', 'ÿ' -> 'y'
            'ž', 'ź', 'ż' -> 'z'
            else -> c
        }
    }
}

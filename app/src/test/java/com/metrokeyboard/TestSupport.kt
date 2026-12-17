package com.metrokeyboard

import com.metrokeyboard.engine.GestureDecoder
import com.metrokeyboard.engine.InputLogic
import com.metrokeyboard.engine.Suggester
import com.metrokeyboard.engine.TextSink
import com.metrokeyboard.engine.UserHistory
import com.metrokeyboard.engine.WordDictionary
import com.metrokeyboard.keyboard.FieldKind
import com.metrokeyboard.keyboard.KeyboardGeometry
import com.metrokeyboard.keyboard.KeyDef
import com.metrokeyboard.keyboard.KeyType
import com.metrokeyboard.keyboard.Layouts
import com.metrokeyboard.keyboard.Split
import java.io.File
import java.util.Random

object Fixtures {
    private val dicts = HashMap<String, WordDictionary>()

    fun dict(lang: String): WordDictionary = dicts.getOrPut(lang) {
        WordDictionary(lang).apply { File("src/main/assets/dict/$lang.txt").inputStream().use { load(it) } }
    }

    /** a fresh copy, for tests that add user words */
    fun freshDict(lang: String) = WordDictionary(lang).apply { File("src/main/assets/dict/$lang.txt").inputStream().use { load(it) } }

    /** rows are 170 px high; the optional number row adds one */
    fun geometry(lang: String, width: Float = 1080f, numberRow: Boolean = false, split: Boolean = false, rowHeight: Float = 170f): KeyboardGeometry {
        val bottom = Layouts.bottomRow(KeyDef(KeyType.SYMBOLS, "&123", width = 1.5f), FieldKind.TEXT, "space")
        val plain = if (lang == "tr") Layouts.qwertyTurkish(bottom, numberRow) else Layouts.qwertyEnglish(bottom, numberRow)
        val layout = if (split) Split.apply(plain) else plain
        return KeyboardGeometry(layout, width, layout.rows.size * rowHeight, 8f, 12f)
    }

    /** a phone in landscape: 2280 px wide, the shorter landscape rows (54 dp * 0.72 at 2.75x) */
    fun landscape(lang: String, numberRow: Boolean = false, split: Boolean = true) =
        geometry(lang, width = 2280f, numberRow = numberRow, split = split, rowHeight = 107f)

    fun suggester(lang: String, history: UserHistory? = null, dict: WordDictionary = dict(lang)) =
        Suggester(dict, geometry(lang), history)

    fun decoder(lang: String, numberRow: Boolean = false) = GestureDecoder(dict(lang), geometry(lang, numberRow = numberRow))

    fun decoder(g: KeyboardGeometry) = GestureDecoder(dict(g.layout.id), g)

    /**
     * A believable finger trace for [word]: through each key, with every corner landing somewhere
     * inside the key (not at its centre), plus jitter along the way.
     */
    fun trace(g: KeyboardGeometry, word: String, rnd: Random, sloppiness: Float = 0.28f): Pair<FloatArray, FloatArray> {
        val corners = ArrayList<FloatArray>()
        var prev = ' '
        for (c in word) {
            if (c == '\'' || c == prev) continue
            prev = c
            val k = g.keyFor(c) ?: error("no key for $c")
            val x = k.centerX + (rnd.nextGaussian().toFloat() * sloppiness * k.width).coerceIn(-0.45f * k.width, 0.45f * k.width)
            val y = k.centerY + (rnd.nextGaussian().toFloat() * sloppiness * k.height).coerceIn(-0.4f * k.height, 0.4f * k.height)
            corners += floatArrayOf(x, y)
        }
        if (corners.size == 1) corners += floatArrayOf(corners[0][0] + 1f, corners[0][1])
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        for (i in 0 until corners.size - 1) {
            val a = corners[i]; val b = corners[i + 1]
            val steps = 12
            for (s in 0 until steps) {
                val t = s / steps.toFloat()
                xs += a[0] + (b[0] - a[0]) * t + rnd.nextGaussian().toFloat() * 4f
                ys += a[1] + (b[1] - a[1]) * t + rnd.nextGaussian().toFloat() * 4f
            }
        }
        xs += corners.last()[0]; ys += corners.last()[1]
        return xs.toFloatArray() to ys.toFloatArray()
    }
}

/** An editor buffer with a cursor and a composing region, behaving like a plain EditText. */
class FakeEditor(var capsWordsOnly: Boolean = false) : TextSink {
    val text = StringBuilder()
    var cursor = 0
    var compStart = -1
    var compEnd = -1
    var enters = 0

    override fun textBefore(n: Int): String = text.substring(maxOf(0, cursor - n), cursor)
    override fun textAfter(n: Int): String = text.substring(cursor, minOf(text.length, cursor + n))
    override fun hasSelection() = false

    override fun setComposing(text: String) {
        if (compStart < 0) { compStart = cursor; compEnd = cursor }
        this.text.replace(compStart, compEnd, text)
        compEnd = compStart + text.length
        cursor = compEnd
        if (text.isEmpty()) { compStart = -1; compEnd = -1 }
    }

    override fun finishComposing() { compStart = -1; compEnd = -1 }

    override fun commit(text: String) {
        if (compStart >= 0) {
            this.text.replace(compStart, compEnd, text)
            cursor = compStart + text.length
            compStart = -1; compEnd = -1
        } else {
            this.text.insert(cursor, text)
            cursor += text.length
        }
    }

    override fun deleteBefore(n: Int) {
        val s = maxOf(0, cursor - n)
        text.delete(s, cursor)
        cursor = s
    }

    override fun backspaceKey() {
        if (cursor == 0) return
        val cp = text.codePointBefore(cursor)
        deleteBefore(Character.charCount(cp))
    }

    override fun enter() { commit("\n"); enters++ }

    override fun capsAtCursor(): Boolean {
        val b = textBefore(3)
        if (cursor == 0) return true
        if (b.endsWith("\n")) return true
        return b.length >= 2 && b.last() == ' ' && b[b.length - 2] in ".!?"
    }

    override fun toString() = text.toString()
}

/** drives an InputLogic the way the keyboard view does */
class Typist(lang: String, val editor: FakeEditor = FakeEditor()) {
    val history = UserHistory()
    val dict = Fixtures.freshDict(lang)
    val logic = InputLogic(editor).apply {
        suggester = Suggester(dict, Fixtures.geometry(lang), this@Typist.history)
        decoder = GestureDecoder(dict, Fixtures.geometry(lang), this@Typist.history)
        this.history = this@Typist.history
        locale = dict.locale
        startInput(com.metrokeyboard.engine.FieldOptions())
    }
    var strip: List<com.metrokeyboard.engine.StripItem> = emptyList()
    private var clock = 10_000L

    init {
        logic.listener = object : InputLogic.Listener {
            override fun onStrip(items: List<com.metrokeyboard.engine.StripItem>) { strip = items }
            override fun onShift(state: com.metrokeyboard.engine.ShiftState) {}
        }
        logic.startInput(com.metrokeyboard.engine.FieldOptions())
    }

    /** types characters; '\b' = backspace, ' ' = space, '\n' = enter. Letters are typed lowercase (shift is the logic's job). */
    fun type(s: String): Typist {
        for (c in s) {
            clock += 300
            when (c) {
                ' ' -> logic.onSpace(clock)
                '\b' -> logic.onBackspace()
                '\n' -> logic.onEnter()
                else -> logic.onChar(c.toString())
            }
        }
        return this
    }

    fun slowSpace(): Typist { clock += 5000; logic.onSpace(clock); return this }

    override fun toString() = editor.toString()
}

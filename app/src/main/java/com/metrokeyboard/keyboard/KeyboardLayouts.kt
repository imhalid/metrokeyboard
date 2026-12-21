package com.metrokeyboard.keyboard

/**
 * Pure-Kotlin keyboard model. Nothing here touches Android so the geometry, the
 * typing engine and the gesture decoder can all be unit tested on the JVM.
 */
enum class KeyType {
    CHAR,       // inserts [KeyDef.output]
    SHIFT,
    BACKSPACE,
    ENTER,
    SPACE,
    SYMBOLS,    // "&123"
    ALPHA,      // "abc"
    SYMBOL_PAGE,// "1/2" <-> "2/2"
    EMOJI,
    GLOBE,      // switch to another keyboard (input method)
    T9,         // phone keypad key: output is the digit, label the letters
    T9_NEXT,    // next word for the same T9 keys
}

data class KeyDef(
    val type: KeyType,
    val label: String = "",
    val output: String = label,
    /** width in key units; for stretched rows the units are scaled to fill the row */
    val width: Float = 1f,
    /** characters offered on long press (accents, alternates) */
    val popup: List<String> = emptyList(),
) {
    /** function keys use the darker/lighter "chrome" key face */
    val isFunctional: Boolean
        get() = type != KeyType.CHAR && type != KeyType.SPACE && type != KeyType.T9

    val isLetter: Boolean
        get() = type == KeyType.CHAR && output.length == 1 && output[0].isLetter()
}

data class RowDef(
    val keys: List<KeyDef>,
    val stretch: Boolean = false,
    /** split keyboard: index of the first key of the right half (-1 = the row is one block) */
    val splitAt: Int = -1,
)

data class LayoutDef(
    val id: String,
    val rows: List<RowDef>,
    /** total width in key units; non-stretched rows are centred inside it */
    val columns: Float,
    val isAlphabetic: Boolean = false,
    /** may be split into two halves in landscape (letters and symbol pages, see [Split]) */
    val splittable: Boolean = false,
    /** fraction of the width left empty between the two halves; 0 = one block */
    val splitGap: Float = 0f,
)

enum class FieldKind { TEXT, EMAIL, URL, NUMBER, PHONE, DATETIME }

/** WP-style long-press alternates. */
object Popups {
    private val latin = mapOf(
        "a" to listOf("à", "á", "â", "ä", "ã", "å", "æ", "ā", "ą"),
        "c" to listOf("ç", "ć", "č"),
        "d" to listOf("ð", "ď"),
        "e" to listOf("è", "é", "ê", "ë", "ē", "ę", "ė", "ě"),
        "g" to listOf("ğ"),
        "i" to listOf("ì", "í", "î", "ï", "ı", "ī", "į"),
        "l" to listOf("ł"),
        "n" to listOf("ñ", "ń", "ň"),
        "o" to listOf("ò", "ó", "ô", "ö", "õ", "ø", "œ", "ō"),
        "r" to listOf("ř"),
        "s" to listOf("ş", "ß", "ś", "š"),
        "t" to listOf("þ", "ť"),
        "u" to listOf("ù", "ú", "û", "ü", "ū", "ů"),
        "y" to listOf("ý", "ÿ"),
        "z" to listOf("ž", "ź", "ż"),
    )
    private val turkish = mapOf(
        "a" to listOf("â", "à", "á", "ä"),
        "e" to listOf("é", "è", "ê", "ë"),
        "ı" to listOf("î"),
        "i" to listOf("î", "ì", "í", "ï"),
        "o" to listOf("ò", "ó", "ô"),
        "u" to listOf("û", "ù", "ú"),
        "ü" to listOf("û"),
        "s" to listOf("ß", "ś", "š"),
        "c" to listOf("ć", "č"),
        "n" to listOf("ñ"),
    )
    val period = listOf(".", ",", "?", "!", "'", "\"", ":", ";", "-", "…")
    val comma = listOf(",", ";", ":", "'", "\"")
    val dotCom = listOf(".com", ".net", ".org", ".edu", ".gov", ".com.tr", ".co.uk", ".io")
    private val symbols = mapOf(
        "$" to listOf("¢", "€", "£", "¥", "₺", "₹"),
        "€" to listOf("¢", "$", "£", "¥", "₺"),
        "-" to listOf("–", "—", "_", "·"),
        "!" to listOf("¡"),
        "?" to listOf("¿"),
        "\"" to listOf("“", "”", "„", "«", "»"),
        "'" to listOf("‘", "’", "‚", "‹", "›", "`"),
        "%" to listOf("‰"),
        "&" to listOf("§", "¶"),
        "*" to listOf("†", "‡", "★"),
        "+" to listOf("±"),
        "=" to listOf("≠", "≈", "∞"),
        "/" to listOf("\\", "|"),
        "(" to listOf("[", "{", "<"),
        ")" to listOf("]", "}", ">"),
        "0" to listOf("°", "ⁿ", "∅"),
        "1" to listOf("¹", "½", "⅓", "¼"),
        "2" to listOf("²", "⅔"),
        "3" to listOf("³", "¾"),
        "#" to listOf("№"),
        "°" to listOf("′", "″"),
    )

    fun forLetter(letter: String, lang: String): List<String> =
        (if (lang == "tr") turkish else latin)[letter].orEmpty()

    fun forSymbol(s: String): List<String> = symbols[s].orEmpty()

    /** the optional number row above the letters: superscripts, fractions */
    private val digits = mapOf(
        "1" to listOf("¹", "½", "⅓", "¼", "⅛"),
        "2" to listOf("²", "⅔"),
        "3" to listOf("³", "¾", "⅜"),
        "4" to listOf("⁴"),
        "5" to listOf("⁵", "⅝"),
        "6" to listOf("⁶"),
        "7" to listOf("⁷", "⅞"),
        "8" to listOf("⁸", "∞"),
        "9" to listOf("⁹"),
        "0" to listOf("⁰", "°", "ⁿ", "∅"),
    )

    fun forDigit(d: String): List<String> = digits[d].orEmpty()
}

object Layouts {
    private fun char(s: String, lang: String = "en", width: Float = 1f) =
        KeyDef(KeyType.CHAR, s, s, width, Popups.forLetter(s, lang))

    private fun sym(s: String, width: Float = 1f) = KeyDef(KeyType.CHAR, s, s, width, Popups.forSymbol(s))

    private fun letters(row: String, lang: String) = row.split(" ").map { char(it, lang) }

    /** 1-0 row for the letter layouts (setting "show number row"); stretched to the layout's width */
    fun numberRow() = RowDef("1 2 3 4 5 6 7 8 9 0".split(" ").map { KeyDef(KeyType.CHAR, it, it, 1f, Popups.forDigit(it)) }, stretch = true)

    private fun numbered(numberRow: Boolean, rows: List<RowDef>) = if (numberRow) listOf(numberRow()) + rows else rows

    private fun shift(w: Float) = KeyDef(KeyType.SHIFT, width = w)
    private fun backspace(w: Float) = KeyDef(KeyType.BACKSPACE, width = w)

    /**
     * Bottom row as on Windows 10 Mobile: [&123] [☺] [,] [ ‹ ENG › ] [.] [↵].
     * Email/URL fields swap the punctuation for "@" / ".com" like the phone did.
     */
    fun bottomRow(
        modeKey: KeyDef,
        field: FieldKind,
        spaceLabel: String,
        /** a key at the far left that switches to another keyboard (input method) */
        globe: Boolean = false,
    ): RowDef {
        val keys = mutableListOf<KeyDef>()
        if (globe) keys += KeyDef(KeyType.GLOBE, width = 1f)
        keys += modeKey
        when (field) {
            FieldKind.EMAIL -> {
                keys += sym("@")
                keys += KeyDef(KeyType.SPACE, spaceLabel, " ", 3.5f)
                keys += KeyDef(KeyType.CHAR, ".", ".", 1f, Popups.period)
                keys += KeyDef(KeyType.CHAR, ".com", ".com", 1.5f, Popups.dotCom)
            }
            FieldKind.URL -> {
                keys += sym("/")
                keys += KeyDef(KeyType.SPACE, spaceLabel, " ", 3.5f)
                keys += KeyDef(KeyType.CHAR, ".", ".", 1f, Popups.period)
                keys += KeyDef(KeyType.CHAR, ".com", ".com", 1.5f, Popups.dotCom)
            }
            else -> {
                keys += KeyDef(KeyType.EMOJI)
                keys += KeyDef(KeyType.CHAR, ",", ",", 1f, Popups.comma)
                keys += KeyDef(KeyType.SPACE, spaceLabel, " ", 4f)
                keys += KeyDef(KeyType.CHAR, ".", ".", 1f, Popups.period)
            }
        }
        keys += KeyDef(KeyType.ENTER, width = 1.5f)
        return RowDef(keys, stretch = true)
    }

    fun qwertyEnglish(bottom: RowDef, numberRow: Boolean = false) = LayoutDef(
        id = "en",
        columns = 10f,
        isAlphabetic = true,
        splittable = true,
        rows = numbered(numberRow, listOf(
            RowDef(letters("q w e r t y u i o p", "en")),
            RowDef(letters("a s d f g h j k l", "en")),
            RowDef(listOf(shift(1.5f)) + letters("z x c v b n m", "en") + backspace(1.5f)),
            bottom,
        )),
    )

    /** Turkish Q, the layout Windows Phone shipped for "Türkçe". */
    fun qwertyTurkish(bottom: RowDef, numberRow: Boolean = false) = LayoutDef(
        id = "tr",
        columns = 12f,
        isAlphabetic = true,
        splittable = true,
        rows = numbered(numberRow, listOf(
            RowDef(letters("q w e r t y u ı o p ğ ü", "tr")),
            RowDef(letters("a s d f g h j k l ş i", "tr")),
            RowDef(listOf(shift(1.5f)) + letters("z x c v b n m ö ç", "tr") + backspace(1.5f)),
            bottom,
        )),
    )

    /**
     * T9 phone keypad for letters: keys 2-9 carry the letters (Turkish adds ç ğ ı ö ş ü), key 1
     * the punctuation, and the dictionary works out the word.
     */
    fun t9(lang: String, spaceLabel: String): LayoutDef {
        val letters = com.metrokeyboard.engine.T9.lettersFor(lang)
        fun k(d: Char): KeyDef {
            val l = letters[d] ?: ""
            return KeyDef(KeyType.T9, l, d.toString(), 1f, listOf(d.toString()) + l.map { it.toString() })
        }
        val punct = KeyDef(KeyType.T9, ".,?!", "1", 1f, listOf("1", ":", ";", "\"", "(", ")", "@", "/", "…"))
        return LayoutDef(
            id = "t9",
            columns = 4f,
            isAlphabetic = false,
            rows = listOf(
                RowDef(listOf(punct, k('2'), k('3'), backspace(1f))),
                RowDef(listOf(k('4'), k('5'), k('6'), shift(1f))),
                RowDef(listOf(k('7'), k('8'), k('9'), KeyDef(KeyType.ENTER))),
                // the space bar, the most used key, sits in the middle at double width
                RowDef(listOf(
                    KeyDef(KeyType.SYMBOLS, "&123", width = 0.5f),
                    KeyDef(KeyType.EMOJI, width = 0.5f),
                    KeyDef(KeyType.SPACE, spaceLabel, " ", 2f),
                    KeyDef(KeyType.T9_NEXT, "next"),
                )),
            ),
        )
    }

    fun symbols(page: Int, bottom: RowDef): LayoutDef {
        val pageKey = KeyDef(KeyType.SYMBOL_PAGE, if (page == 0) "1/2" else "2/2", width = 1.5f)
        val rows = if (page == 0) listOf(
            RowDef("1 2 3 4 5 6 7 8 9 0".split(" ").map { sym(it) }),
            RowDef("@ # $ % & * - + ( )".split(" ").map { sym(it) }),
            RowDef(listOf(pageKey) + "! \" ' : ; / ?".split(" ").map { sym(it) } + backspace(1.5f)),
            bottom,
        ) else listOf(
            RowDef("~ ` | • √ π ÷ × { }".split(" ").map { sym(it) }),
            RowDef("€ £ ¥ ₺ ^ ° = [ ] \\".split(" ").map { sym(it) }),
            RowDef(listOf(pageKey) + "_ < > ¡ ¿ « »".split(" ").map { sym(it) } + backspace(1.5f)),
            bottom,
        )
        return LayoutDef(id = "sym$page", rows = rows, columns = 10f, splittable = true)
    }

    /** Keypad for date and time fields: digits plus the separators dates and times use. */
    fun dateTime(): LayoutDef {
        fun n(s: String, popup: List<String> = emptyList()) = KeyDef(KeyType.CHAR, s, s, 1f, popup)
        return LayoutDef(
            id = "datetime",
            columns = 4f,
            rows = listOf(
                RowDef(listOf(n("1"), n("2"), n("3"), n("/", listOf(".", "-")))),
                RowDef(listOf(n("4"), n("5"), n("6"), n(":", listOf(".")))),
                RowDef(listOf(n("7"), n("8"), n("9"), backspace(1f))),
                RowDef(listOf(KeyDef(KeyType.SYMBOLS, "&123"), n("0"), KeyDef(KeyType.SPACE, "", " "), KeyDef(KeyType.ENTER))),
            ),
        )
    }

    /** Phone-style keypad used for number and phone fields. */
    fun numeric(phone: Boolean): LayoutDef {
        fun n(s: String, popup: List<String> = emptyList()) = KeyDef(KeyType.CHAR, s, s, 1f, popup)
        val fn = if (phone) n("+", listOf("*", "#", "(", ")", "/", "N", ";", ",")) else n("-", listOf("+", "/", "*", "="))
        return LayoutDef(
            id = if (phone) "phone" else "num",
            columns = 4f,
            rows = listOf(
                RowDef(listOf(n("1"), n("2"), n("3"), fn)),
                RowDef(listOf(n("4"), n("5"), n("6"), if (phone) n(" ", emptyList()).copy(type = KeyType.SPACE, label = "") else n(".", listOf(",")))),
                RowDef(listOf(n("7"), n("8"), n("9"), backspace(1f))),
                RowDef(listOf(KeyDef(KeyType.SYMBOLS, "&123"), n("0", if (phone) listOf("+") else emptyList()), n(if (phone) "#" else ",", if (phone) listOf("*") else emptyList()), KeyDef(KeyType.ENTER))),
            ),
        )
    }
}

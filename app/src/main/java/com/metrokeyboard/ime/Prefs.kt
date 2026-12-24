package com.metrokeyboard.ime

import android.content.Context
import android.content.SharedPreferences
import com.metrokeyboard.ui.Accents
import com.metrokeyboard.ui.MetroTheme

object Prefs {
    const val FILE = "metro_keyboard"
    const val THEME = "theme"               // dark | light | system
    const val ACCENT = "accent"
    const val LANGUAGES = "languages"       // "en,tr"
    const val CURRENT_LANG = "current_lang"
    const val WORD_FLOW = "word_flow"
    const val AUTOCORRECT = "autocorrect"
    const val AUTOCAP = "autocap"
    const val DOUBLE_SPACE = "double_space"
    const val SUGGESTIONS = "suggestions"
    const val LEARN = "learn"
    const val SOUND = "sound"
    const val VIBRATE = "vibrate"
    const val PREVIEW = "preview"
    const val HEIGHT = "height"             // small | normal | large
    const val LETTERS = "letters"           // qwerty | t9
    const val NUMBER_ROW = "number_row"     // 1-0 above the letters
    const val SPLIT_LANDSCAPE = "split_landscape"     // letters in two halves in landscape (default on)
    const val CLIPBOARD = "clipboard_history"
    const val EXPAND_SHORTCUTS = "expand_shortcuts"   // text shortcuts replace their trigger on space
    const val TINYFIX = "tinyfix"                     // Turkish spelling rules (tinyfix-tr), default on
    const val TINYFIX_CONTEXT = "tinyfix_context"     // whole sentences with tinyfix's context model, default on
    const val TINYFIX_SENTENCE = "tinyfix_sentence"   // tinyfix's sentence rules: names, abbreviations, default on
    const val TINYFIX_EN = "tinyfix_en"               // English spelling and wrong-word fixes (tinyfix-en), default on
    const val STATS = "typing_stats"                  // keep typing statistics (counts only), default on
    const val AUTOFILL = "autofill_chips"             // passwords and sign-ins from the autofill service in the bar (Android 11+), default on
    const val MENTIONS = "contact_mentions"           // "@" and a name offers contacts (needs the contacts permission), default on
    const val BOTH_LANGUAGES = "both_languages"       // suggest in every chosen language at once, default off
    const val TRANSLATE = "translate"                 // translate button in the bar (its model is downloaded), default off
    const val COLOR_KEYS = "color_keys"               // enter in the accent, delete red, keys lighting their neighbours, default on
    const val SMS_CODES = "sms_codes"                 // one-time codes from text messages in the bar (needs the SMS permission), default on

    /** the metro look starts dark like the phone; the channel look starts light like the console menu */
    val DEFAULT_THEME = if (com.metrokeyboard.ui.Skin.CHANNEL) "light" else "dark"

    fun languages(p: SharedPreferences): List<String> {
        val raw = p.getString(LANGUAGES, null)
        val list = raw?.split(',')?.filter { c -> Languages.all.any { it.code == c } }.orEmpty()
        if (list.isNotEmpty()) return list
        val sys = java.util.Locale.getDefault().language
        return if (sys == "tr") listOf("tr", "en") else listOf("en")
    }

    fun theme(ctx: Context, p: SharedPreferences): MetroTheme {
        val dark = when (p.getString(THEME, DEFAULT_THEME)) {
            "light" -> false
            "system" -> MetroTheme.systemIsDark(ctx)
            else -> true
        }
        return MetroTheme.create(dark, Accents.color(p.getString(ACCENT, Accents.DEFAULT)))
    }

    fun rowHeight(p: SharedPreferences): Float = when (p.getString(HEIGHT, "normal")) {
        "small" -> 48f
        "large" -> 60f
        else -> 54f
    }
}

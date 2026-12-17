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
    const val STATS = "typing_stats"                  // keep typing statistics (counts only), default on

    fun languages(p: SharedPreferences): List<String> {
        val raw = p.getString(LANGUAGES, null)
        val list = raw?.split(',')?.filter { c -> Languages.all.any { it.code == c } }.orEmpty()
        if (list.isNotEmpty()) return list
        val sys = java.util.Locale.getDefault().language
        return if (sys == "tr") listOf("tr", "en") else listOf("en")
    }

    fun theme(ctx: Context, p: SharedPreferences): MetroTheme {
        val dark = when (p.getString(THEME, "dark")) {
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

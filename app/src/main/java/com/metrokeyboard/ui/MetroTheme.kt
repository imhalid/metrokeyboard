package com.metrokeyboard.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface

/** The Windows Phone accent colours, in the order the phone listed them. */
object Accents {
    /** the channel look leads with the console menu's sky blue, its default */
    private val channelFirst: List<Pair<String, Int>> =
        if (Skin.CHANNEL) listOf("sky" to 0xFF34BEED.toInt()) else emptyList()

    val all: List<Pair<String, Int>> = channelFirst + listOf(
        "lime" to 0xFFA4C400.toInt(),
        "green" to 0xFF60A917.toInt(),
        "emerald" to 0xFF008A00.toInt(),
        "teal" to 0xFF00ABA9.toInt(),
        "cyan" to 0xFF1BA1E2.toInt(),
        "cobalt" to 0xFF0050EF.toInt(),
        "indigo" to 0xFF6A00FF.toInt(),
        "violet" to 0xFFAA00FF.toInt(),
        "pink" to 0xFFF472D0.toInt(),
        "magenta" to 0xFFD80073.toInt(),
        "crimson" to 0xFFA20025.toInt(),
        "red" to 0xFFE51400.toInt(),
        "orange" to 0xFFFA6800.toInt(),
        "amber" to 0xFFF0A30A.toInt(),
        "yellow" to 0xFFE3C800.toInt(),
        "brown" to 0xFF825A2C.toInt(),
        "olive" to 0xFF6D8764.toInt(),
        "steel" to 0xFF647687.toInt(),
        "mauve" to 0xFF76608A.toInt(),
        "taupe" to 0xFF87794E.toInt(),
    )
    val DEFAULT = if (Skin.CHANNEL) "sky" else "cobalt"
    fun color(name: String?): Int = all.firstOrNull { it.first == name }?.second ?: all.first { it.first == DEFAULT }.second
}

/** Windows 10 Mobile keyboard colours: charcoal keyboard, function keys lighter than letters. */
data class MetroTheme(
    val dark: Boolean,
    val accent: Int,
    val background: Int,
    val letterKey: Int,
    val functionKey: Int,
    val text: Int,
    val subText: Int,
    val popupBackground: Int,
    val popupBorder: Int,
) {
    companion object {
        fun create(dark: Boolean, accent: Int): MetroTheme =
            if (Skin.CHANNEL) channel(dark, accent) else metro(dark, accent)

        /**
         * The console-menu colours: brushed silver keys on a pinstriped white field, soft grey labels
         * (light); graphite for the dark theme. Shapes and strokes come from [ChannelArt].
         */
        private fun channel(dark: Boolean, accent: Int): MetroTheme = if (dark) MetroTheme(
            true, accent,
            background = 0xFF26282B.toInt(), letterKey = 0xFF3B3E42.toInt(), functionKey = 0xFF33363A.toInt(),
            text = 0xFFE8EAEC.toInt(), subText = 0xFF9EA2A7.toInt(),
            popupBackground = 0xFF34373B.toInt(), popupBorder = 0xFF575B60.toInt(),
        ) else MetroTheme(
            false, accent,
            background = 0xFFEDEEF0.toInt(), letterKey = 0xFFFDFDFD.toInt(), functionKey = 0xFFF1F2F3.toInt(),
            text = 0xFF7C8085.toInt(), subText = 0xFFA3A7AB.toInt(),
            popupBackground = 0xFFFAFAFB.toInt(), popupBorder = 0xFFC6C9CD.toInt(),
        )

        private fun metro(dark: Boolean, accent: Int): MetroTheme = if (dark) MetroTheme(
            true, accent,
            background = 0xFF1F1F1F.toInt(), letterKey = 0xFF333333.toInt(), functionKey = 0xFF4C4C4C.toInt(),
            text = 0xFFFFFFFF.toInt(), subText = 0xFFA6A6A6.toInt(),
            popupBackground = 0xFF2B2B2B.toInt(), popupBorder = 0xFF5A5A5A.toInt(),
        ) else MetroTheme(
            false, accent,
            background = 0xFFE6E6E6.toInt(), letterKey = 0xFFFCFCFC.toInt(), functionKey = 0xFFCCCCCC.toInt(),
            text = 0xFF000000.toInt(), subText = 0xFF5C5C5C.toInt(),
            popupBackground = 0xFFF2F2F2.toInt(), popupBorder = 0xFFA0A0A0.toInt(),
        )

        fun systemIsDark(ctx: Context): Boolean =
            (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
}

/**
 * Selawik is Microsoft's open-source (OFL) metric twin of Segoe UI, the Windows Phone typeface.
 * The channel look uses the system sans-serif instead, a weight heavier, as console menus do.
 */
object Fonts {
    private var regular: Typeface? = null
    private var semilight: Typeface? = null
    private var semibold: Typeface? = null
    private var light: Typeface? = null

    private fun load(ctx: Context, file: String, fallback: Typeface): Typeface =
        runCatching { Typeface.createFromAsset(ctx.assets, "fonts/$file") }.getOrDefault(fallback)

    private fun system(family: String, style: Int = Typeface.NORMAL): Typeface = Typeface.create(family, style)

    fun regular(ctx: Context) = regular ?: (if (Skin.CHANNEL) system("sans-serif-medium")
        else load(ctx, "selawk.ttf", Typeface.DEFAULT)).also { regular = it }
    fun semilight(ctx: Context) = semilight ?: (if (Skin.CHANNEL) system("sans-serif")
        else load(ctx, "selawksl.ttf", Typeface.DEFAULT)).also { semilight = it }
    fun semibold(ctx: Context) = semibold ?: (if (Skin.CHANNEL) system("sans-serif", Typeface.BOLD)
        else load(ctx, "selawksb.ttf", Typeface.DEFAULT_BOLD)).also { semibold = it }
    fun light(ctx: Context) = light ?: (if (Skin.CHANNEL) system("sans-serif")
        else load(ctx, "selawkl.ttf", Typeface.DEFAULT)).also { light = it }
}

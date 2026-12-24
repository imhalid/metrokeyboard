package com.metrokeyboard.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.metrokeyboard.engine.ModelPacks
import com.metrokeyboard.ime.Translation
import com.metrokeyboard.ime.ClipStore
import com.metrokeyboard.ime.Engines
import com.metrokeyboard.ime.Languages
import com.metrokeyboard.ime.PhoneData
import com.metrokeyboard.ime.Prefs
import com.metrokeyboard.ime.SmsSupport
import kotlin.math.abs
import kotlin.math.min

/**
 * Settings activity.
 * - Metro look: a Windows Phone panorama ("settings", "personal", "about" under a huge drifting
 *   title) lists the areas; tapping one turns the page (feathered turnstile) to its own screen,
 *   and a language opens one level further down, where it is switched on or off with its options.
 *   Back turns the pages back.
 * - Channel look (Skin.CHANNEL): keeps its pinstriped card layout on one page.
 */
class SettingsActivity : Activity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var column: LinearLayout
    /** the page's own column; in the channel look [column] is the card being filled */
    private lateinit var page: LinearLayout
    private val dp by lazy { resources.displayMetrics.density }
    private lateinit var theme: MetroTheme
    private var status: TextView? = null
    private var setupHeader: View? = null
    private var setupCard: View? = null
    private var enableBtn: TextView? = null
    private var chooseBtn: TextView? = null
    private lateinit var scroll: ScrollView

    // ------------------------------------------------------------------ Metro navigation state

    /** a screen opened from the pivot: its route, its views, and how to bring its lines up to date */
    private class Sub(val route: String, val view: View, val head: List<View>, val title: TextView, val scroll: ScrollView, val refresh: List<() -> Unit>) {
        /** the row name the title flew out of, to fly back into */
        var from: TextView? = null
    }

    /** the name of the row just tapped: the next page's title grows out of it */
    private var tapped: TextView? = null
    /** the row name another activity was opened from, and what fades back in around it on return */
    private var launchSource: TextView? = null
    private var returning: List<View> = emptyList()
    private var returningParts: List<View> = emptyList()


    private var metroRoot: FrameLayout? = null
    /** closes the list picker standing open over the page, if one is */
    private var pickerClose: (() -> Unit)? = null
    private var pivot: MetroPanorama? = null
    private val stack = ArrayList<Sub>()
    private val rootRefresh = ArrayList<() -> Unit>()
    /** where a row being built registers how to refresh its second line */
    private var refreshers: MutableList<() -> Unit> = rootRefresh
    /** a page is turning: touches and back wait for it */
    private var busy = false
    /** the page turned out to open another activity; it turns back in on return */
    private var leftForActivity = false
    private var activePage = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
        activePage = savedInstanceState?.getInt(STATE_PAGE, 0) ?: 0
        ModelPacks.listen(onModels)
        Translation.listen(onTranslation)
        if (prefs.getBoolean(Prefs.TRANSLATE, false)) Translation.refresh()
        build()
        if (!Skin.CHANNEL) {
            val routes = savedInstanceState?.getStringArrayList(STATE_STACK)
            if (routes != null) for (r in routes) open(r, animate = false)
            else metroRoot?.let { root -> Turnstile.beforeFirstDraw(root) { Turnstile.forwardIn(pivot!!.turnstileTargets(), root) } }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { handleBack() }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_PAGE, pivot?.currentPage ?: activePage)
        outState.putStringArrayList(STATE_STACK, ArrayList(stack.map { it.route }))
    }

    override fun onResume() {
        super.onResume()
        if (busy) {
            busy = false
            topView()?.let { Fly.settle(it) }
        }
        updateStatus()
        syncPhonePermissions()
        (stack.lastOrNull()?.refresh ?: rootRefresh).forEach { it() }
        if (leftForActivity) {
            leftForActivity = false
            comeBack()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) updateStatus()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = handleBack()

    private fun handleBack() {
        pickerClose?.let { it(); return }
        if (busy) return
        if (stack.isNotEmpty()) goBack() else finish()
    }

    private fun build() {
        theme = Prefs.theme(this, prefs)
        if (Skin.CHANNEL) buildChannel() else buildMetro()
    }

    // ------------------------------------------------------------------ Metro (Windows Phone 8.1 Settings)

    private val bg get() = if (theme.dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    private val note get() = (fg and 0x00FFFFFF) or 0x99000000.toInt()
    private val side get() = (MetroPanorama.SIDE * dp).toInt()

    private fun buildMetro() {
        // while a page turns, nothing underneath takes a touch
        val root = object : FrameLayout(this) {
            override fun onInterceptTouchEvent(ev: MotionEvent) = busy || super.onInterceptTouchEvent(ev)
            @android.annotation.SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(ev: MotionEvent) = busy || super.onTouchEvent(ev)
        }
        root.setBackgroundColor(bg)
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(i.left, i.top, i.right, i.bottom)
            }
            insets
        }
        val pv = MetroPanorama(this, theme, dp, "tiletype keyboard")
        refreshers = rootRefresh
        pv.addSection("settings", metroPage { settingsPage() })
        pv.addSection("personal", metroPage { personalPage() })
        pv.addSection("about", metroPage { aboutPage() })
        pv.selectPage(activePage, animate = false)
        pv.onPageChanged = { activePage = it }
        root.addView(pv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        pivot = pv
        metroRoot = root
        setContentView(root)
        // after setContentView: the window has no decor, and so no insets controller, before it
        @Suppress("DEPRECATION")
        window.statusBarColor = bg
        @Suppress("DEPRECATION")
        window.navigationBarColor = bg
        if (!theme.dark) {
            if (Build.VERSION.SDK_INT >= 30) {
                val both = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(both, both)
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
        }
    }

    private fun metroPage(fill: () -> Unit): ScrollView {
        val sc = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // the right edge is the peek of the next section: only a little room there
            setPadding(side, 0, (10 * dp).toInt(), (48 * dp).toInt())
        }
        sc.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column = col
        page = col
        fill()
        return sc
    }

    // ---------------------------------------------- the pivot's pages

    private fun settingsPage() {
        // not set up yet: say so first, with the two steps
        val setupBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(setupBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = (14 * dp).toInt()
        })
        setupCard = setupBox
        val prevCol = column
        column = setupBox
        status = text("", 17f, Fonts.semilight(this), top = 0, color = theme.accent)
        enableBtn = button("enable keyboard") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        chooseBtn = button("choose tiletype keyboard") {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        }
        column = prevCol

        addTestField(top = 0)
        spacer(14)
        navRow("typing", ::typingSummary) { open("typing") }
        navRow("languages", ::languagesSummary) { open("languages") }
        navRow("theme", ::themeSummary) { open("theme") }
        navRow("layout", ::layoutSummary) { open("layout") }
        navRow("sounds+vibration", ::soundsSummary) { open("sounds") }
    }

    private fun personalPage() {
        navRow("personal dictionary", { "view, add or import words" }) { launch(DictionaryActivity::class.java) }
        navRow("text shortcuts", { "short triggers that expand as you type" }) { launch(ShortcutsActivity::class.java) }
        navRow("typing statistics", {
            if (prefs.getBoolean(Prefs.STATS, true)) "words, speed and milestones" else "not kept · turn on under privacy"
        }) { launch(StatsActivity::class.java) }
        navRow("privacy", ::privacySummary) { open("privacy") }
        navRow("from your phone", ::phoneSummary) { open("phone") }
    }

    private fun aboutPage() {
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""
        text("tiletype keyboard", 26f, Fonts.semilight(this), top = 6)
        text("version $version", 15f, Fonts.regular(this), top = 4, color = theme.subText)
        text(
            "Everything happens on this phone. What you type never leaves it, " +
                "and nothing is learned or kept from password or private fields. " +
                "The keyboard goes online only to download a spelling or translation model when you ask it to.",
            16f, Fonts.regular(this), top = 20,
        ).setLineSpacing(3 * dp, 1f)
        text("credits", 15f, Fonts.semibold(this), top = 28, color = theme.accent)
        for ((what, who) in listOf(
            "Selawik" to "Microsoft · OFL",
            "FrequencyWords" to "Hermit Dave · CC BY-SA 4.0",
            "tinyfix-tr" to "Zemberek · Apache 2.0",
            "tinyfix-en" to "MIT",
            "ML Kit translation" to "Google · ML Kit terms",
        )) {
            text(what, 20f, Fonts.semilight(this), top = 12)
            text(who, 14f, Fonts.regular(this), top = 1, color = theme.subText)
        }
    }

    // ---------------------------------------------- second lines of the rows

    private fun onNames(vararg items: Pair<String, String>, def: Map<String, Boolean> = emptyMap()): List<String> =
        items.filter { (key, _) -> prefs.getBoolean(key, def[key] ?: true) }.map { it.second }

    private fun typingSummary(): String = onNames(
        Prefs.SUGGESTIONS to "suggestions", Prefs.AUTOCORRECT to "autocorrect", Prefs.WORD_FLOW to "word flow",
        Prefs.AUTOCAP to "capitals", Prefs.DOUBLE_SPACE to "double-space period", Prefs.LEARN to "learning",
    ).joinToString(", ").ifEmpty { "everything off" }

    private fun languagesSummary(): String {
        val active = Prefs.languages(prefs)
        val names = active.joinToString(", ") { Languages.of(it).name }
        return if (active.size > 1 && prefs.getBoolean(Prefs.BOTH_LANGUAGES, false)) "$names · both at once" else names
    }

    private fun themeSummary(): String {
        val t = prefs.getString(Prefs.THEME, Prefs.DEFAULT_THEME) ?: Prefs.DEFAULT_THEME
        return "$t · ${prefs.getString(Prefs.ACCENT, Accents.DEFAULT)}"
    }

    private fun layoutSummary(): String {
        val letters = if (prefs.getString(Prefs.LETTERS, "qwerty") == "t9") "t9 keypad" else "full keyboard"
        val parts = arrayListOf(letters, "${prefs.getString(Prefs.HEIGHT, "normal")} height")
        if (prefs.getBoolean(Prefs.NUMBER_ROW, false)) parts += "number row"
        return parts.joinToString(" · ")
    }

    private fun soundsSummary(): String = onNames(
        Prefs.VIBRATE to "vibrate", Prefs.SOUND to "key sounds", Prefs.PREVIEW to "key preview",
        def = mapOf(Prefs.SOUND to false),
    ).joinToString(", ").ifEmpty { "silent" }

    private fun privacySummary(): String = onNames(
        Prefs.CLIPBOARD to "clipboard history", Prefs.STATS to "statistics",
    ).joinToString(", ").let { if (it.isEmpty()) "nothing kept" else "keeping $it" }

    private fun phoneSummary(): String {
        val on = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && prefs.getBoolean(Prefs.AUTOFILL, true)) on += "autofill"
        if (PhoneData.contactsOn(this, prefs)) on += "contacts"
        if (SmsSupport.ENABLED && SmsSupport.isOn(this, prefs)) on += "sms codes"
        return on.joinToString(", ").ifEmpty { "nothing used" }
    }

    // ---------------------------------------------- the screens behind the rows

    private fun subTitle(route: String): String? = when {
        route == "typing" -> "typing"
        route == "languages" -> "languages"
        route == "theme" -> "theme"
        route == "layout" -> "layout"
        route == "sounds" -> "sounds+vibration"
        route == "privacy" -> "privacy"
        route == "phone" -> "from your phone"
        route == "models" -> "spelling models"
        route.startsWith("lang:") -> Languages.of(route.removePrefix("lang:")).name
        else -> null
    }

    /** builds the screen for [route]: the small caps app name, the big page name, then its rows */
    private fun buildSub(route: String): Sub? {
        val title = subTitle(route) ?: return null
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            isClickable = true
        }
        val app = TextView(this).apply {
            text = if (route.startsWith("lang:")) "LANGUAGES" else "TILETYPE KEYBOARD"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Fonts.semibold(this@SettingsActivity)
            setTextColor(fg)
            includeFontPadding = false
            letterSpacing = 0.02f
            setPadding(side, (14 * dp).toInt(), side, 0)
        }
        box.addView(app, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val big = TextView(this).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 52f)
            typeface = Fonts.light(this@SettingsActivity)
            setTextColor(fg)
            includeFontPadding = false
            setSingleLine()
            ellipsize = null
            setHorizontallyScrolling(true)
            setPadding(side - (2 * dp).toInt(), 0, 0, (6 * dp).toInt())
        }
        box.addView(big, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (2 * dp).toInt()
        })
        val sc = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, (2 * dp).toInt(), side, (48 * dp).toInt())
        }
        sc.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val refresh = ArrayList<() -> Unit>()
        refreshers = refresh
        column = col
        page = col
        when (route) {
            "typing" -> typingScreen()
            "languages" -> languagesScreen()
            "theme" -> themeScreen()
            "layout" -> layoutScreen()
            "models" -> modelsScreen()
            "sounds" -> soundsScreen()
            "privacy" -> privacyScreen()
            "phone" -> phoneToggles(note)
            else -> languageScreen(route.removePrefix("lang:"))
        }
        refreshers = rootRefresh
        return Sub(route, box, listOf(app, big), big, sc, refresh)
    }

    private fun typingScreen() {
        toggle("suggestions", prefs.getBoolean(Prefs.SUGGESTIONS, true)) { prefs.edit().putBoolean(Prefs.SUGGESTIONS, it).apply() }
        toggle("autocorrect", prefs.getBoolean(Prefs.AUTOCORRECT, true)) { prefs.edit().putBoolean(Prefs.AUTOCORRECT, it).apply() }
        hint("fix the word on space when it's clearly mistyped")
        toggle("word flow", prefs.getBoolean(Prefs.WORD_FLOW, true)) { prefs.edit().putBoolean(Prefs.WORD_FLOW, it).apply() }
        hint("slide from letter to letter to type a word")
        toggle("capitalise the first letter of a sentence", prefs.getBoolean(Prefs.AUTOCAP, true)) { prefs.edit().putBoolean(Prefs.AUTOCAP, it).apply() }
        toggle("insert a period after a double-tap of the space bar", prefs.getBoolean(Prefs.DOUBLE_SPACE, true)) { prefs.edit().putBoolean(Prefs.DOUBLE_SPACE, it).apply() }
        toggle("learn new words", prefs.getBoolean(Prefs.LEARN, true)) { prefs.edit().putBoolean(Prefs.LEARN, it).apply() }
    }

    private fun languagesScreen() {
        text("keyboard languages", 15f, Fonts.regular(this), top = 4, color = theme.subText)
        for (l in Languages.all) languageRow(l)

        // both at once only means something with two languages on
        val both = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(both, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val prev = column
        column = both
        toggle("type in both at once", prefs.getBoolean(Prefs.BOTH_LANGUAGES, false)) { prefs.edit().putBoolean(Prefs.BOTH_LANGUAGES, it).apply() }
        hint("suggestions and word flow from both, without switching")
        column = prev
        val showBoth = { both.visibility = if (Prefs.languages(prefs).size > 1) View.VISIBLE else View.GONE }
        showBoth()
        refreshers += showBoth

        translationSetting()

        spacer(18)
        navRow("spelling models", { modelsSummary() }) { open("models") }
        navRow("spell checker", { "how other apps check your spelling" }) {
            runCatching { startActivity(Intent("android.settings.SPELL_CHECKER_SETTINGS")) }
                .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
    }

    /**
     * Turkish <-> English translation: turning it on puts its button in the bar and downloads the model,
     * turning it off deletes the model. The line under it says how far that is; a tap tries again.
     */
    private fun translationSetting() {
        toggle("translate button", prefs.getBoolean(Prefs.TRANSLATE, false)) { on ->
            prefs.edit().putBoolean(Prefs.TRANSLATE, on).apply()
            if (on) Translation.download() else Translation.delete()
            refreshTop()
        }
        hint("Turkish ↔ English: translates the selected text or the whole message, on the phone. Tap it again to go back. " +
            "Turning it on downloads a model from Google (about 30 MB)")
        val status = text("", 14f, Fonts.regular(this), top = 4, color = if (Skin.CHANNEL) ChannelUi.accentInk(theme) else theme.accent)
        val update = {
            status.visibility = if (prefs.getBoolean(Prefs.TRANSLATE, false)) View.VISIBLE else View.GONE
            val retry = Translation.state == Translation.State.FAILED || Translation.state == Translation.State.MISSING
            status.text = when (Translation.state) {
                Translation.State.READY -> "model downloaded"
                Translation.State.DOWNLOADING -> "downloading the model…"
                Translation.State.FAILED -> "download failed · tap to try again"
                Translation.State.MISSING -> "model not downloaded · tap to download"
                Translation.State.UNKNOWN -> ""
            }
            status.setOnClickListener(if (retry) View.OnClickListener { Translation.download() } else null)
            status.isClickable = retry
        }
        update()
        refreshers += update
    }

    private fun refreshTop() = (stack.lastOrNull()?.refresh ?: rootRefresh).forEach { it() }

    private val onTranslation: () -> Unit = { refreshTop() }

    /** a language in the list: its name, dimmed when off, and what it does under it */
    private fun languageRow(l: Languages.Lang) {
        val (name, sub) = navRow(l.name, { languageSummary(l.code) }) { open("lang:${l.code}") }
        val paint = {
            val on = l.code in Prefs.languages(prefs)
            name.setTextColor(if (on) fg else theme.subText)
            sub.setTextColor(if (on) theme.accent else theme.subText)
        }
        paint()
        refreshers += paint
    }

    private fun languageSummary(code: String): String {
        if (code !in Prefs.languages(prefs)) return "off"
        ModelPacks.forLang(code)?.let { if (!ModelPacks.installed(this, it)) return "dictionary only · model not downloaded" }
        return when (code) {
            "tr" -> onNames(
                Prefs.TINYFIX to "spelling rules", Prefs.TINYFIX_CONTEXT to "context", Prefs.TINYFIX_SENTENCE to "names",
            ).joinToString(", ").ifEmpty { "dictionary only" }
            else -> if (prefs.getBoolean(Prefs.TINYFIX_EN, true)) "wrong-word & spelling fixes" else "dictionary only"
        }
    }

    /** one language: on or off first, then what it does, dimmed while it's off */
    private fun languageScreen(code: String) {
        val lang = Languages.of(code)
        val options = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun shade(on: Boolean) {
            options.alpha = if (on) 1f else 0.4f
            enableAll(options, on)
        }
        var set: (Boolean) -> Unit = {}
        set = toggle("type in ${lang.name}", code in Prefs.languages(prefs)) { on ->
            val now = Prefs.languages(prefs).toMutableList()
            if (!on && now.size <= 1 && code in now) {
                set(true)
                Toast.makeText(this, "keep at least one language on", Toast.LENGTH_SHORT).show()
                return@toggle
            }
            if (on && code !in now) now += code
            if (!on) now -= code
            prefs.edit().putString(Prefs.LANGUAGES, now.joinToString(",")).apply()
            shade(on)
        }
        hint(if (code == "tr") "Türkçe sözlük, öneriler ve kelime akışı" else "English dictionary, suggestions and word flow")

        column.addView(options, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (14 * dp).toInt()
        })
        val prev = column
        column = options
        text("spelling", 15f, Fonts.semibold(this), top = 8, color = theme.accent)
        ModelPacks.forLang(code)?.let { pack ->
            navRow("${pack.name} model", { packSummary(pack) }) { open("models") }
        }
        if (code == "tr") {
            toggle("spelling rules (tinyfix)", prefs.getBoolean(Prefs.TINYFIX, true)) { prefs.edit().putBoolean(Prefs.TINYFIX, it).apply() }
            hint("apostrophes, de/da, ki, mi, Turkish letters")
            toggle("check whole sentences", prefs.getBoolean(Prefs.TINYFIX_CONTEXT, true)) { prefs.edit().putBoolean(Prefs.TINYFIX_CONTEXT, it).apply() }
            hint("a context model looks again when you pause or end a sentence")
            toggle("capitalise names & acronyms", prefs.getBoolean(Prefs.TINYFIX_SENTENCE, true)) { prefs.edit().putBoolean(Prefs.TINYFIX_SENTENCE, it).apply() }
            hint("Ankara'ya, İstanbul'da, NATO")
        } else {
            toggle("wrong-word & spelling fixes", prefs.getBoolean(Prefs.TINYFIX_EN, true)) { prefs.edit().putBoolean(Prefs.TINYFIX_EN, it).apply() }
            hint("form → from, their → there, to → too, contractions")
        }
        column = prev
        shade(code in Prefs.languages(prefs))
    }

    // ---------------------------------------------- spelling models

    private fun packSummary(p: ModelPacks.Pack): String = when (val st = ModelPacks.state(this, p)) {
        ModelPacks.State.Installed -> "downloaded · ${ModelPacks.megabytes(p.size)}"
        ModelPacks.State.Missing -> "not downloaded · ${ModelPacks.megabytes(p.size)}"
        is ModelPacks.State.Downloading -> "downloading · ${st.done * 100 / st.total.coerceAtLeast(1)}%"
        is ModelPacks.State.Failed -> "download failed · ${st.why}"
    }

    private fun modelsSummary(): String = ModelPacks.all.joinToString(" · ") { p ->
        val lang = Languages.of(p.lang).name
        when (ModelPacks.state(this, p)) {
            ModelPacks.State.Installed -> "$lang ready"
            is ModelPacks.State.Downloading -> "$lang downloading"
            else -> "$lang not downloaded"
        }
    }

    private fun modelsScreen() {
        hint("The keyboard checks Turkish and English with these models. Without one it still suggests and corrects " +
            "from its dictionary, just with less sense of grammar.")
        for (pack in ModelPacks.all) modelBlock(pack)
        spacer(22)
        hint("Downloaded from Hugging Face at a fixed version and checked before they're used. " +
            "Apart from the translation model, this is the only time the keyboard goes online; what you type never leaves the phone.")
    }

    /** refreshes the live top screen whenever a model download progresses, finishes or is deleted */
    private val onModels: (ModelPacks.Pack) -> Unit = { refreshTop() }

    /**
     * One model: its name and what it does, how big it is and whether it's here, a progress line while it
     * downloads, and one button that downloads, cancels or deletes it (deleting asks for a second tap).
     */
    private fun modelBlock(pack: ModelPacks.Pack) {
        val lang = Languages.of(pack.lang).name
        text(pack.name, if (Skin.CHANNEL) 17f else 25f, Fonts.semilight(this), top = 18)
        text("$lang · ${pack.about}", 14f, Fonts.regular(this), top = 2, color = theme.subText)
        val status = text("", 14f, Fonts.regular(this), top = 6, color = if (Skin.CHANNEL) ChannelUi.accentInk(theme) else theme.accent)
        val bar = ProgressLine(this, theme.accent, (fg and 0x00FFFFFF) or 0x33000000)
        column.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (4 * dp).toInt()).apply { topMargin = (8 * dp).toInt() })
        var confirm = false
        lateinit var update: () -> Unit
        val action = button("", top = 10) {
            when (ModelPacks.state(this, pack)) {
                ModelPacks.State.Installed -> {
                    if (!confirm) {
                        confirm = true
                        update()
                        column.postDelayed({ if (confirm && status.isAttachedToWindow) { confirm = false; update() } }, 3000)
                    } else {
                        confirm = false
                        Engines.forget(pack)
                        ModelPacks.delete(this, pack)
                    }
                }
                is ModelPacks.State.Downloading -> ModelPacks.cancel(pack)
                else -> ModelPacks.download(this, pack)
            }
        }
        (action.layoutParams as LinearLayout.LayoutParams).width = ViewGroup.LayoutParams.WRAP_CONTENT
        action.minWidth = (140 * dp).toInt()
        text(pack.by, 12f, Fonts.regular(this), top = 8, color = note)
        update = {
            val st = ModelPacks.state(this, pack)
            status.text = packSummary(pack)
            bar.visibility = if (st is ModelPacks.State.Downloading) View.VISIBLE else View.INVISIBLE
            if (st is ModelPacks.State.Downloading) bar.progress = st.done.toFloat() / st.total.coerceAtLeast(1)
            action.text = when (st) {
                ModelPacks.State.Installed -> if (confirm) "tap again to delete" else "delete"
                is ModelPacks.State.Downloading -> "cancel"
                is ModelPacks.State.Failed -> "try again"
                ModelPacks.State.Missing -> "download"
            }
        }
        update()
        refreshers += update
    }

    private fun themeScreen() {
        choice("background", Prefs.THEME, listOf("dark" to "dark", "light" to "light", "system" to "same as the phone"), Prefs.DEFAULT_THEME)
        toggle("coloured keys", prefs.getBoolean(Prefs.COLOR_KEYS, true)) { prefs.edit().putBoolean(Prefs.COLOR_KEYS, it).apply() }
        hint("enter in the accent colour, delete in red, and pressed keys light up the keys around them. Off: plain grey keys")
        accentPicker()
    }

    private fun layoutScreen() {
        choice("keys", Prefs.LETTERS, listOf("qwerty" to "full keyboard", "t9" to "t9 keypad"), "qwerty")
        choice("height", Prefs.HEIGHT, listOf("small" to "small", "normal" to "normal", "large" to "large"), "normal")
        toggle("number row", prefs.getBoolean(Prefs.NUMBER_ROW, false)) { prefs.edit().putBoolean(Prefs.NUMBER_ROW, it).apply() }
        hint("1 to 0 above the letters")
        toggle("split in landscape", prefs.getBoolean(Prefs.SPLIT_LANDSCAPE, true)) { prefs.edit().putBoolean(Prefs.SPLIT_LANDSCAPE, it).apply() }
        hint("the letters in two halves, for typing with thumbs")
    }

    private fun soundsScreen() {
        toggle("vibrate on key press", prefs.getBoolean(Prefs.VIBRATE, true)) { prefs.edit().putBoolean(Prefs.VIBRATE, it).apply() }
        toggle("play key sounds", prefs.getBoolean(Prefs.SOUND, false)) { prefs.edit().putBoolean(Prefs.SOUND, it).apply() }
        toggle("show key preview", prefs.getBoolean(Prefs.PREVIEW, true)) { prefs.edit().putBoolean(Prefs.PREVIEW, it).apply() }
        hint("the letter pops up above your finger")
    }

    private fun privacyScreen() {
        toggle("clipboard history", prefs.getBoolean(Prefs.CLIPBOARD, true)) {
            prefs.edit().putBoolean(Prefs.CLIPBOARD, it).apply()
            if (!it) ClipStore.disable(this)
        }
        hint("turning it off forgets what was copied")
        toggle("keep typing statistics", prefs.getBoolean(Prefs.STATS, true)) { prefs.edit().putBoolean(Prefs.STATS, it).apply() }
        hint("counts only — never the words themselves")
        button("reset learned words", top = 26) {
            Engines.clearHistory(this)
            Toast.makeText(this, "learned words removed", Toast.LENGTH_SHORT).show()
        }
        text("Nothing is learned or kept from password or private fields.", 14f, Fonts.regular(this), top = 14, color = theme.subText)
    }

    // ---------------------------------------------- turning pages

    /** the page on top now: the latest sub page, or the panorama */
    private fun topView(): View? = stack.lastOrNull()?.view ?: pivot

    /**
     * Opens the screen for [route] on top: the tapped row's name flies up and grows into its title,
     * the page left behind fades back and the new page's content rises in under the title.
     */
    private fun open(route: String, animate: Boolean = true) {
        val root = metroRoot ?: return
        if (busy) return
        val source = tapped
        val sub = buildSub(route) ?: return
        val below: View = topView() ?: return
        stack += sub
        if (!animate) {
            below.visibility = View.INVISIBLE
            root.addView(sub.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            return
        }
        busy = true
        // the page below shows through while the new one comes in
        val bgOf = sub.view.background
        sub.view.background = null
        val content = sub.head.filter { it !== sub.title } + sub.scroll
        content.forEach { it.alpha = 0f }
        sub.title.alpha = 0f
        root.addView(sub.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        Turnstile.beforeFirstDraw(sub.view) {
            val spec = source?.takeIf { it.isShown }?.let { Fly.spec(it) }
            sub.from = source
            if (spec != null) {
                // the name leaves its row and becomes the title
                source!!.alpha = 0f
                Fly.from(sub.title, spec)
            } else {
                sub.title.alpha = 1f
                Fly.contentIn(listOf(sub.title), delay = 60)
            }
            Fly.pageOut(below)
            Fly.contentIn(content) {
                below.visibility = View.INVISIBLE
                Fly.settle(below)
                source?.alpha = 1f
                sub.view.background = bgOf
                busy = false
            }
        }
    }

    /** back a page: the title shrinks back into its row as the page below comes forward again */
    private fun goBack() {
        val root = metroRoot ?: return
        val top = stack.removeAt(stack.size - 1)
        val below = topView() ?: return
        busy = true
        (stack.lastOrNull()?.refresh ?: rootRefresh).forEach { it() }
        below.visibility = View.VISIBLE
        val src = top.from
        val spec = src?.takeIf { it.isShown }?.let { Fly.spec(it) }
        top.view.background = null
        Fly.contentOut(top.head.filter { it !== top.title } + top.scroll)
        var finished = false
        val done = {
            if (!finished) {
                finished = true
                src?.alpha = 1f
                root.removeView(top.view)
                busy = false
            }
        }
        if (spec != null) {
            src.alpha = 0f
            Fly.to(top.title, spec) { src.alpha = 1f }
        } else {
            Fly.contentOut(listOf(top.title))
        }
        Fly.pageIn(below, end = done)
    }

    /** opens another activity: the page fades back, and the activity's title grows out of the row */
    private fun launch(cls: Class<*>) {
        if (busy || leftForActivity) return
        val page = topView() ?: return
        val source = tapped
        val spec = source?.takeIf { it.isShown }?.let { Fly.spec(it) }
        launchSource = source
        leftForActivity = true
        // the page fades while the activity starts, so there's no blank moment between them
        Fly.pageOut(page, duration = 180)
        startActivity(Intent(this, cls).apply { if (spec != null) putExtra(MetroPage.EXTRA_FLY, spec) })
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    /** the rows of the page on top now, for fading back in */
    private fun pageRows(): List<View> {
        val top = stack.lastOrNull() ?: return pivot?.turnstileTargets().orEmpty()
        return top.head + Turnstile.visibleRows(top.scroll)
    }

    override fun onDestroy() {
        ModelPacks.unlisten(onModels)
        Translation.unlisten(onTranslation)
        super.onDestroy()
    }

    override fun onStop() {
        super.onStop()
        // Out of sight now: set the page up as the other activity will leave it on the way back,
        // with only the name its title shrinks back into showing, so the two meet without a seam.
        if (!leftForActivity) return
        topView()?.let { Fly.settle(it) }
        val src = launchSource
        val row = src?.parent as? ViewGroup
        returning = pageRows().onEach { it.alpha = 0f }
        returningParts = emptyList()
        if (src != null && row != null) {
            row.alpha = 1f
            returningParts = (0 until row.childCount).map { row.getChildAt(it) }.filter { it !== src }.onEach { it.alpha = 0f }
        }
    }

    /** fades the page back in around the name the other activity's title came back into */
    private fun comeBack() {
        val views = returning.filter { it.alpha == 0f } + returningParts
        returning = emptyList()
        returningParts = emptyList()
        launchSource = null
        if (views.isEmpty()) { topView()?.let { Fly.pageIn(it, delay = 0) }; return }
        views.forEachIndexed { i, v ->
            v.animate().cancel()
            v.animate().alpha(1f).setStartDelay(min(i, 8) * 18L).setDuration(260).setInterpolator(Fly.EASE).start()
        }
    }

    // ---------------------------------------------- Metro rows

    /**
     * A Windows Phone settings item: the name large, what it's set to under it in the accent
     * colour, the whole row tilting under the finger. Returns the two lines.
     */
    private fun navRow(title: String, summary: () -> String, onClick: () -> Unit): Pair<TextView, TextView> {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (9 * dp).toInt(), 0, (11 * dp).toInt())
            isClickable = true
        }
        val name = TextView(this).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 25f)
            typeface = Fonts.semilight(this@SettingsActivity)
            setTextColor(fg)
            includeFontPadding = false
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
        }
        val sub = TextView(this).apply {
            text = summary()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Fonts.regular(this@SettingsActivity)
            setTextColor(theme.accent)
            includeFontPadding = false
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (3 * dp).toInt(), 0, 0)
        }
        box.addView(name)
        box.addView(sub)
        box.setOnClickListener { tapped = name; onClick(); tapped = null }
        box.contentDescription = title
        Tilt.attach(box)
        refreshers += { sub.text = summary() }
        column.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return name to sub
    }

    /** a small grey line under a setting */
    private fun hint(s: String) = text(s, 13f, Fonts.regular(this), top = 0, color = note)

    private fun spacer(h: Int) = column.addView(View(this), LinearLayout.LayoutParams(1, (h * dp).toInt()))

    private fun enableAll(v: View, on: Boolean) {
        v.isEnabled = on
        if (v is ViewGroup) for (i in 0 until v.childCount) enableAll(v.getChildAt(i), on)
    }

    private fun addTestField(top: Int) {
        val field = EditText(this).apply {
            hint = "type here to test"
            setHintTextColor(if (Skin.CHANNEL) theme.subText else 0xFF8C8C8C.toInt())
            setTextColor(0xFF000000.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Fonts.regular(this@SettingsActivity)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
            // Windows Phone text box: pale when idle, white with an accent edge while typing
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                    setColor(0xFFFFFFFF.toInt())
                    setStroke((2 * dp).toInt(), theme.accent)
                })
                addState(intArrayOf(), GradientDrawable().apply {
                    setColor(if (theme.dark) 0xFFCCCCCC.toInt() else 0xFFFFFFFF.toInt())
                    setStroke((2 * dp).toInt(), if (theme.dark) 0xFFCCCCCC.toInt() else 0xFFB0B0B0.toInt())
                })
            }
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
            contentDescription = "test field"
            if (Skin.CHANNEL) ChannelUi.styleInput(this, theme, dp)
        }
        column.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (top * dp).toInt() })
    }

    // ------------------------------------------------------------------ Channel look (Skin.CHANNEL)

    private fun buildChannel() {
        rootRefresh.clear()
        refreshers = rootRefresh
        scroll = ScrollView(this)
        ChannelUi.pageBackground(scroll, theme, dp)
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // the bar at the end runs from edge to edge, out over the side padding
            setPadding(ChannelUi.side(dp), (12 * dp).toInt(), ChannelUi.side(dp), 0)
            clipToPadding = false
        }
        page = column
        scroll.addView(column)
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(i.left, i.top, i.right, i.bottom)
            }
            insets
        }
        setContentView(scroll)
        ChannelUi.systemBars(this, theme)
        ChannelUi.pageTitle(this, page, theme, dp, applicationInfo.loadLabel(packageManager).toString(), "settings")

        setupHeader = header("setup")
        setupCard = column
        status = text("", 15f, Fonts.regular(this), color = theme.subText)
        enableBtn = button("enable keyboard") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        chooseBtn = button("choose ${ChannelUi.NAME}") {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        }

        header("try it")
        addTestField(top = 6)

        val note = (fg and 0x00FFFFFF) or 0x99000000.toInt()
        val activeLangs = Prefs.languages(prefs)

        header("languages")
        for (l in Languages.all) {
            toggle(l.name, l.code in activeLangs) { on ->
                val now = Prefs.languages(prefs).toMutableList()
                if (on && l.code !in now) now += l.code
                if (!on) now -= l.code
                if (now.isEmpty()) now += "en"
                prefs.edit().putString(Prefs.LANGUAGES, now.joinToString(",")).apply()
                recreate()
            }
        }
        if (activeLangs.size > 1) {
            toggle("both languages at once", prefs.getBoolean(Prefs.BOTH_LANGUAGES, false)) { prefs.edit().putBoolean(Prefs.BOTH_LANGUAGES, it).apply() }
            text("suggest and flow both without switching", 13f, Fonts.regular(this), top = 2, color = note)
        }
        translationSetting()

        header("spelling")
        toggle("suggestions", prefs.getBoolean(Prefs.SUGGESTIONS, true)) { prefs.edit().putBoolean(Prefs.SUGGESTIONS, it).apply() }
        toggle("autocorrect", prefs.getBoolean(Prefs.AUTOCORRECT, true)) { prefs.edit().putBoolean(Prefs.AUTOCORRECT, it).apply() }
        if ("tr" in activeLangs) {
            toggle("turkish rules (tinyfix)", prefs.getBoolean(Prefs.TINYFIX, true)) { prefs.edit().putBoolean(Prefs.TINYFIX, it).apply() }
            text("apostrophes, de/da, ki, mi, accents", 13f, Fonts.regular(this), top = 2, color = note)
            toggle("sentence context model", prefs.getBoolean(Prefs.TINYFIX_CONTEXT, true)) { prefs.edit().putBoolean(Prefs.TINYFIX_CONTEXT, it).apply() }
            toggle("capitalise names & acronyms", prefs.getBoolean(Prefs.TINYFIX_SENTENCE, true)) { prefs.edit().putBoolean(Prefs.TINYFIX_SENTENCE, it).apply() }
        }
        if ("en" in activeLangs) {
            toggle("english wrong-word fixes", prefs.getBoolean(Prefs.TINYFIX_EN, true)) { prefs.edit().putBoolean(Prefs.TINYFIX_EN, it).apply() }
            text("form → from, their → there, to → too", 13f, Fonts.regular(this), top = 2, color = note)
        }
        toggle("auto-capitalise sentences", prefs.getBoolean(Prefs.AUTOCAP, true)) { prefs.edit().putBoolean(Prefs.AUTOCAP, it).apply() }
        toggle("double-space for period", prefs.getBoolean(Prefs.DOUBLE_SPACE, true)) { prefs.edit().putBoolean(Prefs.DOUBLE_SPACE, it).apply() }
        toggle("learn new words", prefs.getBoolean(Prefs.LEARN, true)) { prefs.edit().putBoolean(Prefs.LEARN, it).apply() }
        button("system spell checker") {
            runCatching { startActivity(Intent("android.settings.SPELL_CHECKER_SETTINGS")) }
                .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }

        header("typing")
        toggle("word flow", prefs.getBoolean(Prefs.WORD_FLOW, true)) { prefs.edit().putBoolean(Prefs.WORD_FLOW, it).apply() }
        toggle("clipboard history", prefs.getBoolean(Prefs.CLIPBOARD, true)) {
            prefs.edit().putBoolean(Prefs.CLIPBOARD, it).apply()
            if (!it) ClipStore.disable(this)
        }
        toggle("typing statistics", prefs.getBoolean(Prefs.STATS, true)) { prefs.edit().putBoolean(Prefs.STATS, it).apply() }
        toggle("key preview", prefs.getBoolean(Prefs.PREVIEW, true)) { prefs.edit().putBoolean(Prefs.PREVIEW, it).apply() }
        toggle("vibrate", prefs.getBoolean(Prefs.VIBRATE, true)) { prefs.edit().putBoolean(Prefs.VIBRATE, it).apply() }
        toggle("key sounds", prefs.getBoolean(Prefs.SOUND, false)) { prefs.edit().putBoolean(Prefs.SOUND, it).apply() }

        header("look")
        choice("theme", Prefs.THEME, listOf("dark" to "dark", "light" to "light", "system" to "system"), Prefs.DEFAULT_THEME)
        accentPicker()
        choice("layout", Prefs.LETTERS, listOf("qwerty" to "full keyboard", "t9" to "t9 keypad"), "qwerty")
        choice("height", Prefs.HEIGHT, listOf("small" to "small", "normal" to "normal", "large" to "large"), "normal")
        toggle("number row", prefs.getBoolean(Prefs.NUMBER_ROW, false)) { prefs.edit().putBoolean(Prefs.NUMBER_ROW, it).apply() }
        toggle("split in landscape", prefs.getBoolean(Prefs.SPLIT_LANDSCAPE, true)) { prefs.edit().putBoolean(Prefs.SPLIT_LANDSCAPE, it).apply() }

        header("data")
        button("personal dictionary") { startActivity(Intent(this, DictionaryActivity::class.java)) }
        button("text shortcuts") { startActivity(Intent(this, ShortcutsActivity::class.java)) }
        button("typing statistics") { startActivity(Intent(this, StatsActivity::class.java)) }
        button("reset learned words") {
            Engines.clearHistory(this)
            android.widget.Toast.makeText(this, "learned words removed", android.widget.Toast.LENGTH_SHORT).show()
        }

        header("from your phone")
        phoneToggles(note)

        header("spelling models")
        for (pack in ModelPacks.all) modelBlock(pack)

        header("about")
        text(
            "Selawik (Microsoft, OFL) · FrequencyWords (CC BY-SA 4.0)\n" +
                "tinyfix-tr (Zemberek, Apache 2.0) · tinyfix-en (MIT)\n" +
                "What you type never leaves the phone; it goes online only to download a spelling or translation model you ask for. " +
                "Nothing is saved in password or private fields.",
            13f, Fonts.regular(this), color = theme.subText,
        )
        page.addView(ChannelBar(this, theme), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (92 * dp).toInt()).apply {
            topMargin = (28 * dp).toInt()
            leftMargin = -ChannelUi.side(dp)
            rightMargin = -ChannelUi.side(dp)
        })
    }

    private fun updateStatus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        val selected = current.startsWith("$packageName/")
        val name = if (Skin.CHANNEL) ChannelUi.NAME else "tiletype keyboard"
        status?.text = when {
            selected -> "$name is active"
            enabled -> "enabled — choose $name"
            else -> "not enabled yet"
        }
        enableBtn?.visibility = if (enabled) View.GONE else View.VISIBLE
        chooseBtn?.visibility = if (selected) View.GONE else View.VISIBLE
        setupHeader?.visibility = if (selected) View.GONE else View.VISIBLE
        setupCard?.visibility = if (selected) View.GONE else View.VISIBLE
        status?.visibility = if (selected) View.GONE else View.VISIBLE
    }

    private val fg get() = if (Skin.CHANNEL) ChannelUi.ink(theme) else if (theme.dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()

    private fun text(s: String, sp: Float, tf: android.graphics.Typeface, top: Int = 0, color: Int = fg, parent: LinearLayout = column): TextView =
        TextView(this).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = tf
            setTextColor(color)
            includeFontPadding = false
            parent.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (top * dp).toInt() })
        }

    private fun header(s: String): TextView {
        if (Skin.CHANNEL) {
            // a soft grey caption over a white card; what follows goes into the card
            val (title, card) = ChannelUi.section(this, page, theme, dp, s)
            column = card
            return title
        }
        return text(s, 32f, Fonts.light(this), top = 28, color = theme.accent)
    }

    private fun button(label: String, top: Int = if (Skin.CHANNEL) 6 else 10, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Fonts.semibold(this@SettingsActivity)
            setTextColor(fg)
            gravity = Gravity.CENTER
            minHeight = (48 * dp).toInt()
            // Windows Phone button: a 2dp frame, filled with the accent while pressed
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply { setStroke((2 * dp).toInt(), theme.accent); setColor(theme.accent) })
                addState(intArrayOf(), GradientDrawable().apply { setStroke((2 * dp).toInt(), fg); setColor(0) })
            }
            setPadding((18 * dp).toInt(), 0, (18 * dp).toInt(), 0)
            if (Skin.CHANNEL) ChannelUi.styleButton(this, theme, dp)
            setOnClickListener { onClick() }
            column.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (top * dp).toInt() })
        }

    /** what the keyboard may use from the phone: autofill, contacts, SMS codes */
    private fun phoneToggles(note: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            toggle("autofill sign-ins", prefs.getBoolean(Prefs.AUTOFILL, true)) { prefs.edit().putBoolean(Prefs.AUTOFILL, it).apply() }
            text("passwords from your autofill service", 13f, Fonts.regular(this), top = 2, color = note)
        }
        toggle("contacts with @", PhoneData.contactsOn(this, prefs)) { on ->
            prefs.edit().putBoolean(Prefs.MENTIONS, on).apply()
            if (on) askFor(android.Manifest.permission.READ_CONTACTS, CONTACTS_ASKED, REQUEST_CONTACTS)
            else PhoneData.forgetContacts(this)
        }
        text("type @name to insert a contact", 13f, Fonts.regular(this), top = 2, color = note)
        if (SmsSupport.ENABLED) {
            toggle("sms codes", SmsSupport.isOn(this, prefs)) { on ->
                prefs.edit().putBoolean(Prefs.SMS_CODES, on).apply()
                if (on) askFor(SmsSupport.PERMISSION, SMS_ASKED, REQUEST_SMS)
                else SmsSupport.forget(this)
            }
            text("one-time codes from recent texts", 13f, Fonts.regular(this), top = 2, color = note)
        }
    }

    /** asks for [perm]; once refused for good, only the app's system settings can allow it */
    private fun askFor(perm: String, askedKey: String, request: Int) {
        if (PhoneData.hasPermission(this, perm)) return
        if (prefs.getBoolean(askedKey, false) && !shouldShowRequestPermissionRationale(perm)) {
            android.widget.Toast.makeText(this, "allow it under permissions", android.widget.Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)))
            return
        }
        prefs.edit().putBoolean(askedKey, true).apply()
        requestPermissions(arrayOf(perm), request)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CONTACTS || (SmsSupport.ENABLED && requestCode == REQUEST_SMS)) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
            // refused: the toggle goes back off
            if (!granted) {
                prefs.edit().putBoolean(if (requestCode == REQUEST_CONTACTS) Prefs.MENTIONS else Prefs.SMS_CODES, false).apply()
                recreate()
            }
        }
    }

    private fun syncPhonePermissions() {
        // back from the app's system settings with a permission given: the toggles show it
        val contactsGranted = PhoneData.hasPermission(this, android.Manifest.permission.READ_CONTACTS)
        val smsGranted = SmsSupport.ENABLED && PhoneData.hasPermission(this, SmsSupport.PERMISSION)
        if (shownContacts != null && (shownContacts != contactsGranted || shownSms != smsGranted)) recreate()
        shownContacts = contactsGranted
        shownSms = smsGranted
    }

    private var shownContacts: Boolean? = null
    private var shownSms: Boolean? = null

    private fun choice(title: String, key: String, options: List<Pair<String, String>>, def: String) {
        if (!Skin.CHANNEL) { listPicker(title, key, options, def); return }
        text(title, 15f, Fonts.regular(this), top = 14, color = theme.subText)
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(row)
        fun render() {
            row.removeAllViews()
            val cur = prefs.getString(key, def)
            // the options as tiles side by side, the chosen one ringed
            ChannelUi.options(this, row, theme, dp, options.map { it.second to (it.first == cur) }) { i ->
                prefs.edit().putString(key, options[i].first).apply()
                if (key == Prefs.THEME) recreate() else render()
            }
        }
        render()
    }

    /**
     * The Windows Phone ListPicker: a framed box showing the current choice. Tapped, the page fades
     * back and a white list of every option opens out of the box over it, the current one in the
     * accent and right where the box was; a pick (or a tap beside it, or back) folds it up again.
     */
    private fun listPicker(title: String, key: String, options: List<Pair<String, String>>, def: String) {
        text(title, 15f, Fonts.regular(this), top = 16, color = theme.subText)
        val idle = if (theme.dark) 0xBFFFFFFF.toInt() else 0xBF000000.toInt()
        val box = pickerItem("").apply {
            setTextColor(fg)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply {
                    setStroke((2 * dp).toInt(), theme.accent); setColor(0xFFFFFFFF.toInt())
                })
                addState(intArrayOf(), GradientDrawable().apply { setStroke((2 * dp).toInt(), idle) })
            }
        }
        fun show() {
            val cur = prefs.getString(key, def) ?: def
            val label = options.firstOrNull { it.first == cur }?.second ?: options.first().second
            box.text = label
            box.contentDescription = "$title: $label"
        }
        show()
        box.setOnClickListener { openPicker(box, title, key, options, def) { show() } }
        column.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (6 * dp).toInt()
        })
    }

    private fun pickerItem(label: String) = TextView(this).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
        typeface = Fonts.regular(this@SettingsActivity)
        includeFontPadding = false
        setSingleLine()
        setPadding((12 * dp).toInt(), (11 * dp).toInt(), (12 * dp).toInt(), (11 * dp).toInt())
    }

    private fun openPicker(
        anchor: View, title: String, key: String, options: List<Pair<String, String>>, def: String, changed: () -> Unit,
    ) {
        val root = metroRoot ?: return
        if (pickerClose != null || busy) return
        val cur = prefs.getString(key, def) ?: def
        val selIndex = options.indexOfFirst { it.first == cur }.coerceAtLeast(0)
        val layer = FrameLayout(this)
        // the page fades back behind the list
        val scrim = View(this).apply {
            setBackgroundColor((theme.background and 0x00FFFFFF) or (0xC0 shl 24))
            alpha = 0f
            isClickable = true
        }
        layer.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val panel = RevealBox(this, 0xFFFFFFFF.toInt(), theme.accent, 2 * dp)
        val items = options.mapIndexed { i, (value, label) ->
            pickerItem(label).apply {
                setTextColor(if (i == selIndex) theme.accent else 0xFF000000.toInt())
                contentDescription = "$title: $label"
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply { setColor(0x1F000000) })
                }
                tag = value
            }.also { panel.addView(it) }
        }
        // where the box is, in the root's coordinates
        val a = IntArray(2); val r = IntArray(2)
        anchor.getLocationInWindow(a); root.getLocationInWindow(r)
        // (the layer sits inside the root's padding for the system bars)
        val ax = a[0] - r[0] - root.paddingLeft; val ay = a[1] - r[1] - root.paddingTop
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(anchor.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val itemH = items.first().measuredHeight
        val ph = panel.measuredHeight
        val topSafe = (12 * dp).toInt()
        val bottomSafe = root.height - root.paddingTop - root.paddingBottom - (12 * dp).toInt()
        // the current choice lands right on the box; the list moves only to stay on the screen
        var top = ay - selIndex * itemH
        if (top + ph > bottomSafe) top = bottomSafe - ph
        if (top < topSafe) top = topSafe
        val fit = min(ph, bottomSafe - topSafe)
        val scroller = ScrollView(this).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        // the box itself does the framing, so the list scrolls inside it when it's too long
        layer.addView(panel.apply { removeAllViews() }, FrameLayout.LayoutParams(anchor.width, fit).apply { leftMargin = ax; topMargin = top })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        items.forEach { list.addView(it) }
        scroller.addView(list)
        panel.addView(scroller, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (ph > fit) scroller.post { scroller.scrollTo(0, (selIndex * itemH - (ay - top)).coerceAtLeast(0)) }
        // it opens out of the box: from the box's own band to the whole list
        panel.from((ay - top).toFloat(), (ay - top + anchor.height).toFloat())
        panel.reveal = 0f
        root.addView(layer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        scrim.animate().alpha(1f).setDuration(220).start()
        val opening = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 300
            interpolator = Turnstile.EASE_OUT
            addUpdateListener { panel.reveal = it.animatedValue as Float }
            start()
        }
        items.forEachIndexed { i, item ->
            if (i == selIndex) return@forEachIndexed
            item.alpha = 0f
            item.translationY = (if (i < selIndex) 10 else -10) * dp
            item.animate().alpha(1f).translationY(0f).setStartDelay(60L + abs(i - selIndex) * 30L).setDuration(220)
                .setInterpolator(Turnstile.EASE_OUT).start()
        }

        fun close(pick: String?) {
            if (pickerClose == null) return
            pickerClose = null
            opening.cancel()
            val newSel = if (pick != null) options.indexOfFirst { it.first == pick } else selIndex
            // the choice turns the accent, then the list folds back into the box
            if (pick != null) items.forEachIndexed { i, it -> it.setTextColor(if (i == newSel) theme.accent else 0xFF000000.toInt()) }
            val itemTop = items[newSel].top - scroller.scrollY
            panel.from(itemTop.toFloat(), (itemTop + anchor.height).toFloat())
            items.forEachIndexed { i, item -> if (i != newSel) item.animate().alpha(0f).setStartDelay(0).setDuration(120).start() }
            scrim.animate().alpha(0f).setStartDelay(60).setDuration(200).start()
            ValueAnimator.ofFloat(panel.reveal, 0f).apply {
                duration = 200
                startDelay = 40
                interpolator = android.view.animation.AccelerateInterpolator(1.5f)
                addUpdateListener { panel.reveal = it.animatedValue as Float }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (pick != null && pick != cur) {
                            prefs.edit().putString(key, pick).apply()
                            if (key == Prefs.THEME) { recreate(); return }
                            changed()
                            refreshers.forEach { it() }
                        }
                        // let the box show the new choice before the list goes, so nothing blinks
                        root.post { root.removeView(layer) }
                    }
                })
                start()
            }
        }
        pickerClose = { close(null) }
        scrim.setOnClickListener { close(null) }
        items.forEach { item -> item.setOnClickListener { close(item.tag as String) } }
    }

    private fun accentPicker() {
        text("accent colour", 15f, Fonts.regular(this), top = if (Skin.CHANNEL) 14 else 22, color = theme.subText)
        if (Skin.CHANNEL) {
            ChannelUi.swatches(this, column, theme, dp, Accents.all, prefs.getString(Prefs.ACCENT, Accents.DEFAULT)) { name ->
                prefs.edit().putString(Prefs.ACCENT, name).apply(); recreate()
            }
            return
        }
        val grid = GridLayout(this).apply { columnCount = 5 }
        val cur = prefs.getString(Prefs.ACCENT, Accents.DEFAULT)
        // five tiles to a row across the page, as the phone's accent picker had them
        val size = (((resources.displayMetrics.widthPixels - 2 * side) / 5f) - 8 * dp).toInt().coerceAtMost((72 * dp).toInt())
        for ((name, color) in Accents.all) {
            val v = object : View(this) {
                val p = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 3 * dp; this.color = fg }
                override fun onDraw(c: Canvas) {
                    c.drawColor(color)
                    if (name == cur) c.drawRect(1.5f * dp, 1.5f * dp, width - 1.5f * dp, height - 1.5f * dp, p)
                }
            }
            v.contentDescription = name
            v.setOnClickListener { prefs.edit().putString(Prefs.ACCENT, name).apply(); recreate() }
            grid.addView(v, GridLayout.LayoutParams().apply { width = size; height = size; setMargins((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt()) })
        }
        column.addView(grid)
    }

    /** a toggle row; returns a way to set it again without calling [onChange] (metro look) */
    private fun toggle(label: String, initial: Boolean, onChange: (Boolean) -> Unit): (Boolean) -> Unit {
        if (Skin.CHANNEL) { ChannelUi.toggle(this, column, theme, dp, label, initial, onChange); return {} }
        // the setting's name, large, with its switch beside it: the switch itself says on or off
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (14 * dp).toInt(), 0, (8 * dp).toInt())
        }
        val name = TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Fonts.semilight(this@SettingsActivity)
            setTextColor(fg)
            includeFontPadding = false
        }
        val sw = MetroToggle(this, theme.accent, fg, theme)
        sw.checked = initial
        sw.onCheckedChange = { on -> onChange(on) }
        row.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = (16 * dp).toInt() })
        row.addView(sw, LinearLayout.LayoutParams((64 * dp).toInt(), (30 * dp).toInt()))
        row.setOnClickListener { sw.toggleUser() }
        sw.contentDescription = label
        column.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return { on -> sw.checked = on }
    }

    companion object {
        private const val REQUEST_CONTACTS = 2
        private const val REQUEST_SMS = 3
        private const val CONTACTS_ASKED = "contacts_asked"
        private const val SMS_ASKED = "sms_asked"
        private const val STATE_PAGE = "pivot_page"
        private const val STATE_STACK = "page_stack"
    }
}

/**
 * Authentic Windows Phone 8 / 8.1 Metro ToggleSwitch:
 * - Crisp 2dp rectangular track border with 2dp interior gap before the accent fill
 * - Solid vertical thumb (12dp wide, full height projecting past the track) with a 2dp background
 *   cutout separating it from the track and fill
 * - Smooth animated slide on tap and live thumb tracking on horizontal drag
 *
 * In the channel look (Skin.CHANNEL) a bevelled silver capsule instead.
 */
/** a thin progress line: the accent fills [progress] of a faint track */
class ProgressLine(ctx: Context, private val fill: Int, private val track: Int) : View(ctx) {
    private val p = Paint()
    var progress = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }

    override fun onDraw(c: Canvas) {
        p.color = track
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
        p.color = fill
        c.drawRect(0f, 0f, width * progress, height.toFloat(), p)
    }
}

/**
 * A white box with an accent frame that opens out of a band of itself: [reveal] 0 shows just the
 * band [from] gave, 1 the whole box. Its children show only inside.
 */
class RevealBox(ctx: Context, private val fill: Int, private val stroke: Int, private val strokeW: Float) : LinearLayout(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var top0 = 0f
    private var bottom0 = 0f
    var reveal = 1f
        set(v) { field = v; invalidate() }

    init { orientation = VERTICAL; setWillNotDraw(false) }

    fun from(top: Float, bottom: Float) { top0 = top; bottom0 = bottom }

    override fun dispatchDraw(c: Canvas) {
        val t = top0 + (0f - top0) * reveal
        val b = bottom0 + (height - bottom0) * reveal
        p.style = Paint.Style.FILL
        p.color = fill
        c.drawRect(0f, t, width.toFloat(), b, p)
        c.save()
        c.clipRect(0f, t, width.toFloat(), b)
        super.dispatchDraw(c)
        c.restore()
        p.style = Paint.Style.STROKE
        p.strokeWidth = strokeW
        p.color = stroke
        c.drawRect(strokeW / 2f, t + strokeW / 2f, width - strokeW / 2f, b - strokeW / 2f, p)
    }
}

class MetroToggle(ctx: Context, private val accent: Int, private val fg: Int, theme: MetroTheme? = null) : View(ctx) {
    /** optional callback invoked only on user tap/drag via [toggleUser] or touch drag */
    var onCheckedChange: ((Boolean) -> Unit)? = null

    var checked = false
        set(v) {
            val was = field
            field = v
            slide(v, animate = was != v && isAttachedToWindow)
            invalidate()
        }

    fun toggleUser() {
        val next = !checked
        checked = next
        onCheckedChange?.invoke(next)
    }

    private val dp = resources.displayMetrics.density
    private val bg = theme?.let { if (it.dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        ?: if (fg == 0xFFFFFFFF.toInt()) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    private val stroke = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f * dp }
    private val fill = Paint()

    // ------------------------------------------------------------------ the channel capsule

    private val ch: MetroTheme by lazy { theme ?: MetroTheme.create(false, accent) }
    private val soft = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val box = RectF()
    /** where the knob/thumb is, 0 (off, left) to 1 (on, right) */
    private var pos = 0f
    private var anim: ValueAnimator? = null
    private val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var startPos = 0f
    private var dragging = false

    private fun slide(on: Boolean, animate: Boolean) {
        anim?.cancel()
        val to = if (on) 1f else 0f
        if (!animate) { pos = to; return }
        anim = ValueAnimator.ofFloat(pos, to).apply {
            duration = if (Skin.CHANNEL) 160 else 135
            interpolator = DecelerateInterpolator(2f)
            addUpdateListener { pos = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (Skin.CHANNEL || onCheckedChange == null) return super.onTouchEvent(ev)
        if (!isEnabled) return false
        val travel = (width - 12f * dp).coerceAtLeast(1f)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                startPos = pos
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                if (!dragging && abs(dx) > touchSlop * 0.5f) {
                    dragging = true
                    anim?.cancel()
                }
                if (dragging) {
                    pos = (startPos + dx / travel).coerceIn(0f, 1f)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (dragging) {
                    val next = pos >= 0.5f
                    val changed = next != checked
                    checked = next
                    if (!changed) slide(next, animate = true)
                    if (changed) onCheckedChange?.invoke(next)
                } else {
                    toggleUser()
                }
                dragging = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                dragging = false
                slide(checked, animate = true)
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun drawChannel(c: Canvas) {
        val t = ch
        val w = width.toFloat()
        val h = height.toFloat()
        val trackH = minOf(h - 4f * dp, w * 0.62f)
        val r = trackH / 2
        box.set(1.5f * dp, (h - trackH) / 2, w - 1.5f * dp, (h + trackH) / 2)
        // shadow, frame, then the sunken track: darker at the top, filling with the accent
        soft.shader = null
        soft.color = ChannelArt.shadow(t)
        box.offset(0f, 1f * dp); c.drawRoundRect(box, r, r, soft); box.offset(0f, -1f * dp)
        soft.color = if (pos > 0.5f) ChannelArt.mix(ChannelArt.frame(t), t.accent, 0.55f) else ChannelArt.frame(t)
        c.drawRoundRect(box, r, r, soft)
        box.inset(1f * dp, 1f * dp)
        val top = ChannelArt.mix(ChannelArt.barBottom(t), t.accent, pos)
        val bottom = ChannelArt.mix(ChannelArt.barTop(t), ChannelArt.mix(t.accent, 0xFFFFFFFF.toInt(), 0.25f), pos)
        soft.shader = LinearGradient(0f, box.top, 0f, box.bottom, top, bottom, Shader.TileMode.CLAMP)
        c.drawRoundRect(box, r - dp, r - dp, soft)
        soft.shader = null
        // the knob: a white disc lit from above, with a hairline frame
        val kr = r - 2.5f * dp
        val cx = box.left + 1.5f * dp + kr + (box.width() - 3f * dp - 2 * kr) * pos
        val cy = box.centerY()
        soft.color = ChannelArt.shadow(t)
        c.drawCircle(cx, cy + 1.2f * dp, kr, soft)
        soft.shader = LinearGradient(0f, cy - kr, 0f, cy + kr,
            if (t.dark) 0xFF5A5E63.toInt() else 0xFFFFFFFF.toInt(),
            if (t.dark) 0xFF3E4146.toInt() else 0xFFDDE0E3.toInt(), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, kr, soft)
        soft.shader = null
        line.color = ChannelArt.frame(t)
        line.strokeWidth = 1f * dp
        c.drawCircle(cx, cy, kr - 0.5f * dp, line)
        line.color = ChannelArt.bevel(t)
        c.drawCircle(cx, cy, kr - 1.6f * dp, line)
    }

    override fun onDraw(c: Canvas) {
        if (Skin.CHANNEL) { drawChannel(c); return }
        val w = width.toFloat()
        val h = height.toFloat()
        val bw = 2f * dp
        val gap = 2f * dp
        val thumbW = 12f * dp
        val trackH = minOf(20f * dp, h - 6f * dp)
        val trackTop = (h - trackH) / 2f
        val trackBottom = trackTop + trackH

        // 1. Crisp 2dp outer border around the track
        stroke.color = fg
        stroke.strokeWidth = bw
        val half = bw / 2f
        c.drawRect(half, trackTop + half, w - half, trackBottom - half, stroke)

        // 2. Accent fill inside the track, separated by a 2dp inner gap from border and thumb
        val thumbX = pos * (w - thumbW)
        val innerL = bw + gap
        val innerT = trackTop + bw + gap
        val innerR = minOf(w - bw - gap, thumbX - gap)
        val innerB = trackBottom - bw - gap
        if (innerR > innerL && innerB > innerT) {
            fill.color = accent
            c.drawRect(innerL, innerT, innerR, innerB, fill)
        }

        // 3. Background cutout around the thumb so it cleanly parts from the border and fill
        fill.color = bg
        c.drawRect((thumbX - gap).coerceAtLeast(0f), 0f, (thumbX + thumbW + gap).coerceAtMost(w), h, fill)

        // 4. Solid vertical thumb projecting above and below the track
        fill.color = fg
        c.drawRect(thumbX, 0f, thumbX + thumbW, h, fill)
    }
}

/**
 * The settings pieces of the channel look (Skin.CHANNEL only), drawn with [ChannelArt]: the
 * pinstriped page, grey captions over white cards that group a section's rows, tile buttons and
 * option tiles that light the accent ring when pressed or chosen, capsule toggles. Every activity
 * of the settings app builds from these so the pages match; the metro look never calls them.
 */
internal object ChannelUi {
    /** the keyboard's name in running text */
    const val NAME = "channel keyboard"

    /** room left around a tile for its accent ring and shadow, inside the view's bounds */
    fun margin(dp: Float): Float = 4.5f * dp
    private fun m(dp: Float): Int = margin(dp).toInt()
    /** the page's side padding */
    fun side(dp: Float): Int = (12 * dp).toInt()

    /** text on cards: a deeper grey than the theme's labels, to read well at small sizes */
    fun ink(t: MetroTheme): Int = if (t.dark) t.text else 0xFF56595E.toInt()
    /** the accent as a text colour: darkened on light pages, where sky blue alone is too pale */
    fun accentInk(t: MetroTheme): Int = if (t.dark) t.accent else ChannelArt.mix(t.accent, 0xFF000000.toInt(), 0.25f)
    /** the face of a card, and of tiles on it */
    fun cardFace(t: MetroTheme): Int = t.letterKey
    fun tileFace(t: MetroTheme): Int = if (t.dark) t.functionKey else 0xFFF3F4F5.toInt()

    /** The pinstriped field, fixed behind the scrolling page. */
    class Stripes(private val theme: MetroTheme, private val dp: Float) : Drawable() {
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
     * A [ChannelArt.tile] filling the view less [margin]. [ring] keeps the accent ring on (a chosen
     * option); [pressable] tints the face and rings it while pressed, [focusRing] while focused.
     */
    class Tile(
        private val theme: MetroTheme, private val dp: Float, private val face: Int,
        private val ring: Float = 0f, private val pressable: Boolean = false, private val focusRing: Boolean = false,
        private val radius: Float? = null,
    ) : Drawable() {
        private val r = RectF()
        private var pressed = false
        private var focused = false

        override fun draw(c: Canvas) {
            val mg = margin(dp)
            r.set(bounds.left + mg, bounds.top + mg, bounds.right - mg, bounds.bottom - mg)
            if (r.width() <= 0f || r.height() <= 0f) return
            val f = if (pressed) ChannelArt.pressedFace(theme, face) else face
            val hl = if (pressed || focused) 1f else ring
            ChannelArt.tile(c, r, f, theme, dp, highlight = hl, radius = radius ?: ChannelArt.tileRadius(r.height(), dp))
        }
        override fun isStateful(): Boolean = pressable || focusRing
        override fun onStateChange(state: IntArray): Boolean {
            val p = pressable && android.R.attr.state_pressed in state
            val f = focusRing && android.R.attr.state_focused in state
            if (p == pressed && f == focused) return false
            pressed = p; focused = f
            invalidateSelf()
            return true
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    fun pageBackground(scroll: View, theme: MetroTheme, dp: Float) {
        scroll.background = Stripes(theme, dp)
    }

    /** status and navigation bars over the light page get dark icons */
    @Suppress("DEPRECATION")
    fun systemBars(a: Activity, theme: MetroTheme) {
        a.window.statusBarColor = theme.background
        a.window.navigationBarColor = theme.background
        if (theme.dark) return
        if (Build.VERSION.SDK_INT >= 30) {
            val both = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            a.window.insetsController?.setSystemBarsAppearance(both, both)
        } else {
            a.window.decorView.systemUiVisibility = a.window.decorView.systemUiVisibility or
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    private fun label(ctx: Context, s: String, sp: Float, tf: android.graphics.Typeface, color: Int) = TextView(ctx).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = tf
        setTextColor(color)
        includeFontPadding = false
    }

    private fun wide(top: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = top }

    /** The head of a page: the app's name small, the page's name in soft grey under it. */
    fun pageTitle(ctx: Context, page: LinearLayout, theme: MetroTheme, dp: Float, app: String, title: String): TextView {
        val inset = (8 * dp).toInt()
        page.addView(label(ctx, app, 13f, Fonts.regular(ctx), theme.subText).apply { setPadding(inset, 0, inset, 0) }, wide((8 * dp).toInt()))
        val t = label(ctx, title, 30f, Fonts.light(ctx), theme.text).apply {
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            setPadding(inset, 0, inset, (6 * dp).toInt())
        }
        page.addView(t, wide((2 * dp).toInt()))
        return t
    }

    /** A white card on the page, its rows inside; returned to be filled. */
    fun card(ctx: Context, parent: LinearLayout, theme: MetroTheme, dp: Float, top: Int = (4 * dp).toInt()): LinearLayout {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Tile(theme, dp, cardFace(theme), radius = 16f * dp)
            val h = m(dp) + (14 * dp).toInt()
            setPadding(h, m(dp) + (6 * dp).toInt(), h, m(dp) + (14 * dp).toInt())
        }
        parent.addView(card, wide(top))
        return card
    }

    /** A section: its name as a soft caption over a new card. */
    fun section(ctx: Context, parent: LinearLayout, theme: MetroTheme, dp: Float, name: String): Pair<TextView, LinearLayout> {
        val inset = (8 * dp).toInt()
        val title = label(ctx, name, 16f, Fonts.regular(ctx), theme.text).apply { setPadding(inset, 0, inset, 0) }
        parent.addView(title, wide((20 * dp).toInt()))
        return title to card(ctx, parent, theme, dp)
    }

    /** a button as a tile with grey text, ringed while pressed */
    fun styleButton(b: TextView, theme: MetroTheme, dp: Float) {
        b.background = Tile(theme, dp, tileFace(theme), pressable = true)
        b.setTextColor(ink(theme))
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        b.typeface = Fonts.regular(b.context)
        b.minHeight = (54 * dp).toInt()
        b.setPadding(m(dp) + (12 * dp).toInt(), m(dp) + (6 * dp).toInt(), m(dp) + (12 * dp).toInt(), m(dp) + (6 * dp).toInt())
    }

    /** a text box: a white tile, ringed in the accent while typing in it */
    fun styleInput(e: TextView, theme: MetroTheme, dp: Float) {
        e.background = Tile(theme, dp, if (theme.dark) theme.functionKey else 0xFFFFFFFF.toInt(), focusRing = true, radius = 10f * dp)
        e.setTextColor(ink(theme))
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        e.setPadding(m(dp) + (12 * dp).toInt(), m(dp) + (10 * dp).toInt(), m(dp) + (12 * dp).toInt(), m(dp) + (10 * dp).toInt())
    }

    /** Options as tiles, up to three to a row; [onPick] gets the index tapped. */
    fun options(ctx: Context, parent: LinearLayout, theme: MetroTheme, dp: Float, items: List<Pair<String, Boolean>>, onPick: (Int) -> Unit) {
        val perRow = if (items.size == 2 || items.size == 4) 2 else 3
        items.withIndex().chunked(perRow).forEachIndexed { r, chunk ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for ((i, item) in chunk) {
                val (text, chosen) = item
                row.addView(label(ctx, text, 15f, Fonts.regular(ctx), if (chosen) accentInk(theme) else ink(theme)).apply {
                    gravity = Gravity.CENTER
                    maxLines = 2
                    minHeight = (54 * dp).toInt()
                    background = Tile(theme, dp, if (chosen) cardFace(theme) else tileFace(theme), ring = if (chosen) 1f else 0f, pressable = true)
                    setPadding(m(dp) + (6 * dp).toInt(), m(dp) + (6 * dp).toInt(), m(dp) + (6 * dp).toInt(), m(dp) + (6 * dp).toInt())
                    isSelected = chosen
                    setOnClickListener { onPick(i) }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            // a short last row keeps the tiles the size of the others
            repeat(perRow - chunk.size) { row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f)) }
            parent.addView(row, wide(((if (r == 0) 6 else 0) * dp).toInt()))
        }
    }

    /** The accent colours as square tiles, the current one ringed. */
    fun swatches(ctx: Context, parent: LinearLayout, theme: MetroTheme, dp: Float, colours: List<Pair<String, Int>>, current: String?, onPick: (String) -> Unit) {
        val perRow = if (ctx.resources.configuration.screenWidthDp >= 560) 8 else 5
        colours.chunked(perRow).forEachIndexed { r, chunk ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for ((name, colour) in chunk) {
                val v = object : View(ctx) {
                    // square: as tall as the row gives it width
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = super.onMeasure(widthMeasureSpec, widthMeasureSpec)
                }
                v.background = Tile(theme, dp, colour, ring = if (name == current) 1f else 0f, pressable = true)
                v.contentDescription = name
                v.isSelected = name == current
                v.setOnClickListener { onPick(name) }
                row.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            repeat(perRow - chunk.size) { row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f)) }
            parent.addView(row, wide(((if (r == 0) 6 else 0) * dp).toInt()))
        }
    }

    /** a hairline between rows of a card */
    fun divider(ctx: Context, parent: LinearLayout, theme: MetroTheme, dp: Float) {
        parent.addView(View(ctx).apply { setBackgroundColor(ChannelArt.withAlpha(ChannelArt.frame(theme), 0x90)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxOf(1, dp.toInt())))
    }

    /**
     * A toggle row: the label, its state in small grey, the capsule switch; the row and the switch
     * both flip it. Same contract as the metro toggle rows.
     */
    fun toggle(ctx: Context, parent: LinearLayout, theme: MetroTheme, dp: Float, label: String, initial: Boolean, onChange: (Boolean) -> Unit) {
        if (parent.childCount > 0 && parent.getChildAt(parent.childCount - 1).tag == ROW) divider(ctx, parent, theme, dp)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (56 * dp).toInt()
            setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
            tag = ROW
        }
        row.addView(label(ctx, label, 16f, Fonts.regular(ctx), ink(theme)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val state = label(ctx, if (initial) "On" else "Off", 13f, Fonts.regular(ctx), theme.subText).apply {
            setPadding((10 * dp).toInt(), 0, (10 * dp).toInt(), 0)
        }
        row.addView(state)
        val sw = MetroToggle(ctx, theme.accent, ink(theme), theme)
        sw.checked = initial
        sw.contentDescription = label
        row.addView(sw, LinearLayout.LayoutParams((54 * dp).toInt(), (34 * dp).toInt()))
        val flip = {
            sw.checked = !sw.checked
            state.text = if (sw.checked) "On" else "Off"
            onChange(sw.checked)
        }
        row.setOnClickListener { flip() }
        sw.setOnClickListener { flip() }
        parent.addView(row, wide())
    }

    /** marks rows that a following row is divided from */
    const val ROW = "channel-row"
}

/**
 * The end of the channel settings page: the menu bar's silver band, its top edge raised at both
 * ends and dipped in the middle, traced in the accent, with today's date in soft grey in the dip.
 * Decoration only.
 */
@android.annotation.SuppressLint("ViewConstructor")
class ChannelBar(ctx: Context, private val theme: MetroTheme) : View(ctx) {
    private val dp = resources.displayMetrics.density
    private val out = Path()
    private val edge = Path()
    private val date = java.time.LocalDate.now().format(
        java.time.format.DateTimeFormatter.ofPattern("EEE d/MM", resources.configuration.locales[0]))
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 22f, resources.displayMetrics)
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        color = if (theme.dark) 0xFF8E9297.toInt() else 0xFF9A9EA3.toInt()
    }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val high = 8f * dp
        val low = h * 0.40f
        val slope = minOf(w * 0.14f, 90f * dp)
        ChannelArt.barPath(out, edge, -4f * dp, w + 4f * dp, high, low, h, w * 0.30f, w * 0.70f, slope)
        ChannelArt.bar(c, out, edge, high, h, theme, dp)
        val fm = ink.fontMetrics
        c.drawText(date, w / 2, (low + h) / 2 - (fm.ascent + fm.descent) / 2, ink)
    }
}

package com.metrokeyboard.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.metrokeyboard.ime.ClipStore
import com.metrokeyboard.ime.Engines
import com.metrokeyboard.ime.Languages
import com.metrokeyboard.ime.Prefs
import com.metrokeyboard.ime.VoiceInput
import com.metrokeyboard.ime.VoiceModels
import com.metrokeyboard.engine.VoicePack
import com.metrokeyboard.engine.VoicePacks

/** Windows Phone style settings page: small caps app title, huge lowercase page title, plain rows. */
class SettingsActivity : Activity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var column: LinearLayout
    private val dp by lazy { resources.displayMetrics.density }
    private lateinit var theme: MetroTheme
    private var status: TextView? = null
    private lateinit var scroll: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
        build()
        VoiceDownloads.addListener(voiceListener)
        if (savedInstanceState == null) openSection(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openSection(intent)
    }

    override fun onDestroy() {
        VoiceDownloads.removeListener(voiceListener)
        voiceTest?.shutdown()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        updateVoice()
    }

    override fun onPause() {
        // the test listens only while the screen is in front
        if (voiceTest?.active == true) {
            voiceTest?.cancel()
            testButton?.text = "test voice typing"
        }
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) updateStatus()
    }

    private fun build() {
        theme = Prefs.theme(this, prefs)
        scroll = ScrollView(this)
        scroll.setBackgroundColor(if (theme.dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (12 * dp).toInt(), (24 * dp).toInt(), (48 * dp).toInt())
        }
        scroll.addView(column)
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(i.left, i.top, i.right, i.bottom)
            }
            insets
        }
        setContentView(scroll)
        window.statusBarColor = if (theme.dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()

        text("METRO KEYBOARD", 14f, Fonts.semibold(this), top = 8)
        text("settings", 56f, Fonts.light(this), top = 0).apply { setPadding(0, 0, 0, (8 * dp).toInt()) }

        header("get started")
        status = text("", 16f, Fonts.regular(this), color = theme.subText)
        button("enable the keyboard") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        button("choose metro keyboard") {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        }
        button("use it as spell checker") {
            runCatching { startActivity(Intent("android.settings.SPELL_CHECKER_SETTINGS")) }
                .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }

        header("try it")
        val field = EditText(this).apply {
            hint = "type or flow a word here"
            setHintTextColor(theme.subText)
            setTextColor(0xFF000000.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Fonts.regular(this@SettingsActivity)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            background = GradientDrawable().apply {
                setColor(0xFFFFFFFF.toInt())
                setStroke((2 * dp).toInt(), theme.accent)
            }
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
            contentDescription = "test field"
        }
        column.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (6 * dp).toInt() })

        header("look")
        choice("background", Prefs.THEME, listOf("dark" to "dark", "light" to "light", "system" to "system"), "dark")
        accentPicker()
        choice("letter keys", Prefs.LETTERS, listOf("qwerty" to "full keyboard", "t9" to "phone keypad (t9)"), "qwerty")
        choice("height", Prefs.HEIGHT, listOf("small" to "small", "normal" to "normal", "large" to "large"), "normal")
        toggle("show number row", prefs.getBoolean(Prefs.NUMBER_ROW, false)) { prefs.edit().putBoolean(Prefs.NUMBER_ROW, it).apply() }
        toggle("split the keyboard in landscape", prefs.getBoolean(Prefs.SPLIT_LANDSCAPE, true)) { prefs.edit().putBoolean(Prefs.SPLIT_LANDSCAPE, it).apply() }

        header("languages")
        val current = Prefs.languages(prefs).toMutableList()
        for (l in Languages.all) {
            toggle(l.name, l.code in current) { on ->
                val now = Prefs.languages(prefs).toMutableList()
                if (on && l.code !in now) now += l.code
                if (!on) now -= l.code
                if (now.isEmpty()) now += "en"
                prefs.edit().putString(Prefs.LANGUAGES, now.joinToString(",")).apply()
            }
        }

        header("typing")
        toggle("word flow (shape writing)", prefs.getBoolean(Prefs.WORD_FLOW, true)) { prefs.edit().putBoolean(Prefs.WORD_FLOW, it).apply() }
        toggle("show text suggestions", prefs.getBoolean(Prefs.SUGGESTIONS, true)) { prefs.edit().putBoolean(Prefs.SUGGESTIONS, it).apply() }
        toggle("correct misspelled words", prefs.getBoolean(Prefs.AUTOCORRECT, true)) { prefs.edit().putBoolean(Prefs.AUTOCORRECT, it).apply() }
        // Turkish spelling (tinyfix-tr); they act while "correct misspelled words" is on
        toggle("turkish spelling rules (tinyfix)", prefs.getBoolean(Prefs.TINYFIX, true)) { prefs.edit().putBoolean(Prefs.TINYFIX, it).apply() }
        toggle("check whole sentences with the context model", prefs.getBoolean(Prefs.TINYFIX_CONTEXT, true)) { prefs.edit().putBoolean(Prefs.TINYFIX_CONTEXT, it).apply() }
        toggle("capitalise names and abbreviations (turkish)", prefs.getBoolean(Prefs.TINYFIX_SENTENCE, true)) { prefs.edit().putBoolean(Prefs.TINYFIX_SENTENCE, it).apply() }
        text("in türkçe: apostrophes, de/da, ki, mi, joined and split words, Turkish letters and typos, all on the phone. the context model rechecks a sentence when you pause or end it.", 13f, Fonts.regular(this), top = 4, color = (fg and 0x00FFFFFF) or 0x99000000.toInt())
        toggle("capitalise the first letter of a sentence", prefs.getBoolean(Prefs.AUTOCAP, true)) { prefs.edit().putBoolean(Prefs.AUTOCAP, it).apply() }
        toggle("insert a full stop after double-tapping the space bar", prefs.getBoolean(Prefs.DOUBLE_SPACE, true)) { prefs.edit().putBoolean(Prefs.DOUBLE_SPACE, it).apply() }
        toggle("learn new words", prefs.getBoolean(Prefs.LEARN, true)) { prefs.edit().putBoolean(Prefs.LEARN, it).apply() }
        toggle("remember clipboard history", prefs.getBoolean(Prefs.CLIPBOARD, true)) {
            prefs.edit().putBoolean(Prefs.CLIPBOARD, it).apply()
            if (!it) ClipStore.disable(this)
        }
        toggle("keep typing statistics", prefs.getBoolean(Prefs.STATS, true)) { prefs.edit().putBoolean(Prefs.STATS, it).apply() }
        toggle("show key preview", prefs.getBoolean(Prefs.PREVIEW, true)) { prefs.edit().putBoolean(Prefs.PREVIEW, it).apply() }
        toggle("vibrate on key press", prefs.getBoolean(Prefs.VIBRATE, true)) { prefs.edit().putBoolean(Prefs.VIBRATE, it).apply() }
        toggle("play key sounds", prefs.getBoolean(Prefs.SOUND, false)) { prefs.edit().putBoolean(Prefs.SOUND, it).apply() }
        button("personal dictionary") { startActivity(Intent(this, DictionaryActivity::class.java)) }
        button("text shortcuts") { startActivity(Intent(this, ShortcutsActivity::class.java)) }
        button("typing statistics") { startActivity(Intent(this, StatsActivity::class.java)) }
        button("reset suggestions (forget learned words)") {
            Engines.clearHistory(this)
            android.widget.Toast.makeText(this, "learned words removed", android.widget.Toast.LENGTH_SHORT).show()
        }

        voiceSection()

        header("about")
        text(
            "Typeface: Selawik © Microsoft, SIL Open Font License 1.1.\n" +
                "Word lists: FrequencyWords by Hermit Dave (OpenSubtitles), CC BY-SA 4.0.\n" +
                "Voice models: seda-v0.2 and seda-v0.2-tiny by Ahmet Atasoğlu (huggingface.co/atasoglu), CC BY-SA 4.0.\n" +
                "Speech recognition: sherpa-onnx (k2-fsa), Apache License 2.0, with ONNX Runtime (Microsoft), MIT License.\n" +
                "Tips: long-press a key for accents, long-press . for punctuation, double-tap shift for caps lock, " +
                "slide across letters to flow a word, backspace right after a correction to undo it, long-press space to switch keyboards, " +
                "long-press a learned word in the suggestion bar to forget it, long-press a clip to pin it, " +
                "the cursor icon in the suggestion bar opens text editing (arrows, select, copy, paste). " +
                "Nothing is learned or remembered in password and private (incognito) fields.",
            14f, Fonts.regular(this), color = theme.subText,
        )
    }

    private fun updateStatus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        val selected = current.startsWith("$packageName/")
        status?.text = when {
            selected -> "metro keyboard is on. tap the box below to try it."
            enabled -> "enabled. now choose metro keyboard as your input method."
            else -> "metro keyboard isn't enabled yet."
        }
    }

    private val fg get() = if (theme.dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()

    private fun text(s: String, sp: Float, tf: android.graphics.Typeface, top: Int = 0, color: Int = fg): TextView =
        TextView(this).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = tf
            setTextColor(color)
            includeFontPadding = false
            column.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (top * dp).toInt() })
        }

    private fun header(s: String) {
        text(s, 32f, Fonts.light(this), top = 28, color = theme.accent)
    }

    private fun button(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Fonts.semibold(this@SettingsActivity)
            setTextColor(fg)
            gravity = Gravity.CENTER
            minHeight = (48 * dp).toInt()
            background = GradientDrawable().apply { setStroke((2 * dp).toInt(), fg); setColor(0) }
            setOnClickListener { onClick() }
            column.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (10 * dp).toInt() })
        }

    // ------------------------------------------------------------------ voice typing

    private var voiceHeader: TextView? = null
    private var micStatus: TextView? = null
    private var micButton: TextView? = null
    private var voiceInUse: TextView? = null
    private val packViews = HashMap<String, Pair<TextView, TextView>>()
    private var testButton: TextView? = null
    private var testResult: TextView? = null
    private var voiceTest: VoiceInput? = null
    private val testHeard = StringBuilder()
    private val voiceListener: () -> Unit = { updateVoice() }

    private fun voiceSection() {
        voiceHeader = text("voice typing", 32f, Fonts.light(this), top = 28, color = theme.accent)
        text(
            "Speak Turkish instead of typing: with the keyboard in Türkçe, tap the microphone in the suggestion bar. " +
                "Speech is recognised on the phone; nothing you say leaves it, and nothing is recorded or kept.",
            15f, Fonts.regular(this), top = 8, color = theme.subText,
        )
        if (!VoiceModels.nativeSupported(this)) {
            text("This phone can't run the speech recogniser: it needs a 64-bit ARM processor.", 17f, Fonts.regular(this), top = 14)
            return
        }
        micStatus = text("", 17f, Fonts.regular(this), top = 14)
        micButton = button("allow the microphone") { askForMicrophone() }
        voiceInUse = text("", 15f, Fonts.regular(this), top = 14, color = theme.subText)
        for (p in VoicePacks.downloadable) {
            text(p.title, 17f, Fonts.regular(this), top = 18)
            text(p.description, 14f, Fonts.regular(this), top = 2, color = theme.subText)
            val state = text("", 14f, Fonts.regular(this), top = 2, color = theme.subText)
            val action = button("") { packAction(p) }
            packViews[p.id] = state to action
        }
        testButton = button("test voice typing") { toggleVoiceTest() }
        testResult = text("", 17f, Fonts.regular(this), top = 8)
        updateVoice()
    }

    private fun mb(bytes: Long) = "%.1f MB".format(bytes / 1_000_000.0)

    private fun updateVoice() {
        val mic = micStatus ?: return
        val allowed = VoiceModels.hasPermission(this)
        mic.text = if (allowed) "microphone: allowed" else "microphone: not allowed yet"
        micButton?.visibility = if (allowed) View.GONE else View.VISIBLE
        val store = VoiceModels.store(this)
        val installed = store.installed()
        voiceInUse?.text = "in use: ${VoicePacks.select(installed).title}"
        val busy = VoiceDownloads.busy
        for (p in VoicePacks.downloadable) {
            val (state, action) = packViews[p.id] ?: continue
            action.isEnabled = true
            action.alpha = 1f
            when (val s = VoiceDownloads.state(p)) {
                is VoiceDownloads.State.Running -> {
                    state.text = "downloading: ${mb(s.done)} of ${mb(s.total)}"
                    action.text = "cancel"
                }
                else -> {
                    val failed = (s as? VoiceDownloads.State.Failed)?.message
                    val partial = store.partialBytes(p)
                    when {
                        p.id in installed -> {
                            state.text = "installed · ${mb(p.totalBytes)}"
                            action.text = "delete"
                        }
                        partial > 0 -> {
                            state.text = (failed ?: "paused") + " · ${mb(partial)} of ${mb(p.totalBytes)} downloaded"
                            action.text = "continue the download (${mb(p.totalBytes - partial)})"
                        }
                        else -> {
                            state.text = failed ?: "not downloaded · from Hugging Face"
                            action.text = "download (${mb(p.totalBytes)})"
                        }
                    }
                    if (busy && p.id !in installed) {
                        // one download at a time
                        action.isEnabled = false
                        action.alpha = 0.4f
                    }
                }
            }
        }
    }

    private fun packAction(p: VoicePack) {
        when {
            VoiceDownloads.state(p) is VoiceDownloads.State.Running -> VoiceDownloads.cancel()
            VoiceModels.store(this).isInstalled(p) -> {
                VoiceModels.store(this).delete(p)
                updateVoice()
            }
            else -> {
                VoiceDownloads.clearError(p)
                VoiceDownloads.start(this, p)
            }
        }
    }

    private fun askForMicrophone() {
        val perm = android.Manifest.permission.RECORD_AUDIO
        if (VoiceModels.hasPermission(this)) return
        // asked and refused for good: only the app's system settings can allow it now
        if (prefs.getBoolean(MIC_ASKED, false) && !shouldShowRequestPermissionRationale(perm)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)))
            return
        }
        prefs.edit().putBoolean(MIC_ASKED, true).apply()
        requestPermissions(arrayOf(perm), REQUEST_MIC)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MIC) updateVoice()
    }

    /** the keyboard sends people here when the microphone isn't allowed yet */
    private fun openSection(intent: Intent?) {
        if (intent?.getStringExtra(EXTRA_SECTION) != SECTION_VOICE) return
        scroll.post { voiceHeader?.let { scroll.smoothScrollTo(0, it.top) } }
        if (!VoiceModels.hasPermission(this)) askForMicrophone()
    }

    private fun toggleVoiceTest() {
        val running = voiceTest?.active == true
        if (running) { voiceTest?.stop(); return }
        if (!VoiceModels.hasPermission(this)) { askForMicrophone(); return }
        val heard = testHeard
        heard.setLength(0)
        val test = voiceTest ?: VoiceInput(this, object : VoiceInput.Listener {
            override fun onVoiceState(state: VoiceInput.State) {
                testButton?.text = when (state) {
                    VoiceInput.State.LOADING -> "loading…"
                    VoiceInput.State.LISTENING -> "listening… tap to stop"
                    VoiceInput.State.FINISHING -> "…"
                    VoiceInput.State.IDLE -> "test voice typing"
                }
            }
            override fun onVoicePartial(text: String) { testResult?.text = (heard.toString() + " " + text).trim() }
            override fun onVoiceFinal(text: String) {
                if (text.isNotEmpty()) heard.append(' ').append(text)
                testResult?.text = heard.toString().trim()
            }
            override fun onVoiceLevel(level: Float) {}
            override fun onVoiceError(message: String) { testResult?.text = message }
        }).also { voiceTest = it }
        testResult?.text = ""
        test.start()
    }

    private fun choice(title: String, key: String, options: List<Pair<String, String>>, def: String) {
        text(title, 15f, Fonts.regular(this), top = 14, color = theme.subText)
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(row)
        fun render() {
            row.removeAllViews()
            val cur = prefs.getString(key, def)
            for ((value, label) in options) {
                TextView(this).apply {
                    text = label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                    typeface = Fonts.semilight(this@SettingsActivity)
                    setTextColor(if (value == cur) theme.accent else fg)
                    setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
                    setOnClickListener {
                        prefs.edit().putString(key, value).apply()
                        if (key == Prefs.THEME) recreate() else render()
                    }
                    row.addView(this)
                }
            }
        }
        render()
    }

    private fun accentPicker() {
        text("accent colour", 15f, Fonts.regular(this), top = 14, color = theme.subText)
        val grid = GridLayout(this).apply { columnCount = 5 }
        val cur = prefs.getString(Prefs.ACCENT, Accents.DEFAULT)
        val size = ((resources.displayMetrics.widthPixels - 48 * dp) / 5 - 8 * dp).toInt().coerceAtMost((64 * dp).toInt())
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

    private fun toggle(label: String, initial: Boolean, onChange: (Boolean) -> Unit) {
        text(label, 17f, Fonts.regular(this), top = 14, color = fg)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val state = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Fonts.semilight(this@SettingsActivity)
            setTextColor(fg)
        }
        val sw = MetroToggle(this, theme.accent, fg)
        sw.checked = initial
        state.text = if (initial) "On" else "Off"
        row.addView(state, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(sw, LinearLayout.LayoutParams((64 * dp).toInt(), (34 * dp).toInt()))
        val flip = {
            sw.checked = !sw.checked
            state.text = if (sw.checked) "On" else "Off"
            onChange(sw.checked)
        }
        row.setOnClickListener { flip() }
        sw.setOnClickListener { flip() }
        sw.contentDescription = label
        column.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (44 * dp).toInt()))
    }

    companion object {
        const val EXTRA_SECTION = "section"
        const val SECTION_VOICE = "voice"
        private const val REQUEST_MIC = 1
        /** the microphone permission was asked for once (to tell "never asked" from "refused for good") */
        private const val MIC_ASKED = "voice_mic_asked"
    }
}

/** The Windows Phone toggle switch: outlined track, accent fill, a solid bar as the thumb. */
class MetroToggle(ctx: Context, private val accent: Int, private val fg: Int) : View(ctx) {
    var checked = false
        set(v) { field = v; invalidate() }
    private val dp = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * dp }
    private val fill = Paint()

    override fun onDraw(c: Canvas) {
        val th = 10f * dp
        val trackTop = height * 0.22f
        val trackBottom = height * 0.78f
        stroke.color = fg
        c.drawRect(1.5f * dp, trackTop, width - 1.5f * dp, trackBottom, stroke)
        val inset = 5f * dp
        if (checked) {
            fill.color = accent
            c.drawRect(inset, trackTop + inset - 1.5f * dp, width - inset - th, trackBottom - inset + 1.5f * dp, fill)
        }
        fill.color = fg
        val x = if (checked) width - th else 0f
        c.drawRect(x, 0f, x + th, height.toFloat(), fill)
    }
}

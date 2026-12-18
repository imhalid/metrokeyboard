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
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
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
import com.metrokeyboard.ime.PhoneData
import com.metrokeyboard.ime.Prefs
import com.metrokeyboard.ime.VoiceInput
import com.metrokeyboard.ime.VoiceModels
import com.metrokeyboard.engine.VoicePack
import com.metrokeyboard.engine.VoicePacks

/** Windows Phone style settings page: small caps app title, huge lowercase page title, plain rows. */
class SettingsActivity : Activity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var column: LinearLayout
    /** the page's own column; in the channel look [column] is the card being filled */
    private lateinit var page: LinearLayout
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
        syncPhonePermissions()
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
        if (Skin.CHANNEL) ChannelUi.pageBackground(scroll, theme, dp)
        else scroll.setBackgroundColor(if (theme.dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (Skin.CHANNEL) {
                // the bar at the end runs from edge to edge, out over the side padding
                setPadding(ChannelUi.side(dp), (12 * dp).toInt(), ChannelUi.side(dp), 0)
                clipToPadding = false
            } else setPadding((24 * dp).toInt(), (12 * dp).toInt(), (24 * dp).toInt(), (48 * dp).toInt())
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
        if (Skin.CHANNEL) ChannelUi.systemBars(this, theme)
        else window.statusBarColor = if (theme.dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()

        if (Skin.CHANNEL) {
            ChannelUi.pageTitle(this, page, theme, dp, applicationInfo.loadLabel(packageManager).toString(), "settings")
        } else {
            text("METRO KEYBOARD", 14f, Fonts.semibold(this), top = 8)
            text("settings", 56f, Fonts.light(this), top = 0).apply { setPadding(0, 0, 0, (8 * dp).toInt()) }
        }

        header("get started")
        status = text("", 16f, Fonts.regular(this), color = theme.subText)
        button("enable the keyboard") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        button(if (Skin.CHANNEL) "choose ${ChannelUi.NAME}" else "choose metro keyboard") {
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
            if (Skin.CHANNEL) ChannelUi.styleInput(this, theme, dp)
        }
        column.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (6 * dp).toInt() })

        header("look")
        choice("background", Prefs.THEME, listOf("dark" to "dark", "light" to "light", "system" to "system"), Prefs.DEFAULT_THEME)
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

        if (Prefs.languages(prefs).size > 1) {
            toggle("type in both languages at once", prefs.getBoolean(Prefs.BOTH_LANGUAGES, false)) { prefs.edit().putBoolean(Prefs.BOTH_LANGUAGES, it).apply() }
            text("words of every language above are suggested and flowed together, so you can write türkçe with English words in it without switching. the keys, the capitals and the words learned still follow the language on the space bar.", 13f, Fonts.regular(this), top = 4, color = (fg and 0x00FFFFFF) or 0x99000000.toInt())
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

        phoneSection()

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
        if (Skin.CHANNEL) {
            page.addView(ChannelBar(this, theme), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (92 * dp).toInt()).apply {
                topMargin = (28 * dp).toInt()
                leftMargin = -ChannelUi.side(dp)
                rightMargin = -ChannelUi.side(dp)
            })
        }
    }

    private fun updateStatus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        val selected = current.startsWith("$packageName/")
        val name = if (Skin.CHANNEL) ChannelUi.NAME else "metro keyboard"
        status?.text = when {
            selected -> "$name is on. tap the box below to try it."
            enabled -> "enabled. now choose $name as your input method."
            else -> "$name isn't enabled yet."
        }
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

    private fun button(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Fonts.semibold(this@SettingsActivity)
            setTextColor(fg)
            gravity = Gravity.CENTER
            minHeight = (48 * dp).toInt()
            background = GradientDrawable().apply { setStroke((2 * dp).toInt(), fg); setColor(0) }
            if (Skin.CHANNEL) ChannelUi.styleButton(this, theme, dp)
            setOnClickListener { onClick() }
            column.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ((if (Skin.CHANNEL) 6 else 10) * dp).toInt() })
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
        voiceHeader = header("voice typing")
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

    /** what the keyboard may use from the phone: autofill's sign-ins, the contacts, text message codes */
    private fun phoneSection() {
        header("from your phone")
        val note = (fg and 0x00FFFFFF) or 0x99000000.toInt()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            toggle("passwords and sign-ins from autofill", prefs.getBoolean(Prefs.AUTOFILL, true)) { prefs.edit().putBoolean(Prefs.AUTOFILL, it).apply() }
            text("the autofill service you use (Samsung Pass, Google, Bitwarden …) puts your sign-ins in the bar. the keyboard never sees them; a tap fills the field.", 13f, Fonts.regular(this), top = 4, color = note)
        }
        toggle("contacts with @", PhoneData.contactsOn(this, prefs)) { on ->
            prefs.edit().putBoolean(Prefs.MENTIONS, on).apply()
            if (on) askFor(android.Manifest.permission.READ_CONTACTS, CONTACTS_ASKED, REQUEST_CONTACTS)
            else PhoneData.forgetContacts(this)
        }
        text("type @ and a name: the bar lists your contacts, a tap writes the name and the number. contacts are read on the phone, never saved or sent.", 13f, Fonts.regular(this), top = 4, color = note)
        toggle("codes from text messages", PhoneData.smsCodesOn(this, prefs)) { on ->
            prefs.edit().putBoolean(Prefs.SMS_CODES, on).apply()
            if (on) askFor(android.Manifest.permission.READ_SMS, SMS_ASKED, REQUEST_SMS)
            else PhoneData.forgetCodes(this)
        }
        text("the code of a message from the last 10 minutes shows in the bar; a tap types it. messages are never saved.", 13f, Fonts.regular(this), top = 4, color = note)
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
        if (requestCode == REQUEST_CONTACTS || requestCode == REQUEST_SMS) {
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
        val smsGranted = PhoneData.hasPermission(this, android.Manifest.permission.READ_SMS)
        if (shownContacts != null && (shownContacts != contactsGranted || shownSms != smsGranted)) recreate()
        shownContacts = contactsGranted
        shownSms = smsGranted
    }

    private var shownContacts: Boolean? = null
    private var shownSms: Boolean? = null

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
            if (Skin.CHANNEL) {
                // the options as tiles side by side, the chosen one ringed
                ChannelUi.options(this, row, theme, dp, options.map { it.second to (it.first == cur) }) { i ->
                    prefs.edit().putString(key, options[i].first).apply()
                    if (key == Prefs.THEME) recreate() else render()
                }
                return
            }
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
        if (Skin.CHANNEL) {
            ChannelUi.swatches(this, column, theme, dp, Accents.all, prefs.getString(Prefs.ACCENT, Accents.DEFAULT)) { name ->
                prefs.edit().putString(Prefs.ACCENT, name).apply(); recreate()
            }
            return
        }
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
        if (Skin.CHANNEL) { ChannelUi.toggle(this, column, theme, dp, label, initial, onChange); return }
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
        private const val REQUEST_CONTACTS = 2
        private const val REQUEST_SMS = 3
        private const val CONTACTS_ASKED = "contacts_asked"
        private const val SMS_ASKED = "sms_asked"
    }
}

/**
 * The Windows Phone toggle switch: outlined track, accent fill, a solid bar as the thumb. In the
 * channel look (Skin.CHANNEL) a capsule instead: a framed silver track that fills with the accent
 * and a round bevelled white knob that slides across; [theme] gives it the channel colours.
 */
class MetroToggle(ctx: Context, private val accent: Int, private val fg: Int, theme: MetroTheme? = null) : View(ctx) {
    var checked = false
        set(v) {
            val was = field
            field = v
            if (Skin.CHANNEL) slide(v, animate = was != v && isAttachedToWindow)
            invalidate()
        }
    private val dp = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * dp }
    private val fill = Paint()

    // ------------------------------------------------------------------ the channel capsule

    private val ch: MetroTheme by lazy { theme ?: MetroTheme.create(false, accent) }
    private val soft = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val box = RectF()
    /** where the knob is, 0 (off, left) to 1 (on, right) */
    private var pos = 0f
    private var anim: ValueAnimator? = null

    private fun slide(on: Boolean, animate: Boolean) {
        anim?.cancel()
        val to = if (on) 1f else 0f
        if (!animate) { pos = to; return }
        anim = ValueAnimator.ofFloat(pos, to).apply {
            duration = 160
            addUpdateListener { pos = it.animatedValue as Float; invalidate() }
            start()
        }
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

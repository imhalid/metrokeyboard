package com.metrokeyboard.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.metrokeyboard.engine.PersonalData
import com.metrokeyboard.engine.Shortcuts
import com.metrokeyboard.engine.WordDictionary
import com.metrokeyboard.ime.Engines
import com.metrokeyboard.ime.Languages
import com.metrokeyboard.ime.Prefs
import com.metrokeyboard.ime.ShortcutStore
import java.text.Collator

/**
 * A settings sub-page in the look of [SettingsActivity]: small caps app title, a huge lowercase
 * page title running off the edge like a Windows Phone pivot, plain rows.
 */
abstract class MetroPage : Activity() {
    companion object {
        /** where the name tapped in the settings stood (see [Fly.spec]): the title grows out of it */
        const val EXTRA_FLY = "fly_from"
    }

    protected lateinit var prefs: SharedPreferences
    protected lateinit var theme: MetroTheme
    /** where rows go: the page's column, or in the channel look the card being filled */
    protected lateinit var column: LinearLayout
    /** the page's own column */
    protected lateinit var page: LinearLayout
    protected lateinit var scroll: ScrollView
    protected val dp by lazy { resources.displayMetrics.density }
    protected val fg get() = if (Skin.CHANNEL) ChannelUi.ink(theme) else if (theme.dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
    /** the accent as a text colour */
    protected val accentText get() = if (Skin.CHANNEL) ChannelUi.accentInk(theme) else theme.accent

    abstract val pageTitle: String
    abstract fun buildPage()
    /** channel look: whether what a page adds before its first header goes in a card of its own */
    protected open val channelLeadCard = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
        theme = Prefs.theme(this, prefs)
        scroll = ScrollView(this)
        if (Skin.CHANNEL) ChannelUi.pageBackground(scroll, theme, dp)
        else scroll.setBackgroundColor(if (theme.dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (Skin.CHANNEL) setPadding(ChannelUi.side(dp), (12 * dp).toInt(), ChannelUi.side(dp), (32 * dp).toInt())
            else setPadding((24 * dp).toInt(), (12 * dp).toInt(), (24 * dp).toInt(), (48 * dp).toInt())
        }
        page = column
        scroll.addView(column)
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(i.left, i.top, i.right, i.bottom)
            }
            insets
        }
        setContentView(scroll)
        if (Skin.CHANNEL) {
            ChannelUi.systemBars(this, theme)
            ChannelUi.pageTitle(this, page, theme, dp, applicationInfo.loadLabel(packageManager).toString(), pageTitle)
            if (channelLeadCard) column = ChannelUi.card(this, page, theme, dp, top = (6 * dp).toInt())
            buildPage()
            return
        }
        @Suppress("DEPRECATION")
        window.statusBarColor = if (theme.dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        text("TILETYPE KEYBOARD", 14f, Fonts.semibold(this), top = 8)
        titleView = text(pageTitle, 56f, Fonts.light(this)).apply {
            setSingleLine()
            ellipsize = null
            setHorizontallyScrolling(true)
            // a little room to the left of the text, so its first letter isn't clipped while it flies
            val room = (6 * dp).toInt()
            setPadding(room, 0, 0, (8 * dp).toInt())
            (layoutParams as LinearLayout.LayoutParams).leftMargin = -room
        }
        buildPage()
        // the name tapped in the settings grows into this page's title, and the page rises in under it
        flyFrom = intent.getFloatArrayExtra(EXTRA_FLY)
        val rest = (0 until column.childCount).map { column.getChildAt(it) }.filter { it !== titleView }
        rest.forEach { it.alpha = 0f }
        titleView.alpha = 0f
        Turnstile.beforeFirstDraw(scroll) {
            val spec = flyFrom
            if (spec != null) Fly.from(titleView, spec) else { titleView.alpha = 1f; Fly.contentIn(listOf(titleView), delay = 0) }
            Fly.contentIn(rest)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { turnBack() }
        }
    }

    private var leaving = false
    private lateinit var titleView: TextView
    private var flyFrom: FloatArray? = null

    override fun onResume() {
        super.onResume()
        leaving = false
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (Skin.CHANNEL) {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        } else turnBack()
    }

    /** back to the settings: the page turns out, then closes without the system's own animation */
    private fun turnBack() {
        if (leaving) return
        leaving = true
        currentFocus?.let { (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(it.windowToken, 0) }
        val close = {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        // the content sinks away and the title shrinks back into the row it came from
        val rows = Turnstile.visibleRows(scroll).filter { it !== titleView }
        val spec = flyFrom
        if (spec != null && scroll.scrollY < titleView.bottom) {
            Fly.contentOut(rows)
            Fly.to(titleView, spec) { close() }
        } else Fly.contentOut(Turnstile.visibleRows(scroll)) { close() }
    }

    protected fun text(s: String, sp: Float, tf: android.graphics.Typeface, top: Int = 0, color: Int = fg, parent: LinearLayout = column): TextView =
        TextView(this).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = tf
            setTextColor(color)
            includeFontPadding = false
            parent.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (top * dp).toInt() })
        }

    protected fun header(s: String): TextView {
        if (Skin.CHANNEL) {
            // a soft caption over a new card; what follows goes into the card
            val (title, card) = ChannelUi.section(this, page, theme, dp, s)
            column = card
            return title
        }
        return text(s, 32f, Fonts.light(this), top = 28, color = theme.accent)
    }

    protected fun note(s: String): TextView = text(s, 15f, Fonts.regular(this), top = 8, color = theme.subText)

    protected fun button(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        typeface = Fonts.semibold(this@MetroPage)
        setTextColor(fg)
        gravity = Gravity.CENTER
        minHeight = (48 * dp).toInt()
        background = GradientDrawable().apply { setStroke((2 * dp).toInt(), fg); setColor(0) }
        if (Skin.CHANNEL) ChannelUi.styleButton(this, theme, dp)
        setOnClickListener { onClick() }
        column.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ((if (Skin.CHANNEL) 6 else 10) * dp).toInt() })
    }

    /** the text box of the "try it" field: white with an accent border */
    protected fun input(hint: String, type: Int, lines: Int = 1): EditText = EditText(this).apply {
        this.hint = hint
        setHintTextColor(theme.subText)
        setTextColor(0xFF000000.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
        typeface = Fonts.regular(this@MetroPage)
        inputType = type
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
        if (lines > 1) { minLines = lines; gravity = Gravity.TOP or Gravity.START } else setSingleLine()
        background = GradientDrawable().apply {
            setColor(0xFFFFFFFF.toInt())
            setStroke((2 * dp).toInt(), theme.accent)
        }
        setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
        contentDescription = hint
        if (Skin.CHANNEL) ChannelUi.styleInput(this, theme, dp)
        column.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ((if (Skin.CHANNEL) 8 else 10) * dp).toInt() })
    }

    protected fun toggle(label: String, initial: Boolean, onChange: (Boolean) -> Unit) {
        if (Skin.CHANNEL) { ChannelUi.toggle(this, column, theme, dp, label, initial, onChange); return }
        // the setting's name, large, with its switch beside it: the switch itself says on or off
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (14 * dp).toInt(), 0, (8 * dp).toInt())
        }
        val name = TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Fonts.semilight(this@MetroPage)
            setTextColor(fg)
            includeFontPadding = false
        }
        val sw = MetroToggle(this, theme.accent, fg, theme).apply {
            checked = initial
            contentDescription = label
            onCheckedChange = { onChange(it) }
        }
        row.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = (16 * dp).toInt() })
        row.addView(sw, LinearLayout.LayoutParams((64 * dp).toInt(), (30 * dp).toInt()))
        row.setOnClickListener { sw.toggleUser() }
        column.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** a list row: a main line, an optional second line, and an accent action on the right */
    protected fun listRow(parent: LinearLayout, main: String, sub: String?, action: String, onAction: () -> Unit, onTap: (() -> Unit)? = null) {
        if (Skin.CHANNEL) { channelListRow(parent, main, sub, action, onAction, onTap); return }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (48 * dp).toInt()
            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = main
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Fonts.semilight(this@MetroPage)
            setTextColor(fg)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        })
        if (sub != null) texts.addView(TextView(this).apply {
            text = sub
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Fonts.regular(this@MetroPage)
            setTextColor(theme.subText)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            text = action
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Fonts.semibold(this@MetroPage)
            setTextColor(theme.accent)
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), 0, (8 * dp).toInt())
            contentDescription = "$action $main"
            setOnClickListener { onAction() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (onTap != null) texts.setOnClickListener { onTap() }
        parent.addView(row)
    }

    /** the channel list row: the lines on the left, the action as a small tile, hairlines between rows */
    private fun channelListRow(parent: LinearLayout, main: String, sub: String?, action: String, onAction: () -> Unit, onTap: (() -> Unit)?) {
        if (parent.childCount > 0 && parent.getChildAt(parent.childCount - 1).tag == ChannelUi.ROW) ChannelUi.divider(this, parent, theme, dp)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (56 * dp).toInt()
            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
            tag = ChannelUi.ROW
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = main
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Fonts.regular(this@MetroPage)
            setTextColor(fg)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        })
        if (sub != null) texts.addView(TextView(this).apply {
            text = sub
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Fonts.semilight(this@MetroPage)
            setTextColor(theme.subText)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val m = ChannelUi.margin(dp).toInt()
        row.addView(TextView(this).apply {
            text = action
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Fonts.regular(this@MetroPage)
            setTextColor(fg)
            gravity = Gravity.CENTER
            background = ChannelUi.Tile(theme, dp, ChannelUi.tileFace(theme), pressable = true)
            setPadding(m + (12 * dp).toInt(), m + (6 * dp).toInt(), m + (12 * dp).toInt(), m + (6 * dp).toInt())
            minHeight = (44 * dp).toInt()
            contentDescription = "$action $main"
            setOnClickListener { onAction() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = (8 * dp).toInt() })
        if (onTap != null) texts.setOnClickListener { onTap() }
        parent.addView(row)
    }

    protected fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    protected fun onTextChanged(e: EditText, f: (String) -> Unit) = e.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) { f(s?.toString().orEmpty()) }
    })
}

/**
 * The personal dictionary of one language: the words the keyboard learned (or the user added),
 * searchable, deletable one by one or all at once, plus export / import of every language's words
 * and the text shortcuts as one plain text file through the system file picker.
 *
 * The keyboard runs in the same process and uses the same [Engines] bundles, so changes here are
 * live in it at once; they are saved right away.
 */
class DictionaryActivity : MetroPage() {
    override val pageTitle = "personal dictionary"
    private var lang = "en"
    private var bundle: Engines.Bundle? = null
    private var query = ""
    private lateinit var languageRow: LinearLayout
    private lateinit var countLabel: TextView
    private lateinit var list: LinearLayout

    override fun buildPage() {
        val enabled = Prefs.languages(prefs)
        lang = prefs.getString(Prefs.CURRENT_LANG, enabled.first())!!.takeIf { c -> Languages.all.any { it.code == c } } ?: enabled.first()

        note("words the keyboard learned from your typing, or that you added. they are suggested and never corrected.")
        text("language", 15f, Fonts.regular(this), top = 14, color = theme.subText)
        languageRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(languageRow)
        renderLanguages()

        header("add a word")
        val add = input("new word", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        add.setOnEditorActionListener { _, _, _ -> addWord(add); true }
        button("add") { addWord(add) }

        header("your words")
        val search = input("search", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        onTextChanged(search) { query = it.trim(); renderWords() }
        countLabel = note("")
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (6 * dp).toInt() })
        button("clear everything learned") { confirmClear() }

        header("backup")
        note("your words in every language and your text shortcuts, as a plain text file you can keep or move to another phone.")
        button("export") {
            val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, "tiletype-keyboard-dictionary.txt")
            runCatching { startActivityForResult(i, REQ_EXPORT) }.onFailure { toast("no file picker found") }
        }
        button("import") {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/*")
            runCatching { startActivityForResult(i, REQ_IMPORT) }.onFailure { toast("no file picker found") }
        }
        note("the words and shortcuts saved in Android's own personal dictionary (settings → languages → personal dictionary). Android shows it only to the keyboard in use.")
        button("import android's personal dictionary") { importAndroidDictionary() }
        load()
    }

    private fun renderLanguages() {
        languageRow.removeAllViews()
        if (Skin.CHANNEL) {
            ChannelUi.options(this, languageRow, theme, dp, Languages.all.map { it.name to (it.code == lang) }) { i ->
                val l = Languages.all[i]
                if (l.code != lang) { lang = l.code; bundle = null; renderLanguages(); load() }
            }
            return
        }
        for (l in Languages.all) {
            TextView(this).apply {
                text = l.name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                typeface = Fonts.semilight(this@DictionaryActivity)
                setTextColor(if (l.code == lang) theme.accent else fg)
                setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
                setOnClickListener {
                    if (l.code != lang) { lang = l.code; bundle = null; renderLanguages(); load() }
                }
                languageRow.addView(this)
            }
        }
    }

    private fun load() {
        countLabel.text = "loading…"
        list.removeAllViews()
        val want = lang
        Engines.get(this, want) { b ->
            if (want != lang || isFinishing) return@get
            bundle = b
            renderWords()
        }
    }

    private fun renderWords() {
        val b = bundle ?: return
        list.removeAllViews()
        val collator = Collator.getInstance(b.dict.locale)
        val all = b.history.learnedWords().sortedWith { x, y -> collator.compare(x, y) }
        val q = b.dict.lower(query)
        val shown = if (q.isEmpty()) all else all.filter { q in it }
        countLabel.text = when {
            all.isEmpty() -> "no words yet."
            q.isNotEmpty() -> "${shown.size} of ${all.size} words"
            all.size == 1 -> "1 word"
            else -> "${all.size} words"
        }
        for (w in shown.take(MAX_SHOWN)) {
            listRow(list, b.dict.display(w), null, "delete", {
                Engines.forgetWord(b, w)
                Engines.save(this)
                renderWords()
            })
        }
        if (shown.size > MAX_SHOWN) {
            text("search to see the other ${shown.size - MAX_SHOWN}.", 15f, Fonts.regular(this), top = 8, color = theme.subText, parent = list)
        }
    }

    private fun addWord(field: EditText) {
        val b = bundle ?: return
        val w = b.dict.lower(field.text.toString().trim())
        if (!PersonalData.isUsableWord(w)) { toast("type one word, without spaces"); return }
        if (Engines.addWord(b, w)) {
            Engines.save(this)
            toast("“${b.dict.display(w)}” added")
        } else toast("“${b.dict.display(w)}” is already there")
        field.setText("")
        renderWords()
    }

    private fun confirmClear() {
        val name = Languages.of(lang).name
        AlertDialog.Builder(this)
            .setTitle("clear everything learned?")
            .setMessage("the keyboard forgets every word it learned in $name, how often you use words and which words follow each other. this can't be undone.")
            .setPositiveButton("clear") { _, _ ->
                Engines.clearHistory(this, lang)
                bundle = null
                toast("learned words removed")
                load()
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQ_EXPORT -> export(uri)
            REQ_IMPORT -> import(uri)
        }
    }

    private fun export(uri: Uri) {
        val shortcuts = ShortcutStore.get(this).all()
        val app = applicationContext
        // on the engine worker: after any save still queued, and off the main thread
        Engines.worker.execute {
            val words = LinkedHashMap<String, List<String>>()
            for (l in Languages.all) {
                val collator = Collator.getInstance(WordDictionary.localeFor(l.code))
                words[l.code] = Engines.learnedWords(app, l.code).sortedWith { x, y -> collator.compare(x, y) }
            }
            val text = PersonalData.write(PersonalData.Content(words, shortcuts))
            val ok = runCatching {
                val out = runCatching { contentResolver.openOutputStream(uri, "wt") }.getOrNull() ?: contentResolver.openOutputStream(uri, "w")
                out!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            }.isSuccess
            val n = words.values.sumOf { it.size }
            runOnUiThread { toast(if (ok) "exported $n words and ${shortcuts.size} shortcuts" else "couldn't write the file") }
        }
    }

    private fun import(uri: Uri) {
        Engines.worker.execute {
            val content = runCatching {
                contentResolver.openInputStream(uri)!!.use { input ->
                    val bytes = input.readNBytesCompat(MAX_IMPORT_BYTES + 1)
                    if (bytes.size > MAX_IMPORT_BYTES) error("too big")
                    PersonalData.read(String(bytes, Charsets.UTF_8))
                }
            }.getOrNull()
            runOnUiThread { if (content == null) toast("couldn't read the file") else apply(content) }
        }
    }

    /**
     * Android's user dictionary (UserDictionary.Words): words by locale, some with a shortcut. A word
     * without a locale goes into every language; a shortcut becomes a text shortcut.
     */
    private fun importAndroidDictionary() {
        Engines.worker.execute {
            val words = LinkedHashMap<String, MutableList<String>>()
            val shortcuts = ArrayList<Shortcuts.Entry>()
            val read = runCatching {
                contentResolver.query(
                    android.provider.UserDictionary.Words.CONTENT_URI,
                    arrayOf(android.provider.UserDictionary.Words.WORD, android.provider.UserDictionary.Words.LOCALE, android.provider.UserDictionary.Words.SHORTCUT),
                    null, null, null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        val word = c.getString(0)?.trim().orEmpty()
                        if (word.isEmpty()) continue
                        val locale = c.getString(1).orEmpty()
                        val shortcut = c.getString(2)?.trim().orEmpty()
                        if (shortcut.isNotEmpty() && Shortcuts.isValidTrigger(shortcut)) shortcuts += Shortcuts.Entry(shortcut, word)
                        val langs = Languages.all.map { it.code }.filter { locale.isEmpty() || locale.lowercase().startsWith(it) }
                        for (l in langs) words.getOrPut(l) { ArrayList() } += word
                    }
                    true
                } ?: false
            }.getOrDefault(false)
            runOnUiThread {
                when {
                    !read -> toast("android shares it only with the keyboard in use: choose this keyboard first")
                    words.isEmpty() && shortcuts.isEmpty() -> toast("android's personal dictionary is empty")
                    else -> apply(PersonalData.Content(words, shortcuts))
                }
            }
        }
    }

    private fun apply(content: PersonalData.Content) {
        val store = ShortcutStore.get(this)
        var shortcuts = 0
        for (e in content.shortcuts) if (store.put(e.trigger, e.phrase)) shortcuts++
        ShortcutStore.save(this)
        val langs = content.words.keys.filter { c -> Languages.all.any { it.code == c } }
        var words = 0
        fun next(i: Int) {
            if (i == langs.size) {
                Engines.save(this)
                toast("imported $words words and $shortcuts shortcuts")
                if (!isFinishing) { bundle = null; load() }
                return
            }
            Engines.get(this, langs[i]) { b ->
                for (raw in content.words[langs[i]].orEmpty()) {
                    val w = b.dict.lower(raw)
                    if (PersonalData.isUsableWord(w) && Engines.addWord(b, w)) words++
                }
                next(i + 1)
            }
        }
        next(0)
    }

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < max) {
            val n = read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    companion object {
        private const val REQ_EXPORT = 1
        private const val REQ_IMPORT = 2
        private const val MAX_SHOWN = 300
        private const val MAX_IMPORT_BYTES = 4 * 1024 * 1024
    }
}

/**
 * Text shortcuts: add, edit (tap one) and delete trigger -> phrase pairs, and whether space expands
 * them by itself. The keyboard shares [ShortcutStore], so changes are live at once.
 */
class ShortcutsActivity : MetroPage() {
    override val pageTitle = "text shortcuts"
    private lateinit var formTitle: TextView
    private lateinit var trigger: EditText
    private lateinit var phrase: EditText
    private lateinit var saveButton: TextView
    private lateinit var cancelButton: TextView
    private lateinit var list: LinearLayout
    private lateinit var countLabel: TextView
    /** the trigger of the shortcut being edited, null while adding */
    private var editing: String? = null

    override fun buildPage() {
        note("type a shortcut, like brb or @@, and its phrase shows up first in the suggestion bar: tap it to put the phrase in its place. shortcuts work in private fields too, but never in passwords.")
        toggle("expand shortcuts automatically", prefs.getBoolean(Prefs.EXPAND_SHORTCUTS, false)) {
            prefs.edit().putBoolean(Prefs.EXPAND_SHORTCUTS, it).apply()
        }
        note("space replaces a shortcut with its phrase. backspace right after brings the shortcut back.")

        formTitle = header("add a shortcut")
        // e-mail keys: "@" at hand, no capitals or corrections in the way
        trigger = input("shortcut", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        phrase = input("phrase", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, lines = 2)
        saveButton = button("add") { save() }
        cancelButton = button("cancel") { stopEditing() }
        cancelButton.visibility = View.GONE

        header("your shortcuts")
        countLabel = note("")
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (6 * dp).toInt() })
        render()
    }

    private fun render() {
        list.removeAllViews()
        val all = ShortcutStore.get(this).all().sortedBy { it.trigger.lowercase() }
        countLabel.text = when (all.size) {
            0 -> "no shortcuts yet."
            1 -> "1 shortcut. tap it to change it."
            else -> "${all.size} shortcuts. tap one to change it."
        }
        for (e in all) {
            listRow(list, e.trigger, e.phrase.replace('\n', ' '), "delete", {
                ShortcutStore.get(this).remove(e.trigger)
                ShortcutStore.save(this)
                if (editing == e.trigger) stopEditing()
                render()
            }, onTap = { startEditing(e) })
        }
    }

    private fun save() {
        val t = trigger.text.toString().trim()
        val p = phrase.text.toString().trim()
        if (!Shortcuts.isValidTrigger(t)) { toast("a shortcut is one word or symbol run, without spaces"); return }
        if (p.isEmpty()) { toast("type the phrase it stands for"); return }
        ShortcutStore.get(this).put(t, p, replacing = editing)
        ShortcutStore.save(this)
        toast(if (editing != null) "shortcut saved" else "shortcut added")
        stopEditing()
        render()
    }

    private fun startEditing(e: Shortcuts.Entry) {
        editing = e.trigger
        formTitle.text = "edit shortcut"
        trigger.setText(e.trigger)
        phrase.setText(e.phrase)
        saveButton.text = "save"
        cancelButton.visibility = View.VISIBLE
        scroll.post { scroll.smoothScrollTo(0, formTitle.top) }
    }

    private fun stopEditing() {
        editing = null
        formTitle.text = "add a shortcut"
        trigger.setText("")
        phrase.setText("")
        saveButton.text = "add"
        cancelButton.visibility = View.GONE
    }
}

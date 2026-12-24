package com.metrokeyboard.ime

import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.inputmethodservice.InputMethodService.Insets
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.HapticFeedbackConstants
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.metrokeyboard.engine.ClipboardHistory
import com.metrokeyboard.engine.FieldOptions
import com.metrokeyboard.engine.GestureDecoder
import com.metrokeyboard.engine.InputLogic
import com.metrokeyboard.engine.Milestone
import com.metrokeyboard.engine.ModelPacks
import com.metrokeyboard.engine.Privacy
import com.metrokeyboard.engine.T9
import com.metrokeyboard.engine.ShiftState
import com.metrokeyboard.engine.StripItem
import com.metrokeyboard.engine.Suggester
import com.metrokeyboard.engine.TextNav
import com.metrokeyboard.engine.TextSink
import com.metrokeyboard.engine.TranslateText
import com.metrokeyboard.engine.TypingStats
import com.metrokeyboard.keyboard.FieldKind
import com.metrokeyboard.keyboard.KeyDef
import com.metrokeyboard.keyboard.KeyType
import com.metrokeyboard.keyboard.KeyboardGeometry
import com.metrokeyboard.keyboard.LayoutDef
import com.metrokeyboard.keyboard.Layouts
import com.metrokeyboard.keyboard.Split
import com.metrokeyboard.ui.Accents
import com.metrokeyboard.ui.ChannelArt
import com.metrokeyboard.ui.MetroTheme
import java.util.concurrent.Executors

class MetroIME : InputMethodService(), KeyboardView.Actions, InputLogic.Listener {

    private lateinit var prefs: SharedPreferences
    private lateinit var logic: InputLogic
    private val sink = ConnectionSink()
    private val main = Handler(Looper.getMainLooper())
    private val gestureExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "metro-gesture") }
    private val suggestExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "metro-suggest") }

    private var root: FrameLayout? = null
    /** the keyboard itself under the clear room at the top of the window (see [onComputeInsets]) */
    private lateinit var body: FrameLayout
    private val headroomLoc = IntArray(2)
    private val navLoc = IntArray(2)
    private var insetLeft = 0
    private var insetRight = 0
    private var insetBottom = 0
    private lateinit var strip: SuggestionStripView
    private lateinit var keyboard: KeyboardView
    private lateinit var overlay: OverlayView
    private lateinit var emoji: EmojiPanel
    private lateinit var toolbar: StripToolbar
    private lateinit var clipButton: StripToolbar.ToolButton
    private lateinit var clipPanel: ClipboardPanel
    private lateinit var clipHistory: ClipboardHistory
    private lateinit var editButton: StripToolbar.ToolButton
    private lateinit var editPanel: EditPanel
    private lateinit var lettersButton: StripToolbar.ToolButton
    private lateinit var banner: MilestoneBanner
    /** always in view at the end of the bar while translation is on, over words and tools alike */
    private lateinit var translateButton: StripToolbar.ToolButton
    private var translating = false
    /** the last translation in this field (original to translated): the button takes it back */
    private var lastTranslation: Pair<String, String>? = null
    private lateinit var autofill: AutofillStrip
    /** one-time codes from text messages are offered (direct build only, setting on, permission given) */
    private var smsCodes = false
    /** the field is a password */
    private var password = false
    /** the editing panel's select toggle; [editAnchor] is the end of the selection that stays put */
    private var editSelecting = false
    private var editAnchor = -1
    private var clipboard: ClipboardManager? = null
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { onClipChanged() }
    /** the focused field records nothing personal (see [Privacy]) */
    private var incognito = false

    private var languages: List<String> = listOf("en")
    /** suggest and flow in every chosen language at once, not only the one on the keys */
    private var bothLanguages = false
    /** the flow decoders of the other languages being typed (see [attachExtraLanguages]) */
    private var extraDecoders: List<GestureDecoder> = emptyList()
    private var lang = "en"
    private var field = FieldKind.TEXT
    private var mode = Mode.ALPHA
    private var symbolPage = 0
    private var symbolTyped = false
    private var editorInfo: EditorInfo? = null
    private var selStart = 0
    private var selEnd = 0
    private var lastActionTime = 0L
    private var theme: MetroTheme = MetroTheme.create(true, Accents.color(Accents.DEFAULT))
    private var engineGeometry: KeyboardGeometry? = null
    private var gestureSeq = 0

    private enum class Mode { ALPHA, SYMBOLS, NUMERIC, EMOJI, CLIPBOARD, EDIT }

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
        logic = InputLogic(sink)
        logic.listener = this
        ModelPacks.listen(modelsChanged)
        logic.background = object : InputLogic.Background {
            override fun run(task: () -> Unit) { suggestExecutor.execute(task) }
            override fun post(task: () -> Unit) { main.post(task) }
            override fun runSlow(task: () -> Unit) { Engines.worker.execute(task) }
        }
        readPrefs()
        for (l in languages) Engines.get(this, l) { if (l == lang) attachEngine() }
        clipHistory = ClipStore.get(this)
        logic.shortcuts = ShortcutStore.get(this)
        // the default input method may read the clipboard in the background (Android 10+)
        clipboard = (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.also {
            it.addPrimaryClipChangedListener(clipListener)
        }
    }

    private fun readPrefs() {
        languages = Prefs.languages(prefs)
        lang = prefs.getString(Prefs.CURRENT_LANG, languages.first())!!.let { if (it in languages) it else languages.first() }
        val s = logic.settings
        s.autoCorrect = prefs.getBoolean(Prefs.AUTOCORRECT, true)
        s.autoCap = prefs.getBoolean(Prefs.AUTOCAP, true)
        s.doubleSpacePeriod = prefs.getBoolean(Prefs.DOUBLE_SPACE, true)
        s.suggestions = prefs.getBoolean(Prefs.SUGGESTIONS, true)
        s.learnWords = prefs.getBoolean(Prefs.LEARN, true)
        s.expandShortcuts = prefs.getBoolean(Prefs.EXPAND_SHORTCUTS, false)
        s.turkishRules = prefs.getBoolean(Prefs.TINYFIX, true)
        s.contextCheck = prefs.getBoolean(Prefs.TINYFIX_CONTEXT, true)
        s.sentenceRules = prefs.getBoolean(Prefs.TINYFIX_SENTENCE, true)
        s.englishRules = prefs.getBoolean(Prefs.TINYFIX_EN, true)
        logic.stats = if (prefs.getBoolean(Prefs.STATS, true)) StatsStore.get(this) else null
        bothLanguages = prefs.getBoolean(Prefs.BOTH_LANGUAGES, false)
        theme = Prefs.theme(this, prefs)
        // the phone's own data, each behind its setting and permission (held in memory only)
        if (PhoneData.contactsOn(this, prefs)) {
            PhoneData.refreshContacts(this)
            logic.contacts = PhoneData.contacts
        } else {
            logic.contacts = null
            if (!PhoneData.contacts.isEmpty()) PhoneData.forgetContacts(this)
        }
        smsCodes = SmsSupport.isOn(this, prefs)
        if (!smsCodes && SmsSupport.latestCode != null) SmsSupport.forget(this)
    }

    // ------------------------------------------------------------------ views

    override fun onCreateInputView(): View {
        val ctx = this
        strip = SuggestionStripView(ctx)
        keyboard = KeyboardView(ctx)
        emoji = EmojiPanel(ctx, prefs)
        overlay = OverlayView(ctx, keyboard)
        keyboard.overlay = overlay
        keyboard.actions = this
        keyboard.onGeometry = { g -> onGeometry(g) }
        strip.onPick = { item -> lastActionTime = SystemClock.uptimeMillis(); feedback(KeyType.CHAR); logic.onPick(item) }
        strip.onLongPick = { item -> forgetWord(item) }
        emoji.onEmoji = { e -> lastActionTime = SystemClock.uptimeMillis(); feedback(KeyType.CHAR); logic.onEmoji(e) }
        emoji.onBackToLetters = { setMode(Mode.ALPHA) }
        emoji.onBackspace = { lastActionTime = SystemClock.uptimeMillis(); logic.onBackspace() }
        emoji.onBackspaceRepeat = { on -> if (on) startEmojiRepeat() else stopEmojiRepeat() }
        toolbar = StripToolbar(ctx)
        toolbar.onClipPick = { text -> clipHistory.markFreshUsed(); paste(text) }
        if (SmsSupport.ENABLED) {
            toolbar.onCodePick = { code ->
                SmsSupport.freshCode()?.let { SmsSupport.markUsed(it) }
                paste(code)
                updateToolbar()
            }
        }
        clipButton = toolbar.addButton("clipboard", StripIcons.clipboard) {
            feedback(KeyType.CHAR)
            if (mode == Mode.CLIPBOARD) backToKeys() else setMode(Mode.CLIPBOARD)
        }
        editButton = toolbar.addButton("text editing", StripIcons.textEdit) {
            feedback(KeyType.CHAR)
            if (mode == Mode.EDIT) backToKeys() else setMode(Mode.EDIT)
        }
        lettersButton = toolbar.addEndButton("switch letter keys", StripIcons.toT9) {
            feedback(KeyType.CHAR)
            toggleT9()
        }
        editPanel = EditPanel(ctx)
        editPanel.onAction = { a -> onEditAction(a) }
        editPanel.onSelectToggle = { setEditSelecting(!editSelecting) }
        editPanel.onBackToLetters = { backToKeys() }
        editPanel.onKeyDown = { feedback(KeyType.CHAR) }
        clipPanel = ClipboardPanel(ctx, clipHistory)
        clipPanel.onPaste = { text -> paste(text); backToKeys() }
        clipPanel.onBackToLetters = { backToKeys() }
        clipPanel.onChanged = { ClipStore.save(this); updateToolbar() }

        val column = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val bar = FrameLayout(ctx)
        bar.addView(strip, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        bar.addView(toolbar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        autofill = AutofillStrip(ctx)
        autofill.onChanged = { updateToolbar() }
        bar.addView(autofill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        translateButton = StripToolbar.ToolButton(ctx, StripIcons.translate).apply {
            contentDescription = "translate"
            visibility = View.GONE
            setOnClickListener { feedback(KeyType.CHAR); onTranslate() }
        }
        // a fixed height: a plain view matching its parent would stretch the bar over the whole screen
        val side = (SuggestionStripView.HEIGHT_DP * resources.displayMetrics.density).toInt()
        bar.addView(translateButton, FrameLayout.LayoutParams(side, side, android.view.Gravity.END))
        banner = MilestoneBanner(ctx)
        bar.addView(banner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val keys = FrameLayout(ctx)
        keys.addView(keyboard, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        keys.addView(emoji, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        keys.addView(clipPanel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        keys.addView(editPanel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        emoji.visibility = View.GONE
        clipPanel.visibility = View.GONE
        editPanel.visibility = View.GONE
        column.addView(keys, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // The window reaches a little above the keyboard: clear room where the accent popup of a
        // top-row key opens out whole. It isn't part of the keyboard's space (the app keeps it and its
        // touches, see onComputeInsets); only the overlay draws there.
        val r = FrameLayout(ctx)
        body = FrameLayout(ctx)
        body.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        r.addView(body, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (HEADROOM_DP * resources.displayMetrics.density).toInt()
        })
        r.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        overlay.dimTopOf = body
        body.setOnApplyWindowInsetsListener { _, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or
                        WindowInsets.Type.tappableElement() or
                        WindowInsets.Type.displayCutout(),
                )
                insetLeft = bars.left
                insetRight = bars.right
                insetBottom = bars.bottom
            } else {
                @Suppress("DEPRECATION")
                insetBottom = insets.systemWindowInsetBottom
                insetLeft = 0
                insetRight = 0
            }
            applyBodyInsets()
            insets
        }
        body.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (maxOf(insetBottom, navFrameOverlap()) != body.paddingBottom) {
                body.post { applyBodyInsets() }
            }
        }
        root = r
        applyAppearance()
        return r
    }

    /**
     * Keeps the bottom key row above both system navigation bars and the IME's own nav bar
     * (`NavigationBarController` / `captionBar`), including OEM skins such as HyperOS when the
     * gesture indicator is hidden.
     */
    private fun applyBodyInsets() {
        if (root == null) return
        val bottom = maxOf(insetBottom, navFrameOverlap())
        if (body.paddingLeft != insetLeft || body.paddingRight != insetRight || body.paddingBottom != bottom) {
            body.setPadding(insetLeft, 0, insetRight, bottom)
        }
    }

    /**
     * Geometric fallback for Android 15+ / OEMs where `NavigationBarFrame` is added inside
     * `decorView` and visually overlaps [body] even if `WindowInsets` reports `bottom = 0`.
     * Returns `0` whenever the framework already placed [body] above the bar (e.g. API < 35).
     */
    private fun navFrameOverlap(): Int {
        val decor = window?.window?.decorView as? ViewGroup ?: return 0
        if (decor.height <= 0 || body.height <= 0) return 0
        body.getLocationInWindow(headroomLoc)
        val bodyBottom = headroomLoc[1] + body.height
        var overlap = 0
        for (i in 0 until decor.childCount) {
            val child = decor.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            val h = child.height
            if (h <= 0 || h > decor.height / 3) continue
            if (!child.javaClass.simpleName.contains("NavigationBar", ignoreCase = true)) continue
            child.getLocationInWindow(navLoc)
            val navTop = navLoc[1]
            if (navTop < decor.height / 2) continue
            val o = (bodyBottom - navTop).coerceIn(0, h)
            if (o > overlap) overlap = o
        }
        return overlap
    }

    private fun applyWindowBars() {
        val w = window?.window ?: return
        if (Build.VERSION.SDK_INT >= 29) {
            w.isNavigationBarContrastEnforced = false
        }
        @Suppress("DEPRECATION")
        w.navigationBarColor = if (Build.VERSION.SDK_INT >= 35) {
            Color.TRANSPARENT
        } else if (com.metrokeyboard.ui.Skin.CHANNEL) {
            ChannelArt.barBottom(theme)
        } else {
            theme.background
        }
        if (Build.VERSION.SDK_INT >= 30) {
            w.insetsController?.setSystemBarsAppearance(
                if (theme.dark) 0 else WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        } else {
            @Suppress("DEPRECATION")
            val flags = w.decorView.systemUiVisibility
            @Suppress("DEPRECATION")
            w.decorView.systemUiVisibility = if (theme.dark) {
                flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            } else {
                flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        applyWindowBars()
        root?.requestApplyInsets()
        if (root != null) body.post { applyBodyInsets() }
    }

    private fun applyAppearance() {
        if (root == null) return
        theme = Prefs.theme(this, prefs)
        applyWindowBars()
        // every field focus lands here: only touch what actually changed, so showing the keyboard
        // doesn't re-layout and re-render the whole window
        if (keyboard.theme != theme) {
            if (com.metrokeyboard.ui.Skin.CHANNEL) body.background = ChannelField(theme, resources.displayMetrics.density, footerOf = body)
            else body.setBackgroundColor(theme.background)
            keyboard.theme = theme
        }
        if (strip.theme != theme) strip.theme = theme
        if (toolbar.theme != theme) toolbar.theme = theme
        banner.theme = theme
        if (translateButton.theme != theme) {
            translateButton.theme = theme
            if (com.metrokeyboard.ui.Skin.CHANNEL) translateButton.background = ChannelField(theme, resources.displayMetrics.density, hairline = true)
            else translateButton.setBackgroundColor(theme.background)
        }
        if (autofill.theme != theme) autofill.theme = theme
        emoji.applyTheme(theme)
        clipPanel.applyTheme(theme)
        editPanel.applyTheme(theme)
        keyboard.gestureEnabled = prefs.getBoolean(Prefs.WORD_FLOW, true)
        keyboard.previewEnabled = prefs.getBoolean(Prefs.PREVIEW, true)
        keyboard.colorKeys = prefs.getBoolean(Prefs.COLOR_KEYS, true)
        val rowHeight = Prefs.rowHeight(prefs) * if (isLandscape()) 0.72f else 1f
        if (keyboard.rowHeightDp != rowHeight) keyboard.rowHeightDp = rowHeight
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    /**
     * The app's space ends at the top of the keyboard, not of the window: the clear room above it
     * belongs to the app, and so do its touches, except while an accent popup stands open there.
     */
    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val r = root ?: return
        if (!isInputViewShown || body.height == 0) return
        r.getLocationInWindow(headroomLoc)
        val rootTop = headroomLoc[1]
        body.getLocationInWindow(headroomLoc)
        val top = headroomLoc[1]
        outInsets.contentTopInsets = top
        outInsets.visibleTopInsets = top
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
        val touchTop = if (keyboard.popupWaitsForTap()) rootTop else top
        val touchBottom = maxOf(top + body.height, window?.window?.decorView?.height ?: 0)
        outInsets.touchableRegion.set(0, touchTop, r.width, touchBottom)
    }

    private fun isLandscape() =
        resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    /** letters and symbols in two halves (see [Split]); other layouts come through unchanged */
    private fun splitIfLandscape(l: LayoutDef): LayoutDef =
        if (isLandscape() && prefs.getBoolean(Prefs.SPLIT_LANDSCAPE, true)) Split.apply(l) else l

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        editorInfo = attribute
        // also decides whether a clip copied from this field may be remembered
        incognito = attribute != null && Privacy.isIncognito(attribute.inputType, attribute.imeOptions)
    }

    override fun onFinishInput() {
        super.onFinishInput()
        // the sign-in chips belong to the field that asked for them
        if (root != null) autofill.clear()
        // no field is focused any more (hiding the keyboard alone keeps it): clips copied from now
        // on are not that field's
        incognito = false
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        editorInfo = info
        readPrefs()
        selStart = info?.initialSelStart ?: 0
        selEnd = info?.initialSelEnd ?: 0
        val cls = (info?.inputType ?: 0) and InputType.TYPE_MASK_CLASS
        val variation = (info?.inputType ?: 0) and InputType.TYPE_MASK_VARIATION
        val flags = (info?.inputType ?: 0) and InputType.TYPE_MASK_FLAGS
        field = when {
            cls == InputType.TYPE_CLASS_NUMBER -> FieldKind.NUMBER
            cls == InputType.TYPE_CLASS_DATETIME -> FieldKind.DATETIME
            cls == InputType.TYPE_CLASS_PHONE -> FieldKind.PHONE
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> FieldKind.EMAIL
            variation == InputType.TYPE_TEXT_VARIATION_URI -> FieldKind.URL
            else -> FieldKind.TEXT
        }
        password = Privacy.isPassword(info?.inputType ?: 0)
        incognito = info != null && Privacy.isIncognito(info.inputType, info.imeOptions)
        val plainText = cls == InputType.TYPE_CLASS_TEXT && field == FieldKind.TEXT && !password
        val noSuggest = flags and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0
        fieldOptions = FieldOptions(
            suggestions = plainText && !noSuggest && variation != InputType.TYPE_TEXT_VARIATION_FILTER,
            autoCorrect = plainText && !noSuggest && variation != InputType.TYPE_TEXT_VARIATION_FILTER &&
                variation != InputType.TYPE_TEXT_VARIATION_PERSON_NAME && variation != InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS,
            autoCap = plainText,
            spaceAfterPick = field == FieldKind.TEXT,
            incognito = incognito,
            shortcuts = !password,
            mentions = cls == InputType.TYPE_CLASS_TEXT && field == FieldKind.TEXT && !password,
        )
        lastTranslation = null
        if (root == null) return
        updateTranslateButton()
        mode = when (field) {
            FieldKind.NUMBER, FieldKind.PHONE, FieldKind.DATETIME -> Mode.NUMERIC
            else -> Mode.ALPHA
        }
        symbolPage = 0
        setEditSelecting(false)
        keyboard.enterIcon = enterIconFor(info)
        keyboard.incognito = incognito
        emoji.incognito = incognito
        toolbar.incognito = incognito
        applyAppearance()
        rebuildLayout()
        attachEngine()
        logic.startInput(fieldOptions)
        if (!fieldOptions.suggestions) strip.setItems(emptyList())
        if (smsCodes) {
            SmsSupport.onCode = { updateToolbar() }
            SmsSupport.watch(this)
        }
        updateToolbar()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        if (root != null) banner.hide()
        main.removeCallbacks(typingPause)
        if (SmsSupport.ENABLED) {
            SmsSupport.stop(this)
            SmsSupport.onCode = null
        }
        currentInputConnection?.finishComposingText()
        Engines.save(this)
        StatsStore.save(this)
    }

    override fun onDestroy() {
        ModelPacks.unlisten(modelsChanged)
        clipboard?.removePrimaryClipChangedListener(clipListener)
        main.removeCallbacks(chipExpiry)
        main.removeCallbacks(codeExpiry)
        if (SmsSupport.ENABLED) SmsSupport.stop(this)
        Engines.save(this)
        StatsStore.save(this)
        gestureExecutor.shutdownNow()
        suggestExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun enterIconFor(info: EditorInfo?): EnterIcon {
        if (info == null || info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return EnterIcon.ENTER
        return when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEARCH -> EnterIcon.SEARCH
            EditorInfo.IME_ACTION_GO -> EnterIcon.GO
            EditorInfo.IME_ACTION_NEXT -> EnterIcon.NEXT
            EditorInfo.IME_ACTION_SEND -> EnterIcon.SEND
            EditorInfo.IME_ACTION_DONE -> EnterIcon.DONE
            else -> EnterIcon.ENTER
        }
    }

    private fun rebuildLayout() {
        if (root == null) return
        // the space bar names the language and is swiped to change it
        val spaceLabel = if (languages.size > 1) "‹  ${Languages.of(lang).short}  ›" else ""
        val layout: LayoutDef = splitIfLandscape(when (mode) {
            Mode.NUMERIC -> if (field == FieldKind.DATETIME) Layouts.dateTime() else Layouts.numeric(field == FieldKind.PHONE)
            Mode.SYMBOLS -> Layouts.symbols(symbolPage, Layouts.bottomRow(KeyDef(KeyType.ALPHA, "abc", width = 1.5f), field, spaceLabel))
            else -> if (useT9()) Layouts.t9(lang, spaceLabel) else {
                val bottom = Layouts.bottomRow(KeyDef(KeyType.SYMBOLS, "&123", width = 1.5f), field, spaceLabel)
                val numbers = prefs.getBoolean(Prefs.NUMBER_ROW, false)
                if (lang == "tr") Layouts.qwertyTurkish(bottom, numbers) else Layouts.qwertyEnglish(bottom, numbers)
            }
        })
        updateT9()
        keyboard.locale = com.metrokeyboard.engine.WordDictionary.localeFor(lang)
        keyboard.layoutDef = layout
        val emojiOn = mode == Mode.EMOJI
        val clipOn = mode == Mode.CLIPBOARD
        val editOn = mode == Mode.EDIT
        emoji.visibility = if (emojiOn) View.VISIBLE else View.GONE
        clipPanel.visibility = if (clipOn) View.VISIBLE else View.GONE
        editPanel.visibility = if (editOn) View.VISIBLE else View.GONE
        keyboard.visibility = if (emojiOn || clipOn || editOn) View.INVISIBLE else View.VISIBLE
        val panelHeight = keyboard.measuredHeight.takeIf { it > 0 } ?: (layout.rows.size * Prefs.rowHeight(prefs) * resources.displayMetrics.density).toInt()
        if (emojiOn) {
            emoji.panelHeight = panelHeight
            emoji.ensureBuilt()
        }
        if (clipOn) {
            clipPanel.panelHeight = panelHeight
            clipPanel.refresh()
        }
        if (editOn) editPanel.panelHeight = panelHeight
        keyboard.shift = logic.shift
        updateToolbar()
    }

    /** back from the emoji / clipboard panel to the keys the field uses */
    private fun backToKeys() =
        setMode(if (field == FieldKind.NUMBER || field == FieldKind.PHONE || field == FieldKind.DATETIME) Mode.NUMERIC else Mode.ALPHA)

    private fun setMode(m: Mode) {
        if (m != Mode.EDIT) setEditSelecting(false)
        mode = m
        symbolTyped = false
        rebuildLayout()
    }

    private fun onGeometry(g: KeyboardGeometry) {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            // test harness hook: publish key rectangles in screen coordinates
            keyboard.post {
                val loc = IntArray(2)
                keyboard.getLocationOnScreen(loc)
                val ox = loc[0] + 2f * resources.displayMetrics.density
                val oy = loc[1] + 2f * resources.displayMetrics.density
                val sb = StringBuilder("layout=${g.layout.id} unit=${g.unit} row=${g.rowHeight}")
                for (k in g.keys) {
                    sb.append("\n").append(k.def.type).append('\t').append(k.def.label.ifEmpty { "-" })
                        .append('\t').append((ox + k.centerX).toInt()).append('\t').append((oy + k.centerY).toInt())
                }
                android.util.Log.d("MetroGeom", sb.toString())
            }
        }
        // the engines measure distances on the letter layout only
        if (g.layout.isAlphabetic) {
            engineGeometry = g
            logic.suggester?.geometry = g
            logic.decoder?.geometry = g
            logic.extraSuggesters.forEach { it.geometry = g }
            extraDecoders.forEach { it.geometry = g }
        }
    }

    private var fieldOptions = FieldOptions()
    private val t9Engines = HashMap<String, T9>()

    /** T9 is used for plain text only: passwords, e-mail and web addresses keep the full keyboard */
    private fun t9Possible(): Boolean = field == FieldKind.TEXT && fieldOptions.suggestions

    private fun useT9(): Boolean = prefs.getString(Prefs.LETTERS, "qwerty") == "t9" && t9Possible()

    /** the bar's top-right button: switches the letter keys between the full keyboard and T9 */
    private fun toggleT9() {
        // the word being typed (a T9 key sequence or letters) is kept as it is
        logic.onCursorMovedExternally()
        val next = if (prefs.getString(Prefs.LETTERS, "qwerty") == "t9") "qwerty" else "t9"
        prefs.edit().putString(Prefs.LETTERS, next).apply()
        if (mode != Mode.ALPHA) setMode(Mode.ALPHA) else rebuildLayout()
        updateToolbar()
    }

    private fun updateT9() {
        val b = Engines.peek(lang)
        logic.t9 = if (b != null && useT9() && mode != Mode.NUMERIC) {
            // a reset in settings reloads the dictionary: the T9 index follows it
            t9Engines[lang]?.takeIf { it.dict === b.dict } ?: T9(b.dict, b.history).also { e ->
                t9Engines[lang] = e
                Engines.worker.execute { e.lookup("2") }  // builds its index
            }
        } else null
    }

    private fun attachEngine() {
        attachTinyfix()
        attachEnglishFix()
        val b = Engines.peek(lang)
        if (b == null) {
            logic.suggester = null
            logic.decoder = null
            logic.t9 = null
            logic.extraSuggesters = emptyList()
            extraDecoders = emptyList()
            Engines.get(this, lang) { if (it === Engines.peek(lang)) attachEngine() }
            return
        }
        updateT9()
        val g = engineGeometry?.takeIf { it.layout.id == lang } ?: alphaGeometryFallback()
        if (logic.suggester?.dict !== b.dict) {
            logic.suggester = Suggester(b.dict, g, b.history)
            logic.decoder = g?.let { GestureDecoder(b.dict, it, b.history) }
            logic.history = b.history
            logic.locale = b.dict.locale
        }
        attachExtraLanguages(g)
    }

    /**
     * The other chosen languages, looked up beside the one on the keys ([Prefs.BOTH_LANGUAGES]), so
     * English words come up while typing Turkish without switching. They measure key proximity on
     * the layout actually on screen. The engines are kept between fields: building one walks the
     * whole dictionary.
     */
    private fun attachExtraLanguages(g: KeyboardGeometry?) {
        val others = if (bothLanguages) languages.filter { it != lang } else emptyList()
        val bundles = others.mapNotNull { l ->
            // not loaded yet: load it and come back (loading one already in hand calls back at once,
            // and then peek finds it, so this cannot go round for ever)
            Engines.peek(l) ?: null.also { Engines.get(this, l) { attachEngine() } }
        }
        if (logic.extraSuggesters.map { it.dict } == bundles.map { it.dict }) {
            logic.extraSuggesters.forEach { it.geometry = g }
            if (g != null) extraDecoders.forEach { it.geometry = g }
            return
        }
        logic.extraSuggesters = bundles.map { Suggester(it.dict, g, it.history) }
        extraDecoders = if (g == null) emptyList() else bundles.map { GestureDecoder(it.dict, g, it.history) }
    }

    /** a spelling model was downloaded or deleted: take it up, or let go of it */
    private val modelsChanged: (ModelPacks.Pack) -> Unit = { p ->
        if (ModelPacks.state(this, p) !is ModelPacks.State.Downloading) {
            if (p == ModelPacks.TURKISH) attachTinyfix() else attachEnglishFix()
        }
    }

    /** tinyfix for Turkish (with the context model while its setting is on); the dictionary alone until it is loaded */
    private fun attachTinyfix() {
        val s = logic.settings
        if (lang != Engines.TINYFIX_LANG || !s.turkishRules) {
            logic.tinyfix = null
            return
        }
        val tf = Engines.tinyfix
        logic.tinyfix = tf
        if (tf == null) {
            Engines.tinyfix(this) { loaded -> if (lang == Engines.TINYFIX_LANG && logic.settings.turkishRules) logic.tinyfix = loaded; Engines.useContextModel(this, logic.settings.contextCheck) }
        } else if (s.contextCheck != (tf.contextModel != null)) {
            Engines.useContextModel(this, s.contextCheck)
        }
    }

    /** English tinyfix (spelling and wrong words) while the keyboard is in English and its setting is on */
    private fun attachEnglishFix() {
        if (lang != Engines.ENGLISH_FIX_LANG || !logic.settings.englishRules) {
            logic.englishFix = null
            return
        }
        val en = Engines.englishFix
        logic.englishFix = en
        if (en == null) {
            Engines.englishFix(this) { loaded -> if (lang == Engines.ENGLISH_FIX_LANG && logic.settings.englishRules) logic.englishFix = loaded }
        }
    }

    /** before the view is laid out, a geometry of the same proportions is good enough for proximity */
    private fun alphaGeometryFallback(): KeyboardGeometry? {
        val w = resources.displayMetrics.widthPixels.toFloat()
        val bottom = Layouts.bottomRow(KeyDef(KeyType.SYMBOLS, "&123", width = 1.5f), FieldKind.TEXT, "")
        val numbers = prefs.getBoolean(Prefs.NUMBER_ROW, false)
        val l = splitIfLandscape(if (lang == "tr") Layouts.qwertyTurkish(bottom, numbers) else Layouts.qwertyEnglish(bottom, numbers))
        val h = l.rows.size * Prefs.rowHeight(prefs) * resources.displayMetrics.density
        return KeyboardGeometry(l, w, h, 4f, 4f)
    }

    private fun switchLanguage(step: Int) {
        if (languages.size < 2) return
        val i = (languages.indexOf(lang) + step).mod(languages.size)
        lang = languages[i]
        prefs.edit().putString(Prefs.CURRENT_LANG, lang).apply()
        currentInputConnection?.finishComposingText()
        engineGeometry = null
        logic.suggester = null
        logic.extraSuggesters = emptyList()
        extraDecoders = emptyList()
        rebuildLayout()
        attachEngine()
        logic.onCursorMovedExternally()
    }

    // ------------------------------------------------------------------ keyboard actions

    override fun onKey(key: KeyDef) {
        lastActionTime = SystemClock.uptimeMillis()
        when (key.type) {
            KeyType.CHAR -> {
                logic.onText(key.output, caseable = mode == Mode.ALPHA)
                if (mode == Mode.SYMBOLS) symbolTyped = true
                // "@" from the symbols starts a contact's name: straight back to the letters
                if (key.output == "@" && mode == Mode.SYMBOLS && fieldOptions.mentions && logic.contacts?.isEmpty() == false) setMode(Mode.ALPHA)
            }
            KeyType.SPACE -> {
                logic.onSpace(SystemClock.uptimeMillis())
                if (mode == Mode.SYMBOLS && symbolTyped) setMode(Mode.ALPHA)
            }
            KeyType.BACKSPACE -> logic.onBackspace()
            KeyType.ENTER -> logic.onEnter()
            KeyType.SHIFT -> if (key.label == "lock") logic.setShift(ShiftState.LOCKED) else logic.onShiftKey(SystemClock.uptimeMillis())
            KeyType.SYMBOLS -> { symbolPage = 0; setMode(Mode.SYMBOLS) }
            KeyType.ALPHA -> backToKeys()
            KeyType.SYMBOL_PAGE -> { symbolPage = 1 - symbolPage; rebuildLayout() }
            KeyType.EMOJI -> setMode(Mode.EMOJI)
            KeyType.GLOBE -> switchKeyboard()
            KeyType.T9 -> if (key.output == "1") logic.onT9Punct(SystemClock.uptimeMillis()) else logic.onT9Key(key.output[0])
            KeyType.T9_NEXT -> logic.onT9Next()
        }
    }

    override fun onPopupText(text: String) {
        lastActionTime = SystemClock.uptimeMillis()
        logic.onText(text, caseable = mode == Mode.ALPHA)
    }

    override fun onGesture(xs: FloatArray, ys: FloatArray, count: Int) {
        lastActionTime = SystemClock.uptimeMillis()
        val dec = logic.decoder ?: return
        val g = keyboard.geometry ?: return
        if (!g.layout.isAlphabetic) return
        val decoders = listOf(dec) + extraDecoders
        for (d in decoders) d.geometry = g
        // how far the finger went, on this screen (for the statistics)
        val dm = resources.displayMetrics
        val traceUm = TypingStats.traceMicrometres(xs, ys, count, dm.xdpi, dm.ydpi)
        val seq = ++gestureSeq
        gestureExecutor.execute {
            // every language scores the same trace; the best words of all of them are offered together
            val scored = decoders.flatMap { d ->
                runCatching { d.decode(xs, ys, count, 8) }.getOrDefault(emptyList())
                    .map { d.dict.display(it.word) to it.score }
            }
            val words = scored.sortedByDescending { it.second }.map { it.first }.distinct().take(8)
            main.post {
                if (seq == gestureSeq && words.isNotEmpty()) {
                    lastActionTime = SystemClock.uptimeMillis()
                    logic.onGesture(words, traceUm)
                }
            }
        }
    }

    override fun onSpaceSwipe(direction: Int) = switchLanguage(direction)

    /** the globe key: the next keyboard of the phone, or the list of them when there is no next one */
    override fun onKeyboardPicker() = showKeyboardPicker()

    private fun switchKeyboard() {
        val switched = runCatching { switchToNextInputMethod(false) }.getOrDefault(false)
        if (!switched) showKeyboardPicker()
    }

    private fun showKeyboardPicker() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showInputMethodPicker()
    }

    /** space held: the caret lifts (a tick under the finger) and follows it until the finger is let go */
    override fun onCursorModeStart() {
        // the word being typed stays as it is
        logic.onCursorMovedExternally()
        currentInputConnection?.finishComposingText()
        keyboard.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    override fun onCursorMove(steps: Int) {
        val ic = currentInputConnection ?: return
        val key = if (steps < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(kotlin.math.abs(steps)) {
            // stop at the ends of the text so the focus doesn't jump to another field
            val room = if (steps < 0) ic.getTextBeforeCursor(1, 0) else ic.getTextAfterCursor(1, 0)
            if (room != null && room.isEmpty() && selStart == selEnd) return
            sendEditKey(key)
            if (prefs.getBoolean(Prefs.VIBRATE, true)) keyboard.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    override fun onCursorModeEnd() {
        logic.onCursorMovedExternally()
    }

    override fun onKeyDownFeedback(key: KeyDef) = feedback(key.type)

    private fun feedback(type: KeyType) {
        if (prefs.getBoolean(Prefs.VIBRATE, true)) {
            keyboard.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        if (prefs.getBoolean(Prefs.SOUND, false)) {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val fx = when (type) {
                KeyType.BACKSPACE -> AudioManager.FX_KEYPRESS_DELETE
                KeyType.SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
                KeyType.ENTER -> AudioManager.FX_KEYPRESS_RETURN
                else -> AudioManager.FX_KEYPRESS_STANDARD
            }
            am.playSoundEffect(fx, 0.6f)
        }
    }

    private val emojiRepeat = object : Runnable {
        override fun run() { logic.onBackspace(); main.postDelayed(this, 70) }
    }
    private fun startEmojiRepeat() = main.postDelayed(emojiRepeat, 400)
    private fun stopEmojiRepeat() = main.removeCallbacks(emojiRepeat)

    private fun forgetWord(item: StripItem) {
        val b = Engines.peek(lang) ?: return
        val w = b.dict.lower(item.text)
        if (b.history.isLearned(w)) {
            Engines.forgetWord(b, w)
            Engines.save(this)
            android.widget.Toast.makeText(this, "“${item.text}” removed from your dictionary", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------ text editing panel

    private fun setEditSelecting(on: Boolean) {
        editSelecting = on
        editAnchor = if (on) minOf(selStart, selEnd) else -1
        if (root != null) editPanel.selecting = on
    }

    /** where the moving end of the selection is: the end that is not the anchor */
    private fun selectionFocus(start: Int, end: Int): Int = when (editAnchor) {
        start -> end
        end -> start
        else -> { editAnchor = start; end }
    }

    private fun onEditAction(a: EditPanel.Action) {
        val ic = currentInputConnection ?: return
        // the word being typed stays as it is, and the sentence pass doesn't reach back past an edit
        // made here (the typing logic doesn't see it); onUpdateSelection resyncs it afterwards
        logic.onCursorMovedExternally()
        val sel = editSelecting
        when (a) {
            EditPanel.Action.LEFT -> if (sel || selStart != selEnd || ic.getTextBeforeCursor(1, 0)?.isNotEmpty() != false) sendEditKey(KeyEvent.KEYCODE_DPAD_LEFT, shift = sel)
            EditPanel.Action.RIGHT -> if (sel || selStart != selEnd || ic.getTextAfterCursor(1, 0)?.isNotEmpty() != false) sendEditKey(KeyEvent.KEYCODE_DPAD_RIGHT, shift = sel)
            EditPanel.Action.UP -> sendEditKey(KeyEvent.KEYCODE_DPAD_UP, shift = sel)
            EditPanel.Action.DOWN -> sendEditKey(KeyEvent.KEYCODE_DPAD_DOWN, shift = sel)
            EditPanel.Action.HOME -> sendEditKey(KeyEvent.KEYCODE_MOVE_HOME, shift = sel)
            EditPanel.Action.END -> sendEditKey(KeyEvent.KEYCODE_MOVE_END, shift = sel)
            EditPanel.Action.WORD_LEFT -> moveWord(-1)
            EditPanel.Action.WORD_RIGHT -> moveWord(1)
            EditPanel.Action.SELECT_ALL -> {
                ic.performContextMenuAction(android.R.id.selectAll)
                editSelecting = true
                editAnchor = 0
                editPanel.selecting = true
            }
            EditPanel.Action.COPY -> {
                if (!ic.performContextMenuAction(android.R.id.copy)) copySelection()
                setEditSelecting(false)
            }
            EditPanel.Action.CUT -> {
                if (!ic.performContextMenuAction(android.R.id.cut) && copySelection()) ic.commitText("", 1)
                setEditSelecting(false)
            }
            EditPanel.Action.PASTE -> {
                if (!ic.performContextMenuAction(android.R.id.paste)) {
                    clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.let { paste(it.toString()) }
                } else logic.notePaste()
                setEditSelecting(false)
            }
            EditPanel.Action.DELETE_WORD -> deleteWord()
            EditPanel.Action.UNDO -> sendEditKey(KeyEvent.KEYCODE_Z, ctrl = true)
            EditPanel.Action.REDO -> sendEditKey(KeyEvent.KEYCODE_Z, shift = true, ctrl = true)
        }
    }

    /**
     * A key press as a hardware keyboard would send it. Shift and ctrl go down and up around the
     * key, so editors that track modifier keys themselves (EditText) see them as well as those that
     * read the event's meta state (WebView, Compose).
     */
    private fun sendEditKey(code: Int, shift: Boolean = false, ctrl: Boolean = false) {
        val ic = currentInputConnection ?: return
        val t = SystemClock.uptimeMillis()
        fun send(action: Int, key: Int, meta: Int) = ic.sendKeyEvent(
            KeyEvent(t, t, action, key, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE),
        )
        val shiftMeta = if (shift) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
        val ctrlMeta = if (ctrl) KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON else 0
        if (shift) send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, shiftMeta)
        if (ctrl) send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, shiftMeta or ctrlMeta)
        send(KeyEvent.ACTION_DOWN, code, shiftMeta or ctrlMeta)
        send(KeyEvent.ACTION_UP, code, shiftMeta or ctrlMeta)
        if (ctrl) send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, shiftMeta)
        if (shift) send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0)
    }

    /**
     * Word left / right: the target is computed from the text around the selection ([TextNav]) and
     * set with setSelection; editors that can't tell their text or position get ctrl+arrow instead.
     */
    private fun moveWord(dir: Int) {
        val ic = currentInputConnection ?: return
        val s = minOf(selStart, selEnd)
        val e = maxOf(selStart, selEnd)
        val keyFallback = { sendEditKey(if (dir < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT, shift = editSelecting, ctrl = true) }
        if (s < 0) return keyFallback()
        val before = ic.getTextBeforeCursor(EDIT_WINDOW, 0)?.toString() ?: return keyFallback()
        val selected = if (e > s) ic.getSelectedText(0)?.toString() ?: return keyFallback() else ""
        if (selected.length != e - s) return keyFallback()
        val after = ic.getTextAfterCursor(EDIT_WINDOW, 0)?.toString() ?: return keyFallback()
        val text = before + selected + after
        val base = s - before.length
        val focus = when {
            editSelecting -> selectionFocus(s, e)
            dir < 0 -> s
            else -> e
        }
        val i = focus - base
        val target = base + if (dir < 0) TextNav.wordLeft(text, i) else TextNav.wordRight(text, i)
        if (editSelecting) ic.setSelection(editAnchor, target) else ic.setSelection(target, target)
    }

    private fun deleteWord() {
        val ic = currentInputConnection ?: return
        if (selStart != selEnd) { ic.commitText("", 1); return }
        val before = ic.getTextBeforeCursor(EDIT_WINDOW, 0)?.toString()
        if (before == null) { sendEditKey(KeyEvent.KEYCODE_DEL, ctrl = true); return }
        val n = TextNav.deleteWordLength(before)
        if (n > 0) ic.deleteSurroundingText(n, 0)
    }

    /** copy for editors without the context menu actions; false when nothing is selected */
    private fun copySelection(): Boolean {
        val text = currentInputConnection?.getSelectedText(0)?.toString()
        if (text.isNullOrEmpty()) return false
        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("text", text))
        return true
    }

    // ------------------------------------------------------------------ translation

    private fun updateTranslateButton() {
        val on = prefs.getBoolean(Prefs.TRANSLATE, false) && fieldOptions.mentions
        if (on) {
            Translation.refresh()
            // both word lists tell which language a text is in, also when only one is typed
            for (l in listOf(TranslateText.TURKISH, TranslateText.ENGLISH)) if (Engines.peek(l) == null) Engines.get(this, l) {}
        }
        translateButton.visibility = if (on) View.VISIBLE else View.GONE
        // the words and tools end where the button starts
        val room = if (on) (SuggestionStripView.HEIGHT_DP * resources.displayMetrics.density).toInt() else 0
        for (v in listOf(strip, toolbar, autofill)) {
            val lp = v.layoutParams as FrameLayout.LayoutParams
            if (lp.rightMargin != room) { lp.rightMargin = room; v.layoutParams = lp }
        }
    }

    private fun toast(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show()

    /** the text to translate: the selection, or everything in the field ([before] and [after] the cursor) */
    private class Source(val selected: Boolean, val before: String, val after: String) {
        val text get() = before + after
    }

    private fun translationSource(ic: android.view.inputmethod.InputConnection): Source? {
        if (selStart != selEnd) return ic.getSelectedText(0)?.toString()?.let { Source(true, it, "") }
        val n = TranslateText.MAX_CHARS + 1
        val before = ic.getTextBeforeCursor(n, 0)?.toString() ?: return null
        val after = ic.getTextAfterCursor(n, 0)?.toString() ?: return null
        return Source(false, before, after)
    }

    /**
     * Translates the selection, or the whole field, into the other language and puts the result in its
     * place. Pressed again right after, it brings the original back.
     */
    private fun onTranslate() {
        if (translating) return
        val ic = currentInputConnection ?: return
        lastActionTime = SystemClock.uptimeMillis()
        // the word being typed stays as it is
        logic.onCursorMovedExternally()
        val undo = lastTranslation
        lastTranslation = null
        if (undo != null && selStart == selEnd && ic.getTextBeforeCursor(undo.second.length, 0)?.toString() == undo.second) {
            replaceAround(ic, undo.second.length, 0, undo.first)
            return
        }
        val source = translationSource(ic) ?: return
        val text = source.text
        when {
            text.none { it.isLetter() } -> return toast("nothing to translate yet")
            text.length > TranslateText.MAX_CHARS -> return toast("too long: select a part to translate")
            Translation.state == Translation.State.DOWNLOADING -> return toast("the translation model is still downloading")
            Translation.state != Translation.State.READY -> return toast("download the translation model in settings › languages")
        }
        val from = TranslateText.languageOf(text, Engines.peek("tr")?.dict, Engines.peek("en")?.dict, lang)
        val field = editorInfo
        translating = true
        translateButton.active = true
        Translation.translate(text, from) { result ->
            translating = false
            if (root != null) translateButton.active = false
            if (result == null) return@translate toast("couldn't translate this")
            // another field, or the text changed meanwhile: it is left as it is
            val now = currentInputConnection
            if (now == null || editorInfo !== field) return@translate
            logic.onCursorMovedExternally()
            val cur = translationSource(now)
            if (cur == null || cur.selected != source.selected || cur.before != source.before || cur.after != source.after) return@translate
            if (result == text) return@translate
            if (source.selected) {
                lastActionTime = SystemClock.uptimeMillis()
                now.commitText(result, 1)
                logic.onCursorMovedExternally()
            } else replaceAround(now, source.before.length, source.after.length, result)
            lastTranslation = text to result
        }
    }

    /** replaces [before] and [after] characters around the cursor with [text], in one step */
    private fun replaceAround(ic: android.view.inputmethod.InputConnection, before: Int, after: Int, text: String) {
        lastActionTime = SystemClock.uptimeMillis()
        ic.beginBatchEdit()
        ic.finishComposingText()
        ic.deleteSurroundingText(before, after)
        ic.commitText(text, 1)
        ic.endBatchEdit()
        logic.onCursorMovedExternally()
    }

    // ------------------------------------------------------------------ logic listener

    override fun onStrip(items: List<StripItem>) {
        if (root == null) return
        strip.setItems(items)
        updateToolbar()
    }

    // ------------------------------------------------------------------ clipboard

    private fun paste(text: String) {
        lastActionTime = SystemClock.uptimeMillis()
        feedback(KeyType.CHAR)
        logic.onPaste(text)
    }

    private fun onClipChanged() {
        val enabled = prefs.getBoolean(Prefs.CLIPBOARD, true)
        if (!enabled) return
        val clip = runCatching { clipboard?.primaryClip }.getOrNull() ?: return
        // apps mark passwords and the like as sensitive (EXTRA_IS_SENSITIVE, honoured before API 33 too)
        val sensitive = runCatching { clip.description?.extras?.getBoolean(EXTRA_IS_SENSITIVE) == true }.getOrDefault(false)
        val text = if (clip.itemCount > 0) clip.getItemAt(0).text else null
        if (!ClipboardHistory.shouldCapture(text, sensitive, incognito, enabled)) return
        if (clipHistory.add(text.toString(), System.currentTimeMillis())) {
            ClipStore.save(this)
            if (root != null && mode == Mode.CLIPBOARD) clipPanel.refresh()
            updateToolbar()
        }
    }

    private val chipExpiry = Runnable { updateToolbar() }
    private val codeExpiry = Runnable { updateToolbar() }

    /** the bar shows the toolbar (and the just-copied chip) whenever it has no words to offer */
    private fun updateToolbar() {
        if (root == null) return
        // the editing panel keeps the tools in view (its button shows it is open)
        val idle = strip.shown.isEmpty() || mode == Mode.EDIT
        toolbar.visibility = if (idle) View.VISIBLE else View.GONE
        clipButton.active = mode == Mode.CLIPBOARD
        editButton.active = mode == Mode.EDIT
        val lettersVisible = if (t9Possible()) View.VISIBLE else View.GONE
        if (lettersButton.visibility != lettersVisible) lettersButton.visibility = lettersVisible
        lettersButton.icon = if (useT9()) StripIcons.toQwerty else StripIcons.toT9
        main.removeCallbacks(chipExpiry)
        val now = System.currentTimeMillis()
        val fresh = if (idle && mode != Mode.CLIPBOARD && prefs.getBoolean(Prefs.CLIPBOARD, true)) clipHistory.fresh(now) else null
        toolbar.setClip(fresh?.text)
        if (fresh != null) main.postDelayed(chipExpiry, (fresh.time + ClipboardHistory.FRESH_MS - now).coerceAtLeast(0L) + 50L)
        if (SmsSupport.ENABLED) {
            main.removeCallbacks(codeExpiry)
            val code = if (idle && mode != Mode.CLIPBOARD && smsCodes) SmsSupport.freshCode(now) else null
            toolbar.setCode(code?.code)
            if (code != null) main.postDelayed(codeExpiry, (code.time + SmsSupport.CODE_FRESH_MS - now).coerceAtLeast(0L) + 50L)
        }
        // sign-in chips from the autofill service cover the tools while there are no words to show
        val autofillVisible = if (autofill.hasChips && strip.shown.isEmpty() &&
            (mode == Mode.ALPHA || mode == Mode.SYMBOLS || mode == Mode.NUMERIC)) View.VISIBLE else View.GONE
        if (autofill.visibility != autofillVisible) autofill.visibility = autofillVisible
    }

    // ------------------------------------------------------------------ autofill (passwords, sign-ins)

    /** Android 11+: asks the autofill service (Samsung Pass, Google, Bitwarden …) for chips in the bar */
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !prefs.getBoolean(Prefs.AUTOFILL, true)) return null
        return runCatching { AutofillChips.request(this, Prefs.theme(this, prefs)) }.getOrNull()
    }

    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || root == null) return false
        val list = response.inlineSuggestions
        if (list.isEmpty()) { autofill.clear(); return true }
        val gen = autofill.begin(list.size)
        val size = android.util.Size(ViewGroup.LayoutParams.WRAP_CONTENT, (AutofillChips.HEIGHT_DP * resources.displayMetrics.density).toInt())
        list.forEachIndexed { i, s ->
            runCatching { s.inflate(this, size, mainExecutor) { v -> autofill.put(gen, i, v) } }
        }
        return true
    }

    /** a milestone was reached while typing: a short banner over the bar (never over a password field) */
    override fun onMilestones(reached: List<Milestone>) {
        if (root == null || password || incognito) return
        val m = reached.first()
        banner.show(m, reached.size - 1)
    }

    override fun onShift(state: ShiftState) {
        if (root != null) keyboard.shift = state
    }

    /** a sentence pass rewrote text before the cursor: the selection change it causes is not the user's */
    override fun onTextReplaced() {
        lastActionTime = SystemClock.uptimeMillis()
    }

    /** about a second without any edit: the typing logic checks the sentence as a whole */
    private val typingPause = Runnable { logic.onTypingPause() }

    // ------------------------------------------------------------------ editor tracking

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        selStart = newSelStart
        selEnd = newSelEnd
        val composing = logic.composingText.isNotEmpty()
        val moved = when {
            newSelStart != newSelEnd -> true
            composing && candidatesStart == -1 -> SystemClock.uptimeMillis() - lastActionTime > 150
            composing && newSelEnd != candidatesEnd -> true
            !composing && SystemClock.uptimeMillis() - lastActionTime > 300 && (oldSelStart != newSelStart) -> true
            else -> false
        }
        // the user's own cursor move: a word ending where they tapped is offered corrections again
        if (moved) logic.onCursorMovedExternally(resume = true)
        main.removeCallbacks(typingPause)
        if (newSelStart == newSelEnd) main.postDelayed(typingPause, TYPING_PAUSE_MS)
    }

    // ------------------------------------------------------------------ the editor

    private inner class ConnectionSink : TextSink {
        private val ic get() = currentInputConnection

        override fun textBefore(n: Int): String = ic?.getTextBeforeCursor(n, 0)?.toString() ?: ""
        override fun textAfter(n: Int): String = ic?.getTextAfterCursor(n, 0)?.toString() ?: ""
        override fun hasSelection() = selStart != selEnd
        override fun setComposing(text: String) { ic?.setComposingText(text, 1) }
        override fun finishComposing() { ic?.finishComposingText() }
        override fun commit(text: String) { ic?.commitText(text, 1) }
        override fun deleteBefore(n: Int) { ic?.deleteSurroundingText(n, 0) }

        /** the word is marked as composing where it stands: nothing is deleted or written */
        override fun composeBefore(word: String) {
            if (!markBefore(word.length)) super.composeBefore(word)
        }

        /** one replacement instead of a deletion and an insertion, so the text around it stays as it is */
        override fun replaceBefore(expected: String, replacement: String): Boolean {
            if (hasSelection() || textBefore(expected.length) != expected) return false
            if (!markBefore(expected.length)) deleteBefore(expected.length)
            commit(replacement)
            return true
        }

        /** makes the [n] characters before the cursor the composing region; false where the editor can't */
        private fun markBefore(n: Int): Boolean {
            val c = ic ?: return false
            val end = cursor(c)
            return end >= n && c.setComposingRegion(end - n, end)
        }

        /** where the cursor is now, asked from the editor ([selEnd] lags behind edits just made); -1 unknown */
        private fun cursor(c: android.view.inputmethod.InputConnection): Int {
            val t = c.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) ?: return -1
            if (t.selectionStart < 0 || t.selectionStart != t.selectionEnd) return -1
            return t.startOffset + t.selectionEnd
        }
        override fun backspaceKey() {
            val c = ic ?: return
            if (selStart != selEnd) { c.commitText("", 1); return }
            // delete a whole emoji / surrogate pair at once
            val before = c.getTextBeforeCursor(8, 0)?.toString().orEmpty()
            if (before.isEmpty()) { sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL); return }
            c.deleteSurroundingText(lastGraphemeLength(before), 0)
        }
        override fun enter() {
            val info = editorInfo
            val c = ic ?: return
            val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
            val noAction = (info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
            val multiLine = (info?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
            when {
                !noAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED -> c.performEditorAction(action)
                multiLine || noAction -> c.commitText("\n", 1)
                else -> sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            }
        }
        override fun capsAtCursor(): Boolean {
            val info = editorInfo ?: return false
            val c = ic ?: return false
            val capFlags = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            if (info.inputType and capFlags != 0) return c.getCursorCapsMode(info.inputType) != 0
            // many apps don't ask for it, but Windows Phone always capitalised sentences
            val before = textBefore(3)
            if (before.isEmpty()) return selStart == 0
            if (before.endsWith("\n")) return true
            val t = before.trimEnd(' ')
            return before.length != t.length && t.isNotEmpty() && t.last() in ".!?"
        }
        override fun beginBatch() { ic?.beginBatchEdit() }
        override fun endBatch() { ic?.endBatchEdit() }
    }

    companion object {
        /** clear room above the keyboard for accent popups of the top row, two rows of letters high */
        const val HEADROOM_DP = 96f
        /** ClipDescription.EXTRA_IS_SENSITIVE (API 33), set by apps on older versions as well */
        private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
        /** how much text around the cursor word moves look at */
        private const val EDIT_WINDOW = 256
        /** this long without an edit counts as a pause in typing (the sentence pass runs) */
        private const val TYPING_PAUSE_MS = 1000L

        /** length of the last user-perceived character (emoji with modifiers/ZWJ, surrogate pairs) */
        fun lastGraphemeLength(s: String): Int {
            if (s.isEmpty()) return 0
            val it = java.text.BreakIterator.getCharacterInstance()
            it.setText(s)
            val end = it.last()
            val start = it.previous()
            return if (start == java.text.BreakIterator.DONE) 1 else end - start
        }
    }
}

package com.metrokeyboard.engine

import com.metrokeyboard.engine.tinyfix.Turkish
import com.metrokeyboard.engine.tinyfix.TurkishAutocorrect
import com.metrokeyboard.engine.tinyfix.TurkishAutocorrect.PriorTypo
import java.util.Locale

/** The editor seen through the keyboard's eyes. The IME backs it with an InputConnection, tests with a buffer. */
interface TextSink {
    fun textBefore(n: Int): String
    fun textAfter(n: Int): String
    fun hasSelection(): Boolean
    /** replace the composing region (or insert at the cursor) with [text], still composing */
    fun setComposing(text: String)
    fun finishComposing()
    /** replace the composing region (if any) with [text] and move the cursor after it */
    fun commit(text: String)
    fun deleteBefore(n: Int)
    /** a real backspace key press: deletes the selection or one (possibly multi-unit) character */
    fun backspaceKey()
    fun enter()
    /** should the next letter be uppercase according to the editor (sentence start etc.) */
    fun capsAtCursor(): Boolean
    fun beginBatch() {}
    fun endBatch() {}

    /**
     * Replaces the [expected] text right before the cursor with [replacement], after reading it
     * again: false (and nothing changed) when the text is no longer exactly [expected].
     */
    fun replaceBefore(expected: String, replacement: String): Boolean {
        if (hasSelection() || textBefore(expected.length) != expected) return false
        deleteBefore(expected.length)
        commit(replacement)
        return true
    }

    /**
     * Makes the finished [word] right before the cursor the composing region again. The text must not
     * change on the way where the editor can help it: some editors (web pages, chat boxes) drop the
     * space before a word that is deleted and written anew, and it ends up joined to the word before.
     */
    fun composeBefore(word: String) {
        deleteBefore(word.length)
        setComposing(word)
    }
}

enum class ShiftState { OFF, ON, LOCKED }

/**
 * @param expansion the phrase of a text shortcut: picking it replaces the trigger just typed
 * @param contact a contact offered after "@": picking it replaces "@name" with the name and number
 */
data class StripItem(
    val text: String, val bold: Boolean = false, val literal: Boolean = false, val expansion: Boolean = false,
    val contact: Contact? = null,
)

data class FieldOptions(
    val suggestions: Boolean = true,
    val autoCorrect: Boolean = true,
    val autoCap: Boolean = true,
    /** URL / e-mail fields never get a space appended after picking a suggestion */
    val spaceAfterPick: Boolean = true,
    /** incognito: nothing typed here is recorded (see [Privacy]); the dictionary still suggests */
    val incognito: Boolean = false,
    /** text shortcuts are offered (everywhere but password fields, also where suggestions are off) */
    val shortcuts: Boolean = true,
    /** "@" and a name offers the user's contacts (plain text fields; never e-mail, web or password fields) */
    val mentions: Boolean = false,
)

data class Settings(
    var autoCorrect: Boolean = true,
    var autoCap: Boolean = true,
    var doubleSpacePeriod: Boolean = true,
    var suggestions: Boolean = true,
    var learnWords: Boolean = true,
    /** a typed shortcut is replaced by its phrase on space (otherwise it is only offered in the bar) */
    var expandShortcuts: Boolean = false,
    /** Turkish: tinyfix's spelling rules decide before the keyboard's own correction (needs [autoCorrect]) */
    var turkishRules: Boolean = true,
    /** Turkish: finished sentences are checked again with tinyfix's sentence-context model */
    var contextCheck: Boolean = true,
    /** Turkish: tinyfix's sentence rules (names, abbreviations: "ankara'ya" -> "Ankara'ya", "nato" -> "NATO") */
    var sentenceRules: Boolean = true,
    /** English: tinyfix-en checks finished sentences for misspellings and real words that don't fit ("form" for "from") */
    var englishRules: Boolean = true,
)

class InputLogic(editor: TextSink) {

    /**
     * The editor, keeping count of how much of the text before the cursor was typed (or dictated)
     * since the field started or the cursor last moved: [typed] chars, -1 while nothing was. The
     * sentence pass never looks further back, so text that was already there or was pasted is
     * left as it is.
     */
    private class RegionSink(private val e: TextSink) : TextSink by e {
        var typed = -1
        private var composingLen = 0

        fun grow(n: Int) { if (typed >= 0) typed = maxOf(0, typed + n) }
        fun forget() { typed = -1; composingLen = 0 }
        /** typing starts (or goes on) at the cursor */
        fun startTyping() { if (typed < 0) typed = 0 }

        override fun setComposing(text: String) { grow(text.length - composingLen); composingLen = text.length; e.setComposing(text) }
        override fun finishComposing() { composingLen = 0; e.finishComposing() }
        override fun commit(text: String) { grow(text.length - composingLen); composingLen = 0; e.commit(text) }
        override fun deleteBefore(n: Int) { grow(-n); e.deleteBefore(n) }
        override fun backspaceKey() {
            if (typed < 0) return e.backspaceKey()
            val before = e.textBefore(PROBE)
            e.backspaceKey()
            grow(-deleted(before, e.textBefore(PROBE)))
        }
        override fun enter() {
            if (typed < 0) return e.enter()
            val before = e.textBefore(PROBE)
            e.enter()
            val after = e.textBefore(PROBE)
            // a line break (an editor action that sends or clears the text adds nothing)
            if (after.length > before.length || (after != before && after.endsWith("\n"))) grow(1)
        }
        override fun replaceBefore(expected: String, replacement: String): Boolean =
            e.replaceBefore(expected, replacement).also { if (it) grow(replacement.length - expected.length) }

        override fun composeBefore(word: String) { composingLen = word.length; e.composeBefore(word) }

        /** how many chars a backspace took, from the text before the cursor before and after it */
        private fun deleted(before: String, after: String): Int {
            if (before.length < PROBE) return before.length - after.length
            for (d in 1 until before.length) if (after.endsWith(before.substring(0, before.length - d))) return d
            return before.length
        }

        companion object { const val PROBE = 32 }
    }

    private val sink = RegionSink(editor)

    interface Listener {
        fun onStrip(items: List<StripItem>)
        fun onShift(state: ShiftState)
        /** the logic rewrote text before the cursor by itself (a sentence pass): not a cursor move */
        fun onTextReplaced() {}
        /** typing just reached these milestones (never in incognito fields: nothing is counted there) */
        fun onMilestones(reached: List<Milestone>) {}
    }

    var listener: Listener? = null
    var suggester: Suggester? = null
    /**
     * The other languages being typed at the same time, looked up beside [suggester] so words of
     * both come up without switching the keyboard. The layout, the case and what is learned still
     * follow [suggester]: only one alphabet can be on the keys.
     */
    var extraSuggesters: List<Suggester> = emptyList()
    var decoder: GestureDecoder? = null
    var history: UserHistory? = null
    /** the user's text shortcuts, read only */
    var shortcuts: Shortcuts? = null
    /** the user's contacts, offered after "@"; null while the setting is off or not allowed */
    var contacts: ContactBook? = null
    /** Turkish spelling engine, set while typing Turkish once it is loaded */
    var tinyfix: Tinyfix? = null
    /** English spelling and wrong-word engine, set while typing English once it is loaded */
    var englishFix: TinyfixEn? = null
    var locale: Locale = Locale.US
    /** milliseconds, for how long a sentence pass's change can be undone */
    var clock: () -> Long = { System.currentTimeMillis() }
    val settings = Settings()
    var field = FieldOptions()

    private val composing = StringBuilder()
    var composingIsGesture = false
        private set

    /** typing statistics (counts only, see [TypingStats]); null while the setting is off */
    var stats: TypingStats? = null
    /** the flowed word on screen, counted once it stays (null: none, or it was taken back) */
    private var flowPending: String? = null
    /** the composing word was resumed by backspacing into it: it was counted when it was first finished */
    private var composingResumed = false
    /**
     * The word became composing because the cursor was put at its end (the user tapped there), not
     * because it is being typed: it gets suggestions, but space never corrects it by itself — a word
     * written earlier and left alone is the user's. Typing a letter into it clears this.
     */
    private var composingTapped = false
    /**
     * The word was finished before and the user only came back to it (backspace over the space after
     * it, or a tap) without changing a letter: what stands there was seen and is not corrected again.
     */
    private var composingUntouched = false
    /**
     * The last thing the user did was delete: they are looking at what stands there, so a pause doesn't
     * let the sentence pass rewrite it (or join the word they went back to with the one before it).
     */
    private var deleting = false
    /** letters typed in a field without suggestions (they are committed one by one, never composing) */
    private var rawRun = 0
    private var rawHasLetter = false
    /** "next" presses for the T9 word being typed */
    private var t9Nexts = 0
    /** the text going through [onText] is an emoji from the emoji panel (one character typed) */
    private var emojiInput = false

    /** T9 predictive text: set while the phone keypad is the letter keyboard, null otherwise */
    var t9: T9? = null
    /** the keys pressed for the T9 word being typed ("4663") */
    private val t9Digits = StringBuilder()
    private var t9Result: T9.Result? = null
    /** which exact match is shown (the "next" key cycles) */
    private var t9Sel = 0
    /** case chosen when the T9 word was started */
    private var t9Case = ShiftState.OFF
    private var lastPunctTime = 0L
    private var lastPunct = -1
    val composingIsT9: Boolean get() = t9Digits.isNotEmpty()
    private var gestureAlternatives: List<String> = emptyList()
    private var lastCorrection: Correction? = null
    private var autoSpaced = false
    private var lastCommittedWord: String? = null
    private var lastShiftTap = 0L
    /** shift was turned on automatically (sentence start), not by the user */
    private var autoShifted = false

    var shift = ShiftState.OFF
        private set

    /**
     * @param expansion a text shortcut was expanded (undoing it protects nothing)
     * @param tinyfix the spans tinyfix changed (their original text): undoing tells tinyfix to leave them alone
     * @param passAt when a sentence pass made it (null: a word's correction at space or punctuation)
     */
    private data class Correction(
        val typed: String,
        val corrected: String,
        val separator: String,
        val expansion: Boolean = false,
        val tinyfix: List<String> = emptyList(),
        val passAt: Long? = null,
    )

    /** a word an earlier step rewrote as a typo, at [from] of its sentence (for the sentence pass) */
    private data class TypoRewrite(val from: Int, val original: String, val replacement: String)

    /** the sentence pass's fixes for [window] (text before the cursor when it was asked for) */
    private class SentenceFixes(val window: String, val fixes: List<TurkishAutocorrect.Fix>)

    val composingText: String get() = composing.toString()

    // ---------------------------------------------------------------- lifecycle

    fun startInput(options: FieldOptions) {
        field = options
        resetState()
        kept.clear()
        lastSentenceWindow = null
        // a new field starts lowercase (caps lock does not carry over), then sentence caps apply
        if (shift != ShiftState.OFF) {
            shift = ShiftState.OFF
            listener?.onShift(shift)
        }
        autoShifted = false
        lastCommittedWord = previousWord()
        updateAutoShift()
        refreshStrip()
    }

    /**
     * The cursor moved by itself (the user tapped elsewhere): forget everything about the current word.
     * @param resume the move was the user's own: a word now ending at the cursor becomes the composing
     *   word again, so tapping after a word offers corrections for it ([resumeComposingAtCursor]).
     */
    fun onCursorMovedExternally(resume: Boolean = false) {
        // the word being typed stays in the text as it is: it is finished
        settleFlow()
        if (composing.isNotEmpty() && !composingIsGesture) {
            val w = composing.toString()
            if (composingIsT9) countT9(w, t9Digits.length + t9Nexts) else if (!composingResumed) countTapped(w)
        }
        endRawWord()
        if (composing.isNotEmpty()) sink.finishComposing()
        resetState()
        lastCommittedWord = previousWord()
        if (resume) {
            sink.beginBatch()
            resumeComposingAtCursor(tapped = true)
            sink.endBatch()
        }
        updateAutoShift()
        refreshStrip()
    }

    private fun resetState() {
        sink.forget()
        flowPending = null
        composingResumed = false
        composingTapped = false
        composingUntouched = false
        deleting = false
        rawRun = 0
        rawHasLetter = false
        t9Nexts = 0
        externalComposing = false
        lastResult = null
        composingContext = null
        pendingFixes = null
        typoRewrites.clear()
        sentenceSeq++
        t9Digits.setLength(0)
        t9Result = null
        lastPunct = -1
        composing.setLength(0)
        composingIsGesture = false
        gestureAlternatives = emptyList()
        lastCorrection = null
        autoSpaced = false
    }

    /** the same word looked up in every language being typed (see [extraSuggesters]) */
    private fun suggestAll(s: Suggester, typed: String, limit: Int = 8, allow: Boolean = true): SuggestResult {
        val extra = extraSuggesters
        val en = englishFix?.takeIf { englishOn }
        val mine = s.suggest(typed, limit, allow, checked = en != null || tinyfixOn)
        val res = if (extra.isEmpty()) mine
        else SuggestResult.merge(listOf(mine) + extra.map { it.suggest(typed, limit, allow) }, limit)
        return if (en != null) withEnglishWords(res, en) else res
    }

    /**
     * English tinyfix's word list is far longer than the dictionary's: a word it knows ("shrub",
     * "harrowing") is not a slip for a more common one. Only a left-out apostrophe is still put back
     * ("cant" -> "can't"). While the engine is busy the word stays as typed.
     */
    private fun withEnglishWords(res: SuggestResult, en: TinyfixEn): SuggestResult {
        val fix = res.autoCorrection ?: return res
        if (fix.replace("'", "").equals(res.typed, ignoreCase = true)) return res
        if (en.knows(res.typed) == false) return res
        return res.copy(typedIsWord = true, autoCorrection = null, candidates = (listOf(res.typed) + res.candidates).distinct(), ranks = emptyList())
    }

    /**
     * [w] is a plain word of one of the other languages being typed, and not a word of the active
     * language itself (shared words like "da"/"de"/"mi" in Turkish or "a"/"in"/"laptop" in English
     * still belong to the active language and keep its rules). Such a word is never autocorrected
     * into this language's nearest word, never rewritten by tinyfix, and never learned here.
     */
    private fun isOtherLanguageWord(
        w: String,
        main: Suggester? = suggester,
        mainHistory: UserHistory? = history,
        extras: List<Suggester> = extraSuggesters,
    ): Boolean {
        if (w.isEmpty() || extras.isEmpty()) return false
        if (main != null) {
            val l = main.dict.lower(w)
            if (main.dict.contains(l) || mainHistory?.isLearned(l) == true) return false
        }
        return extras.any {
            val lower = it.dict.lower(w)
            it.dict.contains(lower) || it.history?.isLearned(lower) == true
        }
    }

    /** locale-aware key for [kept]: Turkish uses [Turkish.lowerTr] (İ->i, I->ı), English uses Locale.US */
    private fun keepKey(w: String, loc: Locale = locale): String =
        if (loc.language == "tr") Turkish.lowerTr(w) else w.lowercase(loc)

    private val suggestionsOn get() = settings.suggestions && field.suggestions
    /** the history to write to: none while incognito (reading it for suggestions is fine) */
    private val recorder: UserHistory? get() = if (this.field.incognito) null else history
    private val autoCorrectOn get() = settings.autoCorrect && field.autoCorrect && suggestionsOn
    /** tinyfix is loaded (Turkish), turned on, and this field gets suggestions */
    private val tinyfixOn get() = tinyfix != null && settings.turkishRules && suggestionsOn
    /** English tinyfix is loaded, turned on, and this field gets suggestions */
    private val englishOn get() = englishFix != null && settings.englishRules && suggestionsOn

    // ---------------------------------------------------------------- keys

    fun onShiftKey(now: Long) {
        shift = when (shift) {
            ShiftState.OFF -> ShiftState.ON
            ShiftState.ON -> if (now - lastShiftTap < DOUBLE_TAP_MS && !autoShifted) ShiftState.LOCKED else ShiftState.OFF
            ShiftState.LOCKED -> ShiftState.OFF
        }
        autoShifted = false
        lastShiftTap = now
        listener?.onShift(shift)
    }

    fun setShift(state: ShiftState) {
        shift = state
        autoShifted = false
        listener?.onShift(shift)
    }

    /** @param caseable false for keys whose case never changes (the symbol pages) */
    fun onText(text: String, caseable: Boolean = true) {
        if (text.length == 1 || (text.length == 2 && Character.isSurrogatePair(text[0], text[1]))) {
            onChar(text, caseable)
        } else {
            // ".com", emoji sequences ...
            tick()
            sink.startTyping()
            sink.beginBatch()
            finishWord(autoCorrect = false, separator = "")
            sink.commit(text)
            sink.endBatch()
            count { add(TypingStats.Stat.CHARS, if (emojiInput) 1L else text.length.toLong()) }
            afterNonWord()
        }
    }

    fun onChar(c: String, caseable: Boolean = true) {
        deleting = false
        val ch = c[0]
        tick()
        lastCorrection = null
        sink.startTyping()
        sink.beginBatch()
        if (composingIsT9 && (isWordChar(ch) || ch == '\'')) finishWord(autoCorrect = false, separator = "")
        if (isWordChar(ch) || (ch == '\'' && composing.isNotEmpty() && !composingIsGesture)) {
            if (composingIsGesture) {
                settleFlow()
                sink.finishComposing()
                composingIsGesture = false
                composing.setLength(0)
                sink.commit(" ")
            }
            autoSpaced = false
            // typing into a tapped word makes it a word being written again
            composingTapped = false
            composingUntouched = false
            val out = if (shift != ShiftState.OFF && caseable) c.uppercase(locale) else c
            composing.append(out)
            if (suggestionsOn) sink.setComposing(composing.toString()) else {
                sink.commit(out)
                composing.setLength(0)
                rawRun++
                if (ch.isLetter()) rawHasLetter = true
            }
            if (shift == ShiftState.ON && caseable) {
                shift = ShiftState.OFF
                autoShifted = false
                listener?.onShift(shift)
            }
            sink.endBatch()
            refreshStrip()
            return
        }
        // punctuation / symbol
        val hadWord = composing.isNotEmpty()
        val corrects = ch in CORRECTING_PUNCT
        finishWord(autoCorrect = corrects, separator = "")
        count { add(TypingStats.Stat.CHARS, 1) }
        if (autoSpaced && ch in ATTACHING_PUNCT && sink.textBefore(1) == " ") {
            // "word |" + "." -> "word. |"
            sink.deleteBefore(1)
            sink.commit("$c ")
            autoSpaced = true
        } else {
            sink.commit(c)
            autoSpaced = false
        }
        sink.endBatch()
        if (hadWord || ch in SENTENCE_END) lastCommittedWord = null
        afterNonWord()
        if (ch in SENTENCE_END) requestSentencePass() else applyPendingFixes()
    }

    fun onSpace(now: Long = System.currentTimeMillis()) {
        var sentenceEnded = false
        tick()
        endRawWord()
        count { add(TypingStats.Stat.CHARS, 1) }
        sink.startTyping()
        if (settings.expandShortcuts) {
            val m = shortcutMatch()
            if (m != null) {
                expand(m, " ", undoable = true)
                lastSpaceTime = now
                return
            }
        }
        sink.beginBatch()
        val hadWord = composing.isNotEmpty()
        if (composingIsGesture) {
            settleFlow()
            sink.finishComposing()
            composing.setLength(0)
            composingIsGesture = false
            sink.commit(" ")
        } else if (hadWord) {
            // the name after "@" is left as typed
            finishWord(autoCorrect = mentionToken() == null, separator = " ")
        } else {
            val before = sink.textBefore(3)
            if (settings.doubleSpacePeriod && before.length >= 2 && before.last() == ' ' &&
                isWordChar(before[before.length - 2]) && now - lastSpaceTime < DOUBLE_SPACE_MS
            ) {
                sink.deleteBefore(1)
                sink.commit(". ")
                lastCommittedWord = null
                sentenceEnded = true
            } else {
                sink.commit(" ")
            }
            lastCorrection = null
        }
        autoSpaced = false
        lastSpaceTime = now
        sink.endBatch()
        updateAutoShift()
        refreshStrip()
        if (sentenceEnded) requestSentencePass() else applyPendingFixes()
    }

    private var lastSpaceTime = 0L

    fun onEnter() {
        tick()
        sink.startTyping()
        sink.beginBatch()
        if (composingIsGesture) {
            settleFlow()
            sink.finishComposing(); composing.setLength(0); composingIsGesture = false
        } else {
            finishWord(autoCorrect = true, separator = "")
        }
        lastCorrection = null
        autoSpaced = false
        sink.endBatch()
        sink.enter()
        count { add(TypingStats.Stat.CHARS, 1) }
        lastCommittedWord = null
        updateAutoShift()
        refreshStrip()
        requestSentencePass()
    }

    fun onBackspace() {
        tick()
        deleting = true
        // a pass on its way judged the text before this
        sentenceSeq++
        pendingFixes = null
        lastSentenceWindow = null
        sink.beginBatch()
        try {
            val corr = lastCorrection
            // a sentence pass changed the text by itself: only a backspace soon after undoes that
            val fresh = corr?.passAt == null || clock() - corr.passAt <= PASS_UNDO_MS
            if (corr != null && composing.isEmpty() && fresh) {
                lastCorrection = null
                val expect = corr.corrected + corr.separator
                if (sink.replaceBefore(expect, corr.typed + corr.separator)) {
                    if (corr.expansion) uncountExpansion(corr.typed, corr.corrected)
                    else count { add(TypingStats.Stat.CORRECTIONS_UNDONE, 1) }
                    if (corr.passAt != null) {
                        // the pass judged this sentence: its spans are left alone in this field only
                        for (o in corr.tinyfix) kept += keepKey(o)
                    } else if (!corr.expansion) {
                        // one word (not a sentence pass's rewritten tail) is protected for the dictionary as well
                        if (corr.typed.none { it.isWhitespace() }) protectWord(corr.typed)
                        for (o in corr.tinyfix) keep(o)
                    }
                    autoSpaced = false
                    return
                }
            }
            lastCorrection = null
            autoSpaced = false
            if (composingIsT9) {
                t9Digits.setLength(t9Digits.length - 1)
                if (t9Digits.isEmpty()) {
                    t9Nexts = 0
                    t9Result = null
                    composing.setLength(0)
                    sink.setComposing("")
                    sink.finishComposing()
                } else {
                    t9Sel = 0
                    showT9()
                }
                return
            }
            if (composing.isNotEmpty()) {
                if (composingIsGesture) {
                    // Word Flow: one backspace removes the whole flowed word (it is not counted)
                    flowPending = null
                    composing.setLength(0)
                    composingIsGesture = false
                    sink.setComposing("")
                    sink.finishComposing()
                } else {
                    composingUntouched = false
                    val cp = composing.codePointBefore(composing.length)
                    composing.setLength(composing.length - Character.charCount(cp))
                    if (composing.isEmpty()) {
                        composingResumed = false
                        sink.setComposing("")
                        sink.finishComposing()
                    } else {
                        sink.setComposing(composing.toString())
                    }
                }
                return
            }
            sink.backspaceKey()
            if (rawRun > 0) rawRun--
            resumeComposingAtCursor()
        } finally {
            sink.endBatch()
            if (composing.isEmpty()) updateAutoShift()
            refreshStrip()
        }
    }

    /**
     * After deleting into a word, or tapping at its end, make it the composing word again so it gets
     * suggestions. Only a word that ends exactly at the cursor: resuming one the cursor sits inside
     * would drag the cursor to its end.
     */
    private fun resumeComposingAtCursor(tapped: Boolean = false) {
        if (!suggestionsOn || sink.hasSelection()) return
        val before = sink.textBefore(MAX_WORD)
        var start = before.length
        while (start > 0 && (isWordChar(before[start - 1]) || (before[start - 1] == '\'' && start > 1 && isWordChar(before[start - 2])))) start--
        val word = before.substring(start)
        if (word.isEmpty() || word.length >= MAX_WORD) return
        val after = sink.textAfter(1)
        if (after.isNotEmpty() && isWordChar(after[0])) return
        composingContext = null
        sink.composeBefore(word)
        composing.setLength(0)
        composing.append(word)
        composingResumed = true
        composingTapped = tapped
        composingUntouched = true
        lastCommittedWord = previousWordBefore(before.substring(0, start))
    }

    /** @param traceUm how far the finger travelled for it, in micrometres ([TypingStats.traceMicrometres]) */
    fun onGesture(candidates: List<String>, traceUm: Long = 0) {
        if (candidates.isEmpty()) return
        deleting = false
        tick()
        endRawWord()
        sink.startTyping()
        sink.beginBatch()
        lastCorrection = null
        if (composingIsGesture) {
            settleFlow()
            sink.finishComposing()
            composing.setLength(0)
            composingIsGesture = false
        } else if (composing.isNotEmpty()) {
            finishWord(autoCorrect = false, separator = "")
        }
        val before = sink.textBefore(1)
        if (before.isNotEmpty() && (isWordChar(before[0]) || before[0] in ATTACHING_PUNCT)) sink.commit(" ")
        val shaped = candidates.map { shapeForShift(it) }
        if (shift == ShiftState.ON) {
            shift = ShiftState.OFF
            autoShifted = false
            listener?.onShift(shift)
        }
        composing.setLength(0)
        composing.append(shaped[0])
        composingIsGesture = true
        gestureAlternatives = shaped
        flowPending = shaped[0]
        count { add(TypingStats.Stat.FLOW_DISTANCE_UM, traceUm) }
        autoSpaced = false
        sink.setComposing(shaped[0])
        sink.endBatch()
        recorder?.recordWord(dictLower(shaped[0]), lastCommittedWord)
        lastCommittedWord = dictLower(shaped[0])
        refreshStrip()
    }

    /** text from the clipboard (history panel or the chip in the bar): inserted as is, never corrected */
    fun onPaste(text: String) {
        if (text.isEmpty()) return
        endRawWord()
        count { add(TypingStats.Stat.PASTES, 1) }
        sink.beginBatch()
        if (composingIsGesture || composing.isNotEmpty() || composingIsT9) finishWord(autoCorrect = false, separator = "")
        // dictated words still composing stay where they are (the paste goes after them)
        if (externalComposing) sink.finishComposing()
        externalComposing = false
        sink.commit(text)
        sink.endBatch()
        // the sentence pass doesn't reach back into it: what is typed next starts a new region
        sink.forget()
        lastCorrection = null
        autoSpaced = false
        lastCommittedWord = previousWord()
        afterNonWord()
    }

    // ---------------------------------------------------------------- T9

    /** a letter key (2-9) of the phone keypad */
    fun onT9Key(digit: Char) {
        val engine = t9 ?: return
        deleting = false
        tick()
        sink.startTyping()
        sink.beginBatch()
        lastCorrection = null
        lastPunct = -1
        if (!composingIsT9) {
            // a word typed some other way (popup letter, gesture) ends here
            if (composing.isNotEmpty() || composingIsGesture) finishWord(autoCorrect = false, separator = "")
            t9Nexts = 0
            t9Case = shift
            if (shift == ShiftState.ON) {
                shift = ShiftState.OFF
                autoShifted = false
                listener?.onShift(shift)
            }
            autoSpaced = false
        }
        t9Digits.append(digit)
        t9Sel = 0
        showT9(engine)
        sink.endBatch()
    }

    /** the "next" key: the following word for the same keys */
    fun onT9Next() {
        val r = t9Result ?: return
        if (!composingIsT9 || r.exact.size < 2) return
        tick()
        t9Nexts++
        t9Sel = (t9Sel + 1) % r.exact.size
        composing.setLength(0)
        composing.append(shapeT9(r.exact[t9Sel]))
        sink.setComposing(composing.toString())
        refreshStrip()
    }

    /** key 1: ". , ? ! ' -", tapping again quickly swaps the mark for the next one */
    fun onT9Punct(now: Long) {
        val marks = T9.PUNCT
        if (lastPunct >= 0 && now - lastPunctTime < PUNCT_CYCLE_MS) {
            val prev = marks[lastPunct]
            val before = sink.textBefore(2)
            val withSpace = before == "$prev "
            if (withSpace || before.endsWith(prev)) {
                tick()
                lastPunct = (lastPunct + 1) % marks.size
                sink.beginBatch()
                sink.deleteBefore(if (withSpace) 2 else 1)
                val next = marks[lastPunct]
                // only marks that close a word keep the space the first one got
                sink.commit(if (withSpace && next[0] in ATTACHING_PUNCT) "$next " else next)
                sink.endBatch()
                lastPunctTime = now
                updateAutoShift()
                return
            }
        }
        onChar(marks[0])
        lastPunct = 0
        lastPunctTime = now
    }

    private fun showT9(engine: T9 = t9!!) {
        val r = engine.lookup(t9Digits.toString())
        t9Result = r
        val word = if (r.exact.isNotEmpty()) r.exact[t9Sel.coerceAtMost(r.exact.size - 1)] else r.shown
        composing.setLength(0)
        composing.append(shapeT9(word))
        sink.setComposing(composing.toString())
        refreshStrip()
    }

    /** the T9 word that was committed becomes the first choice for its keys */
    private fun rememberT9Choice(word: String) {
        if (!settings.learnWords) return
        val engine = t9 ?: return
        val lower = dictLower(word)
        val digits = engine.digitsOf(lower) ?: return
        recorder?.setT9Choice(digits, lower)
    }

    private fun shapeT9(w: String): String {
        val shown = suggester?.dict?.display(w) ?: w
        return when (t9Case) {
            ShiftState.OFF -> shown
            ShiftState.ON -> shown.substring(0, 1).uppercase(locale) + shown.substring(1)
            ShiftState.LOCKED -> shown.uppercase(locale)
        }
    }

    private fun shapeForShift(w: String): String = when (shift) {
        ShiftState.OFF -> w
        ShiftState.ON -> w.substring(0, 1).uppercase(locale) + w.substring(1)
        ShiftState.LOCKED -> w.uppercase(locale)
    }

    fun onPick(item: StripItem) {
        deleting = false
        tick()
        item.contact?.let { insertContact(it); return }
        if (item.expansion) {
            shortcutMatch()?.let { expand(it, if (field.spaceAfterPick) " " else "", undoable = false) }
            return
        }
        val word = item.text
        sink.beginBatch()
        lastCorrection = null
        if (composingIsGesture) {
            // swap the flowed word for an alternative, keep it "live"
            composing.setLength(0)
            composing.append(word)
            flowPending = word
            sink.setComposing(word)
            sink.endBatch()
            refreshStrip(keepGesture = true)
            return
        }
        val typed = composing.toString()
        val wasT9 = composingIsT9
        val t9Presses = t9Digits.length + t9Nexts
        if (composingIsT9) rememberT9Choice(word)
        else if (typed.isNotEmpty() && lastResult?.typed == typed && lastResult?.autoCorrection != null &&
            dictLower(word) == dictLower(typed)
        ) {
            // the user tapped what they typed instead of the bold correction: leave it alone from now on
            protectWord(typed)
        }
        // a picked word is the user's choice: the sentence pass leaves it alone
        if (!composingIsT9 && word.isNotEmpty()) kept += keepKey(word)
        if (composing.isEmpty()) {
            // next-word prediction
            val before = sink.textBefore(1)
            if (before.isNotEmpty() && before[0] != ' ' && before[0] != '\n') sink.commit(" ")
        }
        // a word fixed by tapping into the text keeps the space that already follows it
        val addSpace = field.spaceAfterPick && !composingTapped
        sink.commit(if (addSpace) "$word " else word)
        autoSpaced = addSpace
        composing.setLength(0)
        t9Digits.setLength(0)
        t9Result = null
        sink.endBatch()
        when {
            word.isEmpty() -> {}
            wasT9 -> countT9(word, t9Presses)
            composingResumed -> {}
            typed.isNotEmpty() && dictLower(word) == dictLower(typed) -> countTapped(word)
            // the pick's tap stands for the space it inserts (without that space it is one key more)
            else -> count {
                add(TypingStats.Stat.WORDS_SUGGESTED, 1)
                add(TypingStats.Stat.SAVED_SUGGESTION, maxOf(0, word.length - typed.length - if (addSpace) 0 else 1).toLong())
                add(TypingStats.Stat.CHARS, word.length.toLong())
            }
        }
        composingResumed = false
        composingTapped = false
        composingUntouched = false
        val lower = dictLower(word)
        if (item.literal && typed.isNotEmpty()) learn(lower)
        recorder?.recordWord(lower, lastCommittedWord)
        lastCommittedWord = lower
        updateAutoShift()
        refreshStrip()
        applyPendingFixes()
    }

    // ---------------------------------------------------------------- helpers

    private fun finishWord(autoCorrect: Boolean, separator: String) {
        endRawWord()
        if (composingIsGesture) {
            // a flowed word is final as shown
            settleFlow()
            sink.finishComposing()
            composing.setLength(0)
            composingIsGesture = false
        }
        composingContext = null
        if (composing.isEmpty()) {
            if (separator.isNotEmpty()) sink.commit(separator)
            return
        }
        val typed = composing.toString()
        var final = typed
        val wasT9 = composingIsT9
        val t9Presses = t9Digits.length + t9Nexts
        if (wasT9) rememberT9Choice(typed)
        t9Digits.setLength(0)
        t9Result = null
        // Turkish: the sentence so far + the word, for tinyfix
        val win = if (tinyfixOn && !wasT9) wordWindow(typed) else null
        var spanFixes: List<TurkishAutocorrect.Fix> = emptyList()
        var valid = false
        // a word only come back to is left as it is: the user wrote it and moved on
        val leaveAlone = composingTapped || composingUntouched
        if (autoCorrect && autoCorrectOn && !wasT9 && !leaveAlone && !isTrigger(typed) && isOtherLanguageWord(typed)) {
            // a word of the other language being typed: it is already spelled right, in its own language
            valid = true
        } else if (autoCorrect && autoCorrectOn && !wasT9 && !leaveAlone && !isTrigger(typed)) {
            val r = win?.let { tinyfix?.wordResult(it.text, it.wordStart, settings.sentenceRules) }
            if (r != null) {
                spanFixes = r.fixes.filter { usable(it, win.text) }
                // a Turkish word in any inflection: the dictionary's nearest word doesn't replace it
                valid = r.valid
            }
            // tinyfix busy (a sentence pass, the spell checker): without its veto the word stays as typed
            if (spanFixes.isEmpty() && !valid && (win == null || r != null)) {
                // reuse what the suggestion bar already computed for this exact word
                val cached = lastResult?.takeIf { it.typed == typed && lastResultAllowed }
                val res = cached ?: suggester?.let { suggestAll(it, typed) }
                if (res?.autoCorrection != null) final = res.autoCorrection
            }
        } else if (win != null) {
            valid = tinyfix?.isValid(typed) == true
        }
        lastResult = null
        if (spanFixes.isNotEmpty() && win != null) {
            // the fixes may start in committed text ("hiç bir" -> "hiçbir"): that part is replaced too;
            // one starting inside the word ("ali'yle'ydi") keeps the front of the word
            val from = minOf(spanFixes.first().from, win.wordStart)
            val fixed = TurkishAutocorrect.applyFixes(win.text, spanFixes)
            val original = win.text.substring(from)
            val replacement = fixed.substring(from)
            val committedPart = win.wordStart - from
            if (committedPart > 0) {
                // the word stays in the text as it is, then the whole span is replaced at once
                sink.finishComposing()
                if (!sink.replaceBefore(original, replacement + separator)) {
                    sink.deleteBefore(original.length)
                    sink.commit(replacement + separator)
                }
            } else sink.commit(replacement + separator)
            lastCorrection = Correction(original, replacement, separator, tinyfix = spanFixes.map { it.original })
            var shift = 0
            for (f in spanFixes) {
                if (f.kind == TurkishAutocorrect.FixKind.YAZIM) typoRewrites += TypoRewrite(f.from + shift, f.original, f.replacement)
                shift += f.replacement.length - f.original.length
            }
            final = replacement.substring(replacement.indexOfLast { it.isWhitespace() } + 1)
        } else {
            sink.commit(final + separator)
            lastCorrection = if (final != typed) Correction(typed, final, separator) else null
            if (final != typed && win != null && !sameLetters(typed, final)) typoRewrites += TypoRewrite(win.wordStart, typed, final)
        }
        composing.setLength(0)
        composingIsGesture = false
        if (wasT9) countT9(final, t9Presses) else if (!composingResumed) countTapped(final)
        if (lastCorrection != null) count { add(TypingStats.Stat.AUTOCORRECTIONS, 1) }
        composingResumed = false
        composingTapped = false
        composingUntouched = false
        val lower = dictLower(final)
        if (lower.any { it.isLetter() }) {
            val h = recorder
            // (coming back to a word is not writing it once more)
            if (h != null && settings.learnWords && field.suggestions && !leaveAlone) {
                h.recordWord(lower, lastCommittedWord)
                val known = suggester?.dict?.contains(lower) == true || h.isLearned(lower) || valid ||
                    isOtherLanguageWord(lower)
                if (!known && final == typed && h.count(lower) >= LEARN_AFTER) learn(lower)
            }
            lastCommittedWord = lower
        }
    }

    private fun learn(lower: String) {
        if (!settings.learnWords) return
        val h = recorder ?: return
        lastResult = null
        if (h.learn(lower)) suggester?.dict?.addUserWord(lower)
        tinyfix?.ignore(lower)
        englishFix?.ignore(lower)
    }

    /** the user undid a correction of [word] (or tapped it instead of one): it is left alone from now on */
    private fun protectWord(word: String) {
        val h = recorder ?: return
        val lower = dictLower(word)
        h.protect(lower)
        tinyfix?.ignore(lower)
        englishFix?.ignore(lower)
    }

    /** a span tinyfix changed and the user changed back: never again in this field (and nowhere, unless incognito) */
    private fun keep(original: String) {
        val lower = keepKey(original)
        kept += lower
        val h = recorder ?: return
        // remembered with the protected words (spans too: "hiç bir"), which tinyfix ignores after a restart
        h.protect(lower)
        tinyfix?.ignore(lower)
        englishFix?.ignore(original)
    }

    private fun afterNonWord() {
        updateAutoShift()
        refreshStrip()
    }

    private fun updateAutoShift() {
        if (shift == ShiftState.LOCKED) return
        val want = settings.autoCap && field.autoCap && sink.capsAtCursor()
        val newState = if (want) ShiftState.ON else if (autoShifted) ShiftState.OFF else shift
        if (want) autoShifted = true
        if (newState == ShiftState.OFF) autoShifted = false
        if (newState != shift) {
            shift = newState
            listener?.onShift(shift)
        }
    }

    private fun refreshStrip(keepGesture: Boolean = false) {
        stripSeq++
        // the next word reads its own sentence context
        if (composing.isEmpty()) composingContext = null
        val l = listener ?: return
        // "@" and a name: the contacts take the bar (with no match it falls back to the words)
        val mention = mentionToken()
        if (mention != null) {
            val found = contacts?.find(mention.substring(1), MENTION_LIMIT).orEmpty()
            if (found.isNotEmpty()) { l.onStrip(found.map { StripItem(it.label, contact = it) }); return }
        }
        val chip = shortcutMatch()?.let { (token, entry) ->
            StripItem(Shortcuts.phraseFor(entry, token, locale), bold = settings.expandShortcuts, expansion = true)
        }
        if (!suggestionsOn) { l.onStrip(listOfNotNull(chip)); return }
        if (composingIsT9) {
            val r = t9Result ?: return
            val cur = composing.toString()
            val items = (r.exact.map { shapeT9(it) } + r.longer.map { shapeT9(it) }).distinct()
            l.onStrip(items.map { StripItem(it, bold = it == cur) })
            return
        }
        if (composingIsGesture || keepGesture) {
            val cur = composing.toString()
            l.onStrip(gestureAlternatives.map { StripItem(it, bold = it == cur) })
            return
        }
        if (composing.isEmpty()) {
            if (chip != null) { l.onStrip(listOf(chip)); return }
            val prev = lastCommittedWord
            val before = sink.textBefore(1)
            if (prev != null && (before == " " || before.isEmpty())) {
                val preds = history?.predictions(prev, 3).orEmpty()
                l.onStrip(preds.map { StripItem(suggester?.dict?.display(it) ?: it) })
            } else l.onStrip(emptyList())
            return
        }
        val typed = composing.toString()
        val s = suggester
        if (s == null) { l.onStrip(listOfNotNull(chip) + StripItem(typed, literal = true)); return }
        // a shortcut's trigger and a name after "@" are never autocorrected
        val allow = autoCorrectOn && chip == null && !isTrigger(typed) && mention == null
        val ctx = if (tinyfixOn) stripContext(typed) else null
        val bg = background
        if (bg == null) {
            showResult(l, withTinyfix(suggestAll(s, typed, 8, allow), ctx, allow), allow, chip)
            return
        }
        // the dictionary search runs off the UI thread; only the newest request is shown
        val seq = stripSeq
        bg.run {
            if (seq != stripSeq) return@run   // already outdated by a newer key press
            val res = withTinyfix(suggestAll(s, typed, 8, allow), ctx, allow)
            bg.post { if (seq == stripSeq && composing.toString() == typed) showResult(l, res, allow, chip) }
        }
    }

    private fun showResult(l: Listener, res: SuggestResult, allowed: Boolean, chip: StripItem? = null) {
        lastResult = res
        lastResultAllowed = allowed
        val words = res.candidates.mapIndexed { i, w ->
            // when space expands the shortcut, its chip is the bold one
            val bold = if (chip?.bold == true) false
            else if (res.autoCorrection != null) w == res.autoCorrection else (i == 0 && res.typedIsWord)
            StripItem(w, bold = bold, literal = w == res.typed && !res.typedIsWord)
        }
        l.onStrip(if (chip != null) listOf(chip) + words else words)
    }

    // ---------------------------------------------------------------- text shortcuts

    /**
     * The shortcut the text before the cursor ends with, with the text it matched: the whole run of
     * non-blank characters ("@@", "brb"), or else the word being typed ("(brb"). Nothing while a T9
     * or flowed word is live, inside a word, or where shortcuts are off.
     */
    private fun shortcutMatch(): Pair<String, Shortcuts.Entry>? {
        val sc = shortcuts ?: return null
        if (!field.shortcuts || composingIsT9 || composingIsGesture || sc.isEmpty() || sink.hasSelection()) return null
        val before = sink.textBefore(MAX_WORD)
        var s = before.length
        while (s > 0 && !Character.isWhitespace(before[s - 1])) s--
        val token = before.substring(s)
        if (token.isEmpty() || (s == 0 && before.length >= MAX_WORD)) return null
        val after = sink.textAfter(1)
        if (after.isNotEmpty() && !Character.isWhitespace(after[0])) return null
        sc.find(token, locale)?.let { return token to it }
        val word = composing.toString()
        if (word.isNotEmpty() && word != token && token.endsWith(word)) sc.find(word, locale)?.let { return word to it }
        return null
    }

    /**
     * The "@name" being typed right before the cursor ("@" at the start of a word, then letters or
     * nothing yet), or null. Never inside a word ("ali@mail" is an address), never in fields without
     * [FieldOptions.mentions], never while a T9 or flowed word is composing.
     */
    private fun mentionToken(): String? {
        if (!field.mentions || contacts == null || composingIsT9 || composingIsGesture || sink.hasSelection()) return null
        val before = sink.textBefore(MAX_MENTION + 2)
        var s = before.length
        while (s > 0 && !Character.isWhitespace(before[s - 1])) s--
        val token = before.substring(s)
        if (!token.startsWith("@") || token.length > MAX_MENTION + 1) return null
        if (!token.substring(1).all { isWordChar(it) }) return null
        val after = sink.textAfter(1)
        if (after.isNotEmpty() && !Character.isWhitespace(after[0])) return null
        return token
    }

    /** replaces the "@name" before the cursor with the contact's name and number; nothing about it is learned */
    private fun insertContact(c: Contact) {
        sink.beginBatch()
        if (composing.isNotEmpty()) {
            composing.setLength(0)
            sink.setComposing("")
            sink.finishComposing()
        }
        val token = mentionToken()
        if (token != null) sink.deleteBefore(token.length)
        resetState()
        sink.commit(if (field.spaceAfterPick) c.inserted + " " else c.inserted)
        autoSpaced = field.spaceAfterPick
        sink.endBatch()
        lastCommittedWord = null
        updateAutoShift()
        refreshStrip()
    }

    private fun isTrigger(word: String) = field.shortcuts && shortcuts?.find(word, locale) != null

    /** replaces the matched trigger with the shortcut's phrase; nothing about it is recorded */
    private fun expand(match: Pair<String, Shortcuts.Entry>, separator: String, undoable: Boolean) {
        val (token, entry) = match
        val phrase = Shortcuts.phraseFor(entry, token, locale)
        sink.beginBatch()
        val composed = composing.length
        if (composed > 0) {
            composing.setLength(0)
            sink.setComposing("")
            sink.finishComposing()
        }
        if (token.length > composed) sink.deleteBefore(token.length - composed)
        sink.commit(phrase + separator)
        sink.endBatch()
        composingResumed = false
        count {
            add(TypingStats.Stat.SHORTCUTS, 1)
            add(TypingStats.Stat.WORDS_SHORTCUT, TypingStats.wordCount(phrase).toLong())
            add(TypingStats.Stat.SAVED_SHORTCUT, maxOf(0, phrase.length - token.length).toLong())
            add(TypingStats.Stat.CHARS, phrase.length.toLong())
        }
        lastResult = null
        lastCorrection = if (undoable) Correction(token, phrase, separator, expansion = true) else null
        // the sentence pass leaves a shortcut's phrase as it is
        for (w in phrase.split(' ', '\n')) if (w.isNotEmpty()) kept += keepKey(w)
        // a picked phrase lets punctuation attach to it, like a picked word
        autoSpaced = !undoable && separator.isNotEmpty()
        lastCommittedWord = previousWord()
        updateAutoShift()
        refreshStrip()
    }

    // ---------------------------------------------------------------- typing statistics

    /** the stats to count into: none in incognito (and password) fields, like everything else recorded */
    private val counter: TypingStats? get() = if (this.field.incognito) null else stats

    /** counts into the stats (when counting is on here) and reports the milestones that reached */
    private inline fun count(block: TypingStats.() -> Unit) {
        val s = counter ?: return
        s.block()
        val reached = s.checkMilestones()
        if (reached.isNotEmpty()) listener?.onMilestones(reached)
    }

    /** a key press, pick or gesture: for the active typing time */
    private fun tick() { counter?.activity(clock()) }

    private fun countTapped(word: String) {
        if (word.none { it.isLetter() }) return
        count {
            add(TypingStats.Stat.WORDS_TAPPED, 1)
            add(TypingStats.Stat.CHARS, word.length.toLong())
        }
    }

    /** a T9 word was finished after [presses] key presses (digits and "next") */
    private fun countT9(word: String, presses: Int) {
        t9Nexts = 0
        if (word.none { it.isLetter() }) return
        val multiTap = t9?.multiTapPresses(dictLower(word)) ?: word.length
        count {
            add(TypingStats.Stat.WORDS_T9, 1)
            add(TypingStats.Stat.SAVED_T9, maxOf(0, multiTap - presses).toLong())
            add(TypingStats.Stat.CHARS, word.length.toLong())
        }
    }

    /** the flowed word stays in the text: it counts now, once */
    private fun settleFlow() {
        val w = flowPending ?: return
        flowPending = null
        count {
            add(TypingStats.Stat.WORDS_FLOW, 1)
            add(TypingStats.Stat.SAVED_FLOW, maxOf(0, w.length - 1).toLong())
            add(TypingStats.Stat.CHARS, w.length.toLong())
        }
    }

    /** a word typed letter by letter where nothing composes (no suggestions) ended */
    private fun endRawWord() {
        if (rawRun == 0) return
        val n = rawRun
        val letters = rawHasLetter
        rawRun = 0
        rawHasLetter = false
        if (letters) count {
            add(TypingStats.Stat.WORDS_TAPPED, 1)
            add(TypingStats.Stat.CHARS, n.toLong())
        }
    }

    /** backspace took back a shortcut's expansion: it doesn't count */
    private fun uncountExpansion(trigger: String, phrase: String) {
        val s = counter ?: return
        s.add(TypingStats.Stat.SHORTCUTS, -1)
        s.add(TypingStats.Stat.WORDS_SHORTCUT, -TypingStats.wordCount(phrase).toLong())
        s.add(TypingStats.Stat.SAVED_SHORTCUT, -maxOf(0, phrase.length - trigger.length).toLong())
        s.add(TypingStats.Stat.CHARS, -phrase.length.toLong())
    }

    /** an emoji from the emoji panel */
    fun onEmoji(e: String) {
        count { add(TypingStats.Stat.EMOJI, 1) }
        emojiInput = true
        try { onText(e) } finally { emojiInput = false }
    }

    /** the editor pasted by itself (the editing panel's paste): counted like a clip pasted from the keyboard */
    fun notePaste() = count { add(TypingStats.Stat.PASTES, 1) }

    /** the voice panel listened for [ms] milliseconds */
    fun onVoiceListened(ms: Long) = count { add(TypingStats.Stat.VOICE_MS, ms) }

    // ---------------------------------------------------------------- Turkish: tinyfix

    /** the sentence so far (text before the cursor back to the sentence start) + the word being finished */
    private class WordWindow(val text: String, val wordStart: Int)

    /** the committed part of the composing word's sentence, read once per word for the suggestion bar */
    private var composingContext: String? = null
    /** spans the user insisted on in this field (undone corrections, picked words, shortcut phrases) */
    private val kept: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** typo rewrites in the current sentence, for the sentence pass */
    private val typoRewrites = ArrayList<TypoRewrite>()
    /** sentence-pass fixes waiting for the word being typed to finish */
    private var pendingFixes: SentenceFixes? = null
    /** the window the last sentence pass looked at (unchanged text is not checked twice) */
    private var lastSentenceWindow: String? = null
    /** bumped by every new sentence pass and every cursor move: older results are dropped */
    @Volatile private var sentenceSeq = 0

    private fun wordWindow(typed: String): WordWindow? {
        val before = sink.textBefore(SENTENCE_WINDOW)
        if (!before.endsWith(typed)) return null
        val committed = before.substring(0, before.length - typed.length)
        val sentence = committed.substring(sentenceStart(committed, before.length >= SENTENCE_WINDOW))
        // a word glued to an address, a handle or code is not tinyfix's business
        val run = sentence.substring(sentence.indexOfLast { it.isWhitespace() } + 1) + typed
        if (Tinyfix.isCodeLike(run)) return null
        return WordWindow(sentence + typed, sentence.length)
    }

    private fun stripContext(typed: String): String? {
        composingContext?.let { return it }
        val w = wordWindow(typed) ?: return null
        return w.text.substring(0, w.wordStart).also { composingContext = it }
    }

    /** a tinyfix fix the keyboard may apply: nothing the user kept, no other-language word, no shortcut trigger, address or code */
    private fun usable(fix: TurkishAutocorrect.Fix, window: String): Boolean {
        val o = keepKey(fix.original)
        if (o in kept || o.split(' ').any { it in kept }) return false
        if (fix.original.split(' ').any { isOtherLanguageWord(it) }) return false
        var a = fix.from
        while (a > 0 && !window[a - 1].isWhitespace()) a--
        var b = fix.to
        while (b < window.length && !window[b].isWhitespace()) b++
        for (run in window.substring(a, b).split(' ', '\n', '\t')) {
            if (run.isEmpty()) continue
            if (Tinyfix.isCodeLike(run) || isTrigger(run) || isTrigger(run.trim { !isWordChar(it) })) return false
        }
        return true
    }

    /** the suggestion bar's result with tinyfix's opinion of the word (runs on the suggestion thread) */
    private fun withTinyfix(res: SuggestResult, ctx: String?, allow: Boolean): SuggestResult {
        val tf = tinyfix ?: return res
        val typed = res.typed
        if (ctx == null || typed.isEmpty()) return res
        // a plain word of the other language being typed is not a Turkish word to fix
        if (isOtherLanguageWord(typed)) return res
        val window = ctx + typed
        // flags (a fuzzy search) only for a dead end: no dictionary word starts with what is typed so far
        val lowerTyped = Turkish.lowerTr(typed)
        val deadEnd = !res.typedIsWord && res.candidates.none { it.length > typed.length && Turkish.lowerTr(it).startsWith(lowerTyped) }
        val r = tf.wordResult(window, ctx.length, settings.sentenceRules, flags = deadEnd, waitMs = STRIP_WAIT) ?: return res
        val fixes = r.fixes.filter { usable(it, window) }
        if (fixes.isNotEmpty()) {
            // a join with the word before ("hiç bir"): space does it, the bar has nothing to pick for it
            if (fixes.first().from < ctx.length) return res.copy(autoCorrection = null)
            val word = TurkishAutocorrect.applyFixes(window, fixes).substring(ctx.length)
            return SuggestResult(typed, false, if (allow) word else null, (listOf(word) + res.candidates).distinct())
        }
        // any inflection the morphology knows is a word: no correction, nothing to learn
        if (r.valid) return SuggestResult(typed, true, null, (listOf(typed) + res.candidates).distinct())
        if (!res.typedIsWord && r.suggestions.isNotEmpty()) {
            val extra = r.suggestions.map { Turkish.matchCase(typed, it) }
            val merged = (res.candidates.take(1) + extra + res.candidates.drop(1)).distinctBy { Turkish.lowerTr(it) }.take(8)
            return res.copy(candidates = merged)
        }
        return res
    }

    /** the typing paused (about a second, the IME's timer): the sentence so far is checked as a whole */
    fun onTypingPause() { if (!deleting) requestSentencePass() }

    /** dictated words (not this logic's) are composing at the cursor: no sentence pass touches the text meanwhile */
    private var externalComposing = false

    /**
     * Dictation started composing words at the cursor: a sentence pass on its way is dropped and
     * none runs until they are committed ([onDictated]) or the cursor moves.
     */
    fun onExternalComposing() {
        if (externalComposing) return
        externalComposing = true
        pendingFixes = null
        sentenceSeq++
    }

    /** dictated [text] was committed at the cursor: like a cursor move, but the text counts as typed (the sentence pass checks it) */
    fun onDictated(text: String) {
        count { add(TypingStats.Stat.WORDS_VOICE, TypingStats.wordCount(text).toLong()) }
        val typed = sink.typed
        onCursorMovedExternally()
        sink.typed = maxOf(typed, 0) + text.length
    }

    private val sentencePassOn get() =
        (tinyfixOn || englishOn) && autoCorrectOn && composing.isEmpty() && !composingIsGesture && !composingIsT9 && !externalComposing

    /**
     * The sentence pass: tinyfix over the last sentence with the words on both sides (and the
     * context model, when it is loaded and on), on the engine worker. Its fixes are applied only
     * where the text is still exactly what was checked (see [applyPendingFixes]).
     */
    private fun requestSentencePass() {
        // Turkish tinyfix while typing Turkish, English tinyfix while typing English
        val tf = tinyfix?.takeIf { tinyfixOn }
        val en = englishFix?.takeIf { englishOn && tf == null }
        if (tf == null && en == null) return
        if (!sentencePassOn || sink.hasSelection() || sink.typed <= 0) return
        // in the middle of a word (text after the cursor) the sentence isn't finished
        if (sink.textAfter(1).let { it.isNotEmpty() && isWordChar(it[0]) }) return
        val before = sink.textBefore(SENTENCE_WINDOW)
        val body = before.trimEnd { it.isWhitespace() || it in SENTENCE_END || it == '…' }
        if (body.none { it.isLetter() }) return
        // only what was typed since the field started or the cursor moved, from a word start
        var start = maxOf(sentenceStart(body, before.length >= SENTENCE_WINDOW), before.length - sink.typed)
        if (start > 0 && !before[start - 1].isWhitespace()) while (start < before.length && !before[start].isWhitespace()) start++
        while (start < before.length && before[start].isWhitespace()) start++
        val window = before.substring(start)
        if (window.none { it.isLetter() } || window == lastSentenceWindow) return
        lastSentenceWindow = window
        val priors = typoRewrites.mapNotNull { rewrite -> locate(window, rewrite) }
        // the sentence is over: its rewrites don't carry into the next one
        if (body.length < before.trimEnd().length || before.endsWith("\n")) typoRewrites.clear()
        val seq = ++sentenceSeq
        val rules = settings.sentenceRules
        val withModel = settings.contextCheck
        val bg = background
        // English: common words the keyboard's dictionary knows (above RARE so rare OpenSubtitles typos
        // are still fixed) and learned words are not looked up as misspellings; words exclusive to the
        // other languages and the ones the user kept are not touched. Snapshot state for the worker thread.
        val mainSuggester = suggester
        val dict = mainSuggester?.dict
        val hist = history
        val extras = extraSuggesters.toList()
        val loc = locale
        val knownWord = { w: String ->
            val l = dict?.lower(w) ?: w.lowercase(loc)
            (dict != null && dict.score(l) >= Suggester.RARE) || hist?.isLearned(l) == true
        }
        val skipWord = { w: String ->
            isOtherLanguageWord(w, main = mainSuggester, mainHistory = hist, extras = extras) || keepKey(w, loc) in kept
        }
        val work = {
            val fixes = if (tf != null) tf.sentenceFixes(window, priors, rules, withModel)
            else en!!.sentenceFixes(window, skipWord, knownWord)
            val deliver = { onSentenceFixes(seq, window, fixes) }
            if (bg != null) bg.post(deliver) else deliver()
        }
        if (bg != null) bg.runSlow(work) else work()
    }

    /** where a typo rewrite now is in [window]: where it was put, else its last whole-word occurrence */
    private fun locate(window: String, r: TypoRewrite): PriorTypo? {
        fun wordAt(i: Int) = i >= 0 && i + r.replacement.length <= window.length &&
            window.startsWith(r.replacement, i) &&
            (i == 0 || !isWordChar(window[i - 1])) &&
            (i + r.replacement.length == window.length || !isWordChar(window[i + r.replacement.length]))
        val at = if (wordAt(r.from)) r.from else {
            var i = window.lastIndexOf(r.replacement)
            while (i >= 0 && !wordAt(i)) i = window.lastIndexOf(r.replacement, i - 1)
            i
        }
        return if (at < 0) null else PriorTypo(at, at + r.replacement.length, r.original)
    }

    private fun onSentenceFixes(seq: Int, window: String, fixes: List<TurkishAutocorrect.Fix>) {
        if (seq != sentenceSeq) return
        val ok = fixes.filter { usable(it, window) }
        if (ok.isEmpty()) return
        pendingFixes = SentenceFixes(window, ok)
        applyPendingFixes()
    }

    /**
     * Applies the sentence pass's fixes when no word is being typed: the checked text must still be
     * right before the cursor (possibly followed by text typed since), exactly as it was. Right
     * after (nothing typed since) backspace undoes them.
     */
    private fun applyPendingFixes() {
        val p = pendingFixes ?: return
        if (composing.isNotEmpty() || composingIsGesture || composingIsT9 || externalComposing) return
        pendingFixes = null
        if (!(tinyfixOn || englishOn) || !autoCorrectOn || sink.hasSelection()) return
        val cur = sink.textBefore(p.window.length + MAX_TYPED_SINCE)
        val at = cur.lastIndexOf(p.window)
        if (at < 0) return
        val since = cur.substring(at + p.window.length)
        val from = p.fixes.first().from
        val fixed = TurkishAutocorrect.applyFixes(p.window, p.fixes)
        val oldTail = p.window.substring(from) + since
        val newTail = fixed.substring(from) + since
        sink.beginBatch()
        val replaced = sink.replaceBefore(oldTail, newTail)
        sink.endBatch()
        if (!replaced) return
        count { add(TypingStats.Stat.SENTENCE_FIXES, p.fixes.size.toLong()) }
        // with words typed since, backspace keeps undoing the last of them
        if (since.isEmpty()) lastCorrection = Correction(oldTail, newTail, "", tinyfix = p.fixes.map { it.original }, passAt = clock())
        lastSentenceWindow = fixed + since
        lastCommittedWord = previousWord()
        listener?.onTextReplaced()
        updateAutoShift()
        refreshStrip()
    }

    /** the two spellings differ only in case and Turkish marks (not a typo) */
    private fun sameLetters(a: String, b: String): Boolean = foldMarks(a) == foldMarks(b)

    private fun foldMarks(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in Turkish.lowerTr(s)) {
            val i = "çğıöşüâîû'’".indexOf(c)
            if (i < 0) sb.append(c) else if (i < 9) sb.append("cgiosuaiu"[i])
        }
        return sb.toString()
    }

    /** Runs work off the UI thread and posts results back. Null = everything synchronous (tests). */
    interface Background {
        fun run(task: () -> Unit)
        fun post(task: () -> Unit)
        /** long work (the sentence pass), on the engine's worker */
        fun runSlow(task: () -> Unit) = run(task)
    }

    var background: Background? = null
    @Volatile private var stripSeq = 0
    private var lastResult: SuggestResult? = null
    private var lastResultAllowed = false

    private fun previousWord(): String? = previousWordBefore(sink.textBefore(MAX_WORD))

    private fun previousWordBefore(text: String): String? {
        val t = text.trimEnd(' ')
        if (t.length == text.length && text.isNotEmpty()) return null // cursor is inside/after a word without space
        var s = t.length
        while (s > 0 && isWordChar(t[s - 1])) s--
        val w = t.substring(s)
        return if (w.isEmpty()) null else dictLower(w)
    }

    private fun dictLower(s: String) = suggester?.dict?.lower(s) ?: s.lowercase(locale)

    companion object {
        const val DOUBLE_TAP_MS = 400L
        const val PUNCT_CYCLE_MS = 900L
        const val DOUBLE_SPACE_MS = 1500L
        const val LEARN_AFTER = 2
        const val MAX_WORD = 48
        const val CORRECTING_PUNCT = ".,!?;:)\""
        const val ATTACHING_PUNCT = ".,!?;:)"
        /** how many contacts "@" offers, and how long a name after it may get */
        const val MENTION_LIMIT = 8
        const val MAX_MENTION = 30
        const val SENTENCE_END = ".!?"
        /** how far back the sentence of a word is looked for */
        const val SENTENCE_WINDOW = 300
        /** a backspace this soon after a sentence pass undoes its change (later it just deletes) */
        const val PASS_UNDO_MS = 5_000L
        /** a sentence pass's fixes still apply after this much typing */
        const val MAX_TYPED_SINCE = 200
        /** the suggestion thread waits this long for tinyfix (busy with a sentence pass) */
        const val STRIP_WAIT = 60L

        /**
         * Where the sentence ending [text] starts: after the last sentence end (". ", "! ", "? ",
         * "… ", a line break) and the blanks after it. [truncated]: [text] was cut at the front, so
         * without a sentence end it starts after its first blank (not inside a word).
         */
        fun sentenceStart(text: String, truncated: Boolean): Int {
            var i = text.length - 1
            while (i >= 0) {
                val c = text[i]
                if (c == '\n' || ((c in SENTENCE_END || c == '…') && i + 1 < text.length && text[i + 1].isWhitespace())) break
                i--
            }
            var start = if (i >= 0) i + 1 else if (truncated) text.indexOfFirst { it.isWhitespace() }.let { if (it < 0) text.length else it } else 0
            while (start < text.length && text[start].isWhitespace()) start++
            return start
        }

        fun isWordChar(c: Char) = Character.isLetterOrDigit(c) || Character.getType(c) == Character.NON_SPACING_MARK.toInt()
    }
}

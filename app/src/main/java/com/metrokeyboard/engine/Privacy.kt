package com.metrokeyboard.engine

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * Incognito ("InPrivate") fields: the keyboard records nothing personal there — no learned words,
 * word counts or pairs, T9 choices, emoji recents or clipboard history. Suggestions and
 * autocorrect still work from the dictionary.
 *
 * Only reads the int constants of [InputType] / [EditorInfo] (inlined at compile time), so this is
 * unit-testable on the JVM.
 */
object Privacy {
    fun isPassword(inputType: Int): Boolean {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return (cls == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) ||
            (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    /** the app asked for no personalised learning (incognito tabs, private chats) or it is a password */
    fun isIncognito(inputType: Int, imeOptions: Int): Boolean =
        imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0 || isPassword(inputType)
}

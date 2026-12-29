package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME

object QwertyEnglishWordDeletePolicy {

    private val INELIGIBLE_INPUT_TYPES = setOf(
        InputTypeForIME.None,
        InputTypeForIME.TypeNull,
        InputTypeForIME.TextPassword,
        InputTypeForIME.TextVisiblePassword,
        InputTypeForIME.TextWebPassword,
        InputTypeForIME.NumberPassword,
        InputTypeForIME.Number,
        InputTypeForIME.NumberSigned,
        InputTypeForIME.NumberDecimal,
        InputTypeForIME.Phone,
        InputTypeForIME.Datetime,
        InputTypeForIME.Date,
        InputTypeForIME.Time,
    )

    fun isEligibleContext(
        preferenceEnabled: Boolean,
        fromQwertyDeleteKey: Boolean,
        qwertyMode: TenKeyQWERTYMode,
        inputMode: InputMode,
        currentQwertyRomajiModeForSession: Boolean,
        inputBehavior: ResolvedInputBehavior,
        isQwertyEnglishDirectInputForced: Boolean,
        inputType: InputTypeForIME,
        isSymbolKeyboardShown: Boolean,
    ): Boolean {
        if (!preferenceEnabled) return false
        if (!fromQwertyDeleteKey) return false
        if (isSymbolKeyboardShown) return false
        if (inputMode != InputMode.ModeEnglish) return false
        if (currentQwertyRomajiModeForSession) return false
        if (qwertyMode != TenKeyQWERTYMode.TenKeyQWERTY &&
            qwertyMode != TenKeyQWERTYMode.TenKeyQWERTYRomaji &&
            qwertyMode != TenKeyQWERTYMode.AdaptiveQwerty
        ) {
            return false
        }
        if (inputType in INELIGIBLE_INPUT_TYPES) return false
        return inputBehavior != ResolvedInputBehavior.DIRECT_COMMIT || isQwertyEnglishDirectInputForced
    }

    fun isEnglishWordChar(ch: Char): Boolean {
        if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9') return true
        return ch.isLetter() && Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.LATIN
    }

    /**
     * Returns the UTF-16 length of the trailing English word plus at most one trailing ASCII
     * half-width space `' '`, or `0` if the caller should fall back to normal single-character
     * deletion.
     */
    fun computeTrailingWordWithOptionalSingleSpaceLength(text: String): Int {
        if (text.isEmpty()) return 0
        val end = text.length
        val trailingSpaceCount = if (text.last() == ' ') 1 else 0
        val wordEnd = end - trailingSpaceCount
        if (wordEnd <= 0) return 0
        if (!isEnglishWordChar(text[wordEnd - 1])) return 0

        var wordStart = wordEnd - 1
        while (wordStart > 0) {
            val prev = text[wordStart - 1]
            if (isEnglishWordChar(prev)) {
                wordStart -= 1
                continue
            }
            val isInternalApostrophe =
                (prev == '\'' || prev == '\u2019') &&
                    wordStart - 2 >= 0 &&
                    isEnglishWordChar(text[wordStart - 2]) &&
                    isEnglishWordChar(text[wordStart])
            if (isInternalApostrophe) {
                wordStart -= 1
                continue
            }
            break
        }
        return end - wordStart
    }

    fun computeComposingDeleteLength(composingInput: String): Int {
        return computeTrailingWordWithOptionalSingleSpaceLength(composingInput)
    }
}

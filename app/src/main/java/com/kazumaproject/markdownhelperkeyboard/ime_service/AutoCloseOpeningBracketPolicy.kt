package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME

object AutoCloseOpeningBracketPolicy {

    data class BracketPair(val open: Char, val close: Char)

    private val BRACKET_PAIRS: Map<Char, Char> = mapOf(
        '(' to ')',
        '[' to ']',
        '{' to '}',
        '<' to '>',
        '「' to '」',
        '『' to '』',
        '（' to '）',
        '［' to '］',
        '｛' to '｝',
        '＜' to '＞',
        '【' to '】',
    )

    private val INELIGIBLE_INPUT_TYPES: Set<InputTypeForIME> = setOf(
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

    fun resolvePair(text: String): BracketPair? {
        if (text.length != 1) return null
        val open = text[0]
        val close = BRACKET_PAIRS[open] ?: return null
        return BracketPair(open = open, close = close)
    }

    fun isEligibleInputType(inputType: InputTypeForIME): Boolean {
        return inputType !in INELIGIBLE_INPUT_TYPES
    }

    fun shouldAutoClose(
        preferenceEnabled: Boolean,
        text: String,
        inputType: InputTypeForIME,
        customToggleEditInProgress: Boolean,
        hasTail: Boolean,
    ): BracketPair? {
        if (!preferenceEnabled) return null
        if (customToggleEditInProgress) return null
        if (hasTail) return null
        if (!isEligibleInputType(inputType)) return null
        return resolvePair(text)
    }
}

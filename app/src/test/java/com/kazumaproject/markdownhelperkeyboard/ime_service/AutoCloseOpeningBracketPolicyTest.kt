package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCloseOpeningBracketPolicyTest {

    @Test
    fun resolvesAllSupportedOpeningBrackets() {
        val expected = mapOf(
            "(" to AutoCloseOpeningBracketPolicy.BracketPair('(', ')'),
            "[" to AutoCloseOpeningBracketPolicy.BracketPair('[', ']'),
            "{" to AutoCloseOpeningBracketPolicy.BracketPair('{', '}'),
            "<" to AutoCloseOpeningBracketPolicy.BracketPair('<', '>'),
            "「" to AutoCloseOpeningBracketPolicy.BracketPair('「', '」'),
            "『" to AutoCloseOpeningBracketPolicy.BracketPair('『', '』'),
            "（" to AutoCloseOpeningBracketPolicy.BracketPair('（', '）'),
            "［" to AutoCloseOpeningBracketPolicy.BracketPair('［', '］'),
            "｛" to AutoCloseOpeningBracketPolicy.BracketPair('｛', '｝'),
            "＜" to AutoCloseOpeningBracketPolicy.BracketPair('＜', '＞'),
            "【" to AutoCloseOpeningBracketPolicy.BracketPair('【', '】'),
        )
        for ((input, pair) in expected) {
            assertEquals("Pair mismatch for $input", pair, AutoCloseOpeningBracketPolicy.resolvePair(input))
            assertEquals(
                pair,
                AutoCloseOpeningBracketPolicy.shouldAutoClose(
                    preferenceEnabled = true,
                    text = input,
                    inputType = InputTypeForIME.Text,
                    customToggleEditInProgress = false,
                    hasTail = false,
                ),
            )
        }
    }

    @Test
    fun ignoresClosingBracketsRegularCharsEmptyAndMultiCharStrings() {
        for (input in listOf(")", "]", "}", ">", "」", "』", "a", "1", "", "()", "「」", "（あ）")) {
            assertNull("Expected null for '$input'", AutoCloseOpeningBracketPolicy.resolvePair(input))
        }
    }

    @Test
    fun respectsPreferenceToggleCustomToggleAndTailGuards() {
        assertNull(
            AutoCloseOpeningBracketPolicy.shouldAutoClose(
                preferenceEnabled = false,
                text = "(",
                inputType = InputTypeForIME.Text,
                customToggleEditInProgress = false,
                hasTail = false,
            ),
        )
        assertNull(
            AutoCloseOpeningBracketPolicy.shouldAutoClose(
                preferenceEnabled = true,
                text = "(",
                inputType = InputTypeForIME.Text,
                customToggleEditInProgress = true,
                hasTail = false,
            ),
        )
        assertNull(
            AutoCloseOpeningBracketPolicy.shouldAutoClose(
                preferenceEnabled = true,
                text = "(",
                inputType = InputTypeForIME.Text,
                customToggleEditInProgress = false,
                hasTail = true,
            ),
        )
        assertNotNull(
            AutoCloseOpeningBracketPolicy.shouldAutoClose(
                preferenceEnabled = true,
                text = "(",
                inputType = InputTypeForIME.TextMultiLine,
                customToggleEditInProgress = false,
                hasTail = false,
            ),
        )
    }

    @Test
    fun excludesPasswordNumericPhoneDateTimeAndTypeNullFields() {
        val ineligible = listOf(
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
        for (type in ineligible) {
            assertFalse("Expected $type to be ineligible", AutoCloseOpeningBracketPolicy.isEligibleInputType(type))
            assertNull(
                AutoCloseOpeningBracketPolicy.shouldAutoClose(
                    preferenceEnabled = true,
                    text = "(",
                    inputType = type,
                    customToggleEditInProgress = false,
                    hasTail = false,
                ),
            )
        }
        for (type in listOf(
            InputTypeForIME.Text,
            InputTypeForIME.TextMultiLine,
            InputTypeForIME.TextImeMultiLine,
            InputTypeForIME.TextWebEditText,
            InputTypeForIME.TextSearchView,
            InputTypeForIME.TextEmailAddress,
            InputTypeForIME.TextUri,
        )) {
            assertTrue("Expected $type to be eligible", AutoCloseOpeningBracketPolicy.isEligibleInputType(type))
        }
    }
}

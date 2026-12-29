package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QwertyEnglishWordDeletePolicyTest {

    @Test
    fun deletesEnglishWordAndAtMostOneTrailingHalfWidthSpace() {
        assertEquals(6, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("hello "))
        assertEquals(5, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("I have "))
        assertEquals(2, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("I "))
        assertEquals(4, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("have"))
        assertEquals(6, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("don't "))
        assertEquals(5, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("don't"))
        assertEquals(6, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("don\u2019t "))
        assertEquals(6, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("hello-world "))
        assertEquals(8, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("test123 "))
        assertEquals(5, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("café "))
    }

    @Test
    fun fallsBackToSingleDeleteForNonWordBoundariesDoubleSpacesAndJapanese() {
        assertEquals(0, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength(""))
        assertEquals(0, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("   "))
        assertEquals(0, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength(" "))
        assertEquals(0, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("hello  "))
        assertEquals(0, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("hello\n"))
        assertEquals(0, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("hello. "))
        assertEquals(0, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("hello."))
        assertEquals(0, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("hello\u3000"))
        assertEquals(0, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("日本語 "))
        assertEquals(0, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("こんにちは"))
        assertEquals(0, QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength("'hello'"))
    }

    @Test
    fun composingDeleteLengthMatchesTrailingWordRule() {
        assertEquals(5, QwertyEnglishWordDeletePolicy.computeComposingDeleteLength("hello"))
        assertEquals(5, QwertyEnglishWordDeletePolicy.computeComposingDeleteLength("hello world"))
        assertEquals(6, QwertyEnglishWordDeletePolicy.computeComposingDeleteLength("hello "))
        assertEquals(0, QwertyEnglishWordDeletePolicy.computeComposingDeleteLength("hello."))
    }

    @Test
    fun eligibilityMatrixCoversDirectInputRomajiSymbolAndSpecialInputTypes() {
        assertTrue(
            QwertyEnglishWordDeletePolicy.isEligibleContext(
                preferenceEnabled = true,
                fromQwertyDeleteKey = true,
                qwertyMode = TenKeyQWERTYMode.TenKeyQWERTY,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = false,
                inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
                isQwertyEnglishDirectInputForced = false,
                inputType = InputTypeForIME.Text,
                isSymbolKeyboardShown = false,
            ),
        )
        assertTrue(
            QwertyEnglishWordDeletePolicy.isEligibleContext(
                preferenceEnabled = true,
                fromQwertyDeleteKey = true,
                qwertyMode = TenKeyQWERTYMode.AdaptiveQwerty,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = false,
                inputBehavior = ResolvedInputBehavior.DIRECT_COMMIT,
                isQwertyEnglishDirectInputForced = true,
                inputType = InputTypeForIME.Text,
                isSymbolKeyboardShown = false,
            ),
        )
        assertFalse(
            QwertyEnglishWordDeletePolicy.isEligibleContext(
                preferenceEnabled = false,
                fromQwertyDeleteKey = true,
                qwertyMode = TenKeyQWERTYMode.TenKeyQWERTY,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = false,
                inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
                isQwertyEnglishDirectInputForced = false,
                inputType = InputTypeForIME.Text,
                isSymbolKeyboardShown = false,
            ),
        )
        assertFalse(
            QwertyEnglishWordDeletePolicy.isEligibleContext(
                preferenceEnabled = true,
                fromQwertyDeleteKey = false,
                qwertyMode = TenKeyQWERTYMode.TenKeyQWERTY,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = false,
                inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
                isQwertyEnglishDirectInputForced = false,
                inputType = InputTypeForIME.Text,
                isSymbolKeyboardShown = false,
            ),
        )
        assertFalse(
            QwertyEnglishWordDeletePolicy.isEligibleContext(
                preferenceEnabled = true,
                fromQwertyDeleteKey = true,
                qwertyMode = TenKeyQWERTYMode.TenKeyQWERTYRomaji,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = true,
                inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
                isQwertyEnglishDirectInputForced = false,
                inputType = InputTypeForIME.Text,
                isSymbolKeyboardShown = false,
            ),
        )
        assertFalse(
            QwertyEnglishWordDeletePolicy.isEligibleContext(
                preferenceEnabled = true,
                fromQwertyDeleteKey = true,
                qwertyMode = TenKeyQWERTYMode.TenKeyQWERTY,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = false,
                inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
                isQwertyEnglishDirectInputForced = false,
                inputType = InputTypeForIME.Text,
                isSymbolKeyboardShown = true,
            ),
        )
        assertFalse(
            QwertyEnglishWordDeletePolicy.isEligibleContext(
                preferenceEnabled = true,
                fromQwertyDeleteKey = true,
                qwertyMode = TenKeyQWERTYMode.Default,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = false,
                inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
                isQwertyEnglishDirectInputForced = false,
                inputType = InputTypeForIME.Text,
                isSymbolKeyboardShown = false,
            ),
        )
        assertFalse(
            QwertyEnglishWordDeletePolicy.isEligibleContext(
                preferenceEnabled = true,
                fromQwertyDeleteKey = true,
                qwertyMode = TenKeyQWERTYMode.TenKeyQWERTY,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = false,
                inputBehavior = ResolvedInputBehavior.DIRECT_COMMIT,
                isQwertyEnglishDirectInputForced = false,
                inputType = InputTypeForIME.Text,
                isSymbolKeyboardShown = false,
            ),
        )
        for (inputType in listOf(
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
        )) {
            assertFalse(
                "Expected $inputType to be ineligible",
                QwertyEnglishWordDeletePolicy.isEligibleContext(
                    preferenceEnabled = true,
                    fromQwertyDeleteKey = true,
                    qwertyMode = TenKeyQWERTYMode.TenKeyQWERTY,
                    inputMode = InputMode.ModeEnglish,
                    currentQwertyRomajiModeForSession = false,
                    inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
                    isQwertyEnglishDirectInputForced = false,
                    inputType = inputType,
                    isSymbolKeyboardShown = false,
                ),
            )
        }
    }
}

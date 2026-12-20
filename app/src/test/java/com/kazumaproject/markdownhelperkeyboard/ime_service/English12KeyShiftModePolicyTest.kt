package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class English12KeyShiftModePolicyTest {

    @Test
    fun shouldUseShiftMode_coversPreferencePasswordAndDirectCommitMatrix() {
        // Normal composing text field: strictly follows user preference
        assertFalse(
            English12KeyShiftModePolicy.shouldUseShiftMode(
                preferenceEnabled = false,
                inputType = InputTypeForIME.Text,
                hideCandidatesInPassword = true,
                inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
            )
        )
        assertTrue(
            English12KeyShiftModePolicy.shouldUseShiftMode(
                preferenceEnabled = true,
                inputType = InputTypeForIME.Text,
                hideCandidatesInPassword = true,
                inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
            )
        )

        // Password field with hide_candidate_password_preference = true -> auto-enables Shift mode even when pref is OFF
        listOf(
            InputTypeForIME.TextPassword,
            InputTypeForIME.TextVisiblePassword,
            InputTypeForIME.TextWebPassword,
        ).forEach { passwordType ->
            assertTrue(
                "Expected Shift mode auto-enabled for $passwordType",
                English12KeyShiftModePolicy.shouldUseShiftMode(
                    preferenceEnabled = false,
                    inputType = passwordType,
                    hideCandidatesInPassword = true,
                    inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
                )
            )
            // When hideCandidatesInPassword = false, composing text is active so pref OFF keeps classic a/A
            assertFalse(
                "Expected classic mode when candidates are shown in $passwordType",
                English12KeyShiftModePolicy.shouldUseShiftMode(
                    preferenceEnabled = false,
                    inputType = passwordType,
                    hideCandidatesInPassword = false,
                    inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
                )
            )
        }

        // Direct commit (e.g. TYPE_NULL or shortcut direct input) -> auto-enables Shift mode
        assertTrue(
            English12KeyShiftModePolicy.shouldUseShiftMode(
                preferenceEnabled = false,
                inputType = InputTypeForIME.TypeNull,
                hideCandidatesInPassword = true,
                inputBehavior = ResolvedInputBehavior.DIRECT_COMMIT,
            )
        )
        assertTrue(
            English12KeyShiftModePolicy.shouldUseShiftMode(
                preferenceEnabled = false,
                inputType = InputTypeForIME.Text,
                hideCandidatesInPassword = true,
                inputBehavior = ResolvedInputBehavior.DIRECT_COMMIT,
            )
        )
    }

    @Test
    fun doubleTapPromoter_promotesFastSecondTapToCapsLock_andTurnsOffSlowSecondTap() {
        val promoter = EnglishShiftDoubleTapPromoter(timeoutMillis = 300L, minimumIntervalMillis = 40L)

        // First tap: OFF -> ONE_SHOT
        val s1 = promoter.onShiftTap(CustomKeyboardShiftState.OFF, nowMillis = 1_000L)
        assertEquals(CustomKeyboardShiftState.ONE_SHOT, s1)

        // Second tap within [40ms, 300ms]: ONE_SHOT -> LOCKED
        val s2 = promoter.onShiftTap(s1, nowMillis = 1_180L)
        assertEquals(CustomKeyboardShiftState.LOCKED, s2)

        // Third tap from LOCKED: LOCKED -> OFF
        val s3 = promoter.onShiftTap(s2, nowMillis = 1_300L)
        assertEquals(CustomKeyboardShiftState.OFF, s3)

        // Slow second tap (> 300ms): ONE_SHOT -> OFF
        val s4 = promoter.onShiftTap(CustomKeyboardShiftState.OFF, nowMillis = 2_000L)
        assertEquals(CustomKeyboardShiftState.ONE_SHOT, s4)
        val s5 = promoter.onShiftTap(s4, nowMillis = 2_400L)
        assertEquals(CustomKeyboardShiftState.OFF, s5)
    }

    @Test
    fun doubleTapPromoter_ignoresBounceUnderMinimumInterval_andRespectsReset() {
        val promoter = EnglishShiftDoubleTapPromoter(timeoutMillis = 300L, minimumIntervalMillis = 40L)

        val s1 = promoter.onShiftTap(CustomKeyboardShiftState.OFF, nowMillis = 1_000L)
        assertEquals(CustomKeyboardShiftState.ONE_SHOT, s1)

        // Chattering under 40ms must NOT promote to LOCKED or turn OFF
        val bounce = promoter.onShiftTap(s1, nowMillis = 1_020L)
        assertEquals(CustomKeyboardShiftState.ONE_SHOT, bounce)

        // Valid second tap after 40ms still promotes to LOCKED
        val locked = promoter.onShiftTap(bounce, nowMillis = 1_150L)
        assertEquals(CustomKeyboardShiftState.LOCKED, locked)

        // Intervening reset (e.g. Delete or Space pressed) prevents double-tap promotion
        val afterTap = promoter.onShiftTap(CustomKeyboardShiftState.OFF, nowMillis = 3_000L)
        assertEquals(CustomKeyboardShiftState.ONE_SHOT, afterTap)
        promoter.reset()
        val afterResetTap = promoter.onShiftTap(afterTap, nowMillis = 3_120L)
        assertEquals(CustomKeyboardShiftState.OFF, afterResetTap)
    }
}

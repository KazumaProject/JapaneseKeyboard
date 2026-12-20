package com.kazumaproject.markdownhelperkeyboard.ime_service

import org.junit.Assert.assertEquals
import org.junit.Test

class CustomKeyboardShiftStateTest {
    @Test
    fun doubleTapSequence_promotesOneShotToLocked_thenNextShiftTurnsOff() {
        val afterFirstTap = CustomKeyboardShiftState.OFF.onShiftTap()
        val afterDoubleTapAction = afterFirstTap.onCapsLockTap()
        val afterNextShiftTap = afterDoubleTapAction.onShiftTap()

        assertEquals(CustomKeyboardShiftState.ONE_SHOT, afterFirstTap)
        assertEquals(CustomKeyboardShiftState.LOCKED, afterDoubleTapAction)
        assertEquals(CustomKeyboardShiftState.OFF, afterNextShiftTap)
    }

    @Test
    fun oneShot_isConsumed_butLockedIsRetained() {
        assertEquals(
            CustomKeyboardShiftState.OFF,
            CustomKeyboardShiftState.ONE_SHOT.consumeOneShot()
        )
        assertEquals(
            CustomKeyboardShiftState.LOCKED,
            CustomKeyboardShiftState.LOCKED.consumeOneShot()
        )
    }

    @Test
    fun uppercaseTransformation_onlyChangesAsciiLetters() {
        assertEquals(
            "ABC-あ1",
            CustomKeyboardShiftState.LOCKED.transformAsciiLetters("aBc-あ1")
        )
        assertEquals(
            "aBc-あ1",
            CustomKeyboardShiftState.OFF.transformAsciiLetters("aBc-あ1")
        )
    }

    @Test
    fun english12KeyCharacterCase_andShiftIconResId_matchShiftStates() {
        assertEquals(
            com.kazumaproject.custom_keyboard.data.KeyCharacterCase.AS_DEFINED,
            CustomKeyboardShiftState.OFF.english12KeyCharacterCase(shiftModeEnabled = false)
        )
        assertEquals(
            com.kazumaproject.custom_keyboard.data.KeyCharacterCase.LOWERCASE,
            CustomKeyboardShiftState.OFF.english12KeyCharacterCase(shiftModeEnabled = true)
        )
        assertEquals(
            com.kazumaproject.custom_keyboard.data.KeyCharacterCase.UPPERCASE,
            CustomKeyboardShiftState.ONE_SHOT.english12KeyCharacterCase(shiftModeEnabled = true)
        )
        assertEquals(
            com.kazumaproject.custom_keyboard.data.KeyCharacterCase.UPPERCASE,
            CustomKeyboardShiftState.LOCKED.english12KeyCharacterCase(shiftModeEnabled = true)
        )

        assertEquals(com.kazumaproject.core.R.drawable.shift_24px, CustomKeyboardShiftState.OFF.shiftIconResId)
        assertEquals(com.kazumaproject.core.R.drawable.shift_fill_24px, CustomKeyboardShiftState.ONE_SHOT.shiftIconResId)
        assertEquals(com.kazumaproject.core.R.drawable.caps_lock, CustomKeyboardShiftState.LOCKED.shiftIconResId)
    }
}

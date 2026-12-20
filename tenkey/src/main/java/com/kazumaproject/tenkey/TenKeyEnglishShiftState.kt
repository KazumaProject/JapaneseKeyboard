package com.kazumaproject.tenkey

/**
 * Shift / CapsLock state for TenKey English mode.
 *
 * - [DISABLED]: Classic behavior (`ABC` key labels and post-input `a/A` case toggle / globe key).
 * - [OFF]: Shift mode active with lowercase output (`abc` key labels, outline Shift icon).
 * - [ONE_SHOT]: Shift mode active for the next character (`ABC` key labels, filled Shift icon).
 * - [LOCKED]: Shift mode active with CapsLock (`ABC` key labels, CapsLock icon).
 */
enum class TenKeyEnglishShiftState {
    DISABLED,
    OFF,
    ONE_SHOT,
    LOCKED;

    val isShiftModeEnabled: Boolean
        get() = this != DISABLED

    val isUppercase: Boolean
        get() = this == ONE_SHOT || this == LOCKED

    val isLowercaseLabels: Boolean
        get() = this == OFF

    fun transformAsciiLetter(char: Char): Char {
        return if (isUppercase && char in 'a'..'z') {
            char.uppercaseChar()
        } else {
            char
        }
    }
}

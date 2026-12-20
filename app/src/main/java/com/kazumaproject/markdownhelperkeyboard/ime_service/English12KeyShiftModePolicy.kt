package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isPassword
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME

/**
 * Resolves whether 12-key English input (TenKey / Sumire) should use pre-input Shift / CapsLock
 * mode instead of post-input `a/A` toggling.
 *
 * When the user enables the preference, Shift mode is always active in English 12-key input.
 * Even when the preference is off (the default), direct-commit contexts such as password fields
 * with hidden candidates or `TYPE_NULL` fields automatically fall back to Shift mode so uppercase
 * ASCII letters remain enterable without modifying committed text.
 */
internal object English12KeyShiftModePolicy {
    fun shouldUseShiftMode(
        preferenceEnabled: Boolean,
        inputType: InputTypeForIME,
        hideCandidatesInPassword: Boolean,
        inputBehavior: ResolvedInputBehavior,
    ): Boolean {
        if (preferenceEnabled) return true
        if (inputBehavior == ResolvedInputBehavior.DIRECT_COMMIT) return true
        if (inputType.isPassword() && hideCandidatesInPassword) return true
        return false
    }
}

/**
 * Timer-free PROMOTE double-tap state machine for Shift -> CapsLock promotion on TenKey.
 *
 * First tap immediately enters [CustomKeyboardShiftState.ONE_SHOT] with zero latency.
 * A second tap within [timeoutMillis] (and at least [minimumIntervalMillis] after the first tap,
 * without any intervening key) promotes the state to [CustomKeyboardShiftState.LOCKED].
 */
internal class EnglishShiftDoubleTapPromoter(
    private val timeoutMillis: Long,
    private val minimumIntervalMillis: Long = DEFAULT_MIN_INTERVAL_MILLIS,
) {
    private var lastPromotableTapMillis: Long? = null

    fun onShiftTap(
        currentState: CustomKeyboardShiftState,
        nowMillis: Long,
    ): CustomKeyboardShiftState {
        val previous = lastPromotableTapMillis
        val interval = previous?.let { nowMillis - it }
        if (interval != null && interval in 0 until minimumIntervalMillis) {
            return currentState
        }
        if (
            previous != null &&
            interval != null &&
            interval in minimumIntervalMillis..timeoutMillis &&
            currentState != CustomKeyboardShiftState.LOCKED
        ) {
            lastPromotableTapMillis = null
            return CustomKeyboardShiftState.LOCKED
        }
        val next = currentState.onShiftTap()
        lastPromotableTapMillis = if (next == CustomKeyboardShiftState.ONE_SHOT) nowMillis else null
        return next
    }

    fun reset() {
        lastPromotableTapMillis = null
    }

    companion object {
        const val DEFAULT_MIN_INTERVAL_MILLIS = 40L
    }
}

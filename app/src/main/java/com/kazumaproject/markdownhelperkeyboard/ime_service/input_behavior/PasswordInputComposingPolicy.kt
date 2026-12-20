package com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior

import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isPassword
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME

internal enum class PasswordCharInputMode {
    DIRECT_COMMIT,
    COMPOSING_EDITABLE,
}

/**
 * Decides whether 12-key / flick character input inside password fields should commit directly
 * or enter composing text so case toggling (`a/A`), dakuten, and multi-tap toggling remain usable
 * even while conversion candidates are suppressed.
 */
internal object PasswordInputComposingPolicy {
    fun resolveCharInputMode(
        inputType: InputTypeForIME,
        hideCandidatesInPassword: Boolean,
        allowComposingWhenCandidatesHidden: Boolean,
    ): PasswordCharInputMode {
        if (!inputType.isPassword()) return PasswordCharInputMode.COMPOSING_EDITABLE
        if (!hideCandidatesInPassword) return PasswordCharInputMode.COMPOSING_EDITABLE
        // Numeric PIN / passcode fields do not need case toggle or multi-tap, and often rely on
        // direct digit delivery for per-digit auto-advance or auto-submit flows.
        if (inputType == InputTypeForIME.NumberPassword) return PasswordCharInputMode.DIRECT_COMMIT
        return if (allowComposingWhenCandidatesHidden) {
            PasswordCharInputMode.COMPOSING_EDITABLE
        } else {
            PasswordCharInputMode.DIRECT_COMMIT
        }
    }
}

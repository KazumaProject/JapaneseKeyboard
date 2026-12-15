package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.text.InputType

/**
 * Represents whether the dedicated Voice Keyboard can immediately accept voice input,
 * or needs an inline recovery prompt (microphone permission, speech service, or AI model).
 */
sealed class VoiceKeyboardReadiness {
    data object Ready : VoiceKeyboardReadiness()

    data class PermissionRequired(val permanentlyDenied: Boolean) : VoiceKeyboardReadiness()

    data object SystemRecognizerUnavailable : VoiceKeyboardReadiness()

    data object AiModelNotConfigured : VoiceKeyboardReadiness()
}

/**
 * Pure policy resolver for [VoiceKeyboardReadiness], auto-start gating, and field-type fallbacks.
 */
object VoiceKeyboardReadinessResolver {
    fun resolve(
        hasAudioPermission: Boolean,
        permissionPermanentlyDenied: Boolean,
        engine: String,
        hasGemma: Boolean,
        hasAiModelConfigured: Boolean,
        isSystemRecognitionAvailable: Boolean,
    ): VoiceKeyboardReadiness {
        if (!hasAudioPermission) {
            return VoiceKeyboardReadiness.PermissionRequired(
                permanentlyDenied = permissionPermanentlyDenied,
            )
        }
        val usesLocalAi = engine == "ai" && hasGemma
        if (usesLocalAi && !hasAiModelConfigured) {
            return VoiceKeyboardReadiness.AiModelNotConfigured
        }
        if (!usesLocalAi && !isSystemRecognitionAvailable) {
            return VoiceKeyboardReadiness.SystemRecognizerUnavailable
        }
        return VoiceKeyboardReadiness.Ready
    }

    /**
     * Pure gate deciding whether the dedicated Voice Keyboard may auto-start microphone listening.
     *
     * Enforces user auto-start preference, active input view visibility, matching input session
     * (when invoked asynchronously such as after a permission bridge returns), Voice Keyboard mode,
     * non-trial state, idle recorder state, and [VoiceKeyboardReadiness.Ready].
     */
    fun shouldAutoStartVoiceKeyboard(
        isVoiceKeyboardMode: Boolean,
        isInputViewActive: Boolean,
        isTrialMode: Boolean,
        autoStartPreferenceEnabled: Boolean,
        isAlreadyListening: Boolean,
        readiness: VoiceKeyboardReadiness,
        requestInputSessionId: Long? = null,
        currentInputSessionId: Long = 0L,
    ): Boolean {
        if (!isVoiceKeyboardMode) return false
        if (!isInputViewActive) return false
        if (isTrialMode) return false
        if (!autoStartPreferenceEnabled) return false
        if (isAlreadyListening) return false
        if (readiness != VoiceKeyboardReadiness.Ready) return false
        if (requestInputSessionId != null && requestInputSessionId != currentInputSessionId) {
            return false
        }
        return true
    }

    /**
     * Returns true when the current editor input type should NOT show the dedicated Voice Keyboard
     * (password fields, PIN / numeric / phone / datetime fields).
     */
    fun shouldFallbackFromVoiceKeyboard(inputType: Int): Boolean {
        val typeClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (typeClass) {
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_PHONE,
            InputType.TYPE_CLASS_DATETIME,
            -> true

            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD

            else -> false
        }
    }
}

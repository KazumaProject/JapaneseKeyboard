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
 * Pure policy resolver for [VoiceKeyboardReadiness] and field-type safety fallbacks.
 */
object VoiceKeyboardReadinessResolver {
    fun resolve(
        hasAudioPermission: Boolean,
        permissionRequestedOnce: Boolean,
        engine: String,
        hasGemma: Boolean,
        hasAiModelConfigured: Boolean,
        isSystemRecognitionAvailable: Boolean,
    ): VoiceKeyboardReadiness {
        if (!hasAudioPermission) {
            return VoiceKeyboardReadiness.PermissionRequired(
                permanentlyDenied = permissionRequestedOnce,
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

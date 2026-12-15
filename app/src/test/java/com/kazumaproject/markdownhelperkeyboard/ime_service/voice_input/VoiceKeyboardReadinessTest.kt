package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceKeyboardReadinessTest {

    @Test
    fun resolve_returnsPermissionRequired_beforeFirstRequest() {
        val result = VoiceKeyboardReadinessResolver.resolve(
            hasAudioPermission = false,
            permissionRequestedOnce = false,
            engine = "system",
            hasGemma = true,
            hasAiModelConfigured = false,
            isSystemRecognitionAvailable = true,
        )
        assertEquals(VoiceKeyboardReadiness.PermissionRequired(permanentlyDenied = false), result)
    }

    @Test
    fun resolve_returnsPermissionRequiredPermanentlyDenied_afterPreviousRequest() {
        val result = VoiceKeyboardReadinessResolver.resolve(
            hasAudioPermission = false,
            permissionRequestedOnce = true,
            engine = "system",
            hasGemma = true,
            hasAiModelConfigured = false,
            isSystemRecognitionAvailable = true,
        )
        assertEquals(VoiceKeyboardReadiness.PermissionRequired(permanentlyDenied = true), result)
    }

    @Test
    fun resolve_returnsReady_forAvailableSystemRecognizer() {
        val result = VoiceKeyboardReadinessResolver.resolve(
            hasAudioPermission = true,
            permissionRequestedOnce = true,
            engine = "system",
            hasGemma = false,
            hasAiModelConfigured = false,
            isSystemRecognitionAvailable = true,
        )
        assertEquals(VoiceKeyboardReadiness.Ready, result)
    }

    @Test
    fun resolve_returnsSystemRecognizerUnavailable_whenMissingOnDevice() {
        val result = VoiceKeyboardReadinessResolver.resolve(
            hasAudioPermission = true,
            permissionRequestedOnce = true,
            engine = "system",
            hasGemma = true,
            hasAiModelConfigured = true,
            isSystemRecognitionAvailable = false,
        )
        assertEquals(VoiceKeyboardReadiness.SystemRecognizerUnavailable, result)
    }

    @Test
    fun resolve_returnsAiModelNotConfigured_onFullFlavorWhenAiModelMissing() {
        val result = VoiceKeyboardReadinessResolver.resolve(
            hasAudioPermission = true,
            permissionRequestedOnce = true,
            engine = "ai",
            hasGemma = true,
            hasAiModelConfigured = false,
            isSystemRecognitionAvailable = true,
        )
        assertEquals(VoiceKeyboardReadiness.AiModelNotConfigured, result)
    }

    @Test
    fun resolve_returnsReady_onFullFlavorWhenAiModelConfiguredEvenWithoutSystemRecognizer() {
        val result = VoiceKeyboardReadinessResolver.resolve(
            hasAudioPermission = true,
            permissionRequestedOnce = true,
            engine = "ai",
            hasGemma = true,
            hasAiModelConfigured = true,
            isSystemRecognitionAvailable = false,
        )
        assertEquals(VoiceKeyboardReadiness.Ready, result)
    }

    @Test
    fun resolve_fallsBackToSystemCheck_onLiteFlavorEvenIfEnginePrefIsAi() {
        val available = VoiceKeyboardReadinessResolver.resolve(
            hasAudioPermission = true,
            permissionRequestedOnce = true,
            engine = "ai",
            hasGemma = false,
            hasAiModelConfigured = false,
            isSystemRecognitionAvailable = true,
        )
        assertEquals(VoiceKeyboardReadiness.Ready, available)

        val unavailable = VoiceKeyboardReadinessResolver.resolve(
            hasAudioPermission = true,
            permissionRequestedOnce = true,
            engine = "ai",
            hasGemma = false,
            hasAiModelConfigured = false,
            isSystemRecognitionAvailable = false,
        )
        assertEquals(VoiceKeyboardReadiness.SystemRecognizerUnavailable, unavailable)
    }

    @Test
    fun shouldFallbackFromVoiceKeyboard_guardsPasswordAndNumericFields() {
        assertTrue(
            VoiceKeyboardReadinessResolver.shouldFallbackFromVoiceKeyboard(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            ),
        )
        assertTrue(
            VoiceKeyboardReadinessResolver.shouldFallbackFromVoiceKeyboard(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            ),
        )
        assertTrue(
            VoiceKeyboardReadinessResolver.shouldFallbackFromVoiceKeyboard(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            ),
        )
        assertTrue(
            VoiceKeyboardReadinessResolver.shouldFallbackFromVoiceKeyboard(
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            ),
        )
        assertTrue(
            VoiceKeyboardReadinessResolver.shouldFallbackFromVoiceKeyboard(InputType.TYPE_CLASS_NUMBER),
        )
        assertTrue(
            VoiceKeyboardReadinessResolver.shouldFallbackFromVoiceKeyboard(InputType.TYPE_CLASS_PHONE),
        )
        assertTrue(
            VoiceKeyboardReadinessResolver.shouldFallbackFromVoiceKeyboard(InputType.TYPE_CLASS_DATETIME),
        )
    }

    @Test
    fun shouldFallbackFromVoiceKeyboard_allowsStandardTextFields() {
        assertFalse(
            VoiceKeyboardReadinessResolver.shouldFallbackFromVoiceKeyboard(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
            ),
        )
        assertFalse(
            VoiceKeyboardReadinessResolver.shouldFallbackFromVoiceKeyboard(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL,
            ),
        )
        assertFalse(
            VoiceKeyboardReadinessResolver.shouldFallbackFromVoiceKeyboard(InputType.TYPE_NULL),
        )
    }
}

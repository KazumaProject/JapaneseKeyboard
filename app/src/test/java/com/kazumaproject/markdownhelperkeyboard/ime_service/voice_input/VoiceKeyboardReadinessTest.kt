package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.text.InputType
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceKeyboardReadinessTest {

    @Test
    fun resolve_returnsNotPermanentlyDenied_beforeAndAfterSingleDenial() {
        val result = VoiceKeyboardReadinessResolver.resolve(
            hasAudioPermission = false,
            permissionPermanentlyDenied = false,
            engine = "system",
            hasGemma = true,
            hasAiModelConfigured = false,
            isSystemRecognitionAvailable = true,
        )
        assertEquals(VoiceKeyboardReadiness.PermissionRequired(permanentlyDenied = false), result)
    }

    @Test
    fun resolve_returnsPermanentlyDenied_onlyWhenMarkedPermanentlyDenied() {
        val result = VoiceKeyboardReadinessResolver.resolve(
            hasAudioPermission = false,
            permissionPermanentlyDenied = true,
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
            permissionPermanentlyDenied = false,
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
            permissionPermanentlyDenied = false,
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
            permissionPermanentlyDenied = false,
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
            permissionPermanentlyDenied = false,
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
            permissionPermanentlyDenied = false,
            engine = "ai",
            hasGemma = false,
            hasAiModelConfigured = false,
            isSystemRecognitionAvailable = true,
        )
        assertEquals(VoiceKeyboardReadiness.Ready, available)

        val unavailable = VoiceKeyboardReadinessResolver.resolve(
            hasAudioPermission = true,
            permissionPermanentlyDenied = false,
            engine = "ai",
            hasGemma = false,
            hasAiModelConfigured = false,
            isSystemRecognitionAvailable = false,
        )
        assertEquals(VoiceKeyboardReadiness.SystemRecognizerUnavailable, unavailable)
    }

    @Test
    fun shouldAutoStartVoiceKeyboard_enforcesPreferenceVisibilityAndSessionGuards() {
        // Happy path: all conditions met and session matches
        assertTrue(
            VoiceKeyboardReadinessResolver.shouldAutoStartVoiceKeyboard(
                isVoiceKeyboardMode = true,
                isInputViewActive = true,
                isTrialMode = false,
                autoStartPreferenceEnabled = true,
                isAlreadyListening = false,
                readiness = VoiceKeyboardReadiness.Ready,
                requestInputSessionId = 42L,
                currentInputSessionId = 42L,
            ),
        )

        // Auto-start preference OFF -> must NEVER start even after permission grant
        assertFalse(
            VoiceKeyboardReadinessResolver.shouldAutoStartVoiceKeyboard(
                isVoiceKeyboardMode = true,
                isInputViewActive = true,
                isTrialMode = false,
                autoStartPreferenceEnabled = false,
                isAlreadyListening = false,
                readiness = VoiceKeyboardReadiness.Ready,
                requestInputSessionId = 42L,
                currentInputSessionId = 42L,
            ),
        )

        // Input view not active (hidden / backgrounded) -> must NOT start
        assertFalse(
            VoiceKeyboardReadinessResolver.shouldAutoStartVoiceKeyboard(
                isVoiceKeyboardMode = true,
                isInputViewActive = false,
                isTrialMode = false,
                autoStartPreferenceEnabled = true,
                isAlreadyListening = false,
                readiness = VoiceKeyboardReadiness.Ready,
                requestInputSessionId = 42L,
                currentInputSessionId = 42L,
            ),
        )

        // Stale input session (user switched field/app while dialog was open) -> must NOT start
        assertFalse(
            VoiceKeyboardReadinessResolver.shouldAutoStartVoiceKeyboard(
                isVoiceKeyboardMode = true,
                isInputViewActive = true,
                isTrialMode = false,
                autoStartPreferenceEnabled = true,
                isAlreadyListening = false,
                readiness = VoiceKeyboardReadiness.Ready,
                requestInputSessionId = 42L,
                currentInputSessionId = 43L,
            ),
        )

        // Non-Voice mode or trial mode or already listening or not Ready -> must NOT start
        assertFalse(
            VoiceKeyboardReadinessResolver.shouldAutoStartVoiceKeyboard(
                isVoiceKeyboardMode = false,
                isInputViewActive = true,
                isTrialMode = false,
                autoStartPreferenceEnabled = true,
                isAlreadyListening = false,
                readiness = VoiceKeyboardReadiness.Ready,
            ),
        )
        assertFalse(
            VoiceKeyboardReadinessResolver.shouldAutoStartVoiceKeyboard(
                isVoiceKeyboardMode = true,
                isInputViewActive = true,
                isTrialMode = true,
                autoStartPreferenceEnabled = true,
                isAlreadyListening = false,
                readiness = VoiceKeyboardReadiness.Ready,
            ),
        )
        assertFalse(
            VoiceKeyboardReadinessResolver.shouldAutoStartVoiceKeyboard(
                isVoiceKeyboardMode = true,
                isInputViewActive = true,
                isTrialMode = false,
                autoStartPreferenceEnabled = true,
                isAlreadyListening = true,
                readiness = VoiceKeyboardReadiness.Ready,
            ),
        )
        assertFalse(
            VoiceKeyboardReadinessResolver.shouldAutoStartVoiceKeyboard(
                isVoiceKeyboardMode = true,
                isInputViewActive = true,
                isTrialMode = false,
                autoStartPreferenceEnabled = true,
                isAlreadyListening = false,
                readiness = VoiceKeyboardReadiness.PermissionRequired(permanentlyDenied = false),
            ),
        )
    }

    @Test
    fun imeServicePermissionBridgeResult_tracksPermanentDenialAndRespectsAutoStartOff() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear().commit()
        AppPreference.init(ctx)
        AppPreference.voice_input_keyboard_auto_start = false

        val service = IMEService()
        android.content.ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
            .apply { isAccessible = true }
            .invoke(service, ctx)
        IMEService::class.java.getDeclaredField("appPreference")
            .apply { isAccessible = true }
            .set(service, AppPreference)
        @Suppress("UNCHECKED_CAST")
        val modeFlow = IMEService::class.java.getDeclaredField("_tenKeyQWERTYMode")
            .apply { isAccessible = true }
            .get(service) as MutableStateFlow<TenKeyQWERTYMode>
        modeFlow.value = TenKeyQWERTYMode.Voice
        IMEService::class.java.getDeclaredField("isInputViewActive")
            .apply { isAccessible = true }
            .setBoolean(service, true)
        IMEService::class.java.getDeclaredField("gemmaInputSessionId")
            .apply { isAccessible = true }
            .setLong(service, 7L)

        val handleResult = IMEService::class.java.getDeclaredMethod(
            "handleVoicePermissionBridgeResult",
            Int::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
        ).apply { isAccessible = true }

        // Single denial keeps permanently_denied = false
        handleResult.invoke(service, VoicePermissionBridgeActivity.RESULT_DENIED, 7L)
        assertFalse(AppPreference.voice_audio_permission_permanently_denied)

        // Permanent denial sets permanently_denied = true
        handleResult.invoke(service, VoicePermissionBridgeActivity.RESULT_DENIED_PERMANENTLY, 7L)
        assertTrue(AppPreference.voice_audio_permission_permanently_denied)

        // Grant resets permanently_denied = false and does NOT start listening when auto_start is OFF
        handleResult.invoke(service, VoicePermissionBridgeActivity.RESULT_GRANTED, 7L)
        assertFalse(AppPreference.voice_audio_permission_permanently_denied)
        val isListening = IMEService::class.java.getDeclaredField("isListening")
            .apply { isAccessible = true }
            .getBoolean(service)
        assertFalse(isListening)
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

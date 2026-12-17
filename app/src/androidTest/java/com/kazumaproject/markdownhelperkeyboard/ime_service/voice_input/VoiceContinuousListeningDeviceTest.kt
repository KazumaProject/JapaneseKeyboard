package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.app.Service
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.view.inputmethod.InputMethodManager
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.FastInputHostActivity
import com.kazumaproject.markdownhelperkeyboard.FastInputHostSession
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end Android emulator/device verification for PR #1577 continuous voice listening,
 * mode switching (DIRECT_COMMIT <-> COMPOSING_TEXT), empty finalized segments, select-all
 * replacement, voice-bar cancellation, and disconnect retry limits against a live bound
 * [IMEService] and real Android [android.widget.EditText].
 */
@RunWith(AndroidJUnit4::class)
class VoiceContinuousListeningDeviceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command),
        ).bufferedReader().use { it.readText() }

    private fun findLiveImeService(timeoutMs: Long = 15_000L): IMEService {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            var found: IMEService? = null
            instrumentation.runOnMainSync {
                val atClass = Class.forName("android.app.ActivityThread")
                val current = atClass.getDeclaredMethod("currentActivityThread").invoke(null)
                val servicesField = atClass.getDeclaredField("mServices").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                val services = servicesField.get(current) as? Map<*, Service>
                found = services?.values?.filterIsInstance<IMEService>()?.firstOrNull {
                    it.currentInputConnection != null
                }
            }
            if (found != null) return found!!
            SystemClock.sleep(100)
        }
        error("Timed out waiting for live bound IMEService with active InputConnection")
    }

    private fun waitFor(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (predicate()) return
            SystemClock.sleep(50)
        }
    }

    private fun getField(service: IMEService, name: String): Any? =
        IMEService::class.java.getDeclaredField(name).apply { isAccessible = true }.get(service)

    private fun setField(service: IMEService, name: String, value: Any?) {
        IMEService::class.java.getDeclaredField(name).apply { isAccessible = true }.set(service, value)
    }

    private fun results(vararg texts: String): Bundle = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, ArrayList(texts.toList()))
    }

    private fun createListener(service: IMEService): RecognitionListener =
        IMEService::class.java
            .getDeclaredMethod("createVoiceRecognitionListener")
            .apply { isAccessible = true }
            .invoke(service) as RecognitionListener

    private fun refreshBehavior(service: IMEService, reason: String) {
        IMEService::class.java
            .getDeclaredMethod("refreshBaselineInputBehaviorForCurrentKeyboard", String::class.java)
            .apply { isAccessible = true }
            .invoke(service, reason)
    }

    private fun cancelVoice(service: IMEService, discardActiveSegment: Boolean, reason: String) {
        IMEService::class.java
            .getDeclaredMethod("cancelVoiceInput", Boolean::class.javaPrimitiveType, String::class.java)
            .apply { isAccessible = true }
            .invoke(service, discardActiveSegment, reason)
    }

    private fun resetControllerSession(service: IMEService, language: String, settings: VoiceInputSettings) {
        val controller = getField(service, "systemVoiceInputSessionController") as? SystemVoiceInputSessionController
        if (controller != null) {
            controller.cancel("deviceTestReset")
            // Re-clear session state so next listener starts with clean utterance history.
            setField(service, "systemVoiceInputSessionController", null)
        }
        setField(service, "activeVoiceInputLanguage", language)
        setField(service, "activeVoiceInputSettings", settings)
        setField(service, "isListening", true)
        setField(service, "isInputViewActive", true)
        setField(service, "voiceComposingOwnedByActivePartial", false)
        setField(service, "voicePartialLeadingSeparator", null)
    }

    private fun editTextValue(session: FastInputHostSession): String {
        var value = ""
        session.onActivity { value = it.editText.text.toString() }
        return value
    }

    private fun resetEditText(session: FastInputHostSession) {
        session.onActivity {
            it.editText.setText("")
            it.editText.requestFocus()
        }
        SystemClock.sleep(150)
    }

    @Test
    fun continuousVoiceListeningEndToEndOnRealEditTextAndLiveImeService() {
        val context = instrumentation.targetContext
        val targetIme = "${context.packageName}/com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService"
        val previousIme = shell("settings get secure default_input_method").trim()
        val wasEnabled = shell("ime list -s").lineSequence().any { it.trim() == targetIme }
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val prevDirectPref = prefs.getBoolean("qwerty_english_direct_input_preference", false)

        prefs.edit()
            .putBoolean("qwerty_english_direct_input_preference", true)
            .putBoolean("voice_input_continuous_listening_preference", true)
            .commit()

        shell("ime enable $targetIme")
        shell("ime set $targetIme")

        val session = FastInputHostSession.launch(context)
        try {
            session.onActivity { activity ->
                activity.editText.requestFocus()
                val imm = activity.getSystemService(InputMethodManager::class.java)
                imm?.showSoftInput(activity.editText, InputMethodManager.SHOW_FORCED)
            }
            val service = findLiveImeService()
            assertNotNull(service.currentInputConnection)

            val settings = VoiceInputSettings(enabled = false, continuousListening = true)

            fun switchToEnglishDirect() {
                instrumentation.runOnMainSync {
                    setField(service, "qwertyEnglishDirectInputPreference", true)
                    @Suppress("UNCHECKED_CAST")
                    (getField(service, "_tenKeyQWERTYMode") as MutableStateFlow<TenKeyQWERTYMode>).value =
                        TenKeyQWERTYMode.TenKeyQWERTYRomaji
                    setField(service, "currentInputModeForSession", InputMode.ModeEnglish)
                    setField(service, "currentQwertyRomajiModeForSession", false)
                    refreshBehavior(service, "deviceTest english direct")
                    assertEquals(ResolvedInputBehavior.DIRECT_COMMIT, getField(service, "currentInputBehavior"))
                }
            }

            fun switchToJapaneseComposing() {
                instrumentation.runOnMainSync {
                    @Suppress("UNCHECKED_CAST")
                    (getField(service, "_tenKeyQWERTYMode") as MutableStateFlow<TenKeyQWERTYMode>).value =
                        TenKeyQWERTYMode.TenKeyQWERTYRomaji
                    setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
                    setField(service, "currentQwertyRomajiModeForSession", true)
                    refreshBehavior(service, "deviceTest japanese composing")
                    assertEquals(ResolvedInputBehavior.COMPOSING_TEXT, getField(service, "currentInputBehavior"))
                }
            }

            // 1. English direct-commit continuous listening preserves space between utterances.
            resetEditText(session)
            switchToEnglishDirect()
            instrumentation.runOnMainSync {
                resetControllerSession(service, "en-CA", settings)
                val listener = createListener(service)
                listener.onReadyForSpeech(null)
                listener.onSegmentResults(results("hello world"))
                listener.onSegmentResults(results(" next sentence"))
            }
            waitFor { editTextValue(session) == "hello world next sentence" }
            assertEquals("Scenario 1 (English direct spacing)", "hello world next sentence", editTextValue(session))

            // 2. Direct -> Japanese composing with partial + final does NOT duplicate "next".
            resetEditText(session)
            switchToEnglishDirect()
            lateinit var listener2: RecognitionListener
            instrumentation.runOnMainSync {
                resetControllerSession(service, "en-CA", settings)
                listener2 = createListener(service)
                listener2.onReadyForSpeech(null)
                listener2.onSegmentResults(results("hello world"))
            }
            waitFor { editTextValue(session) == "hello world" }
            SystemClock.sleep(150) // allow real EditText onUpdateSelection Binder IPC to settle
            switchToJapaneseComposing()
            instrumentation.runOnMainSync {
                listener2.onPartialResults(results(" next"))
            }
            waitFor { editTextValue(session) == "hello world next" }
            SystemClock.sleep(150)
            instrumentation.runOnMainSync {
                listener2.onSegmentResults(results(" next sentence"))
            }
            waitFor { editTextValue(session) == "hello world next sentence" }
            assertEquals("Scenario 2 (mode switch partial+final)", "hello world next sentence", editTextValue(session))

            // 3. Direct -> Japanese composing with partial + EMPTY final + next utterance preserves space.
            resetEditText(session)
            switchToEnglishDirect()
            lateinit var listener3: RecognitionListener
            instrumentation.runOnMainSync {
                resetControllerSession(service, "en-CA", settings)
                listener3 = createListener(service)
                listener3.onReadyForSpeech(null)
                listener3.onSegmentResults(results("hello world"))
            }
            waitFor { editTextValue(session) == "hello world" }
            SystemClock.sleep(150)
            switchToJapaneseComposing()
            instrumentation.runOnMainSync {
                listener3.onPartialResults(results(" next"))
            }
            waitFor { editTextValue(session) == "hello world next" }
            SystemClock.sleep(150)
            val textBeforeEmpty = editTextValue(session)
            instrumentation.runOnMainSync {
                @Suppress("UNCHECKED_CAST")
                val inputBeforeEmpty = (getField(service, "_inputString") as StateFlow<String>).value
                val ownedBeforeEmpty = getField(service, "voiceComposingOwnedByActivePartial") as Boolean
                assertEquals(
                    "Before empty final: editText=[$textBeforeEmpty] owned=$ownedBeforeEmpty",
                    "next",
                    inputBeforeEmpty,
                )
                listener3.onSegmentResults(results(""))
            }
            SystemClock.sleep(150)
            val textAfterEmpty = editTextValue(session)
            instrumentation.runOnMainSync {
                @Suppress("UNCHECKED_CAST")
                val inputAfterEmpty = (getField(service, "_inputString") as StateFlow<String>).value
                val ownedAfterEmpty = getField(service, "voiceComposingOwnedByActivePartial") as Boolean
                assertEquals(
                    "After empty final: editText=[$textAfterEmpty] owned=$ownedAfterEmpty",
                    "next",
                    inputAfterEmpty,
                )
                assertFalse("ownedAfterEmpty must be false after empty final", ownedAfterEmpty)
                listener3.onSegmentResults(results("third sentence"))
            }
            waitFor { editTextValue(session) == "hello world next third sentence" }
            assertEquals("Scenario 3 (empty final after partial)", "hello world next third sentence", editTextValue(session))

            // 4. Direct -> Japanese composing -> Select All -> partial + final has NO leading space.
            resetEditText(session)
            switchToEnglishDirect()
            lateinit var listener4: RecognitionListener
            instrumentation.runOnMainSync {
                resetControllerSession(service, "en-CA", settings)
                listener4 = createListener(service)
                listener4.onReadyForSpeech(null)
                listener4.onSegmentResults(results("hello world"))
            }
            waitFor { editTextValue(session) == "hello world" }
            SystemClock.sleep(150)
            switchToJapaneseComposing()
            session.onActivity { it.editText.selectAll() }
            SystemClock.sleep(150)
            instrumentation.runOnMainSync {
                listener4.onPartialResults(results("next"))
            }
            waitFor { editTextValue(session) == "next" }
            SystemClock.sleep(150)
            instrumentation.runOnMainSync {
                listener4.onSegmentResults(results("next sentence"))
            }
            waitFor { editTextValue(session) == "next sentence" }
            assertEquals("Scenario 4 (select-all replacement)", "next sentence", editTextValue(session))

            // 5. Direct -> Japanese composing -> partial " next" -> Cancel removes BOTH "next" and leading space.
            resetEditText(session)
            switchToEnglishDirect()
            lateinit var listener5: RecognitionListener
            instrumentation.runOnMainSync {
                resetControllerSession(service, "en-CA", settings)
                listener5 = createListener(service)
                listener5.onReadyForSpeech(null)
                listener5.onSegmentResults(results("hello world"))
            }
            waitFor { editTextValue(session) == "hello world" }
            SystemClock.sleep(150)
            switchToJapaneseComposing()
            instrumentation.runOnMainSync {
                listener5.onPartialResults(results(" next"))
            }
            waitFor { editTextValue(session) == "hello world next" }
            SystemClock.sleep(150)
            instrumentation.runOnMainSync {
                cancelVoice(service, true, "deviceTestVoiceBarCancel")
            }
            waitFor { editTextValue(session) == "hello world" }
            SystemClock.sleep(150)
            assertEquals("Scenario 5 (cancel during partial leaves no trailing space)", "hello world", editTextValue(session))
            @Suppress("UNCHECKED_CAST")
            assertEquals("", (getField(service, "_inputString") as StateFlow<String>).value)

            // 5b. Utterance 3 commits "next ", then cancelling Utterance 3 keeps "hello world next ".
            resetEditText(session)
            switchToEnglishDirect()
            lateinit var listener5b: RecognitionListener
            instrumentation.runOnMainSync {
                resetControllerSession(service, "en-CA", settings)
                listener5b = createListener(service)
                listener5b.onReadyForSpeech(null)
                listener5b.onSegmentResults(results("hello world"))
            }
            waitFor { editTextValue(session) == "hello world" }
            SystemClock.sleep(150)
            switchToJapaneseComposing()
            instrumentation.runOnMainSync {
                listener5b.onPartialResults(results(" next"))
                listener5b.onSegmentResults(results(" next"))
            }
            waitFor { editTextValue(session) == "hello world next" }
            SystemClock.sleep(150)
            instrumentation.runOnMainSync {
                listener5b.onPartialResults(results(" third"))
            }
            waitFor { editTextValue(session) == "hello world next third" }
            SystemClock.sleep(150)
            instrumentation.runOnMainSync {
                cancelVoice(service, true, "deviceTestVoiceBarCancelUtterance3")
            }
            waitFor { editTextValue(session) == "hello world next " }
            SystemClock.sleep(150)
            assertEquals("Scenario 5b (cancel utterance 3 preserves committed 'next ')", "hello world next ", editTextValue(session))

            // 5c. Graceful stop during partial enters STOPPING; waiting for end preserves "hello world next",
            //     and pressing Cancel ("×") 250ms into STOPPING removes BOTH "next" and the leading space.
            run {
                resetEditText(session)
                switchToEnglishDirect()
                lateinit var stopCancelListener: RecognitionListener
                lateinit var activeController: SystemVoiceInputSessionController
                val ensureControllerMethod = IMEService::class.java
                    .getDeclaredMethod("ensureSystemVoiceSessionController")
                    .apply { isAccessible = true }
                val stopGracefullyMethod = IMEService::class.java
                    .getDeclaredMethod("stopSystemVoiceInputGracefully")
                    .apply { isAccessible = true }

                instrumentation.runOnMainSync {
                    resetControllerSession(service, "en-CA", settings)
                    val realController = ensureControllerMethod.invoke(service) as SystemVoiceInputSessionController
                    // Wrap startRecognizerListening so we capture the real session listener without touching mic.
                    val startField = SystemVoiceInputSessionController::class.java
                        .getDeclaredField("startRecognizerListening").apply { isAccessible = true }
                    val stopField = SystemVoiceInputSessionController::class.java
                        .getDeclaredField("stopRecognizerListening").apply { isAccessible = true }
                    val cancelField = SystemVoiceInputSessionController::class.java
                        .getDeclaredField("cancelRecognizer").apply { isAccessible = true }
                    val canRestartField = SystemVoiceInputSessionController::class.java
                        .getDeclaredField("canAutoRestart").apply { isAccessible = true }
                    startField.set(realController, { _: android.content.Intent, l: RecognitionListener ->
                        stopCancelListener = l
                    })
                    stopField.set(realController, {})
                    cancelField.set(realController, {})
                    canRestartField.set(realController, { true })
                    activeController = realController
                    assertTrue(realController.start("en-CA", settings))
                    setField(service, "voiceRecognitionSessionId", realController.sessionId)
                    stopCancelListener.onReadyForSpeech(null)
                    stopCancelListener.onSegmentResults(results("hello world"))
                }
                waitFor { editTextValue(session) == "hello world" }
                SystemClock.sleep(150)
                switchToJapaneseComposing()
                instrumentation.runOnMainSync {
                    stopCancelListener.onPartialResults(results(" next"))
                    assertEquals(SystemVoiceInputPhase.LISTENING, activeController.uiState.phase)
                }
                waitFor { editTextValue(session) == "hello world next" }
                SystemClock.sleep(150)
                instrumentation.runOnMainSync {
                    stopGracefullyMethod.invoke(service)
                    assertEquals(SystemVoiceInputPhase.STOPPING, activeController.uiState.phase)
                }
                // Wait 250ms while in STOPPING ("認識を完了中…"), then press Cancel ("×").
                SystemClock.sleep(250)
                instrumentation.runOnMainSync {
                    assertEquals(SystemVoiceInputPhase.STOPPING, activeController.uiState.phase)
                    cancelVoice(service, true, "deviceTestCancelDuringStopping")
                    assertEquals(SystemVoiceInputPhase.IDLE, activeController.uiState.phase)
                }
                waitFor { editTextValue(session) == "hello world" }
                SystemClock.sleep(150)
                assertEquals(
                    "Scenario 5c (Stop -> 250ms STOPPING -> Cancel leaves no trailing space)",
                    "hello world",
                    editTextValue(session),
                )
            }

            // 5d. Graceful stop that completes via onEndOfSegmentedSession preserves "hello world next"
            //     and clears voicePartialLeadingSeparator when transitioning to IDLE.
            run {
                resetEditText(session)
                switchToEnglishDirect()
                lateinit var stopDoneListener: RecognitionListener
                lateinit var activeController: SystemVoiceInputSessionController
                val ensureControllerMethod = IMEService::class.java
                    .getDeclaredMethod("ensureSystemVoiceSessionController")
                    .apply { isAccessible = true }
                val stopGracefullyMethod = IMEService::class.java
                    .getDeclaredMethod("stopSystemVoiceInputGracefully")
                    .apply { isAccessible = true }

                instrumentation.runOnMainSync {
                    resetControllerSession(service, "en-CA", settings)
                    val realController = ensureControllerMethod.invoke(service) as SystemVoiceInputSessionController
                    SystemVoiceInputSessionController::class.java
                        .getDeclaredField("startRecognizerListening").apply { isAccessible = true }
                        .set(realController, { _: android.content.Intent, l: RecognitionListener -> stopDoneListener = l })
                    SystemVoiceInputSessionController::class.java
                        .getDeclaredField("stopRecognizerListening").apply { isAccessible = true }
                        .set(realController, {})
                    SystemVoiceInputSessionController::class.java
                        .getDeclaredField("cancelRecognizer").apply { isAccessible = true }
                        .set(realController, {})
                    SystemVoiceInputSessionController::class.java
                        .getDeclaredField("canAutoRestart").apply { isAccessible = true }
                        .set(realController, { true })
                    activeController = realController
                    assertTrue(realController.start("en-CA", settings))
                    setField(service, "voiceRecognitionSessionId", realController.sessionId)
                    stopDoneListener.onReadyForSpeech(null)
                    stopDoneListener.onSegmentResults(results("hello world"))
                }
                waitFor { editTextValue(session) == "hello world" }
                SystemClock.sleep(150)
                switchToJapaneseComposing()
                instrumentation.runOnMainSync {
                    stopDoneListener.onPartialResults(results(" next"))
                }
                waitFor { editTextValue(session) == "hello world next" }
                SystemClock.sleep(150)
                instrumentation.runOnMainSync {
                    stopGracefullyMethod.invoke(service)
                    assertEquals(SystemVoiceInputPhase.STOPPING, activeController.uiState.phase)
                    stopDoneListener.onEndOfSegmentedSession()
                    assertEquals(SystemVoiceInputPhase.IDLE, activeController.uiState.phase)
                    assertEquals(null, getField(service, "voicePartialLeadingSeparator"))
                }
                SystemClock.sleep(150)
                assertEquals(
                    "Scenario 5d (Stop -> onEndOfSegmentedSession preserves 'hello world next')",
                    "hello world next",
                    editTextValue(session),
                )
            }

            // 6. Server disconnect retry limit holds on real API 35 runtime when onReadyForSpeech precedes disconnect.
            val pending = ArrayDeque<() -> Unit>()
            var startCount = 0
            var recreateCount = 0
            val errors = mutableListOf<Int>()
            lateinit var discListener: RecognitionListener
            val discController = SystemVoiceInputSessionController(
                scheduleDelayed = { _, action ->
                    pending.addLast(action)
                    val cancel: () -> Unit = { pending.remove(action) }
                    cancel
                },
                startRecognizerListening = { _, l ->
                    startCount += 1
                    discListener = l
                },
                stopRecognizerListening = {},
                cancelRecognizer = {},
                recreateRecognizer = { recreateCount += 1 },
                isInputViewActive = { true },
                canAutoRestart = { true },
                onStateChanged = {},
                onPartialText = {},
                onCommitPendingSegment = { _, _ -> },
                onSegmentFinalized = { _, _, _, _ -> false },
                onErrorMessage = { errors.add(it) },
                onListeningFlagChanged = {},
            )
            assertTrue(discController.start("ja-JP", settings))
            discListener.onReadyForSpeech(null)
            discListener.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
            assertEquals(1, recreateCount)
            assertEquals(1, pending.size)
            pending.removeFirst().invoke()
            assertEquals(2, startCount)
            discListener.onReadyForSpeech(null)
            discListener.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
            assertFalse("Must stop after 1 disconnect retry", discController.isActive)
            assertEquals(SystemVoiceInputPhase.IDLE, discController.uiState.phase)
            assertEquals(listOf(SpeechRecognizer.ERROR_SERVER_DISCONNECTED), errors)
        } finally {
            session.close()
            prefs.edit().putBoolean("qwerty_english_direct_input_preference", prevDirectPref).commit()
            if (previousIme.isNotEmpty() && previousIme != "null") {
                shell("ime set $previousIme")
            }
            if (!wasEnabled) {
                shell("ime disable $targetIme")
            }
        }
    }
}

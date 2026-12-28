package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceInputRecognitionTest {
    @Test
    fun partialAndFinalCallbacksUseTheSameRecognitionSessionSettings() {
        val service = IMEService()
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(enabled = true))
        setField(service, "isListening", true)
        val listener = listener(service)
        listener.onPartialResults(results("あ い"))
        assertEquals("あい", input(service))
        // Later preference changes must not change an in-flight recognition result.
        setField(service, "voiceInputSettings", VoiceInputSettings(true, VoiceInputSpaceReplacement.COMMA))
        listener.onResults(results("あ い う"))
        assertEquals("あいう", input(service))
        assertFalse(getField(service, "isListening") as Boolean)
    }

    @Test
    fun callbacksPreserveEnglishAndDisabledJapaneseAndIgnoreMissingMatches() {
        val service = IMEService()
        val listener = listener(service)
        setField(service, "activeVoiceInputLanguage", "en-CA")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(true, VoiceInputSpaceReplacement.NEWLINE))
        listener.onPartialResults(results("hello world"))
        listener.onResults(results("hello world again"))
        assertEquals("hello world again", input(service))
        listener.onPartialResults(null)
        listener.onResults(Bundle())
        assertEquals("hello world again", input(service))
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings())
        listener.onPartialResults(results("あ い"))
        listener.onResults(results("あ い う"))
        assertEquals("あ い う", input(service))
    }

    @Test
    fun manualDeleteEditBeforeNextUtteranceDoesNotRevertToStaleRecognizedText() {
        val committed = mutableListOf<String>()
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.add(text?.toString().orEmpty())
                return true
            }
        }
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.init(themedCtx)
        val rawService = IMEService()
        android.content.ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
            .apply { isAccessible = true }
            .invoke(rawService, themedCtx)
        setField(rawService, "appPreference", com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference)
        setField(
            rawService,
            "runtimeInputSharedPreferences",
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(themedCtx),
        )
        setField(
            rawService,
            "composingTextArbiter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter(
                writeComposingText = { text, cursorPosition -> fakeIc.setComposingText(text, cursorPosition) },
                finishComposingText = { fakeIc.finishComposingText() },
            ),
        )
        val service = org.mockito.Mockito.spy(rawService)
        org.mockito.Mockito.doReturn(fakeIc).`when`(service).currentInputConnection
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(continuousListening = true))
        setField(service, "isListening", true)

        val listener = listener(service)
        // 1. Voice input produces "こんにちは"
        listener.onSegmentResults(results("こんにちは"))
        assertEquals("こんにちは", input(service))

        // 2. User manually deletes the last character -> "こんにち"
        val deleteMethod = IMEService::class.java
            .getDeclaredMethod("handleDeleteKeyTap", String::class.java, List::class.java)
            .apply { isAccessible = true }
        deleteMethod.invoke(service, "こんにちは", emptyList<Any>())
        assertEquals("こんにち", input(service))

        // 3. Next utterance begins -> must commit user's edited "こんにち", NOT stale "こんにちは"
        listener.onPartialResults(results("世界"))
        assertEquals("世界", input(service))
        assertEquals(listOf("こんにち"), committed)
    }

    @Test
    fun deletingEntireVoiceSegmentBeforeNextUtteranceCommitsNothing() {
        val committed = mutableListOf<String>()
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.add(text?.toString().orEmpty())
                return true
            }
        }
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.init(themedCtx)
        val rawService = IMEService()
        android.content.ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
            .apply { isAccessible = true }
            .invoke(rawService, themedCtx)
        setField(rawService, "appPreference", com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference)
        setField(
            rawService,
            "runtimeInputSharedPreferences",
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(themedCtx),
        )
        setField(
            rawService,
            "composingTextArbiter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter(
                writeComposingText = { text, cursorPosition -> fakeIc.setComposingText(text, cursorPosition) },
                finishComposingText = { fakeIc.finishComposingText() },
            ),
        )
        val service = org.mockito.Mockito.spy(rawService)
        org.mockito.Mockito.doReturn(fakeIc).`when`(service).currentInputConnection
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(continuousListening = true))
        setField(service, "isListening", true)

        val listener = listener(service)
        listener.onSegmentResults(results("あ"))
        assertEquals("あ", input(service))

        val deleteMethod = IMEService::class.java
            .getDeclaredMethod("handleDeleteKeyTap", String::class.java, List::class.java)
            .apply { isAccessible = true }
        deleteMethod.invoke(service, "あ", emptyList<Any>())
        assertEquals("", input(service))

        // Next utterance must NOT resurrect deleted "あ"
        listener.onPartialResults(results("次"))
        assertEquals("次", input(service))
        assertEquals(emptyList<String>(), committed)
    }

    @Test
    fun manualDeleteDuringInFlightPartialDoesNotDuplicateSameUtteranceOnSegmentFinalization() {
        val committed = mutableListOf<String>()
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.add(text?.toString().orEmpty())
                return true
            }
        }
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.init(themedCtx)
        val rawService = IMEService()
        android.content.ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
            .apply { isAccessible = true }
            .invoke(rawService, themedCtx)
        setField(rawService, "appPreference", com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference)
        setField(
            rawService,
            "runtimeInputSharedPreferences",
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(themedCtx),
        )
        setField(
            rawService,
            "composingTextArbiter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter(
                writeComposingText = { text, cursorPosition -> fakeIc.setComposingText(text, cursorPosition) },
                finishComposingText = { fakeIc.finishComposingText() },
            ),
        )
        val service = org.mockito.Mockito.spy(rawService)
        org.mockito.Mockito.doReturn(fakeIc).`when`(service).currentInputConnection
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(continuousListening = true))
        setField(service, "isListening", true)

        val listener = listener(service)
        // 1. Mid-utterance partial result arrives
        listener.onPartialResults(results("こんにちは"))
        assertEquals("こんにちは", input(service))

        // 2. User manually deletes before onSegmentResults arrives -> "こんにち"
        val deleteMethod = IMEService::class.java
            .getDeclaredMethod("handleDeleteKeyTap", String::class.java, List::class.java)
            .apply { isAccessible = true }
        deleteMethod.invoke(service, "こんにちは", emptyList<Any>())
        assertEquals("こんにち", input(service))

        // 3. Same utterance finishes with onSegmentResults("こんにちは") -> must NOT duplicate
        listener.onSegmentResults(results("こんにちは"))
        assertEquals("こんにち", input(service))
        assertEquals(emptyList<String>(), committed)

        // 4. Next utterance arrives -> commits edited "こんにち" once, sets "世界" as composing
        listener.onPartialResults(results("世界"))
        assertEquals("世界", input(service))
        assertEquals(listOf("こんにち"), committed)
    }

    @Test
    fun manualDeleteDuringInFlightPartialDoesNotDuplicateOnFallbackOnResults() {
        val committed = mutableListOf<String>()
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.add(text?.toString().orEmpty())
                return true
            }
        }
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.init(themedCtx)
        val rawService = IMEService()
        android.content.ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
            .apply { isAccessible = true }
            .invoke(rawService, themedCtx)
        setField(rawService, "appPreference", com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference)
        setField(
            rawService,
            "runtimeInputSharedPreferences",
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(themedCtx),
        )
        setField(
            rawService,
            "composingTextArbiter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter(
                writeComposingText = { text, cursorPosition -> fakeIc.setComposingText(text, cursorPosition) },
                finishComposingText = { fakeIc.finishComposingText() },
            ),
        )
        val service = org.mockito.Mockito.spy(rawService)
        org.mockito.Mockito.doReturn(fakeIc).`when`(service).currentInputConnection
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(continuousListening = true))
        setField(service, "isListening", true)

        val listener = listener(service)
        listener.onPartialResults(results("こんにちは"))
        val deleteMethod = IMEService::class.java
            .getDeclaredMethod("handleDeleteKeyTap", String::class.java, List::class.java)
            .apply { isAccessible = true }
        deleteMethod.invoke(service, "こんにちは", emptyList<Any>())
        assertEquals("こんにち", input(service))

        // Late partial & fallback onResults of the same utterance must not overwrite or duplicate
        listener.onPartialResults(results("こんにちは！"))
        listener.onResults(results("こんにちは"))
        assertEquals("こんにち", input(service))
        assertEquals(emptyList<String>(), committed)

        // Next utterance commits "こんにち" once
        setField(service, "isListening", true)
        listener.onPartialResults(results("世界"))
        assertEquals("世界", input(service))
        assertEquals(listOf("こんにち"), committed)
    }

    @Test
    fun pressingEnterKeyDuringInFlightPartialDoesNotDuplicateSameUtterance() {
        val editorText = StringBuilder()
        var composingText = ""
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                composingText = text?.toString().orEmpty()
                return true
            }

            override fun finishComposingText(): Boolean {
                if (composingText.isNotEmpty()) {
                    editorText.append(composingText)
                    composingText = ""
                }
                return true
            }

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                composingText = ""
                editorText.append(text?.toString().orEmpty())
                return true
            }
        }
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.init(themedCtx)
        val rawService = IMEService()
        android.content.ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
            .apply { isAccessible = true }
            .invoke(rawService, themedCtx)
        setField(rawService, "appPreference", com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference)
        setField(
            rawService,
            "runtimeInputSharedPreferences",
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(themedCtx),
        )
        setField(
            rawService,
            "composingTextArbiter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter(
                writeComposingText = { text, cursorPosition -> fakeIc.setComposingText(text, cursorPosition) },
                finishComposingText = { fakeIc.finishComposingText() },
            ),
        )
        val service = org.mockito.Mockito.spy(rawService)
        org.mockito.Mockito.doReturn(fakeIc).`when`(service).currentInputConnection
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(continuousListening = true))
        setField(service, "isListening", true)

        val listener = listener(service)
        // 1. Mid-utterance partial result arrives
        listener.onPartialResults(results("こんにちは"))
        service.setComposingText(input(service).toString(), 1)
        assertEquals("こんにちは", input(service))

        // 2. User presses Enter key (finishInputEnterKey) while utterance is still in-flight
        val finishEnterMethod = IMEService::class.java
            .getDeclaredMethod("finishInputEnterKey")
            .apply { isAccessible = true }
        finishEnterMethod.invoke(service)
        assertEquals("こんにちは", editorText.toString())
        assertEquals("", input(service))

        // 3. Same utterance finishes with onSegmentResults("こんにちは") -> must NOT duplicate
        listener.onSegmentResults(results("こんにちは"))
        assertEquals("こんにちは", editorText.toString())
        assertEquals("", input(service))

        // 4. Next utterance arrives -> committed remains "こんにちは", composing becomes "世界"
        listener.onPartialResults(results("世界"))
        assertEquals("こんにちは", editorText.toString())
        assertEquals("世界", input(service))
    }

    @Test
    fun committingLiteralOrFinishingActiveComposingDuringInFlightPartialDoesNotDuplicate() {
        val editorText = StringBuilder()
        var composingText = ""
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                composingText = text?.toString().orEmpty()
                return true
            }

            override fun finishComposingText(): Boolean {
                if (composingText.isNotEmpty()) {
                    editorText.append(composingText)
                    composingText = ""
                }
                return true
            }

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                composingText = ""
                editorText.append(text?.toString().orEmpty())
                return true
            }
        }
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.init(themedCtx)
        val rawService = IMEService()
        android.content.ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
            .apply { isAccessible = true }
            .invoke(rawService, themedCtx)
        setField(rawService, "appPreference", com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference)
        setField(
            rawService,
            "runtimeInputSharedPreferences",
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(themedCtx),
        )
        setField(
            rawService,
            "composingTextArbiter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter(
                writeComposingText = { text, cursorPosition -> fakeIc.setComposingText(text, cursorPosition) },
                finishComposingText = { fakeIc.finishComposingText() },
            ),
        )
        val service = org.mockito.Mockito.spy(rawService)
        org.mockito.Mockito.doReturn(fakeIc).`when`(service).currentInputConnection
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(continuousListening = true))
        setField(service, "isListening", true)

        val listener = listener(service)
        // 1. Mid-utterance partial result arrives
        listener.onPartialResults(results("おはよう"))
        service.setComposingText(input(service).toString(), 1)

        // 2. User commits punctuation via finishActiveComposingAndClearPreedit + commitText("。")
        val finishActiveMethod = IMEService::class.java
            .getDeclaredMethod("finishActiveComposingAndClearPreedit", Boolean::class.javaPrimitiveType, Function0::class.java)
            .apply { isAccessible = true }
        finishActiveMethod.invoke(service, true, { Unit })
        service.commitText("。", 1)
        assertEquals("おはよう。", editorText.toString())

        // 3. Same utterance finishes -> must NOT duplicate "おはよう"
        listener.onSegmentResults(results("おはよう"))
        assertEquals("おはよう。", editorText.toString())
        assertEquals("", input(service))

        // 4. Next utterance works normally
        listener.onPartialResults(results("元気ですか"))
        assertEquals("おはよう。", editorText.toString())
        assertEquals("元気ですか", input(service))
    }

    @Test
    fun manualCharacterInputDuringInFlightPartialIsPreservedAcrossSegmentFinalization() {
        val editorText = StringBuilder()
        var composingText = ""
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                composingText = text?.toString().orEmpty()
                return true
            }

            override fun finishComposingText(): Boolean {
                if (composingText.isNotEmpty()) {
                    editorText.append(composingText)
                    composingText = ""
                }
                return true
            }

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                composingText = ""
                editorText.append(text?.toString().orEmpty())
                return true
            }
        }
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.init(themedCtx)
        val rawService = IMEService()
        android.content.ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
            .apply { isAccessible = true }
            .invoke(rawService, themedCtx)
        setField(rawService, "appPreference", com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference)
        setField(
            rawService,
            "runtimeInputSharedPreferences",
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(themedCtx),
        )
        setField(
            rawService,
            "composingTextArbiter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter(
                writeComposingText = { text, cursorPosition -> fakeIc.setComposingText(text, cursorPosition) },
                finishComposingText = { fakeIc.finishComposingText() },
            ),
        )
        val service = org.mockito.Mockito.spy(rawService)
        org.mockito.Mockito.doReturn(fakeIc).`when`(service).currentInputConnection
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(continuousListening = true))
        setField(service, "isListening", true)

        val listener = listener(service)
        // 1. Mid-utterance partial result arrives
        listener.onPartialResults(results("こんにちは"))
        service.setComposingText(input(service).toString(), 1)
        assertEquals("こんにちは", input(service))

        // 2. User manually types "ね" via Sumire's actual sendCharFlick path
        val sendCharFlickMethod = IMEService::class.java
            .getDeclaredMethod(
                "sendCharFlick",
                Char::class.javaPrimitiveType,
                String::class.java,
                StringBuilder::class.java,
            )
            .apply { isAccessible = true }
        sendCharFlickMethod.invoke(service, 'ね', input(service).toString(), StringBuilder())
        service.setComposingText(input(service).toString(), 1)
        assertEquals("こんにちはね", input(service))

        // 3. Same utterance finishes with onSegmentResults("こんにちは") -> must NOT overwrite "ね"
        listener.onSegmentResults(results("こんにちは"))
        assertEquals("", editorText.toString())
        assertEquals("こんにちはね", input(service))

        // 4. Next utterance arrives -> commits "こんにちはね" and shows "世界" as composing
        listener.onPartialResults(results("世界"))
        assertEquals("こんにちはね", editorText.toString())
        assertEquals("世界", input(service))
    }

    @Test
    fun manualCharacterInputDuringInFlightPartialIsPreservedAcrossFallbackOnResults() {
        val editorText = StringBuilder()
        var composingText = ""
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                composingText = text?.toString().orEmpty()
                return true
            }

            override fun finishComposingText(): Boolean {
                if (composingText.isNotEmpty()) {
                    editorText.append(composingText)
                    composingText = ""
                }
                return true
            }

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                composingText = ""
                editorText.append(text?.toString().orEmpty())
                return true
            }
        }
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.init(themedCtx)
        val rawService = IMEService()
        android.content.ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
            .apply { isAccessible = true }
            .invoke(rawService, themedCtx)
        setField(rawService, "appPreference", com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference)
        setField(
            rawService,
            "runtimeInputSharedPreferences",
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(themedCtx),
        )
        setField(
            rawService,
            "composingTextArbiter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter(
                writeComposingText = { text, cursorPosition -> fakeIc.setComposingText(text, cursorPosition) },
                finishComposingText = { fakeIc.finishComposingText() },
            ),
        )
        val service = org.mockito.Mockito.spy(rawService)
        org.mockito.Mockito.doReturn(fakeIc).`when`(service).currentInputConnection
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(continuousListening = true))
        setField(service, "isListening", true)

        val listener = listener(service)
        listener.onPartialResults(results("こんにちは"))
        service.setComposingText(input(service).toString(), 1)

        // Manual input using MutableStateFlow.compareAndSet (the exact primitive used by _inputString.update { ... })
        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as kotlinx.coroutines.flow.MutableStateFlow<String>
        assertTrue(mutableInput.compareAndSet("こんにちは", "こんにちはね"))
        service.setComposingText(input(service).toString(), 1)

        // Fallback onResults for the same utterance must NOT overwrite "こんにちはね"
        listener.onResults(results("こんにちは"))
        assertEquals("", editorText.toString())
        assertEquals("こんにちはね", input(service))

        // Next utterance commits "こんにちはね" and starts "世界"
        listener.onPartialResults(results("世界"))
        assertEquals("こんにちはね", editorText.toString())
        assertEquals("世界", input(service))
    }

    @Test
    fun beginHenkanDuringInFlightPartialSuppressesSameUtteranceOverwrite() {
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.init(themedCtx)
        val service = IMEService()
        android.content.ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
            .apply { isAccessible = true }
            .invoke(service, themedCtx)
        setField(service, "appPreference", com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference)
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(continuousListening = true))
        setField(service, "isListening", true)

        val listener = listener(service)
        listener.onPartialResults(results("こんにちは"))
        assertEquals("こんにちは", input(service))

        val beginHenkanMethod = IMEService::class.java
            .getDeclaredMethod("beginHenkan")
            .apply { isAccessible = true }
        beginHenkanMethod.invoke(service)
        val isHenkan = getField(service, "isHenkan") as java.util.concurrent.atomic.AtomicBoolean
        assertTrue(isHenkan.get())

        // Same utterance's segment result must NOT reset the user's active conversion state
        listener.onSegmentResults(results("こんにちは"))
        assertTrue(isHenkan.get())
    }

    @Test
    fun aiVoiceInputControllerCallbackReceivesPerInvocationLanguageAndSettings() {
        val received = mutableListOf<Triple<String, String, VoiceInputSettings>>()
        val constructor = AiVoiceInputController::class.java.declaredConstructors.first()
        assertEquals(
            "onResult must accept (text, language, settings) so reused controller never captures stale first-call settings",
            3,
            AiVoiceInputController::class.java.declaredFields
                .first { it.name == "onResult" }
                .type
                .declaredMethods
                .first { it.name == "invoke" }
                .parameterCount,
        )
        val callback: (String, String, VoiceInputSettings) -> Unit = { text, lang, settings ->
            received.add(Triple(text, lang, settings))
        }
        val jaSettings = VoiceInputSettings(enabled = true, readingCandidatesEnabled = true)
        val enSettings = VoiceInputSettings(enabled = true, readingCandidatesEnabled = false)
        callback("こんにちは", "ja-JP", jaSettings)
        callback("hello world", "en-US", enSettings)
        assertEquals(
            listOf(
                Triple("こんにちは", "ja-JP", jaSettings),
                Triple("hello world", "en-US", enSettings),
            ),
            received,
        )
        assertTrue(constructor.parameterCount >= 7)
    }

    @Test
    fun recoverableErrorAfterPartialCommitsPreviousComposingInsteadOfOverwriting() {
        val committed = mutableListOf<String>()
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.add(text?.toString().orEmpty())
                return true
            }
        }
        val service = createAttachedService(fakeIc)
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(continuousListening = true))
        setField(service, "isListening", true)

        val listener = listener(service)
        // 1. Utterance 1 emits a partial result ("こんにちは") and then ends with ERROR_NO_MATCH
        listener.onPartialResults(results("こんにちは"))
        assertEquals("こんにちは", input(service))
        listener.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals("こんにちは", input(service))

        // 2. Utterance 2 arrives -> must commit "こんにちは" instead of overwriting it!
        setField(service, "isListening", true)
        listener.onPartialResults(results("世界"))
        assertEquals(listOf("こんにちは"), committed)
        assertEquals("世界", input(service))
    }

    @Test
    fun emptyOnResultsAfterPartialCommitsPreviousComposingInsteadOfOverwriting() {
        val committed = mutableListOf<String>()
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.add(text?.toString().orEmpty())
                return true
            }
        }
        val service = createAttachedService(fakeIc)
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(continuousListening = true))
        setField(service, "isListening", true)

        val listener = listener(service)
        listener.onPartialResults(results("おはよう"))
        assertEquals("おはよう", input(service))

        // Recognizer ends utterance with empty results instead of finalizing
        listener.onResults(Bundle())
        assertEquals("おはよう", input(service))

        // Next utterance arrives -> must commit "おはよう", never overwrite it
        setField(service, "isListening", true)
        listener.onPartialResults(results("ございます"))
        assertEquals(listOf("おはよう"), committed)
        assertEquals("ございます", input(service))
    }

    @Test
    fun nextUtteranceArmsStaleCommitSuppressionSoDelayedCommitEchoDoesNotWipeNewComposing() {
        val committed = mutableListOf<String>()
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.add(text?.toString().orEmpty())
                return true
            }
        }
        val service = createAttachedService(fakeIc)
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(continuousListening = true))
        setField(service, "isListening", true)

        val listener = listener(service)
        listener.onSegmentResults(results("こんにちは"))
        assertEquals("こんにちは", input(service))

        // Next utterance commits "こんにちは" and sets "世界" as composing
        listener.onPartialResults(results("世界"))
        assertEquals(listOf("こんにちは"), committed)
        assertEquals("世界", input(service))

        // Editor sends delayed IPC echo for commitText("こんにちは") with candidatesStart = -1
        service.onUpdateSelection(0, 0, 5, 5, -1, -1)

        // "世界" must survive and not be wiped by the stale commit echo
        assertEquals("世界", input(service))
    }

    @Test
    fun nextUtteranceWithRemainingTailCommitsFullTextOnceAndClearsTail() {
        val committed = mutableListOf<String>()
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.add(text?.toString().orEmpty())
                return true
            }
        }
        val service = createAttachedService(fakeIc)
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(continuousListening = true))
        setField(service, "isListening", true)

        val listener = listener(service)
        listener.onSegmentResults(results("こんにちは"))
        @Suppress("UNCHECKED_CAST")
        val tailRef = getField(service, "stringInTail") as java.util.concurrent.atomic.AtomicReference<String>
        tailRef.set("世界")

        // Next utterance must commit "こんにちは世界" once and clear stringInTail (no tail promotion duplicate)
        listener.onPartialResults(results("次"))
        assertEquals(listOf("こんにちは世界"), committed)
        assertEquals("次", input(service))
        assertEquals("", tailRef.get())
        assertFalse(getField(service, "pendingTailPromotionAfterCommit") as Boolean)
    }

    @Test
    fun commitActiveComposingBeforeVoiceStartPreservesActiveHenkanCandidate() {
        val committed = mutableListOf<String>()
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.add(text?.toString().orEmpty())
                return true
            }
        }
        val service = createAttachedService(fakeIc)
        setField(service, "voiceKeyboardLanguage", "ja-JP")
        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as kotlinx.coroutines.flow.MutableStateFlow<String>
        mutableInput.value = "科学"
        val candidates = listOf(
            com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
                string = "科学", type = 1, length = 2u, score = 100, yomi = "かがく", fullLength = 2,
            ),
            com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
                string = "化学", type = 1, length = 2u, score = 101, yomi = "かがく", fullLength = 2,
            ),
        )
        val adapter = com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter()
        adapter.suggestions = candidates
        setField(service, "suggestionAdapter", adapter)
        setField(service, "currentCandidateStripInput", "科学")
        setField(service, "suggestionClickNum", 2)
        (getField(service, "isHenkan") as java.util.concurrent.atomic.AtomicBoolean).set(true)

        val commitBeforeStart = IMEService::class.java
            .getDeclaredMethod("commitActiveComposingBeforeVoiceStart")
            .apply { isAccessible = true }
        commitBeforeStart.invoke(service)

        assertEquals(listOf("化学"), committed)
        assertEquals("", input(service))
        assertFalse((getField(service, "isHenkan") as java.util.concurrent.atomic.AtomicBoolean).get())
    }

    @Test
    fun emptyOnSegmentResultsAfterPartialCommitsPreviousComposingInsteadOfOverwriting() {
        val committed = mutableListOf<String>()
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.add(text?.toString().orEmpty())
                return true
            }
        }
        val service = createAttachedService(fakeIc)
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        setField(service, "activeVoiceInputSettings", VoiceInputSettings(continuousListening = true))
        setField(service, "isListening", true)

        val listener = listener(service)
        listener.onPartialResults(results("おはよう"))
        assertEquals("おはよう", input(service))

        // Recognizer emits empty onSegmentResults instead of a finalized transcript
        listener.onSegmentResults(Bundle())
        assertEquals("おはよう", input(service))

        // Next utterance arrives -> must commit "おはよう", never overwrite it with "ございます"
        listener.onPartialResults(results("ございます"))
        assertEquals(listOf("おはよう"), committed)
        assertEquals("ございます", input(service))
    }

    @Test
    fun commitActiveComposingBeforeVoiceStartPreservesLiveConvertedKanji() {
        val committed = mutableListOf<String>()
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.add(text?.toString().orEmpty())
                return true
            }
        }
        val service = createAttachedService(fakeIc)
        setField(service, "isLiveConversionEnable", true)
        setField(service, "currentInputModeForSession", com.kazumaproject.core.domain.state.InputMode.ModeJapanese)
        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as kotlinx.coroutines.flow.MutableStateFlow<String>
        mutableInput.value = "かがく"
        // Simulate normal live conversion displaying "科学" while isHenkan remains false.
        assertFalse((getField(service, "isHenkan") as java.util.concurrent.atomic.AtomicBoolean).get())
        val applyFirstSuggestion = IMEService::class.java
            .getDeclaredMethod(
                "applyFirstSuggestion",
                com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate::class.java,
            )
            .apply { isAccessible = true }
        val candidate = com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
            string = "科学",
            type = 1,
            length = 3u,
            score = 100,
            yomi = "かがく",
            fullLength = 3,
        )
        applyFirstSuggestion.invoke(service, candidate)

        val commitBeforeStart = IMEService::class.java
            .getDeclaredMethod("commitActiveComposingBeforeVoiceStart")
            .apply { isAccessible = true }
        commitBeforeStart.invoke(service)

        assertEquals(listOf("科学"), committed)
        assertEquals("", input(service))
    }

    @Test
    fun englishDirectInputContinuousListeningPreservesSpaceBetweenUtterances() {
        val committed = StringBuilder()
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.append(text?.toString().orEmpty())
                return true
            }
        }
        val service = createAttachedService(fakeIc)
        setField(
            service,
            "listAdapter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
        )
        setField(service, "isInputViewActive", true)
        setField(service, "isListening", true)
        setField(
            service,
            "currentInputBehavior",
            com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.DIRECT_COMMIT,
        )
        setField(service, "activeVoiceInputLanguage", "en-US")
        setField(
            service,
            "activeVoiceInputSettings",
            VoiceInputSettings(enabled = false, continuousListening = true),
        )

        val recognitionListener = listener(service)
        recognitionListener.onReadyForSpeech(null)
        recognitionListener.onSegmentResults(results("hello world"))
        recognitionListener.onSegmentResults(results(" next sentence"))

        assertEquals("hello world next sentence", committed.toString())
        assertEquals("", input(service))
    }

    @Test
    fun englishDirectInputContinuousListeningRespectsEditableCursorContext() {
        val view = android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        val editableIc = android.view.inputmethod.BaseInputConnection(view, true)
        val editable = editableIc.editable!!

        val service = createAttachedService(editableIc)
        setField(
            service,
            "listAdapter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
        )
        setField(service, "isInputViewActive", true)
        setField(service, "isListening", true)
        setField(
            service,
            "currentInputBehavior",
            com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.DIRECT_COMMIT,
        )
        setField(service, "activeVoiceInputLanguage", "en-US")
        setField(
            service,
            "activeVoiceInputSettings",
            VoiceInputSettings(enabled = false, continuousListening = true),
        )

        val recognitionListener = listener(service)
        recognitionListener.onReadyForSpeech(null)
        recognitionListener.onSegmentResults(results("hello world"))
        recognitionListener.onSegmentResults(results(" next sentence"))
        assertEquals("hello world next sentence", editable.toString())

        // If the user selects "sentence" (right after a space) and dictates a replacement,
        // do not insert a duplicate space before the replacement.
        val sentenceStart = editable.toString().indexOf("sentence")
        android.text.Selection.setSelection(editable, sentenceStart, editable.length)
        recognitionListener.onSegmentResults(results(" paragraph"))
        assertEquals("hello world next paragraph", editable.toString())

        // If the user moves the caret to the start of the field (offset 0), do not insert a leading space.
        android.text.Selection.setSelection(editable, 0, 0)
        recognitionListener.onSegmentResults(results(" intro "))
        assertEquals("intro hello world next paragraph", editable.toString())
    }

    @Test
    fun switchingFromQwertyEnglishDirectInputToJapaneseDuringContinuousListeningWithPartialDoesNotDuplicateText() {
        val view = android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        val editableIc = android.view.inputmethod.BaseInputConnection(view, true)
        val editable = editableIc.editable!!

        val service = createAttachedService(editableIc)
        setField(
            service,
            "listAdapter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
        )
        setField(service, "isInputViewActive", true)
        setField(service, "isListening", true)
        setField(service, "qwertyEnglishDirectInputPreference", true)
        @Suppress("UNCHECKED_CAST")
        val modeFlow = getField(service, "_tenKeyQWERTYMode") as kotlinx.coroutines.flow.MutableStateFlow<com.kazumaproject.core.domain.state.TenKeyQWERTYMode>
        modeFlow.value = com.kazumaproject.core.domain.state.TenKeyQWERTYMode.TenKeyQWERTYRomaji
        setField(service, "currentInputModeForSession", com.kazumaproject.core.domain.state.InputMode.ModeEnglish)
        setField(service, "currentQwertyRomajiModeForSession", false)

        val refreshBehavior = IMEService::class.java
            .getDeclaredMethod("refreshBaselineInputBehaviorForCurrentKeyboard", String::class.java)
            .apply { isAccessible = true }
        refreshBehavior.invoke(service, "test english direct start")
        assertEquals(
            com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.DIRECT_COMMIT,
            getField(service, "currentInputBehavior"),
        )

        // Mirror the live inputString.collect composing writer on Dispatchers.Main.immediate.
        @Suppress("UNCHECKED_CAST")
        val inputFlow = getField(service, "_inputString") as StateFlow<String>
        val collectorJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
            inputFlow.collect { text ->
                if (text.isNotEmpty()) {
                    editableIc.setComposingText(text, 1)
                }
            }
        }
        try {
            setField(service, "activeVoiceInputLanguage", "en-CA")
            setField(
                service,
                "activeVoiceInputSettings",
                VoiceInputSettings(enabled = false, continuousListening = true),
            )

            val recognitionListener = listener(service)
            recognitionListener.onReadyForSpeech(null)

            // 1. Direct-commit "hello world" in English QWERTY direct mode.
            recognitionListener.onSegmentResults(results("hello world"))
            assertEquals("hello world", editable.toString())
            assertEquals("", input(service))

            // 2. Switch to Japanese mode while continuous listening remains active.
            setField(service, "currentInputModeForSession", com.kazumaproject.core.domain.state.InputMode.ModeJapanese)
            setField(service, "currentQwertyRomajiModeForSession", true)
            refreshBehavior.invoke(service, "test switch to japanese")
            assertEquals(
                com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.COMPOSING_TEXT,
                getField(service, "currentInputBehavior"),
            )

            // 3. Receive partial " next" followed by final " next sentence" -> must NOT duplicate "next".
            recognitionListener.onPartialResults(results(" next"))
            assertEquals("next", input(service))

            recognitionListener.onSegmentResults(results(" next sentence"))
            assertEquals("hello world next sentence", editable.toString())
            assertEquals("next sentence", input(service))
        } finally {
            collectorJob.cancel()
        }
    }

    @Test
    fun switchingDirectToComposingWithPartialSuppressesSeparatorAfterExistingSpaceOrCaretStartWithoutDuplicating() {
        // Case 1: Caret right after existing space before partial -> no duplicate space, no duplicate partial.
        run {
            val view = android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext())
            val editableIc = android.view.inputmethod.BaseInputConnection(view, true)
            val editable = editableIc.editable!!
            val service = createAttachedService(editableIc)
            setField(
                service,
                "listAdapter",
                com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
            )
            setField(service, "isInputViewActive", true)
            setField(service, "isListening", true)
            setField(
                service,
                "currentInputBehavior",
                com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.DIRECT_COMMIT,
            )
            setField(service, "activeVoiceInputLanguage", "en-US")
            setField(service, "activeVoiceInputSettings", VoiceInputSettings(enabled = false, continuousListening = true))
            @Suppress("UNCHECKED_CAST")
            val inputFlow = getField(service, "_inputString") as StateFlow<String>
            val collectorJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                inputFlow.collect { text -> if (text.isNotEmpty()) editableIc.setComposingText(text, 1) }
            }
            try {
                val recognitionListener = listener(service)
                recognitionListener.onReadyForSpeech(null)
                recognitionListener.onSegmentResults(results("hello world"))
                // Move caret right after "hello " and switch to COMPOSING.
                android.text.Selection.setSelection(editable, 6, editable.length)
                setField(
                    service,
                    "currentInputBehavior",
                    com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.COMPOSING_TEXT,
                )
                recognitionListener.onPartialResults(results(" next"))
                recognitionListener.onSegmentResults(results(" next sentence"))
                assertEquals("hello next sentence", editable.toString())
                assertEquals("next sentence", input(service))
            } finally {
                collectorJob.cancel()
            }
        }

        // Case 2: Caret moved to offset 0 before partial -> no leading space, no duplicate partial.
        run {
            val view = android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext())
            val editableIc = android.view.inputmethod.BaseInputConnection(view, true)
            val editable = editableIc.editable!!
            val service = createAttachedService(editableIc)
            setField(
                service,
                "listAdapter",
                com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
            )
            setField(service, "isInputViewActive", true)
            setField(service, "isListening", true)
            setField(
                service,
                "currentInputBehavior",
                com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.DIRECT_COMMIT,
            )
            setField(service, "activeVoiceInputLanguage", "en-US")
            setField(service, "activeVoiceInputSettings", VoiceInputSettings(enabled = false, continuousListening = true))
            @Suppress("UNCHECKED_CAST")
            val inputFlow = getField(service, "_inputString") as StateFlow<String>
            val collectorJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                inputFlow.collect { text -> if (text.isNotEmpty()) editableIc.setComposingText(text, 1) }
            }
            try {
                val recognitionListener = listener(service)
                recognitionListener.onReadyForSpeech(null)
                recognitionListener.onSegmentResults(results("hello world"))
                android.text.Selection.setSelection(editable, 0, 0)
                setField(
                    service,
                    "currentInputBehavior",
                    com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.COMPOSING_TEXT,
                )
                recognitionListener.onPartialResults(results(" next"))
                recognitionListener.onSegmentResults(results(" next sentence"))
                assertEquals("next sentencehello world", editable.toString())
                assertEquals("next sentence", input(service))
            } finally {
                collectorJob.cancel()
            }
        }

        // Case 3: Opaque BaseInputConnection(view, false) switching DIRECT_COMMIT -> COMPOSING with partial.
        run {
            val committed = StringBuilder()
            var composing = ""
            val fakeIc = object : android.view.inputmethod.BaseInputConnection(
                android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
                false,
            ) {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    composing = text?.toString().orEmpty()
                    return true
                }

                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    committed.append(text?.toString().orEmpty())
                    composing = ""
                    return true
                }
            }
            val service = createAttachedService(fakeIc)
            setField(
                service,
                "listAdapter",
                com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
            )
            setField(service, "isInputViewActive", true)
            setField(service, "isListening", true)
            setField(
                service,
                "currentInputBehavior",
                com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.DIRECT_COMMIT,
            )
            setField(service, "activeVoiceInputLanguage", "en-US")
            setField(service, "activeVoiceInputSettings", VoiceInputSettings(enabled = false, continuousListening = true))
            @Suppress("UNCHECKED_CAST")
            val inputFlow = getField(service, "_inputString") as StateFlow<String>
            val collectorJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                inputFlow.collect { text -> if (text.isNotEmpty()) fakeIc.setComposingText(text, 1) }
            }
            try {
                val recognitionListener = listener(service)
                recognitionListener.onReadyForSpeech(null)
                recognitionListener.onSegmentResults(results("hello world"))
                setField(
                    service,
                    "currentInputBehavior",
                    com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.COMPOSING_TEXT,
                )
                recognitionListener.onPartialResults(results(" next"))
                recognitionListener.onSegmentResults(results(" next sentence"))
                assertEquals("hello world ", committed.toString())
                assertEquals("next sentence", composing)
            } finally {
                collectorJob.cancel()
            }
        }
    }

    @Test
    fun emptyFinalAfterPartialFollowingDirectToComposingSwitchPreservesSpaceInEditText() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val editText = android.widget.EditText(context)
        val editTextIc = editText.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!

        val service = createAttachedService(editTextIc)
        setField(
            service,
            "listAdapter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
        )
        setField(service, "isInputViewActive", true)
        setField(service, "isListening", true)
        setField(service, "qwertyEnglishDirectInputPreference", true)
        @Suppress("UNCHECKED_CAST")
        val modeFlow = getField(service, "_tenKeyQWERTYMode") as kotlinx.coroutines.flow.MutableStateFlow<com.kazumaproject.core.domain.state.TenKeyQWERTYMode>
        modeFlow.value = com.kazumaproject.core.domain.state.TenKeyQWERTYMode.TenKeyQWERTYRomaji
        setField(service, "currentInputModeForSession", com.kazumaproject.core.domain.state.InputMode.ModeEnglish)
        setField(service, "currentQwertyRomajiModeForSession", false)

        val refreshBehavior = IMEService::class.java
            .getDeclaredMethod("refreshBaselineInputBehaviorForCurrentKeyboard", String::class.java)
            .apply { isAccessible = true }
        refreshBehavior.invoke(service, "test english direct start")

        @Suppress("UNCHECKED_CAST")
        val inputFlow = getField(service, "_inputString") as StateFlow<String>
        val collectorJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
            inputFlow.collect { text ->
                if (text.isNotEmpty()) {
                    editTextIc.setComposingText(text, 1)
                }
            }
        }
        try {
            setField(service, "activeVoiceInputLanguage", "en-CA")
            setField(
                service,
                "activeVoiceInputSettings",
                VoiceInputSettings(enabled = false, continuousListening = true),
            )

            val recognitionListener = listener(service)
            recognitionListener.onReadyForSpeech(null)

            // 1. Direct-commit "hello world" in English QWERTY direct mode.
            recognitionListener.onSegmentResults(results("hello world"))
            assertEquals("hello world", editText.text.toString())

            // 2. Switch to Japanese composing mode while listening continues.
            setField(service, "currentInputModeForSession", com.kazumaproject.core.domain.state.InputMode.ModeJapanese)
            setField(service, "currentQwertyRomajiModeForSession", true)
            refreshBehavior.invoke(service, "test switch to japanese")

            // 3. Receive partial " next", then an EMPTY finalized segment.
            recognitionListener.onPartialResults(results(" next"))
            assertEquals("hello world next", editText.text.toString())
            recognitionListener.onSegmentResults(results(""))
            assertEquals("hello world next", editText.text.toString())

            // 4. Next utterance "third sentence" commits "next " and composes "third sentence".
            recognitionListener.onSegmentResults(results("third sentence"))
            assertEquals("hello world next third sentence", editText.text.toString())
            assertEquals("third sentence", input(service))
        } finally {
            collectorJob.cancel()
        }
    }

    @Test
    fun selectAllAfterDirectToComposingSwitchDoesNotInsertLeadingSpaceEvenWhenExtractedTextIsNull() {
        // Test both standard BaseInputConnection(view, true) (API 35 SurroundingText path)
        // and a subclass returning null from getSurroundingText & getExtractedText (SelectedText fallback path).
        for (disableSurroundingText in listOf(false, true)) {
            val view = android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext())
            val editableIc = object : android.view.inputmethod.BaseInputConnection(view, true) {
                override fun getSurroundingText(
                    beforeLength: Int,
                    afterLength: Int,
                    flags: Int,
                ): android.view.inputmethod.SurroundingText? =
                    if (disableSurroundingText) null else super.getSurroundingText(beforeLength, afterLength, flags)
            }
            val editable = editableIc.editable!!

            val service = createAttachedService(editableIc)
            setField(
                service,
                "listAdapter",
                com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
            )
            setField(service, "isInputViewActive", true)
            setField(service, "isListening", true)
            setField(
                service,
                "currentInputBehavior",
                com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.DIRECT_COMMIT,
            )
            setField(service, "activeVoiceInputLanguage", "en-US")
            setField(
                service,
                "activeVoiceInputSettings",
                VoiceInputSettings(enabled = false, continuousListening = true),
            )

            @Suppress("UNCHECKED_CAST")
            val inputFlow = getField(service, "_inputString") as StateFlow<String>
            val collectorJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                inputFlow.collect { text ->
                    if (text.isNotEmpty()) {
                        editableIc.setComposingText(text, 1)
                    }
                }
            }
            try {
                val recognitionListener = listener(service)
                recognitionListener.onReadyForSpeech(null)

                // 1. Direct-commit "hello world", then switch to composing mode and select all.
                recognitionListener.onSegmentResults(results("hello world"))
                assertEquals("hello world", editable.toString())

                setField(
                    service,
                    "currentInputBehavior",
                    com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.COMPOSING_TEXT,
                )
                android.text.Selection.setSelection(editable, 0, editable.length)

                // 2. Partial "next" then final "next sentence" must replace "hello world" with no leading space.
                recognitionListener.onPartialResults(results("next"))
                assertEquals(
                    "disableSurroundingText=$disableSurroundingText partial",
                    "next",
                    editable.toString(),
                )
                recognitionListener.onSegmentResults(results("next sentence"))
                assertEquals(
                    "disableSurroundingText=$disableSurroundingText final",
                    "next sentence",
                    editable.toString(),
                )
                assertEquals("next sentence", input(service))
            } finally {
                collectorJob.cancel()
            }
        }

        // Also verify select-all replacement while staying in DIRECT_COMMIT (no mode switch, no partial)
        // and select-all replacement after DIRECT_COMMIT -> COMPOSING_TEXT with no partial.
        for (switchToComposing in listOf(false, true)) {
            val view = android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext())
            val editableIc = android.view.inputmethod.BaseInputConnection(view, true)
            val editable = editableIc.editable!!
            val service = createAttachedService(editableIc)
            setField(
                service,
                "listAdapter",
                com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
            )
            setField(service, "isInputViewActive", true)
            setField(service, "isListening", true)
            setField(
                service,
                "currentInputBehavior",
                com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.DIRECT_COMMIT,
            )
            setField(service, "activeVoiceInputLanguage", "en-US")
            setField(
                service,
                "activeVoiceInputSettings",
                VoiceInputSettings(enabled = false, continuousListening = true),
            )
            @Suppress("UNCHECKED_CAST")
            val inputFlow = getField(service, "_inputString") as StateFlow<String>
            val collectorJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                inputFlow.collect { text -> if (text.isNotEmpty()) editableIc.setComposingText(text, 1) }
            }
            try {
                val recognitionListener = listener(service)
                recognitionListener.onReadyForSpeech(null)
                recognitionListener.onSegmentResults(results("hello world"))
                if (switchToComposing) {
                    setField(
                        service,
                        "currentInputBehavior",
                        com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.COMPOSING_TEXT,
                    )
                }
                android.text.Selection.setSelection(editable, 0, editable.length)
                recognitionListener.onSegmentResults(results(" next sentence"))
                assertEquals("switchToComposing=$switchToComposing", "next sentence", editable.toString())
            } finally {
                collectorJob.cancel()
            }
        }
    }

    @Test
    fun cancelVoiceInputDuringPartialAfterDirectToComposingSwitchRemovesLeadingSeparatorToo() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val cancelMethod = IMEService::class.java
            .getDeclaredMethod("cancelVoiceInput", Boolean::class.javaPrimitiveType, String::class.java)
            .apply { isAccessible = true }

        // 1. Exact repro in EditText: English direct "hello world" -> switch to Japanese -> partial " next" -> Cancel.
        run {
            val editText = android.widget.EditText(context)
            val editTextIc = editText.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!
            val service = createAttachedService(editTextIc)
            setField(
                service,
                "listAdapter",
                com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
            )
            setField(service, "isInputViewActive", true)
            setField(service, "isListening", true)
            setField(service, "qwertyEnglishDirectInputPreference", true)
            @Suppress("UNCHECKED_CAST")
            val modeFlow = getField(service, "_tenKeyQWERTYMode") as kotlinx.coroutines.flow.MutableStateFlow<com.kazumaproject.core.domain.state.TenKeyQWERTYMode>
            modeFlow.value = com.kazumaproject.core.domain.state.TenKeyQWERTYMode.TenKeyQWERTYRomaji
            setField(service, "currentInputModeForSession", com.kazumaproject.core.domain.state.InputMode.ModeEnglish)
            setField(service, "currentQwertyRomajiModeForSession", false)
            val refreshBehavior = IMEService::class.java
                .getDeclaredMethod("refreshBaselineInputBehaviorForCurrentKeyboard", String::class.java)
                .apply { isAccessible = true }
            refreshBehavior.invoke(service, "test english direct start")

            @Suppress("UNCHECKED_CAST")
            val inputFlow = getField(service, "_inputString") as StateFlow<String>
            val collectorJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                inputFlow.collect { text ->
                    if (text.isNotEmpty()) {
                        editTextIc.setComposingText(text, 1)
                    }
                }
            }
            try {
                setField(service, "activeVoiceInputLanguage", "en-CA")
                setField(service, "activeVoiceInputSettings", VoiceInputSettings(enabled = false, continuousListening = true))
                val recognitionListener = listener(service)
                recognitionListener.onReadyForSpeech(null)
                recognitionListener.onSegmentResults(results("hello world"))
                assertEquals("hello world", editText.text.toString())

                setField(service, "currentInputModeForSession", com.kazumaproject.core.domain.state.InputMode.ModeJapanese)
                setField(service, "currentQwertyRomajiModeForSession", true)
                refreshBehavior.invoke(service, "test switch to japanese")

                recognitionListener.onPartialResults(results(" next"))
                assertEquals("hello world next", editText.text.toString())

                cancelMethod.invoke(service, true, "voiceBarCancel")
                assertEquals("hello world", editText.text.toString())
                assertEquals("", input(service))
            } finally {
                collectorJob.cancel()
            }
        }

        // 2. Also verify cancel after finalized composing segment (no partial) removes both composing and leading space,
        //    and cancel after a subsequent utterance committed "next " does NOT delete the space after "next".
        run {
            val view = android.view.View(context)
            val editableIc = android.view.inputmethod.BaseInputConnection(view, true)
            val editable = editableIc.editable!!
            val service = createAttachedService(editableIc)
            setField(
                service,
                "listAdapter",
                com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
            )
            setField(service, "isInputViewActive", true)
            setField(service, "isListening", true)
            setField(
                service,
                "currentInputBehavior",
                com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.DIRECT_COMMIT,
            )
            setField(service, "activeVoiceInputLanguage", "en-US")
            setField(service, "activeVoiceInputSettings", VoiceInputSettings(enabled = false, continuousListening = true))
            @Suppress("UNCHECKED_CAST")
            val inputFlow = getField(service, "_inputString") as StateFlow<String>
            val collectorJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                inputFlow.collect { text -> if (text.isNotEmpty()) editableIc.setComposingText(text, 1) }
            }
            try {
                val recognitionListener = listener(service)
                recognitionListener.onReadyForSpeech(null)
                recognitionListener.onSegmentResults(results("hello world"))
                setField(
                    service,
                    "currentInputBehavior",
                    com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.COMPOSING_TEXT,
                )
                recognitionListener.onSegmentResults(results(" next sentence"))
                assertEquals("hello world next sentence", editable.toString())

                cancelMethod.invoke(service, true, "voiceBarCancel")
                assertEquals("hello world", editable.toString())
                assertEquals("", input(service))
            } finally {
                collectorJob.cancel()
            }
        }

        // 3. After a 3rd utterance commits "next ", cancelling the 3rd utterance discards only the 3rd utterance
        //    and does NOT delete the space committed after "next".
        run {
            val editText = android.widget.EditText(context)
            val editTextIc = editText.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!
            val service = createAttachedService(editTextIc)
            setField(
                service,
                "listAdapter",
                com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
            )
            setField(service, "isInputViewActive", true)
            setField(service, "isListening", true)
            setField(
                service,
                "currentInputBehavior",
                com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.DIRECT_COMMIT,
            )
            setField(service, "activeVoiceInputLanguage", "en-US")
            setField(service, "activeVoiceInputSettings", VoiceInputSettings(enabled = false, continuousListening = true))
            @Suppress("UNCHECKED_CAST")
            val inputFlow = getField(service, "_inputString") as StateFlow<String>
            val collectorJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                inputFlow.collect { text -> if (text.isNotEmpty()) editTextIc.setComposingText(text, 1) }
            }
            try {
                val recognitionListener = listener(service)
                recognitionListener.onReadyForSpeech(null)
                recognitionListener.onSegmentResults(results("hello world"))
                setField(
                    service,
                    "currentInputBehavior",
                    com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.COMPOSING_TEXT,
                )
                recognitionListener.onPartialResults(results(" next"))
                recognitionListener.onSegmentResults(results(" next"))
                // Utterance 3 starts -> commits "next " and composes "third".
                recognitionListener.onPartialResults(results(" third"))
                assertEquals("hello world next third", editText.text.toString())

                cancelMethod.invoke(service, true, "voiceBarCancel")
                assertEquals("hello world next ", editText.text.toString())
                assertEquals("", input(service))
            } finally {
                collectorJob.cancel()
            }
        }
    }

    @Test
    fun cancelDuringStoppingPhaseAfterGracefulStopRemovesLeadingSeparatorToo() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val stopMethod = IMEService::class.java
            .getDeclaredMethod("stopSystemVoiceInputGracefully")
            .apply { isAccessible = true }
        val cancelMethod = IMEService::class.java
            .getDeclaredMethod("cancelVoiceInput", Boolean::class.javaPrimitiveType, String::class.java)
            .apply { isAccessible = true }
        val ensureControllerMethod = IMEService::class.java
            .getDeclaredMethod("ensureSystemVoiceSessionController")
            .apply { isAccessible = true }

        // Test both:
        //  (a) Stop -> STOPPING ("認識を完了中…") -> Cancel while partial is still active -> "hello world"
        //  (b) Stop -> STOPPING -> final onSegmentResults arrives during STOPPING -> Cancel -> "hello world"
        //  (c) Japanese COMMA separator: Stop -> STOPPING -> Cancel -> "おはよう" (no trailing "、")
        data class StopCancelCase(
            val label: String,
            val language: String,
            val settings: VoiceInputSettings,
            val firstSegment: String,
            val partialText: String,
            val finalDuringStopping: String?,
            val expectedAfterPartial: String,
            val expectedAfterCancel: String,
        )
        val cases = listOf(
            StopCancelCase(
                label = "en-partial-stop-cancel",
                language = "en-CA",
                settings = VoiceInputSettings(enabled = false, continuousListening = true),
                firstSegment = "hello world",
                partialText = " next",
                finalDuringStopping = null,
                expectedAfterPartial = "hello world next",
                expectedAfterCancel = "hello world",
            ),
            StopCancelCase(
                label = "en-partial-stop-final-cancel",
                language = "en-CA",
                settings = VoiceInputSettings(enabled = false, continuousListening = true),
                firstSegment = "hello world",
                partialText = " next",
                finalDuringStopping = " next sentence",
                expectedAfterPartial = "hello world next",
                expectedAfterCancel = "hello world",
            ),
            StopCancelCase(
                label = "ja-comma-partial-stop-cancel",
                language = "ja-JP",
                settings = VoiceInputSettings(
                    enabled = true,
                    replacement = VoiceInputSpaceReplacement.COMMA,
                    continuousListening = true,
                ),
                firstSegment = "おはよう",
                partialText = " 次の",
                finalDuringStopping = null,
                expectedAfterPartial = "おはよう、次の",
                expectedAfterCancel = "おはよう",
            ),
        )

        for (case in cases) {
            val editText = android.widget.EditText(context)
            val editTextIc = editText.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!
            val service = createAttachedService(editTextIc)
            setField(
                service,
                "listAdapter",
                com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
            )
            setField(service, "isInputViewActive", true)
            setField(
                service,
                "currentInputBehavior",
                com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.DIRECT_COMMIT,
            )
            setField(service, "activeVoiceInputLanguage", case.language)
            setField(service, "activeVoiceInputSettings", case.settings)

            val fakeRecognizer = org.mockito.Mockito.mock(SpeechRecognizer::class.java)
            var capturedListener: RecognitionListener? = null
            org.mockito.Mockito.doAnswer { inv ->
                capturedListener = inv.arguments[0] as RecognitionListener
                Unit
            }.`when`(fakeRecognizer).setRecognitionListener(org.mockito.Mockito.any())
            setField(service, "speechRecognizer", fakeRecognizer)

            val controller = ensureControllerMethod.invoke(service) as SystemVoiceInputSessionController
            assertTrue(controller.start(case.language, case.settings))
            setField(service, "voiceRecognitionSessionId", controller.sessionId)
            val recognitionListener = capturedListener!!

            @Suppress("UNCHECKED_CAST")
            val inputFlow = getField(service, "_inputString") as StateFlow<String>
            val collectorJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                inputFlow.collect { text -> if (text.isNotEmpty()) editTextIc.setComposingText(text, 1) }
            }
            try {
                recognitionListener.onReadyForSpeech(null)
                recognitionListener.onSegmentResults(results(case.firstSegment))
                assertEquals(case.label, case.firstSegment, editText.text.toString())

                // Switch to composing mode and receive partial (moves phase SEGMENT_PAUSED -> LISTENING).
                setField(
                    service,
                    "currentInputBehavior",
                    com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.COMPOSING_TEXT,
                )
                recognitionListener.onPartialResults(results(case.partialText))
                assertEquals(case.label, SystemVoiceInputPhase.LISTENING, controller.uiState.phase)
                assertEquals(case.label, case.expectedAfterPartial, editText.text.toString())

                // Press Stop -> transitions LISTENING -> STOPPING ("認識を完了中…").
                stopMethod.invoke(service)
                assertEquals(case.label, SystemVoiceInputPhase.STOPPING, controller.uiState.phase)
                assertTrue(case.label, controller.isActive)

                if (case.finalDuringStopping != null) {
                    recognitionListener.onSegmentResults(results(case.finalDuringStopping))
                    assertEquals(case.label, SystemVoiceInputPhase.STOPPING, controller.uiState.phase)
                }

                // Press Cancel ("×") while still in STOPPING -> must remove both composing text and leading separator.
                cancelMethod.invoke(service, true, "voiceBarCancelDuringStopping")
                assertEquals(case.label, SystemVoiceInputPhase.IDLE, controller.uiState.phase)
                assertEquals(case.label, case.expectedAfterCancel, editText.text.toString())
                assertEquals(case.label, "", input(service))
            } finally {
                collectorJob.cancel()
            }
        }
    }

    @Test
    fun shouldEmitDirectSegmentSeparatorDoesNotSuppressWhenExtractedStartOffsetIsUnknown() {
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = ""
            override fun getSelectedText(flags: Int): CharSequence? = null
            override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = ""
            override fun getExtractedText(
                request: android.view.inputmethod.ExtractedTextRequest?,
                flags: Int,
            ): android.view.inputmethod.ExtractedText = android.view.inputmethod.ExtractedText().apply {
                text = "hello"
                startOffset = -1
                selectionStart = 0
                selectionEnd = 0
            }
        }
        val service = createAttachedService(fakeIc)
        val method = IMEService::class.java.getDeclaredMethod(
            "shouldEmitDirectSegmentSeparator",
            String::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        val result = method.invoke(service, " ", "") as Boolean
        assertTrue("Unknown startOffset=-1 must not be treated as offset 0", result)
    }

    @Test
    fun languageToggleWhileListeningDestroysRecognizerDelaysRestartAndCancelsCleanlyOnHide() {
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.init(themedCtx)
        val grantedPerm = org.robolectric.Shadows.shadowOf(
            themedCtx.applicationContext as android.app.Application,
        )
        grantedPerm.grantPermissions(android.Manifest.permission.RECORD_AUDIO)

        val editText = android.widget.EditText(themedCtx)
        val editTextIc = editText.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!
        val service = createAttachedService(editTextIc)
        val mainBinding = com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding.inflate(
            android.view.LayoutInflater.from(themedCtx),
        )
        setField(service, "mainLayoutBinding", mainBinding)
        setField(service, "isInputViewActive", true)
        setField(service, "voiceKeyboardLanguage", "ja-JP")

        @Suppress("UNCHECKED_CAST")
        val modeFlow = getField(service, "_tenKeyQWERTYMode") as kotlinx.coroutines.flow.MutableStateFlow<com.kazumaproject.core.domain.state.TenKeyQWERTYMode>
        modeFlow.value = com.kazumaproject.core.domain.state.TenKeyQWERTYMode.Voice

        val firstRecognizer = org.mockito.Mockito.mock(SpeechRecognizer::class.java)
        var capturedListener: RecognitionListener? = null
        org.mockito.Mockito.doAnswer { inv ->
            capturedListener = inv.arguments[0] as RecognitionListener
            Unit
        }.`when`(firstRecognizer).setRecognitionListener(org.mockito.Mockito.any())
        setField(service, "speechRecognizer", firstRecognizer)

        val ensureControllerMethod = IMEService::class.java
            .getDeclaredMethod("ensureSystemVoiceSessionController")
            .apply { isAccessible = true }
        val controller = ensureControllerMethod.invoke(service) as SystemVoiceInputSessionController
        assertTrue(controller.start("ja-JP", VoiceInputSettings(continuousListening = true)))
        setField(service, "voiceRecognitionSessionId", controller.sessionId)
        capturedListener!!.onReadyForSpeech(null)
        assertEquals(SystemVoiceInputPhase.LISTENING, controller.uiState.phase)

        val voiceView = VoiceKeyboardView(themedCtx)
        IMEService::class.java
            .getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
            .apply { isAccessible = true }
            .invoke(service, voiceView)

        // 1. Toggle language while actively listening:
        //    - Old SpeechRecognizer MUST be cancelled and destroyed immediately
        //    - service.speechRecognizer MUST be cleared to null (no stale reference leak)
        //    - startListening MUST NOT run synchronously on the same frame
        //    - Controller enters PREPARING for the cooldown window
        voiceView.listener!!.onLanguageToggleClick()
        org.mockito.Mockito.verify(firstRecognizer, org.mockito.Mockito.times(1)).cancel()
        org.mockito.Mockito.verify(firstRecognizer, org.mockito.Mockito.times(1)).destroy()
        org.mockito.Mockito.verify(firstRecognizer, org.mockito.Mockito.times(1)).startListening(org.mockito.Mockito.any())
        org.junit.Assert.assertNull(getField(service, "speechRecognizer"))
        assertEquals("en-US", getField(service, "voiceKeyboardLanguage"))
        assertEquals(SystemVoiceInputPhase.PREPARING, controller.uiState.phase)

        // 2. Cancelling / hiding input view during the 250ms cooldown MUST cancel the pending
        //    restart timer cleanly and leave speechRecognizer == null with phase == IDLE.
        val cancelMethod = IMEService::class.java
            .getDeclaredMethod("cancelVoiceInput", Boolean::class.javaPrimitiveType, String::class.java)
            .apply { isAccessible = true }
        cancelMethod.invoke(service, false, "testHideDuringCooldown")
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(SystemVoiceInputSessionController.LANGUAGE_SWITCH_RESTART_DELAY_MS + 100L, java.util.concurrent.TimeUnit.MILLISECONDS)

        assertEquals(SystemVoiceInputPhase.IDLE, controller.uiState.phase)
        assertFalse(controller.isActive)
        org.junit.Assert.assertNull(getField(service, "speechRecognizer"))
    }

    @Test
    fun aiVoiceInputControllerUpdateLanguageTakesEffectDuringRecording() {
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        val manager = org.mockito.Mockito.mock(AiVoiceInputManager::class.java)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val controller = AiVoiceInputController(
            context = themedCtx,
            scope = scope,
            manager = manager,
            sessionId = { 1L },
            onResult = { _, _, _ -> },
            onBusy = {},
            onMessage = {},
        )
        val recordingField = AiVoiceInputController::class.java.getDeclaredField("recording").apply { isAccessible = true }
        val activeLangField = AiVoiceInputController::class.java.getDeclaredField("activeLanguage").apply { isAccessible = true }

        // While idle, updateLanguage must not mutate activeLanguage.
        activeLangField.set(controller, "ja-JP")
        recordingField.setBoolean(controller, false)
        controller.updateLanguage("en-US")
        assertEquals("ja-JP", activeLangField.get(controller))

        // While actively recording, updateLanguage updates the target language in place.
        recordingField.setBoolean(controller, true)
        controller.updateLanguage("en-US")
        assertEquals("en-US", activeLangField.get(controller))
        val badge = org.robolectric.util.ReflectionHelpers.getField<android.widget.TextView>(controller, "languageBadge")
        assertEquals("EN", badge.text.toString())
        controller.updateLanguage("ko-KR")
        assertEquals("한국어", badge.text.toString())

        controller.destroy()
        assertFalse(recordingField.getBoolean(controller))
    }

    @Test
    fun languageToggleDuringStoppingPhaseDoesNotRestartVoiceSession() {
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.init(themedCtx)
        val grantedPerm = org.robolectric.Shadows.shadowOf(
            themedCtx.applicationContext as android.app.Application,
        )
        grantedPerm.grantPermissions(android.Manifest.permission.RECORD_AUDIO)

        val editText = android.widget.EditText(themedCtx)
        val editTextIc = editText.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!
        val service = createAttachedService(editTextIc)
        val mainBinding = com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding.inflate(
            android.view.LayoutInflater.from(themedCtx),
        )
        setField(service, "mainLayoutBinding", mainBinding)
        setField(service, "isInputViewActive", true)
        setField(service, "voiceKeyboardLanguage", "ja-JP")

        @Suppress("UNCHECKED_CAST")
        val modeFlow = getField(service, "_tenKeyQWERTYMode") as kotlinx.coroutines.flow.MutableStateFlow<com.kazumaproject.core.domain.state.TenKeyQWERTYMode>
        modeFlow.value = com.kazumaproject.core.domain.state.TenKeyQWERTYMode.Voice

        val recognizer = org.mockito.Mockito.mock(SpeechRecognizer::class.java)
        var capturedListener: RecognitionListener? = null
        org.mockito.Mockito.doAnswer { inv ->
            capturedListener = inv.arguments[0] as RecognitionListener
            Unit
        }.`when`(recognizer).setRecognitionListener(org.mockito.Mockito.any())
        setField(service, "speechRecognizer", recognizer)

        val ensureControllerMethod = IMEService::class.java
            .getDeclaredMethod("ensureSystemVoiceSessionController")
            .apply { isAccessible = true }
        val controller = ensureControllerMethod.invoke(service) as SystemVoiceInputSessionController
        assertTrue(controller.start("ja-JP", VoiceInputSettings(continuousListening = true)))
        setField(service, "voiceRecognitionSessionId", controller.sessionId)
        capturedListener!!.onReadyForSpeech(null)
        assertEquals(SystemVoiceInputPhase.LISTENING, controller.uiState.phase)

        val stopGracefullyMethod = IMEService::class.java
            .getDeclaredMethod("stopSystemVoiceInputGracefully")
            .apply { isAccessible = true }
        stopGracefullyMethod.invoke(service)
        assertEquals(SystemVoiceInputPhase.STOPPING, controller.uiState.phase)

        val voiceView = VoiceKeyboardView(themedCtx)
        IMEService::class.java
            .getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
            .apply { isAccessible = true }
            .invoke(service, voiceView)

        voiceView.listener!!.onLanguageToggleClick()
        assertEquals("en-US", getField(service, "voiceKeyboardLanguage"))
        assertEquals(SystemVoiceInputPhase.STOPPING, controller.uiState.phase)
        org.mockito.Mockito.verify(recognizer, org.mockito.Mockito.times(1)).startListening(org.mockito.Mockito.any())
        org.mockito.Mockito.verify(recognizer, org.mockito.Mockito.never()).cancel()
        org.mockito.Mockito.verify(recognizer, org.mockito.Mockito.never()).destroy()
    }

    @Test
    fun destroySpeechRecognizerReleasesReferenceAndStopsPendingRestart() {
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.init(themedCtx)
        val editText = android.widget.EditText(themedCtx)
        val editTextIc = editText.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!
        val service = createAttachedService(editTextIc)
        setField(service, "isInputViewActive", true)

        val recognizer = org.mockito.Mockito.mock(SpeechRecognizer::class.java)
        setField(service, "speechRecognizer", recognizer)

        val ensureControllerMethod = IMEService::class.java
            .getDeclaredMethod("ensureSystemVoiceSessionController")
            .apply { isAccessible = true }
        val controller = ensureControllerMethod.invoke(service) as SystemVoiceInputSessionController
        assertTrue(controller.start("ja-JP", VoiceInputSettings(continuousListening = true)))
        assertTrue(controller.restartForLanguageChange("en-US", VoiceInputSettings(continuousListening = true)))
        assertEquals(SystemVoiceInputPhase.PREPARING, controller.uiState.phase)
        org.junit.Assert.assertNull(getField(service, "speechRecognizer"))

        // Attach another recognizer reference and invoke the onDestroy cleanup sequence.
        val lateRecognizer = org.mockito.Mockito.mock(SpeechRecognizer::class.java)
        setField(service, "speechRecognizer", lateRecognizer)
        val destroyMethod = IMEService::class.java
            .getDeclaredMethod("destroySpeechRecognizer", String::class.java)
            .apply { isAccessible = true }
        controller.cancel(reason = "actionInDestroy")
        destroyMethod.invoke(service, "onDestroy")

        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(SystemVoiceInputSessionController.LANGUAGE_SWITCH_RESTART_DELAY_MS + 250L, java.util.concurrent.TimeUnit.MILLISECONDS)

        org.mockito.Mockito.verify(recognizer, org.mockito.Mockito.times(1)).destroy()
        org.mockito.Mockito.verify(lateRecognizer, org.mockito.Mockito.times(1)).destroy()
        org.junit.Assert.assertNull(getField(service, "speechRecognizer"))
        assertEquals(SystemVoiceInputPhase.IDLE, controller.uiState.phase)
        assertFalse(controller.isActive)
    }

    @Test
    fun resolveVoiceInputLanguage_usesConfiguredEnglishOrFixedModeAndRemovesHardcodedEnCa() {
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        val appPref = com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
        appPref.init(themedCtx)
        try {
            val editText = android.widget.EditText(themedCtx)
            val editTextIc = editText.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!
            val service = createAttachedService(editTextIc)
            val binding = com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding.inflate(
                android.view.LayoutInflater.from(themedCtx),
            )
            val resolveMethod = IMEService::class.java
                .getDeclaredMethod(
                    "resolveVoiceInputLanguage",
                    com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding::class.java,
                )
                .apply { isAccessible = true }

            @Suppress("UNCHECKED_CAST")
            val modeFlow = getField(service, "_tenKeyQWERTYMode") as kotlinx.coroutines.flow.MutableStateFlow<com.kazumaproject.core.domain.state.TenKeyQWERTYMode>

            // Default FOLLOW_KEYBOARD_MODE on English QWERTY -> en-US (no longer hardcoded en-CA).
            appPref.voice_input_language_mode = VoiceInputLanguageMode.FOLLOW_KEYBOARD_MODE.preferenceValue
            appPref.voice_input_quick_languages = "ja-JP,en-US"
            setField(service, "voiceKeyboardLanguage", "ja-JP")
            modeFlow.value = com.kazumaproject.core.domain.state.TenKeyQWERTYMode.TenKeyQWERTY
            assertEquals("en-US", resolveMethod.invoke(service, binding))

            // If user configured en-GB in quick languages, follow keyboard mode picks en-GB.
            appPref.voice_input_quick_languages = "ja-JP,en-GB"
            assertEquals("en-GB", resolveMethod.invoke(service, binding))

            // FIXED_VOICE_LANGUAGE overrides keyboard mode completely.
            appPref.voice_input_language_mode = VoiceInputLanguageMode.FIXED_VOICE_LANGUAGE.preferenceValue
            setField(service, "voiceKeyboardLanguage", "ko-KR")
            modeFlow.value = com.kazumaproject.core.domain.state.TenKeyQWERTYMode.TenKeyQWERTY
            assertEquals("ko-KR", resolveMethod.invoke(service, binding))

            // Dedicated Voice keyboard selection persists to AppPreference.
            modeFlow.value = com.kazumaproject.core.domain.state.TenKeyQWERTYMode.Voice
            val voiceView = VoiceKeyboardView(themedCtx)
            IMEService::class.java
                .getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
                .apply { isAccessible = true }
                .invoke(service, voiceView)
            voiceView.listener!!.onLanguageSelected("fr-FR")
            assertEquals("fr-FR", getField(service, "voiceKeyboardLanguage"))
            assertEquals("fr-FR", appPref.voice_input_language)
        } finally {
            appPref.voice_input_language = VoiceInputLanguage.DEFAULT_TAG
            appPref.voice_input_quick_languages = VoiceInputLanguage.DEFAULT_QUICK_TAGS_RAW
            appPref.voice_input_language_mode = VoiceInputLanguageMode.FOLLOW_KEYBOARD_MODE.preferenceValue
            appPref.voice_input_show_language_selector = true
        }
    }

    @Test
    fun statusBarLanguageSelection_persistsOnlyInVoiceOrFixedModeAndRestartsSafely() {
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        val appPref = com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
        appPref.init(themedCtx)
        try {
            val editText = android.widget.EditText(themedCtx)
            val editTextIc = editText.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!
            val service = createAttachedService(editTextIc)
            val binding = com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding.inflate(
                android.view.LayoutInflater.from(themedCtx),
            )
            setField(service, "mainLayoutBinding", binding)
            setField(service, "isInputViewActive", true)
            setField(service, "voiceKeyboardLanguage", "ja-JP")
            setField(service, "activeVoiceInputLanguage", "ja-JP")
            appPref.voice_input_language = "ja-JP"
            appPref.voice_input_language_mode = VoiceInputLanguageMode.FOLLOW_KEYBOARD_MODE.preferenceValue

            @Suppress("UNCHECKED_CAST")
            val modeFlow = getField(service, "_tenKeyQWERTYMode") as kotlinx.coroutines.flow.MutableStateFlow<com.kazumaproject.core.domain.state.TenKeyQWERTYMode>
            modeFlow.value = com.kazumaproject.core.domain.state.TenKeyQWERTYMode.Default

            val statusController = IMEService::class.java
                .getDeclaredMethod("ensureVoiceInputStatusViewController")
                .apply { isAccessible = true }
                .invoke(service) as VoiceInputStatusViewController
            val onSelectedField = VoiceInputStatusViewController::class.java
                .getDeclaredField("onLanguageSelected")
                .apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val onSelected = onSelectedField.get(statusController) as (String) -> Unit

            // FOLLOW_KEYBOARD_MODE on normal keyboard switches activeVoiceInputLanguage without overwriting persisted voiceKeyboardLanguage.
            onSelected("es-ES")
            assertEquals("es-ES", getField(service, "activeVoiceInputLanguage"))
            assertEquals("ja-JP", appPref.voice_input_language)

            // FIXED_VOICE_LANGUAGE persists the selection to AppPreference.
            appPref.voice_input_language_mode = VoiceInputLanguageMode.FIXED_VOICE_LANGUAGE.preferenceValue
            onSelected("ko-KR")
            assertEquals("ko-KR", getField(service, "activeVoiceInputLanguage"))
            assertEquals("ko-KR", getField(service, "voiceKeyboardLanguage"))
            assertEquals("ko-KR", appPref.voice_input_language)
        } finally {
            appPref.voice_input_language = VoiceInputLanguage.DEFAULT_TAG
            appPref.voice_input_quick_languages = VoiceInputLanguage.DEFAULT_QUICK_TAGS_RAW
            appPref.voice_input_language_mode = VoiceInputLanguageMode.FOLLOW_KEYBOARD_MODE.preferenceValue
            appPref.voice_input_show_language_selector = true
        }
    }

    @Test
    fun selectingAlreadyActiveLanguageWhileListening_doesNotRestartOrDestroyRecognizer() {
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        val appPref = com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
        appPref.init(themedCtx)
        try {
            val editText = android.widget.EditText(themedCtx)
            val editTextIc = editText.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!
            val service = createAttachedService(editTextIc)
            val binding = com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding.inflate(
                android.view.LayoutInflater.from(themedCtx),
            )
            setField(service, "mainLayoutBinding", binding)
            setField(service, "isInputViewActive", true)
            setField(service, "voiceKeyboardLanguage", "ja-JP")
            setField(service, "activeVoiceInputLanguage", "ja-JP")
            appPref.voice_input_language = "ja-JP"

            var capturedListener: RecognitionListener? = null
            val recognizer = org.mockito.Mockito.mock(SpeechRecognizer::class.java)
            org.mockito.Mockito.doAnswer { inv ->
                capturedListener = inv.arguments[0] as RecognitionListener
                Unit
            }.`when`(recognizer).setRecognitionListener(org.mockito.Mockito.any())
            setField(service, "speechRecognizer", recognizer)

            val controller = IMEService::class.java
                .getDeclaredMethod("ensureSystemVoiceSessionController")
                .apply { isAccessible = true }
                .invoke(service) as SystemVoiceInputSessionController
            assertTrue(controller.start("ja-JP", VoiceInputSettings(continuousListening = true)))
            capturedListener!!.onReadyForSpeech(null)
            assertEquals(SystemVoiceInputPhase.LISTENING, controller.uiState.phase)

            val voiceView = VoiceKeyboardView(themedCtx)
            IMEService::class.java
                .getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
                .apply { isAccessible = true }
                .invoke(service, voiceView)

            voiceView.listener!!.onLanguageSelected("ja-JP")
            assertEquals(SystemVoiceInputPhase.LISTENING, controller.uiState.phase)
            org.mockito.Mockito.verify(recognizer, org.mockito.Mockito.times(1)).startListening(org.mockito.Mockito.any())
            org.mockito.Mockito.verify(recognizer, org.mockito.Mockito.never()).cancel()
            org.mockito.Mockito.verify(recognizer, org.mockito.Mockito.never()).destroy()
        } finally {
            appPref.voice_input_language = VoiceInputLanguage.DEFAULT_TAG
        }
    }

    @Test
    fun resolveVoiceInputLanguageHonorsExplicitKeyTypeOnCustomKeyboard() {
        val fakeIc = android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        )
        val service = createAttachedService(fakeIc)
        val mainView = org.mockito.Mockito.mock(com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding::class.java)
        @Suppress("UNCHECKED_CAST")
        val qwertyMode = getField(service, "_tenKeyQWERTYMode") as kotlinx.coroutines.flow.MutableStateFlow<com.kazumaproject.core.domain.state.TenKeyQWERTYMode>
        qwertyMode.value = com.kazumaproject.core.domain.state.TenKeyQWERTYMode.Custom
        val resolveMethod = IMEService::class.java.getDeclaredMethod(
            "resolveVoiceInputLanguage",
            com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding::class.java,
            com.kazumaproject.custom_keyboard.data.VoiceInputType::class.java,
        ).apply { isAccessible = true }

        assertEquals(
            "ja-JP",
            resolveMethod.invoke(service, mainView, com.kazumaproject.custom_keyboard.data.VoiceInputType.JAPANESE)
        )
        assertEquals(
            "en-US",
            resolveMethod.invoke(service, mainView, com.kazumaproject.custom_keyboard.data.VoiceInputType.ENGLISH)
        )
        assertEquals(
            "ja-JP",
            resolveMethod.invoke(service, mainView, com.kazumaproject.custom_keyboard.data.VoiceInputType.AUTO)
        )

        val prefs = com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
        val previousMode = prefs.voice_input_language_mode
        try {
            prefs.voice_input_language_mode = VoiceInputLanguageMode.FIXED_VOICE_LANGUAGE.preferenceValue
            setField(service, "voiceKeyboardLanguage", "ko-KR")
            val type = com.kazumaproject.custom_keyboard.data.VoiceInputType.ENGLISH
            assertEquals("en-US", resolveMethod.invoke(service, mainView, type))
            assertEquals("ko-KR", resolveMethod.invoke(service, mainView, com.kazumaproject.custom_keyboard.data.VoiceInputType.AUTO))
        } finally {
            prefs.voice_input_language_mode = previousMode
        }
    }

    @Test
    fun startVoiceInputSwitchesOrStopsBasedOnPreferenceWhenSystemListening() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        val fakeIc = android.view.inputmethod.BaseInputConnection(android.view.View(app), false)
        val service = createAttachedService(fakeIc)
        val mainView = org.mockito.Mockito.mock(com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding::class.java)
        val startedLanguages = mutableListOf<String>()
        var cancelCount = 0
        var stopCount = 0
        lateinit var listener: RecognitionListener

        val pending = mutableListOf<Pair<Long, () -> Unit>>()
        val controller = SystemVoiceInputSessionController(
            scheduleDelayed = { delay, action ->
                val task = delay to action
                pending += task
                val cancel: () -> Unit = { pending.remove(task) }
                cancel
            },
            startRecognizerListening = { intent, current ->
                listener = current
                startedLanguages += intent.getStringExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE).orEmpty()
            },
            stopRecognizerListening = { stopCount += 1 },
            cancelRecognizer = { cancelCount += 1 },
            isInputViewActive = { true },
            canAutoRestart = { true },
            onStateChanged = {},
            onPartialText = {},
            onCommitPendingSegment = { _, _ -> },
            onSegmentFinalized = { _, _, _, _ -> false },
            onErrorMessage = {},
            onListeningFlagChanged = { listening -> setField(service, "isListening", listening) },
        )
        setField(service, "systemVoiceInputSessionController", controller)
        setField(service, "speechRecognizer", org.mockito.Mockito.mock(SpeechRecognizer::class.java))
        val startMethod = IMEService::class.java.getDeclaredMethod(
            "startVoiceInput",
            com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding::class.java,
            com.kazumaproject.custom_keyboard.data.VoiceInputType::class.java,
        ).apply { isAccessible = true }

        try {
            // Start listening in Japanese
            com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.voice_input_switch_language_on_key_press = true
            startMethod.invoke(service, mainView, com.kazumaproject.custom_keyboard.data.VoiceInputType.JAPANESE)
            assertEquals(listOf("ja-JP"), startedLanguages)
            assertEquals("ja-JP", controller.uiState.activeLanguage)

            // The selected language changes now, while recognizer startup waits for teardown.
            startMethod.invoke(service, mainView, com.kazumaproject.custom_keyboard.data.VoiceInputType.ENGLISH)
            assertEquals(listOf("ja-JP"), startedLanguages)
            assertEquals("en-US", controller.activeLanguage)
            assertEquals("en-US", controller.uiState.activeLanguage)
            assertEquals(1, cancelCount)
            assertEquals(SystemVoiceInputSessionController.LANGUAGE_SWITCH_RESTART_DELAY_MS, pending.single().first)
            pending.removeAt(0).second()
            assertEquals(listOf("ja-JP", "en-US"), startedLanguages)
            listener.onReadyForSpeech(null)

            // Pressing ENGLISH again (same language) stops without restarting
            val startsBeforeSameLang = startedLanguages.size
            startMethod.invoke(service, mainView, com.kazumaproject.custom_keyboard.data.VoiceInputType.ENGLISH)
            assertEquals(startsBeforeSameLang, startedLanguages.size)
            assertEquals(1, stopCount)
            assertEquals(SystemVoiceInputPhase.STOPPING, controller.uiState.phase)
            listener.onError(SpeechRecognizer.ERROR_NO_MATCH)
            assertFalse(controller.isActive)

            // With setting OFF, pressing JAPANESE while listening in ENGLISH stops instead of switching
            com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.voice_input_switch_language_on_key_press = false
            startMethod.invoke(service, mainView, com.kazumaproject.custom_keyboard.data.VoiceInputType.ENGLISH)
            assertTrue(controller.isActive)
            val startsBeforeDisabledSwitch = startedLanguages.size
            startMethod.invoke(service, mainView, com.kazumaproject.custom_keyboard.data.VoiceInputType.JAPANESE)
            assertEquals(startsBeforeDisabledSwitch, startedLanguages.size)
            assertFalse(controller.isActive)
            assertTrue(pending.isEmpty())
            assertEquals(1, stopCount)
        } finally {
            com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.voice_input_switch_language_on_key_press = true
        }
    }

    @Test
    fun startVoiceInputSwitchesOrStopsInAiModeWhenGemmaAvailable() {
        if (!com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig.hasGemma) return
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val fakeIc = android.view.inputmethod.BaseInputConnection(android.view.View(app), false)
        val service = createAttachedService(fakeIc)
        val mainView = org.mockito.Mockito.mock(com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding::class.java)
        val aiController = org.mockito.Mockito.mock(AiVoiceInputController::class.java)
        val gemmaManager = org.mockito.Mockito.mock(com.kazumaproject.markdownhelperkeyboard.gemma.GemmaTranslationManager::class.java)
        org.mockito.Mockito.`when`(aiController.isActive).thenReturn(true)
        setField(service, "aiVoiceInputController", aiController)
        setField(service, "gemmaTranslationManager", gemmaManager)
        setField(service, "activeVoiceInputLanguage", "ja-JP")
        com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.voice_input_engine = "ai"

        val startMethod = IMEService::class.java.getDeclaredMethod(
            "startVoiceInput",
            com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding::class.java,
            com.kazumaproject.custom_keyboard.data.VoiceInputType::class.java,
        ).apply { isAccessible = true }

        try {
            // Default ON: pressing ENGLISH cancels current AI recording and restarts in en-US
            com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.voice_input_switch_language_on_key_press = true
            startMethod.invoke(service, mainView, com.kazumaproject.custom_keyboard.data.VoiceInputType.ENGLISH)
            org.mockito.Mockito.verify(aiController).cancel()
            assertEquals("en-US", getField(service, "activeVoiceInputLanguage"))

            // OFF: pressing JAPANESE delegates to controller.start() to stop without calling cancel()
            org.mockito.Mockito.clearInvocations(aiController)
            com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.voice_input_switch_language_on_key_press = false
            startMethod.invoke(service, mainView, com.kazumaproject.custom_keyboard.data.VoiceInputType.JAPANESE)
            org.mockito.Mockito.verify(aiController, org.mockito.Mockito.never()).cancel()
            org.mockito.Mockito.verify(aiController).start(
                com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.voice_input_settings,
                "ja-JP",
            )
        } finally {
            com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.voice_input_engine = "system"
            com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.voice_input_switch_language_on_key_press = true
        }
    }

    @Test
    fun isJapaneseModeForKanjiSurfaceConversionRespectsEnglishVoiceSessionLanguage() {
        val fakeIc = android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        )
        val service = createAttachedService(fakeIc)
        setField(service, "currentInputModeForSession", com.kazumaproject.core.domain.state.InputMode.ModeJapanese)
        val enSession = VoiceCandidateSession(
            generationToken = 1L,
            surfaceText = "hello",
            nBestTexts = listOf("hello"),
            language = "en-US",
            estimatedReading = null,
            readingConversionCompleted = true,
        )
        setField(service, "activeVoiceCandidateSession", enSession)

        val method = IMEService::class.java.getDeclaredMethod("isJapaneseModeForKanjiSurfaceConversion")
            .apply { isAccessible = true }
        assertFalse(method.invoke(service) as Boolean)
    }

    @Test
    fun languageSwitchRejectsStaleCallbacksAndPreservesTailAtomically() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        val committed = mutableListOf<String>()
        val fakeIc = object : android.view.inputmethod.BaseInputConnection(android.view.View(app), false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.add(text?.toString().orEmpty())
                return true
            }
        }
        val service = createAttachedService(fakeIc)
        val mainView = org.mockito.Mockito.mock(com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding::class.java)
        val listeners = mutableListOf<RecognitionListener>()
        val pending = mutableListOf<Pair<Long, () -> Unit>>()
        val controller = SystemVoiceInputSessionController(
            scheduleDelayed = { delay, action ->
                val task = delay to action
                pending += task
                val cancel: () -> Unit = { pending.remove(task) }
                cancel
            },
            startRecognizerListening = { _, listener -> listeners += listener },
            stopRecognizerListening = {},
            cancelRecognizer = {},
            isInputViewActive = { true },
            canAutoRestart = { true },
            onStateChanged = {},
            onPartialText = { text ->
                IMEService::class.java.getDeclaredMethod("updateVoicePartialText", String::class.java)
                    .apply { isAccessible = true }
                    .invoke(service, text)
            },
            onCommitPendingSegment = { _, _ -> },
            onSegmentFinalized = { _, _, _, _ -> false },
            onErrorMessage = {},
            onListeningFlagChanged = { listening -> setField(service, "isListening", listening) },
        )
        setField(service, "systemVoiceInputSessionController", controller)
        setField(service, "speechRecognizer", org.mockito.Mockito.mock(SpeechRecognizer::class.java))
        val startMethod = IMEService::class.java.getDeclaredMethod(
            "startVoiceInput",
            com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding::class.java,
            com.kazumaproject.custom_keyboard.data.VoiceInputType::class.java,
        ).apply { isAccessible = true }

        try {
            com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.voice_input_switch_language_on_key_press = true
            startMethod.invoke(service, mainView, com.kazumaproject.custom_keyboard.data.VoiceInputType.JAPANESE)
            val jaListener = listeners.last()
            // Simulate active composing text with remaining tail before switching language
            @Suppress("UNCHECKED_CAST")
            val preeditState = getField(service, "preeditState") as com.kazumaproject.markdownhelperkeyboard.ime_service.state.PreeditCompositionState
            preeditState.transition(nextInput = "かき", nextTail = "くけ")
            startMethod.invoke(service, mainView, com.kazumaproject.custom_keyboard.data.VoiceInputType.ENGLISH)
            assertEquals(1, listeners.size)
            assertEquals(SystemVoiceInputSessionController.LANGUAGE_SWITCH_RESTART_DELAY_MS, pending.single().first)
            pending.removeAt(0).second()
            assertEquals(2, listeners.size)
            val enListener = listeners.last()

            // Full composing + tail must be committed atomically without losing tail characters
            assertEquals(listOf("かきくけ"), committed)
            assertEquals("", input(service))
            assertEquals("", (getField(service, "stringInTail") as java.util.concurrent.atomic.AtomicReference<*>).get())

            // Stale ERROR_CLIENT or partial text from cancelled JA listener must NOT affect EN session
            jaListener.onError(SpeechRecognizer.ERROR_CLIENT)
            jaListener.onPartialResults(results("古い結果"))
            assertTrue(controller.isActive)
            assertEquals("en-US", controller.activeLanguage)
            assertEquals("", input(service))

            enListener.onPartialResults(results("hello"))
            assertEquals("hello", input(service))
        } finally {
            com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.voice_input_switch_language_on_key_press = true
        }
    }

    @Test
    fun recreateSpeechRecognizerDestroysPreviousInstance() {
        val fakeIc = android.view.inputmethod.BaseInputConnection(
            android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext()),
            false,
        )
        val service = createAttachedService(fakeIc)
        val previous = org.mockito.Mockito.mock(SpeechRecognizer::class.java)
        setField(service, "speechRecognizer", previous)
        val recreateMethod = IMEService::class.java
            .getDeclaredMethod("recreateSpeechRecognizer", String::class.java)
            .apply { isAccessible = true }
        recreateMethod.invoke(service, "switchVoiceLanguage")
        org.mockito.Mockito.verify(previous).destroy()
    }

    @Test
    fun aiVoiceInputControllerCancelPreservesDrainingJobAndDestroyClearsListeners() {
        val ctx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined)
        val manager = org.mockito.Mockito.mock(AiVoiceInputManager::class.java)
        val controller = AiVoiceInputController(
            context = ctx,
            scope = scope,
            manager = manager,
            sessionId = { 1L },
            onResult = { _, _, _ -> },
            onBusy = {},
            onMessage = {},
        )
        val host = android.widget.FrameLayout(ctx)
        controller.attachTo(host)
        val stop = org.robolectric.util.ReflectionHelpers.getField<android.widget.Button>(controller, "stop")
        val cancelButton = org.robolectric.util.ReflectionHelpers.getField<android.widget.Button>(controller, "cancelButton")
        val gate1 = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gate2 = kotlinx.coroutines.CompletableDeferred<Unit>()
        val pendingFirst = scope.launch {
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate1.await() }
            }
        }
        val pendingSecond = scope.launch {
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate2.await() }
            }
        }
        org.robolectric.util.ReflectionHelpers.setField(controller, "job", pendingFirst)

        controller.cancel()
        @Suppress("UNCHECKED_CAST")
        val drainingJobs = org.robolectric.util.ReflectionHelpers.getField<MutableList<kotlinx.coroutines.Job>>(controller, "drainingJobs")
        // Cancelling a second overlapping job must NOT evict the first still-draining job.
        org.robolectric.util.ReflectionHelpers.setField(controller, "job", pendingSecond)
        controller.cancel()
        assertTrue(pendingFirst.isCancelled && !pendingFirst.isCompleted && !pendingFirst.isActive)
        assertTrue(pendingSecond.isCancelled && !pendingSecond.isCompleted && !pendingSecond.isActive)
        assertTrue(pendingFirst in drainingJobs)
        assertTrue(pendingSecond in drainingJobs)
        // Pruning predicate must retain Cancelling jobs until truly completed.
        drainingJobs.removeAll { it.isCompleted }
        assertTrue(pendingFirst in drainingJobs)
        assertTrue(pendingSecond in drainingJobs)
        assertEquals(null, org.robolectric.util.ReflectionHelpers.getField<kotlinx.coroutines.Job?>(controller, "job"))

        assertTrue(stop.hasOnClickListeners())
        assertTrue(cancelButton.hasOnClickListeners())
        controller.destroy()
        assertEquals(0, host.childCount)
        assertFalse(stop.hasOnClickListeners())
        assertFalse(cancelButton.hasOnClickListeners())
        gate1.complete(Unit)
        gate2.complete(Unit)
        assertTrue(pendingFirst.isCompleted)
        assertTrue(pendingSecond.isCompleted)
        assertTrue(drainingJobs.isEmpty())
    }

    private fun createAttachedService(fakeIc: android.view.inputmethod.InputConnection): IMEService {
        val themedCtx = android.view.ContextThemeWrapper(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference.init(themedCtx)
        val rawService = IMEService()
        android.content.ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
            .apply { isAccessible = true }
            .invoke(rawService, themedCtx)
        setField(rawService, "appPreference", com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference)
        setField(
            rawService,
            "runtimeInputSharedPreferences",
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(themedCtx),
        )
        setField(
            rawService,
            "composingTextArbiter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter(
                writeComposingText = { text, cursorPosition -> fakeIc.setComposingText(text, cursorPosition) },
                finishComposingText = { fakeIc.finishComposingText() },
            ),
        )
        val service = org.mockito.Mockito.spy(rawService)
        org.mockito.Mockito.doReturn(fakeIc).`when`(service).currentInputConnection
        return service
    }

    private fun listener(service: IMEService) = IMEService::class.java
        .getDeclaredMethod("createVoiceRecognitionListener").apply { isAccessible = true }
        .invoke(service) as RecognitionListener

    private fun results(text: String) = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
    }

    private fun input(service: IMEService) = (getField(service, "_inputString") as StateFlow<*>).value

    private fun getField(service: IMEService, name: String): Any? = IMEService::class.java
        .getDeclaredField(name).apply { isAccessible = true }.get(service)

    private fun setField(service: IMEService, name: String, value: Any) {
        IMEService::class.java.getDeclaredField(name).apply { isAccessible = true }.set(service, value)
    }
}

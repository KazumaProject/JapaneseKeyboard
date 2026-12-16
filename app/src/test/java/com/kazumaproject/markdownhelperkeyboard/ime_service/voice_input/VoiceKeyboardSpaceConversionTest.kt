package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.content.ContextWrapper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputConnection
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceKeyboardSpaceConversionTest {

    @Test
    fun japaneseModeSpaceKeyCyclesCandidatesAndEnterCommitsSelected() {
        val committed = mutableListOf<String>()
        var lastComposing = ""
        val fakeIc = object : BaseInputConnection(
            View(ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                lastComposing = text?.toString().orEmpty()
                return true
            }

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                lastComposing = ""
                committed.add(text?.toString().orEmpty())
                return true
            }
        }
        val themedCtx = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        val service = createAttachedService(themedCtx, fakeIc)
        val mainBinding = MainLayoutBinding.inflate(LayoutInflater.from(themedCtx))
        setField(service, "mainLayoutBinding", mainBinding)
        @Suppress("UNCHECKED_CAST")
        val modeFlow = getField(service, "_tenKeyQWERTYMode") as MutableStateFlow<TenKeyQWERTYMode>
        modeFlow.value = TenKeyQWERTYMode.Voice
        // Deliberately leave currentInputModeForSession as English to verify Voice JA overrides it.
        setField(service, "currentInputModeForSession", InputMode.ModeEnglish)
        setField(service, "voiceKeyboardLanguage", "ja-JP")

        val candidates = listOf(
            Candidate(string = "科学", type = 1, length = 2u, score = 100, yomi = "かがく", fullLength = 2),
            Candidate(string = "化学", type = 1, length = 2u, score = 101, yomi = "かがく", fullLength = 2),
        )
        val adapter = SuggestionAdapter().apply { suggestions = candidates }
        setField(service, "suggestionAdapter", adapter)
        setField(service, "currentCandidateStripInput", "科学")
        setField(
            service,
            "activeVoiceCandidateSession",
            VoiceCandidateSession(
                generationToken = 1L,
                surfaceText = "科学",
                nBestTexts = listOf("科学"),
                language = "ja-JP",
                estimatedReading = "かがく",
            ),
        )
        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as MutableStateFlow<String>
        mutableInput.value = "科学"

        val voiceView = VoiceKeyboardView(themedCtx)
        IMEService::class.java
            .getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
            .apply { isAccessible = true }
            .invoke(service, voiceView)

        // First Space tap enters conversion mode and highlights candidate #0 ("科学").
        voiceView.listener!!.onSpaceClick()
        assertTrue(committed.isEmpty())
        assertTrue((getField(service, "isHenkan") as AtomicBoolean).get())
        assertEquals("科学", lastComposing)

        // Second Space tap advances to candidate #1 ("化学").
        voiceView.listener!!.onSpaceClick()
        assertTrue(committed.isEmpty())
        assertEquals("化学", lastComposing)

        // Enter commits the highlighted candidate ("化学").
        voiceView.listener!!.onEnterClick()
        assertEquals(listOf("化学"), committed)
        assertEquals("", (getField(service, "_inputString") as StateFlow<*>).value)
    }

    @Test
    fun englishModeSpaceKeyCommitsComposingAndInsertsSpace() {
        val committed = mutableListOf<String>()
        var composing = ""
        val fakeIc = object : BaseInputConnection(
            View(ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                composing = text?.toString().orEmpty()
                return true
            }

            override fun finishComposingText(): Boolean {
                if (composing.isNotEmpty()) {
                    committed.add(composing)
                    composing = ""
                }
                return true
            }

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                composing = ""
                committed.add(text?.toString().orEmpty())
                return true
            }
        }
        val themedCtx = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        val service = createAttachedService(themedCtx, fakeIc)
        val mainBinding = MainLayoutBinding.inflate(LayoutInflater.from(themedCtx))
        setField(service, "mainLayoutBinding", mainBinding)
        @Suppress("UNCHECKED_CAST")
        val modeFlow = getField(service, "_tenKeyQWERTYMode") as MutableStateFlow<TenKeyQWERTYMode>
        modeFlow.value = TenKeyQWERTYMode.Voice
        setField(service, "voiceKeyboardLanguage", "en-US")
        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as MutableStateFlow<String>
        mutableInput.value = "hello"
        service.setComposingText("hello", 1)

        val voiceView = VoiceKeyboardView(themedCtx)
        IMEService::class.java
            .getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
            .apply { isAccessible = true }
            .invoke(service, voiceView)

        voiceView.listener!!.onSpaceClick()
        assertFalse((getField(service, "isHenkan") as AtomicBoolean).get())
        assertEquals(listOf("hello", " "), committed)
    }

    private fun createAttachedService(
        themedCtx: ContextThemeWrapper,
        fakeIc: InputConnection,
    ): IMEService {
        AppPreference.init(themedCtx)
        val rawService = IMEService()
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
            .apply { isAccessible = true }
            .invoke(rawService, themedCtx)
        setField(rawService, "appPreference", AppPreference)
        setField(
            rawService,
            "composingTextArbiter",
            ComposingTextArbiter(
                writeComposingText = { text, cursorPosition -> fakeIc.setComposingText(text, cursorPosition) },
                finishComposingText = { fakeIc.finishComposingText() },
            ),
        )
        val service = Mockito.spy(rawService)
        Mockito.doReturn(fakeIc).`when`(service).currentInputConnection
        return service
    }

    private fun getField(service: IMEService, name: String): Any? = IMEService::class.java
        .getDeclaredField(name).apply { isAccessible = true }.get(service)

    private fun setField(service: IMEService, name: String, value: Any) {
        IMEService::class.java.getDeclaredField(name).apply { isAccessible = true }.set(service, value)
    }
}

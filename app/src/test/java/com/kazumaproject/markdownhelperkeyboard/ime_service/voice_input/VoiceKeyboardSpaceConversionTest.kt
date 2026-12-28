package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.content.ContextWrapper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputConnection
import androidx.preference.ListPreference
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.ime_service.ImePreferencesSnapshot
import com.kazumaproject.markdownhelperkeyboard.ime_service.inflateVoiceView
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    fun voiceDeleteHonorsTapToCancelDefaultAndPreviousCandidateOptIn() {
        val context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        val editor = BaseInputConnection(View(context), true)
        val service = createAttachedService(context, editor)
        val binding = MainLayoutBinding.inflate(LayoutInflater.from(context))
        setField(service, "mainLayoutBinding", binding)
        val adapter = SuggestionAdapter()
        setField(service, "suggestionAdapter", adapter)
        setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
        setField(service, "voiceKeyboardLanguage", "ja-JP")
        @Suppress("UNCHECKED_CAST")
        val mode = getField(service, "_tenKeyQWERTYMode") as MutableStateFlow<TenKeyQWERTYMode>
        mode.value = TenKeyQWERTYMode.Voice
        val voiceView = binding.inflateVoiceView()
        IMEService::class.java.getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
            .apply { isAccessible = true }.invoke(service, voiceView)
        val keys = voiceView.listener!!
        val converting = getField(service, "isHenkan") as AtomicBoolean
        val input = getField(service, "_inputString") as StateFlow<*>
        IMEService::class.java.getDeclaredMethod(
            "handleFinalizedVoiceSegment",
            String::class.java,
            List::class.java,
            String::class.java,
            VoiceInputSettings::class.java,
        ).apply { isAccessible = true }.invoke(
            service, "科学", listOf("科学", "化学"), "ja-JP", VoiceInputSettings(readingCandidatesEnabled = true),
        )

        assertFalse(ImePreferencesSnapshot.from(AppPreference).deleteKeyHighLight)
        // Opening the old common settings screen wrote true even without a user action.
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean("henkan_delete_key_action_preference", true)
            .apply()
        assertFalse(ImePreferencesSnapshot.from(AppPreference).deleteKeyHighLight)
        val screen = PreferenceManager(context).inflateFromResource(context, R.xml.pref_common_legacy, null)
        val action = requireNotNull(screen.findPreference<ListPreference>("henkan_delete_tap_action"))
        assertEquals("cancel", action.value)
        assertEquals(context.getString(R.string.henkan_delete_tap_cancel), action.summary)
        setField(service, "deleteKeyHighLight", ImePreferencesSnapshot.from(AppPreference).deleteKeyHighLight)

        keys.onSpaceClick()
        assertTrue(converting.get())
        keys.onDeleteStep()
        assertFalse(converting.get())
        assertEquals("科学", input.value)
        assertEquals("科学", editor.editable.toString())
        assertEquals(0, BaseInputConnection.getComposingSpanStart(requireNotNull(editor.editable)))
        assertEquals(0, getField(service, "suggestionClickNum"))

        keys.onSpaceClick()
        keys.onSpaceClick()
        assertEquals("化学", editor.editable.toString())
        keys.onDeleteStep()
        assertFalse(converting.get())
        assertEquals("科学", editor.editable.toString())

        action.setValueIndex(1)
        assertEquals(context.getString(R.string.henkan_delete_tap_previous), action.summary)
        val optedIn = ImePreferencesSnapshot.from(AppPreference)
        assertTrue(optedIn.deleteKeyHighLight)
        setField(service, "deleteKeyHighLight", optedIn.deleteKeyHighLight)
        keys.onSpaceClick()
        keys.onSpaceClick()
        assertEquals("化学", editor.editable.toString())
        keys.onDeleteStep()
        assertTrue(converting.get())
        assertEquals("科学", editor.editable.toString())
        assertTrue(keys.onDeleteLongPress())
        assertFalse(converting.get())
        assertEquals("科学", input.value)
        action.setValueIndex(0)
        assertFalse(ImePreferencesSnapshot.from(AppPreference).deleteKeyHighLight)
        assertFalse(keys.onDeleteLongPress())
        keys.onDeleteStep()
        assertEquals("科", input.value)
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

    @Test
    fun japaneseModeSpaceKeyAtStartOfComposingPromotesTailAndConverts() {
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
        setField(service, "voiceKeyboardLanguage", "ja-JP")

        val candidates = listOf(
            Candidate(string = "科学", type = 1, length = 3u, score = 100, yomi = "かがく", fullLength = 3),
            Candidate(string = "化学", type = 1, length = 3u, score = 101, yomi = "かがく", fullLength = 3),
        )
        val engine = Mockito.mock(
            com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine::class.java,
            Mockito.withSettings().defaultAnswer { invocation ->
                when (invocation.method.name) {
                    "estimateReadingFromSurface" ->
                        com.kazumaproject.markdownhelperkeyboard.converter.reverse.EstimatedReadingResult(
                            reading = "かがく",
                            containsEstimatedKanji = true,
                            hadUnknownKanji = false,
                        )
                    "getCandidates" -> candidates
                    else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
                }
            },
        )
        val userDictRepo = Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java)
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .complete(engine)
        setField(service, "userDictionaryRepository", userDictRepo)

        val adapter = SuggestionAdapter().apply {
            suggestions = listOf(
                Candidate(string = "科学", type = 1, length = 2u, score = 100, yomi = "かがく", fullLength = 2),
                Candidate(string = "化学", type = 1, length = 2u, score = 101, yomi = "かがく", fullLength = 2),
            )
        }
        setField(service, "suggestionAdapter", adapter)
        setField(service, "currentCandidateStripInput", "科学")
        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as MutableStateFlow<String>
        mutableInput.value = "科学"
        @Suppress("UNCHECKED_CAST")
        val tailRef = getField(service, "stringInTail") as java.util.concurrent.atomic.AtomicReference<String>

        val voiceView = VoiceKeyboardView(themedCtx)
        IMEService::class.java
            .getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
            .apply { isAccessible = true }
            .invoke(service, voiceView)

        // Move cursor to the start of "科学" by pressing Left twice -> input="", tail="科学"
        voiceView.listener!!.onCursorLeftStep()
        voiceView.listener!!.onCursorLeftStep()
        assertEquals("", mutableInput.value)
        assertEquals("科学", tailRef.get())

        // Press Convert (Space) first time -> promotes tail, fetches candidates, and enters Henkan
        voiceView.listener!!.onSpaceClick()
        assertEquals("科学", mutableInput.value)
        assertEquals("", tailRef.get())
        awaitVoiceCandidateJobOnMainLooper(service)
        assertTrue((getField(service, "isHenkan") as AtomicBoolean).get())
        assertEquals("科学", lastComposing)

        // Press Convert (Space) second time -> advances to candidate #1 ("化学")
        voiceView.listener!!.onSpaceClick()
        assertEquals("化学", lastComposing)
        assertTrue(committed.isEmpty())
    }

    @Test
    fun switchingToEnglishDuringAsyncOnDemandConversionDoesNotEnterJapaneseHenkan() {
        var lastComposing = ""
        val fakeIc = object : BaseInputConnection(
            View(ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                lastComposing = text?.toString().orEmpty()
                return true
            }
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = true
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
        setField(service, "voiceKeyboardLanguage", "ja-JP")

        val engine = mockKanjiEngine(
            surface = "科学",
            reading = "かがく",
            converted = listOf(Candidate(string = "化学", type = 1, length = 3u, score = 100, yomi = "かがく")),
        )
        val userDictRepo = Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        kotlinx.coroutines.runBlocking {
            Mockito.`when`(engine.estimateReadingFromSurface("科学", userDictRepo)).thenAnswer {
                started.complete(Unit)
                kotlinx.coroutines.runBlocking { gate.await() }
                com.kazumaproject.markdownhelperkeyboard.converter.reverse.EstimatedReadingResult(
                    reading = "かがく",
                    containsEstimatedKanji = true,
                    hadUnknownKanji = false,
                )
            }
        }
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .complete(engine)
        setField(service, "userDictionaryRepository", userDictRepo)
        setField(service, "suggestionAdapter", SuggestionAdapter())
        setField(service, "currentCandidateStripInput", "")

        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as MutableStateFlow<String>
        mutableInput.value = "科学"
        @Suppress("UNCHECKED_CAST")
        val tailRef = getField(service, "stringInTail") as java.util.concurrent.atomic.AtomicReference<String>

        val voiceView = VoiceKeyboardView(themedCtx)
        IMEService::class.java
            .getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
            .apply { isAccessible = true }
            .invoke(service, voiceView)

        // 1. Trigger on-demand conversion in JA mode while no candidates exist yet
        voiceView.listener!!.onSpaceClick()
        val startDeadline = System.nanoTime() + 3_000_000_000L
        while (!started.isCompleted && System.nanoTime() < startDeadline) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
        assertTrue("Expected async voice conversion to start", started.isCompleted)

        // 2. Switch language directly to EN-US BEFORE async fetch completes (exercises completion guard
        //    even if the job wasn't cancelled yet), AND verify onLanguageToggleClick also exits Henkan.
        val request = getField(service, "voiceCandidateJob") as kotlinx.coroutines.Job
        setField(service, "voiceKeyboardLanguage", "en-US")
        gate.complete(Unit)
        awaitVoiceCandidateJobOnMainLooper(service)
        assertFalse("The stale conversion must finish without failing or being cancelled", request.isCancelled)

        // Must remain in English mode with isHenkan=false, and Left cursor must move into tail!
        assertFalse((getField(service, "isHenkan") as AtomicBoolean).get())
        voiceView.listener!!.onCursorLeftStep()
        assertEquals("科", mutableInput.value)
        assertEquals("学", tailRef.get())

        // 3. Also verify toggling language from JA -> EN while already in isHenkan exits Henkan
        //    and restores editor composing text in sync with inputString + tail.
        setField(service, "voiceKeyboardLanguage", "ja-JP")
        (getField(service, "isHenkan") as AtomicBoolean).set(true)
        lastComposing = "化学"
        voiceView.listener!!.onLanguageToggleClick()
        assertEquals("en-US", getField(service, "voiceKeyboardLanguage"))
        assertFalse((getField(service, "isHenkan") as AtomicBoolean).get())
        assertEquals("科学", lastComposing)
    }

    @Test
    fun kanjiOnlySpaceConversionExpandsWhenOnlyLiteralPlaceholderIsDisplayed() {
        var lastComposing = ""
        val fakeIc = object : BaseInputConnection(
            View(ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                lastComposing = text?.toString().orEmpty()
                return true
            }

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = true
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
        setField(service, "voiceKeyboardLanguage", "ja-JP")
        setField(service, "bunsetsuSeparation", true)

        val engine = mockKanjiEngine(
            surface = "漢字",
            reading = "かんじ",
            converted = listOf(
                Candidate(string = "漢字", type = 1, length = 3u, score = 100, yomi = "かんじ", fullLength = 3),
                Candidate(string = "感じ", type = 1, length = 3u, score = 101, yomi = "かんじ", fullLength = 3),
                Candidate(string = "幹事", type = 1, length = 3u, score = 102, yomi = "かんじ", fullLength = 3),
            ),
        )
        val userDictRepo = Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java)
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .complete(engine)
        setField(service, "userDictionaryRepository", userDictRepo)

        // Simulate initial 1-item literal placeholder shown before reading conversion completes
        // (or after editing a kanji-only segment).
        val adapter = SuggestionAdapter().apply {
            suggestions = listOf(
                Candidate(string = "漢字", type = 1, length = 2u, score = 100, fullLength = 2),
            )
        }
        setField(service, "suggestionAdapter", adapter)
        setField(service, "currentCandidateStripInput", "漢字")
        setField(
            service,
            "activeVoiceCandidateSession",
            VoiceCandidateSession(
                generationToken = 1L,
                surfaceText = "漢字",
                nBestTexts = listOf("漢字"),
                language = "ja-JP",
                estimatedReading = null,
                readingConversionCompleted = false,
            ),
        )
        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as MutableStateFlow<String>
        mutableInput.value = "漢字"

        val voiceView = VoiceKeyboardView(themedCtx)
        IMEService::class.java
            .getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
            .apply { isAccessible = true }
            .invoke(service, voiceView)

        // First Convert press must expand reading candidates instead of sticking at 1 item.
        voiceView.listener!!.onSpaceClick()
        awaitVoiceCandidateJobOnMainLooper(service)

        assertEquals(listOf("漢字", "感じ", "幹事", "かんじ"), adapter.suggestions.map { it.string })
        assertTrue((getField(service, "isHenkan") as AtomicBoolean).get())
        assertEquals("漢字", lastComposing)

        // Second Convert press advances to the homophone "感じ".
        voiceView.listener!!.onSpaceClick()
        assertEquals("感じ", lastComposing)
    }

    @Test
    fun kanjiOnlyCandidateRefreshAndTabSwitchEstimateReadingInsteadOfSingleLiteral() {
        val fakeIc = object : BaseInputConnection(
            View(ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = true
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = true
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
        setField(service, "voiceKeyboardLanguage", "ja-JP")
        setField(service, "currentInputModeForSession", InputMode.ModeJapanese)

        val engine = mockKanjiEngine(
            surface = "科学",
            reading = "かがく",
            converted = listOf(
                Candidate(string = "科学", type = 1, length = 3u, score = 100, yomi = "かがく", fullLength = 3),
                Candidate(string = "化学", type = 1, length = 3u, score = 101, yomi = "かがく", fullLength = 3),
                Candidate(string = "価額", type = 1, length = 3u, score = 102, yomi = "かがく", fullLength = 3),
            ),
        )
        val userDictRepo = Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java)
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .complete(engine)
        setField(service, "userDictionaryRepository", userDictRepo)
        val adapter = SuggestionAdapter()
        setField(service, "suggestionAdapter", adapter)
        setField(
            service,
            "listAdapter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
        )
        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as MutableStateFlow<String>
        mutableInput.value = "科学"

        // Invoke setSuggestionOnView (the normal refresh path used after edits / cursor moves / tab switches).
        kotlinx.coroutines.runBlocking {
            val method = IMEService::class.java.getDeclaredMethod(
                "setSuggestionOnView",
                String::class.java,
                MainLayoutBinding::class.java,
                Long::class.javaPrimitiveType,
                kotlin.coroutines.Continuation::class.java,
            ).apply { isAccessible = true }
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
                method.invoke(service, "科学", mainBinding, 0L, cont)
            }
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        assertEquals(listOf("科学", "化学", "価額", "かがく"), adapter.suggestions.map { it.string })
        val session = getField(service, "activeVoiceCandidateSession") as? VoiceCandidateSession
        assertEquals("科学", session?.surfaceText)
        assertEquals("かがく", session?.estimatedReading)
        assertTrue(session?.readingConversionCompleted == true)
    }

    @Test
    fun tenkeySpaceKeyWithBunsetsuSeparationExpandsKanjiOnlyVoiceSurface() {
        var lastComposing = ""
        val fakeIc = object : BaseInputConnection(
            View(ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                lastComposing = text?.toString().orEmpty()
                return true
            }

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = true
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
        modeFlow.value = TenKeyQWERTYMode.Default
        setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
        setField(service, "bunsetsuSeparation", true)

        val engine = mockKanjiEngine(
            surface = "科学",
            reading = "かがく",
            converted = listOf(
                Candidate(string = "科学", type = 1, length = 3u, score = 100, yomi = "かがく", fullLength = 3),
                Candidate(string = "化学", type = 1, length = 3u, score = 101, yomi = "かがく", fullLength = 3),
            ),
        )
        val userDictRepo = Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java)
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .complete(engine)
        setField(service, "userDictionaryRepository", userDictRepo)

        val adapter = SuggestionAdapter().apply {
            suggestions = listOf(
                Candidate(string = "科学", type = 1, length = 2u, score = 100, fullLength = 2),
            )
        }
        setField(service, "suggestionAdapter", adapter)
        setField(service, "currentCandidateStripInput", "科学")
        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as MutableStateFlow<String>
        mutableInput.value = "科学"

        val handleSpace = IMEService::class.java.getDeclaredMethod(
            "handleSpaceKeyClick",
            Boolean::class.javaPrimitiveType,
            String::class.java,
            List::class.java,
            MainLayoutBinding::class.java,
            Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }

        handleSpace.invoke(service, false, "科学", adapter.suggestions, mainBinding, false)
        awaitVoiceCandidateJobOnMainLooper(service)

        assertEquals(listOf("科学", "化学", "かがく"), adapter.suggestions.map { it.string })
        assertTrue((getField(service, "isHenkan") as AtomicBoolean).get())
        assertEquals("科学", lastComposing)

        // Second press must cycle cleanly without entering bunsetsu session on raw kanji.
        handleSpace.invoke(service, false, "科学", adapter.suggestions, mainBinding, false)
        assertEquals("化学", lastComposing)
    }

    @Test
    fun completedSingleCandidateVoiceSessionDoesNotRefetchInLoop() {
        var estimateCount = 0
        val fakeIc = object : BaseInputConnection(
            View(ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = true
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = true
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
        setField(service, "voiceKeyboardLanguage", "ja-JP")

        val engine = Mockito.mock(
            com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine::class.java,
            Mockito.withSettings().defaultAnswer { invocation ->
                if (invocation.method.name == "estimateReadingFromSurface") {
                    estimateCount++
                }
                Mockito.RETURNS_DEFAULTS.answer(invocation)
            },
        )
        val userDictRepo = Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java)
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .complete(engine)
        setField(service, "userDictionaryRepository", userDictRepo)

        val adapter = SuggestionAdapter().apply {
            suggestions = listOf(Candidate(string = "々", type = 1, length = 1u, score = 100, fullLength = 1))
        }
        setField(service, "suggestionAdapter", adapter)
        setField(service, "currentCandidateStripInput", "々")
        setField(
            service,
            "activeVoiceCandidateSession",
            VoiceCandidateSession(
                generationToken = 1L,
                surfaceText = "々",
                nBestTexts = listOf("々"),
                language = "ja-JP",
                estimatedReading = "々",
                readingConversionCompleted = true,
            ),
        )
        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as MutableStateFlow<String>
        mutableInput.value = "々"

        val voiceView = VoiceKeyboardView(themedCtx)
        IMEService::class.java
            .getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
            .apply { isAccessible = true }
            .invoke(service, voiceView)

        voiceView.listener!!.onSpaceClick()
        assertEquals(0, estimateCount)
        assertTrue((getField(service, "isHenkan") as AtomicBoolean).get())
    }

    @Test
    fun switchingToEnglishDuringAsyncKanjiSurfaceRefreshDiscardsStaleJapaneseCandidates() {
        val fakeIc = object : BaseInputConnection(
            View(ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = true
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = true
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
        setField(service, "voiceKeyboardLanguage", "ja-JP")

        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val engine = Mockito.mock(
            com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine::class.java,
            Mockito.withSettings().defaultAnswer { invocation ->
                when (invocation.method.name) {
                    "estimateReadingFromSurface" -> {
                        started.complete(Unit)
                        kotlinx.coroutines.runBlocking { gate.await() }
                        com.kazumaproject.markdownhelperkeyboard.converter.reverse.EstimatedReadingResult(
                            reading = "かがく",
                            containsEstimatedKanji = true,
                            hadUnknownKanji = false,
                        )
                    }
                    "getCandidates" -> listOf(
                        Candidate(string = "科学", type = 1, length = 3u, score = 100, yomi = "かがく", fullLength = 3),
                        Candidate(string = "化学", type = 1, length = 3u, score = 101, yomi = "かがく", fullLength = 3),
                    )
                    else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
                }
            },
        )
        val userDictRepo = Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java)
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .complete(engine)
        setField(service, "userDictionaryRepository", userDictRepo)
        val adapter = SuggestionAdapter()
        setField(service, "suggestionAdapter", adapter)
        setField(
            service,
            "listAdapter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
        )
        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as MutableStateFlow<String>
        mutableInput.value = "科学"

        val scope = getField(service, "scope") as kotlinx.coroutines.CoroutineScope
        val refreshJob = scope.launch {
            val method = IMEService::class.java.getDeclaredMethod(
                "setSuggestionOnView",
                String::class.java,
                MainLayoutBinding::class.java,
                Long::class.javaPrimitiveType,
                kotlin.coroutines.Continuation::class.java,
            ).apply { isAccessible = true }
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
                method.invoke(service, "科学", mainBinding, 0L, cont)
            }
        }
        val deadline = System.nanoTime() + 3_000_000_000L
        while (!started.isCompleted && System.nanoTime() < deadline) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
        assertTrue("Expected kanji surface refresh to start", started.isCompleted)

        // Switch language to English before async refresh completes.
        setField(service, "voiceKeyboardLanguage", "en-US")
        gate.complete(Unit)
        val finishDeadline = System.nanoTime() + 3_000_000_000L
        while (!refreshJob.isCompleted && System.nanoTime() < finishDeadline) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue(refreshJob.isCompleted)

        // Stale Japanese candidates must NOT be published into English mode.
        assertTrue(adapter.suggestions.isEmpty())
        assertEquals(null, getField(service, "activeVoiceCandidateSession"))
    }

    @Test
    fun physicalKeyboardSpaceBeforeCandidatesArrivePopulatesAndCyclesKanjiVoiceCandidates() {
        var lastComposing = ""
        val fakeIc = object : BaseInputConnection(
            View(ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                lastComposing = text?.toString().orEmpty()
                return true
            }

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = true
        }
        val themedCtx = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        val service = createAttachedService(themedCtx, fakeIc)
        val mainBinding = MainLayoutBinding.inflate(LayoutInflater.from(themedCtx))
        setField(service, "mainLayoutBinding", mainBinding)
        setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
        setField(service, "bunsetsuSeparation", true)
        AppPreference.bunsetsu_cursor_move_preference = true
        @Suppress("UNCHECKED_CAST")
        val physicalFlow = getField(service, "_physicalKeyboardEnable") as kotlinx.coroutines.flow.MutableSharedFlow<Boolean>
        physicalFlow.tryEmit(true)

        val engine = mockKanjiEngine(
            surface = "科学",
            reading = "かがく",
            converted = listOf(
                Candidate(string = "科学", type = 1, length = 3u, score = 100, yomi = "かがく", fullLength = 3),
                Candidate(string = "化学", type = 1, length = 3u, score = 101, yomi = "かがく", fullLength = 3),
                Candidate(string = "価額", type = 1, length = 3u, score = 102, yomi = "かがく", fullLength = 3),
            ),
        )
        val userDictRepo = Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java)
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .complete(engine)
        setField(service, "userDictionaryRepository", userDictRepo)
        val adapter = SuggestionAdapter()
        setField(service, "suggestionAdapter", adapter)
        setField(
            service,
            "listAdapter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
        )
        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as MutableStateFlow<String>
        mutableInput.value = "科学"

        val handleSpaceFloating = IMEService::class.java.getDeclaredMethod(
            "handleJapaneseSpaceFloating",
            MainLayoutBinding::class.java,
            String::class.java,
            List::class.java,
        ).apply { isAccessible = true }

        // 1. Physical Space pressed before any candidates arrived -> beginHenkan() runs and requests refresh.
        handleSpaceFloating.invoke(service, mainBinding, "科学", emptyList<Any>())
        assertTrue((getField(service, "isHenkan") as AtomicBoolean).get())

        // Simulate candidateRefreshCoordinator dispatching setSuggestionOnView while isHenkan == true.
        kotlinx.coroutines.runBlocking {
            val method = IMEService::class.java.getDeclaredMethod(
                "setSuggestionOnView",
                String::class.java,
                MainLayoutBinding::class.java,
                Long::class.javaPrimitiveType,
                kotlin.coroutines.Continuation::class.java,
            ).apply { isAccessible = true }
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
                method.invoke(service, "科学", mainBinding, 0L, cont)
            }
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        @Suppress("UNCHECKED_CAST")
        val fullList = getField(service, "fullSuggestionsList") as List<com.kazumaproject.core.data.floating_candidate.CandidateItem>
        assertEquals(listOf("科学", "化学", "価額", "かがく"), fullList.map { it.word })
        assertEquals("科学", getField(service, "currentFloatingSuggestionsInput"))
        assertEquals(0, getField(service, "currentHighlightIndex"))
        assertEquals("科学", lastComposing)

        // 2. Second physical Space advances to "化学".
        handleSpaceFloating.invoke(service, mainBinding, "科学", fullList)
        val previewDeadline = System.nanoTime() + 3_000_000_000L
        while (getField(service, "pendingPhysicalCandidatePreviewGeneration") != null &&
            System.nanoTime() < previewDeadline
        ) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(1, getField(service, "currentHighlightIndex"))
        assertEquals("化学", lastComposing)
    }

    @Test
    fun kanjiSurfaceCandidateRefreshFiltersRegisteredNgWords() {
        val fakeIc = object : BaseInputConnection(
            View(ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = true
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = true
        }
        val themedCtx = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        val service = createAttachedService(themedCtx, fakeIc)
        val mainBinding = MainLayoutBinding.inflate(LayoutInflater.from(themedCtx))
        setField(service, "mainLayoutBinding", mainBinding)
        setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
        setField(service, "isNgWordEnable", true)
        @Suppress("UNCHECKED_CAST")
        val ngWordsFlow = getField(service, "_ngWordsList") as MutableStateFlow<List<com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord>>
        ngWordsFlow.value = listOf(
            com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord(
                id = 1,
                yomi = "",
                tango = "化学",
                matchMode = com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWordMatchMode.PARTIAL,
            ),
            com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord(
                id = 2,
                yomi = "かがく",
                tango = "価額",
                matchMode = com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWordMatchMode.EXACT,
            ),
        )

        val engine = mockKanjiEngine(
            surface = "科学",
            reading = "かがく",
            converted = listOf(
                Candidate(string = "科学", type = 1, length = 3u, score = 100, yomi = "かがく", fullLength = 3),
                Candidate(string = "化学", type = 1, length = 3u, score = 101, yomi = "かがく", fullLength = 3),
                Candidate(string = "価額", type = 1, length = 3u, score = 102, yomi = "かがく", fullLength = 3),
                Candidate(string = "下顎", type = 1, length = 3u, score = 103, yomi = "かがく", fullLength = 3),
            ),
        )
        val userDictRepo = Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java)
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .complete(engine)
        setField(service, "userDictionaryRepository", userDictRepo)
        val adapter = SuggestionAdapter()
        setField(service, "suggestionAdapter", adapter)
        setField(
            service,
            "listAdapter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
        )

        // Simulate cursor moved 3 chars left in "科学を学ぶ" -> input="科学", tail="を学ぶ"
        @Suppress("UNCHECKED_CAST")
        (getField(service, "_inputString") as MutableStateFlow<String>).value = "科学"
        @Suppress("UNCHECKED_CAST")
        (getField(service, "stringInTail") as java.util.concurrent.atomic.AtomicReference<String>).set("を学ぶ")

        kotlinx.coroutines.runBlocking {
            val method = IMEService::class.java.getDeclaredMethod(
                "setSuggestionOnView",
                String::class.java,
                MainLayoutBinding::class.java,
                Long::class.javaPrimitiveType,
                kotlin.coroutines.Continuation::class.java,
            ).apply { isAccessible = true }
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
                method.invoke(service, "科学", mainBinding, 0L, cont)
            }
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        assertEquals(listOf("科学", "下顎", "かがく"), adapter.suggestions.map { it.string })
    }

    @Test
    fun asyncNgWordRemovalPreservesSelectedCandidateForEnterCommit() {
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
        setField(service, "voiceKeyboardLanguage", "ja-JP")
        setField(service, "isNgWordEnable", true)
        @Suppress("UNCHECKED_CAST")
        val ngWordsFlow = getField(service, "_ngWordsList") as MutableStateFlow<List<com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord>>
        ngWordsFlow.value = listOf(
            com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord(
                id = 1,
                yomi = "かがく",
                tango = "化学",
                matchMode = com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWordMatchMode.EXACT,
            ),
        )

        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val engine = Mockito.mock(
            com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine::class.java,
            Mockito.withSettings().defaultAnswer { invocation ->
                when (invocation.method.name) {
                    "estimateReadingFromSurface" -> {
                        started.complete(Unit)
                        kotlinx.coroutines.runBlocking { gate.await() }
                        com.kazumaproject.markdownhelperkeyboard.converter.reverse.EstimatedReadingResult(
                            reading = "かがく",
                            containsEstimatedKanji = true,
                            hadUnknownKanji = false,
                        )
                    }
                    "getCandidates" -> listOf(
                        Candidate(string = "科学", type = 1, length = 3u, score = 100, yomi = "かがく", fullLength = 3),
                        Candidate(string = "化学", type = 1, length = 3u, score = 101, yomi = "かがく", fullLength = 3),
                        Candidate(string = "価額", type = 1, length = 3u, score = 102, yomi = "かがく", fullLength = 3),
                        Candidate(string = "下顎", type = 1, length = 3u, score = 103, yomi = "かがく", fullLength = 3),
                    )
                    else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
                }
            },
        )
        val userDictRepo = Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java)
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .complete(engine)
        setField(service, "userDictionaryRepository", userDictRepo)
        val adapter = SuggestionAdapter()
        setField(service, "suggestionAdapter", adapter)

        val voiceView = VoiceKeyboardView(themedCtx)
        IMEService::class.java
            .getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
            .apply { isAccessible = true }
            .invoke(service, voiceView)

        // 1. Voice recognition finalizes with 3 N-best candidates: 科学 / 化学 / 価額
        val handleFinalized = IMEService::class.java.getDeclaredMethod(
            "handleFinalizedVoiceSegment",
            String::class.java,
            List::class.java,
            String::class.java,
            VoiceInputSettings::class.java,
        ).apply { isAccessible = true }
        handleFinalized.invoke(
            service,
            "科学",
            listOf("科学", "化学", "価額"),
            "ja-JP",
            VoiceInputSettings(readingCandidatesEnabled = true),
        )
        val startDeadline = System.nanoTime() + 3_000_000_000L
        while (!started.isCompleted && System.nanoTime() < startDeadline) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
        assertTrue(started.isCompleted)
        assertEquals(listOf("科学", "化学", "価額"), adapter.suggestions.map { it.string })

        // 2. Before reading estimation finishes, press Space 3 times -> select "価額" (index 2).
        voiceView.listener!!.onSpaceClick()
        voiceView.listener!!.onSpaceClick()
        voiceView.listener!!.onSpaceClick()
        assertEquals("価額", lastComposing)
        assertEquals(3, getField(service, "suggestionClickNum"))

        // 3. Reading estimation finishes -> exact NG word "化学" is removed; "価額" shifts from index 2 to 1.
        gate.complete(Unit)
        awaitVoiceCandidateJobOnMainLooper(service)

        assertEquals(listOf("科学", "価額", "下顎", "かがく"), adapter.suggestions.map { it.string })
        assertEquals(2, getField(service, "suggestionClickNum"))
        assertEquals("価額", lastComposing)

        // 4. Enter must commit "価額", NOT "下顎".
        voiceView.listener!!.onEnterClick()
        assertEquals(listOf("価額"), committed)
    }

    @Test
    fun asyncRemovalOfCurrentlySelectedCandidateResyncsEditorDisplayAndEnterCommit() {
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
        setField(service, "voiceKeyboardLanguage", "ja-JP")
        setField(service, "isNgWordEnable", true)
        @Suppress("UNCHECKED_CAST")
        val ngWordsFlow = getField(service, "_ngWordsList") as MutableStateFlow<List<com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord>>
        ngWordsFlow.value = listOf(
            com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord(
                id = 1,
                yomi = "かがく",
                tango = "化学",
                matchMode = com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWordMatchMode.EXACT,
            ),
        )

        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val engine = Mockito.mock(
            com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine::class.java,
            Mockito.withSettings().defaultAnswer { invocation ->
                when (invocation.method.name) {
                    "estimateReadingFromSurface" -> {
                        started.complete(Unit)
                        kotlinx.coroutines.runBlocking { gate.await() }
                        com.kazumaproject.markdownhelperkeyboard.converter.reverse.EstimatedReadingResult(
                            reading = "かがく",
                            containsEstimatedKanji = true,
                            hadUnknownKanji = false,
                        )
                    }
                    "getCandidates" -> listOf(
                        Candidate(string = "科学", type = 1, length = 3u, score = 100, yomi = "かがく", fullLength = 3),
                        Candidate(string = "化学", type = 1, length = 3u, score = 101, yomi = "かがく", fullLength = 3),
                        Candidate(string = "価額", type = 1, length = 3u, score = 102, yomi = "かがく", fullLength = 3),
                    )
                    else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
                }
            },
        )
        val userDictRepo = Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java)
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .complete(engine)
        setField(service, "userDictionaryRepository", userDictRepo)
        val adapter = SuggestionAdapter()
        setField(service, "suggestionAdapter", adapter)

        val voiceView = VoiceKeyboardView(themedCtx)
        IMEService::class.java
            .getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
            .apply { isAccessible = true }
            .invoke(service, voiceView)

        val handleFinalized = IMEService::class.java.getDeclaredMethod(
            "handleFinalizedVoiceSegment",
            String::class.java,
            List::class.java,
            String::class.java,
            VoiceInputSettings::class.java,
        ).apply { isAccessible = true }
        handleFinalized.invoke(
            service,
            "科学",
            listOf("科学", "化学", "価額"),
            "ja-JP",
            VoiceInputSettings(readingCandidatesEnabled = true),
        )
        val startDeadline = System.nanoTime() + 3_000_000_000L
        while (!started.isCompleted && System.nanoTime() < startDeadline) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
        assertTrue(started.isCompleted)

        // Select "化学" (index 1), which will be removed once exact NG filtering runs.
        voiceView.listener!!.onSpaceClick()
        voiceView.listener!!.onSpaceClick()
        assertEquals("化学", lastComposing)

        gate.complete(Unit)
        awaitVoiceCandidateJobOnMainLooper(service)

        assertEquals(listOf("科学", "価額", "かがく"), adapter.suggestions.map { it.string })
        assertEquals(1, getField(service, "suggestionClickNum"))
        assertEquals("科学", lastComposing)

        voiceView.listener!!.onEnterClick()
        assertEquals(listOf("科学"), committed)
    }

    @Test
    fun kanjiSurfaceCandidatePathsForwardPredictionConfig() {
        val fakeIc = object : BaseInputConnection(
            View(ApplicationProvider.getApplicationContext()),
            false,
        ) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = true
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = true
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
        setField(service, "voiceKeyboardLanguage", "ja-JP")
        setField(service, "currentInputModeForSession", InputMode.ModeJapanese)

        val configured = com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig(
            japanesePredictionEnabled = false,
            showEmojiCandidates = false,
            showEmoticonCandidates = false,
            showSymbolCandidates = false,
            blockForEnglishGrammar = true,
        )
        setField(service, "predictionConfig", configured)

        val capturedConfigs = mutableListOf<com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig>()
        val engine = Mockito.mock(
            com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine::class.java,
            Mockito.withSettings().defaultAnswer { invocation ->
                when (invocation.method.name) {
                    "estimateReadingFromSurface" -> {
                        com.kazumaproject.markdownhelperkeyboard.converter.reverse.EstimatedReadingResult(
                            reading = "ねこ",
                            containsEstimatedKanji = true,
                            hadUnknownKanji = false,
                        )
                    }
                    "getCandidates" -> {
                        val passedConfig = invocation.arguments.filterIsInstance<
                            com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
                        >().first()
                        capturedConfigs.add(passedConfig)
                        listOf(
                            Candidate(string = "猫", type = 1, length = 2u, score = 100, yomi = "ねこ", fullLength = 2),
                            Candidate(string = "ネコ", type = 3, length = 2u, score = 101, yomi = "ねこ", fullLength = 2),
                        )
                    }
                    else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
                }
            },
        )
        val userDictRepo = Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java)
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .complete(engine)
        setField(service, "userDictionaryRepository", userDictRepo)
        val adapter = SuggestionAdapter()
        setField(service, "suggestionAdapter", adapter)
        setField(
            service,
            "listAdapter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
        )

        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as MutableStateFlow<String>
        mutableInput.value = "猫"

        // 1. Candidate refresh path (setSuggestionOnView -> setCandidatesForKanjiSurface)
        kotlinx.coroutines.runBlocking {
            val method = IMEService::class.java.getDeclaredMethod(
                "setSuggestionOnView",
                String::class.java,
                MainLayoutBinding::class.java,
                Long::class.javaPrimitiveType,
                kotlin.coroutines.Continuation::class.java,
            ).apply { isAccessible = true }
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
                method.invoke(service, "猫", mainBinding, 0L, cont)
            }
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        // 2. Finalized voice segment path
        val handleFinalized = IMEService::class.java.getDeclaredMethod(
            "handleFinalizedVoiceSegment",
            String::class.java,
            List::class.java,
            String::class.java,
            VoiceInputSettings::class.java,
        ).apply { isAccessible = true }
        handleFinalized.invoke(
            service,
            "猫",
            listOf("猫"),
            "ja-JP",
            VoiceInputSettings(readingCandidatesEnabled = true),
        )
        awaitVoiceCandidateJobOnMainLooper(service)

        // 3. On-demand space conversion path
        val launchOnDemand = IMEService::class.java.getDeclaredMethod(
            "launchVoiceOnDemandConversion",
            MainLayoutBinding::class.java,
            com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding::class.java,
            String::class.java,
            Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        launchOnDemand.invoke(service, mainBinding, null, "猫", true)
        awaitVoiceCandidateJobOnMainLooper(service)

        val expected = configured.copy(blockForEnglishGrammar = false)
        assertEquals(3, capturedConfigs.size)
        capturedConfigs.forEach { passed ->
            assertEquals(expected, passed)
            assertFalse(passed.showEmojiCandidates)
            assertFalse(passed.showEmoticonCandidates)
            assertFalse(passed.showSymbolCandidates)
            assertFalse(passed.japanesePredictionEnabled)
        }
    }

    @Test
    fun voiceKanjiCandidateRefreshRespectsShowEmojiPreferenceWithBundledDictionary() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val fakeIc = object : BaseInputConnection(View(context), false) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = true
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = true
        }
        val themedCtx = ContextThemeWrapper(context, R.style.Theme_MarkdownKeyboard)
        val service = createAttachedService(themedCtx, fakeIc)
        val mainBinding = MainLayoutBinding.inflate(LayoutInflater.from(themedCtx))
        setField(service, "mainLayoutBinding", mainBinding)
        @Suppress("UNCHECKED_CAST")
        val modeFlow = getField(service, "_tenKeyQWERTYMode") as MutableStateFlow<TenKeyQWERTYMode>
        modeFlow.value = TenKeyQWERTYMode.Voice
        setField(service, "voiceKeyboardLanguage", "ja-JP")
        setField(service, "currentInputModeForSession", InputMode.ModeJapanese)

        val store = com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore(
            context,
            com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator(),
        )
        val resolver = com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver(context, store)
        val reader = com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader(resolver, store)

        val sysTango = reader.loadLouds(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.SYSTEM_TANGO)
        val sysYomi = reader.loadLoudsWithTermId(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.SYSTEM_YOMI)
        val sysToken = reader.loadTokenArray(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.SYSTEM_TOKEN)
        val singleTango = reader.loadLouds(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.SINGLE_KANJI_TANGO)
        val singleYomi = reader.loadLoudsWithTermId(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.SINGLE_KANJI_YOMI)
        val singleToken = reader.loadTokenArray(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.SINGLE_KANJI_TOKEN)
        val emojiTango = reader.loadLouds(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.EMOJI_TANGO)
        val emojiYomi = reader.loadLoudsWithTermId(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.EMOJI_YOMI)
        val emojiToken = reader.loadTokenArray(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.EMOJI_TOKEN)
        val emoticonTango = reader.loadLouds(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.EMOTICON_TANGO)
        val emoticonYomi = reader.loadLoudsWithTermId(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.EMOTICON_YOMI)
        val emoticonToken = reader.loadTokenArray(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.EMOTICON_TOKEN)
        val symbolTango = reader.loadLouds(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.SYMBOL_TANGO)
        val symbolYomi = reader.loadLoudsWithTermId(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.SYMBOL_YOMI)
        val symbolToken = reader.loadTokenArray(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.SYMBOL_TOKEN)
        val readingTango = reader.loadLouds(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.READING_CORRECTION_TANGO)
        val readingYomi = reader.loadLoudsWithTermId(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.READING_CORRECTION_YOMI)
        val readingToken = reader.loadTokenArray(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.READING_CORRECTION_TOKEN)
        val kotowazaTango = reader.loadLouds(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.KOTOWAZA_TANGO)
        val kotowazaYomi = reader.loadLoudsWithTermId(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.KOTOWAZA_YOMI)
        val kotowazaToken = reader.loadTokenArray(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey.KOTOWAZA_TOKEN)

        val engine = com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine()
        engine.setDictionaryBinaryReader(reader)
        engine.buildEngine(
            graphBuilder = com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder(),
            findPath = com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath(),
            connectionMatrix = reader.loadConnectionMatrix(),
            systemTangoTrie = sysTango,
            systemYomiTrie = sysYomi,
            systemTokenArray = sysToken,
            systemSuccinctBitVectorLBSYomi = reader.loadSystemYomiLbsIndex(sysYomi),
            systemSuccinctBitVectorIsLeafYomi = reader.loadSystemYomiLeafIndex(sysYomi),
            systemSuccinctBitVectorTokenArray = reader.loadSystemTokenIndex(sysToken),
            systemSuccinctBitVectorTangoLBS = reader.loadSystemTangoLbsIndex(sysTango),
            singleKanjiTangoTrie = singleTango,
            singleKanjiYomiTrie = singleYomi,
            singleKanjiTokenArray = singleToken,
            singleKanjiSuccinctBitVectorLBSYomi = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(singleYomi.LBS),
            singleKanjiSuccinctBitVectorIsLeafYomi = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(singleYomi.isLeaf),
            singleKanjiSuccinctBitVectorTokenArray = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(singleToken.bitvector),
            singleKanjiSuccinctBitVectorTangoLBS = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(singleTango.LBS),
            emojiTangoTrie = emojiTango,
            emojiYomiTrie = emojiYomi,
            emojiTokenArray = emojiToken,
            emojiSuccinctBitVectorLBSYomi = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(emojiYomi.LBS),
            emojiSuccinctBitVectorIsLeafYomi = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(emojiYomi.isLeaf),
            emojiSuccinctBitVectorTokenArray = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(emojiToken.bitvector),
            emojiSuccinctBitVectorTangoLBS = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(emojiTango.LBS),
            emoticonTangoTrie = emoticonTango,
            emoticonYomiTrie = emoticonYomi,
            emoticonTokenArray = emoticonToken,
            emoticonSuccinctBitVectorLBSYomi = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(emoticonYomi.LBS),
            emoticonSuccinctBitVectorIsLeafYomi = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(emoticonYomi.isLeaf),
            emoticonSuccinctBitVectorTokenArray = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(emoticonToken.bitvector),
            emoticonSuccinctBitVectorTangoLBS = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(emoticonTango.LBS),
            symbolTangoTrie = symbolTango,
            symbolYomiTrie = symbolYomi,
            symbolTokenArray = symbolToken,
            symbolSuccinctBitVectorLBSYomi = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(symbolYomi.LBS),
            symbolSuccinctBitVectorIsLeafYomi = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(symbolYomi.isLeaf),
            symbolSuccinctBitVectorTokenArray = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(symbolToken.bitvector),
            symbolSuccinctBitVectorTangoLBS = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(symbolTango.LBS),
            readingCorrectionTangoTrie = readingTango,
            readingCorrectionYomiTrie = readingYomi,
            readingCorrectionTokenArray = readingToken,
            readingCorrectionSuccinctBitVectorLBSYomi = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(readingYomi.LBS),
            readingCorrectionSuccinctBitVectorIsLeafYomi = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(readingYomi.isLeaf),
            readingCorrectionSuccinctBitVectorTokenArray = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(readingToken.bitvector),
            readingCorrectionSuccinctBitVectorTangoLBS = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(readingTango.LBS),
            kotowazaTangoTrie = kotowazaTango,
            kotowazaYomiTrie = kotowazaYomi,
            kotowazaTokenArray = kotowazaToken,
            kotowazaSuccinctBitVectorLBSYomi = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(kotowazaYomi.LBS),
            kotowazaSuccinctBitVectorIsLeafYomi = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(kotowazaYomi.isLeaf),
            kotowazaSuccinctBitVectorTokenArray = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(kotowazaToken.bitvector),
            kotowazaSuccinctBitVectorTangoLBS = com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector(kotowazaTango.LBS),
            engineEngine = com.kazumaproject.markdownhelperkeyboard.converter.engine.EnglishEngine(),
        )

        val userDictRepo = Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java)
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .complete(engine)
        setField(service, "userDictionaryRepository", userDictRepo)
        val adapter = SuggestionAdapter()
        setField(service, "suggestionAdapter", adapter)
        setField(
            service,
            "listAdapter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
        )
        @Suppress("UNCHECKED_CAST")
        val mutableInput = getField(service, "_inputString") as MutableStateFlow<String>
        mutableInput.value = "猫"

        val setSuggestionMethod = IMEService::class.java.getDeclaredMethod(
            "setSuggestionOnView",
            String::class.java,
            MainLayoutBinding::class.java,
            Long::class.javaPrimitiveType,
            kotlin.coroutines.Continuation::class.java,
        ).apply { isAccessible = true }

        val catEmojis = setOf("🐈", "🐱", "🐾", "🐈‍⬛", "😸", "😹", "😺", "😻", "😼", "😽", "😾", "😿", "🙀")

        // 1. With showEmojiCandidates = false -> emoji candidates must be omitted.
        setField(
            service,
            "predictionConfig",
            com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig(
                showEmojiCandidates = false,
            ),
        )
        kotlinx.coroutines.runBlocking {
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
                setSuggestionMethod.invoke(service, "猫", mainBinding, 0L, cont)
            }
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val candidatesWithoutEmoji = adapter.suggestions.map { it.string }
        assertTrue("Expected reading candidate 'ねこ' in $candidatesWithoutEmoji", "ねこ" in candidatesWithoutEmoji)
        assertTrue(
            "Expected no cat emoji candidates when showEmojiCandidates=false, got $candidatesWithoutEmoji",
            candidatesWithoutEmoji.none { it in catEmojis },
        )

        // 2. With showEmojiCandidates = true -> emoji candidates should be present.
        setField(
            service,
            "predictionConfig",
            com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig(
                showEmojiCandidates = true,
            ),
        )
        kotlinx.coroutines.runBlocking {
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
                setSuggestionMethod.invoke(service, "猫", mainBinding, 0L, cont)
            }
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val candidatesWithEmoji = adapter.suggestions.map { it.string }
        assertTrue(
            "Expected at least one cat emoji candidate when showEmojiCandidates=true, got $candidatesWithEmoji",
            candidatesWithEmoji.any { it in catEmojis },
        )
    }

    @Test
    fun languageToggleJpToEnWhileListeningAndHenkanCommitsSelectedConversion() {
        val committed = mutableListOf<String>()
        val fakeIc = object : BaseInputConnection(View(ApplicationProvider.getApplicationContext()), false) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = true
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.add(text?.toString().orEmpty())
                return true
            }

            override fun finishComposingText(): Boolean = true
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
        setField(service, "voiceKeyboardLanguage", "ja-JP")

        @Suppress("UNCHECKED_CAST")
        val inputFlow = getField(service, "_inputString") as MutableStateFlow<String>
        inputFlow.value = "きょう"
        val adapter = SuggestionAdapter().apply {
            suggestions = listOf(
                Candidate(string = "今日", type = 1, length = 3u, score = 100, yomi = "きょう", fullLength = 3),
                Candidate(string = "京", type = 1, length = 3u, score = 110, yomi = "きょう", fullLength = 3),
            )
        }
        setField(service, "suggestionAdapter", adapter)
        (getField(service, "isHenkan") as AtomicBoolean).set(true)
        setField(service, "suggestionClickNum", 1)

        val mockController = Mockito.mock(SystemVoiceInputSessionController::class.java)
        Mockito.`when`(mockController.isActive).thenReturn(true)
        setField(service, "systemVoiceInputSessionController", mockController)

        val voiceView = VoiceKeyboardView(themedCtx)
        IMEService::class.java
            .getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
            .apply { isAccessible = true }
            .invoke(service, voiceView)

        voiceView.listener!!.onLanguageToggleClick()

        assertEquals("en-US", getField(service, "voiceKeyboardLanguage"))
        assertFalse((getField(service, "isHenkan") as AtomicBoolean).get())
        assertEquals("", inputFlow.value)
        assertEquals(
            "Expected converted kanji '今日' (not raw 'きょう') to be committed once on JP->EN toggle while listening",
            listOf("今日"),
            committed,
        )
    }

    @Test
    fun languageToggleJpToEnWhileListeningAndHenkanStaysSyncedWhenRestartReturnsEarly() {
        val committed = mutableListOf<String>()
        val fakeIc = object : BaseInputConnection(View(ApplicationProvider.getApplicationContext()), false) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = true
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                committed.add(text?.toString().orEmpty())
                return true
            }

            override fun finishComposingText(): Boolean = true
        }
        val themedCtx = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        val service = createAttachedService(themedCtx, fakeIc)
        // Leave mainLayoutBinding null so startVoiceInput() is skipped after cancelVoiceInput().
        @Suppress("UNCHECKED_CAST")
        val modeFlow = getField(service, "_tenKeyQWERTYMode") as MutableStateFlow<TenKeyQWERTYMode>
        modeFlow.value = TenKeyQWERTYMode.Voice
        setField(service, "voiceKeyboardLanguage", "ja-JP")

        @Suppress("UNCHECKED_CAST")
        val inputFlow = getField(service, "_inputString") as MutableStateFlow<String>
        inputFlow.value = "かがく"
        val adapter = SuggestionAdapter().apply {
            suggestions = listOf(
                Candidate(string = "科学", type = 1, length = 3u, score = 100, yomi = "かがく", fullLength = 3),
                Candidate(string = "化学", type = 1, length = 3u, score = 101, yomi = "かがく", fullLength = 3),
            )
        }
        setField(service, "suggestionAdapter", adapter)
        (getField(service, "isHenkan") as AtomicBoolean).set(true)
        setField(service, "suggestionClickNum", 2)

        val mockController = Mockito.mock(SystemVoiceInputSessionController::class.java)
        Mockito.`when`(mockController.isActive).thenReturn(true)
        setField(service, "systemVoiceInputSessionController", mockController)

        val voiceView = VoiceKeyboardView(themedCtx)
        IMEService::class.java
            .getDeclaredMethod("configureVoiceView", VoiceKeyboardView::class.java)
            .apply { isAccessible = true }
            .invoke(service, voiceView)

        voiceView.listener!!.onLanguageToggleClick()

        assertEquals("en-US", getField(service, "voiceKeyboardLanguage"))
        assertFalse((getField(service, "isHenkan") as AtomicBoolean).get())
        assertEquals("", inputFlow.value)
        assertEquals(listOf("化学"), committed)
    }

    @Test
    fun clearPreeditAndConversionStateResetsVoiceDrawablesForTailOnlyPreedit() {
        val fakeIc = object : BaseInputConnection(View(ApplicationProvider.getApplicationContext()), false) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = true
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = true
        }
        val themedCtx = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        val service = createAttachedService(themedCtx, fakeIc)
        val mainBinding = MainLayoutBinding.inflate(LayoutInflater.from(themedCtx))
        setField(service, "mainLayoutBinding", mainBinding)
        val voiceView = mainBinding.inflateVoiceView()
        setField(service, "voiceKeyboardLanguage", "ja-JP")

        @Suppress("UNCHECKED_CAST")
        val inputFlow = getField(service, "_inputString") as MutableStateFlow<String>
        @Suppress("UNCHECKED_CAST")
        val tailRef = getField(service, "stringInTail") as java.util.concurrent.atomic.AtomicReference<String>
        inputFlow.value = ""
        tailRef.set("あ")

        val updateDrawables = IMEService::class.java
            .getDeclaredMethod("updateVoiceKeyboardKeyDrawables")
            .apply { isAccessible = true }
        updateDrawables.invoke(service)

        val isSpaceConvField = VoiceKeyboardView::class.java
            .getDeclaredField("spaceConversionMode")
            .apply { isAccessible = true }
        assertTrue(
            "Expected voice Space key to be in conversion mode for tail-only preedit",
            isSpaceConvField.getBoolean(voiceView),
        )

        val clearMethod = IMEService::class.java
            .getDeclaredMethod("clearPreeditAndConversionState", Function0::class.java)
            .apply { isAccessible = true }
        clearMethod.invoke(service, {})

        assertEquals("", tailRef.get())
        assertFalse(
            "Expected voice Space key conversion mode to clear after tail-only preedit reset",
            isSpaceConvField.getBoolean(voiceView),
        )
    }

    @Test
    fun setCandidatesForKanjiSurfaceResetsPhysicalHenkanSessionWhenNgFilterEmptiesResult() {
        var lastComposing = ""
        val fakeIc = object : BaseInputConnection(View(ApplicationProvider.getApplicationContext()), false) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                lastComposing = text?.toString().orEmpty()
                return true
            }

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = true
        }
        val themedCtx = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        val service = createAttachedService(themedCtx, fakeIc)
        val mainBinding = MainLayoutBinding.inflate(LayoutInflater.from(themedCtx))
        setField(service, "mainLayoutBinding", mainBinding)
        setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
        setField(service, "isNgWordEnable", true)
        @Suppress("UNCHECKED_CAST")
        val ngWordsFlow = getField(service, "_ngWordsList") as MutableStateFlow<List<com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord>>
        ngWordsFlow.value = listOf(
            com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord(
                id = 1,
                yomi = "きんそく",
                tango = "禁則",
                matchMode = com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWordMatchMode.EXACT,
            ),
            com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord(
                id = 2,
                yomi = "きんそく",
                tango = "きんそく",
                matchMode = com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWordMatchMode.EXACT,
            ),
        )
        @Suppress("UNCHECKED_CAST")
        val inputFlow = getField(service, "_inputString") as MutableStateFlow<String>
        inputFlow.value = "禁則"

        val engine = mockKanjiEngine(
            surface = "禁則",
            reading = "きんそく",
            converted = listOf(
                Candidate(string = "禁則", type = 1, length = 4u, score = 100, yomi = "きんそく", fullLength = 4),
            ),
        )
        val userDictRepo = Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java)
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .complete(engine)
        setField(service, "userDictionaryRepository", userDictRepo)
        val adapter = SuggestionAdapter().apply {
            suggestions = listOf(Candidate(string = "禁則", type = 1, length = 2u, score = 0))
        }
        setField(service, "suggestionAdapter", adapter)

        @Suppress("UNCHECKED_CAST")
        val physicalFlow = getField(service, "_physicalKeyboardEnable") as kotlinx.coroutines.flow.MutableSharedFlow<Boolean>
        assertTrue(physicalFlow.tryEmit(true))
        setField(
            service,
            "listAdapter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter(pageSize = 9),
        )

        // Press physical Space before the filtered candidates arrive.
        IMEService::class.java.getDeclaredMethod(
            "handleJapaneseSpaceFloating",
            MainLayoutBinding::class.java,
            String::class.java,
            List::class.java,
        ).apply { isAccessible = true }.invoke(service, mainBinding, "禁則", emptyList<Any>())
        assertTrue((getField(service, "isHenkan") as AtomicBoolean).get())
        assertNotNull(getField(service, "physicalCandidateCompositionSession"))
        assertNotNull(getField(service, "pendingPhysicalCandidatePreviewGeneration"))

        setField(service, "currentHighlightIndex", 0)
        lastComposing = "変換中プレビュー"

        kotlinx.coroutines.runBlocking {
            val method = IMEService::class.java.getDeclaredMethod(
                "setSuggestionOnView",
                String::class.java,
                MainLayoutBinding::class.java,
                Long::class.javaPrimitiveType,
                kotlin.coroutines.Continuation::class.java,
            ).apply { isAccessible = true }
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
                method.invoke(service, "禁則", mainBinding, 0L, cont)
            }
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        assertTrue("Expected empty suggestions after NG filtering", adapter.suggestions.isEmpty())
        assertFalse(
            "Expected isHenkan to reset when kanji surface candidates are filtered empty",
            (getField(service, "isHenkan") as AtomicBoolean).get(),
        )
        assertNull(
            "Expected physicalCandidateCompositionSession to clear",
            getField(service, "physicalCandidateCompositionSession"),
        )
        assertNull(
            "Expected pendingPhysicalCandidatePreviewGeneration to clear",
            getField(service, "pendingPhysicalCandidatePreviewGeneration"),
        )
        assertEquals(
            androidx.recyclerview.widget.RecyclerView.NO_POSITION,
            getField(service, "currentHighlightIndex"),
        )
        assertEquals("禁則", lastComposing)
    }

    @Test
    fun setCandidatesForKanjiSurfaceAppliesNgFilterWhenEngineUnavailable() {
        val fakeIc = object : BaseInputConnection(View(ApplicationProvider.getApplicationContext()), false) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = true
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = true
        }
        val themedCtx = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        val service = createAttachedService(themedCtx, fakeIc)
        val mainBinding = MainLayoutBinding.inflate(LayoutInflater.from(themedCtx))
        setField(service, "mainLayoutBinding", mainBinding)
        setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
        setField(service, "isNgWordEnable", true)
        @Suppress("UNCHECKED_CAST")
        val ngWordsFlow = getField(service, "_ngWordsList") as MutableStateFlow<List<com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord>>
        ngWordsFlow.value = listOf(
            com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord(
                id = 1,
                yomi = "禁則",
                tango = "禁則",
                matchMode = com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWordMatchMode.EXACT,
            ),
        )
        @Suppress("UNCHECKED_CAST")
        val inputFlow = getField(service, "_inputString") as MutableStateFlow<String>
        inputFlow.value = "禁則"

        // Complete engine deferred exceptionally so awaitKanaKanjiEngineOrNull() returns null.
        @Suppress("UNCHECKED_CAST")
        (getField(service, "kanaKanjiEngineReady") as kotlinx.coroutines.CompletableDeferred<com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine>)
            .completeExceptionally(IllegalStateException("engine unavailable"))
        setField(
            service,
            "userDictionaryRepository",
            Mockito.mock(com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository::class.java),
        )
        val adapter = SuggestionAdapter().apply {
            suggestions = listOf(Candidate(string = "禁則", type = 1, length = 2u, score = 0))
        }
        setField(service, "suggestionAdapter", adapter)

        kotlinx.coroutines.runBlocking {
            val method = IMEService::class.java.getDeclaredMethod(
                "setSuggestionOnView",
                String::class.java,
                MainLayoutBinding::class.java,
                Long::class.javaPrimitiveType,
                kotlin.coroutines.Continuation::class.java,
            ).apply { isAccessible = true }
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
                method.invoke(service, "禁則", mainBinding, 0L, cont)
            }
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        assertTrue(
            "Expected NG word to be filtered even when KanaKanjiEngine is unavailable, got ${adapter.suggestions}",
            adapter.suggestions.isEmpty(),
        )
    }

    private fun mockKanjiEngine(
        surface: String,
        reading: String,
        converted: List<Candidate>,
    ): com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine =
        Mockito.mock(
            com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine::class.java,
            Mockito.withSettings().defaultAnswer { invocation ->
                when (invocation.method.name) {
                    "estimateReadingFromSurface" -> {
                        if (invocation.arguments.firstOrNull() == surface) {
                            com.kazumaproject.markdownhelperkeyboard.converter.reverse.EstimatedReadingResult(
                                reading = reading,
                                containsEstimatedKanji = true,
                                hadUnknownKanji = false,
                            )
                        } else {
                            null
                        }
                    }
                    "getCandidates" -> {
                        if (invocation.arguments.firstOrNull() == reading) converted else emptyList<Candidate>()
                    }
                    else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
                }
            },
        )

    private fun awaitVoiceCandidateJobOnMainLooper(service: IMEService) {
        val job = getField(service, "voiceCandidateJob") as? kotlinx.coroutines.Job ?: return
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!job.isCompleted && System.nanoTime() < deadline) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue("Timed out waiting for voiceCandidateJob", job.isCompleted)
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

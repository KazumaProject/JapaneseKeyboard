package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.text.InputType
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_ENGLISH
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.EnglishEngine
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryResult
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EnglishFirstInputWarmupTest {
    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext<Context>(),
        R.style.Theme_MarkdownKeyboard,
    )
    private lateinit var service: IMEService
    private lateinit var englishEngine: EnglishEngine

    @Before
    fun setUp() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        preferences.edit().clear().commit()
        AppPreference.init(context)
        englishEngine = mock()
        service = spy(IMEService().also {
            Reflect.callInstanceMethod<Unit>(
                it,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, context),
            )
            it.appPreference = AppPreference
            it.englishEngine = englishEngine
            Reflect.setField(it, "runtimeInputSharedPreferences", preferences)
        })
        doReturn(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT })
            .whenever(service).getCurrentInputEditorInfo()
    }

    @After
    fun tearDown() {
        listOf("scope", "ioScope").forEach { Reflect.getField<CoroutineScope>(service, it).cancel() }
        Reflect.getField<ExecutorCoroutineDispatcher>(service, "kanaKanjiConversionDispatcher").close()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    @Test
    fun switchingToEnglishModeWarmsEnglishEngineAcrossKeyboardModes() {
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Default
        Reflect.callInstanceMethod<Unit>(
            service,
            "setCurrentInputModeForSession",
            ClassParameter.from(InputMode::class.java, InputMode.ModeEnglish),
        )
        verify(englishEngine).warmUpDictionariesAsync(eq(true))
    }

    @Test
    fun tenKeyEnglishModeSwitchWarmsEnglishEngineWithoutQwertyAutoSwitch() {
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Default
        Reflect.setField(service, "tenkeyQWERTYSwitchNumber", false)
        val mainView = MainLayoutBinding.inflate(LayoutInflater.from(context))
        Reflect.setField(service, "mainLayoutBinding", mainView)

        Reflect.callInstanceMethod<Unit>(
            service,
            "handleTenKeyInputModeChanged",
            ClassParameter.from(InputMode::class.java, InputMode.ModeEnglish),
            ClassParameter.from(MainLayoutBinding::class.java, mainView),
        )
        verify(englishEngine).warmUpDictionariesAsync(eq(true))
    }

    @Test
    fun passwordEditorSkipsEnglishEngineWarmup() {
        doReturn(
            EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            },
        ).whenever(service).getCurrentInputEditorInfo()

        Reflect.callInstanceMethod<Unit>(
            service,
            "setCurrentInputModeForSession",
            ClassParameter.from(InputMode::class.java, InputMode.ModeEnglish),
        )
        verify(englishEngine, never()).warmUpDictionariesAsync(any())
    }

    @Test
    fun englishModeServesCandidatesDirectlyWhileCoreKanaKanjiEngineIsStillLoading() = runBlocking {
        whenever(
            englishEngine.getConversionCandidates(
                input = eq("hello"),
                legacyInput = eq("hello"),
                enableTypoCorrection = any(),
                enablePrediction = eq(true),
                prefixMode = eq(true),
                fallback = any(),
                blockForGrammar = eq(false),
            ),
        ).thenReturn(
            listOf(
                Candidate("hello", CANDIDATE_TYPE_ENGLISH, 5u, 500),
                Candidate("Hello", CANDIDATE_TYPE_ENGLISH, 5u, 1000),
            ),
        )

        Reflect.setField(service, "currentInputModeForSession", InputMode.ModeEnglish)
        val result = Reflect.callInstanceMethod<KanaKanjiQueryResult>(
            service,
            "queryEnglishEngineWhileCoreStarting",
            ClassParameter.from(String::class.java, "hello"),
            ClassParameter.from(CandidateQueryMode::class.java, CandidateQueryMode.PREDICTION),
        )

        assertTrue(result.candidates.any { it.string == "hello" })
        assertTrue(result.candidates.any { it.string == "Hello" })
        assertTrue(result.candidates.any { it.string == "ｈｅｌｌｏ" })
    }
}

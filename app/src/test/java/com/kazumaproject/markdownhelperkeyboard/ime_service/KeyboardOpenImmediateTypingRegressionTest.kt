package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.inputmethod.InputConnection
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshCoordinator
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRequestTracker
import com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateReranker
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.spy
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyboardOpenImmediateTypingRegressionTest {

    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext<Context>(),
        R.style.Theme_MarkdownKeyboard,
    )
    private lateinit var service: IMEService

    @Before
    fun setUp() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
        service = IMEService().also {
            Reflect.callInstanceMethod<Unit>(
                it,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, context),
            )
            it.appPreference = AppPreference
        }
    }

    @After
    fun tearDown() {
        listOf("scope", "ioScope").forEach { Reflect.getField<CoroutineScope>(service, it).cancel() }
        Reflect.getField<ExecutorCoroutineDispatcher>(service, "kanaKanjiConversionDispatcher").close()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    @Test
    fun warmOpenCreatesSessionSynchronouslyAndNeverDropsImmediateTyping() {
        val mockEngine = mock<KanaKanjiEngine>()
        whenever(mockEngine.isSystemUserDictionaryInitialized()).thenReturn(true)
        whenever(mockEngine.isInitialOptionalDictionaryStateLoaded()).thenReturn(true)
        Reflect.setField(service, "kanaKanjiEngine", mockEngine)
        Reflect.getField<CompletableDeferred<KanaKanjiEngine>>(service, "kanaKanjiEngineReady")
            .complete(mockEngine)
        Reflect.setField(service, "isInputViewActive", true)

        val prefs = ImePreferencesSnapshot.from(
            appPreference = AppPreference,
            dictionarySourceResolver = mock(),
            customThemeCandidateItemPressedBgColorDefault = 0,
        )
        Reflect.callInstanceMethod<Unit>(
            service,
            "replaceKanaKanjiConversionSession",
            ClassParameter.from(KanaKanjiConversionSession::class.java, null),
        )
        val tracker = Reflect.getField<CandidateRequestTracker>(service, "candidateRequestTracker")
        val coord = Reflect.getField<CandidateRefreshCoordinator>(service, "candidateRefreshCoordinator")
        tracker.restart(ConversionBackend.INCREMENTAL_SESSION, 0L)
        coord.restart()

        val sessionId = Reflect.getField<Long>(service, "flickPreviewEditorSessionId")
        Reflect.callInstanceMethod<Unit>(
            service,
            "activateKanaKanjiEngineWhenReady",
            ClassParameter.from(ImePreferencesSnapshot::class.java, prefs),
            ClassParameter.from(Long::class.javaPrimitiveType, sessionId),
        )

        // Session must already be installed synchronously (no deferred next-frame restart race).
        assertNotNull(Reflect.getField<KanaKanjiConversionSession?>(service, "kanaKanjiConversionSession"))

        // User immediately types right after onStartInput().
        val inputFlow = Reflect.getField<MutableStateFlow<String>>(service, "_inputString")
        inputFlow.value = "あいう"
        coord.request("あいう", CandidateShowFlag.Updating)
        val userToken = tracker.begin("あいう", CandidateQueryMode.NO_TAB_DEFAULT, ConversionBackend.INCREMENTAL_SESSION, 0L)

        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(CandidateShowFlag.Updating, coord.requests.value.flag)
        assertEquals("あいう", coord.requests.value.input)
        assertTrue("User token must remain valid after activation", tracker.isCurrent(userToken))
    }

    @Test
    fun coldOpenPreservesImmediateTypingAndSurvivesInputViewScopeRestart() = runBlocking {
        val mockEngine = mock<KanaKanjiEngine>()
        whenever(mockEngine.isSystemUserDictionaryInitialized()).thenReturn(true)
        whenever(mockEngine.isInitialOptionalDictionaryStateLoaded()).thenReturn(true)
        Reflect.setField(service, "isInputViewActive", true)

        val prefs = ImePreferencesSnapshot.from(
            appPreference = AppPreference,
            dictionarySourceResolver = mock(),
            customThemeCandidateItemPressedBgColorDefault = 0,
        )
        val tracker = Reflect.getField<CandidateRequestTracker>(service, "candidateRequestTracker")
        val coord = Reflect.getField<CandidateRefreshCoordinator>(service, "candidateRefreshCoordinator")
        tracker.restart(ConversionBackend.INCREMENTAL_SESSION, 0L)
        coord.restart()

        val sessionId = Reflect.getField<Long>(service, "flickPreviewEditorSessionId")
        Reflect.callInstanceMethod<Unit>(
            service,
            "activateKanaKanjiEngineWhenReady",
            ClassParameter.from(ImePreferencesSnapshot::class.java, prefs),
            ClassParameter.from(Long::class.javaPrimitiveType, sessionId),
        )

        // Simulate onCreateInputView() cancelling UI scope children while engine is still loading.
        Reflect.getField<CoroutineScope>(service, "scope").coroutineContext.cancelChildren()

        // User starts typing immediately before engine completes.
        val inputFlow = Reflect.getField<MutableStateFlow<String>>(service, "_inputString")
        inputFlow.value = "あいう"
        coord.request("あいう", CandidateShowFlag.Updating)
        val userToken = tracker.begin("あいう", CandidateQueryMode.NO_TAB_DEFAULT, ConversionBackend.INCREMENTAL_SESSION, 0L)

        // Engine finishes loading.
        Reflect.setField(service, "kanaKanjiEngine", mockEngine)
        Reflect.getField<CompletableDeferred<KanaKanjiEngine>>(service, "kanaKanjiEngineReady")
            .complete(mockEngine)

        val activationJob = Reflect.getField<Job?>(service, "kanaKanjiEngineActivationJob")!!
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!activationJob.isCompleted && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("Activation job must complete even after scope.cancelChildren()", activationJob.isCompleted)
        assertNotNull(Reflect.getField<KanaKanjiConversionSession?>(service, "kanaKanjiConversionSession"))
        assertEquals(CandidateShowFlag.Updating, coord.requests.value.flag)
        assertEquals("あいう", coord.requests.value.input)
        assertTrue("Active user token must not be invalidated when cold engine finishes", tracker.isCurrent(userToken))
    }

    @Test
    fun doublePrewarmFromStartInputViewAndWindowShownDeduplicatesToSingleRun() = runBlocking {
        val prewarmCalls = AtomicInteger(0)
        val nazunaSyncCalls = AtomicInteger(0)
        val mockEngine = mock<KanaKanjiEngine>()
        whenever(mockEngine.prewarmNativeEngine()).doAnswer {
            prewarmCalls.incrementAndGet()
            Thread.sleep(30)
        }
        val mockReranker = mock<CandidateReranker>()
        whenever(mockReranker.isReady).thenReturn(false)
        whenever(mockReranker.syncEnabled(any())).doAnswer {
            nazunaSyncCalls.incrementAndGet()
            Thread.sleep(30)
            true
        }
        Reflect.setField(service, "kanaKanjiEngine", mockEngine)
        Reflect.getField<CompletableDeferred<KanaKanjiEngine>>(service, "kanaKanjiEngineReady")
            .complete(mockEngine)
        Reflect.setField(service, "candidateReranker\$delegate", lazyOf(mockReranker))
        Reflect.setField(service, "enableTypoCorrectionJapaneseFlickKeyboardPreference", false)

        Reflect.callInstanceMethod<Unit>(service, "cancelIdleMemoryReleaseAndPrewarm")
        Reflect.callInstanceMethod<Unit>(service, "cancelIdleMemoryReleaseAndPrewarm")

        val ioScope = Reflect.getField<CoroutineScope>(service, "ioScope")
        val deadline = System.nanoTime() + 5_000_000_000L
        while (ioScope.coroutineContext[Job]?.children?.any { !it.isCompleted } == true &&
            System.nanoTime() < deadline
        ) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }

        assertEquals(1, prewarmCalls.get())
        if (CandidateRerankerProvider.isSupported) {
            assertEquals(1, nazunaSyncCalls.get())
        }
    }

    @Test
    fun readRerankerContextCachesExtractedAnchorAcrossConsecutiveKeystrokes() {
        val ipcCalls = AtomicInteger(0)
        val ic = mock<InputConnection>()
        whenever(ic.getTextBeforeCursor(any(), any())).doAnswer {
            ipcCalls.incrementAndGet()
            "今日はにほん"
        }
        whenever(ic.getTextAfterCursor(any(), any())).doAnswer {
            ipcCalls.incrementAndGet()
            ""
        }
        val spyService = spy(service)
        doReturn(ic).`when`(spyService).getCurrentInputConnection()

        val phrase = "にほんごへんかん"
        for (len in 2..phrase.length) {
            Reflect.callInstanceMethod<Pair<String, String>>(
                spyService,
                "readRerankerContext",
                ClassParameter.from(String::class.java, phrase.substring(0, len)),
            )
        }

        assertEquals("Only initial before+after IPC should execute for the composing session", 2, ipcCalls.get())
    }

    @Test
    fun readRerankerContextDoesNotCacheFailedBinderIpcResult() {
        val ic = mock<InputConnection>()
        whenever(ic.getTextBeforeCursor(any(), any())).thenThrow(RuntimeException("transient binder failure"))
        whenever(ic.getTextAfterCursor(any(), any())).thenReturn("")
        val spyService = spy(service)
        doReturn(ic).`when`(spyService).getCurrentInputConnection()

        Reflect.callInstanceMethod<Pair<String, String>>(
            spyService,
            "readRerankerContext",
            ClassParameter.from(String::class.java, "にほん"),
        )

        val cachedAnchor = Reflect.getField<Pair<String, String>?>(spyService, "rerankerAnchorContext")
        assertEquals("Failed IPC must not poison rerankerAnchorContext", null, cachedAnchor)
    }
}

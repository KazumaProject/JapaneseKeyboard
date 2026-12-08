package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateReranker
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import dagger.Lazy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IMEServiceStartupStagingTest {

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
    fun startKanaKanjiEngineLoadCompletesReadyBeforeRunningPostCoreWarmup() = runBlocking {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val mockEngine = mock<KanaKanjiEngine>()
        whenever(mockEngine.prewarmNativeEngine()).doAnswer {
            val ready = Reflect.getField<CompletableDeferred<KanaKanjiEngine>>(service, "kanaKanjiEngineReady")
            assertTrue("kanaKanjiEngineReady must be complete before prewarmNativeEngine", ready.isCompleted)
            events += "prewarmNative"
        }
        val mockReranker = mock<CandidateReranker>()
        whenever(mockReranker.syncEnabled(any())).doAnswer {
            val ready = Reflect.getField<CompletableDeferred<KanaKanjiEngine>>(service, "kanaKanjiEngineReady")
            assertTrue("kanaKanjiEngineReady must be complete before Nazuna syncEnabled", ready.isCompleted)
            events += "nazunaSync"
            true
        }

        service.kanaKanjiEngineProvider = Lazy {
            events += "coreLoad"
            mockEngine
        }
        Reflect.setField(service, "candidateReranker\$delegate", lazyOf(mockReranker))
        Reflect.setField(service, "enableTypoCorrectionJapaneseFlickKeyboardPreference", false)
        Reflect.setField(service, "isInputViewActive", true)

        Reflect.callInstanceMethod<Unit>(service, "startKanaKanjiEngineLoad")
        val loadJob = Reflect.getField<Job?>(service, "kanaKanjiEngineLoadJob")!!
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!loadJob.isCompleted && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("kanaKanjiEngineLoadJob timed out", loadJob.isCompleted)

        val coreIdx = events.indexOf("coreLoad")
        val prewarmIdx = events.indexOf("prewarmNative")
        assertTrue("coreLoad must run", coreIdx >= 0)
        assertTrue("prewarmNative must run after coreLoad", prewarmIdx > coreIdx)
        if (CandidateRerankerProvider.isSupported) {
            val nazunaIdx = events.indexOf("nazunaSync")
            assertTrue("nazunaSync must run after prewarmNative", nazunaIdx > prewarmIdx)
        }
    }

    @Test
    fun cancelIdleMemoryReleaseSkipsAuxiliaryWarmupWhileCoreEngineIsNotReady() = runBlocking {
        val mockReranker = mock<CandidateReranker>()
        whenever(mockReranker.isReady).thenReturn(false)

        Reflect.setField(service, "candidateReranker\$delegate", lazyOf(mockReranker))
        Reflect.setField(service, "enableTypoCorrectionJapaneseFlickKeyboardPreference", true)

        // kanaKanjiEngineReady is intentionally incomplete (cold start state).
        Reflect.callInstanceMethod<Unit>(service, "cancelIdleMemoryReleaseAndPrewarm")
        val ioScope = Reflect.getField<CoroutineScope>(service, "ioScope")
        val deadline = System.nanoTime() + 2_000_000_000L
        while (ioScope.coroutineContext[Job]?.children?.any { !it.isCompleted } == true &&
            System.nanoTime() < deadline
        ) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        verify(mockReranker, never()).syncEnabled(any())
        assertNull(Reflect.getField<Any?>(service, "flickTypoCorrectorInstance"))
    }

    @Test
    fun cancelIdleMemoryReleasePrewarmsNativeEngineBeforeNazuna() = runBlocking {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val mockEngine = mock<KanaKanjiEngine>()
        whenever(mockEngine.prewarmNativeEngine()).doAnswer {
            events += "prewarmNative"
        }
        val mockReranker = mock<CandidateReranker>()
        whenever(mockReranker.isReady).thenReturn(false)
        whenever(mockReranker.syncEnabled(any())).doAnswer {
            events += "nazunaSync"
            true
        }

        Reflect.setField(service, "kanaKanjiEngine", mockEngine)
        Reflect.getField<CompletableDeferred<KanaKanjiEngine>>(service, "kanaKanjiEngineReady")
            .complete(mockEngine)
        Reflect.setField(service, "candidateReranker\$delegate", lazyOf(mockReranker))
        Reflect.setField(service, "enableTypoCorrectionJapaneseFlickKeyboardPreference", false)

        Reflect.callInstanceMethod<Unit>(service, "cancelIdleMemoryReleaseAndPrewarm")
        val ioScope = Reflect.getField<CoroutineScope>(service, "ioScope")
        val deadline = System.nanoTime() + 10_000_000_000L
        while (ioScope.coroutineContext[Job]?.children?.any { !it.isCompleted } == true &&
            System.nanoTime() < deadline
        ) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(
            "cancelIdleMemoryReleaseAndPrewarm jobs timed out",
            ioScope.coroutineContext[Job]?.children?.all { it.isCompleted } == true,
        )

        val prewarmIdx = events.indexOf("prewarmNative")
        assertTrue("prewarmNative must run on wakeup", prewarmIdx >= 0)
        if (CandidateRerankerProvider.isSupported) {
            val nazunaIdx = events.indexOf("nazunaSync")
            assertTrue("prewarmNative must run before nazunaSync on wakeup", nazunaIdx > prewarmIdx)
        }
    }

    @Test
    fun englishGrammarWarmupRefreshPolicyMatchesHalfWidthAndFullWidthLatinInputs() {
        assertTrue(shouldRefreshCandidatesAfterEnglishGrammarWarmup(true, "he"))
        assertTrue(shouldRefreshCandidatesAfterEnglishGrammarWarmup(true, "He"))
        assertTrue(shouldRefreshCandidatesAfterEnglishGrammarWarmup(true, "ｇｏｏｄｍｏｒｎｉｎｇ"))
        assertTrue(shouldRefreshCandidatesAfterEnglishGrammarWarmup(true, "ＧＯＯＤ"))
        assertTrue(shouldRefreshCandidatesAfterEnglishGrammarWarmup(true, "café"))

        assertFalse(shouldRefreshCandidatesAfterEnglishGrammarWarmup(true, "あいう"))
        assertFalse(shouldRefreshCandidatesAfterEnglishGrammarWarmup(true, "a"))
        assertFalse(shouldRefreshCandidatesAfterEnglishGrammarWarmup(true, ""))
        assertFalse(shouldRefreshCandidatesAfterEnglishGrammarWarmup(true, "1234"))
        assertFalse(shouldRefreshCandidatesAfterEnglishGrammarWarmup(false, "ｇｏｏｄｍｏｒｎｉｎｇ"))
    }

    @Test
    fun recreatedServiceWithStaleSingletonEngineReappliesAllDictionaryOverrides() = runBlocking {
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val resolver = DictionarySourceResolver(context, store)
        val reader = DictionaryBinaryReader(resolver, store)
        val staleRevision = store.currentRevision - 1L

        val mockEngine = mock<KanaKanjiEngine>()
        whenever(mockEngine.isInitialOptionalDictionaryStateLoaded()).thenReturn(true)
        whenever(mockEngine.currentAppliedOverrideRevision()).thenReturn(staleRevision)
        whenever(mockEngine.isEnglishReadingDictionaryLoaded()).thenReturn(true)

        service.dictionaryOverrideStore = store
        service.dictionarySourceResolver = resolver
        service.dictionaryBinaryReader = reader
        service.kanaKanjiEngineProvider = Lazy { mockEngine }
        Reflect.setField(service, "enableTypoCorrectionJapaneseFlickKeyboardPreference", false)
        Reflect.setField(service, "isInputViewActive", true)

        Reflect.callInstanceMethod<Unit>(service, "startKanaKanjiEngineLoad")
        val loadJob = Reflect.getField<Job?>(service, "kanaKanjiEngineLoadJob")!!
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!loadJob.isCompleted && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("kanaKanjiEngineLoadJob timed out", loadJob.isCompleted)

        verify(mockEngine).applyDictionaryOverrideState(any())
        verify(mockEngine, never()).initializeOptionalDictionaryStateFromCurrentSources()
        val lastApplied = Reflect.getField<Long>(service, "lastAppliedDictionaryOverrideRevision")
        assertTrue(
            "lastAppliedDictionaryOverrideRevision must stay unsynced when full override reload ran",
            lastApplied == Long.MIN_VALUE,
        )
    }

    @Test
    fun coldStartFreshEngineInitializesOptionalDictionariesAndSyncsRevision() = runBlocking {
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val resolver = DictionarySourceResolver(context, store)
        val reader = DictionaryBinaryReader(resolver, store)

        val mockEngine = mock<KanaKanjiEngine>()
        whenever(mockEngine.isInitialOptionalDictionaryStateLoaded()).thenReturn(false)

        service.dictionaryOverrideStore = store
        service.dictionarySourceResolver = resolver
        service.dictionaryBinaryReader = reader
        service.kanaKanjiEngineProvider = Lazy { mockEngine }
        Reflect.setField(service, "enableTypoCorrectionJapaneseFlickKeyboardPreference", false)
        Reflect.setField(service, "isInputViewActive", true)

        Reflect.callInstanceMethod<Unit>(service, "startKanaKanjiEngineLoad")
        val loadJob = Reflect.getField<Job?>(service, "kanaKanjiEngineLoadJob")!!
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!loadJob.isCompleted && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("kanaKanjiEngineLoadJob timed out", loadJob.isCompleted)

        verify(mockEngine).initializeOptionalDictionaryStateFromCurrentSources()
        verify(mockEngine, never()).applyDictionaryOverrideState(any())
        val lastApplied = Reflect.getField<Long>(service, "lastAppliedDictionaryOverrideRevision")
        org.junit.Assert.assertEquals(store.currentRevision, lastApplied)
    }

    @Test
    fun coldStartDefersUncachedClassifiedPackExtractionUntilAfterReadyCompletes() = runBlocking {
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        store.setOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_STATION, true)
        val resolver = org.mockito.kotlin.spy(DictionarySourceResolver(context, store))
        org.mockito.kotlin.doReturn(false).`when`(resolver)
            .isBundledAssetReadyForFastMmap("categories/classified.compact.kdict")
        val reader = DictionaryBinaryReader(resolver, store)

        val events = Collections.synchronizedList(mutableListOf<String>())
        val mockEngine = mock<KanaKanjiEngine>()
        whenever(mockEngine.isInitialOptionalDictionaryStateLoaded()).thenReturn(false)
        whenever(mockEngine.initializeEnglishReadingStateFromCurrentSources()).doAnswer {
            val ready = Reflect.getField<CompletableDeferred<KanaKanjiEngine>>(service, "kanaKanjiEngineReady")
            assertFalse("english_reading should load during Stage 1 before ready", ready.isCompleted)
            events += "englishReadingStage1"
        }
        whenever(mockEngine.initializeOptionalDictionaryStateFromCurrentSources()).doAnswer {
            val ready = Reflect.getField<CompletableDeferred<KanaKanjiEngine>>(service, "kanaKanjiEngineReady")
            assertTrue("Uncached KDC1 load must run only after kanaKanjiEngineReady completes", ready.isCompleted)
            events += "classifiedStage2"
        }

        service.dictionaryOverrideStore = store
        service.dictionarySourceResolver = resolver
        service.dictionaryBinaryReader = reader
        service.kanaKanjiEngineProvider = Lazy { mockEngine }
        Reflect.setField(service, "enableTypoCorrectionJapaneseFlickKeyboardPreference", false)
        Reflect.setField(service, "isInputViewActive", true)

        Reflect.callInstanceMethod<Unit>(service, "startKanaKanjiEngineLoad")
        val loadJob = Reflect.getField<Job?>(service, "kanaKanjiEngineLoadJob")!!
        val ioScope = Reflect.getField<CoroutineScope>(service, "ioScope")
        val deadline = System.nanoTime() + 10_000_000_000L
        while ((!loadJob.isCompleted || ioScope.coroutineContext[Job]?.children?.any { !it.isCompleted } == true) &&
            System.nanoTime() < deadline
        ) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("Stage 1 & Stage 2 jobs timed out", loadJob.isCompleted)
        assertTrue("englishReadingStage1 must run", "englishReadingStage1" in events)
        assertTrue("classifiedStage2 must run after ready", "classifiedStage2" in events)
        assertTrue(events.indexOf("englishReadingStage1") < events.indexOf("classifiedStage2"))
    }
}

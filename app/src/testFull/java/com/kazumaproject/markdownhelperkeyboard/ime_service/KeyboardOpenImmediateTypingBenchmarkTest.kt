package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshCoordinator
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRequestTracker
import com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag
import com.kazumaproject.markdownhelperkeyboard.joint_ime.AiRuntimeProseLmScorer
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateReranker
import com.kazumaproject.markdownhelperkeyboard.joint_ime.ProseBayesianCandidateReranker
import com.kazumaproject.markdownhelperkeyboard.joint_ime.RerankCandidateInput
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoCorrector
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoDecodeConfig
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoMode
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Reproduces and measures every stage of:
 *   "Open keyboard -> immediately type rapidly -> candidates freeze or fail to appear"
 *
 * Run with:
 *   KEYBOARD_OPEN_BENCH=true KEYBOARD_OPEN_BENCH_TAG=before \
 *     ./gradlew :app:testFullStandardDebugUnitTest --rerun \
 *     --tests com.kazumaproject.markdownhelperkeyboard.ime_service.KeyboardOpenImmediateTypingBenchmarkTest --offline
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyboardOpenImmediateTypingBenchmarkTest {

    private fun isBenchEnabled(): Boolean =
        System.getProperty("keyboardOpenBench") == "true" ||
            System.getenv("KEYBOARD_OPEN_BENCH") == "true"

    private fun emptyUserDict(): UserDictionaryRepository {
        val repo = mock<UserDictionaryRepository>()
        runBlocking {
            whenever(repo.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
            whenever(repo.exactMatchesForConversion(any())).thenReturn(emptyList())
            whenever(repo.isEmptyForConversionOrNull()).thenReturn(true)
        }
        return repo
    }

    private fun findNazunaGguf(): File? {
        val candidates = listOf(
            File("build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf"),
            File("app/build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf"),
        )
        return candidates.firstOrNull { it.isFile }
    }

    private fun findKanaTypoDir(): File? {
        val candidates = listOf(
            File("src/full/assets/kana_typo_flick_v4"),
            File("app/src/full/assets/kana_typo_flick_v4"),
        )
        return candidates.firstOrNull { File(it, "model_v4_int8.bin").isFile }
    }

    private fun sampleMemoryMb(): Pair<Double, Double> {
        val rt = Runtime.getRuntime()
        val heapMb = (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)
        val rssMb = runCatching {
            val pid = ProcessHandle.current().pid()
            val p = ProcessBuilder("ps", "-o", "rss=", "-p", pid.toString()).start()
            val kb = p.inputStream.bufferedReader().readText().trim().toLong()
            p.waitFor()
            kb / 1024.0
        }.getOrDefault(-1.0)
        return heapMb to rssMb
    }

    private fun formatStats(valuesMs: List<Double>): String {
        if (valuesMs.isEmpty()) return "n=0"
        val sorted = valuesMs.sorted()
        val avg = sorted.average()
        val p50 = sorted[((sorted.size - 1) * 0.50).toInt()]
        val p95 = sorted[((sorted.size - 1) * 0.95).toInt()]
        val max = sorted.last()
        return String.format(
            "n=%d avg=%.2fms p50=%.2fms p95=%.2fms max=%.2fms",
            sorted.size, avg, p50, p95, max,
        )
    }

    private fun newImeService(context: Context): IMEService {
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
        return IMEService().also {
            Reflect.callInstanceMethod<Unit>(
                it,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, context),
            )
            it.appPreference = AppPreference
        }
    }

    private fun destroyImeService(service: IMEService) {
        listOf("scope", "ioScope").forEach { Reflect.getField<CoroutineScope>(service, it).cancel() }
        Reflect.getField<ExecutorCoroutineDispatcher>(service, "kanaKanjiConversionDispatcher").close()
    }

    @Test
    fun benchmarkKeyboardOpenImmediateRapidTyping() = runBlocking {
        assumeTrue(isBenchEnabled())

        val sb = StringBuilder()
        fun log(line: String) {
            sb.appendLine(line)
            println(line)
        }

        val context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext<Context>(),
            R.style.Theme_MarkdownKeyboard,
        )
        val (heap0, rss0) = sampleMemoryMb()
        log("=== KEYBOARD OPEN -> IMMEDIATE RAPID TYPING BENCHMARK ===")
        log(String.format("mem_start: heap=%.2fMB rss=%.2fMB", heap0, rss0))

        // ------------------------------------------------------------------
        // SCENARIO 1: Real IMEService lifecycle race on keyboard open
        //   onStartInput() -> user immediately types BEFORE activateKanaKanjiEngineWhenReady runs
        // ------------------------------------------------------------------
        run {
            var warmDroppedCount = 0
            var warmTokenInvalidatedCount = 0
            val trials = 5
            for (t in 0 until trials) {
                val service = newImeService(context)
                try {
                    val mockEngine = mock<KanaKanjiEngine>()
                    whenever(mockEngine.isSystemUserDictionaryInitialized()).thenReturn(true)
                    whenever(mockEngine.isInitialOptionalDictionaryStateLoaded()).thenReturn(true)
                    Reflect.setField(service, "kanaKanjiEngine", mockEngine)
                    Reflect.getField<CompletableDeferred<KanaKanjiEngine>>(service, "kanaKanjiEngineReady")
                        .complete(mockEngine)
                    Reflect.setField(service, "isInputViewActive", true)

                    val store = com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore(
                        context,
                        com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator(),
                    )
                    val resolver = com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver(context, store)
                    service.dictionaryOverrideStore = store
                    service.dictionarySourceResolver = resolver
                    Reflect.setField(service, "lastAppliedDictionaryOverrideRevision", store.currentRevision)
                    Reflect.setField(
                        service,
                        "lastAppliedEnglishReadingEnabled",
                        resolver.resolveCategoryLoadState(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory.ENGLISH_READING) !=
                            com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategoryLoadState.Disabled,
                    )
                    val prefs = ImePreferencesSnapshot.from(
                        appPreference = AppPreference,
                        dictionarySourceResolver = resolver,
                        customThemeCandidateItemPressedBgColorDefault = 0,
                    )
                    // Simulate what onStartInput() lines 4774-4784 execute:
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

                    // User IMMEDIATELY types "あ" -> "あい" -> "あいう" BEFORE main looper runs activation job!
                    val inputFlow = Reflect.getField<MutableStateFlow<String>>(service, "_inputString")
                    inputFlow.value = "あいう"
                    coord.request("あいう", CandidateShowFlag.Updating)
                    val userToken = tracker.begin("あいう", CandidateQueryMode.NO_TAB_DEFAULT, ConversionBackend.INCREMENTAL_SESSION, 0L)

                    // Now Main Looper drains queued activation job (activateKanaKanjiEngineWhenReady)
                    shadowOf(Looper.getMainLooper()).idle()
                    val activationJob = Reflect.getField<Job?>(service, "kanaKanjiEngineActivationJob")
                    val dl = System.nanoTime() + 2_000_000_000L
                    while (activationJob != null && !activationJob.isCompleted && System.nanoTime() < dl) {
                        shadowOf(Looper.getMainLooper()).idle()
                        Thread.sleep(2)
                    }

                    val finalReq = coord.requests.value
                    val tokenStillCurrent = tracker.isCurrent(userToken)
                    if (finalReq.flag != CandidateShowFlag.Updating || finalReq.input != "あいう") {
                        warmDroppedCount++
                    }
                    if (!tokenStillCurrent) {
                        warmTokenInvalidatedCount++
                    }
                } finally {
                    destroyImeService(service)
                }
            }
            log("1a. Warm open -> immediate typing BEFORE activationJob runs: dropped_to_idle=$warmDroppedCount/$trials token_invalidated=$warmTokenInvalidatedCount/$trials")
        }

        // Scenario 1b: Cold engine completes 30ms AFTER user started typing "あいう"
        run {
            var coldDroppedCount = 0
            val trials = 5
            for (t in 0 until trials) {
                val service = newImeService(context)
                try {
                    val mockEngine = mock<KanaKanjiEngine>()
                    whenever(mockEngine.isSystemUserDictionaryInitialized()).thenReturn(true)
                    whenever(mockEngine.isInitialOptionalDictionaryStateLoaded()).thenReturn(true)
                    Reflect.setField(service, "isInputViewActive", true)

                    val store = com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore(
                        context,
                        com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator(),
                    )
                    val resolver = com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver(context, store)
                    service.dictionaryOverrideStore = store
                    service.dictionarySourceResolver = resolver
                    Reflect.setField(service, "lastAppliedDictionaryOverrideRevision", store.currentRevision)
                    Reflect.setField(
                        service,
                        "lastAppliedEnglishReadingEnabled",
                        resolver.resolveCategoryLoadState(com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory.ENGLISH_READING) !=
                            com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategoryLoadState.Disabled,
                    )
                    val prefs = ImePreferencesSnapshot.from(
                        appPreference = AppPreference,
                        dictionarySourceResolver = resolver,
                        customThemeCandidateItemPressedBgColorDefault = 0,
                    )
                    val coord = Reflect.getField<CandidateRefreshCoordinator>(service, "candidateRefreshCoordinator")
                    coord.restart()
                    val sessionId = Reflect.getField<Long>(service, "flickPreviewEditorSessionId")
                    Reflect.callInstanceMethod<Unit>(
                        service,
                        "activateKanaKanjiEngineWhenReady",
                        ClassParameter.from(ImePreferencesSnapshot::class.java, prefs),
                        ClassParameter.from(Long::class.javaPrimitiveType, sessionId),
                    )
                    shadowOf(Looper.getMainLooper()).idle()

                    // User types immediately while engine is still loading
                    val inputFlow = Reflect.getField<MutableStateFlow<String>>(service, "_inputString")
                    inputFlow.value = "あいう"
                    coord.request("あいう", CandidateShowFlag.Updating)

                    // Engine finishes loading 20ms later
                    Thread.sleep(20)
                    Reflect.setField(service, "kanaKanjiEngine", mockEngine)
                    Reflect.getField<CompletableDeferred<KanaKanjiEngine>>(service, "kanaKanjiEngineReady")
                        .complete(mockEngine)

                    val activationJob = Reflect.getField<Job?>(service, "kanaKanjiEngineActivationJob")
                    val dl = System.nanoTime() + 2_000_000_000L
                    while (activationJob != null && !activationJob.isCompleted && System.nanoTime() < dl) {
                        shadowOf(Looper.getMainLooper()).idle()
                        Thread.sleep(2)
                    }
                    shadowOf(Looper.getMainLooper()).idle()

                    val finalReq = coord.requests.value
                    if (finalReq.flag != CandidateShowFlag.Updating || finalReq.input != "あいう") {
                        coldDroppedCount++
                    }
                } finally {
                    destroyImeService(service)
                }
            }
            log("1b. Cold open -> user types while loading -> engine finishes: dropped_to_idle=$coldDroppedCount/$trials")
        }

        // Scenario 1c: Double cancelIdleMemoryReleaseAndPrewarm() on onStartInputView + onWindowShown
        run {
            val service = newImeService(context)
            try {
                val prewarmCalls = AtomicInteger(0)
                val nazunaSyncCalls = AtomicInteger(0)
                val mockEngine = mock<KanaKanjiEngine>()
                whenever(mockEngine.prewarmNativeEngine()).doAnswer {
                    prewarmCalls.incrementAndGet()
                    Thread.sleep(25)
                }
                val mockReranker = mock<CandidateReranker>()
                whenever(mockReranker.isReady).thenReturn(false)
                whenever(mockReranker.syncEnabled(any())).doAnswer {
                    nazunaSyncCalls.incrementAndGet()
                    Thread.sleep(25)
                    true
                }
                Reflect.setField(service, "kanaKanjiEngine", mockEngine)
                Reflect.getField<CompletableDeferred<KanaKanjiEngine>>(service, "kanaKanjiEngineReady")
                    .complete(mockEngine)
                Reflect.setField(service, "candidateReranker\$delegate", lazyOf(mockReranker))
                Reflect.setField(service, "enableTypoCorrectionJapaneseFlickKeyboardPreference", false)

                // Android calls onStartInputView() and immediately onWindowShown()
                Reflect.callInstanceMethod<Unit>(service, "cancelIdleMemoryReleaseAndPrewarm")
                Reflect.callInstanceMethod<Unit>(service, "cancelIdleMemoryReleaseAndPrewarm")

                val ioScope = Reflect.getField<CoroutineScope>(service, "ioScope")
                val dl = System.nanoTime() + 5_000_000_000L
                while (ioScope.coroutineContext[Job]?.children?.any { !it.isCompleted } == true && System.nanoTime() < dl) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(5)
                }
                log("1c. Double onStartInputView+onWindowShown prewarm calls: prewarmNative=${prewarmCalls.get()} nazunaSync=${nazunaSyncCalls.get()} (ideal=1)")
            } finally {
                destroyImeService(service)
            }
        }

        // ------------------------------------------------------------------
        // SCENARIO 2: Real 30s Idle Release -> Re-open -> Measure EACH cold component
        // ------------------------------------------------------------------
        val engine = TestEngineFactory.create()
        val userDict = emptyUserDict()
        val kanaTypoDir = findKanaTypoDir()
        val gguf = findNazunaGguf()
        log("assets: kanaTypoDir=${kanaTypoDir != null} gguf=${gguf != null}")

        // 2a: Native system dictionary reload after releaseAllSystemDictionaries()
        val nativeReloadMs = ArrayList<Double>()
        for (i in 0 until 5) {
            ConverterNativeBridge.releaseAllSystemDictionaries()
            val t0 = System.nanoTime()
            engine.prewarmNativeEngine()
            nativeReloadMs += (System.nanoTime() - t0) / 1e6
        }
        log("2a. Cold native dict reload (prewarmNativeEngine after releaseAll): ${formatStats(nativeReloadMs)}")

        // 2b: Cold KanaTypoCorrector first call (asset/file read + JSON parse + NEON weight load + infer) vs warm
        val kanaTypoColdMs = ArrayList<Double>()
        val kanaTypoWarmMs = ArrayList<Double>()
        if (kanaTypoDir != null) {
            val ktDisp = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
            try {
                for (i in 0 until 5) {
                    val corrector = KanaTypoCorrector.fromFiles(
                        modelFile = File(kanaTypoDir, "model_v4_int8.bin"),
                        charVocabFile = File(kanaTypoDir, "char_vocab.json"),
                        tagVocabFile = File(kanaTypoDir, "tag_vocab.json"),
                        dispatcher = ktDisp,
                        decodeConfig = KanaTypoDecodeConfig.v4FlickPreset(),
                    )
                    val t0 = System.nanoTime()
                    corrector.correctTopK(
                        rawReading = "にほんご",
                        mode = KanaTypoMode.FLICK,
                        maxPass2Candidates = 1,
                        maxReturnedCandidates = 3,
                    )
                    kanaTypoColdMs += (System.nanoTime() - t0) / 1e6

                    val t1 = System.nanoTime()
                    corrector.correctTopK(
                        rawReading = "きょうは",
                        mode = KanaTypoMode.FLICK,
                        maxPass2Candidates = 1,
                        maxReturnedCandidates = 3,
                    )
                    kanaTypoWarmMs += (System.nanoTime() - t1) / 1e6
                    corrector.close()
                }
            } finally {
                ktDisp.close()
            }
            log("2b. Cold KanaTypoCorrector (first call when unloaded, blocks await!): ${formatStats(kanaTypoColdMs)}")
            log("2c. Warm KanaTypoCorrector (already loaded):                        ${formatStats(kanaTypoWarmMs)}")
        }

        // 2d: Cold Nazuna GGUF load after idle unload vs warm score
        val nazunaColdLoadMs = ArrayList<Double>()
        val nazunaFirstScoreMs = ArrayList<Double>()
        if (gguf != null) {
            for (i in 0 until 3) {
                val scorer = AiRuntimeProseLmScorer(defaultThreads = 2)
                val t0 = System.nanoTime()
                val loaded = scorer.load(gguf.absolutePath, threads = 2)
                nazunaColdLoadMs += (System.nanoTime() - t0) / 1e6
                if (loaded) {
                    val t1 = System.nanoTime()
                    scorer.scoreCandidates(
                        leftContext = "",
                        rightContext = "",
                        rawInput = "にほんごへんかん",
                        candidates = listOf("日本語変換", "にほんご変換", "日本後変換", "二本語変換", "にほんごへんかん"),
                        style = "standard",
                        timeoutMs = 150L,
                    )
                    nazunaFirstScoreMs += (System.nanoTime() - t1) / 1e6
                }
                scorer.unload()
            }
            log("2d. Cold Nazuna GGUF reload after idle unload: ${formatStats(nazunaColdLoadMs)}")
            log("2e. First Nazuna score (cold KV cache):        ${formatStats(nazunaFirstScoreMs)}")
        }

        // ------------------------------------------------------------------
        // SCENARIO 3: End-to-End "30s Idle Reopen -> Immediate Rapid Typing"
        //   Simulates EXACT production IMEService pipeline:
        //   - releaseIdleMemoryNow() just happened
        //   - Keyboard opens: cancelIdleMemoryReleaseAndPrewarm() runs in background (2x on origin/dev!)
        //   - User IMMEDIATELY types "にほんごへんかん" at 40ms/key (fast flick)
        //   - Measures: time to FIRST candidate paint, stall on key #3 (Layer B cold load!), final settle
        // ------------------------------------------------------------------
        if (kanaTypoDir != null && gguf != null) {
            val convDisp = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
            val ktDisp = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
            try {
                val firstPaintMs = ArrayList<Double>()
                val key3StallMs = ArrayList<Double>()
                val finalSettleMs = ArrayList<Double>()
                val phrase = "にほんごへんかん"

                for (trial in 0 until 3) {
                    // Reset to post-30s-idle-release state
                    ConverterNativeBridge.releaseAllSystemDictionaries()
                    val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                    val corrector = KanaTypoCorrector.fromFiles(
                        modelFile = File(kanaTypoDir, "model_v4_int8.bin"),
                        charVocabFile = File(kanaTypoDir, "char_vocab.json"),
                        tagVocabFile = File(kanaTypoDir, "tag_vocab.json"),
                        dispatcher = ktDisp,
                        decodeConfig = KanaTypoDecodeConfig.v4FlickPreset(),
                    )
                    val scorer = AiRuntimeProseLmScorer(defaultThreads = 2)
                    val reranker = ProseBayesianCandidateReranker(scorer)

                    val requests = MutableStateFlow("")
                    val keyStartNs = AtomicLong(0L)
                    val firstPaintRecorded = AtomicLong(0L)
                    val key3StartNs = AtomicLong(0L)
                    val key3PaintNs = AtomicLong(0L)
                    val finalKeyStartNs = AtomicLong(0L)
                    val finalPaintNs = AtomicLong(0L)
                    val finalDone = CompletableDeferred<List<Candidate>>()

                    coroutineScope {
                        // Simulate current origin/dev: double prewarm from onStartInputView + onWindowShown
                        val prewarm1 = launch(Dispatchers.IO) {
                            engine.prewarmNativeEngine()
                            scorer.load(gguf.absolutePath, threads = 2)
                        }
                        val prewarm2 = launch(Dispatchers.IO) {
                            engine.prewarmNativeEngine()
                        }

                        val collector = launch(Dispatchers.Default) {
                            requests.collectLatest { input ->
                                if (input.isEmpty()) return@collectLatest
                                // Mirror setCandidatesOriginal: prefetch Layer B on len >= 2
                                val prefetchedB = if (input.length >= 2) {
                                    async(ktDisp) {
                                        runCatching {
                                            corrector.correctTopK(
                                                rawReading = input,
                                                mode = KanaTypoMode.FLICK,
                                                maxPass2Candidates = 1,
                                                maxReturnedCandidates = 3,
                                            )
                                        }.getOrNull()
                                    }
                                } else {
                                    null
                                }
                                val res = withContext(convDisp) {
                                    session.query(
                                        KanaKanjiQueryRequest(
                                            input = input,
                                            mode = CandidateQueryMode.NO_TAB_DEFAULT,
                                            bunsetsuSeparation = true,
                                            n = 8,
                                            enabledDictionaryCategories = emptySet(),
                                            userDictionaryRepository = userDict,
                                            learnRepository = null,
                                            omissionSearchEnabled = true,
                                            typoCorrectionJapaneseFlickEnabled = true,
                                            typoCorrectionQwertyEnglishEnabled = false,
                                            typoCorrectionOffsetScore = 3000,
                                            omissionSearchOffsetScore = 1900,
                                            beamWidth = 20,
                                            predictionConfig = PredictionConfig(japanesePredictionEnabled = true),
                                        )
                                    )
                                }
                                // Current origin/dev: ALWAYS awaits Layer B on len >= 3 even when unloaded!
                                if (input.length >= 3) {
                                    prefetchedB?.await()
                                } else {
                                    prefetchedB?.cancel()
                                }
                                val finalCands = if (input.length >= 2 && reranker.isReady && res.candidates.size > 1) {
                                    val pool = res.candidates.take(5).map { c ->
                                        RerankCandidateInput(
                                            candidate = c,
                                            surface = c.string,
                                            reading = input,
                                            viterbiCost = c.score,
                                            typoChannelCost = 0f,
                                            predictedExtraChars = 0,
                                            isUserOrLearnedExact = false,
                                            isStandaloneUnigram = false,
                                        )
                                    }
                                    reranker.rerank("", "", input, "standard", pool, CandidateReranker.INLINE_TIMEOUT_MS)
                                        ?: res.candidates
                                } else {
                                    res.candidates
                                }
                                val now = System.nanoTime()
                                firstPaintRecorded.compareAndSet(0L, now)
                                if (input.length == 3) {
                                    key3PaintNs.compareAndSet(0L, now)
                                }
                                if (input == phrase && !finalDone.isCompleted) {
                                    finalPaintNs.set(now)
                                    finalDone.complete(finalCands)
                                }
                            }
                        }

                        delay(2)
                        keyStartNs.set(System.nanoTime())
                        for (len in 1..phrase.length) {
                            val sub = phrase.substring(0, len)
                            val t = System.nanoTime()
                            if (len == 3) key3StartNs.set(t)
                            if (len == phrase.length) finalKeyStartNs.set(t)
                            requests.value = sub
                            if (len < phrase.length) delay(40)
                        }
                        finalDone.await()
                        collector.cancel()
                        prewarm1.join()
                        prewarm2.join()
                    }

                    firstPaintMs += (firstPaintRecorded.get() - keyStartNs.get()) / 1e6
                    if (key3PaintNs.get() > 0L) {
                        key3StallMs += (key3PaintNs.get() - key3StartNs.get()) / 1e6
                    }
                    finalSettleMs += (finalPaintNs.get() - finalKeyStartNs.get()) / 1e6
                    corrector.close()
                    scorer.unload()
                    session.close()
                }
                log("3a. Idle-reopen (OLD: 2x prewarm + blocking cold Layer B) FIRST paint: ${formatStats(firstPaintMs)}")
                log("3b. Idle-reopen (OLD: 2x prewarm + blocking cold Layer B) key #3 paint: ${formatStats(key3StallMs)} (painted ${key3StallMs.size}/3)")
                log("3c. Idle-reopen (OLD: 2x prewarm + blocking cold Layer B) final settle: ${formatStats(finalSettleMs)}")

                // Same-run AFTER comparison: 1x deduped prewarm + corrector.prewarm() + non-blocking isInitialized gate
                val afterFirstPaintMs = ArrayList<Double>()
                val afterKey3PaintMs = ArrayList<Double>()
                val afterFinalSettleMs = ArrayList<Double>()
                for (trial in 0 until 3) {
                    ConverterNativeBridge.releaseAllSystemDictionaries()
                    val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                    val corrector = KanaTypoCorrector.fromFiles(
                        modelFile = File(kanaTypoDir, "model_v4_int8.bin"),
                        charVocabFile = File(kanaTypoDir, "char_vocab.json"),
                        tagVocabFile = File(kanaTypoDir, "tag_vocab.json"),
                        dispatcher = ktDisp,
                        decodeConfig = KanaTypoDecodeConfig.v4FlickPreset(),
                    )
                    val scorer = AiRuntimeProseLmScorer(defaultThreads = 2)
                    val reranker = ProseBayesianCandidateReranker(scorer)

                    val requests = MutableStateFlow("")
                    val keyStartNs = AtomicLong(0L)
                    val firstPaintRecorded = AtomicLong(0L)
                    val key3StartNs = AtomicLong(0L)
                    val key3PaintNs = AtomicLong(0L)
                    val finalKeyStartNs = AtomicLong(0L)
                    val finalPaintNs = AtomicLong(0L)
                    val finalDone = CompletableDeferred<List<Candidate>>()

                    coroutineScope {
                        // Single deduplicated prewarm: native dict -> Layer B prewarm -> Nazuna load
                        val prewarm = launch(Dispatchers.IO) {
                            engine.prewarmNativeEngine()
                            corrector.prewarm()
                            scorer.load(gguf.absolutePath, threads = 2)
                        }

                        val collector = launch(Dispatchers.Default) {
                            requests.collectLatest { input ->
                                if (input.isEmpty()) return@collectLatest
                                val layerBReady = corrector.isInitialized
                                val prefetchedB = if (input.length >= 2 && layerBReady) {
                                    async(ktDisp) {
                                        runCatching {
                                            corrector.correctTopK(
                                                rawReading = input,
                                                mode = KanaTypoMode.FLICK,
                                                maxPass2Candidates = 1,
                                                maxReturnedCandidates = 3,
                                            )
                                        }.getOrNull()
                                    }
                                } else {
                                    null
                                }
                                val res = withContext(convDisp) {
                                    session.query(
                                        KanaKanjiQueryRequest(
                                            input = input,
                                            mode = CandidateQueryMode.NO_TAB_DEFAULT,
                                            bunsetsuSeparation = true,
                                            n = 8,
                                            enabledDictionaryCategories = emptySet(),
                                            userDictionaryRepository = userDict,
                                            learnRepository = null,
                                            omissionSearchEnabled = true,
                                            typoCorrectionJapaneseFlickEnabled = true,
                                            typoCorrectionQwertyEnglishEnabled = false,
                                            typoCorrectionOffsetScore = 3000,
                                            omissionSearchOffsetScore = 1900,
                                            beamWidth = 20,
                                            predictionConfig = PredictionConfig(japanesePredictionEnabled = true),
                                        )
                                    )
                                }
                                if (input.length >= 3 && layerBReady) {
                                    prefetchedB?.await()
                                } else {
                                    prefetchedB?.cancel()
                                }
                                val finalCands = if (input.length >= 2 && reranker.isReady && res.candidates.size > 1) {
                                    val pool = res.candidates.take(5).map { c ->
                                        RerankCandidateInput(
                                            candidate = c,
                                            surface = c.string,
                                            reading = input,
                                            viterbiCost = c.score,
                                            typoChannelCost = 0f,
                                            predictedExtraChars = 0,
                                            isUserOrLearnedExact = false,
                                            isStandaloneUnigram = false,
                                        )
                                    }
                                    reranker.rerank("", "", input, "standard", pool, CandidateReranker.INLINE_TIMEOUT_MS)
                                        ?: res.candidates
                                } else {
                                    res.candidates
                                }
                                val now = System.nanoTime()
                                firstPaintRecorded.compareAndSet(0L, now)
                                if (input.length == 3) {
                                    key3PaintNs.compareAndSet(0L, now)
                                }
                                if (input == phrase && !finalDone.isCompleted) {
                                    finalPaintNs.set(now)
                                    finalDone.complete(finalCands)
                                }
                            }
                        }

                        delay(2)
                        keyStartNs.set(System.nanoTime())
                        for (len in 1..phrase.length) {
                            val sub = phrase.substring(0, len)
                            val t = System.nanoTime()
                            if (len == 3) key3StartNs.set(t)
                            if (len == phrase.length) finalKeyStartNs.set(t)
                            requests.value = sub
                            if (len < phrase.length) delay(40)
                        }
                        finalDone.await()
                        collector.cancel()
                        prewarm.join()
                    }

                    afterFirstPaintMs += (firstPaintRecorded.get() - keyStartNs.get()) / 1e6
                    if (key3PaintNs.get() > 0L) {
                        afterKey3PaintMs += (key3PaintNs.get() - key3StartNs.get()) / 1e6
                    }
                    afterFinalSettleMs += (finalPaintNs.get() - finalKeyStartNs.get()) / 1e6
                    corrector.close()
                    scorer.unload()
                    session.close()
                }
                log("3d. Idle-reopen (NEW: 1x prewarm + non-blocking Layer B)  FIRST paint: ${formatStats(afterFirstPaintMs)}")
                log("3e. Idle-reopen (NEW: 1x prewarm + non-blocking Layer B)  key #3 paint: ${formatStats(afterKey3PaintMs)} (painted ${afterKey3PaintMs.size}/3)")
                log("3f. Idle-reopen (NEW: 1x prewarm + non-blocking Layer B)  final settle: ${formatStats(afterFinalSettleMs)}")
            } finally {
                convDisp.close()
                ktDisp.close()
            }
        }

        // Scenario 4: readRerankerContext Binder IPC caching on 8 consecutive keystrokes after open
        run {
            val service = newImeService(context)
            try {
                val ipcCalls = AtomicInteger(0)
                val ic = mock<android.view.inputmethod.InputConnection>()
                whenever(ic.getTextBeforeCursor(any(), any())).doAnswer {
                    ipcCalls.incrementAndGet()
                    "今日はあいう"
                }
                whenever(ic.getTextAfterCursor(any(), any())).doAnswer {
                    ipcCalls.incrementAndGet()
                    ""
                }
                val spyService = org.mockito.Mockito.spy(service)
                org.mockito.Mockito.doReturn(ic).`when`(spyService).getCurrentInputConnection()

                val phrase = "にほんごへんかん"
                for (len in 2..phrase.length) {
                    Reflect.callInstanceMethod<Pair<String, String>>(
                        spyService,
                        "readRerankerContext",
                        ClassParameter.from(String::class.java, phrase.substring(0, len)),
                    )
                }
                log("4.  readRerankerContext Binder IPC calls across 7 keystrokes after open: ${ipcCalls.get()} (before=14, ideal=2)")
            } finally {
                destroyImeService(service)
            }
        }

        val (heap1, rss1) = sampleMemoryMb()
        log(
            String.format(
                "mem_end: heap=%.2fMB (delta=%+.2fMB) rss=%.2fMB (delta=%+.2fMB)",
                heap1, heap1 - heap0, rss1, rss1 - rss0,
            )
        )

        val tag = System.getenv("KEYBOARD_OPEN_BENCH_TAG") ?: "baseline"
        val outFile = File("build/reports/conversion-perf/keyboard-open-$tag.txt")
        outFile.parentFile?.mkdirs()
        outFile.writeText(sb.toString())
    }
}

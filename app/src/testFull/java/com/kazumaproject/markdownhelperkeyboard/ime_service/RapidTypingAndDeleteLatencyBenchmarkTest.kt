package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactClassifiedDictionaryReader
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactSystemDictionaryReader
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.engine.TripleDictionaryData
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.ClassifiedDictionaries
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshCoordinator
import com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateReranker
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidatePoolBuilder
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoCorrector
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoDecodeConfig
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoMode
import com.kazumaproject.markdownhelperkeyboard.kana_typo.ViterbiCorrectionVerifier
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.nio.channels.FileChannel
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.ceil

/**
 * End-to-end latency benchmark reproducing rapid uncached typing, rapid backspace/delete,
 * and 141-category classified prediction latency using real dictionaries, Layer B INT8 NEON model,
 * and Layer C Nazuna GGUF via host JNI.
 *
 * Run with:
 *   ./gradlew :app:testFullStandardDebugUnitTest \
 *     --tests "*.RapidTypingAndDeleteLatencyBenchmarkTest" \
 *     -DrapidTypingBench=true --offline
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RapidTypingAndDeleteLatencyBenchmarkTest {

    private fun repoFile(relative: String): File? {
        val direct = File(relative)
        if (direct.isFile) return direct
        val fromApp = File("..", relative)
        if (fromApp.isFile) return fromApp
        return null
    }

    private fun mapReadOnly(file: File) =
        FileInputStream(file).use { fis ->
            fis.channel.use { ch -> ch.map(FileChannel.MapMode.READ_ONLY, 0L, file.length()) }
        }

    private fun loadAll141BundledClassified(): Map<DictionaryCategory, TripleDictionaryData> {
        val sysFile = repoFile("app/build/generated/bundledDictionary/assets/system/system.compact.kdict")
            ?: error("Missing system.compact.kdict")
        val clsFile = repoFile("app/build/generated/bundledDictionary/assets/categories/classified.compact.kdict")
            ?: error("Missing classified.compact.kdict")
        val sys = CompactSystemDictionaryReader.read(mapReadOnly(sysFile))
        val cls = CompactClassifiedDictionaryReader.read(
            mapReadOnly(clsFile),
            sys.sharedLeftIds,
            sys.sharedRightIds,
        )
        return buildMap {
            for (spec in ClassifiedDictionaries.all) {
                val tr = cls.get(spec.id) ?: continue
                put(
                    spec.category,
                    TripleDictionaryData(
                        tangoTrie = tr.tangoTrie,
                        yomiTrie = tr.yomiTrie,
                        tokenArray = tr.tokenArray,
                        succinctBitVectorLBSYomi = tr.yomiLbsIndex,
                        succinctBitVectorIsLeafYomi = tr.yomiLeafIndex,
                        succinctBitVectorTokenArray = tr.tokenIndex,
                        succinctBitVectorTangoLBS = tr.tangoLbsIndex,
                    ),
                )
            }
        }
    }

    private fun createEmptyUserDict(): UserDictionaryRepository {
        val repo = mock<UserDictionaryRepository>()
        runBlocking {
            whenever(repo.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
            whenever(repo.exactMatchesForConversion(any())).thenReturn(emptyList())
            whenever(repo.isEmptyForConversionOrNull()).thenReturn(true)
        }
        return repo
    }

    private fun createNazunaReranker(): Pair<CandidateReranker, com.kazumaproject.markdownhelperkeyboard.joint_ime.AiRuntimeProseLmScorer>? {
        val gguf = repoFile("app/build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf")
            ?: return null
        return CandidateRerankerProvider.createLoaded(gguf, threads = 2)
    }

    private fun createKanaTypoCorrector(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): KanaTypoCorrector? {
        val model = repoFile("app/src/full/assets/kana_typo_flick_v4/model_v4_int8.bin") ?: return null
        val charVocab = repoFile("app/src/full/assets/kana_typo_flick_v4/char_vocab.json") ?: return null
        val tagVocab = repoFile("app/src/full/assets/kana_typo_flick_v4/tag_vocab.json") ?: return null
        return KanaTypoCorrector.fromFiles(
            modelFile = model,
            charVocabFile = charVocab,
            tagVocabFile = tagVocab,
            dispatcher = dispatcher,
            decodeConfig = KanaTypoDecodeConfig.v4FlickPreset(),
        )
    }

    private data class Stats(val count: Int, val avgMs: Double, val p50Ms: Double, val p95Ms: Double, val maxMs: Double) {
        override fun toString(): String =
            String.format(
                Locale.US,
                "n=%d avg=%.2fms p50=%.2fms p95=%.2fms max=%.2fms",
                count,
                avgMs,
                p50Ms,
                p95Ms,
                maxMs,
            )

        companion object {
            fun fromNanos(samples: List<Long>): Stats {
                val sorted = samples.sorted()
                val avg = sorted.average() / 1_000_000.0
                val p50 = sorted[((sorted.size - 1) * 0.50).toInt()] / 1_000_000.0
                val p95 = sorted[(ceil(sorted.size * 0.95).toInt() - 1).coerceIn(0, sorted.lastIndex)] / 1_000_000.0
                val max = sorted.last() / 1_000_000.0
                return Stats(sorted.size, avg, p50, p95, max)
            }
        }
    }

    private fun measureHeapUsedMb(): Double {
        System.gc()
        Thread.sleep(30)
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)
    }

    private fun readProcessRssMb(): Double {
        return runCatching {
            val pid = ProcessHandle.current().pid()
            val proc = ProcessBuilder("ps", "-o", "rss=", "-p", pid.toString()).start()
            val text = proc.inputStream.bufferedReader().readText().trim()
            proc.waitFor()
            text.toLong() / 1024.0
        }.getOrDefault(-1.0)
    }

    @Test
    fun benchmarkRapidUncachedTypingDeleteAnd141Classified() = runBlocking {
        assumeTrue(
            System.getProperty("rapidTypingBench") == "true" ||
                System.getenv("RAPID_TYPING_BENCH") == "true",
        )

        val engine = TestEngineFactory.create()
        val userDict = createEmptyUserDict()
        val conversionDispatcher = Executors.newSingleThreadExecutor { Thread(it, "BenchConversion") }.asCoroutineDispatcher()
        val typoDispatcher = Executors.newSingleThreadExecutor { Thread(it, "BenchTypo") }.asCoroutineDispatcher()
        val rerankerPair = createNazunaReranker()
        val reranker = rerankerPair?.first
        val scorer = rerankerPair?.second
        val typoCorrector = createKanaTypoCorrector(typoDispatcher)

        val heapStartMb = measureHeapUsedMb()
        val rssStartMb = readProcessRssMb()
        val sb = StringBuilder()
        sb.appendLine("=== RAPID TYPING / DELETE / UNCACHED LATENCY BENCHMARK ===")
        sb.appendLine("nazunaLoaded=${reranker != null} kanaTypoLoaded=${typoCorrector != null}")
        sb.appendLine(String.format(Locale.US, "mem_start: heap=%.2fMB rss=%.2fMB", heapStartMb, rssStartMb))

        try {
            // 1. Delete step-by-step Layer A (incremental session vs fresh rebuild parity + timing)
            val deletePhrases = listOf(
                "きょうはいいてんきですね",
                "あしたのよていをかくにんする",
                "にほんごへんかんのそくどをかいぜん",
                "わたしのなまえはかずまです",
                "でんしゃにのってかいしゃにいく",
            )
            val deleteSessionSamples = ArrayList<Long>()
            val shortTypingSamples = ArrayList<Long>()

            val incSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            val freshSession = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)

            // Warmup JIT
            for (phrase in deletePhrases.take(2)) {
                for (len in 1..phrase.length) {
                    incSession.query(makeQuery(phrase.substring(0, len), userDict))
                }
                for (len in phrase.length - 1 downTo 1) {
                    incSession.query(makeQuery(phrase.substring(0, len), userDict))
                }
            }

            repeat(3) {
                for (phrase in deletePhrases) {
                    val s = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                    for (len in 1..phrase.length) {
                        val sub = phrase.substring(0, len)
                        val t0 = System.nanoTime()
                        s.query(makeQuery(sub, userDict))
                        val dt = System.nanoTime() - t0
                        if (len in 1..5) shortTypingSamples.add(dt)
                    }
                    for (len in phrase.length - 1 downTo 1) {
                        val sub = phrase.substring(0, len)
                        val t0 = System.nanoTime()
                        val actual = s.query(makeQuery(sub, userDict))
                        val dt = System.nanoTime() - t0
                        deleteSessionSamples.add(dt)

                        // Verify exact parity on first iteration
                        if (it == 0) {
                            val expected = freshSession.query(makeQuery(sub, userDict))
                            assertEquals(
                                "Delete parity mismatch for [$sub]",
                                expected.candidates.take(8).map { c -> c.string },
                                actual.candidates.take(8).map { c -> c.string },
                            )
                        }
                    }
                    s.close()
                }
            }
            sb.appendLine("1. LayerA short typing (len 1..5, flickTypo=ON): ${Stats.fromNanos(shortTypingSamples)}")
            sb.appendLine("2. LayerA backspace/delete (len N-1..1, flickTypo=ON): ${Stats.fromNanos(deleteSessionSamples)}")

            // 2. Rapid uncached typing & rapid delete with real collectLatest + Layer A + Layer B + Layer C (Nazuna)
            if (reranker != null && typoCorrector != null) {
                // Warmup Nazuna & KanaTypo once on a throwaway word
                typoCorrector.correctTopK("てすとてすと", KanaTypoMode.FLICK, maxPass2Candidates = 1, maxReturnedCandidates = 3)
                val warmRes = incSession.query(makeQuery("てすと", userDict))
                val warmPool = JointCandidatePoolBuilder.buildPool(
                    rawInput = "てすと",
                    layerACandidates = warmRes.candidates,
                    layerBVerified = emptyList(),
                    maxPoolSize = 5,
                    hasExternalContext = false,
                )
                if (warmPool.size > 1) {
                    reranker.rerank("", "", "てすと", "standard", warmPool, CandidateReranker.INLINE_TIMEOUT_MS)
                }

                val burstPhrases = listOf(
                    "きょうはいいてんきですね",
                    "あしたのよていをかくにんする",
                    "にほんごへんかんのそくどをかいぜん",
                    "しんかんせんでとうきょうにむかう",
                    "あたらしいきーぼーどをためす",
                    "らいしゅうのかいぎにしゅっせき",
                )
                val realisticLeftContext =
                    "昨日の会議で決まった新しい日本語入力エンジンの高速化について、実機での体感速度を確認しながら"
                val rerankAccuracyMismatches = ArrayList<String>()
                var rerankAccuracyChecks = 0
                val expectedRerankTop1ByPhrase = LinkedHashMap<String, String>()
                // Pre-compute deterministic ground-truth reranked top-1 for each phrase (uncanceled)
                for (phrase in burstPhrases) {
                    val gtSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                    val gtLayerA = gtSession.query(makeQuery(phrase, userDict))
                    val gtPool = JointCandidatePoolBuilder.buildPool(
                        rawInput = phrase,
                        layerACandidates = gtLayerA.candidates,
                        layerBVerified = emptyList(),
                        maxPoolSize = 5,
                        hasExternalContext = true,
                    )
                    val gtReranked = if (gtPool.size > 1) {
                        reranker.rerank(
                            leftContext = realisticLeftContext + phrase.take(2),
                            rightContext = "",
                            rawInput = phrase,
                            style = "standard",
                            candidates = gtPool,
                            timeoutMs = CandidateReranker.DEFAULT_TIMEOUT_MS,
                        )
                    } else null
                    expectedRerankTop1ByPhrase[phrase] = gtReranked?.firstOrNull()?.string
                        ?: gtLayerA.candidates.firstOrNull()?.string.orEmpty()
                    gtSession.close()
                }
                // Direct mid-inference abort A/B benchmark:
                // (A) WITHOUT cooperative cancelRevision (expectedRevision=0, baseline behavior)
                // (B) WITH cooperative cancelRevision (expectedRevision=rev, improved behavior)
                val abortBaselineSamples = ArrayList<Long>()
                val abortStallSamples = ArrayList<Long>()
                val postAbortNextScoreSamples = ArrayList<Long>()
                for (phrase in burstPhrases) {
                    val s = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                    val prevInput = phrase.dropLast(1)
                    val nextInput = phrase
                    val prevPool = JointCandidatePoolBuilder.buildPool(
                        rawInput = prevInput,
                        layerACandidates = s.query(makeQuery(prevInput, userDict)).candidates,
                        layerBVerified = emptyList(),
                        maxPoolSize = 5,
                        hasExternalContext = true,
                    )
                    val nextPool = JointCandidatePoolBuilder.buildPool(
                        rawInput = nextInput,
                        layerACandidates = s.query(makeQuery(nextInput, userDict)).candidates,
                        layerBVerified = emptyList(),
                        maxPoolSize = 5,
                        hasExternalContext = true,
                    )
                    val ctx = realisticLeftContext + phrase.take(2)
                    val prefixPool = JointCandidatePoolBuilder.buildPool(
                        rawInput = phrase.take(3),
                        layerACandidates = s.query(makeQuery(phrase.take(3), userDict)).candidates,
                        layerBVerified = emptyList(),
                        maxPoolSize = 5,
                        hasExternalContext = true,
                    )
                    // (A) Baseline: no cancelRevision (expectedRevision=0), wait for stale scoring to finish
                    reranker.setCancelRevision(0L)
                    if (prefixPool.size > 1) {
                        reranker.rerank(ctx, "", phrase.take(3), "standard", prefixPool, CandidateReranker.INLINE_TIMEOUT_MS, expectedRevision = 0L)
                    }
                    val baseStaleJob = launch(Dispatchers.Default) {
                        reranker.rerank(ctx, "", prevInput, "standard", prevPool, CandidateReranker.INLINE_TIMEOUT_MS, expectedRevision = 0L)
                    }
                    delay(2L)
                    val baseCancelNs = System.nanoTime()
                    baseStaleJob.join()
                    abortBaselineSamples.add((System.nanoTime() - baseCancelNs).coerceAtLeast(0L))

                    // (B) Improved: lock-free cancelRevision supersedes rev 101 -> 102 after 2ms
                    reranker.setCancelRevision(100L)
                    if (prefixPool.size > 1) {
                        reranker.rerank(ctx, "", phrase.take(3), "standard", prefixPool, CandidateReranker.INLINE_TIMEOUT_MS, expectedRevision = 100L)
                    }
                    reranker.setCancelRevision(101L)
                    val staleJob = launch(Dispatchers.Default) {
                        reranker.rerank(ctx, "", prevInput, "standard", prevPool, CandidateReranker.INLINE_TIMEOUT_MS, expectedRevision = 101L)
                    }
                    delay(2L)
                    val cancelNs = System.nanoTime()
                    reranker.setCancelRevision(102L)
                    staleJob.join()
                    val abortDoneNs = System.nanoTime()
                    abortStallSamples.add((abortDoneNs - cancelNs).coerceAtLeast(0L))
                    // Measure the immediately following scoring call (benefits from preserved prefix KV!)
                    val nextT0 = System.nanoTime()
                    val nextReranked = reranker.rerank(ctx, "", nextInput, "standard", nextPool, CandidateReranker.INLINE_TIMEOUT_MS, expectedRevision = 102L)
                    postAbortNextScoreSamples.add(System.nanoTime() - nextT0)
                    rerankAccuracyChecks++
                    val gotTop1 = nextReranked?.firstOrNull()?.string.orEmpty()
                    val expTop1 = expectedRerankTop1ByPhrase[phrase].orEmpty()
                    if (gotTop1 != expTop1) {
                        rerankAccuracyMismatches.add("abort[$phrase]: got=$gotTop1 expected=$expTop1")
                    }
                    s.close()
                }
                sb.appendLine("2a. Direct mid-inference Nazuna stall (NO cancel): ${Stats.fromNanos(abortBaselineSamples)}")
                sb.appendLine("2b. Direct mid-inference Nazuna abort stall:       ${Stats.fromNanos(abortStallSamples)}")
                sb.appendLine("2c. Post-abort next Nazuna score (KV preserved):   ${Stats.fromNanos(postAbortNextScoreSamples)}")
                reranker.setCancelRevision(0L)

                // Test both phone-realistic (40ms) and phone-scaled-to-host-CPU (6ms, 12ms) burst rates
                // where the next keystroke arrives while Layer B / Layer C (Nazuna) is actively running.
                val rapidIntervalsMs = listOf(6L, 12L, 40L)
                for (intervalMs in rapidIntervalsMs) {
                    val cancelStalls = ArrayList<Long>()
                    val finalSettles = ArrayList<Long>()
                    val deleteCancelStalls = ArrayList<Long>()
                    val deleteFinalSettles = ArrayList<Long>()

                    for (phrase in burstPhrases) {
                        val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                        val coordinator = CandidateRefreshCoordinator()
                        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
                        val lastPublishedAt = java.util.concurrent.atomic.AtomicLong(0L)
                        val lastStartedAt = java.util.concurrent.atomic.AtomicLong(0L)
                        var targetInput = ""
                        var targetDone = CompletableDeferred<Pair<Long, String>>()
                        val phraseLeftCtx = realisticLeftContext + phrase.take(2)

                        val collector = scope.launch {
                            coordinator.requests.collectLatest { req ->
                                if (req.flag != CandidateShowFlag.Updating || req.input.isEmpty()) return@collectLatest
                                val startNs = System.nanoTime()
                                if (req.input == targetInput) {
                                    lastStartedAt.set(startNs)
                                }
                                coroutineScope {
                                    val prefetchedTypo = if (req.input.length >= 3) {
                                        async(typoDispatcher) {
                                            typoCorrector.correctTopK(
                                                rawReading = req.input,
                                                mode = KanaTypoMode.FLICK,
                                                maxPass2Candidates = 1,
                                                maxReturnedCandidates = 3,
                                                expectedRevision = req.cancelRevision,
                                            )
                                        }
                                    } else {
                                        null
                                    }
                                    val layerA = withContext(conversionDispatcher) {
                                        session.query(makeQuery(req.input, userDict, expectedRevision = req.cancelRevision))
                                    }
                                    val topK = prefetchedTypo?.await()
                                    val verified = if (topK != null && topK.hasCorrections) {
                                        val evaluated = withContext(conversionDispatcher) {
                                            topK.candidates.take(2).map { rc ->
                                                ViterbiCorrectionVerifier.EvaluatedReading(
                                                    readingCandidate = rc,
                                                    convertedCandidates = engine.getViterbiNBestOnly(
                                                        input = rc.reading,
                                                        n = 2,
                                                        userDictionaryRepository = userDict,
                                                        beamWidth = 6,
                                                    ),
                                                )
                                            }
                                        }
                                        ViterbiCorrectionVerifier.verifyAndSelect(
                                            originalInput = req.input,
                                            originalNormalized = topK.normalizedInput,
                                            originalConverted = layerA.candidates.take(1),
                                            evaluatedReadings = evaluated,
                                        )
                                    } else {
                                        emptyList()
                                    }
                                    val pool = JointCandidatePoolBuilder.buildPool(
                                        rawInput = req.input,
                                        layerACandidates = layerA.candidates,
                                        layerBVerified = verified,
                                        maxPoolSize = 5,
                                        hasExternalContext = true,
                                    )
                                    val reranked = if (req.input.length >= 2 && pool.size > 1) {
                                        reranker.rerank(
                                            leftContext = phraseLeftCtx,
                                            rightContext = "",
                                            rawInput = req.input,
                                            style = "standard",
                                            candidates = pool,
                                            timeoutMs = CandidateReranker.INLINE_TIMEOUT_MS,
                                            expectedRevision = req.cancelRevision,
                                        )
                                    } else {
                                        null
                                    }
                                    if (req.input == targetInput) {
                                        val top1 = reranked?.firstOrNull()?.string
                                            ?: layerA.candidates.firstOrNull()?.string.orEmpty()
                                        targetDone.complete(System.nanoTime() to top1)
                                    }
                                }
                            }
                        }

                        // Rapid typing burst (chars 1..phrase.length)
                        targetInput = phrase
                        targetDone = CompletableDeferred()
                        for (len in 1..phrase.length) {
                            val sub = phrase.substring(0, len)
                            val req = coordinator.request(sub, CandidateShowFlag.Updating) { r ->
                                session.setCancelRevision(r.cancelRevision)
                                typoCorrector.setCancelRevision(r.cancelRevision)
                                reranker.setCancelRevision(r.cancelRevision)
                            }
                            if (len == phrase.length) {
                                lastPublishedAt.set(req.publishedAtNanos)
                            } else {
                                delay(intervalMs)
                            }
                        }
                        val (doneNs, burstTop1) = targetDone.await()
                        cancelStalls.add((lastStartedAt.get() - lastPublishedAt.get()).coerceAtLeast(0L))
                        finalSettles.add((doneNs - lastPublishedAt.get()).coerceAtLeast(0L))
                        rerankAccuracyChecks++
                        val expTop1 = expectedRerankTop1ByPhrase[phrase].orEmpty()
                        if (burstTop1 != expTop1) {
                            rerankAccuracyMismatches.add("burst($intervalMs)[$phrase]: got=$burstTop1 expected=$expTop1")
                        }

                        // Rapid delete burst (delete 5 chars rapidly!)
                        val deleteTargetLen = (phrase.length - 5).coerceAtLeast(3)
                        targetInput = phrase.substring(0, deleteTargetLen)
                        targetDone = CompletableDeferred()
                        for (len in phrase.length - 1 downTo deleteTargetLen) {
                            val sub = phrase.substring(0, len)
                            val req = coordinator.request(sub, CandidateShowFlag.Updating) { r ->
                                session.setCancelRevision(r.cancelRevision)
                                typoCorrector.setCancelRevision(r.cancelRevision)
                                reranker.setCancelRevision(r.cancelRevision)
                            }
                            if (len == deleteTargetLen) {
                                lastPublishedAt.set(req.publishedAtNanos)
                            } else {
                                delay(intervalMs)
                            }
                        }
                        val (delDoneNs, _) = targetDone.await()
                        deleteCancelStalls.add((lastStartedAt.get() - lastPublishedAt.get()).coerceAtLeast(0L))
                        deleteFinalSettles.add((delDoneNs - lastPublishedAt.get()).coerceAtLeast(0L))

                        collector.cancel()
                        scope.cancel()
                        session.close()
                    }
                    sb.appendLine("3a. Rapid typing (${intervalMs}ms/key) cancel-stall before final key starts: ${Stats.fromNanos(cancelStalls)}")
                    sb.appendLine("3b. Rapid typing (${intervalMs}ms/key) final key -> candidates ready:       ${Stats.fromNanos(finalSettles)}")
                    sb.appendLine("4a. Rapid delete (${intervalMs}ms/key) cancel-stall before final del starts: ${Stats.fromNanos(deleteCancelStalls)}")
                    sb.appendLine("4b. Rapid delete (${intervalMs}ms/key) final del -> candidates ready:       ${Stats.fromNanos(deleteFinalSettles)}")
                }
                sb.appendLine("4c. Rerank top-1 accuracy parity: ${rerankAccuracyChecks - rerankAccuracyMismatches.size}/$rerankAccuracyChecks exact (${rerankAccuracyMismatches.size} mismatches)")
                assertTrue("Rerank accuracy mismatches: $rerankAccuracyMismatches", rerankAccuracyMismatches.isEmpty())
            }

            // 3. 141 Classified Dictionaries Prediction Latency
            val all141 = loadAll141BundledClassified()
            engine.installClassifiedDictionariesForTesting(all141)
            val allCats = all141.keys
            val clsProbes = listOf(
                "あし", "あした", "にほん", "にほんご", "とうきょう", "いいてんき", "けいたい", "かんじ",
                "しんかんせん", "あいうち", "かわさき", "さくら",
            )
            val clsPredConfig = PredictionConfig(japanesePredictionEnabled = true, externalMozcEnabled = true)
            val clsBruteForceSamples = ArrayList<Long>()
            val clsIndexedSamples = ArrayList<Long>()
            for (p in clsProbes) {
                val expectedCls = engine.getClassifiedCandidatesBruteForceForTesting(p, allCats, clsPredConfig)
                val actualCls = engine.getClassifiedCandidates(p, allCats, clsPredConfig)
                assertEquals("141-category classified prediction parity mismatch for [$p]", expectedCls, actualCls)
            }
            repeat(5) {
                for (p in clsProbes) {
                    val t0 = System.nanoTime()
                    engine.getClassifiedCandidatesBruteForceForTesting(p, allCats, clsPredConfig)
                    clsBruteForceSamples.add(System.nanoTime() - t0)
                    val t1 = System.nanoTime()
                    engine.getClassifiedCandidates(p, allCats, clsPredConfig)
                    clsIndexedSamples.add(System.nanoTime() - t1)
                }
            }
            sb.appendLine("5a. 141 Classified Prediction ONLY (brute-force):  ${Stats.fromNanos(clsBruteForceSamples)}")
            sb.appendLine("5b. 141 Classified Prediction ONLY (indexed):      ${Stats.fromNanos(clsIndexedSamples)}")
            // Warmup
            for (p in clsProbes.take(4)) {
                engine.getCandidatesOriginalWithBunsetsu(
                    input = p,
                    n = 8,
                    enabledDictionaryCategories = allCats,
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = true,
                    enableTypoCorrectionJapaneseFlick = true,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    predictionConfig = PredictionConfig(japanesePredictionEnabled = true, externalMozcEnabled = true),
                )
            }
            val clsSamples = ArrayList<Long>()
            repeat(3) {
                for (p in clsProbes) {
                    val t0 = System.nanoTime()
                    val res = engine.getCandidatesOriginalWithBunsetsu(
                        input = p,
                        n = 8,
                        enabledDictionaryCategories = allCats,
                        userDictionaryRepository = userDict,
                        learnRepository = null,
                        isOmissionSearchEnable = true,
                        enableTypoCorrectionJapaneseFlick = true,
                        typoCorrectionOffsetScore = 3000,
                        omissionSearchOffsetScore = 1900,
                        predictionConfig = PredictionConfig(japanesePredictionEnabled = true, externalMozcEnabled = true),
                    )
                    clsSamples.add(System.nanoTime() - t0)
                    assertTrue(res.candidates.isNotEmpty())
                }
            }
            sb.appendLine("5. 141 Classified Dicts LayerA (prediction+exact): ${Stats.fromNanos(clsSamples)}")
            val heapEndMb = measureHeapUsedMb()
            val rssEndMb = readProcessRssMb()
            sb.appendLine(
                String.format(
                    Locale.US,
                    "mem_end: heap=%.2fMB (delta=%+.2fMB) rss=%.2fMB (delta=%+.2fMB)",
                    heapEndMb,
                    heapEndMb - heapStartMb,
                    rssEndMb,
                    rssEndMb - rssStartMb,
                ),
            )
        } finally {
            typoCorrector?.close()
            scorer?.close()
            conversionDispatcher.close()
            typoDispatcher.close()
        }

        val report = sb.toString()
        val outDir = File("build/reports/conversion-perf").apply { mkdirs() }
        val tag = System.getProperty("rapidTypingBenchTag")
            ?: System.getenv("RAPID_TYPING_BENCH_TAG")
            ?: "run"
        outDir.resolve("rapid-typing-$tag.txt").writeText(report)
        println(report)
    }

    private fun makeQuery(
        input: String,
        userDict: UserDictionaryRepository,
        expectedRevision: Long = 0L,
    ) = KanaKanjiQueryRequest(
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
        expectedRevision = expectedRevision,
    )
}

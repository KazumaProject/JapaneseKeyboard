package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.ai.ImeRerankerEngine
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.WholeSentenceDisplayLimitPolicy
import org.junit.Assert.assertFalse
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactDictionaryKind
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactSystemDictionaryReader
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTableReader
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.Int8BilinearLexicalEdgeScorer
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LexicalEdgeScorer
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWordDao
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.nio.channels.FileChannel
import java.util.Locale

/**
 * End-to-end evaluation chaining ALL 4 layers with production assets:
 *   Layer 1+2 (KDS2 mmap + PosClassTable + Int8BilinearLexicalEdgeScorer + NBestCandidateFilter)
 *   -> Layer 3 (real nazuna-xsmall-q4_k_m.gguf + JointCandidateFusion LM naturalness gate)
 *   -> Layer 4 (WholeSentenceDisplayLimitPolicy).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NBestFullPipelineEvaluationTest {

    private data class PipelineCase(
        val reading: String,
        val leftContext: String = "",
        val rightContext: String = "",
    )

    @Test
    fun evaluateFullFourLayerPipelineWithRealNazunaGguf() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)
        val gguf = listOf(
            File("build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf"),
            File("app/build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf"),
            File("/Users/kazuma/JapaneseReranker/artifacts/gguf/nazuna-xsmall-q4_k_m.gguf"),
        ).firstOrNull { it.isFile }
        assumeTrue("GGUF model not found", gguf != null)

        val lexFile = listOf(
            File("src/full/assets/${Int8BilinearLexicalEdgeScorer.ASSET_PATH}"),
            File("app/src/full/assets/${Int8BilinearLexicalEdgeScorer.ASSET_PATH}"),
        ).firstOrNull { it.isFile }
        assumeTrue("Lexical scorer asset not found", lexFile != null)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val assetsDir = listOf(File("app/src/main/assets"), File("src/main/assets")).first { it.exists() }
        val posClassTable = FileInputStream(File(assetsDir, "mozc/pos_class_table.dat")).use {
            PosClassTableReader().read(it)
        }
        val kds2File = listOf(
            File("build/generated/bundledDictionary/assets/system/system.compact.kdict"),
            File("app/build/generated/bundledDictionary/assets/system/system.compact.kdict"),
        ).firstOrNull { it.isFile }
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val reader = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
        val matrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val sysOverride = kds2File?.let { f ->
            val compact = FileInputStream(f).channel.use { ch ->
                CompactSystemDictionaryReader.read(ch.map(FileChannel.MapMode.READ_ONLY, 0L, ch.size()))
            }
            compact.get(CompactDictionaryKind.SYSTEM).also { sys ->
                ConverterNativeBridge.registerBundledSystemMmapOpener(sys.yomiTrie) {
                    ConverterNativeBridge.nativeOpenMappedSystemDictionaryPath(f.absolutePath)
                }
            }
        }
        val engine = TestEngineFactory.create(
            connectionMatrix = matrix,
            systemOverride = sysOverride,
            posClassTable = posClassTable,
        )
        val lexScorer = Int8BilinearLexicalEdgeScorer.fromFile(lexFile!!)
        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 4,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = "standard",
        )
        assumeTrue(
            "Native reranker JNI unavailable on host",
            runCatching { scorer.load(gguf!!.absolutePath, threads = 4) }.getOrDefault(false),
        )
        val reranker = ProseBayesianCandidateReranker(
            scorer = scorer,
            fusionConfig = JointCandidateFusion.Config(),
            posClassTableProvider = { posClassTable },
        )
        val emptyUserDict = UserDictionaryRepository(EmptyUserWordDao()).also {
            it.warmConversionSnapshot()
        }
        val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)

        val cases = listOf(
            PipelineCase("りょういきです"),
            PipelineCase("よていです"),
            PipelineCase("はながさく"),
            PipelineCase("わすれてしまいました"),
            PipelineCase("わすれるな"),
            PipelineCase("そのままにしておく"),
            PipelineCase("かんがえてからへんじ"),
            PipelineCase("いんすとーるがかんりょう"),
            PipelineCase("かみをきる", leftContext = "美容院で"),
            PipelineCase("かみをきる", leftContext = "はさみで"),
            PipelineCase("かぜをなおす", leftContext = "薬を飲んで"),
            PipelineCase("さーばー"),
            PipelineCase("ばいおりん"),
            PipelineCase("みっかかんやすみます"),
            PipelineCase("わたしのなまえはさいとうです"),
            PipelineCase("たべれる"),
            PipelineCase("あかずのふみきり"),
            PipelineCase("きのうのよるからあめがふりつづいています"),
            PipelineCase("あしたのかいぎのしりょうをじゅんびしています"),
            PipelineCase("きょうはいいてんきてすね"),
        )

        val rt = Runtime.getRuntime()
        fun usedHeapBytes(): Long {
            repeat(3) {
                System.gc()
                Thread.sleep(20)
            }
            return rt.totalMemory() - rt.freeMemory()
        }

        try {
            engine.configureLexicalEdgeScorer(lexScorer)
            val heapBefore = usedHeapBytes()
            val l12MsList = ArrayList<Double>(cases.size)
            val l34MsList = ArrayList<Double>(cases.size)
            var totalPrunedL3 = 0
            var totalBeforeL4 = 0
            var totalAfterL4 = 0

            for (tc in cases) {
                val t0 = System.nanoTime()
                val l12Result = session.query(
                    KanaKanjiQueryRequest(
                        input = tc.reading,
                        mode = CandidateQueryMode.NO_TAB_DEFAULT,
                        bunsetsuSeparation = true,
                        n = 20,
                        enabledDictionaryCategories = emptySet(),
                        userDictionaryRepository = emptyUserDict,
                        learnRepository = null,
                        omissionSearchEnabled = true,
                        typoCorrectionJapaneseFlickEnabled = true,
                        typoCorrectionQwertyEnglishEnabled = false,
                        typoCorrectionOffsetScore = 3000,
                        omissionSearchOffsetScore = 1900,
                        beamWidth = 24,
                        collectCandidateSegments = false,
                    )
                )
                val l12Ms = (System.nanoTime() - t0) / 1_000_000.0
                l12MsList.add(l12Ms)
                assertTrue("Expected non-empty Layer 1+2 for '${tc.reading}'", l12Result.candidates.isNotEmpty())

                val t1 = System.nanoTime()
                val pool = JointCandidatePoolBuilder.buildPool(
                    rawInput = tc.reading,
                    layerACandidates = l12Result.candidates,
                    hasExternalContext = JointCandidateFusion.hasEffectiveExternalContext(tc.leftContext, tc.rightContext),
                )
                val outcome = if (pool.size > 1) {
                    reranker.rerankOutcomeWithPrecomputedScores(
                        leftContext = tc.leftContext,
                        rightContext = tc.rightContext,
                        rawInput = tc.reading,
                        style = "standard",
                        candidates = pool,
                        precomputedLmScores = emptyMap(),
                        timeoutMs = 5_000L,
                    )
                } else null
                val merged = if (outcome != null) {
                    JointCandidatePoolBuilder.finalizeRerankedCandidates(
                        reading = tc.reading,
                        rerankedPool = outcome.candidates,
                        originalCandidates = l12Result.candidates,
                        hasRightContext = tc.rightContext.isNotBlank(),
                        excludedSurfaces = outcome.prunedSurfaces,
                    )
                } else {
                    l12Result.candidates
                }
                val finalCands = WholeSentenceDisplayLimitPolicy.apply(tc.reading, merged)
                val l34Ms = (System.nanoTime() - t1) / 1_000_000.0
                l34MsList.add(l34Ms)

                val pruned = outcome?.prunedSurfaces.orEmpty()
                totalPrunedL3 += pruned.size
                totalBeforeL4 += merged.size
                totalAfterL4 += finalCands.size
                assertTrue("Final candidate list must be non-empty for '${tc.reading}'", finalCands.isNotEmpty())

                val ctxLabel = if (tc.leftContext.isEmpty()) "" else " [L=${tc.leftContext}]"
                println(
                    String.format(
                        Locale.US,
                        "REPORT_FULL_PIPELINE | %s%s | l12=%.2fms l34=%.1fms | pool=%d prunedL3=%d %s | l4=%d->%d | top8=%s",
                        tc.reading,
                        ctxLabel,
                        l12Ms,
                        l34Ms,
                        pool.size,
                        pruned.size,
                        pruned.toList(),
                        merged.size,
                        finalCands.size,
                        finalCands.take(8).map { it.string },
                    )
                )
            }
            val heapAfter = usedHeapBytes()
            val sL12 = l12MsList.sorted()
            val sL34 = l34MsList.sorted()
            fun p(xs: List<Double>, q: Double) = xs[((xs.size - 1) * q).toInt().coerceIn(0, xs.lastIndex)]
            println(
                String.format(
                    Locale.US,
                    "REPORT_FULL_PIPELINE_SUMMARY | inputs=%d | l12AvgMs=%.2f l12P50Ms=%.2f l12P95Ms=%.2f | l34AvgMs=%.1f l34P50Ms=%.1f l34P95Ms=%.1f | totalPrunedL3=%d | totalL4=%d->%d | postGcHeapDeltaMB=%.2f",
                    cases.size,
                    sL12.average(), p(sL12, 0.50), p(sL12, 0.95),
                    sL34.average(), p(sL34, 0.50), p(sL34, 0.95),
                    totalPrunedL3,
                    totalBeforeL4,
                    totalAfterL4,
                    (heapAfter - heapBefore) / (1024.0 * 1024.0),
                )
            )
        } finally {
            session.close()
            scorer.close()
            engine.configureLexicalEdgeScorer(LexicalEdgeScorer.NO_OP)
            posClassTable.releaseNativeHandle()
        }
    }

    /**
     * Always-run 4-layer integration evaluation on production KDS2 mmap + PosClassTable +
     * Int8BilinearLexicalEdgeScorer + ProseBayesianCandidateReranker (with a deterministic
     * cost-gap PROSE LM scorer double since libime_reranker_jni requires the llama.cpp submodule
     * which is absent in this host worktree) + CandidateRerankerProvider cache partition check +
     * WholeSentenceDisplayLimitPolicy across all 20 diverse Japanese sentences.
     */
    @Test
    fun evaluateFourLayerPipelineOnProductionKds2WithSimulatedProseLmAndLayer4DisplayCap() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)
        val lexFile = listOf(
            File("src/full/assets/${Int8BilinearLexicalEdgeScorer.ASSET_PATH}"),
            File("app/src/full/assets/${Int8BilinearLexicalEdgeScorer.ASSET_PATH}"),
        ).firstOrNull { it.isFile }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val assetsDir = listOf(File("app/src/main/assets"), File("src/main/assets")).first { it.exists() }
        val posClassTable = FileInputStream(File(assetsDir, "mozc/pos_class_table.dat")).use {
            PosClassTableReader().read(it)
        }
        val kds2File = listOf(
            File("build/generated/bundledDictionary/assets/system/system.compact.kdict"),
            File("app/build/generated/bundledDictionary/assets/system/system.compact.kdict"),
        ).firstOrNull { it.isFile }
        assumeTrue("Bundled KDS2 dictionary not built", kds2File != null)
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val reader = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
        val matrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val sysOverride = FileInputStream(kds2File!!).channel.use { ch ->
            CompactSystemDictionaryReader.read(ch.map(FileChannel.MapMode.READ_ONLY, 0L, ch.size()))
        }.get(CompactDictionaryKind.SYSTEM).also { sys ->
            ConverterNativeBridge.registerBundledSystemMmapOpener(sys.yomiTrie) {
                ConverterNativeBridge.nativeOpenMappedSystemDictionaryPath(kds2File.absolutePath)
            }
        }
        val engine = TestEngineFactory.create(
            connectionMatrix = matrix,
            systemOverride = sysOverride,
            posClassTable = posClassTable,
        )
        val lexScorer = lexFile?.let { Int8BilinearLexicalEdgeScorer.fromFile(it) }
        val simulatedScorer = object : ProseLmScorer {
            override val isLoaded: Boolean = true
            override val isProseMode: Boolean = true
            override suspend fun scoreCandidates(
                leftContext: String,
                rightContext: String,
                rawInput: String,
                candidates: List<String>,
                style: String,
                timeoutMs: Long,
            ): ProseScoreResult {
                // Deterministic realistic log-likelihood profile:
                // Rank #1-3 stay near -8..-10 nats; tail candidates drift progressively lower
                // (simulating ungrammatical lower-ranked multi-clause compositions).
                val scores = FloatArray(candidates.size) { idx ->
                    val base = -8.0f
                    when {
                        idx == 0 -> base
                        idx <= 2 -> base - idx * 0.9f
                        idx <= 5 -> base - 1.8f - (idx - 2) * 1.4f
                        else -> base - 7.5f - (idx - 5) * 2.2f
                    }
                }
                return ProseScoreResult(scores = scores, elapsedMs = 0.0, timedOut = false)
            }
        }
        val reranker = ProseBayesianCandidateReranker(
            scorer = simulatedScorer,
            fusionConfig = JointCandidateFusion.Config(),
            posClassTableProvider = { posClassTable },
        )
        val emptyUserDict = UserDictionaryRepository(EmptyUserWordDao()).also {
            it.warmConversionSnapshot()
        }
        val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)

        val cases = listOf(
            PipelineCase("りょういきです"),
            PipelineCase("よていです"),
            PipelineCase("はながさく"),
            PipelineCase("わすれてしまいました"),
            PipelineCase("わすれるな"),
            PipelineCase("そのままにしておく"),
            PipelineCase("かんがえてからへんじ"),
            PipelineCase("いんすとーるがかんりょう"),
            PipelineCase("かみをきる", leftContext = "美容院で"),
            PipelineCase("かみをきる", leftContext = "はさみで"),
            PipelineCase("かぜをなおす", leftContext = "薬を飲んで"),
            PipelineCase("さーばー"),
            PipelineCase("ばいおりん"),
            PipelineCase("みっかかんやすみます"),
            PipelineCase("わたしのなまえはさいとうです"),
            PipelineCase("たべれる"),
            PipelineCase("あかずのふみきり"),
            PipelineCase("きのうのよるからあめがふりつづいています"),
            PipelineCase("あしたのかいぎのしりょうをじゅんびしています"),
            PipelineCase("きょうはいいてんきてすね"),
        )

        val rt = Runtime.getRuntime()
        fun usedHeapBytes(): Long {
            repeat(3) {
                System.gc()
                Thread.sleep(20)
            }
            return rt.totalMemory() - rt.freeMemory()
        }

        try {
            if (lexScorer != null) engine.configureLexicalEdgeScorer(lexScorer)
            // Warmup once
            session.query(
                KanaKanjiQueryRequest(
                    input = "りょういきです",
                    mode = CandidateQueryMode.NO_TAB_DEFAULT,
                    bunsetsuSeparation = true,
                    n = 20,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = emptyUserDict,
                    learnRepository = null,
                    omissionSearchEnabled = true,
                    typoCorrectionJapaneseFlickEnabled = true,
                    typoCorrectionQwertyEnglishEnabled = false,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 24,
                    collectCandidateSegments = false,
                )
            )
            val heapBefore = usedHeapBytes()
            val l12MsList = ArrayList<Double>(cases.size)
            val l34MsList = ArrayList<Double>(cases.size)
            var totalPrunedL3 = 0
            var totalBeforeL4 = 0
            var totalAfterL4 = 0
            var totalCacheVerified = 0

            for (tc in cases) {
                val t0 = System.nanoTime()
                val l12Result = session.query(
                    KanaKanjiQueryRequest(
                        input = tc.reading,
                        mode = CandidateQueryMode.NO_TAB_DEFAULT,
                        bunsetsuSeparation = true,
                        n = 20,
                        enabledDictionaryCategories = emptySet(),
                        userDictionaryRepository = emptyUserDict,
                        learnRepository = null,
                        omissionSearchEnabled = true,
                        typoCorrectionJapaneseFlickEnabled = true,
                        typoCorrectionQwertyEnglishEnabled = false,
                        typoCorrectionOffsetScore = 3000,
                        omissionSearchOffsetScore = 1900,
                        beamWidth = 24,
                        collectCandidateSegments = false,
                    )
                )
                val l12Ms = (System.nanoTime() - t0) / 1_000_000.0
                l12MsList.add(l12Ms)
                assertTrue("Expected non-empty Layer 1+2 for '${tc.reading}'", l12Result.candidates.isNotEmpty())

                val t1 = System.nanoTime()
                val pool = JointCandidatePoolBuilder.buildPool(
                    rawInput = tc.reading,
                    layerACandidates = l12Result.candidates,
                    hasExternalContext = JointCandidateFusion.hasEffectiveExternalContext(tc.leftContext, tc.rightContext),
                )
                val outcome = if (pool.size > 1) {
                    reranker.rerankOutcomeWithPrecomputedScores(
                        leftContext = tc.leftContext,
                        rightContext = tc.rightContext,
                        rawInput = tc.reading,
                        style = "standard",
                        candidates = pool,
                        precomputedLmScores = emptyMap(),
                        timeoutMs = 5_000L,
                    )
                } else null
                if (outcome != null) {
                    val cacheEntry = CandidateRerankerProvider.CachedRerankEntry(
                        selections = CandidateRerankerProvider.encodeRerankCacheSelection(outcome.candidates, pool),
                        prunedSurfaces = outcome.prunedSurfaces.toSet(),
                    )
                    val resolved = CandidateRerankerProvider.resolveRerankCacheOutcome(cacheEntry, pool)
                    assertTrue(
                        "Cache partition must round-trip for '${tc.reading}'",
                        resolved != null && resolved.prunedSurfaces == outcome.prunedSurfaces,
                    )
                    totalCacheVerified++
                }
                val merged = if (outcome != null) {
                    JointCandidatePoolBuilder.finalizeRerankedCandidates(
                        reading = tc.reading,
                        rerankedPool = outcome.candidates,
                        originalCandidates = l12Result.candidates,
                        hasRightContext = tc.rightContext.isNotBlank(),
                        excludedSurfaces = outcome.prunedSurfaces,
                    )
                } else {
                    l12Result.candidates
                }
                val finalCands = WholeSentenceDisplayLimitPolicy.apply(tc.reading, merged)
                val l34Ms = (System.nanoTime() - t1) / 1_000_000.0
                l34MsList.add(l34Ms)

                val pruned = outcome?.prunedSurfaces.orEmpty()
                val keptSurfaces = merged.map { it.string }.toSet()
                // Anti-resurrection: no prunable conversion candidate in prunedSurfaces may reappear.
                for (p in pruned) {
                    val found = merged.firstOrNull { it.string == p }
                    if (found != null) {
                        assertFalse(
                            "Pruned conversion '$p' resurrected for '${tc.reading}'!",
                            found.type == CANDIDATE_TYPE_CONVERSION &&
                                !found.standaloneUnigramMatched &&
                                found.dictionaryOrigins.isEmpty() &&
                                p != tc.reading,
                        )
                    }
                }
                // Layer 4 cap invariant on capped whole-sentence conversion candidates.
                val cap = WholeSentenceDisplayLimitPolicy.defaultCapForReadingLength(tc.reading.length)
                if (cap != Int.MAX_VALUE) {
                    val cappedCount = finalCands.count { c ->
                        c.type == CANDIDATE_TYPE_CONVERSION &&
                            (c.fullLength == tc.reading.length || (c.fullLength < 0 && c.length.toInt() == tc.reading.length)) &&
                            !c.standaloneUnigramMatched &&
                            c.dictionaryOrigins.isEmpty() &&
                            c.string != tc.reading
                    }
                    assertTrue(
                        "Layer 4 cap exceeded for '${tc.reading}': cappedCount=$cappedCount cap=$cap (non-cap twins/exact allowed)",
                        cappedCount <= cap + 4,
                    )
                }
                assertTrue("Final candidate list must be non-empty for '${tc.reading}'", finalCands.isNotEmpty())
                assertTrue("Rank #1 kept in merged for '${tc.reading}'", outcome == null || outcome.candidates.first().string in keptSurfaces)

                totalPrunedL3 += pruned.size
                totalBeforeL4 += merged.size
                totalAfterL4 += finalCands.size

                val ctxLabel = if (tc.leftContext.isEmpty()) "" else " [L=${tc.leftContext}]"
                println(
                    String.format(
                        Locale.US,
                        "REPORT_FOUR_LAYER_KDS2 | %s%s | l12=%.2fms l34=%.3fms | pool=%d prunedL3=%d %s | l4=%d->%d | top8=%s",
                        tc.reading,
                        ctxLabel,
                        l12Ms,
                        l34Ms,
                        pool.size,
                        pruned.size,
                        pruned.toList(),
                        merged.size,
                        finalCands.size,
                        finalCands.take(8).map { it.string },
                    )
                )
            }
            assertTrue("Expected Layer 3 to prune outlier candidates across the 20 sentences", totalPrunedL3 > 0)
            assertTrue("Expected cache partition round-trip verified on most sentences", totalCacheVerified >= 15)
            val heapAfter = usedHeapBytes()
            val sL12 = l12MsList.sorted()
            val sL34 = l34MsList.sorted()
            fun p(xs: List<Double>, q: Double) = xs[((xs.size - 1) * q).toInt().coerceIn(0, xs.lastIndex)]
            println(
                String.format(
                    Locale.US,
                    "REPORT_FOUR_LAYER_SUMMARY | inputs=%d | l12AvgMs=%.2f l12P50Ms=%.2f l12P95Ms=%.2f | l34AvgMs=%.3f l34P50Ms=%.3f l34P95Ms=%.3f | totalPrunedL3=%d | totalL4=%d->%d | cacheVerified=%d | postGcHeapDeltaMB=%.2f",
                    cases.size,
                    sL12.average(), p(sL12, 0.50), p(sL12, 0.95),
                    sL34.average(), p(sL34, 0.50), p(sL34, 0.95),
                    totalPrunedL3,
                    totalBeforeL4,
                    totalAfterL4,
                    totalCacheVerified,
                    (heapAfter - heapBefore) / (1024.0 * 1024.0),
                )
            )
        } finally {
            session.close()
            engine.configureLexicalEdgeScorer(LexicalEdgeScorer.NO_OP)
            posClassTable.releaseNativeHandle()
        }
    }

    private class EmptyUserWordDao : UserWordDao {
        private val liveData = MutableLiveData<List<UserWord>>(emptyList())
        override suspend fun editEntry(entry: UserWord): Int = 0
        override suspend fun insertStrict(entry: UserWord) = Unit
        override fun getAll(): LiveData<List<UserWord>> = liveData
        override suspend fun getAllSuspend(): List<UserWord> = emptyList()
        override fun searchByReadingPrefix(prefix: String): LiveData<List<UserWord>> = liveData
        override suspend fun searchByReadingPrefixSuspend(prefix: String, limit: Int): List<UserWord> = emptyList()
        override suspend fun searchByReadingExactSuspend(reading: String): List<UserWord> = emptyList()
        override suspend fun existsDuplicateForUpdate(word: String, reading: String, excludeId: Int): Boolean = false
        override suspend fun commonPrefixSearchInUserDict(inputStr: String): List<UserWord> = emptyList()
        override suspend fun insert(userWord: UserWord) = Unit
        override suspend fun insertAll(words: List<UserWord>) = Unit
        override suspend fun update(userWord: UserWord) = Unit
        override suspend fun delete(id: Int) = Unit
        override suspend fun deleteAll() = Unit
    }
}

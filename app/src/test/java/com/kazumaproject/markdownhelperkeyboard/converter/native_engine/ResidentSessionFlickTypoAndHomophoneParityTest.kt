package com.kazumaproject.markdownhelperkeyboard.converter.native_engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionAggressiveness
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramAssetLoader
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import com.kazumaproject.markdownhelperkeyboard.kana_typo.SpatialCharPrior
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.sun.management.ThreadMXBean
import kotlinx.coroutines.runBlocking
import org.junit.After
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
import java.lang.management.ManagementFactory
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ResidentSessionFlickTypoAndHomophoneParityTest {

    @After
    fun restoreFlags() {
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        ConverterNativeBridge.disableResidentSessionForTest = false
        ConverterNativeBridge.disableNativeSystemNgramForTest = false
    }

    private fun productionDictionaryReader(): DictionaryBinaryReader {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        return DictionaryBinaryReader(
            resolver = DictionarySourceResolver(context, store),
            store = store,
        )
    }

    private fun createEmptyUserDict(): UserDictionaryRepository {
        val repo = mock<UserDictionaryRepository>()
        runBlocking {
            whenever(repo.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
            whenever(repo.exactMatchesForConversion(any())).thenReturn(emptyList())
            whenever(repo.exactSuffixMatchesForConversion(any(), any())).thenReturn(emptyList())
            whenever(repo.isEmptyForConversionOrNull()).thenReturn(true)
            whenever(repo.conversionRevision).thenReturn(1L)
        }
        return repo
    }

    private fun createPopulatedUserDict(words: List<UserWord>): UserDictionaryRepository {
        val repo = mock<UserDictionaryRepository>()
        runBlocking {
            whenever(repo.isEmptyForConversionOrNull()).thenReturn(false)
            whenever(repo.conversionRevision).thenReturn(42L)
            whenever(repo.commonPrefixSearchInUserDict(any())).thenAnswer { inv ->
                val sub = inv.getArgument<String>(0)
                words.filter { sub.startsWith(it.reading) }
            }
            whenever(repo.exactMatchesForConversion(any())).thenAnswer { inv ->
                val reading = inv.getArgument<String>(0)
                words.filter { it.reading == reading }
            }
            whenever(repo.exactSuffixMatchesForConversion(any(), any())).thenAnswer { inv ->
                val input = inv.getArgument<String>(0)
                val endPos = inv.getArgument<Int>(1)
                val out = ArrayList<Pair<Int, UserWord>>()
                for (w in words) {
                    val sPos = endPos - w.reading.length
                    if (sPos >= 0 && input.regionMatches(sPos, w.reading, 0, w.reading.length)) {
                        out.add(sPos to w)
                    }
                }
                out
            }
        }
        return repo
    }

    private fun List<Candidate>.fingerprint(): List<String> = map {
        "${it.string}|${it.type}|${it.length}|${it.score}|${it.yomi}|${it.leftId}|${it.rightId}|${it.correctionMask}|${it.tailIncompleteSignal}"
    }

    private fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    @Test
    fun residentSessionMatchesKotlinFallbackBitExactlyForFlickTypoHomophonesAndSpatialPriors() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val loadedNgram = SystemNgramAssetLoader.load(context)
        SystemNgramRuntime.install(loadedNgram)

        val matrix = productionDictionaryReader().loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine = TestEngineFactory.create(connectionMatrix = matrix)

        val emptyUserDict = createEmptyUserDict()
        val populatedUserDict = createPopulatedUserDict(
            listOf(
                UserWord(word = "菫IME", reading = "すみれ", posIndex = 0, posScore = 1500),
                UserWord(word = "今日天気", reading = "きょうてんき", posIndex = 0, posScore = 1200),
                UserWord(word = "テスト語", reading = "てすと", posIndex = 0, posScore = 1600),
            )
        )

        val predOn = PredictionConfig(
            japanesePredictionEnabled = true,
            aggressiveness = PredictionAggressiveness.STANDARD,
        )
        val predOff = PredictionConfig(japanesePredictionEnabled = false)

        // 1. Typing char-by-char (1..L) + backspacing (L-1..1) across flick typo regime boundaries
        //    with n = 12 (homophone injection active at len >= 4), bunsetsu = true, omission = true, prediction = true
        val typingCases = listOf(
            "きょうはいいてんきですね",
            "かつこえにいきます",
            "ありがとえございます",
            "すみれてすとをじっこうします",
            "かんじへんかんのせいどをかくにんしています",
        )

        for (bunsetsu in listOf(false, true)) {
            for ((dictLabel, userDict) in listOf("empty" to emptyUserDict, "userDict" to populatedUserDict)) {
                for (sentence in typingCases) {
                    val kotlinSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                    val nativeSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                    try {
                        // Type forward 1..L, then backspace L-1..1
                        val sequence = (1..sentence.length).map { sentence.substring(0, it) } +
                            ((sentence.length - 1) downTo 1).map { sentence.substring(0, it) }

                        for (prefix in sequence) {
                            val req = KanaKanjiQueryRequest(
                                input = prefix,
                                mode = CandidateQueryMode.NO_TAB_DEFAULT,
                                bunsetsuSeparation = bunsetsu,
                                n = 12,
                                enabledDictionaryCategories = emptySet(),
                                userDictionaryRepository = userDict,
                                learnRepository = null,
                                omissionSearchEnabled = true,
                                typoCorrectionJapaneseFlickEnabled = true,
                                typoCorrectionQwertyEnglishEnabled = false,
                                typoCorrectionOffsetScore = 3000,
                                omissionSearchOffsetScore = 1900,
                                beamWidth = 20,
                                predictionConfig = predOn,
                                collectCandidateSegments = true,
                            )

                            ConverterNativeBridge.disableResidentSessionForTest = true
                            val expected = kotlinSession.query(req)

                            ConverterNativeBridge.disableResidentSessionForTest = false
                            val actual = nativeSession.query(req)

                            assertTrue(
                                "Resident session MUST hit for bunsetsu=$bunsetsu dict=$dictLabel input='$prefix'",
                                nativeSession.lastResidentExactHit(),
                            )
                            assertEquals(
                                "Candidate parity mismatch (bunsetsu=$bunsetsu, dict=$dictLabel, input='$prefix')",
                                expected.candidates.fingerprint(),
                                actual.candidates.fingerprint(),
                            )
                            for (cand in expected.candidates) {
                                if (cand.type != 1.toByte()) continue
                                val expectedSeg = expected.candidateSegmentsByString[cand.string]
                                if (expectedSeg != null) {
                                    assertEquals(
                                        "Segment parity mismatch for returned cand '${cand.string}' (bunsetsu=$bunsetsu, dict=$dictLabel, input='$prefix')",
                                        expectedSeg,
                                        actual.candidateSegmentsByString[cand.string],
                                    )
                                }
                            }
                            if (bunsetsu) {
                                assertEquals(
                                    "Split pattern parity mismatch (dict=$dictLabel, input='$prefix')",
                                    expected.bunsetsuResult?.splitPatterns,
                                    actual.bunsetsuResult?.splitPatterns,
                                )
                            }
                        }
                    } finally {
                        kotlinSession.close()
                        nativeSession.close()
                    }
                }
            }
        }

        // 2. SpatialCharPrior parity (including retroactive spatial prior mutation on same input with userDict)
        val spatialInput = "かつこえでべんきょう"
        val priorsA = List<SpatialCharPrior?>(spatialInput.length) { idx ->
            when (idx) {
                0 -> SpatialCharPrior(0.6f, mapOf("が" to 0.35f, "き" to 0.1f), isCleanCenter = false)
                3 -> SpatialCharPrior(0.5f, mapOf("う" to 0.45f), isCleanCenter = false)
                else -> SpatialCharPrior(0.95f, emptyMap(), isCleanCenter = true)
            }
        }
        val priorsB = List<SpatialCharPrior?>(spatialInput.length) { idx ->
            when (idx) {
                0 -> SpatialCharPrior(0.9f, mapOf("か" to 0.05f), isCleanCenter = true)
                3 -> SpatialCharPrior(0.55f, mapOf("う" to 0.40f, "お" to 0.15f), isCleanCenter = false)
                else -> SpatialCharPrior(0.95f, emptyMap(), isCleanCenter = true)
            }
        }
        val spatialKotlin = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        val spatialNative = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        try {
            for ((step, priors) in listOf(
                spatialInput.substring(0, 6) to priorsA.subList(0, 6),
                spatialInput to priorsA,
                spatialInput to priorsB, // retroactive spatial prior change on identical string!
            )) {
                val req = KanaKanjiQueryRequest(
                    input = step,
                    mode = CandidateQueryMode.NO_TAB_DEFAULT,
                    bunsetsuSeparation = true,
                    n = 12,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = populatedUserDict,
                    learnRepository = null,
                    omissionSearchEnabled = true,
                    typoCorrectionJapaneseFlickEnabled = true,
                    typoCorrectionQwertyEnglishEnabled = false,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    predictionConfig = predOff,
                    collectCandidateSegments = true,
                    spatialPriors = priors,
                )
                ConverterNativeBridge.disableResidentSessionForTest = true
                val expected = spatialKotlin.query(req)

                ConverterNativeBridge.disableResidentSessionForTest = false
                val actual = spatialNative.query(req)

                assertTrue("Resident session MUST hit with spatialPriors on '$step'", spatialNative.lastResidentExactHit())
                assertEquals("Spatial prior parity mismatch on '$step'", expected.candidates.fingerprint(), actual.candidates.fingerprint())
                for (cand in expected.candidates) {
                    if (cand.type != 1.toByte()) continue
                    val expectedSeg = expected.candidateSegmentsByString[cand.string]
                    if (expectedSeg != null) {
                        assertEquals(
                            "Spatial prior segments mismatch for '${cand.string}' on '$step'",
                            expectedSeg,
                            actual.candidateSegmentsByString[cand.string],
                        )
                    }
                }
            }
        } finally {
            spatialKotlin.close()
            spatialNative.close()
        }
    }

    @Test
    fun productionSystemNgramWithFlickTypoTimeAndHomophonesMatchesBitExactly() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val loadedNgram = SystemNgramAssetLoader.load(context)
        assertTrue("Expected production SystemNgram rules", loadedNgram.ruleCount > 0)
        SystemNgramRuntime.install(loadedNgram)

        val matrix = productionDictionaryReader().loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine = TestEngineFactory.create(
            connectionMatrix = matrix,
            systemNgramDictionaryProvider = SystemNgramRuntime::current,
        )
        val userDict = createEmptyUserDict()
        val predOn = PredictionConfig(
            japanesePredictionEnabled = true,
            aggressiveness = PredictionAggressiveness.STANDARD,
        )

        val cases = listOf(
            "きょうはいいてんきですね",
            "かつこえにいきます",
            "せいどがたかい",
            "いきでいなせ",
            "ごぜんくじさんじゅっぷん",
            "ありがとう",
            "わたし",
            "わあああああか",
            "かんじへんかんのせいどをかくにんしています",
        )

        for (bunsetsu in listOf(false, true)) {
            for (sentence in cases) {
                val kotlinSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                val nativeSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                try {
                    for (i in 1..sentence.length) {
                        val prefix = sentence.substring(0, i)
                        val req = KanaKanjiQueryRequest(
                            input = prefix,
                            mode = CandidateQueryMode.NO_TAB_DEFAULT,
                            bunsetsuSeparation = bunsetsu,
                            n = 12,
                            enabledDictionaryCategories = emptySet(),
                            userDictionaryRepository = userDict,
                            learnRepository = null,
                            omissionSearchEnabled = true,
                            typoCorrectionJapaneseFlickEnabled = true,
                            typoCorrectionQwertyEnglishEnabled = false,
                            typoCorrectionOffsetScore = 3000,
                            omissionSearchOffsetScore = 1900,
                            beamWidth = 20,
                            predictionConfig = predOn,
                            collectCandidateSegments = true,
                        )
                        ConverterNativeBridge.disableResidentSessionForTest = true
                        val expected = kotlinSession.query(req)

                        ConverterNativeBridge.disableResidentSessionForTest = false
                        val actual = nativeSession.query(req)

                        assertTrue("Resident session MUST hit (sysNgram=ON, bunsetsu=$bunsetsu, input='$prefix')", nativeSession.lastResidentExactHit())
                        assertEquals(
                            "SystemNgram+FlickTypo candidate parity mismatch (bunsetsu=$bunsetsu, input='$prefix')",
                            expected.candidates.fingerprint(),
                            actual.candidates.fingerprint(),
                        )
                        assertEquals(
                            "SystemNgram+FlickTypo standaloneUnigramMatched mismatch (bunsetsu=$bunsetsu, input='$prefix')",
                            expected.candidates.map { it.standaloneUnigramMatched },
                            actual.candidates.map { it.standaloneUnigramMatched },
                        )
                        if (bunsetsu) {
                            assertEquals(
                                "SystemNgram+FlickTypo splitPatterns mismatch (input='$prefix')",
                                expected.bunsetsuResult?.splitPatterns,
                                actual.bunsetsuResult?.splitPatterns,
                            )
                        }
                    }
                } finally {
                    kotlinSession.close()
                    nativeSession.close()
                }
            }
        }
    }

    @Test
    fun benchmarkBeforeVsAfterConversionLatencyAndMemory() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val loadedNgram = SystemNgramAssetLoader.load(context)
        SystemNgramRuntime.install(loadedNgram)

        val matrix = productionDictionaryReader().loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine = TestEngineFactory.create(
            connectionMatrix = matrix,
            systemNgramDictionaryProvider = SystemNgramRuntime::current,
        )
        val userDict = createEmptyUserDict()
        val predOn = PredictionConfig(
            japanesePredictionEnabled = true,
            aggressiveness = PredictionAggressiveness.STANDARD,
        )

        val sentences = listOf(
            "きょうはいいてんきなのでこうえんをさんぽしてあたらしいほんをよみました",
            "にほんごにゅうりょくのへんかんそくどをちょうぶんでもけんしょうしています",
            "きのうともだちとえきまえのあたらしいかふぇであっておひるごはんをたべた",
            "らいしゅうはかぞくみんなでうみのちかくのりょかんにとまってゆっくりすごす",
        )

        val threadMx = ManagementFactory.getThreadMXBean() as? ThreadMXBean
        val tid = Thread.currentThread().id

        suspend fun runBenchmark(
            label: String,
            disableResident: Boolean,
            enableFlickTypo: Boolean,
        ) {
            ConverterNativeBridge.disableResidentSessionForTest = disableResident
            val latenciesMs = ArrayList<Double>(256)
            var peakResidentNativeBytes = 0L
            var totalJvmAllocBytes = 0L
            var totalQueries = 0
            var residentHits = 0

            // Warmup 1 sentence
            val warmupSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            try {
                for (i in 1..15) {
                    warmupSession.query(
                        KanaKanjiQueryRequest(
                            input = sentences[0].substring(0, i),
                            mode = CandidateQueryMode.NO_TAB_DEFAULT,
                            bunsetsuSeparation = true,
                            n = 12,
                            enabledDictionaryCategories = emptySet(),
                            userDictionaryRepository = userDict,
                            learnRepository = null,
                            omissionSearchEnabled = true,
                            typoCorrectionJapaneseFlickEnabled = enableFlickTypo,
                            typoCorrectionQwertyEnglishEnabled = false,
                            typoCorrectionOffsetScore = 3000,
                            omissionSearchOffsetScore = 1900,
                            beamWidth = 20,
                            predictionConfig = predOn,
                            collectCandidateSegments = true,
                        )
                    )
                }
            } finally {
                warmupSession.close()
            }

            // Measured rounds (3 full typing passes + 5 backspaces per sentence)
            repeat(3) {
                for (sentence in sentences) {
                    val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                    try {
                        val steps = (1..sentence.length).map { sentence.substring(0, it) } +
                            ((sentence.length - 1) downTo (sentence.length - 5)).map { sentence.substring(0, it) }
                        for (prefix in steps) {
                            val allocBefore = threadMx?.getThreadAllocatedBytes(tid) ?: 0L
                            val t0 = System.nanoTime()
                            session.query(
                                KanaKanjiQueryRequest(
                                    input = prefix,
                                    mode = CandidateQueryMode.NO_TAB_DEFAULT,
                                    bunsetsuSeparation = true,
                                    n = 12,
                                    enabledDictionaryCategories = emptySet(),
                                    userDictionaryRepository = userDict,
                                    learnRepository = null,
                                    omissionSearchEnabled = true,
                                    typoCorrectionJapaneseFlickEnabled = enableFlickTypo,
                                    typoCorrectionQwertyEnglishEnabled = false,
                                    typoCorrectionOffsetScore = 3000,
                                    omissionSearchOffsetScore = 1900,
                                    beamWidth = 20,
                                    predictionConfig = predOn,
                                    collectCandidateSegments = true,
                                )
                            )
                            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
                            val allocAfter = threadMx?.getThreadAllocatedBytes(tid) ?: 0L
                            latenciesMs.add(elapsedMs)
                            totalJvmAllocBytes += (allocAfter - allocBefore).coerceAtLeast(0L)
                            totalQueries++
                            if (session.lastResidentExactHit()) residentHits++
                            val resMem = session.lastResidentMemoryBytes()
                            if (resMem > peakResidentNativeBytes) peakResidentNativeBytes = resMem
                        }
                    } finally {
                        session.close()
                    }
                }
            }

            latenciesMs.sort()
            val p50 = percentile(latenciesMs, 0.50)
            val p95 = percentile(latenciesMs, 0.95)
            val p99 = percentile(latenciesMs, 0.99)
            val max = latenciesMs.lastOrNull() ?: 0.0
            val avg = latenciesMs.average()
            val jvmKbPerQuery = totalJvmAllocBytes / 1024.0 / totalQueries.coerceAtLeast(1)
            val nativeKbPeak = peakResidentNativeBytes / 1024.0
            println(
                String.format(
                    Locale.US,
                    "BENCH[%s] queries=%d residentHits=%d | avg=%.3fms p50=%.3fms p95=%.3fms p99=%.3fms max=%.3fms | jvmAlloc=%.1fKiB/query nativePeak=%.1fKiB",
                    label, totalQueries, residentHits, avg, p50, p95, p99, max, jvmKbPerQuery, nativeKbPeak,
                )
            )
            if (!disableResident) {
                assertEquals("Expected 100% resident hits for $label", totalQueries, residentHits)
            }
        }

        // Scenario 1: Default Tenkey + Live Conversion (flickTypo=ON, omission=ON, bunsetsu=ON, pred=ON, n=12)
        runBenchmark("BEFORE_KotlinFallback_FlickON_n12", disableResident = true, enableFlickTypo = true)
        runBenchmark("AFTER_ResidentCpp_FlickON_n12", disableResident = false, enableFlickTypo = true)

        // Scenario 2: FlickTypo=OFF, n=12 (previously hit `n >= 8 && len >= 4` bailout!)
        runBenchmark("BEFORE_KotlinFallback_FlickOFF_n12", disableResident = true, enableFlickTypo = false)
        runBenchmark("AFTER_ResidentCpp_FlickOFF_n12", disableResident = false, enableFlickTypo = false)
    }
}

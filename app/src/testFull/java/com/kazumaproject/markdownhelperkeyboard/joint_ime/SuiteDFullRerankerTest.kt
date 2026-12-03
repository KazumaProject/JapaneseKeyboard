package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.kazumaproject.ai.ImeRerankerEngine
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionAggressiveness
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoCandidateMerger
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoCorrector
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoDecodeConfig
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoMode
import com.kazumaproject.markdownhelperkeyboard.kana_typo.ViterbiCorrectionVerifier
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Full Edition end-to-end JNI test and Suite D Layer C benchmark using real `ime::FimReranker`
 * (`libime_reranker_jni.dylib` on JVM / `libkeyboard_ai.so` on Android) + real GGUF weights.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SuiteDFullRerankerTest {

    data class SuiteDCase(
        val id: String,
        val subsuite: String,
        val left_context: String = "",
        val right_context: String = "",
        val raw_input: String,
        val clean_prefix_reading: String,
        val target_reading: String,
        val expected_surfaces: List<String> = emptyList(),
        val acceptable_surfaces: List<String> = emptyList(),
        val homophone_traps: List<String> = emptyList(),
        val is_clean_complete: Boolean = false,
        val error_count: Int = 0,
        val predicted_extra_chars: Int = 0,
    )

    data class PoolFeatureSnap(
        val surface: String,
        val reading: String,
        val viterbiCost: Int,
        val typoChannelCost: Float,
        val predictedExtraChars: Int,
        val isUserOrLearnedExact: Boolean,
        val isStandaloneUnigram: Boolean,
        val sourceBucket: String,
        val lmScore: Float,
    )

    data class CandidateSnap(
        val surface: String,
        val yomi: String,
        val type: Int,
        val length: Int,
        val score: Int,
        val correctionMask: Int,
        val standaloneUnigramMatched: Boolean,
    )

    data class CaseRecord(
        val id: String,
        val subsuite: String,
        val rawInput: String,
        val cleanPrefixReading: String,
        val targetReading: String,
        val expectedSurfaces: List<String>,
        val acceptableSurfaces: List<String>,
        val homophoneTraps: List<String>,
        val isCleanComplete: Boolean,
        val oracleSurface: String,
        val top5: List<CandidateSnap>,
        val poolFeatures: List<PoolFeatureSnap> = emptyList(),
        val layerAMs: Double,
        val rerankMs: Double,
        val totalMs: Double,
    )

    companion object {
        private const val DEFAULT_FALLBACK_GGUF =
            "/Users/kazuma/JapaneseReranker/artifacts/gguf/v5_xsmall-q4_k_m.gguf"

        private lateinit var engine: KanaKanjiEngine
        private lateinit var userDict: UserDictionaryRepository
        private var correctorCurrent: KanaTypoCorrector? = null

        private fun resolveGgufFile(): File {
            val prop = System.getProperty("sumire.reranker.gguf")
            return File(if (!prop.isNullOrBlank()) prop else DEFAULT_FALLBACK_GGUF)
        }

        private fun assetFile(dir: String, name: String): File {
            val candidates = listOf(
                File("src/main/assets/$dir/$name"),
                File("app/src/main/assets/$dir/$name"),
            )
            return candidates.firstOrNull { it.isFile }
                ?: error("Asset file not found: $dir/$name")
        }

        @BeforeClass
        @JvmStatic
        fun setUpClass() = runBlocking {
            engine = TestEngineFactory.create()
            userDict = mock()
            whenever(userDict.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
            if (System.getProperty("sumire.suited.enable") == "true") {
                val curBin = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, KanaTypoCorrector.MODEL_BIN_FILENAME)
                correctorCurrent = KanaTypoCorrector.fromFiles(
                    modelFile = curBin,
                    charVocabFile = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, "char_vocab.json"),
                    tagVocabFile = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, "tag_vocab.json"),
                    decodeConfig = KanaTypoDecodeConfig.v4FlickPreset(),
                )
            }
            Unit
        }

        @AfterClass
        @JvmStatic
        fun tearDownClass() {
            correctorCurrent?.close()
            correctorCurrent = null
        }
    }

    @Test
    fun realGgufRerankerScoresHomophonesEndToEnd() = runBlocking {
        val gguf = resolveGgufFile()
        assumeTrue("GGUF artifact not found at ${gguf.absolutePath}", gguf.isFile)

        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 4,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = System.getProperty("sumire.reranker.style") ?: "",
        )
        try {
            assertTrue("Failed to load GGUF: ${gguf.absolutePath}", scorer.load(gguf.absolutePath, threads = 4))
            val effMode = scorer.effectiveMode()
            println("RERANKER_SMOKE | model=${gguf.name} effectiveMode=$effMode")

            val pairs = listOf(
                Triple("きのうは", "がっこうにいってきました", listOf("学校に行ってきました", "学校に言ってきました", "学校に言って決め")),
                Triple("", "かめらでしゃしんをとります", listOf("カメラで写真を撮ります", "カメラで写真を取ります")),
                Triple("", "かぜぐすりがよくききます", listOf("風邪薬がよく効きます", "風邪薬がよく聞きます")),
                Triple("", "だいきぼなじしんがおきた", listOf("大規模な地震が起きた", "大規模な自信が起きた")),
                Triple("服を", "きる", listOf("着る", "切る")),
                Triple("紙を", "きる", listOf("切る", "着る")),
            )

            for ((left, reading, cands) in pairs) {
                val res = scorer.scoreCandidates(
                    leftContext = left,
                    rightContext = "",
                    rawInput = reading,
                    candidates = cands,
                    timeoutMs = 200L,
                )
                assertNotNull("Expected non-null score result for $reading", res)
                assertEquals(cands.size, res!!.scores.size)
                val pairsStr = cands.indices.joinToString(", ") { "${cands[it]}=${"%.3f".format(res.scores[it])}" }
                println("RERANKER_SMOKE | $reading [${"%.2f".format(res.elapsedMs)}ms]: $pairsStr")
                // Expected target (index 0) must strictly beat homophone trap (index 1)
                assertTrue(
                    "Expected '${cands[0]}' (${res.scores[0]}) > '${cands[1]}' (${res.scores[1]})",
                    res.scores[0] > res.scores[1],
                )
            }
        } finally {
            scorer.close()
        }
    }

    @Test
    fun runSuiteDWithRealLayerCReranker() = runBlocking {
        assumeTrue(
            "Skipping Full Suite D Layer C benchmark unless -Dsumire.suited.enable=true",
            System.getProperty("sumire.suited.enable") == "true",
        )
        val gguf = resolveGgufFile()
        require(gguf.isFile) { "GGUF model not found: ${gguf.absolutePath}" }

        val inputPath = System.getProperty("sumire.suited.file")
            ?: "/Users/kazuma/JapaneseJointIME/benchmarks/suite_d/suite_d_v1.jsonl"
        val outPath = System.getProperty("sumire.suited.out")
            ?: "/Users/kazuma/JapaneseJointIME/benchmarks/suite_d/reports/phase2_preview_raw.json"
        val tag = System.getProperty("sumire.suited.tag") ?: "layer_c_${gguf.nameWithoutExtension}"
        val style = System.getProperty("sumire.reranker.style") ?: "standard"
        val alpha = System.getProperty("sumire.reranker.alpha")?.toFloatOrNull() ?: 0.0f
        val modeInt = when ((System.getProperty("sumire.reranker.mode") ?: "auto").lowercase()) {
            "fim" -> ImeRerankerEngine.MODE_FIM
            "prose" -> ImeRerankerEngine.MODE_PROSE
            else -> ImeRerankerEngine.MODE_AUTO
        }

        val gson = Gson()
        val cases = File(inputPath).readLines()
            .filter { it.isNotBlank() }
            .map { gson.fromJson(it, SuiteDCase::class.java) }

        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 4,
            preferredMode = modeInt,
            defaultStyle = style,
            lengthPenalty = alpha,
        )
        require(scorer.load(gguf.absolutePath, threads = 4)) {
            "Failed to load GGUF: ${gguf.absolutePath}"
        }
        val effectiveMode = scorer.effectiveMode()
        println("SUITE_D_LAYER_C | model=${gguf.name} effectiveMode=$effectiveMode style='$style' alpha=$alpha")

        try {
            val oracleCache = HashMap<String, String>()
            for (c in cases) {
                if (c.target_reading !in oracleCache) {
                    oracleCache[c.target_reading] = engine.getCandidatesWithoutPrediction(
                        input = c.target_reading,
                        n = 1,
                        enabledDictionaryCategories = emptySet(),
                        userDictionaryRepository = userDict,
                        learnRepository = null,
                        isOmissionSearchEnable = false,
                        enableTypoCorrectionJapaneseFlick = false,
                        typoCorrectionOffsetScore = 3000,
                        omissionSearchOffsetScore = 1900,
                        beamWidth = 20,
                        predictionConfig = PredictionConfig(japanesePredictionEnabled = false),
                    ).firstOrNull()?.string ?: c.target_reading
                }
            }

            val aRows = ArrayList<CaseRecord>(cases.size)
            val acRows = ArrayList<CaseRecord>(cases.size)
            val abcRows = ArrayList<CaseRecord>(cases.size)

            // Warmup
            for (w in cases.take(3)) {
                scorer.scoreCandidates(w.left_context, w.right_context, w.raw_input, w.expected_surfaces.ifEmpty { listOf(w.raw_input) }, style, 200L)
            }

            val fusionCfg = JointCandidateFusion.Config()

            for (c in cases) {
                val tA0 = System.nanoTime()
                // Ask for n=16 (matching production IME candidate strip) so homophone variants reach the K=12 rerank pool.
                val layerACands = engine.getCandidates(
                    input = c.raw_input,
                    n = 16,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = true,
                    enableTypoCorrectionJapaneseFlick = true,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    predictionConfig = PredictionConfig(
                        japanesePredictionEnabled = true,
                        aggressiveness = PredictionAggressiveness.STANDARD,
                    ),
                )
                val aMs = (System.nanoTime() - tA0) / 1e6

                val oracleSurf = oracleCache[c.target_reading] ?: c.target_reading
                aRows.add(
                    CaseRecord(
                        id = c.id,
                        subsuite = c.subsuite,
                        rawInput = c.raw_input,
                        cleanPrefixReading = c.clean_prefix_reading,
                        targetReading = c.target_reading,
                        expectedSurfaces = c.expected_surfaces,
                        acceptableSurfaces = c.acceptable_surfaces,
                        homophoneTraps = c.homophone_traps,
                        isCleanComplete = c.is_clean_complete,
                        oracleSurface = oracleSurf,
                        top5 = layerACands.take(5).map { it.toSnap() },
                        layerAMs = round3(aMs),
                        rerankMs = 0.0,
                        totalMs = round3(aMs),
                    )
                )

                // --- Mode AC: Layer A Pool + Layer C Reranker ---
                val poolA = JointCandidatePoolBuilder.buildPool(
                    rawInput = c.raw_input,
                    layerACandidates = layerACands,
                    layerBVerified = emptyList(),
                )
                val acRes = if (poolA.size > 1) {
                    val rawScores = scorer.scoreCandidates(
                        leftContext = CandidateReranker.clipLeftContext(c.left_context),
                        rightContext = CandidateReranker.clipRightContext(c.right_context),
                        rawInput = c.raw_input,
                        candidates = poolA.map { it.surface },
                        style = style,
                        timeoutMs = 150L,
                    )
                    if (rawScores != null && !rawScores.timedOut && rawScores.scores.size == poolA.size) {
                        val fused = JointCandidateFusion.fuseAndRank(poolA, rawScores.scores, fusionCfg)
                        val merged = if (fused != null) {
                            JointCandidatePoolBuilder.mergeRerankedWithRemainder(fused.map { it.input.candidate }, layerACands)
                        } else layerACands
                        val snaps = poolA.indices.map { i -> poolA[i].toFeatureSnap(rawScores.scores[i]) }
                        Triple(merged, snaps, rawScores.elapsedMs)
                    } else {
                        Triple(layerACands, emptyList(), rawScores?.elapsedMs ?: 0.0)
                    }
                } else {
                    Triple(layerACands, emptyList(), 0.0)
                }
                acRows.add(
                    CaseRecord(
                        id = c.id,
                        subsuite = c.subsuite,
                        rawInput = c.raw_input,
                        cleanPrefixReading = c.clean_prefix_reading,
                        targetReading = c.target_reading,
                        expectedSurfaces = c.expected_surfaces,
                        acceptableSurfaces = c.acceptable_surfaces,
                        homophoneTraps = c.homophone_traps,
                        isCleanComplete = c.is_clean_complete,
                        oracleSurface = oracleSurf,
                        top5 = acRes.first.take(5).map { it.toSnap() },
                        poolFeatures = acRes.second,
                        layerAMs = round3(aMs),
                        rerankMs = round3(acRes.third),
                        totalMs = round3(aMs + acRes.third),
                    )
                )

                // --- Mode ABC: Layer A + Layer B Neural + Layer C Reranker ---
                val corr = correctorCurrent
                val verified = if (corr != null) {
                    val topK = corr.correctTopK(c.raw_input, KanaTypoMode.FLICK)
                    if (!topK.hasCorrections) emptyList() else {
                        val baseNoPred = engine.getCandidatesWithoutPrediction(
                            input = c.raw_input,
                            n = 1,
                            enabledDictionaryCategories = emptySet(),
                            userDictionaryRepository = userDict,
                            learnRepository = null,
                            isOmissionSearchEnable = true,
                            enableTypoCorrectionJapaneseFlick = true,
                            typoCorrectionOffsetScore = 3000,
                            omissionSearchOffsetScore = 1900,
                            beamWidth = 20,
                            predictionConfig = PredictionConfig(japanesePredictionEnabled = false),
                        )
                        val evaluated = topK.candidates.map { rc ->
                            ViterbiCorrectionVerifier.EvaluatedReading(
                                readingCandidate = rc,
                                convertedCandidates = engine.getCandidatesWithoutPrediction(
                                    input = rc.reading,
                                    n = KanaTypoCandidateMerger.MAX_CORRECTION_CANDIDATES,
                                    enabledDictionaryCategories = emptySet(),
                                    userDictionaryRepository = userDict,
                                    learnRepository = null,
                                    isOmissionSearchEnable = true,
                                    enableTypoCorrectionJapaneseFlick = false,
                                    typoCorrectionOffsetScore = 3000,
                                    omissionSearchOffsetScore = 1900,
                                    beamWidth = 20,
                                    predictionConfig = PredictionConfig(japanesePredictionEnabled = false),
                                ),
                            )
                        }
                        ViterbiCorrectionVerifier.verifyAndSelect(
                            originalInput = c.raw_input,
                            originalNormalized = topK.normalizedInput,
                            originalConverted = baseNoPred,
                            evaluatedReadings = evaluated,
                        )
                    }
                } else emptyList()

                val baseAB = if (verified.isNotEmpty()) {
                    KanaTypoCandidateMerger.mergeWithOriginal(layerACands, verified.map { it.candidate })
                } else layerACands

                val poolABC = JointCandidatePoolBuilder.buildPool(
                    rawInput = c.raw_input,
                    layerACandidates = layerACands,
                    layerBVerified = verified,
                )
                val abcRes = if (poolABC.size > 1) {
                    val rawScores = scorer.scoreCandidates(
                        leftContext = CandidateReranker.clipLeftContext(c.left_context),
                        rightContext = CandidateReranker.clipRightContext(c.right_context),
                        rawInput = c.raw_input,
                        candidates = poolABC.map { it.surface },
                        style = style,
                        timeoutMs = 150L,
                    )
                    if (rawScores != null && !rawScores.timedOut && rawScores.scores.size == poolABC.size) {
                        val fused = JointCandidateFusion.fuseAndRank(poolABC, rawScores.scores, fusionCfg)
                        val merged = if (fused != null) {
                            JointCandidatePoolBuilder.mergeRerankedWithRemainder(fused.map { it.input.candidate }, baseAB)
                        } else baseAB
                        val snaps = poolABC.indices.map { i -> poolABC[i].toFeatureSnap(rawScores.scores[i]) }
                        Triple(merged, snaps, rawScores.elapsedMs)
                    } else {
                        Triple(baseAB, emptyList(), rawScores?.elapsedMs ?: 0.0)
                    }
                } else {
                    Triple(baseAB, emptyList(), 0.0)
                }
                abcRows.add(
                    CaseRecord(
                        id = c.id,
                        subsuite = c.subsuite,
                        rawInput = c.raw_input,
                        cleanPrefixReading = c.clean_prefix_reading,
                        targetReading = c.target_reading,
                        expectedSurfaces = c.expected_surfaces,
                        acceptableSurfaces = c.acceptable_surfaces,
                        homophoneTraps = c.homophone_traps,
                        isCleanComplete = c.is_clean_complete,
                        oracleSurface = oracleSurf,
                        top5 = abcRes.first.take(5).map { it.toSnap() },
                        poolFeatures = abcRes.second,
                        layerAMs = round3(aMs),
                        rerankMs = round3(abcRes.third),
                        totalMs = round3(aMs + abcRes.third),
                    )
                )
            }

            val isoNow = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date())

            val payload = linkedMapOf<String, Any>(
                "benchmark" to "Sumire Joint IME Suite D v1 (Layer C Full Reranker)",
                "tag" to tag,
                "gguf_model" to gguf.name,
                "effective_mode" to effectiveMode,
                "generated_at_utc" to isoNow,
                "case_count" to cases.size,
                "modes" to linkedMapOf(
                    "A_pred_standard" to aRows,
                    "AC_rerank_standard" to acRows,
                    "ABC_rerank_standard" to abcRows,
                ),
            )
            val outFile = File(outPath)
            outFile.parentFile?.mkdirs()
            outFile.writeText(GsonBuilder().disableHtmlEscaping().create().toJson(payload), Charsets.UTF_8)
            println("SUITE_D_FULL_RAW_JSON=${outFile.absolutePath}")
        } finally {
            scorer.close()
        }
    }

    private fun Candidate.toSnap() = CandidateSnap(
        surface = string,
        yomi = yomi ?: "",
        type = type.toInt(),
        length = length.toInt(),
        score = score,
        correctionMask = correctionMask,
        standaloneUnigramMatched = standaloneUnigramMatched,
    )

    private fun RerankCandidateInput.toFeatureSnap(lmScore: Float) = PoolFeatureSnap(
        surface = surface,
        reading = reading,
        viterbiCost = viterbiCost,
        typoChannelCost = typoChannelCost,
        predictedExtraChars = predictedExtraChars,
        isUserOrLearnedExact = isUserOrLearnedExact,
        isStandaloneUnigram = isStandaloneUnigram,
        sourceBucket = sourceBucket.name,
        lmScore = lmScore,
    )

    private fun round3(v: Double): Double = kotlin.math.round(v * 1000.0) / 1000.0
}

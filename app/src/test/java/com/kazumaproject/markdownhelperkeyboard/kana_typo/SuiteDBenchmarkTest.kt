package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionAggressiveness
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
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
 * Local Suite D (200 cases: D1-D5) benchmark runner for Sumire Joint IME.
 *
 * Opt-in via `-Dsumire.suited.enable=true`.
 * Reads `/Users/kazuma/JapaneseJointIME/benchmarks/suite_d/suite_d_v1.jsonl` (override with
 * `-Dsumire.suited.file=...`) and writes raw JSON to `-Dsumire.suited.out=...`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SuiteDBenchmarkTest {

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
        val neuralHyps: List<String>,
        val layerAMs: Double,
        val neuralMs: Double,
        val totalMs: Double,
    )

    companion object {
        private lateinit var engine: KanaKanjiEngine
        private lateinit var userDict: UserDictionaryRepository
        private lateinit var correctorCurrent: KanaTypoCorrector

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
            if (System.getProperty("sumire.suited.enable") != "true") return@runBlocking
            engine = TestEngineFactory.create()
            userDict = mock()
            whenever(userDict.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())

            val curBin = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, KanaTypoCorrector.MODEL_BIN_FILENAME)
            correctorCurrent = KanaTypoCorrector.fromFiles(
                modelFile = curBin,
                charVocabFile = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, "char_vocab.json"),
                tagVocabFile = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, "tag_vocab.json"),
                decodeConfig = KanaTypoDecodeConfig.v4FlickPreset(),
            )
            Unit
        }

        @AfterClass
        @JvmStatic
        fun tearDownClass() {
            if (::correctorCurrent.isInitialized) correctorCurrent.close()
        }
    }

    private suspend fun convertNoPred(
        reading: String,
        omission: Boolean,
        flick: Boolean,
        n: Int = 5,
    ): List<Candidate> =
        engine.getCandidatesWithoutPrediction(
            input = reading,
            n = n,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = omission,
            enableTypoCorrectionJapaneseFlick = flick,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
            predictionConfig = PredictionConfig(japanesePredictionEnabled = false),
        )

    private suspend fun convertWithPred(
        reading: String,
        omission: Boolean,
        flick: Boolean,
        aggressiveness: PredictionAggressiveness,
        n: Int = 5,
    ): List<Candidate> =
        engine.getCandidates(
            input = reading,
            n = n,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = omission,
            enableTypoCorrectionJapaneseFlick = flick,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
            predictionConfig = PredictionConfig(
                japanesePredictionEnabled = true,
                aggressiveness = aggressiveness,
            ),
        )

    private data class RunOut(
        val candidates: List<Candidate>,
        val neuralHyps: List<String>,
        val layerAMs: Double,
        val neuralMs: Double,
        val totalMs: Double,
    )

    private suspend fun runMode(modeId: String, input: String): RunOut {
        val totalT0 = System.nanoTime()
        when (modeId) {
            "A_no_pred" -> {
                val cands = convertNoPred(input, omission = true, flick = true, n = 5)
                val ms = (System.nanoTime() - totalT0) / 1e6
                return RunOut(cands, emptyList(), ms, 0.0, ms)
            }
            "A_pred_conservative" -> {
                val cands = convertWithPred(input, omission = true, flick = true, PredictionAggressiveness.CONSERVATIVE, n = 5)
                val ms = (System.nanoTime() - totalT0) / 1e6
                return RunOut(cands, emptyList(), ms, 0.0, ms)
            }
            "A_pred_standard" -> {
                val cands = convertWithPred(input, omission = true, flick = true, PredictionAggressiveness.STANDARD, n = 5)
                val ms = (System.nanoTime() - totalT0) / 1e6
                return RunOut(cands, emptyList(), ms, 0.0, ms)
            }
            "A_pred_aggressive" -> {
                val cands = convertWithPred(input, omission = true, flick = true, PredictionAggressiveness.AGGRESSIVE, n = 5)
                val ms = (System.nanoTime() - totalT0) / 1e6
                return RunOut(cands, emptyList(), ms, 0.0, ms)
            }
            "AB_neural_pred_standard" -> {
                val aT0 = System.nanoTime()
                val basePred = convertWithPred(input, omission = true, flick = true, PredictionAggressiveness.STANDARD, n = 5)
                val aMs = (System.nanoTime() - aT0) / 1e6

                val nT0 = System.nanoTime()
                val topK = correctorCurrent.correctTopK(input, KanaTypoMode.FLICK)
                val nMs = (System.nanoTime() - nT0) / 1e6

                val verified = if (!topK.hasCorrections) {
                    emptyList()
                } else {
                    val baseNoPred = convertNoPred(input, omission = true, flick = true, n = 1)
                    val evaluated = topK.candidates.map { rc ->
                        ViterbiCorrectionVerifier.EvaluatedReading(
                            readingCandidate = rc,
                            convertedCandidates = convertNoPred(
                                reading = rc.reading,
                                omission = true,
                                flick = false,
                                n = KanaTypoCandidateMerger.MAX_CORRECTION_CANDIDATES,
                            ),
                        )
                    }
                    ViterbiCorrectionVerifier.verifyAndSelect(
                        originalInput = input,
                        originalNormalized = topK.normalizedInput,
                        originalConverted = baseNoPred,
                        evaluatedReadings = evaluated,
                    )
                }
                val merged = if (verified.isNotEmpty()) {
                    KanaTypoCandidateMerger.mergeWithOriginal(basePred, verified.map { it.candidate })
                } else {
                    basePred
                }
                val totalMs = (System.nanoTime() - totalT0) / 1e6
                return RunOut(
                    candidates = merged,
                    neuralHyps = topK.candidates.map { "${it.reading}(${"%.2f".format(it.confidence)})" },
                    layerAMs = aMs,
                    neuralMs = nMs,
                    totalMs = totalMs,
                )
            }
            else -> error("Unknown modeId: $modeId")
        }
    }

    @Test
    fun runSuiteDLocalBenchmark() = runBlocking {
        assumeTrue(
            "Skipping Suite D benchmark unless -Dsumire.suited.enable=true",
            System.getProperty("sumire.suited.enable") == "true",
        )
        val inputPath = System.getProperty("sumire.suited.file")
            ?: "/Users/kazuma/JapaneseJointIME/benchmarks/suite_d/suite_d_v1.jsonl"
        val outPath = System.getProperty("sumire.suited.out")
            ?: "/Users/kazuma/JapaneseJointIME/benchmarks/suite_d/reports/suite_d_raw.json"
        val tag = System.getProperty("sumire.suited.tag") ?: "run"

        val gson = Gson()
        val cases = File(inputPath).readLines()
            .filter { it.isNotBlank() }
            .map { gson.fromJson(it, SuiteDCase::class.java) }

        val oracleCache = HashMap<String, String>()
        for (c in cases) {
            if (c.target_reading !in oracleCache) {
                oracleCache[c.target_reading] = convertNoPred(c.target_reading, omission = false, flick = false, n = 1)
                    .firstOrNull()?.string ?: c.target_reading
            }
        }

        val modes = listOf(
            "A_no_pred",
            "A_pred_conservative",
            "A_pred_standard",
            "A_pred_aggressive",
            "AB_neural_pred_standard",
        )

        val resultsByMode = LinkedHashMap<String, List<CaseRecord>>()
        for (modeId in modes) {
            // Warmup
            for (w in cases.take(5)) runMode(modeId, w.raw_input)

            val rows = ArrayList<CaseRecord>(cases.size)
            for (c in cases) {
                val out = runMode(modeId, c.raw_input)
                rows.add(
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
                        oracleSurface = oracleCache[c.target_reading] ?: c.target_reading,
                        top5 = out.candidates.take(5).map { cand ->
                            CandidateSnap(
                                surface = cand.string,
                                yomi = cand.yomi ?: "",
                                type = cand.type.toInt(),
                                length = cand.length.toInt(),
                                score = cand.score,
                                correctionMask = cand.correctionMask,
                                standaloneUnigramMatched = cand.standaloneUnigramMatched,
                            )
                        },
                        neuralHyps = out.neuralHyps,
                        layerAMs = kotlin.math.round(out.layerAMs * 1000.0) / 1000.0,
                        neuralMs = kotlin.math.round(out.neuralMs * 1000.0) / 1000.0,
                        totalMs = kotlin.math.round(out.totalMs * 1000.0) / 1000.0,
                    )
                )
            }
            resultsByMode[modeId] = rows
        }

        val isoNow = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

        val payload = linkedMapOf<String, Any>(
            "benchmark" to "Sumire Joint IME Suite D v1 (200 cases)",
            "tag" to tag,
            "generated_at_utc" to isoNow,
            "case_count" to cases.size,
            "modes" to resultsByMode,
        )

        val outFile = File(outPath)
        outFile.parentFile?.mkdirs()
        outFile.writeText(GsonBuilder().disableHtmlEscaping().create().toJson(payload), Charsets.UTF_8)
        println("SUITE_D_RAW_JSON=${outFile.absolutePath}")
    }
}

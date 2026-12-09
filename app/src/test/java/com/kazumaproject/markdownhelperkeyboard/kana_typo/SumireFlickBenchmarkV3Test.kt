package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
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
 * Local Benchmark v3 Runner:
 *   - `--dev` (`-Dsumire.bench.mode=dev`):     Suite A-Dev (350) + Suite B (~939 prefixes) + Suite C (3,000)
 *   - `--release` (`-Dsumire.bench.mode=release`): adds Suite A-Locked (350) for official G1-G7 gate check
 *
 * Opt-in only via `-Dsumire.bench.enable=true`.
 * Supports optional `-Dsumire.bench.candidateDir=/path/to/v4_3` to evaluate an experimental model
 * side-by-side against M0_off / M1_layer2 / M2_v4_1 / M3_current.
 *
 * Emits `local_v3_raw.json` consumed by `scripts/analyze_benchmark_v3.py`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SumireFlickBenchmarkV3Test {

    data class BenchCase(
        val id: String,
        val suite: String,
        val split: String? = null,
        val category: String,
        val input: String,
        val expected_readings: List<String> = emptyList(),
        val expected_surfaces: List<String> = emptyList(),
        val forbidden_surfaces: List<String> = emptyList(),
        val difficulty: String? = null,
        val length_bucket: String? = null,
        val is_clean: Boolean = false,
    )

    data class PrefixCase(
        val id: String,
        val sentence_id: String,
        val sentence_type: String = "standard",
        val prefix_len: Int = 0,
        val full_len: Int = 0,
        val input: String,
        val full_reading: String,
        val full_surface: String,
    )

    data class CandidateSnap(
        val surface: String,
        val yomi: String,
        val isNeural: Boolean,
        val score: Int,
    )

    data class CaseRecord(
        val id: String,
        val split: String,
        val category: String,
        val difficulty: String,
        val lengthBucket: String,
        val isClean: Boolean,
        val input: String,
        val expectedReadings: List<String>,
        val expectedSurfaces: List<String>,
        val oracleSurface: String,
        val top5: List<CandidateSnap>,
        val neuralHyps: List<String>,
        val verifiedCount: Int,
        val neuralMs: Double,
        val totalMs: Double,
    )

    data class PrefixRecord(
        val id: String,
        val sentenceId: String,
        val sentenceType: String,
        val prefixLen: Int,
        val fullLen: Int,
        val input: String,
        val fullReading: String,
        val top1Surface: String,
        val top1Yomi: String,
        val top1IsNeural: Boolean,
        val verifiedReadings: List<String>,
    )

    companion object {
        private lateinit var engine: KanaKanjiEngine
        private lateinit var userDict: UserDictionaryRepository
        private var correctorV41: KanaTypoCorrector? = null
        private lateinit var correctorCurrent: KanaTypoCorrector
        private var correctorCandidate: KanaTypoCorrector? = null
        private var currentModelSizeBytes: Long = 0L
        private var candidateModelSizeBytes: Long = 0L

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
            if (System.getProperty("sumire.bench.enable") != "true") return@runBlocking
            engine = TestEngineFactory.create()
            userDict = mock()
            whenever(userDict.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())

            val curBin = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, KanaTypoCorrector.MODEL_BIN_FILENAME)
            currentModelSizeBytes = curBin.length()
            correctorCurrent = KanaTypoCorrector.fromFiles(
                modelFile = curBin,
                charVocabFile = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, "char_vocab.json"),
                tagVocabFile = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, "tag_vocab.json"),
                decodeConfig = KanaTypoDecodeConfig.v4FlickPreset(),
            )

            val v41Dir = File("/Users/kazuma/JapaneseHoseiModel/models/kana_typo_flick_v4")
            val v41Bin = File(v41Dir, KanaTypoCorrector.MODEL_BIN_FILENAME)
            if (v41Bin.isFile) {
                correctorV41 = KanaTypoCorrector.fromFiles(
                    modelFile = v41Bin,
                    charVocabFile = File(v41Dir, "char_vocab.json"),
                    tagVocabFile = File(v41Dir, "tag_vocab.json"),
                    decodeConfig = KanaTypoDecodeConfig.v4FlickPreset(),
                )
            }

            val candDirProp = System.getProperty("sumire.bench.candidateDir")
            if (!candDirProp.isNullOrBlank()) {
                val cDir = File(candDirProp)
                val cBin = File(cDir, KanaTypoCorrector.MODEL_BIN_FILENAME)
                require(cBin.isFile) { "Candidate model not found: ${cBin.absolutePath}" }
                candidateModelSizeBytes = cBin.length()
                correctorCandidate = KanaTypoCorrector.fromFiles(
                    modelFile = cBin,
                    charVocabFile = File(cDir, "char_vocab.json"),
                    tagVocabFile = File(cDir, "tag_vocab.json"),
                    decodeConfig = KanaTypoDecodeConfig.v4FlickPreset(),
                )
            }
            Unit
        }

        @AfterClass
        @JvmStatic
        fun tearDownClass() {
            if (::correctorCurrent.isInitialized) correctorCurrent.close()
            correctorV41?.close()
            correctorCandidate?.close()
        }
    }

    private suspend fun convert(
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
        )

    private data class RunOut(
        val merged: List<Candidate>,
        val verified: List<ViterbiCorrectionVerifier.VerifiedCandidate>,
        val neuralTopK: List<ReadingCandidate>,
        val neuralMs: Double,
        val totalMs: Double,
    )

    private suspend fun runModel(modelId: String, input: String, corrector: KanaTypoCorrector?): RunOut {
        val totalT0 = System.nanoTime()
        if (modelId == "M0_off") {
            val base = convert(input, omission = false, flick = false, n = 5)
            return RunOut(base, emptyList(), emptyList(), 0.0, (System.nanoTime() - totalT0) / 1e6)
        }
        val base = convert(input, omission = true, flick = true, n = 5)
        if (modelId == "M1_layer2" || corrector == null) {
            return RunOut(base, emptyList(), emptyList(), 0.0, (System.nanoTime() - totalT0) / 1e6)
        }
        val nT0 = System.nanoTime()
        val topK = corrector.correctTopK(input, KanaTypoMode.FLICK)
        val nMs = (System.nanoTime() - nT0) / 1e6

        val verified = if (!topK.hasCorrections) {
            emptyList()
        } else {
            val evaluated = topK.candidates.map { rc ->
                ViterbiCorrectionVerifier.EvaluatedReading(
                    readingCandidate = rc,
                    convertedCandidates = convert(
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
                originalConverted = base,
                evaluatedReadings = evaluated,
            )
        }
        val merged = if (verified.isNotEmpty()) {
            KanaTypoCandidateMerger.mergeWithOriginal(base, verified.map { it.candidate })
        } else {
            base
        }
        return RunOut(merged, verified, topK.candidates, nMs, (System.nanoTime() - totalT0) / 1e6)
    }

    private suspend fun evalSuite(
        cases: List<BenchCase>,
        models: List<Pair<String, KanaTypoCorrector?>>,
        oracleCache: MutableMap<String, String>,
    ): Map<String, List<CaseRecord>> {
        for (c in cases) {
            val expR = c.expected_readings.firstOrNull() ?: c.input
            if (expR !in oracleCache) {
                oracleCache[expR] = convert(expR, omission = false, flick = false, n = 1)
                    .firstOrNull()?.string ?: expR
            }
        }
        val result = LinkedHashMap<String, List<CaseRecord>>()
        for ((modelId, corrector) in models) {
            for (w in cases.take(3)) runModel(modelId, w.input, corrector)
            val rows = ArrayList<CaseRecord>(cases.size)
            for (c in cases) {
                val out = runModel(modelId, c.input, corrector)
                val primaryExp = c.expected_readings.firstOrNull() ?: c.input
                val oracleSurf = oracleCache[primaryExp] ?: primaryExp
                rows.add(
                    CaseRecord(
                        id = c.id,
                        split = c.split ?: "",
                        category = c.category,
                        difficulty = c.difficulty ?: "medium",
                        lengthBucket = c.length_bucket ?: "",
                        isClean = c.is_clean,
                        input = c.input,
                        expectedReadings = c.expected_readings,
                        expectedSurfaces = c.expected_surfaces,
                        oracleSurface = oracleSurf,
                        top5 = out.merged.take(5).map { cand ->
                            CandidateSnap(
                                surface = cand.string,
                                yomi = cand.yomi ?: "",
                                isNeural = cand.type == CANDIDATE_TYPE_KANA_TYPO_CORRECTION,
                                score = cand.score,
                            )
                        },
                        neuralHyps = out.neuralTopK.map { "${it.reading}(${"%.2f".format(it.confidence)})" },
                        verifiedCount = out.verified.size,
                        neuralMs = kotlin.math.round(out.neuralMs * 1000.0) / 1000.0,
                        totalMs = kotlin.math.round(out.totalMs * 1000.0) / 1000.0,
                    )
                )
            }
            result[modelId] = rows
        }
        return result
    }

    private suspend fun evalPrefixes(
        prefixes: List<PrefixCase>,
        models: List<Pair<String, KanaTypoCorrector?>>,
    ): Map<String, List<PrefixRecord>> {
        val result = LinkedHashMap<String, List<PrefixRecord>>()
        for ((modelId, corrector) in models) {
            if (corrector == null) continue
            val rows = ArrayList<PrefixRecord>(prefixes.size)
            for (p in prefixes) {
                val out = runModel(modelId, p.input, corrector)
                val top1 = out.merged.firstOrNull()
                rows.add(
                    PrefixRecord(
                        id = p.id,
                        sentenceId = p.sentence_id,
                        sentenceType = p.sentence_type,
                        prefixLen = p.prefix_len,
                        fullLen = p.full_len,
                        input = p.input,
                        fullReading = p.full_reading,
                        top1Surface = top1?.string ?: "",
                        top1Yomi = top1?.yomi ?: "",
                        top1IsNeural = top1?.type == CANDIDATE_TYPE_KANA_TYPO_CORRECTION,
                        verifiedReadings = out.verified.map { it.readingCandidate.reading },
                    )
                )
            }
            result[modelId] = rows
        }
        return result
    }

    @Test
    fun runBenchmarkV3LocalSuites() = runBlocking {
        assumeTrue(
            "Skipping Benchmark v3 unless -Dsumire.bench.enable=true",
            System.getProperty("sumire.bench.enable") == "true",
        )
        val benchDir = File(System.getProperty("sumire.bench.dir") ?: "/Users/kazuma/JapaneseHoseiModel/benchmarks/v3")
        val reportDir = File(System.getProperty("sumire.bench.reportDir") ?: "${benchDir.absolutePath}/reports").apply {
            mkdirs()
        }
        val mode = (System.getProperty("sumire.bench.mode") ?: "dev").lowercase()
        val runLocked = mode == "release"
        val runSuiteC = System.getProperty("sumire.bench.tier2") != "false"
        val gson = Gson()

        val aDev = File(benchDir, "suite_a_dev_350.jsonl").readLines().filter { it.isNotBlank() }
            .map { gson.fromJson(it, BenchCase::class.java) }
        val aLocked = if (runLocked) {
            File(benchDir, "suite_a_locked_350.jsonl").readLines().filter { it.isNotBlank() }
                .map { gson.fromJson(it, BenchCase::class.java) }
        } else {
            emptyList()
        }
        val suiteB = File(benchDir, "suite_b_prefix.jsonl").readLines().filter { it.isNotBlank() }
            .map { gson.fromJson(it, PrefixCase::class.java) }
        val suiteC = if (runSuiteC) {
            File(benchDir, "suite_c_statistical_3000.jsonl").readLines().filter { it.isNotBlank() }
                .map { gson.fromJson(it, BenchCase::class.java) }
        } else {
            emptyList()
        }

        val models = buildList<Pair<String, KanaTypoCorrector?>> {
            add("M0_off" to null)
            add("M1_layer2" to null)
            correctorV41?.let { add("M2_v4_1" to it) }
            add("M3_v4_2" to correctorCurrent)
            correctorCandidate?.let { add("M4_candidate" to it) }
        }

        val oracleCache = HashMap<String, String>()
        val aDevRes = evalSuite(aDev, models, oracleCache)
        val aLockedRes = if (aLocked.isNotEmpty()) evalSuite(aLocked, models, oracleCache) else emptyMap()
        val bRes = evalPrefixes(suiteB, models)
        val cRes = if (suiteC.isNotEmpty()) evalSuite(suiteC, models, oracleCache) else emptyMap()

        val isoNow = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

        val payload = linkedMapOf<String, Any>(
            "benchmark" to "Sumire Flick Typo Benchmark v3 (Local)",
            "mode" to mode,
            "generated_at_utc" to isoNow,
            "model_sizes_bytes" to linkedMapOf(
                "M3_v4_2" to currentModelSizeBytes,
                "M4_candidate" to candidateModelSizeBytes,
            ),
            "suite_a_dev_count" to aDev.size,
            "suite_a_locked_count" to aLocked.size,
            "suite_b_count" to suiteB.size,
            "suite_c_count" to suiteC.size,
            "suite_a_dev" to aDevRes,
            "suite_a_locked" to aLockedRes,
            "suite_b_prefix" to bRes,
            "suite_c" to cRes,
        )
        val outFile = File(reportDir, "local_v3_raw.json")
        outFile.writeText(GsonBuilder().disableHtmlEscaping().create().toJson(payload), Charsets.UTF_8)
        println("BENCH_V3_RAW_JSON=${outFile.absolutePath}")
    }
}

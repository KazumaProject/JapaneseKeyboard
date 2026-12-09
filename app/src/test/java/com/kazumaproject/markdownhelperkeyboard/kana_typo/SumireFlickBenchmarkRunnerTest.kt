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
import kotlin.math.ceil

/**
 * Full 4-condition production E2E benchmark runner for `Sumire Flick Typo Benchmark v1`:
 *   - M0 (`off`): Raw [KanaKanjiEngine] without omission/flick/neural
 *   - M1 (`layer2`): Layer 2 LOUDS Flick + Omission only (Neural OFF)
 *   - M2 (`v4.1`): Layer 2 + `v4.1` pure-C++ ARM NEON INT8 + [ViterbiCorrectionVerifier] + [KanaTypoCandidateMerger]
 *   - M3 (`v4.2`): Layer 2 + `v4.2` pure-C++ ARM NEON INT8 (production asset) + [ViterbiCorrectionVerifier] + [KanaTypoCandidateMerger]
 *
 * Run via:
 *   ./gradlew :app:testLiteStandardDebugUnitTest \
 *     --tests "com.kazumaproject.markdownhelperkeyboard.kana_typo.SumireFlickBenchmarkRunnerTest" \
 *     -Dsumire.bench.enable=true --rerun-tasks
 *
 * Optional flags:
 *   -Dsumire.bench.tier2=false          (skip Tier 2 for ~5s rapid Tier 1 + Prefix iteration)
 *   -Dsumire.bench.dir=/path/to/benchmarks
 *   -Dsumire.bench.reportDir=/path/to/reports
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SumireFlickBenchmarkRunnerTest {

    data class BenchCase(
        val id: String,
        val tier: String,
        val category: String,
        val input: String,
        val expected_readings: List<String> = emptyList(),
        val expected_surfaces: List<String> = emptyList(),
        val length_bucket: String = "",
        val is_clean: Boolean = false,
    )

    data class PrefixCase(
        val id: String,
        val sentence_id: String,
        val input: String,
        val full_reading: String,
        val full_surface: String,
        val length_bucket: String = "",
    )

    data class CaseOutcome(
        val caseId: String,
        val category: String,
        val input: String,
        val expectedReading: String,
        val expectedSurfaceDisplay: String,
        val isClean: Boolean,
        val top1Hit: Boolean,
        val top3Hit: Boolean,
        val readingTop1Hit: Boolean,
        val top1Hijack: Boolean,
        val anyCorrectionFp: Boolean,
        val failureCause: String?,
        val gotTop1Surface: String,
        val gotTop1Yomi: String,
        val neuralHyps: List<String>,
        val neuralMs: Double,
        val totalMs: Double,
        val lengthBucket: String,
    )

    data class PrefixOutcome(
        val id: String,
        val sentenceId: String,
        val input: String,
        val fullReading: String,
        val strictEdit: Boolean,
        val harmfulHijack: Boolean,
        val helpfulCompletion: Boolean,
        val gotTop1Surface: String,
        val gotTop1Yomi: String,
    )

    data class LatencyStats(
        val count: Int,
        val meanMs: Double,
        val p50Ms: Double,
        val p95Ms: Double,
        val p99Ms: Double,
    )

    data class CategoryStats(
        val total: Int,
        val top1Ok: Int,
        val top3Ok: Int,
        val top1Acc: Double,
        val top3Acc: Double,
        val top1Hijacks: Int = 0,
        val anyCorrectionFps: Int = 0,
    )

    data class TierSummary(
        val modelId: String,
        val total: Int,
        val noisyTotal: Int,
        val cleanTotal: Int,
        val overallTop1Acc: Double,
        val overallTop3Acc: Double,
        val noisyTop1Acc: Double,
        val noisyTop3Acc: Double,
        val noisyReadingTop1Acc: Double,
        val cleanTop1Acc: Double,
        val cleanTop1HijackRate: Double,
        val cleanTop1HijackCount: Int,
        val cleanAnyCorrectionFpr: Double,
        val cleanAnyCorrectionFpCount: Int,
        val perCategory: Map<String, CategoryStats>,
        val failureCauses: Map<String, Int>,
        val neuralLatencyByBucket: Map<String, LatencyStats>,
        val totalLatencyByBucket: Map<String, LatencyStats>,
    )

    data class PrefixSummary(
        val modelId: String,
        val totalPrefixes: Int,
        val strictEditCount: Int,
        val strictEditRate: Double,
        val harmfulHijackCount: Int,
        val harmfulHijackRate: Double,
        val helpfulCompletionCount: Int,
        val helpfulCompletionRate: Double,
        val harmfulExamples: List<Map<String, String>>,
    )

    data class DeltaVsBaseline(
        val baselineModel: String,
        val targetModel: String,
        val totalCases: Int,
        val noisyTotal: Int,
        val gainCount: Int,
        val regressionCount: Int,
        val netGainCount: Int,
        val noisyTop1DeltaPct: Double,
        val regressionRatePct: Double,
        val gainSamples: List<Map<String, String>>,
        val regressionSamples: List<Map<String, String>>,
    )

    companion object {
        private lateinit var engine: KanaKanjiEngine
        private lateinit var userDict: UserDictionaryRepository
        private var correctorV41: KanaTypoCorrector? = null
        private lateinit var correctorV42: KanaTypoCorrector

        private fun assetFile(dir: String, name: String): File {
            val candidates = listOf(
                File("src/main/assets/$dir/$name"),
                File("app/src/main/assets/$dir/$name"),
            )
            return candidates.firstOrNull { it.isFile }
                ?: error("Asset file not found: $dir/$name")
        }

        private fun resolveBenchmarkDir(): File {
            val override = System.getProperty("sumire.bench.dir")
            val candidates = buildList {
                if (!override.isNullOrBlank()) add(File(override))
                add(File("/Users/kazuma/JapaneseHoseiModel/benchmarks"))
            }
            return candidates.firstOrNull { it.isDirectory }
                ?: error("Benchmark directory not found (checked: $candidates)")
        }

        @BeforeClass
        @JvmStatic
        fun setUpClass() = runBlocking {
            if (System.getProperty("sumire.bench.enable") != "true") return@runBlocking
            engine = TestEngineFactory.create()
            userDict = mock()
            whenever(userDict.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())

            correctorV42 = KanaTypoCorrector.fromFiles(
                modelFile = assetFile(KanaTypoCorrector.FLICK_V4_ASSET_DIR, KanaTypoCorrector.MODEL_BIN_FILENAME),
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
            Unit
        }

        @AfterClass
        @JvmStatic
        fun tearDownClass() {
            if (::correctorV42.isInitialized) correctorV42.close()
            correctorV41?.close()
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

    private data class RunResult(
        val merged: List<Candidate>,
        val verified: List<ViterbiCorrectionVerifier.VerifiedCandidate>,
        val neuralTopK: List<ReadingCandidate>,
        val neuralMs: Double,
        val totalMs: Double,
    )

    private suspend fun runModelOnInput(
        modelId: String,
        input: String,
        corrector: KanaTypoCorrector?,
    ): RunResult {
        val totalT0 = System.nanoTime()
        if (modelId == "M0_off") {
            val base = convert(input, omission = false, flick = false, n = 5)
            val totalMs = (System.nanoTime() - totalT0) / 1e6
            return RunResult(base, emptyList(), emptyList(), 0.0, totalMs)
        }
        val base = convert(input, omission = true, flick = true, n = 5)
        if (modelId == "M1_layer2" || corrector == null) {
            val totalMs = (System.nanoTime() - totalT0) / 1e6
            return RunResult(base, emptyList(), emptyList(), 0.0, totalMs)
        }

        val neuralT0 = System.nanoTime()
        val topK = corrector.correctTopK(input, KanaTypoMode.FLICK)
        val neuralMs = (System.nanoTime() - neuralT0) / 1e6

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
        val totalMs = (System.nanoTime() - totalT0) / 1e6
        return RunResult(merged, verified, topK.candidates, neuralMs, totalMs)
    }

    private fun computeLatencyStats(samples: List<Double>): LatencyStats {
        if (samples.isEmpty()) return LatencyStats(0, 0.0, 0.0, 0.0, 0.0)
        val sorted = samples.sorted()
        fun pct(p: Double): Double {
            val idx = (ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)
            return round3(sorted[idx])
        }
        return LatencyStats(
            count = sorted.size,
            meanMs = round3(sorted.average()),
            p50Ms = pct(0.50),
            p95Ms = pct(0.95),
            p99Ms = pct(0.99),
        )
    }

    private fun round3(v: Double): Double = kotlin.math.round(v * 1000.0) / 1000.0
    private fun round2(v: Double): Double = kotlin.math.round(v * 100.0) / 100.0

    private suspend fun evaluateTier(
        cases: List<BenchCase>,
        models: List<Pair<String, KanaTypoCorrector?>>,
        oracleSurfaceCache: MutableMap<String, String>,
    ): Pair<Map<String, TierSummary>, Map<String, List<CaseOutcome>>> {
        // Precompute oracle clean surfaces for expected readings and M0 clean baseline surfaces
        val m0CleanTop1 = HashMap<String, String>(cases.size)
        for (c in cases) {
            val expR = c.expected_readings.firstOrNull() ?: c.input
            if (expR !in oracleSurfaceCache) {
                oracleSurfaceCache[expR] = convert(expR, omission = false, flick = false, n = 1)
                    .firstOrNull()?.string ?: expR
            }
            if (c.is_clean && c.input !in m0CleanTop1) {
                m0CleanTop1[c.input] = oracleSurfaceCache[c.input]
                    ?: (convert(c.input, omission = false, flick = false, n = 1).firstOrNull()?.string ?: c.input)
            }
        }

        val summaries = LinkedHashMap<String, TierSummary>()
        val allOutcomes = LinkedHashMap<String, List<CaseOutcome>>()

        for ((modelId, corrector) in models) {
            // Warmup 3 inputs
            for (w in cases.take(3)) {
                runModelOnInput(modelId, w.input, corrector)
            }

            val outcomes = ArrayList<CaseOutcome>(cases.size)
            for (c in cases) {
                val res = runModelOnInput(modelId, c.input, corrector)
                val expReadings = c.expected_readings.toSet()
                val primaryExpReading = c.expected_readings.firstOrNull() ?: c.input
                val oracleSurf = oracleSurfaceCache[primaryExpReading] ?: primaryExpReading
                val expSurfaces = if (c.expected_surfaces.isNotEmpty()) {
                    (c.expected_surfaces + oracleSurf).toSet()
                } else {
                    setOf(oracleSurf)
                }

                val top1 = res.merged.firstOrNull()
                val top1Str = top1?.string ?: ""
                val top1Yomi = top1?.yomi ?: ""

                fun candMatchesTarget(cand: Candidate): Boolean {
                    val yomi = cand.yomi
                    if (yomi != null && yomi in expReadings) return true
                    if (cand.string in expSurfaces) return true
                    if (res.verified.any { it.readingCandidate.reading in expReadings && it.candidate.string == cand.string }) {
                        return true
                    }
                    return false
                }

                val top1Hit: Boolean
                val top3Hit: Boolean
                val readingTop1Hit: Boolean
                val top1Hijack: Boolean
                val anyCorrectionFp: Boolean
                var failureCause: String? = null

                if (c.is_clean) {
                    val cleanM0 = m0CleanTop1[c.input] ?: oracleSurf
                    val validCleanSurfaces = expSurfaces + cleanM0
                    val isNeuralOverride = top1?.type == CANDIDATE_TYPE_KANA_TYPO_CORRECTION &&
                        top1Yomi != c.input &&
                        top1Str !in validCleanSurfaces
                    val isLayer2Override = top1 != null &&
                        top1Yomi.isNotEmpty() &&
                        top1Yomi != c.input &&
                        top1Str !in validCleanSurfaces
                    top1Hijack = isNeuralOverride || isLayer2Override
                    anyCorrectionFp = res.verified.any {
                        it.readingCandidate.reading != c.input && it.candidate.string !in validCleanSurfaces
                    }
                    top1Hit = !top1Hijack
                    top3Hit = !top1Hijack
                    readingTop1Hit = !top1Hijack
                    if (top1Hijack) {
                        failureCause = if (isNeuralOverride) "CLEAN_NEURAL_HIJACK" else "CLEAN_L2_HIJACK"
                    }
                } else {
                    top1Hijack = false
                    anyCorrectionFp = false
                    top1Hit = top1 != null && candMatchesTarget(top1)
                    top3Hit = res.merged.take(3).any { candMatchesTarget(it) }
                    readingTop1Hit = top1 != null && (
                        top1Yomi in expReadings ||
                            res.verified.any { it.readingCandidate.reading in expReadings && it.candidate.string == top1Str }
                        )
                    if (!top1Hit) {
                        val neuralHadTarget = res.neuralTopK.any { it.reading in expReadings }
                        val verifierAcceptedTarget = res.verified.any { it.readingCandidate.reading in expReadings }
                        failureCause = when {
                            modelId == "M0_off" || modelId == "M1_layer2" -> "BASE_MISS"
                            !neuralHadTarget -> "NEURAL_MISS"
                            !verifierAcceptedTarget -> "VITERBI_REJECT"
                            res.merged.any { candMatchesTarget(it) } -> "MERGER_LOSS"
                            else -> "DICT_RANK"
                        }
                    }
                }

                outcomes.add(
                    CaseOutcome(
                        caseId = c.id,
                        category = c.category,
                        input = c.input,
                        expectedReading = primaryExpReading,
                        expectedSurfaceDisplay = c.expected_surfaces.firstOrNull() ?: oracleSurf,
                        isClean = c.is_clean,
                        top1Hit = top1Hit,
                        top3Hit = top3Hit,
                        readingTop1Hit = readingTop1Hit,
                        top1Hijack = top1Hijack,
                        anyCorrectionFp = anyCorrectionFp,
                        failureCause = failureCause,
                        gotTop1Surface = top1Str,
                        gotTop1Yomi = top1Yomi,
                        neuralHyps = res.neuralTopK.map { "${it.reading}(${"%.2f".format(it.confidence)})" },
                        neuralMs = res.neuralMs,
                        totalMs = res.totalMs,
                        lengthBucket = c.length_bucket.ifEmpty { "other" },
                    )
                )
            }

            allOutcomes[modelId] = outcomes
            summaries[modelId] = summarizeTier(modelId, outcomes)
        }

        return summaries to allOutcomes
    }

    private fun summarizeTier(modelId: String, outcomes: List<CaseOutcome>): TierSummary {
        val noisy = outcomes.filter { !it.isClean }
        val clean = outcomes.filter { it.isClean }

        val perCat = LinkedHashMap<String, CategoryStats>()
        for ((cat, list) in outcomes.groupBy { it.category }) {
            val t1 = list.count { it.top1Hit }
            val t3 = list.count { it.top3Hit }
            perCat[cat] = CategoryStats(
                total = list.size,
                top1Ok = t1,
                top3Ok = t3,
                top1Acc = round2(t1 * 100.0 / list.size),
                top3Acc = round2(t3 * 100.0 / list.size),
                top1Hijacks = list.count { it.top1Hijack },
                anyCorrectionFps = list.count { it.anyCorrectionFp },
            )
        }

        val causes = outcomes.mapNotNull { it.failureCause }.groupingBy { it }.eachCount()
        val bucketOrder = listOf("3-6", "7-15", "16-30", "31-60")
        val neuralByBucket = LinkedHashMap<String, LatencyStats>()
        val totalByBucket = LinkedHashMap<String, LatencyStats>()
        for (b in bucketOrder) {
            val sub = outcomes.filter { it.lengthBucket == b }
            if (sub.isNotEmpty()) {
                neuralByBucket[b] = computeLatencyStats(sub.map { it.neuralMs })
                totalByBucket[b] = computeLatencyStats(sub.map { it.totalMs })
            }
        }
        neuralByBucket["all"] = computeLatencyStats(outcomes.map { it.neuralMs })
        totalByBucket["all"] = computeLatencyStats(outcomes.map { it.totalMs })

        val cleanHijacks = clean.count { it.top1Hijack }
        val cleanAnyFp = clean.count { it.anyCorrectionFp }

        return TierSummary(
            modelId = modelId,
            total = outcomes.size,
            noisyTotal = noisy.size,
            cleanTotal = clean.size,
            overallTop1Acc = round2(outcomes.count { it.top1Hit } * 100.0 / outcomes.size.coerceAtLeast(1)),
            overallTop3Acc = round2(outcomes.count { it.top3Hit } * 100.0 / outcomes.size.coerceAtLeast(1)),
            noisyTop1Acc = round2(noisy.count { it.top1Hit } * 100.0 / noisy.size.coerceAtLeast(1)),
            noisyTop3Acc = round2(noisy.count { it.top3Hit } * 100.0 / noisy.size.coerceAtLeast(1)),
            noisyReadingTop1Acc = round2(noisy.count { it.readingTop1Hit } * 100.0 / noisy.size.coerceAtLeast(1)),
            cleanTop1Acc = round2(clean.count { it.top1Hit } * 100.0 / clean.size.coerceAtLeast(1)),
            cleanTop1HijackRate = round2(cleanHijacks * 100.0 / clean.size.coerceAtLeast(1)),
            cleanTop1HijackCount = cleanHijacks,
            cleanAnyCorrectionFpr = round2(cleanAnyFp * 100.0 / clean.size.coerceAtLeast(1)),
            cleanAnyCorrectionFpCount = cleanAnyFp,
            perCategory = perCat,
            failureCauses = causes,
            neuralLatencyByBucket = neuralByBucket,
            totalLatencyByBucket = totalByBucket,
        )
    }

    private suspend fun evaluatePrefixes(
        prefixes: List<PrefixCase>,
        models: List<Pair<String, KanaTypoCorrector?>>,
    ): Map<String, PrefixSummary> {
        val out = LinkedHashMap<String, PrefixSummary>()
        for ((modelId, corrector) in models) {
            if (corrector == null) continue
            val results = ArrayList<PrefixOutcome>(prefixes.size)
            for (p in prefixes) {
                val r = runModelOnInput(modelId, p.input, corrector)
                val top1 = r.merged.firstOrNull()
                val top1Str = top1?.string ?: ""
                val top1Yomi = top1?.yomi ?: ""
                val strictEdit = r.verified.any { it.readingCandidate.reading != p.input }
                val isTop1Neural = top1?.type == CANDIDATE_TYPE_KANA_TYPO_CORRECTION && top1Yomi != p.input
                val isCompatibleCompletion = isTop1Neural &&
                    top1Yomi.length > p.input.length &&
                    p.full_reading.startsWith(top1Yomi)
                val harmfulHijack = isTop1Neural && !isCompatibleCompletion
                results.add(
                    PrefixOutcome(
                        id = p.id,
                        sentenceId = p.sentence_id,
                        input = p.input,
                        fullReading = p.full_reading,
                        strictEdit = strictEdit,
                        harmfulHijack = harmfulHijack,
                        helpfulCompletion = isCompatibleCompletion,
                        gotTop1Surface = top1Str,
                        gotTop1Yomi = top1Yomi,
                    )
                )
            }
            val strictN = results.count { it.strictEdit }
            val harmfulList = results.filter { it.harmfulHijack }
            val helpfulN = results.count { it.helpfulCompletion }
            out[modelId] = PrefixSummary(
                modelId = modelId,
                totalPrefixes = results.size,
                strictEditCount = strictN,
                strictEditRate = round2(strictN * 100.0 / results.size.coerceAtLeast(1)),
                harmfulHijackCount = harmfulList.size,
                harmfulHijackRate = round2(harmfulList.size * 100.0 / results.size.coerceAtLeast(1)),
                helpfulCompletionCount = helpfulN,
                helpfulCompletionRate = round2(helpfulN * 100.0 / results.size.coerceAtLeast(1)),
                harmfulExamples = harmfulList.take(25).map {
                    mapOf(
                        "id" to it.id,
                        "input" to it.input,
                        "full_reading" to it.fullReading,
                        "got_surface" to it.gotTop1Surface,
                        "got_yomi" to it.gotTop1Yomi,
                    )
                },
            )
        }
        return out
    }

    private fun computeDelta(
        baseId: String,
        targetId: String,
        baseOutcomes: List<CaseOutcome>,
        targetOutcomes: List<CaseOutcome>,
    ): DeltaVsBaseline {
        val baseMap = baseOutcomes.associateBy { it.caseId }
        val gains = ArrayList<CaseOutcome>()
        val regs = ArrayList<CaseOutcome>()
        var noisyBaseOk = 0
        var noisyTargetOk = 0
        var noisyTotal = 0

        for (t in targetOutcomes) {
            val b = baseMap[t.caseId] ?: continue
            if (!t.isClean) {
                noisyTotal++
                if (b.top1Hit) noisyBaseOk++
                if (t.top1Hit) noisyTargetOk++
            }
            if (!b.top1Hit && t.top1Hit) gains.add(t)
            if (b.top1Hit && !t.top1Hit) regs.add(t)
        }

        return DeltaVsBaseline(
            baselineModel = baseId,
            targetModel = targetId,
            totalCases = targetOutcomes.size,
            noisyTotal = noisyTotal,
            gainCount = gains.size,
            regressionCount = regs.size,
            netGainCount = gains.size - regs.size,
            noisyTop1DeltaPct = round2((noisyTargetOk - noisyBaseOk) * 100.0 / noisyTotal.coerceAtLeast(1)),
            regressionRatePct = round2(regs.size * 100.0 / targetOutcomes.size.coerceAtLeast(1)),
            gainSamples = gains.take(25).map {
                mapOf("id" to it.caseId, "cat" to it.category, "input" to it.input, "got" to it.gotTop1Surface)
            },
            regressionSamples = regs.take(40).map {
                val b = baseMap[it.caseId]
                mapOf(
                    "id" to it.caseId,
                    "cat" to it.category,
                    "input" to it.input,
                    "expected" to "${it.expectedReading} (${it.expectedSurfaceDisplay})",
                    "base_got" to "${b?.gotTop1Surface} (y=${b?.gotTop1Yomi})",
                    "target_got" to "${it.gotTop1Surface} (y=${it.gotTop1Yomi})",
                    "cause" to (it.failureCause ?: ""),
                )
            },
        )
    }

    @Test
    fun runFullSumireFlickBenchmarkV1() = runBlocking {
        assumeTrue(
            "Skipping heavy 4-condition benchmark unless -Dsumire.bench.enable=true",
            System.getProperty("sumire.bench.enable") == "true",
        )

        val benchDir = resolveBenchmarkDir()
        val reportDir = File(System.getProperty("sumire.bench.reportDir") ?: "${benchDir.absolutePath}/reports").apply {
            mkdirs()
        }
        val runTier2 = System.getProperty("sumire.bench.tier2") != "false"

        val gson = Gson()
        val tier1Cases = File(benchDir, "sumire_flick_bench_v1_tier1.jsonl")
            .readLines().filter { it.isNotBlank() }.map { gson.fromJson(it, BenchCase::class.java) }
        val prefixCases = File(benchDir, "sumire_flick_bench_v1_prefix.jsonl")
            .readLines().filter { it.isNotBlank() }.map { gson.fromJson(it, PrefixCase::class.java) }
        val tier2Cases = if (runTier2) {
            File(benchDir, "sumire_flick_bench_v1_tier2.jsonl")
                .readLines().filter { it.isNotBlank() }.map { gson.fromJson(it, BenchCase::class.java) }
        } else {
            emptyList()
        }

        val models = buildList<Pair<String, KanaTypoCorrector?>> {
            add("M0_off" to null)
            add("M1_layer2" to null)
            correctorV41?.let { add("M2_v4_1" to it) }
            add("M3_v4_2" to correctorV42)
        }

        val oracleCache = HashMap<String, String>()
        val (t1Summaries, t1Outcomes) = evaluateTier(tier1Cases, models, oracleCache)
        val prefixSummaries = evaluatePrefixes(prefixCases, models)
        val (t2Summaries, t2Outcomes) = if (tier2Cases.isNotEmpty()) {
            evaluateTier(tier2Cases, models, oracleCache)
        } else {
            emptyMap<String, TierSummary>() to emptyMap<String, List<CaseOutcome>>()
        }

        val t1Deltas = LinkedHashMap<String, DeltaVsBaseline>()
        val m1T1 = t1Outcomes["M1_layer2"]!!
        t1Outcomes["M2_v4_1"]?.let { t1Deltas["M1_to_M2"] = computeDelta("M1_layer2", "M2_v4_1", m1T1, it) }
        t1Deltas["M1_to_M3"] = computeDelta("M1_layer2", "M3_v4_2", m1T1, t1Outcomes["M3_v4_2"]!!)
        t1Outcomes["M2_v4_1"]?.let { t1Deltas["M2_to_M3"] = computeDelta("M2_v4_1", "M3_v4_2", it, t1Outcomes["M3_v4_2"]!!) }

        val t2Deltas = LinkedHashMap<String, DeltaVsBaseline>()
        if (t2Outcomes.isNotEmpty()) {
            val m1T2 = t2Outcomes["M1_layer2"]!!
            t2Outcomes["M2_v4_1"]?.let { t2Deltas["M1_to_M2"] = computeDelta("M1_layer2", "M2_v4_1", m1T2, it) }
            t2Deltas["M1_to_M3"] = computeDelta("M1_layer2", "M3_v4_2", m1T2, t2Outcomes["M3_v4_2"]!!)
            t2Outcomes["M2_v4_1"]?.let { t2Deltas["M2_to_M3"] = computeDelta("M2_v4_1", "M3_v4_2", it, t2Outcomes["M3_v4_2"]!!) }
        }

        // Evaluate recommended release gates on M3_v4_2
        val m3T1 = t1Summaries["M3_v4_2"]!!
        val m3Pfx = prefixSummaries["M3_v4_2"]!!
        val m3T2 = t2Summaries["M3_v4_2"]
        val m1ToM3T1 = t1Deltas["M1_to_M3"]!!

        val gates = LinkedHashMap<String, Map<String, Any>>()
        fun addGate(name: String, actual: Double, threshold: String, passed: Boolean) {
            gates[name] = mapOf("actual" to actual, "threshold" to threshold, "passed" to passed)
        }
        addGate("tier1_clean_top1_hijack_pct", m3T1.cleanTop1HijackRate, "< 0.5%", m3T1.cleanTop1HijackRate < 0.5)
        if (m3T2 != null) {
            addGate("tier2_clean_top1_hijack_pct", m3T2.cleanTop1HijackRate, "< 0.5%", m3T2.cleanTop1HijackRate < 0.5)
        }
        addGate("prefix_harmful_top1_hijack_pct", m3Pfx.harmfulHijackRate, "< 1.0%", m3Pfx.harmfulHijackRate < 1.0)
        addGate("tier1_overall_top1_pct", m3T1.overallTop1Acc, ">= 85.0%", m3T1.overallTop1Acc >= 85.0)
        addGate("tier1_overall_top3_pct", m3T1.overallTop3Acc, ">= 92.0%", m3T1.overallTop3Acc >= 92.0)
        addGate("tier1_noisy_gain_vs_m1_pt", m1ToM3T1.noisyTop1DeltaPct, ">= +15.0pt", m1ToM3T1.noisyTop1DeltaPct >= 15.0)
        addGate("tier1_regression_vs_m1_pct", m1ToM3T1.regressionRatePct, "< 1.0%", m1ToM3T1.regressionRatePct < 1.0)

        val isoNow = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

        val m3T1Failures = t1Outcomes["M3_v4_2"]!!.filter { !it.top1Hit }.map {
            mapOf(
                "id" to it.caseId,
                "cat" to it.category,
                "input" to it.input,
                "expected" to "${it.expectedReading} (${it.expectedSurfaceDisplay})",
                "got" to "${it.gotTop1Surface} (y=${it.gotTop1Yomi})",
                "cause" to (it.failureCause ?: ""),
                "hyps" to it.neuralHyps.joinToString(", "),
            )
        }

        val m3T2Hijacks = t2Outcomes["M3_v4_2"]?.filter { it.top1Hijack }?.map {
            mapOf(
                "id" to it.caseId,
                "cat" to it.category,
                "input" to it.input,
                "got" to "${it.gotTop1Surface} (y=${it.gotTop1Yomi})",
                "cause" to (it.failureCause ?: ""),
                "hyps" to it.neuralHyps.joinToString(", "),
            )
        } ?: emptyList()

        val reportPayload = linkedMapOf<String, Any>(
            "benchmark" to "Sumire Flick Typo Benchmark v1",
            "generated_at_utc" to isoNow,
            "tier1_count" to tier1Cases.size,
            "prefix_count" to prefixCases.size,
            "tier2_count" to tier2Cases.size,
            "release_gates_M3_v4_2" to gates,
            "tier1_summaries" to t1Summaries,
            "tier1_deltas" to t1Deltas,
            "prefix_summaries" to prefixSummaries,
            "tier2_summaries" to t2Summaries,
            "tier2_deltas" to t2Deltas,
            "m3_tier1_failures" to m3T1Failures,
            "m3_tier2_clean_hijacks" to m3T2Hijacks,
        )

        val prettyGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
        val jsonOut = File(reportDir, "sumire_flick_bench_v1_report.json")
        jsonOut.writeText(prettyGson.toJson(reportPayload) + "\n", Charsets.UTF_8)

        val mdOut = File(reportDir, "sumire_flick_bench_v1_report.md")
        mdOut.writeText(
            renderMarkdownReport(
                isoNow = isoNow,
                t1Count = tier1Cases.size,
                pfxCount = prefixCases.size,
                t2Count = tier2Cases.size,
                gates = gates,
                t1Summaries = t1Summaries,
                t1Deltas = t1Deltas,
                prefixSummaries = prefixSummaries,
                t2Summaries = t2Summaries,
                t2Deltas = t2Deltas,
                m3T1Failures = m3T1Failures,
                m3T2Hijacks = m3T2Hijacks,
            ),
            Charsets.UTF_8,
        )

        println("BENCH_REPORT_JSON=${jsonOut.absolutePath}")
        println("BENCH_REPORT_MD=${mdOut.absolutePath}")
        println("BENCH_SUMMARY_T1_M3 | Top1=${m3T1.overallTop1Acc}% Top3=${m3T1.overallTop3Acc}% NoisyTop1=${m3T1.noisyTop1Acc}% CleanHijack=${m3T1.cleanTop1HijackRate}% (${m3T1.cleanTop1HijackCount}/${m3T1.cleanTotal}) GainVsM1=+${m1ToM3T1.gainCount}/-${m1ToM3T1.regressionCount}")
        println("BENCH_SUMMARY_PFX_M3 | HarmfulHijack=${m3Pfx.harmfulHijackRate}% (${m3Pfx.harmfulHijackCount}/${m3Pfx.totalPrefixes}) Helpful=${m3Pfx.helpfulCompletionCount}")
        if (m3T2 != null) {
            val d2 = t2Deltas["M1_to_M3"]!!
            println("BENCH_SUMMARY_T2_M3 | Top1=${m3T2.overallTop1Acc}% Top3=${m3T2.overallTop3Acc}% NoisyTop1=${m3T2.noisyTop1Acc}% CleanHijack=${m3T2.cleanTop1HijackRate}% (${m3T2.cleanTop1HijackCount}/${m3T2.cleanTotal}) GainVsM1=+${d2.gainCount}/-${d2.regressionCount}")
        }
    }

    private fun renderMarkdownReport(
        isoNow: String,
        t1Count: Int,
        pfxCount: Int,
        t2Count: Int,
        gates: Map<String, Map<String, Any>>,
        t1Summaries: Map<String, TierSummary>,
        t1Deltas: Map<String, DeltaVsBaseline>,
        prefixSummaries: Map<String, PrefixSummary>,
        t2Summaries: Map<String, TierSummary>,
        t2Deltas: Map<String, DeltaVsBaseline>,
        m3T1Failures: List<Map<String, String>>,
        m3T2Hijacks: List<Map<String, String>>,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("# Sumire Flick Typo Benchmark v1 — 評価レポート")
        sb.appendLine()
        sb.appendLine("- 生成日時 (UTC): `$isoNow`")
        sb.appendLine("- 対象件数: Tier 1 (Handcrafted Held-out) = **$t1Count 件** / Composing Prefix = **$pfxCount 件** / Tier 2 (Disjoint Statistical) = **$t2Count 件**")
        sb.appendLine()

        sb.appendLine("## 1. リリースゲート判定（M3: `v4.2` 純 C++ ARM NEON）")
        sb.appendLine()
        sb.appendLine("| ゲート項目 | 実測値 | 基準 | 判定 |")
        sb.appendLine("|---|---:|---|---|")
        for ((k, v) in gates) {
            val status = if (v["passed"] == true) "PASS" else "FAIL"
            sb.appendLine("| `$k` | `${v["actual"]}` | `${v["threshold"]}` | **$status** |")
        }
        sb.appendLine()

        fun appendTierComparison(title: String, summaries: Map<String, TierSummary>, deltas: Map<String, DeltaVsBaseline>) {
            if (summaries.isEmpty()) return
            sb.appendLine("## $title")
            sb.appendLine()
            sb.appendLine("| モデル | 全体 Top-1 | 全体 Top-3 | 誤打 Top-1 | 誤打 Top-3 | Clean 維持 | Clean Top-1 誤爆 | Clean 不要補正 FPR | C++ 推論 p50 / p95 |")
            sb.appendLine("|---|---:|---:|---:|---:|---:|---:|---:|---:|")
            for ((id, s) in summaries) {
                val lat = s.neuralLatencyByBucket["all"]
                val latStr = if (lat != null && lat.meanMs > 0) "${lat.p50Ms}ms / ${lat.p95Ms}ms" else "-"
                sb.appendLine("| `$id` | **${s.overallTop1Acc}%** | ${s.overallTop3Acc}% | ${s.noisyTop1Acc}% | ${s.noisyTop3Acc}% | ${s.cleanTop1Acc}% | ${s.cleanTop1HijackRate}% (${s.cleanTop1HijackCount}/${s.cleanTotal}) | ${s.cleanAnyCorrectionFpr}% (${s.cleanAnyCorrectionFpCount}/${s.cleanTotal}) | $latStr |")
            }
            sb.appendLine()

            if (deltas.isNotEmpty()) {
                sb.appendLine("### ベースライン差分（+新規救済 / -劣化）")
                sb.appendLine()
                sb.appendLine("| 比較 | 新規救済 (+Gain) | 劣化 (-Reg) | 純増 (Net) | 誤打 Top-1 増分 | 劣化率 |")
                sb.appendLine("|---|---:|---:|---:|---:|---:|")
                for ((k, d) in deltas) {
                    sb.appendLine("| `$k` | +${d.gainCount} | -${d.regressionCount} | **${if (d.netGainCount >= 0) "+" else ""}${d.netGainCount}** | ${if (d.noisyTop1DeltaPct >= 0) "+" else ""}${d.noisyTop1DeltaPct}pt | ${d.regressionRatePct}% |")
                }
                sb.appendLine()
            }

            // Category matrix across all models
            val cats = summaries.values.first().perCategory.keys
            sb.appendLine("### カテゴリ別 Top-1 正解率")
            sb.appendLine()
            sb.append("| カテゴリ | 件数 |")
            for (id in summaries.keys) sb.append(" `$id` |")
            sb.appendLine()
            sb.append("|---|---:|")
            for (_id in summaries.keys) sb.append("---:|")
            sb.appendLine()
            for (cat in cats) {
                val tot = summaries.values.first().perCategory[cat]?.total ?: 0
                sb.append("| `$cat` | $tot |")
                for (s in summaries.values) {
                    val cs = s.perCategory[cat]
                    sb.append(" ${cs?.top1Acc ?: 0.0}% (${cs?.top1Ok ?: 0}/$tot) |")
                }
                sb.appendLine()
            }
            sb.appendLine()

            val m3 = summaries["M3_v4_2"]
            if (m3 != null) {
                sb.appendLine("### `M3_v4_2` 失敗原因内訳 & 文字長別レイテンシ")
                sb.appendLine()
                sb.appendLine("- 失敗原因: " + m3.failureCauses.entries.joinToString(", ") { "`${it.key}`=${it.value}" })
                sb.appendLine()
                sb.appendLine("| 文字長バケット | 件数 | C++推論 mean / p50 / p95 / p99 | 総E2E mean / p50 / p95 / p99 |")
                sb.appendLine("|---|---:|---:|---:|")
                for ((b, nLat) in m3.neuralLatencyByBucket) {
                    val tLat = m3.totalLatencyByBucket[b]
                    sb.appendLine("| `$b` | ${nLat.count} | ${nLat.meanMs} / ${nLat.p50Ms} / ${nLat.p95Ms} / ${nLat.p99Ms} ms | ${tLat?.meanMs} / ${tLat?.p50Ms} / ${tLat?.p95Ms} / ${tLat?.p99Ms} ms |")
                }
                sb.appendLine()
            }
        }

        appendTierComparison("2. Tier 1（ハンドクラフト実利用 Held-out: $t1Count 件）", t1Summaries, t1Deltas)

        sb.appendLine("## 3. 入力途中（Composing Prefix: $pfxCount 件）安全性")
        sb.appendLine()
        sb.appendLine("| モデル | 総Prefix | 厳格編集率 | 有害 1位乗っ取り率 (Hijack) | 有益補完 (Completion) |")
        sb.appendLine("|---|---:|---:|---:|---:|")
        for ((id, ps) in prefixSummaries) {
            sb.appendLine("| `$id` | ${ps.totalPrefixes} | ${ps.strictEditRate}% (${ps.strictEditCount}) | **${ps.harmfulHijackRate}% (${ps.harmfulHijackCount})** | ${ps.helpfulCompletionRate}% (${ps.helpfulCompletionCount}) |")
        }
        sb.appendLine()
        val pfxM3 = prefixSummaries["M3_v4_2"]
        if (pfxM3 != null && pfxM3.harmfulExamples.isNotEmpty()) {
            sb.appendLine("### `M3_v4_2` 入力途中の有害 1位乗っ取り一覧")
            sb.appendLine()
            for (ex in pfxM3.harmfulExamples) {
                sb.appendLine("- `${ex["id"]}`: 入力=`${ex["input"]}` (本文=`${ex["full_reading"]}`) → 1位=`${ex["got_surface"]}` (読み=`${ex["got_yomi"]}`)")
            }
            sb.appendLine()
        }

        appendTierComparison("4. Tier 2（完全未見 統計テスト: $t2Count 件）", t2Summaries, t2Deltas)

        if (m3T1Failures.isNotEmpty()) {
            sb.appendLine("## 5. `M3_v4_2` Tier 1 失敗・誤爆ケース一覧（全 ${m3T1Failures.size} 件）")
            sb.appendLine()
            sb.appendLine("| ID | カテゴリ | 入力 | 正解 | 出力 1位 | 原因 | ニューラル候補 |")
            sb.appendLine("|---|---|---|---|---|---|---|")
            for (f in m3T1Failures) {
                sb.appendLine("| `${f["id"]}` | `${f["cat"]}` | `${f["input"]}` | `${f["expected"]}` | `${f["got"]}` | `${f["cause"]}` | `${f["hyps"]}` |")
            }
            sb.appendLine()
        }

        if (m3T2Hijacks.isNotEmpty()) {
            sb.appendLine("## 6. `M3_v4_2` Tier 2 Clean 誤爆一覧（全 ${m3T2Hijacks.size} 件）")
            sb.appendLine()
            for (h in m3T2Hijacks) {
                sb.appendLine("- `${h["id"]}` [`${h["cat"]}`] `${h["input"]}` → `${h["got"]}` (`${h["cause"]}` / hyps=`${h["hyps"]}`)")
            }
            sb.appendLine()
        }

        val regs = t1Deltas["M1_to_M3"]?.regressionSamples ?: emptyList()
        if (regs.isNotEmpty()) {
            sb.appendLine("## 7. Tier 1 劣化ケース（`M1_layer2` 成功 → `M3_v4_2` 失敗）")
            sb.appendLine()
            for (r in regs) {
                sb.appendLine("- `${r["id"]}` [`${r["cat"]}`] `${r["input"]}` | 正解=`${r["expected"]}` | M1=`${r["base_got"]}` → M3=`${r["target_got"]}` (`${r["cause"]}`)")
            }
            sb.appendLine()
        }

        return sb.toString()
    }
}

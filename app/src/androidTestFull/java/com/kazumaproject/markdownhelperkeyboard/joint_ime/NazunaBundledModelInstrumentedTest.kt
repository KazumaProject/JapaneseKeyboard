package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.ai.ImeRerankerEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest
import java.util.Locale

/**
 * Deterministic end-to-end Android instrumentation test for bundled **Nazuna** (`nazuna-xsmall-q4_k_m.gguf`)
 * + real native `libkeyboard_ai.so` (`ime::FimReranker` / `RerankMode::PROSE`).
 *
 * Intentionally runs pure Kotlin + JNI without IME UI/animation dependencies so CI verification
 * on Android emulators is fast (< 10s test execution) and 100% flake-free.
 */
@RunWith(AndroidJUnit4::class)
class NazunaBundledModelInstrumentedTest {

    @Test
    fun bundledModelMatchesItsModelCard() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val expected = assets.open("software-licenses/nazuna-model-card.txt").bufferedReader().useLines { lines ->
            lines.single { it.startsWith("SHA-256: ") }.removePrefix("SHA-256: ")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        assets.open(CandidateRerankerProvider.BUNDLED_ASSET_PATH).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        assertEquals(expected, digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) })
    }

    @Test
    fun bundledNazunaExtractsLoadsAndScoresContextAndHomophones() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        assertTrue(
            "Bundled Nazuna asset ${CandidateRerankerProvider.BUNDLED_ASSET_PATH} must exist in Full APK",
            CandidateRerankerProvider.hasBundledModelAsset(context),
        )
        val modelFile = CandidateRerankerProvider.ensureModelReady(context)
        assertNotNull("Failed to extract bundled Nazuna GGUF", modelFile)
        assertTrue(
            "Extracted Nazuna GGUF is missing or too small: ${modelFile?.absolutePath} (${modelFile?.length()})",
            modelFile!!.isFile && modelFile.length() > 10_000_000L,
        )

        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = threads,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = "standard",
        )
        try {
            val tLoad0 = System.nanoTime()
            val loaded = scorer.load(modelFile.absolutePath, threads = threads)
            val loadMs = (System.nanoTime() - tLoad0) / 1e6
            assertTrue("Failed to load ${modelFile.absolutePath}", loaded)
            assertEquals(
                "Bundled Nazuna must initialize in PROSE mode",
                ImeRerankerEngine.MODE_PROSE,
                scorer.effectiveMode(),
            )
            Log.i(
                "NAZUNA_CI",
                String.format(
                    Locale.US,
                    "loaded=%s size=%.1fMiB threads=%d loadMs=%.1f mode=%d",
                    modelFile.name,
                    modelFile.length() / (1024.0 * 1024.0),
                    threads,
                    loadMs,
                    scorer.effectiveMode(),
                ),
            )

            // Verify real-GGUF end-to-end fusion protects clean phrases (`じをかく`, `へいべい`, `ぬので`)
            // while rescuing verified Layer B omissions (`こんちは` -> `[校正] こんにちは`) with reversibility.
            run {
                val konchihaPool = listOf(
                    RerankCandidateInput(
                        candidate = com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
                            "根治は",
                            com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION,
                            4u,
                            9204,
                            yomi = "こんちは",
                        ),
                        surface = "根治は",
                        reading = "こんちは",
                        viterbiCost = 9204,
                        typoChannelCost = 0f,
                        predictedExtraChars = 0,
                        isUserOrLearnedExact = false,
                        isStandaloneUnigram = false,
                    ),
                    RerankCandidateInput(
                        candidate = com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
                            "こんちは",
                            com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION,
                            4u,
                            9214,
                            yomi = "こんちは",
                        ),
                        surface = "こんちは",
                        reading = "こんちは",
                        viterbiCost = 9214,
                        typoChannelCost = 0f,
                        predictedExtraChars = 0,
                        isUserOrLearnedExact = false,
                        isStandaloneUnigram = false,
                    ),
                    RerankCandidateInput(
                        candidate = com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
                            "コンチは",
                            com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION,
                            4u,
                            10133,
                            yomi = "こんちは",
                        ),
                        surface = "コンチは",
                        reading = "こんちは",
                        viterbiCost = 10133,
                        typoChannelCost = 0f,
                        predictedExtraChars = 0,
                        isUserOrLearnedExact = false,
                        isStandaloneUnigram = false,
                    ),
                    RerankCandidateInput(
                        candidate = com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
                            "コーチは",
                            com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION,
                            4u,
                            11279,
                            yomi = "こーちは",
                            correctionMask = com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection.JAPANESE_FLICK,
                        ),
                        surface = "コーチは",
                        reading = "こーちは",
                        viterbiCost = 11279,
                        typoChannelCost = 0.75f,
                        predictedExtraChars = 0,
                        isUserOrLearnedExact = false,
                        isStandaloneUnigram = false,
                    ),
                    RerankCandidateInput(
                        candidate = com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
                            "こんにちは",
                            com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION,
                            4u,
                            Int.MIN_VALUE,
                            yomi = "こんにちは",
                        ),
                        surface = "こんにちは",
                        reading = "こんにちは",
                        viterbiCost = 6413,
                        typoChannelCost = 0.742f,
                        predictedExtraChars = 0,
                        isUserOrLearnedExact = false,
                        isStandaloneUnigram = false,
                        sourceBucket = CandidatePoolBucket.LAYER_B_NEURAL,
                    ),
                )
                val konchihaLm = scorer.scoreCandidates(
                    leftContext = "",
                    rightContext = "",
                    rawInput = "こんちは",
                    candidates = konchihaPool.map { it.surface },
                    style = "standard",
                    timeoutMs = 5_000L,
                )
                assertNotNull("Null LM scores for こんちは", konchihaLm)
                val konchihaFused = JointCandidateFusion.fuseAndRank(
                    candidates = konchihaPool,
                    lmScores = konchihaLm!!.scores,
                    hasExternalContext = false,
                    rawInputLength = 4,
                )
                assertNotNull(konchihaFused)
                Log.i(
                    "NAZUNA_CI",
                    "fusion=konchiha order=${konchihaFused!!.map { "${it.input.surface}(lm=${"%.2f".format(Locale.US, it.lmScore)},fin=${"%.2f".format(Locale.US, it.finalScore)})" }}",
                )
                assertEquals("Expected こんにちは at Rank #1 for こんちは", "こんにちは", konchihaFused[0].input.surface)
                assertTrue(
                    "Expected こんちは to remain in Top-3 for reversibility: ${konchihaFused.map { it.input.surface }}",
                    konchihaFused.take(3).any { it.input.surface == "こんちは" },
                )

                val jiWoKakuPool = listOf(
                    RerankCandidateInput(
                        candidate = com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
                            "時を書く",
                            com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION,
                            4u,
                            11000,
                            yomi = "じをかく",
                        ),
                        surface = "時を書く",
                        reading = "じをかく",
                        viterbiCost = 11000,
                        typoChannelCost = 0f,
                        predictedExtraChars = 0,
                        isUserOrLearnedExact = false,
                        isStandaloneUnigram = false,
                    ),
                    RerankCandidateInput(
                        candidate = com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
                            "字を書く",
                            com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION,
                            4u,
                            11200,
                            yomi = "じをかく",
                        ),
                        surface = "字を書く",
                        reading = "じをかく",
                        viterbiCost = 11200,
                        typoChannelCost = 0f,
                        predictedExtraChars = 0,
                        isUserOrLearnedExact = false,
                        isStandaloneUnigram = false,
                    ),
                    RerankCandidateInput(
                        candidate = com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
                            "人格",
                            com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION,
                            4u,
                            11408,
                            yomi = "じんかく",
                            correctionMask = com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection.JAPANESE_FLICK,
                        ),
                        surface = "人格",
                        reading = "じんかく",
                        viterbiCost = 11408,
                        typoChannelCost = 1.4f,
                        predictedExtraChars = 0,
                        isUserOrLearnedExact = false,
                        isStandaloneUnigram = false,
                    ),
                )
                val jiWoKakuLm = scorer.scoreCandidates("", "", "じをかく", jiWoKakuPool.map { it.surface }, "standard", 5_000L)
                assertNotNull(jiWoKakuLm)
                val jiWoKakuFused = JointCandidateFusion.fuseAndRank(jiWoKakuPool, jiWoKakuLm!!.scores, hasExternalContext = false, rawInputLength = 4)
                assertNotNull(jiWoKakuFused)
                Log.i(
                    "NAZUNA_CI",
                    "fusion=ji_wo_kaku order=${jiWoKakuFused!!.map { "${it.input.surface}(lm=${"%.2f".format(Locale.US, it.lmScore)},fin=${"%.2f".format(Locale.US, it.finalScore)})" }}",
                )
                assertEquals("Expected 字を書く at Rank #1 for じをかく", "字を書く", jiWoKakuFused[0].input.surface)

                val cleanTypoGuardPairs = listOf(
                    Triple("へいべい", "平米" to 6200, Triple("平成", "へいせい", 8200)),
                    Triple("ぬので", "布で" to 7222, Triple("なので", "なので", 8554)),
                )
                for ((reading, cleanSpec, typoSpec) in cleanTypoGuardPairs) {
                    val guardPool = listOf(
                        RerankCandidateInput(
                            candidate = com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
                                cleanSpec.first,
                                com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION,
                                reading.length.toUByte(),
                                cleanSpec.second,
                                yomi = reading,
                            ),
                            surface = cleanSpec.first,
                            reading = reading,
                            viterbiCost = cleanSpec.second,
                            typoChannelCost = 0f,
                            predictedExtraChars = 0,
                            isUserOrLearnedExact = false,
                            isStandaloneUnigram = false,
                        ),
                        RerankCandidateInput(
                            candidate = com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
                                typoSpec.first,
                                com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION,
                                reading.length.toUByte(),
                                typoSpec.third,
                                yomi = typoSpec.second,
                                correctionMask = com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection.JAPANESE_FLICK,
                            ),
                            surface = typoSpec.first,
                            reading = typoSpec.second,
                            viterbiCost = typoSpec.third,
                            typoChannelCost = 0.75f,
                            predictedExtraChars = 0,
                            isUserOrLearnedExact = false,
                            isStandaloneUnigram = false,
                        ),
                    )
                    val guardLm = scorer.scoreCandidates("", "", reading, guardPool.map { it.surface }, "standard", 5_000L)
                    assertNotNull(guardLm)
                    val guardFused = JointCandidateFusion.fuseAndRank(guardPool, guardLm!!.scores, hasExternalContext = false, rawInputLength = reading.length)
                    assertNotNull(guardFused)
                    assertEquals("Clean guard failed for $reading", cleanSpec.first, guardFused!!.first().input.surface)
                }
            }

            data class ScorePair(
                val label: String,
                val left: String,
                val right: String,
                val reading: String,
                val expectedWinner: String,
                val trap: String,
            )

            val cases = listOf(
                ScorePair("left_wear", "服を", "", "きる", "着る", "切る"),
                ScorePair("left_cut", "紙を", "", "きる", "切る", "着る"),
                ScorePair("left_photo", "写真を", "", "とる", "撮る", "取る"),
                ScorePair("left_seat", "席を", "", "とる", "取る", "撮る"),
                ScorePair("left_guitar", "ギターを", "", "ひく", "弾く", "引く"),
                ScorePair("left_cold", "風邪を", "", "ひく", "引く", "弾く"),
                ScorePair("right_total", "", "金額", "こうけい", "合計", "光景"),
                ScorePair("right_bridge", "", "を渡る", "はし", "橋", "箸"),
                ScorePair("right_chopsticks", "", "で食べる", "はし", "箸", "橋"),
                ScorePair("homophone_medicine", "", "", "かぜぐすりがよくききます", "風邪薬がよく効きます", "風邪薬がよく聞きます"),
                ScorePair("homophone_quake", "", "", "だいきぼなじしんがおきた", "大規模な地震が起きた", "大規模な自信が起きた"),
                ScorePair("homophone_photo", "", "", "かめらでしゃしんをとります", "カメラで写真を撮ります", "カメラで写真を取ります"),
            )

            for (c in cases) {
                val res = scorer.scoreCandidates(
                    leftContext = c.left,
                    rightContext = c.right,
                    rawInput = c.reading,
                    candidates = listOf(c.expectedWinner, c.trap),
                    style = "standard",
                    timeoutMs = 5_000L,
                )
                assertNotNull("Null score result for ${c.label}", res)
                assertTrue("Timed out scoring ${c.label}", !res!!.timedOut)
                assertEquals(2, res.scores.size)
                Log.i(
                    "NAZUNA_CI",
                    String.format(
                        Locale.US,
                        "case=%s %.1fms winner=%s(%.2f) trap=%s(%.2f) margin=%+.2f",
                        c.label,
                        res.elapsedMs,
                        c.expectedWinner,
                        res.scores[0],
                        c.trap,
                        res.scores[1],
                        res.scores[0] - res.scores[1],
                    ),
                )
                assertTrue(
                    "Nazuna failed ${c.label}: expected '${c.expectedWinner}' (${res.scores[0]}) > '${c.trap}' (${res.scores[1]})",
                    res.scores[0] > res.scores[1],
                )
            }
        } finally {
            scorer.close()
        }
    }

    @Test
    fun prefixKvCacheAndDynamicThreadsStayAccurateAndFast() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val modelFile = CandidateRerankerProvider.ensureModelReady(context)
        assertNotNull("Failed to extract bundled Nazuna GGUF", modelFile)

        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 2,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = "standard",
        )
        try {
            assertTrue(scorer.load(modelFile!!.absolutePath, threads = 2))

            // 1. Verify persistent prefix KV-cache matches cold scoring within < 0.02 nat.
            val left = "カメラで"
            val cands = listOf("写真を撮ります", "写真を取ります", "写真を採ります", "写真を捕ります", "写真を摂ります")
            // Cold prefix evaluation
            val cold = scorer.scoreCandidates(left, "", "しゃしんをとります", cands, "standard", 5_000L)
            assertNotNull(cold)
            // Warm exact-prefix hit (same left context)
            val warm = scorer.scoreCandidates(left, "", "しゃしんをとります", cands, "standard", 5_000L)
            assertNotNull(warm)
            for (i in cands.indices) {
                val diff = kotlin.math.abs(cold!!.scores[i] - warm!!.scores[i])
                assertTrue(
                    "KV-cache mismatch at idx=$i: cold=${cold.scores[i]} warm=${warm.scores[i]} diff=$diff",
                    diff < 0.02f,
                )
            }
            assertTrue("Expected 写真を撮ります to beat 写真を取ります", warm!!.scores[0] > warm.scores[1])

            // 2. Verify prefix shrink & growth after warm hit stays accurate.
            val grown = scorer.scoreCandidates("カメラで綺麗な", "", "とる", listOf("撮る", "取る"), "standard", 5_000L)
            assertNotNull(grown)
            assertTrue("Expected 撮る > 取る after prefix growth", grown!!.scores[0] > grown.scores[1])
            val shrunk = scorer.scoreCandidates("カメラで", "", "とる", listOf("撮る", "取る"), "standard", 5_000L)
            assertNotNull(shrunk)
            assertTrue("Expected 撮る > 取る after prefix shrink", shrunk!!.scores[0] > shrunk.scores[1])

            // 2b. Verify partial-branch KV-cache equivalence when outlier candidates break common_c=0
            // (e.g. `雨が降ってきまし` -> `雨が降ってきました` + outlier `天が降ってきました`, `アメが降ってきました`).
            scorer.setThreads(2)
            scorer.scoreCandidates("", "", "あめがふってきまし", listOf("雨が降ってきまし", "雨が降って来まし", "天が降ってきまし"), "standard", 5_000L)
            val rainCands = listOf("雨が降ってきました", "雨が降って来ました", "雨が振ってきました", "天が降ってきました", "アメが降ってきました")
            val rainWarm = scorer.scoreCandidates("", "", "あめがふってきました", rainCands, "standard", 5_000L)
            assertNotNull(rainWarm)
            // Force cold comparison via different left context then back
            scorer.scoreCandidates("別の文脈", "", "きる", listOf("着る", "切る"), "standard", 5_000L)
            val rainCold = scorer.scoreCandidates("", "", "あめがふってきました", rainCands, "standard", 5_000L)
            assertNotNull(rainCold)
            for (i in rainCands.indices) {
                val diff = kotlin.math.abs(rainWarm!!.scores[i] - rainCold!!.scores[i])
                assertTrue(
                    "Partial-branch KV mismatch at idx=$i: warm=${rainWarm.scores[i]} cold=${rainCold.scores[i]} diff=$diff",
                    diff < 0.02f,
                )
            }
            Log.i(
                "NAZUNA_BENCH",
                String.format(
                    Locale.US,
                    "rain10 outlier(common_c=0) threads=2 K=5 warm=%.1fms cold=%.1fms",
                    rainWarm!!.elapsedMs,
                    rainCold!!.elapsedMs,
                ),
            )

            // 3. Verify dynamic setThreads(1..4) and benchmark real-device latency grid.
            val sentenceCands8 = listOf(
                "私の名前は中野です",
                "私の名前は仲のです",
                "私の名前は中のデス",
                "私の名前は中のです",
                "私の名前は長野です",
                "わたしの名前は中野です",
                "私のなまえは中野です",
                "私の名前はなかの です",
            )
            val shortCands5 = listOf("着る", "切る", "斬る", "キル", "きる")
            for (t in intArrayOf(1, 2, 3, 4)) {
                scorer.setThreads(t)
                // Warm up cache for empty-left and "服を"-left
                scorer.scoreCandidates("", "", "わたしのなまえはなかのです", sentenceCands8.take(5), "standard", 5_000L)
                for (k in intArrayOf(3, 5, 8)) {
                    val samples = DoubleArray(5)
                    for (r in 0 until 5) {
                        val res = scorer.scoreCandidates("", "", "わたしのなまえはなかのです", sentenceCands8.take(k), "standard", 5_000L)
                        assertNotNull(res)
                        assertTrue(!res!!.timedOut)
                        samples[r] = res.elapsedMs
                    }
                    samples.sort()
                    Log.i(
                        "NAZUNA_BENCH",
                        String.format(
                            Locale.US,
                            "sentence12 warm threads=%d K=%d min=%.1fms p50=%.1fms max=%.1fms",
                            t,
                            k,
                            samples.first(),
                            samples[samples.size / 2],
                            samples.last(),
                        ),
                    )
                }
                // Short contextual word (cached prefix hit!)
                scorer.scoreCandidates("服を", "", "きる", shortCands5, "standard", 5_000L)
                val shortSamples = DoubleArray(5)
                for (r in 0 until 5) {
                    val res = scorer.scoreCandidates("服を", "", "きる", shortCands5, "standard", 5_000L)
                    assertNotNull(res)
                    shortSamples[r] = res!!.elapsedMs
                }
                shortSamples.sort()
                Log.i(
                    "NAZUNA_BENCH",
                    String.format(
                        Locale.US,
                        "shortWord2 warm threads=%d K=5 min=%.1fms p50=%.1fms max=%.1fms",
                        t,
                        shortSamples.first(),
                        shortSamples[shortSamples.size / 2],
                        shortSamples.last(),
                    ),
                )
            }
        } finally {
            scorer.close()
        }
    }
}

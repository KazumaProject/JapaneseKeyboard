package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_HALF_WIDTH_KATAKANA
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_LITERAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KATAKANA
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PARTIAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PREDICTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.Other.BOS
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LexicalEdgeScorer
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoCandidateMerger
import com.kazumaproject.markdownhelperkeyboard.kana_typo.ReadingCandidate
import com.kazumaproject.markdownhelperkeyboard.kana_typo.ViterbiCorrectionVerifier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JointCandidateRerankerTest {

    private fun cand(
        surface: String,
        score: Int,
        yomi: String? = null,
        length: Int = 4,
        type: Byte = CANDIDATE_TYPE_CONVERSION,
        mask: Int = 0,
        standalone: Boolean = false,
    ) = Candidate(
        string = surface,
        type = type,
        length = length.toUByte(),
        score = score,
        yomi = yomi,
        correctionMask = mask,
        standaloneUnigramMatched = standalone,
    )

    @Test
    fun noOpRerankerReturnsNullAndIsNotReady() = runBlocking {
        assertFalse(CandidateReranker.NO_OP.isReady)
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = "かつこえにいつてきめ",
            layerACandidates = listOf(cand("学校に行ってきました", 20000, yomi = "がっこうにいってきました", length = 10, mask = ConversionCorrection.TAIL_PREDICTION)),
        )
        assertNull(
            CandidateReranker.NO_OP.rerank(
                leftContext = "",
                rightContext = "",
                rawInput = "かつこえにいつてきめ",
                candidates = pool,
            )
        )
    }

    @Test
    fun poolBuilderCapsAt12DeduplicatesAndTracksFeatures() {
        val rawInput = "かつこえにいつてきめ"
        val layerA = listOf(
            cand("学校に言って決め", 21277, yomi = "がっこうにいってきめ", length = 10, mask = ConversionCorrection.OMISSION or ConversionCorrection.JAPANESE_FLICK),
            cand("かつ声に言って決め", 21890, yomi = "かつこえにいってきめ", length = 10, mask = ConversionCorrection.OMISSION),
            cand("かつこえにいつてきめ", 6000, yomi = "かつこえにいつてきめ", length = 10, type = CANDIDATE_TYPE_KANA_LITERAL),
            cand("カツコエニイツテキメ", 6000, yomi = "かつこえにいつてきめ", length = 10, type = CANDIDATE_TYPE_KATAKANA),
            cand("ｶﾂｺｴﾆｲﾂﾃｷﾒ", 6000, yomi = "かつこえにいつてきめ", length = 10, type = CANDIDATE_TYPE_HALF_WIDTH_KATAKANA),
            cand("部分候補", 500, yomi = "かつこえ", length = 4, type = CANDIDATE_TYPE_PARTIAL),
            cand("ログイン後", 4500, yomi = "ろぐいんご", length = 5, type = CANDIDATE_TYPE_PREDICTION),
            cand("汚染候補", Int.MIN_VALUE, yomi = "かつこえにいつてきめ", length = 10, type = CANDIDATE_TYPE_KANA_TYPO_CORRECTION),
            cand("学校に言ってきました", 21100, yomi = "がっこうにいってきました", length = 10, mask = ConversionCorrection.TAIL_PREDICTION or ConversionCorrection.JAPANESE_FLICK),
            cand("学校に行ってきました", 21300, yomi = "がっこうにいってきました", length = 10, mask = ConversionCorrection.TAIL_PREDICTION or ConversionCorrection.JAPANESE_FLICK),
            cand("学校に行ってきます", 21350, yomi = "がっこうにいってきます", length = 10, mask = ConversionCorrection.TAIL_PREDICTION or ConversionCorrection.JAPANESE_FLICK),
        )
        val layerB = listOf(
            ViterbiCorrectionVerifier.VerifiedCandidate(
                candidate = cand("学校に行ってきました", Int.MIN_VALUE, yomi = "がっこうにいってきました", length = 10, type = CANDIDATE_TYPE_KANA_TYPO_CORRECTION),
                readingCandidate = ReadingCandidate(
                    reading = "がっこうにいってきました",
                    confidence = 0.92f,
                    maxKeepProbAtEdits = 0.05f,
                    editCount = 5,
                    isPrimary = true,
                    viaTwoAxis = false,
                    viaBranch = false,
                ),
                viterbiScore = 18500,
                costImprovement = 2777,
                combinedRankScore = 17120,
            ),
            ViterbiCorrectionVerifier.VerifiedCandidate(
                candidate = cand("学校に行って決めた", Int.MIN_VALUE + 1, yomi = "がっこうにいってきめた", length = 10, type = CANDIDATE_TYPE_KANA_TYPO_CORRECTION),
                readingCandidate = ReadingCandidate(
                    reading = "がっこうにいってきめた",
                    confidence = 0.70f,
                    maxKeepProbAtEdits = 0.15f,
                    editCount = 5,
                    isPrimary = false,
                    viaTwoAxis = false,
                    viaBranch = true,
                ),
                viterbiScore = 19900,
                costImprovement = 1377,
                combinedRankScore = 18850,
            ),
        )

        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = rawInput,
            layerACandidates = layerA,
            layerBVerified = layerB,
        )

        assertTrue("Pool size must be <= 12, got ${pool.size}", pool.size <= JointCandidatePoolBuilder.MAX_POOL_SIZE)
        assertTrue("Partial candidate must be excluded", pool.none { it.surface == "部分候補" })
        assertTrue("Prefix prediction must not hijack exact conversions in pool", pool.none { it.surface == "ログイン後" })
        assertTrue("Synthetic Int.MIN_VALUE Layer B candidate in layerACandidates must be excluded", pool.none { it.surface == "汚染候補" })
        assertTrue("Literal kana echo (score=6000) must be excluded from pool", pool.none { it.surface == "かつこえにいつてきめ" })
        assertTrue("Katakana echo (score=6000) must be excluded from pool", pool.none { it.surface == "カツコエニイツテキメ" })
        assertTrue("Half-width katakana echo must be excluded from pool", pool.none { it.surface == "ｶﾂｺｴﾆｲﾂﾃｷﾒ" })
        assertEquals("Duplicate surface must be merged", 1, pool.count { it.surface == "学校に行ってきました" })

        val merged = JointCandidatePoolBuilder.mergeRerankedWithRemainder(pool.map { it.candidate }, layerA)
        assertTrue("Excluded display echoes must still be preserved after merge", merged.any { it.string == "カツコエニイツテキメ" })

        val went = pool.first { it.surface == "学校に行ってきました" }
        assertEquals("Layer A calibrated score (21300) should beat Layer B edit-penalized score (18500+9000)", 21300, went.viterbiCost)

        val said = pool.first { it.surface == "学校に言ってきました" }
        assertEquals(2, said.predictedExtraChars)
        assertTrue("Typo channel cost should be > 0 for corrected tail candidate", said.typoChannelCost > 0f)
    }

    @Test
    fun bayesianFusionResolvesHomophonesAndProtectsUserDictAndStandalone() = runBlocking {
        // 1. Homophone resolution: PROSE LM prefers `学校に行ってきました` over `学校に言ってきました`
        val went = RerankCandidateInput(
            candidate = cand("学校に行ってきました", 21300, yomi = "がっこうにいってきました", length = 10, mask = ConversionCorrection.TAIL_PREDICTION or ConversionCorrection.JAPANESE_FLICK),
            surface = "学校に行ってきました",
            reading = "がっこうにいってきました",
            viterbiCost = 21300,
            typoChannelCost = 1.5f,
            predictedExtraChars = 2,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
            sourceBucket = CandidatePoolBucket.LAYER_A_TAIL_PREDICTION,
        )
        val said = RerankCandidateInput(
            candidate = cand("学校に言ってきました", 21100, yomi = "がっこうにいってきました", length = 10, mask = ConversionCorrection.TAIL_PREDICTION or ConversionCorrection.JAPANESE_FLICK),
            surface = "学校に言ってきました",
            reading = "がっこうにいってきました",
            viterbiCost = 21100,
            typoChannelCost = 1.5f,
            predictedExtraChars = 2,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
            sourceBucket = CandidatePoolBucket.LAYER_A_TAIL_PREDICTION,
        )
        val broken = RerankCandidateInput(
            candidate = cand("学校に言って決め", 21277, yomi = "がっこうにいってきめ", length = 10, mask = ConversionCorrection.JAPANESE_FLICK),
            surface = "学校に言って決め",
            reading = "がっこうにいってきめ",
            viterbiCost = 21277,
            typoChannelCost = 1.5f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
            sourceBucket = CandidatePoolBucket.LAYER_A_BASE,
        )

        val fakeScorer = object : ProseLmScorer {
            override val isLoaded: Boolean = true
            override suspend fun scoreCandidates(
                leftContext: String,
                rightContext: String,
                rawInput: String,
                candidates: List<String>,
                style: String,
                timeoutMs: Long,
            ): ProseScoreResult {
                assertTrue(leftContext.length <= CandidateReranker.MAX_LEFT_CONTEXT_CHARS)
                assertTrue(rightContext.length <= CandidateReranker.MAX_RIGHT_CONTEXT_CHARS)
                // Higher log-likelihood = better
                val scores = FloatArray(candidates.size) { idx ->
                    when (candidates[idx]) {
                        "学校に行ってきました" -> -1.2f
                        "学校に言ってきました" -> -3.8f
                        else -> -5.5f
                    }
                }
                return ProseScoreResult(scores, elapsedMs = 8.4, timedOut = false)
            }
        }
        val reranker = ProseBayesianCandidateReranker(fakeScorer)
        val reranked = reranker.rerank(
            leftContext = "あ".repeat(120),
            rightContext = "い".repeat(50),
            rawInput = "かつこえにいつてきめ",
            candidates = listOf(said, broken, went),
        )
        assertEquals("学校に行ってきました", reranked?.first()?.string)

        // 2. Timeout falls back cleanly to null (Phase 1 order)
        val timedOutScorer = object : ProseLmScorer {
            override val isLoaded: Boolean = true
            override suspend fun scoreCandidates(
                leftContext: String,
                rightContext: String,
                rawInput: String,
                candidates: List<String>,
                style: String,
                timeoutMs: Long,
            ) = ProseScoreResult(floatArrayOf(0f, 0f), elapsedMs = 36.0, timedOut = true)
        }
        assertNull(
            ProseBayesianCandidateReranker(timedOutScorer).rerank(
                leftContext = "",
                rightContext = "",
                rawInput = "かつこえにいつてきめ",
                candidates = listOf(said, went),
            )
        )

        // 3. UserDict exact match is ALWAYS pinned at Rank #1 even if LM prefers another candidate
        val userWord = RerankCandidateInput(
            candidate = cand("推しキャラ", 9000, yomi = "おしきゃら", length = 5, type = CANDIDATE_TYPE_USER_DICTIONARY),
            surface = "推しキャラ",
            reading = "おしきゃら",
            viterbiCost = 9000,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = true,
            isStandaloneUnigram = false,
        )
        val normalWord = RerankCandidateInput(
            candidate = cand("押しキャラ", 4000, yomi = "おしきゃら", length = 5),
            surface = "押しキャラ",
            reading = "おしきゃら",
            viterbiCost = 4000,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val fusedUser = JointCandidateFusion.fuseAndRank(
            candidates = listOf(normalWord, userWord),
            lmScores = floatArrayOf(-1.0f, -6.0f),
        )
        assertEquals("推しキャラ", fusedUser?.first()?.input?.surface)

        // 4. Standalone unigram match cannot be displaced by a tail prediction
        val standalone = RerankCandidateInput(
            candidate = cand("学校", 5000, yomi = "がっこう", length = 4, standalone = true),
            surface = "学校",
            reading = "がっこう",
            viterbiCost = 5000,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = true,
        )
        val tailPred = RerankCandidateInput(
            candidate = cand("学校教育", 4000, yomi = "がっこうきょういく", length = 4, mask = ConversionCorrection.TAIL_PREDICTION),
            surface = "学校教育",
            reading = "がっこうきょういく",
            viterbiCost = 4000,
            typoChannelCost = 0f,
            predictedExtraChars = 4,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val fusedStandalone = JointCandidateFusion.fuseAndRank(
            candidates = listOf(standalone, tailPred),
            lmScores = floatArrayOf(-3.0f, -1.0f),
        )
        assertEquals("学校", fusedStandalone?.first()?.input?.surface)

        // 5. Rank #1 stability hysteresis prevents borderline jitter from displacing incumbent Rank #1
        val incA = RerankCandidateInput(
            candidate = cand("中野", 8000, yomi = "なかの", length = 3),
            surface = "中野",
            reading = "なかの",
            viterbiCost = 8000,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val borderlineB = RerankCandidateInput(
            candidate = cand("中の", 8050, yomi = "なかの", length = 3),
            surface = "中の",
            reading = "なかの",
            viterbiCost = 8050,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val fusedHysteresis = JointCandidateFusion.fuseAndRank(
            candidates = listOf(incA, borderlineB),
            lmScores = floatArrayOf(-10.05f, -10.00f),
        )
        assertEquals("Borderline LM margin must keep incumbent Rank #1", "中野", fusedHysteresis?.first()?.input?.surface)

        // 6. Clean-input typo guard blocks high-frequency flick-typo hijack (`ぬので -> なので`)
        //    while still rescuing genuinely broken clean segmentations (+18 nats).
        val cleanNuno = RerankCandidateInput(
            candidate = cand("布で", 7222, yomi = "ぬので", length = 3),
            surface = "布で",
            reading = "ぬので",
            viterbiCost = 7222,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val typoNanode = RerankCandidateInput(
            candidate = cand("なので", 8554, yomi = "なので", length = 3, mask = ConversionCorrection.JAPANESE_FLICK),
            surface = "なので",
            reading = "なので",
            viterbiCost = 8554,
            typoChannelCost = 0.75f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val fusedCleanGuard = JointCandidateFusion.fuseAndRank(
            candidates = listOf(cleanNuno, typoNanode),
            lmScores = floatArrayOf(-14.35f, -9.29f),
        )
        assertEquals("Clean exact reading must not be hijacked by flick-typo challenger", "布で", fusedCleanGuard?.first()?.input?.surface)

        // High-LM flick-typo (`平成` +10 nats) must STILL NOT hijack a clean low-cost word (`平米`)
        val cleanHeibei = RerankCandidateInput(
            candidate = cand("平米", 6200, yomi = "へいべい", length = 4),
            surface = "平米",
            reading = "へいべい",
            viterbiCost = 6200,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val typoHeisei = RerankCandidateInput(
            candidate = cand("平成", 8200, yomi = "へいせい", length = 4, mask = ConversionCorrection.JAPANESE_FLICK),
            surface = "平成",
            reading = "へいせい",
            viterbiCost = 8200,
            typoChannelCost = 0.75f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val fusedHeibeiGuard = JointCandidateFusion.fuseAndRank(
            candidates = listOf(cleanHeibei, typoHeisei),
            lmScores = floatArrayOf(-15.0f, -5.0f),
        )
        assertEquals("Clean word 平米 must NEVER be hijacked by flick-typo 平成", "平米", fusedHeibeiGuard?.first()?.input?.surface)

        val brokenClean = RerankCandidateInput(
            candidate = cand("て神を丁寧に書き目", 22045, yomi = "てかみをていねいにかきめ", length = 12),
            surface = "て神を丁寧に書き目",
            reading = "てかみをていねいにかきめ",
            viterbiCost = 22045,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val rescuedTypo = RerankCandidateInput(
            candidate = cand("手紙を丁寧に書きます", 21436, yomi = "てがみをていねいにかきます", length = 13, mask = ConversionCorrection.OMISSION or ConversionCorrection.TAIL_PREDICTION),
            surface = "手紙を丁寧に書きます",
            reading = "てがみをていねいにかきます",
            viterbiCost = 21436,
            typoChannelCost = 1.20f,
            predictedExtraChars = 1,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val fusedBrokenRescue = JointCandidateFusion.fuseAndRank(
            candidates = listOf(brokenClean, rescuedTypo),
            lmScores = floatArrayOf(-47.42f, -29.12f),
        )
        assertEquals("Broken clean segmentation (+18.3 nats gap & lower Viterbi) must still be rescued", "手紙を丁寧に書きます", fusedBrokenRescue?.first()?.input?.surface)

        // 7. Real CandidateDisplayMerger katakana conversion (leftId != null, score != 6000) stays in pool
        val realKatakana = Candidate(
            string = "ログイン",
            type = CANDIDATE_TYPE_KATAKANA,
            length = 4.toUByte(),
            score = 5010,
            leftId = 1841,
            rightId = 1841,
        )
        val syntheticEcho = Candidate(
            string = "ダミー",
            type = CANDIDATE_TYPE_KATAKANA,
            length = 3.toUByte(),
            score = 6000,
        )
        val kataPool = JointCandidatePoolBuilder.buildPool("ろぐいん", listOf(realKatakana, syntheticEcho))
        assertTrue("Real katakana conversion must enter pool", kataPool.any { it.surface == "ログイン" })
        assertTrue("Synthetic score=6000 echo must be excluded", kataPool.none { it.surface == "ダミー" })

        // 8. Raw-nat log-linear fusion is outlier-invariant (a -90 nat outlier never compresses clean margin)
        val candWear = RerankCandidateInput(cand("着る", 6200, "きる", 2), "着る", "きる", 6200, 0f, 0, false, false)
        val candCut = RerankCandidateInput(cand("切る", 5200, "きる", 2), "切る", "きる", 5200, 0f, 0, false, false)
        val candOutlier = RerankCandidateInput(cand("ギル", 9000, "ぎる", 2), "ギル", "ぎる", 9000, 0f, 0, false, false)
        val withoutOutlier = JointCandidateFusion.fuseAndRank(listOf(candCut, candWear), floatArrayOf(-8.3f, -5.6f), hasExternalContext = true)!!
        val withOutlier = JointCandidateFusion.fuseAndRank(listOf(candCut, candWear, candOutlier), floatArrayOf(-8.3f, -5.6f, -95.0f), hasExternalContext = true)!!
        assertEquals("着る", withoutOutlier.first().input.surface)
        assertEquals("着る", withOutlier.first().input.surface)
        assertEquals(
            "Score margin between 着る and 切る must be invariant to extreme outliers",
            withoutOutlier[0].finalScore - withoutOutlier[1].finalScore,
            withOutlier[0].finalScore - withOutlier[1].finalScore,
            1e-4f,
        )
    }

    @Test
    fun mergerProtectsPromotedLayerATailPredictionAtRank1() {
        val tailPred = cand(
            surface = "資料を確認してください",
            score = 19000,
            yomi = "しりょうをかくにんしてください",
            length = 13,
            mask = ConversionCorrection.TAIL_PREDICTION or ConversionCorrection.OMISSION,
        )
        val neuralLegacy = cand(
            surface = "思慮絵を確認してくれた",
            score = KanaTypoCandidateMerger.SCORE_PRIMARY_CORRECTION_BASE,
            yomi = "しりょえをかくにんしてくれた",
            length = 13,
            type = CANDIDATE_TYPE_KANA_TYPO_CORRECTION,
        )
        val merged = KanaTypoCandidateMerger.mergeWithOriginal(
            originalCandidates = listOf(tailPred),
            correctionCandidates = listOf(neuralLegacy),
        )
        assertEquals("資料を確認してください", merged.first().string)
        assertEquals("思慮絵を確認してくれた", merged[1].string)
    }

    @Test
    fun poolBuilderOrthographySkeletonPreventsHomogeneousSaturation() {
        val rawInput = "かぜをはやくなおしめ"
        val mask = ConversionCorrection.TAIL_PREDICTION or ConversionCorrection.JAPANESE_FLICK
        val layerA = listOf(
            cand("風を早く直します", 20000, yomi = "かぜをはやくなおします", length = 10, mask = mask),
            cand("風を早く直しました", 20050, yomi = "かぜをはやくなおしました", length = 10, mask = mask),
            cand("風を早く直しません", 20100, yomi = "かぜをはやくなおしません", length = 10, mask = mask),
            cand("風邪を早く直します", 20300, yomi = "かぜをはやくなおします", length = 10, mask = mask),
            cand("風邪を早く直しました", 20350, yomi = "かぜをはやくなおしました", length = 10, mask = mask),
            cand("風邪を早く治します", 20600, yomi = "かぜをはやくなおします", length = 10, mask = mask),
        )
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = rawInput,
            layerACandidates = layerA,
            maxPoolSize = 4,
            maxPerBucket = 4,
        )
        val surfaces = pool.map { it.surface }
        assertTrue("Distinct homophone 風邪を早く治します must enter pool before tense clones: $surfaces", "風邪を早く治します" in surfaces)
        assertTrue("Deferred tense variant is still admitted in Pass 3 when capacity remains", pool.size == 4)
    }

    @Test
    fun chunkBeamDecoderResolvesMultiClauseHomophonesAndSkipsRedundantStep() = runBlocking {
        fun chunk(surface: String, yomi: String, cost: Int, isTail: Boolean = false) = ChunkCandidate(
            surface = surface,
            yomi = yomi,
            internalCost = cost,
            leftId = 1,
            rightId = 1,
            correctionMask = if (isTail) ConversionCorrection.TAIL_PREDICTION else 0,
            sourceMask = 0,
            categories = emptySet(),
            tailIncompleteSignal = false,
            isTailPred = isTail,
        )

        val lattice = ChunkLattice(
            length = 14,
            tailPredActive = false,
            chunks = listOf(
                listOf(chunk("体格の", "たいかくの", 5000), chunk("大学の", "だいがくの", 7000)),
                listOf(chunk("研究室に", "けんきゅうしつに", 4000)),
                listOf(chunk("いら", "いら", 3000), chunk("要ら", "いら", 3500), chunk("いる", "いる", 5500)),
            ),
            bosCosts = intArrayOf(100, 100),
            eosCosts = intArrayOf(200, 200, 100),
            boundaryCosts = arrayOf(
                intArrayOf(50, 50),
                intArrayOf(50, 50, 50),
            ),
        )

        var lmCalls = 0
        val mockScorer = object : ProseLmScorer {
            override val isLoaded: Boolean = true
            override suspend fun scoreCandidates(
                leftContext: String,
                rightContext: String,
                rawInput: String,
                candidates: List<String>,
                style: String,
                timeoutMs: Long,
            ): ProseScoreResult {
                lmCalls++
                val scores = FloatArray(candidates.size) { idx ->
                    val s = candidates[idx]
                    var score = -30f
                    if (s.startsWith("大学の")) score += 10f
                    if (s.endsWith("いる")) score += 6f
                    score
                }
                return ProseScoreResult(scores, elapsedMs = 2.0, timedOut = false)
            }
        }

        val res = BunsetsuNazunaBeamDecoder.decode(
            scorer = mockScorer,
            lattice = lattice,
            leftContext = "",
            rightContext = "",
            rawInput = "たいかくのけんきゆえしつにいら",
            beamWidth = 4,
        )
        assertFalse(res.timedOut)
        assertEquals("大学の研究室にいる", res.candidates.first().string)
        // Expected exact Viterbi cost: bos(100) + 7000 + b(50) + 4000 + b(50) + 5500 + eos(100) = 16800
        assertEquals(16800, res.candidates.first().score)
        assertEquals(
            "Steps 0 and 1 have <= beamWidth (2 <= 4) branches and should skip redundant LM calls",
            1,
            lmCalls,
        )
    }

    @Test
    fun lexicalEdgeScorerPropagatesAcrossBridgeParticleInForwardDpAndAStar() {
        val mockLexScorer = object : LexicalEdgeScorer {
            override val isReady: Boolean = true
            override val versionHash: Int = 42
            override fun lookupId(surface: String): Int = when (surface) {
                "雨" -> 1
                "降っ" -> 2
                "被っ" -> 3
                else -> -1
            }
            override fun isBridgeToken(surface: String): Boolean = surface == "が"
            override fun edgeCost(prevLexId: Int, currLexId: Int): Int = when {
                prevLexId == 1 && currLexId == 2 -> -1000 // 雨 -> (が) -> 降っ bonus
                prevLexId == 1 && currLexId == 3 -> 200   // 雨 -> 被っ penalty
                else -> 0
            }
        }

        fun buildGraph(): MutableMap<Int, MutableList<Node>> {
            val g = linkedMapOf<Int, MutableList<Node>>()
            g[0] = mutableListOf(BOS.copy())
            g[2] = mutableListOf(Node(l = 1, r = 1, score = 1000, f = 0, tango = "雨", len = 2, yomiUsed = "あめ", sPos = 0))
            g[3] = mutableListOf(Node(l = 1, r = 1, score = 600, f = 0, tango = "が", len = 1, yomiUsed = "が", sPos = 2))
            g[5] = mutableListOf(
                Node(l = 1, r = 1, score = 1200, f = 0, tango = "降っ", len = 2, yomiUsed = "ふっ", sPos = 3),
                Node(l = 1, r = 1, score = 1300, f = 0, tango = "被っ", len = 3, yomiUsed = "かぶっ", sPos = 2),
            )
            g[6] = mutableListOf(Node(l = 0, r = 0, score = 0, f = 0, tango = "EOS", len = 0, yomiUsed = "", sPos = 6))
            return g
        }

        val costs = ShortArray(4) { 0 }
        // Without lexical scorer: 雨(1000) + 被っ(1300) = 2300 beats 雨(1000) + が(600) + 降っ(1200) = 2800
        val withoutLex = FindPath().backwardAStar(buildGraph(), 5, costs, 2, 4)
        assertEquals("雨被っ", withoutLex.first().string)

        // With lexical scorer: 雨 -> が(bridge) -> 降っ gets -1000 bonus (1800) vs 雨 -> 被っ (+200 => 2500)
        val withLex = FindPath(lexicalEdgeScorerProvider = { mockLexScorer }).backwardAStar(buildGraph(), 5, costs, 2, 4)
        assertEquals("雨が降っ", withLex.first().string)
        assertEquals(1800, withLex.first().score)
        assertEquals("雨被っ", withLex[1].string)
        assertEquals(2500, withLex[1].score)
    }

    @Test
    fun hasEffectiveExternalContextTreatsPunctuationAndOpeningDelimitersAsWeakBoundaries() {
        assertFalse(JointCandidateFusion.hasEffectiveExternalContext("", ""))
        assertFalse(JointCandidateFusion.hasEffectiveExternalContext("   ", ""))
        assertFalse(JointCandidateFusion.hasEffectiveExternalContext("お疲れ様です。", ""))
        assertFalse(JointCandidateFusion.hasEffectiveExternalContext("あと、", ""))
        assertFalse(JointCandidateFusion.hasEffectiveExternalContext("本当？", ""))
        assertFalse(JointCandidateFusion.hasEffectiveExternalContext("ありがとう！", ""))
        assertFalse(JointCandidateFusion.hasEffectiveExternalContext("「", ""))
        assertFalse(JointCandidateFusion.hasEffectiveExternalContext("了解です ", ""))
        assertFalse(JointCandidateFusion.hasEffectiveExternalContext("了解です　", ""))

        assertTrue(JointCandidateFusion.hasEffectiveExternalContext("川沿いの", ""))
        assertTrue(JointCandidateFusion.hasEffectiveExternalContext("服を", ""))
        assertTrue(JointCandidateFusion.hasEffectiveExternalContext("入場料は", ""))
        assertTrue(JointCandidateFusion.hasEffectiveExternalContext("あと、", "を渡る"))
    }

    @Test
    fun shortLiteralHiraganaGuardStopsSpuriousFlipsWhilePreservingStrongContext() = runBlocking {
        // 1. Weak boundary (`あと、`) + `はい`: PROSE LM gives `肺` +1.53 nats -> keeps `はい`
        val hai = RerankCandidateInput(cand("はい", 5281, "はい", 2), "はい", "はい", 5281, 0f, 0, false, false)
        val haiKata = RerankCandidateInput(cand("ハイ", 5511, "はい", 2), "ハイ", "はい", 5511, 0f, 0, false, false)
        val lung = RerankCandidateInput(cand("肺", 6142, "はい", 2), "肺", "はい", 6142, 0f, 0, false, false)
        val haiScorer = object : ProseLmScorer {
            override val isLoaded: Boolean = true
            override suspend fun scoreCandidates(
                leftContext: String,
                rightContext: String,
                rawInput: String,
                candidates: List<String>,
                style: String,
                timeoutMs: Long,
            ) = ProseScoreResult(
                scores = when (leftContext) {
                    "あと、" -> floatArrayOf(-9.45f, -8.15f, -7.91f)
                    "今日は" -> floatArrayOf(-10.50f, -9.85f, -9.60f)
                    else -> floatArrayOf(-10.50f, -9.80f, -6.50f)
                },
                elapsedMs = 4.0,
                timedOut = false,
            )
        }
        val reranker = ProseBayesianCandidateReranker(haiScorer)
        assertEquals(
            "Weak punctuation boundary must keep literal hiragana はい",
            "はい",
            reranker.rerank("あと、", "", "はい", candidates = listOf(hai, haiKata, lung))?.first()?.string,
        )
        assertEquals(
            "Small noisy PROSE jitter (<1.15 nats) must not flip short literal hiragana はい",
            "はい",
            reranker.rerank("今日は", "", "はい", candidates = listOf(hai, haiKata, lung))?.first()?.string,
        )
        assertEquals(
            "When right context is present (`が痛い`), contextual 肺 is still allowed to promote",
            "肺",
            reranker.rerank("右の", "が痛い", "はい", candidates = listOf(hai, haiKata, lung))?.first()?.string,
        )

        // 2. Normal contextual kanji switches on short literal hiragana incumbents MUST still work
        // (`ご飯を` + `はし` -> `箸`, `川に` + `はし` -> `橋`, `学校に` + `いく` -> `行く`)
        val hashiHira = RerankCandidateInput(cand("はし", 4900, "はし", 2), "はし", "はし", 4900, 0f, 0, false, false)
        val chopsticks = RerankCandidateInput(cand("箸", 5980, "はし", 2), "箸", "はし", 5980, 0f, 0, false, false)
        val fusedChopsticks = JointCandidateFusion.fuseAndRank(
            candidates = listOf(hashiHira, chopsticks),
            lmScores = floatArrayOf(-10.50f, -9.11f), // +1.39 LM, +1.12 fused
            hasExternalContext = true,
            rawInputLength = 2,
            hasRightContext = false,
        )
        assertEquals("箸", fusedChopsticks?.first()?.input?.surface)

        val ikuHira = RerankCandidateInput(cand("いく", 4800, "いく", 2), "いく", "いく", 4800, 0f, 0, false, false)
        val ikuKanji = RerankCandidateInput(cand("行く", 5280, "いく", 2), "行く", "いく", 5280, 0f, 0, false, false)
        val fusedIku = JointCandidateFusion.fuseAndRank(
            candidates = listOf(ikuHira, ikuKanji),
            lmScores = floatArrayOf(-9.80f, -8.17f), // +1.63 LM, +1.51 fused
            hasExternalContext = true,
            rawInputLength = 2,
            hasRightContext = false,
        )
        assertEquals("行く", fusedIku?.first()?.input?.surface)

        // 3. Decisive contextual hit (`入場料は` + `ただ` -> `無料`, +6.89 nats) still promotes
        val tada = RerankCandidateInput(cand("ただ", 5000, "ただ", 2), "ただ", "ただ", 5000, 0f, 0, false, false)
        val free = RerankCandidateInput(cand("無料", 5900, "ただ", 2), "無料", "ただ", 5900, 0f, 0, false, false)
        val fusedFree = JointCandidateFusion.fuseAndRank(
            candidates = listOf(tada, free),
            lmScores = floatArrayOf(-8.61f, -1.73f),
            hasExternalContext = true,
            rawInputLength = 2,
            hasRightContext = false,
        )
        assertEquals("無料", fusedFree?.first()?.input?.surface)

        // 4. Kanji incumbent homophones (`端` -> `橋`, `切る` -> `着る`) remain unaffected
        val edge = RerankCandidateInput(cand("端", 5200, "はし", 2), "端", "はし", 5200, 0f, 0, false, false)
        val bridge = RerankCandidateInput(cand("橋", 5500, "はし", 2), "橋", "はし", 5500, 0f, 0, false, false)
        val fusedBridge = JointCandidateFusion.fuseAndRank(
            candidates = listOf(edge, bridge),
            lmScores = floatArrayOf(-9.16f, -7.08f),
            hasExternalContext = true,
            rawInputLength = 2,
            hasRightContext = false,
        )
        assertEquals("橋", fusedBridge?.first()?.input?.surface)
    }

    @Test
    fun pureOmissionGuardPreventsCleanWordHijackWhilePreservingStrongAndRightContextRescues() = runBlocking {
        // Real Layer A Viterbi costs for `たんたい`: 単体(5541, CLEAN) vs 団体(6703, PURE_OMISSION)
        val tantai = RerankCandidateInput(
            candidate = cand("単体", 5541, "たんたい", 4, mask = 0),
            surface = "単体",
            reading = "たんたい",
            viterbiCost = 5541,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val dantai = RerankCandidateInput(
            candidate = cand("団体", 6703, "だんたい", 4, mask = ConversionCorrection.OMISSION),
            surface = "団体",
            reading = "だんたい",
            viterbiCost = 6703,
            typoChannelCost = 0.40f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )

        val tantaiScorer = object : ProseLmScorer {
            override val isLoaded: Boolean = true
            override suspend fun scoreCandidates(
                leftContext: String,
                rightContext: String,
                rawInput: String,
                candidates: List<String>,
                style: String,
                timeoutMs: Long,
            ) = ProseScoreResult(
                scores = when {
                    leftContext == "後、 " -> floatArrayOf(-11.03f, -10.15f)   // +0.88 LM
                    leftContext == "この" -> floatArrayOf(-11.13f, -9.21f)    // +1.92 LM
                    leftContext == "別の" -> floatArrayOf(-11.11f, -8.06f)    // +3.05 LM
                    leftContext == "市民の" -> floatArrayOf(-12.62f, -5.47f)  // +7.15 LM
                    rightContext == "旅行" -> floatArrayOf(-12.20f, -4.32f)   // +7.88 LM
                    else -> floatArrayOf(-11.00f, -11.00f)
                },
                elapsedMs = 4.0,
                timedOut = false,
            )
        }
        val reranker = ProseBayesianCandidateReranker(tantaiScorer)

        // Generic left-only contexts must keep clean exact-reading `単体`
        assertEquals("単体", reranker.rerank("後、 ", "", "たんたい", candidates = listOf(tantai, dantai))?.first()?.string)
        assertEquals("単体", reranker.rerank("この", "", "たんたい", candidates = listOf(tantai, dantai))?.first()?.string)
        assertEquals("単体", reranker.rerank("別の", "", "たんたい", candidates = listOf(tantai, dantai))?.first()?.string)

        // Strong left context (`市民の`) and strong right context (`旅行`) still rescue `団体`
        assertEquals("団体", reranker.rerank("市民の", "", "たんたい", candidates = listOf(tantai, dantai))?.first()?.string)
        assertEquals("団体", reranker.rerank("", "旅行", "たんたい", candidates = listOf(tantai, dantai))?.first()?.string)

        // Right-context dakuten rescue (`しんく` + `はベッドと布団` -> `寝具`, +2.03 LM / +1.53 fused) must survive
        val sink = RerankCandidateInput(
            candidate = cand("シンク", 5200, "しんく", 3, mask = 0),
            surface = "シンク",
            reading = "しんく",
            viterbiCost = 5200,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val bedding = RerankCandidateInput(
            candidate = cand("寝具", 7230, "しんぐ", 3, mask = ConversionCorrection.OMISSION),
            surface = "寝具",
            reading = "しんぐ",
            viterbiCost = 7230,
            typoChannelCost = 0.40f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val fusedBedding = JointCandidateFusion.fuseAndRank(
            candidates = listOf(sink, bedding),
            lmScores = floatArrayOf(-11.50f, -9.47f), // +2.03 LM, +1.52 fused
            hasExternalContext = true,
            rawInputLength = 3,
            hasRightContext = true,
        )
        assertEquals("寝具", fusedBedding?.first()?.input?.surface)

        // Same-reading clean homophone switch (`服を` + `きる` -> `着る`) is unaffected by the omission guard
        val cut = RerankCandidateInput(cand("切る", 5000, "きる", 2), "切る", "きる", 5000, 0f, 0, false, false)
        val wear = RerankCandidateInput(cand("着る", 5400, "きる", 2), "着る", "きる", 5400, 0f, 0, false, false)
        val fusedWear = JointCandidateFusion.fuseAndRank(
            candidates = listOf(cut, wear),
            lmScores = floatArrayOf(-10.00f, -8.50f), // +1.50 LM, CLEAN channel
            hasExternalContext = true,
            rawInputLength = 2,
            hasRightContext = false,
        )
        assertEquals("着る", fusedWear?.first()?.input?.surface)
    }

    @Test
    fun blockingPureOmissionPromotionDoesNotDemoteEligibleCleanHomophone() {
        // `てんき`: Layer A incumbent `天気` (CLEAN), competing clean exact-reading `転機` (CLEAN),
        // and dakuten-omitted `電気` (PURE_OMISSION).
        val weather = RerankCandidateInput(
            candidate = cand("天気", 5000, "てんき", 3, mask = 0),
            surface = "天気",
            reading = "てんき",
            viterbiCost = 5000,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val turningPoint = RerankCandidateInput(
            candidate = cand("転機", 5600, "てんき", 3, mask = 0),
            surface = "転機",
            reading = "てんき",
            viterbiCost = 5600,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val electricity = RerankCandidateInput(
            candidate = cand("電気", 6200, "でんき", 3, mask = ConversionCorrection.OMISSION),
            surface = "電気",
            reading = "でんき",
            viterbiCost = 6200,
            typoChannelCost = 0.40f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )

        // Without `電気`, `転機` beats `天気` (+2.00 LM / +1.85 fused >= 0.50).
        val withoutOmission = JointCandidateFusion.fuseAndRank(
            candidates = listOf(weather, turningPoint),
            lmScores = floatArrayOf(-11.00f, -9.00f),
            hasExternalContext = true,
            rawInputLength = 3,
            hasRightContext = false,
        )
        assertEquals("転機", withoutOmission?.first()?.input?.surface)

        // With `電気` included at +2.60 LM (higher fused score than `転機`, but below the left-only
        // PURE_OMISSION guard of 3.00 fused / 3.50 LM), blocking `電気` must keep `転機` at #1
        // instead of falling back to `天気`.
        val withOmission = JointCandidateFusion.fuseAndRank(
            candidates = listOf(weather, turningPoint, electricity),
            lmScores = floatArrayOf(-11.00f, -9.00f, -8.40f),
            hasExternalContext = true,
            rawInputLength = 3,
            hasRightContext = false,
        )
        assertEquals("転機", withOmission?.first()?.input?.surface)
    }

    @Test
    fun highViterbiDeltaCompoundIsProtectedAgainstNoisyContextualLmFlip() {
        // Real Layer A costs for `れんぶんせつ`: 連文節 (9232) vs 連分節 (13507, +4.28) vs レン文節 (13740, +4.51)
        val renbunsetsu = RerankCandidateInput(cand("連文節", 9232, "れんぶんせつ", 6), "連文節", "れんぶんせつ", 9232, 0f, 0, false, false)
        val renbunsetsuAlt = RerankCandidateInput(cand("連分節", 13507, "れんぶんせつ", 6), "連分節", "れんぶんせつ", 13507, 0f, 0, false, false)
        val renKatakana = RerankCandidateInput(cand("レン文節", 13740, "れんぶんせつ", 6), "レン文節", "れんぶんせつ", 13740, 0f, 0, false, false)
        val fused = JointCandidateFusion.fuseAndRank(
            candidates = listOf(renbunsetsu, renbunsetsuAlt, renKatakana),
            lmScores = floatArrayOf(-26.95f, -24.63f, -25.98f), // actual xsmall scores after だから複数のフレームにすれば
            hasExternalContext = true,
            rawInputLength = 6,
            hasRightContext = false,
        )
        assertEquals("連文節", fused?.first()?.input?.surface)
    }

    @Test
    fun tailPredictionRank1IncumbentIsNotSuppressedByLowerCleanParse() {
        // Layer A ranks TAIL_PREDICTION (`今日は朝から雨が降っています`, 19133) ahead of
        // broken exact-length CLEAN (`今日は朝から雨が降って今`, 21735).
        val layerATail = cand(
            "今日は朝から雨が降っています",
            19133,
            "きょうはあさからあめがふっています",
            17,
            mask = ConversionCorrection.TAIL_PREDICTION,
        )
        val layerAClean = cand(
            "今日は朝から雨が降って今",
            21735,
            "きょうはあさからあめがふっていま",
            16,
            mask = 0,
        )
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = "きょうはあさからあめがふっていま",
            layerACandidates = listOf(layerATail, layerAClean),
            maxPoolSize = 5,
        )
        assertEquals("今日は朝から雨が降っています", pool.first().surface)
        val fused = JointCandidateFusion.fuseAndRank(
            candidates = pool,
            lmScores = floatArrayOf(-30.07f, -32.23f),
            hasExternalContext = false,
            rawInputLength = 16,
        )
        assertEquals("今日は朝から雨が降っています", fused?.first()?.input?.surface)
    }

    @Test
    fun smallPoolK5ReservesSlotForVerifiedLayerBCorrection() {
        val layerA = (1..5).map { i ->
            cand("候補$i", 5000 + i * 100, "てすと", 3, mask = 0)
        }
        val layerBCand = cand("校正候補", 4800, "てすと", 3, mask = 0)
        val rc = ReadingCandidate(
            reading = "てすと",
            confidence = 0.9f,
            maxKeepProbAtEdits = 0.1f,
            editCount = 1,
            isPrimary = true,
            viaTwoAxis = false,
            viaBranch = false,
        )
        val verified = listOf(
            ViterbiCorrectionVerifier.VerifiedCandidate(
                candidate = layerBCand,
                readingCandidate = rc,
                viterbiScore = 4800,
                costImprovement = 500,
                combinedRankScore = 4800,
            )
        )
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = "てすと",
            layerACandidates = layerA,
            layerBVerified = verified,
            maxPoolSize = 5,
        )
        assertEquals(5, pool.size)
        org.junit.Assert.assertTrue(
            "Layer B candidate must be reserved inside K=5 pool",
            pool.any { it.surface == "校正候補" && it.sourceBucket == CandidatePoolBucket.LAYER_B_NEURAL },
        )
    }

    @Test
    fun standardStyleKeepsLongHiraganaIncumbentConsistentAcrossZeroAndLeftContext() {
        val hira = RerankCandidateInput(cand("おすすめの", 5448, "おすすめの", 5), "おすすめの", "おすすめの", 5448, 0f, 0, false, false)
        val kata = RerankCandidateInput(cand("オススメの", 6270, "おすすめの", 5), "オススメの", "おすすめの", 6270, 0f, 0, false, false)
        val kanji = RerankCandidateInput(cand("お勧めの", 7080, "おすすめの", 5), "お勧めの", "おすすめの", 7080, 0f, 0, false, false)
        val pool = listOf(hira, kata, kanji)

        // Real GGUF LM deltas under standard: L="" (+2.39), L="これは" (+1.61), L="東京の" (+0.74), L="本当に" (+3.86).
        // All must stay consistently `おすすめの` instead of wobbling between kanji, katakana, and hiragana.
        val scenarios = listOf(
            false to floatArrayOf(-11.24f, -11.78f, -8.86f), // L=""
            true to floatArrayOf(-11.80f, -12.41f, -10.19f), // L="これは"
            true to floatArrayOf(-10.50f, -11.20f, -9.76f),  // L="東京の"
            true to floatArrayOf(-10.38f, -9.05f, -6.52f),   // L="本当に" (real GGUF: オススメの > おすすめの, お勧めの top)
        )
        for ((hasCtx, scores) in scenarios) {
            val fused = JointCandidateFusion.fuseAndRank(
                candidates = pool,
                lmScores = scores,
                hasExternalContext = hasCtx,
                rawInputLength = 5,
                style = "standard",
            )!!
            assertEquals(
                "Expected おすすめの to stay consistent under standard (hasCtx=$hasCtx)",
                "おすすめの",
                fused.first().input.surface,
            )
        }
    }

    @Test
    fun formalAndKanaStylesApplyWordListFreeScriptConsistency() {
        // Test with an out-of-list word (`すてきな` / `素敵な`, NOT in LEXICAL_EQUIVALENCES) to prove
        // script consistency works generally without any word list.
        val hira = RerankCandidateInput(cand("すてきな", 5200, "すてきな", 4), "すてきな", "すてきな", 5200, 0f, 0, false, false)
        val kanji = RerankCandidateInput(cand("素敵な", 6100, "すてきな", 4), "素敵な", "すてきな", 6100, 0f, 0, false, false)
        val pool = listOf(hira, kanji)

        // Formal style stabilizes kanji even under noisy left context where LM advantage is modest (+0.4).
        val formalFused = JointCandidateFusion.fuseAndRank(
            candidates = pool,
            lmScores = floatArrayOf(-9.0f, -8.6f),
            hasExternalContext = true,
            rawInputLength = 4,
            style = "formal",
        )!!
        assertEquals("素敵な", formalFused.first().input.surface)

        // Kana style stabilizes hiragana even if kanji has slight LM advantage (+0.8).
        val kanaFused = JointCandidateFusion.fuseAndRank(
            candidates = listOf(kanji, hira),
            lmScores = floatArrayOf(-8.2f, -9.0f),
            hasExternalContext = true,
            rawInputLength = 4,
            style = "kana",
        )!!
        assertEquals("すてきな", kanaFused.first().input.surface)

        // Absurd rare ateji kanji (very bad LM and Viterbi) must STILL not hijack under formal.
        val ateji = RerankCandidateInput(cand("素敵那", 9500, "すてきな", 4), "素敵那", "すてきな", 9500, 0f, 0, false, false)
        val formalSafe = JointCandidateFusion.fuseAndRank(
            candidates = listOf(hira, ateji),
            lmScores = floatArrayOf(-8.0f, -15.0f),
            hasExternalContext = false,
            rawInputLength = 4,
            style = "formal",
        )!!
        assertEquals("すてきな", formalSafe.first().input.surface)
    }

    @Test
    fun standardLongHiraganaGuardDoesNotSuppressContextualKatakana() {
        // Real Layer A & Nazuna scores for `目元に` + `ますから` under `standard`:
        // `ますから` (vit=5320, lm=-13.10) vs `マスカラ` (vit=6596, lm=-11.58).
        // The standard hiragana-incumbent stability guard must target kanji variants only,
        // never suppressing contextual katakana conversions.
        val hira = RerankCandidateInput(cand("ますから", 5320, "ますから", 4), "ますから", "ますから", 5320, 0f, 0, false, false)
        val kata = RerankCandidateInput(cand("マスカラ", 6596, "ますから", 4), "マスカラ", "ますから", 6596, 0f, 0, false, false)
        val fused = JointCandidateFusion.fuseAndRank(
            candidates = listOf(hira, kata),
            lmScores = floatArrayOf(-13.10f, -11.58f),
            hasExternalContext = true,
            rawInputLength = 4,
            style = "standard",
        )!!
        assertEquals("マスカラ", fused.first().input.surface)

        // Katakana + hiragana particle (`動物園で` + `いるかの` -> `イルカの`):
        // `!isAllKatakana("イルカの")` is true because of `の`, yet it contains no kanji and must
        // not be caught by the standard kanji-promotion guard.
        val irukaHira = RerankCandidateInput(cand("いるかの", 5200, "いるかの", 4), "いるかの", "いるかの", 5200, 0f, 0, false, false)
        val irukaKata = RerankCandidateInput(cand("イルカの", 6300, "いるかの", 4), "イルカの", "いるかの", 6300, 0f, 0, false, false)
        val fusedIruka = JointCandidateFusion.fuseAndRank(
            candidates = listOf(irukaHira, irukaKata),
            lmScores = floatArrayOf(-12.80f, -11.20f),
            hasExternalContext = true,
            rawInputLength = 4,
            style = "standard",
        )!!
        assertEquals("イルカの", fusedIruka.first().input.surface)

        // Holding back a same-reading kanji challenger (`光景の`) under the standard hiragana
        // stability guard must NOT stop evaluating a different-reading correction challenger
        // (`合計の`, PURE_OMISSION) that clears its own omission promotion threshold.
        val koukeiHira = RerankCandidateInput(
            cand("こうけいの", 6000, "こうけいの", 5, mask = ConversionCorrection.NONE),
            "こうけいの",
            "こうけいの",
            6000,
            0f,
            0,
            false,
            false,
        )
        val koukeiKanji = RerankCandidateInput(
            cand("光景の", 6500, "こうけいの", 5, mask = ConversionCorrection.NONE),
            "光景の",
            "こうけいの",
            6500,
            0f,
            0,
            false,
            false,
        )
        val goukeiOmission = RerankCandidateInput(
            cand("合計の", 7200, "ごうけいの", 5, mask = ConversionCorrection.OMISSION),
            "合計の",
            "ごうけいの",
            7200,
            1.0f,
            0,
            false,
            false,
        )
        val fusedOmissionAlone = JointCandidateFusion.fuseAndRank(
            candidates = listOf(koukeiHira, goukeiOmission),
            lmScores = floatArrayOf(-14.0f, -10.0f),
            hasExternalContext = true,
            rawInputLength = 5,
            style = "standard",
        )!!
        assertEquals("合計の", fusedOmissionAlone.first().input.surface)

        // Adding `光景の` with higher fused score than `合計の` (lm=-9.9, below +4.20 kanji guard
        // floor) must still allow `合計の` to win instead of falling back to `こうけいの`.
        val fusedWithBlockedKanji = JointCandidateFusion.fuseAndRank(
            candidates = listOf(koukeiHira, koukeiKanji, goukeiOmission),
            lmScores = floatArrayOf(-14.0f, -9.9f, -10.0f),
            hasExternalContext = true,
            rawInputLength = 5,
            style = "standard",
        )!!
        assertEquals("合計の", fusedWithBlockedKanji.first().input.surface)

        // Holding back one same-reading kanji challenger (`後悔の`, below +4.20 LM floor despite
        // slightly higher fused score due to lower Viterbi cost) must NOT skip another same-reading
        // kanji challenger (`公開の`) that clears its own >= +4.20 LM & >= +3.50 margin thresholds.
        val koukaiHira = RerankCandidateInput(
            cand("こうかいの", 5000, "こうかいの", 5, mask = ConversionCorrection.NONE),
            "こうかいの",
            "こうかいの",
            5000,
            0f,
            0,
            false,
            false,
        )
        val koukaiRegret = RerankCandidateInput(
            cand("後悔の", 5200, "こうかいの", 5, mask = ConversionCorrection.NONE),
            "後悔の",
            "こうかいの",
            5200,
            0f,
            0,
            false,
            false,
        )
        val koukaiPublic = RerankCandidateInput(
            cand("公開の", 6800, "こうかいの", 5, mask = ConversionCorrection.NONE),
            "公開の",
            "こうかいの",
            6800,
            0f,
            0,
            false,
            false,
        )
        // `公開の` alone clears +4.30 LM (>= 4.20) and +3.67 fused (>= 3.50) -> wins Rank #1.
        val fusedPublicAlone = JointCandidateFusion.fuseAndRank(
            candidates = listOf(koukaiHira, koukaiPublic),
            lmScores = floatArrayOf(-15.0f, -10.7f),
            hasExternalContext = true,
            rawInputLength = 5,
            style = "standard",
        )!!
        assertEquals("公開の", fusedPublicAlone.first().input.surface)

        // Adding `後悔の` with higher fused score (-11.0 - 0.07 = -11.07 > -11.33) but failing
        // the +4.20 LM floor (+4.00 < 4.20) must still let `公開の` be evaluated and win Rank #1.
        val fusedWithBlockedSiblingKanji = JointCandidateFusion.fuseAndRank(
            candidates = listOf(koukaiHira, koukaiRegret, koukaiPublic),
            lmScores = floatArrayOf(-15.0f, -11.0f, -10.7f),
            hasExternalContext = true,
            rawInputLength = 5,
            style = "standard",
        )!!
        assertEquals("公開の", fusedWithBlockedSiblingKanji.first().input.surface)
    }

    @Test
    fun formalStyleDoesNotOverrideDifferentMeaningHomophones() {
        // 1. `贅沢で` + `りっち` under `formal`: Nazuna scores `リッチ` +1.85 nats over `立地`.
        //    Explicit `formal` style must not stack a flat kanji prior onto an existing kanji
        //    incumbent strong enough to overturn contextual disambiguation.
        val ritchiKanji = RerankCandidateInput(cand("立地", 5522, "りっち", 3), "立地", "りっち", 5522, 0f, 0, false, false)
        val ritchiKata = RerankCandidateInput(cand("リッチ", 6038, "りっち", 3), "リッチ", "りっち", 6038, 0f, 0, false, false)
        val fusedRitchi = JointCandidateFusion.fuseAndRank(
            candidates = listOf(ritchiKanji, ritchiKata),
            lmScores = floatArrayOf(-12.00f, -10.15f),
            hasExternalContext = true,
            rawInputLength = 3,
            style = "formal",
        )!!
        assertEquals("リッチ", fusedRitchi.first().input.surface)

        // 2. `ほんの` + `さっき` under `formal`: distant unrelated kanji `数奇` (+3096 Viterbi)
        //    and lower-LM `殺気` must not hijack `さっき`.
        val sakkiHira = RerankCandidateInput(cand("さっき", 5617, "さっき", 3), "さっき", "さっき", 5617, 0f, 0, false, false)
        val sakkiKill = RerankCandidateInput(cand("殺気", 7522, "さっき", 3), "殺気", "さっき", 7522, 0f, 0, false, false)
        val sakkiOdd = RerankCandidateInput(cand("数奇", 8713, "さっき", 3), "数奇", "さっき", 8713, 0f, 0, false, false)
        val fusedSakki = JointCandidateFusion.fuseAndRank(
            candidates = listOf(sakkiHira, sakkiKill, sakkiOdd),
            lmScores = floatArrayOf(-13.62f, -14.04f, -11.69f),
            hasExternalContext = true,
            rawInputLength = 3,
            style = "formal",
        )!!
        assertEquals("さっき", fusedSakki.first().input.surface)

        // 3. Genuine orthographic kanji variant `ばら` -> `薔薇` still promotes consistently at
        //    both line-start (`L=""`) and with left context (`L="庭に"`).
        val baraKata = RerankCandidateInput(cand("バラ", 5399, "ばら", 2), "バラ", "ばら", 5399, 0f, 0, false, false)
        val baraKanji = RerankCandidateInput(cand("薔薇", 6177, "ばら", 2), "薔薇", "ばら", 6177, 0f, 0, false, false)
        val baraHira = RerankCandidateInput(cand("ばら", 6241, "ばら", 2), "ばら", "ばら", 6241, 0f, 0, false, false)
        val fusedBaraZero = JointCandidateFusion.fuseAndRank(
            candidates = listOf(baraKata, baraKanji, baraHira),
            lmScores = floatArrayOf(-10.78f, -10.20f, -9.98f),
            hasExternalContext = false,
            rawInputLength = 2,
            style = "formal",
        )!!
        assertEquals("薔薇", fusedBaraZero.first().input.surface)
        val fusedBaraCtx = JointCandidateFusion.fuseAndRank(
            candidates = listOf(baraKata, baraKanji, baraHira),
            lmScores = floatArrayOf(-8.63f, -9.10f, -8.25f),
            hasExternalContext = true,
            rawInputLength = 2,
            style = "formal",
        )!!
        assertEquals("薔薇", fusedBaraCtx.first().input.surface)
    }

    @Test
    fun explicitStyleShortWordHelperDetectsScriptPairsAtLineStart() {
        val baraCands = listOf(
            cand("バラ", 5399, "ばら", 2),
            cand("薔薇", 6177, "ばら", 2),
            cand("ばら", 6241, "ばら", 2),
        )
        assertTrue(
            "Explicit formal style must not skip short line-start words like ばら",
            JointCandidateFusion.hasExplicitStyleScriptPairInTopCandidates(baraCands, "formal", "ばら", limit = 5),
        )
        assertFalse(
            "Standard style must preserve 0ms short-word line-start skip for non-orthography words",
            JointCandidateFusion.hasExplicitStyleScriptPairInTopCandidates(baraCands, "standard", "ばら", limit = 5),
        )
        assertFalse(
            "None style must preserve 0ms short-word line-start skip",
            JointCandidateFusion.hasExplicitStyleScriptPairInTopCandidates(baraCands, "none", "ばら", limit = 5),
        )
        assertTrue(
            "Explicit kana style must detect non-hiragana incumbent + hiragana variant at line-start",
            JointCandidateFusion.hasExplicitStyleScriptPairInTopCandidates(baraCands, "kana", "ばら", limit = 5),
        )

        // When incumbent already satisfies `formal` (contains kanji), no explicit swap trigger is needed.
        val ritchiCands = listOf(
            cand("立地", 5522, "りっち", 3),
            cand("リッチ", 6038, "りっち", 3),
        )
        assertFalse(
            JointCandidateFusion.hasExplicitStyleScriptPairInTopCandidates(ritchiCands, "formal", "りっち", limit = 5),
        )

        // Distant kanji homophones beyond explicitStyleMaxViterbiDeltaUnits (+2000) must not trigger skip bypass.
        val distantKanjiCands = listOf(
            cand("さっき", 5617, "さっき", 3),
            cand("数奇", 8713, "さっき", 3),
        )
        assertFalse(
            JointCandidateFusion.hasExplicitStyleScriptPairInTopCandidates(distantKanjiCands, "formal", "さっき", limit = 5),
        )
    }
}

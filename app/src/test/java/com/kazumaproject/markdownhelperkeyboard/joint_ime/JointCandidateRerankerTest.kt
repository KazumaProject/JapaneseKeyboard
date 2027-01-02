package com.kazumaproject.markdownhelperkeyboard.joint_ime

import org.junit.Assert.assertNotNull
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
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.WholeSentenceDisplayLimitPolicy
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

        assertTrue(
            "Pool size must be <= ${JointCandidatePoolBuilder.MAX_POOL_SIZE}, got ${pool.size}",
            pool.size <= JointCandidatePoolBuilder.MAX_POOL_SIZE,
        )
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
    fun kanaStyleKeepsTheParticleReadingWithoutHidingTheStandaloneHomophone() {
        val reading = "がよい"
        val predicate = cand("が良い", 6955, reading, 3).copy(
            leftId = 369, rightId = 2429, initialParticleDiscount = 1292,
        )
        val homophone = cand("通い", 7528, reading, 3).copy(leftId = 829, rightId = 829)
        val kana = cand(reading, 8855, reading, 3).copy(leftId = 369, rightId = 2427)
        fun rank(first: Candidate, alternate: Candidate, context: Boolean = false): List<String> {
            val pool = JointCandidatePoolBuilder.buildPool(reading, listOf(first, homophone, alternate))
            val scores = mapOf("が良い" to -18.875443f, "通い" to -12.64958f, reading to -15.040538f)
            return JointCandidateFusion.fuseAndRank(
                pool, pool.map { scores.getValue(it.surface) }.toFloatArray(),
                style = "kana", rawInputLength = reading.length, hasExternalContext = context,
            )!!.map { it.input.surface }
        }
        val order = rank(predicate, kana)
        assertEquals(reading, order.first())
        assertEquals(setOf(reading, "が良い", "通い"), order.toSet())
        assertEquals("通い", rank(predicate.copy(initialParticleDiscount = 0), kana).first())
        assertEquals("通い", rank(predicate, kana.copy(leftId = null)).first())
        assertEquals("通い", rank(predicate, kana, context = true).first())
    }

    @Test
    fun strongManualCorrectionStaysSelectableImmediatelyAfterTheLiteralWinner() {
        val input = "じかんがたりません"
        val original = cand("時間が足りません", 11627, input, input.length)
        val spelling = cand("時間がたりません", 11700, input, input.length)
        val reading = "じかんがありません"
        val other = cand("時間がありません", 6845, reading, input.length)
        val edit = ReadingCandidate(
            reading, confidence = 0.981672f, maxKeepProbAtEdits = 0.00360829f,
            isPrimary = true, viaTwoAxis = false, viaBranch = false, editCount = 1,
        )
        val originals = listOf(original, spelling)
        val verified = ViterbiCorrectionVerifier.verifyAndSelect(
            input, input, originals,
            listOf(ViterbiCorrectionVerifier.EvaluatedReading(edit, listOf(other))),
        )
        assertTrue(verified.single().suggestionOnly)
        val pool = JointCandidatePoolBuilder.buildPool(input, originals, verified)
        val lm = mapOf(original.string to -20.08f, spelling.string to -21f, other.string to -13.71f)
        val order = JointCandidateFusion.fuseAndRank(
            pool, pool.map { lm.getValue(it.surface) }.toFloatArray(),
            config = JointCandidateFusion.Config(enableLmNaturalnessGate = false),
        )!!.map { it.input.surface }
        assertEquals(listOf(original.string, other.string, spelling.string), order)
    }

    @Test
    fun secondaryMatchSurvivesWholeSentenceCapWithoutLosingItsDictionaryMetadata() {
        val input = "じかんがたりません"
        val exact = cand("時間が足りません", 11627, input, input.length)
        val other = cand("時間がたりません", 11700, input, input.length)
        val alternate = cand(
            "時間がありません", 11798, "じかんがありません", input.length,
            mask = ConversionCorrection.JAPANESE_FLICK,
        )
        val proposed = alternate.copy(
            type = CANDIDATE_TYPE_KANA_TYPO_CORRECTION, correctionMask = 0,
            score = KanaTypoCandidateMerger.SCORE_SECONDARY_CORRECTION_BASE,
        )
        val merged = KanaTypoCandidateMerger.mergeWithOriginal(
            listOf(exact, other, alternate), listOf(proposed),
        )
        val promoted = alternate.copy(rankBeforeCorrection = 3)
        assertEquals(listOf(exact, promoted, other), merged)
        val primary = proposed.copy(score = KanaTypoCandidateMerger.SCORE_PRIMARY_CORRECTION_BASE)
        assertEquals(
            listOf(promoted, exact, other),
            KanaTypoCandidateMerger.mergeWithOriginal(listOf(exact, other, alternate), listOf(primary)),
        )
        assertEquals(
            listOf(exact, promoted, other),
            WholeSentenceDisplayLimitPolicy.apply(input, merged, maxWholeSentenceCount = 2),
        )
        assertEquals(
            listOf(exact, promoted),
            WholeSentenceDisplayLimitPolicy.apply(input, merged, maxWholeSentenceCount = 1),
        )
        val alreadyVisible = KanaTypoCandidateMerger.mergeWithOriginal(
            listOf(exact, alternate, other), listOf(proposed),
        )
        assertEquals(
            listOf(exact, alternate.copy(rankBeforeCorrection = 2)),
            WholeSentenceDisplayLimitPolicy.apply(input, alreadyVisible, maxWholeSentenceCount = 2),
        )
    }

    @Test
    fun uncertainEditsNeedIndependentEvidenceBeforeReplacingAnExactReading() {
        val config = ViterbiCorrectionVerifier.Config()
        val input = "あたらしいれいがいります"
        val reading = "あたらしいれいがあります"
        val boundary = config.healthyReadingMaxPerCharCost * input.length
        val original = cand("新しい例がいります", boundary + input.length, input, input.length)
        val correction = cand("新しい例があります", 11974, reading, reading.length)
        val edit = ReadingCandidate(
            reading = reading, confidence = 0.66691786f, maxKeepProbAtEdits = 0.11823735f,
            isPrimary = true, viaTwoAxis = false, viaBranch = false, editCount = 1,
        )

        fun verify(
            first: Candidate = original,
            proposed: Candidate = correction,
            hypothesis: ReadingCandidate = edit,
            manual: Boolean = true,
        ) {
            val verified = ViterbiCorrectionVerifier.verifyAndSelect(
                input, input, listOf(first),
                listOf(ViterbiCorrectionVerifier.EvaluatedReading(hypothesis, listOf(proposed))),
                config,
            ).single()
            assertEquals(manual, verified.suggestionOnly)
            val merged = KanaTypoCandidateMerger.mergeWithOriginal(listOf(first), listOf(verified.candidate))
            val order = listOf(first.string, proposed.string)
            assertEquals(if (manual) order else order.reversed(), merged.map { it.string })
        }

        verify(manual = false)
        verify(hypothesis = edit.copy(isPrimary = false, viaBranch = true))
        verify(first = original.copy(score = boundary))
        verify(first = original.copy(hasProperNounPerson = true))
        verify(first = original.copy(standaloneUnigramMatched = true))
        verify(first = original.copy(type = CANDIDATE_TYPE_USER_DICTIONARY))
        verify(hypothesis = edit.copy(maxKeepProbAtEdits = 0.4f))
        verify(proposed = correction.copy(score = original.score - config.healthyReadingMinUncertainImprovement + 1))
        verify(first = original.copy(score = boundary * 2), proposed = correction.copy(score = boundary + input.length))
    }

    @Test
    fun twoAxisEvidenceCanRepairTheEndingWithoutReplacingProtectedReadings() {
        val input = "ばんごはんをつくろます"
        val reading = "ばんごはんをつくります"
        val original = cand("晩ごはんを作ろます", 17049, input, input.length)
        val corrected = cand("晩ごはんを作ります", 13263, reading, input.length)
        val edit = ReadingCandidate(
            reading = reading, confidence = 0.74218714f, maxKeepProbAtEdits = 0.00028085f,
            isPrimary = true, viaTwoAxis = true, viaBranch = false, editCount = 1,
        )
        fun first(source: Candidate, target: Candidate = corrected): String {
            val result = ViterbiCorrectionVerifier.verifyAndSelect(
                input, input, listOf(source),
                listOf(ViterbiCorrectionVerifier.EvaluatedReading(edit, listOf(target))),
            ).single()
            return KanaTypoCandidateMerger.mergeWithOriginal(listOf(source), listOf(result.candidate)).first().string
        }

        assertEquals(corrected.string, first(original))
        assertEquals(original.string, first(original.copy(hasProperNounPerson = true)))
        assertEquals(original.string, first(original.copy(standaloneUnigramMatched = true)))
        assertEquals(original.string, first(original.copy(type = CANDIDATE_TYPE_USER_DICTIONARY)))
        val margin = ViterbiCorrectionVerifier.Config().healthyReadingMinUncertainImprovement
        assertEquals(original.string, first(original, corrected.copy(score = original.score - margin + 1)))
    }

    @Test
    fun preserveValidLocalAlternativesAndOnlyRepairCorroboratedEdits() {
        fun check(
            input: String, original: String, cost: Int,
            reading: String, surface: String, correctedCost: Int,
            confidence: Float, keep: Float, promote: Boolean, containsName: Boolean = false,
            mask: Long = 0, branch: Boolean = false,
        ) {
            val source = cand(original, cost, input, input.length).copy(
                hasProperNounPerson = containsName, lexicalKanaDeletionMask = mask,
            )
            val corrected = cand(surface, correctedCost, reading, input.length)
            val edit = ReadingCandidate(
                reading = reading, confidence = confidence, maxKeepProbAtEdits = keep,
                isPrimary = !branch, viaTwoAxis = false, viaBranch = branch, editCount = 1,
                lengthDelta = reading.length - input.length, hasDeleteEdit = reading.length < input.length,
            )
            val result = ViterbiCorrectionVerifier.verifyAndSelect(
                input, input, listOf(source),
                listOf(ViterbiCorrectionVerifier.EvaluatedReading(edit, listOf(corrected))),
            ).single()
            val merged = KanaTypoCandidateMerger.mergeWithOriginal(listOf(source), listOf(result.candidate))
            val expected = listOf(original, surface)
            assertEquals(input, if (promote) expected.reversed() else expected, merged.map { it.commitText })
        }

        check(
            "しゅうまつはりょこうにいけよてい", "週末は旅行に池予定", 23434,
            "しゅうまつはりょこうにいくよてい", "週末は旅行に行く予定", 18921,
            0.90486693f, 0.014909281f, promote = true,
        )
        check(
            "すりっぱひなど", "スリッパ費など", 12870,
            "すりっぱなど", "スリッパなど", 8924,
            0.469f, 0.108f, promote = true, branch = true,
        )
        check(
            "もっていかくべきか", "持ってい書くべきか", 16347,
            "もっていくべきか", "持っていくべきか", 10319,
            0.985f, 0.009f, promote = true, mask = 3L shl 4,
        )
        check(
            "ぼうふううけいほうが", "暴風雨警報が", 14910,
            "ぼうふうけいほうが", "暴風警報が", 9690,
            0.86890227f, 0.04780036f, promote = false, mask = 31,
        )
        check(
            "ぱすたやにいったんだ", "パスタ屋に行ったんだ", 16707,
            "ぱすたにいったんだ", "パスタに行ったんだ", 12717,
            0.72909766f, 0.2287048f, promote = false, mask = 103, branch = true,
        )
        check(
            "しょかにかけてさきます", "初夏にかけて咲きます", 17743,
            "しょかにかけてきます", "初夏にかけてきます", 13458,
            0.9060342f, 0.064949125f, promote = false, mask = 987,
        )
        check(
            "きょうはひまだ", "今日は暇だ", 12002,
            "きょうはまだ", "今日はまだ", 7866,
            0.62770694f, 0.29783154f, promote = false, mask = 27, branch = true,
        )
        check(
            "げんきんでしか", "現金でしか", 10011,
            "げんきんですか", "現金ですか", 8113, 0.94281876f, 0.027167723f, promote = false,
        )
        check(
            "ながのけんののすわ", "長野県のの諏訪", 17800,
            "ながのけんのすわ", "長野県の諏訪", 13088,
            0.85745835f, 0.11370831f, promote = true, containsName = true,
        )
        check(
            "かのじょはそのこととは", "彼女はそのこととは", 14658,
            "かのじょはそのことは", "彼女はそのことは", 11958,
            0.87209797f, 0.09827986f, promote = false,
        )
    }

    @Test
    fun aSecondSpellingCannotBypassProtectionOfTheSameReading() {
        val input = "あたらしいれいがいります"
        val original = cand("新しい例がいります", 15985, input, input.length)
        val reading = "あたらしいれいがあります"
        val edit = ReadingCandidate(
            reading = reading, confidence = 0.66691786f, maxKeepProbAtEdits = 0.11823735f,
            isPrimary = false, viaTwoAxis = false, viaBranch = true, editCount = 1,
        )
        val spellings = listOf(
            cand("新しい例があります", 11974, reading, reading.length),
            cand("新しいレイがあります", 12558, reading, reading.length),
        )
        val choices = ViterbiCorrectionVerifier.verifyAndSelect(
            input, input, listOf(original),
            listOf(ViterbiCorrectionVerifier.EvaluatedReading(edit, spellings)),
        )
        assertEquals(2, choices.size)
        assertTrue(choices.all { it.suggestionOnly })
        val merged = KanaTypoCandidateMerger.mergeWithOriginal(listOf(original), choices.map { it.candidate })
        assertEquals(listOf(original.string) + spellings.map { it.string }, merged.map { it.string })
    }

    @Test
    fun aConfidentTrailingRepairMustAccountForEveryTypedKana() {
        fun check(
            input: String, before: String, cost: Int, reading: String, after: String, newCost: Int,
            confidence: Float, keep: Float, auto: Boolean, lexicalMask: Long = 0,
            alternative: String? = null, literal: String? = null,
        ) {
            val original = cand(before, cost, input, input.length).copy(lexicalKanaDeletionMask = lexicalMask)
            val corrected = cand(after, newCost, reading, reading.length)
            val spellings = listOfNotNull(
                corrected, alternative?.let { cand(it, newCost + 1, reading, reading.length) },
            )
            val delta = reading.length - input.length
            val edit = ReadingCandidate(
                reading = reading, confidence = confidence, maxKeepProbAtEdits = keep,
                isPrimary = true, viaTwoAxis = false, viaBranch = false, editCount = 1,
                lengthDelta = delta, hasDeleteEdit = delta < 0, hasSwapEdit = delta == 0,
                touchesTrailingEdge = true,
            )
            fun merged(source: Candidate): List<String> {
                val verified = ViterbiCorrectionVerifier.verifyAndSelect(
                    input, input, listOf(source),
                    listOf(ViterbiCorrectionVerifier.EvaluatedReading(edit, spellings)),
                )
                return KanaTypoCandidateMerger.mergeWithOriginal(
                    listOf(source), verified.map { it.candidate },
                ).map { it.string }
            }
            val manual = listOfNotNull(before, after, alternative)
            assertEquals(input, if (auto) listOfNotNull(literal) + spellings.map { it.string } + before else manual, merged(original))
            assertEquals(input, manual, merged(original.copy(standaloneUnigramMatched = true)))
            assertEquals(input, manual, merged(original.copy(hasProperNounPerson = true)))
            if (auto && before.last() in '一'..'鿿') {
                // The identical proposed repair must not displace a completed compound.
                val bound = original.copy(lexicalKanaDeletionMask = lexicalMask or (1L shl before.lastIndex))
                assertEquals(input, manual, merged(bound))
            }
        }

        check(
            "おせんやせいつぶ", "汚染野生粒", 17048, "おせんやせいぶつ", "汚染や生物", 12430,
            0.95980966f, 0.008827747f, auto = true,
        )
        check(
            "これはめずらい", "これはめづらい", 15284, "これはめずらしい", "これは珍しい", 9022,
            0.9939101f, 0.0022649209f, auto = true,
        )
        check(
            "かみのげんりょうとて", "紙の原料と手", 14389,
            "かみのげんりょうとして", "紙の原料として", 11604,
            0.9868121f, 0.008216092f, auto = true,
        )
        check(
            "そんなかんじなんす", "そんな感じなんす", 14850,
            "そんなかんじなんです", "そんな感じなんです", 10585,
            0.9357955f, 0.011091961f, auto = false,
        )
        check(
            "まいにちたくん", "毎日たくん", 12962, "まいにちたくさん", "毎日たくさん", 8873,
            0.931f, 0.004f, auto = true, lexicalMask = 31L,
        )
        check(
            "しごとがおわたっ", "仕事顔わたっ", 15769, "しごとがおわった", "仕事が終わった", 10006,
            0.99201727f, 0.0036698584f, auto = true, lexicalMask = 59L,
        )
        // A literal kana ending can still be followed by another word.
        // Distinguish it from a re-segmented auxiliary and final particle.
        check(
            "あめがふってきたのでか", "雨が降ってきたのでか", 19517,
            "あめがふってきたのですか", "雨が降ってきたのですか", 15222,
            0.99706036f, 0.0022479398f, auto = false, lexicalMask = 12L,
            alternative = "雨が降って来たのですか",
        )
        check(
            "としょかんでか", "図書館デカ", 11461, "としょかんですか", "図書館ですか", 8063,
            0.958f, 0.0295f, auto = true, lexicalMask = 31L, literal = "図書館でか",
        )
        check(
            "つかってもいいでか", "使ってもいいデカ", 14200, "つかってもいいですか", "使ってもいいですか", 8400,
            0.958f, 0.0295f, auto = true,
        )
        check(
            "としょかんでか", "図書館でか", 11461, "としょかんですか", "図書館ですか", 8063,
            0.958f, 0.0295f, auto = false, lexicalMask = 7L,
        )
        check(
            "ないているこを", "泣いている子を", 12072, "ないていることを", "泣いていることを", 9240,
            0.954716f, 0.011426f, auto = false,
        )
        check(
            "しごとにたえうる", "仕事に耐えうる", 13739, "しごとにたえる", "仕事に耐える", 10906,
            0.9655536f, 0.01704248f, auto = false,
        )
    }

    @Test
    fun dictionaryBackedSecondaryStructuralEditsStayManualAcrossSpellingsWithoutBlockingRepairs() {
        val lexicon = object : LexicalEdgeScorer by LexicalEdgeScorer.NO_OP {
            override val isReady = true
            private val words = listOf("歴史家", "新聞", "部", "二十歳")
            override fun lookupId(surface: String) = words.indexOf(surface)
        }
        fun verifyAndRerank(
            input: String,
            originalSurface: String,
            originalCost: Int,
            correctedReading: String,
            correctedSpellings: List<Pair<String, Int>>,
            confidence: Float = 0.96f,
            lexicalMask: Long = 0L,
            interiorDelete: Boolean = false,
            withSwap: Boolean = false,
        ): Pair<List<ViterbiCorrectionVerifier.VerifiedCandidate>, List<String>> {
            val original = cand(originalSurface, originalCost, input, input.length).copy(
                lexicalKanaDeletionMask = lexicalMask,
            )
            val delta = correctedReading.length - input.length
            val edit = ReadingCandidate(
                reading = correctedReading,
                confidence = confidence,
                maxKeepProbAtEdits = 0.01f,
                isPrimary = true,
                viaTwoAxis = false,
                viaBranch = false,
                editCount = if (withSwap) 2 else 1,
                lengthDelta = delta,
                hasDeleteEdit = delta < 0,
                hasSwapEdit = withSwap || delta == 0,
                touchesTrailingEdge = !interiorDelete,
            )
            val converted = correctedSpellings.map { (surf, cost) ->
                cand(surf, cost, correctedReading, correctedReading.length)
            }
            val verified = ViterbiCorrectionVerifier.verifyAndSelect(
                input,
                input,
                listOf(original),
                listOf(ViterbiCorrectionVerifier.EvaluatedReading(edit, converted)),
                lexicalScorer = lexicon,
            )
            val pool = JointCandidatePoolBuilder.buildPool(input, listOf(original), verified)
            val lmScores = FloatArray(pool.size) { idx ->
                if (pool[idx].surface == originalSurface) -22.0f else -12.0f - idx * 0.05f
            }
            val fused = JointCandidateFusion.fuseAndRank(
                candidates = pool,
                lmScores = lmScores,
                rawInputLength = input.length,
            )!!.map { it.input.surface }
            return verified to fused
        }

        // With no repeated tap, removing a dictionary-backed word ending must
        // improve more than the cost saved by shortening the input.
        for ((mask, newCost, manual) in listOf(
            Triple(0b111L, 10300, true),
            Triple(0b011L, 10300, false),
            Triple(0b111L, 8000, false),
        )) {
            val (choices, order) = verifyAndRerank(
                "しんぶんぶはありません", "新聞部はありません", 14000,
                "しんぶんはありません", listOf("新聞はありません" to newCost),
                lexicalMask = mask, interiorDelete = true, withSwap = true,
            )
            assertEquals(manual, choices.single().protectLexicalEnding)
            if (manual) assertEquals("新聞部はありません", order.first())
        }

        val (single, ordered) = verifyAndRerank(
            "れきしかのさんぽ", "歴史家の散歩", 13453,
            "れきしのさんぽ", listOf("歴史の散歩" to 10282),
            confidence = 0.89f, lexicalMask = 0b110111, interiorDelete = true,
        )
        assertTrue(single.single().protectLexicalEnding)
        assertEquals("歴史家の散歩", ordered.first())

        // The lexical mask includes productive suffixes. Their presence
        // alone is not evidence that a newly combined noun is attested.
        val (unattested, _) = verifyAndRerank(
            "はたちかのたいさく", "二十歳化の対策", 15100,
            "はたちのたいさく", listOf("二十歳の対策" to 11543),
            lexicalMask = 0b1101111, interiorDelete = true,
        )
        assertFalse(unattested.single().protectLexicalEnding)

        // A lexical deletion that already loses to the incumbent must not
        // relax the naturalness gate for unrelated competing spellings.
        val raw = "れきしかのさんぽ"
        val base = listOf(
            cand("歴史家の散歩", 13753, raw, raw.length),
            cand("歴史科の散歩", 14823, raw, raw.length),
        )
        val pool = JointCandidatePoolBuilder.buildPool(raw, base, single)
        val scores = FloatArray(pool.size) { idx ->
            when (pool[idx].surface) {
                "歴史家の散歩" -> -14.93f
                "歴史の散歩" -> -13.95f
                else -> -23.61f
            }
        }
        val result = JointCandidateFusion.fuseAndRankWithPruning(pool, scores)!!
        assertEquals("歴史家の散歩", result.ranked.first().input.surface)
        assertTrue("歴史科の散歩" in result.prunedSurfaces)
        assertTrue(result.ranked.any { it.input.surface == "歴史の散歩" })

        // Case-marked noun (`名詞＋格助詞`) stays protected across all spellings in either order.
        for (spellings in listOf(
            listOf("泣いていることを" to 9240, "泣いている事を" to 9300),
            listOf("泣いている事を" to 9240, "泣いていることを" to 9300),
        )) {
            val (verified, fused) = verifyAndRerank(
                "ないているこを", "泣いている子を", 12072,
                "ないていることを", spellings,
            )
            assertEquals(2, verified.size)
            assertTrue(verified.all { it.suggestionOnly })
            assertEquals("泣いている子を", fused.first())
        }

        // Dictionary-backed kanji stem replaced by kana and internal lexical deletion stay protected.
        val (stemV, stemFused) = verifyAndRerank(
            "よいけっかがでる", "良い結果が出る", 10400,
            "よいけっかができる", listOf("良い結果ができる" to 8200, "良い結果が出来る" to 8900),
            lexicalMask = 0b1101111L,
        )
        assertTrue(stemV.all { it.suggestionOnly })
        assertEquals("良い結果が出る", stemFused.first())

        val (delV, delFused) = verifyAndRerank(
            "しごとにたえうる", "仕事に耐えうる", 13739,
            "しごとにたえる", listOf("仕事に耐える" to 10906),
            lexicalMask = 0b1111011L,
        )
        assertTrue(delV.single().suggestionOnly)
        assertEquals("仕事に耐えうる", delFused.first())

        // Secondary typo candidates without intact lexical backing remain promotable by reranking.
        val (clauseV, clauseFused) = verifyAndRerank(
            "あめがふってきたのでか", "雨が降ってきたのでか", 19517,
            "あめがふってきたのですか", listOf("雨が降ってきたのですか" to 15222, "雨が降って来たのですか" to 15223),
            confidence = 0.997f, lexicalMask = 12L,
        )
        assertTrue(clauseV.none { it.suggestionOnly })
        assertEquals("雨が降ってきたのですか", clauseFused.first())

        val (inflectionV, inflectionFused) = verifyAndRerank(
            "きのうはむずかしかた", "昨日は難しかた", 18200,
            "きのうはむずかしかった", listOf("昨日は難しかった" to 10400),
            confidence = 0.94f, lexicalMask = 0b0011011L,
        )
        assertFalse(inflectionV.single().suggestionOnly)
        assertEquals("昨日は難しかった", inflectionFused.first())

        val (extraKanaV, extraKanaFused) = verifyAndRerank(
            "しりょうをかくにんしにます", "資料を確認しにます", 18200,
            "しりょうをかくにんします", listOf("資料を確認します" to 12400),
            confidence = 0.91f, lexicalMask = 0b110011011L,
        )
        assertFalse(extraKanaV.single().suggestionOnly)
        assertEquals("資料を確認します", extraKanaFused.first())
    }

    @Test
    fun singleEditsStaySelectableBehindPlausibleReadingsWithAndWithoutReranking() {
        fun checkRanking(
            original: Candidate,
            correction: Candidate,
            confidence: Float,
            keepProb: Float,
            scores: FloatArray,
            primary: Boolean = false,
            completing: Boolean = false,
            existing: Candidate? = null,
        ) {
            val input = requireNotNull(original.yomi).take(original.effectiveLength)
            val reading = requireNotNull(correction.yomi)
            val edit = ReadingCandidate(
                reading = reading,
                confidence = confidence,
                maxKeepProbAtEdits = keepProb,
                isPrimary = primary,
                viaTwoAxis = false,
                viaBranch = !primary,
                editCount = if (completing) 2 else 1,
                lengthDelta = reading.length - input.length,
                hasDeleteEdit = reading.length < input.length,
                touchesTrailingEdge = completing,
            )
            val verified = ViterbiCorrectionVerifier.verifyAndSelect(
                input, input, listOf(original),
                listOf(ViterbiCorrectionVerifier.EvaluatedReading(edit, listOf(correction))),
            )
            assertTrue(input, verified.single().suggestionOnly)
            val originals = listOfNotNull(original, existing)
            val expected = listOf(original.string, correction.string)
            val merged = KanaTypoCandidateMerger.mergeWithOriginal(originals, verified.map { it.candidate })
            assertEquals(input, expected, merged.map { it.string })
            if (existing != null) assertEquals(existing.copy(rankBeforeCorrection = 2), merged.last())

            val pool = JointCandidatePoolBuilder.buildPool(input, originals, verified)
            val ranked = JointCandidateFusion.fuseAndRank(pool, scores)!!
            assertEquals(input, expected, ranked.map { it.input.surface })
        }

        // Replay dictionary costs and model scores observed with the bundled models.
        checkRanking(
            cand("新しい例がいります", 15985, "あたらしいれいがいります", 12),
            cand("新しい例があります", 11974, "あたらしいれいがあります", 12),
            0.66691786f, 0.11823735f, floatArrayOf(-21.05f, -15.57f),
        )
        checkRanking(
            cand("阿相一郎", 13418, "ああいいちろう", 7),
            cand("愛一郎", 8568, "あいいちろう", 6),
            0.61553806f, 0.33795223f, floatArrayOf(-23.85f, -16.66f),
        )
        checkRanking(
            cand("時間が足りません", 11627, "じかんがたりません", 9),
            cand("時間がありません", 6845, "じかんがありません", 9),
            0.981672f, 0.00360829f, floatArrayOf(-20.08f, -13.71f), primary = true,
            existing = cand("時間がありません", 11798, "じかんがありません", 9, mask = ConversionCorrection.JAPANESE_FLICK),
        )
        // Punctuation is preserved by both readings and is outside the
        // inflection. Include the case where a second keystroke adds it.
        for (ending in listOf("。", "！", "？", "。」")) {
            checkRanking(
                cand("時間が足りません$ending", 11936, "じかんがたりません$ending", 9 + ending.length),
                cand("時間がありません$ending", 7154, "じかんがありません$ending", 9 + ending.length),
                0.9580547f, 0.00813173f, floatArrayOf(-20.08f, -13.71f), primary = true,
            )
            checkRanking(
                cand("新しい例がいります$ending", 16132, "あたらしいれいがいります$ending", 12 + ending.length),
                cand("新しい例があります$ending", 12121, "あたらしいれいがあります$ending", 12 + ending.length),
                0.5316745f, 0.09274549f, floatArrayOf(-21.05f, -15.57f),
            )
        }
        checkRanking(
            cand("時間が足ります", 11276, "じかんがたります", 7, mask = ConversionCorrection.TAIL_PREDICTION),
            cand("時間があります", 6381, "じかんがあります", 8),
            0.9144641f, 0.017042266f, floatArrayOf(-20.19f, -14.72f), primary = true, completing = true,
        )
        checkRanking(
            cand("時間が足りませ", 11627, "じかんがたりませ", 8),
            cand("時間がありません", 6845, "じかんがありません", 9),
            0.88104814f, 0.035228364f, floatArrayOf(-21.87f, -13.71f), primary = true, completing = true,
        )
    }

    @Test
    fun omittedSmallKanaKeepsShiteAheadOfShitaBeforeThePeriod() {
        val input = "しゆうせいして。"
        val original = cand("修正して。", 11049, "しゅうせいして。", input.length, mask = ConversionCorrection.OMISSION)
        val changed = cand(
            "修正した。", 13105, "しゅうせいした。", input.length,
            mask = ConversionCorrection.OMISSION or ConversionCorrection.JAPANESE_FLICK,
        )
        val pool = JointCandidatePoolBuilder.buildPool(input, listOf(original, changed))
        val ranked = JointCandidateFusion.fuseAndRank(pool, floatArrayOf(-24.35f, -17.36f))!!

        assertEquals(listOf(original, changed), ranked.map { it.input.candidate })
    }

    @Test
    fun omittedDakutenProtectsTheEndingEvenWhenAnotherStemCompetes() {
        val input = "かいせんして。"
        val original = cand("改善して。", 10654, "かいぜんして。", input.length, mask = ConversionCorrection.OMISSION)
        val changed = cand(
            "改善した。", 12710, "かいぜんした。", input.length,
            mask = ConversionCorrection.OMISSION or ConversionCorrection.JAPANESE_FLICK,
        )
        val other = cand("開戦した。", 13190, "かいせんした。", input.length, mask = ConversionCorrection.JAPANESE_FLICK)
        val pool = JointCandidatePoolBuilder.buildPool(input, listOf(original, changed, other))
        val ranked = JointCandidateFusion.fuseAndRank(pool, floatArrayOf(-24.50f, -17.31f, -17.83f))!!

        assertEquals(listOf(original, changed, other), ranked.map { it.input.candidate })
    }

    @Test
    fun omittedDakutenDoesNotJustifyChangingTheStemOrShiroEnding() {
        val input = "けんしつをしろ。"
        val original = cand("現実をしろ。", 14593, "げんじつをしろ。", input.length, mask = ConversionCorrection.OMISSION)
        val changed = cand(
            "現実を知る。", 17449, "げんじつをしる。", input.length,
            mask = ConversionCorrection.OMISSION or ConversionCorrection.JAPANESE_FLICK,
        )
        val stem = cand("建設をしろ。", 16677, "けんせつをしろ。", input.length, mask = ConversionCorrection.JAPANESE_FLICK)
        val pool = JointCandidatePoolBuilder.buildPool(input, listOf(original, changed, stem))
        val ranked = JointCandidateFusion.fuseAndRank(pool, floatArrayOf(-28.14f, -23.79f, -27.02f))!!
        assertEquals(original, ranked.first().input.candidate)
        assertEquals(setOf(original, changed, stem), ranked.map { it.input.candidate }.toSet())

        val strongerStem = JointCandidateFusion.fuseAndRank(pool, floatArrayOf(-28.14f, -23.79f, -25f))!!
        assertEquals(original, strongerStem.first().input.candidate)
    }

    @Test
    fun omissionGuardDistinguishesRewritesFromCompletionsAndStrongCorrections() {
        val input = "しゆうせいして"
        val original = cand("修正して", 8172, "しゅうせいして", input.length, mask = ConversionCorrection.OMISSION)
        val changed = cand("集計して", 11696, "しゅうけいして", input.length, mask = ConversionCorrection.JAPANESE_FLICK)
        val (base, flick) = JointCandidatePoolBuilder.buildPool(input, listOf(original, changed))
        val neural = flick.copy(
            candidate = changed.copy(correctionMask = ConversionCorrection.NONE),
            sourceBucket = CandidatePoolBucket.LAYER_B_NEURAL,
        )
        val prediction = cand(
            "修正している", 9000, "しゅうせいしている", input.length,
            mask = ConversionCorrection.OMISSION or ConversionCorrection.TAIL_PREDICTION,
        )
        val tail = JointCandidatePoolBuilder.buildPool(input, listOf(original, prediction)).last()
        val mixed = cand(
            "集計している", 10000, "しゅうけいしている", input.length,
            mask = ConversionCorrection.JAPANESE_FLICK or ConversionCorrection.TAIL_PREDICTION,
        )
        fun winner(other: RerankCandidateInput): String =
            JointCandidateFusion.fuseAndRank(
                listOf(base, other), floatArrayOf(-18f, -12f), hasExternalContext = true,
            )!!.first().input.surface

        assertEquals("修正して", winner(flick))
        assertEquals("修正して", winner(neural))
        assertEquals("修正して", winner(JointCandidatePoolBuilder.buildPool(input, listOf(original, mixed)).last()))
        assertEquals("修正している", winner(tail))
        assertEquals("集計して", winner(neural.copy(viterbiCost = base.viterbiCost - 1600)))
    }

    @Test
    fun cheaperNeuralDuplicateDoesNotHideOmissionOnlyRouteOrPinAnotherCorrection() {
        val input = "しふんをみて。"
        val original = cand("自分を見て。", 13295, "じぶんをみて。", input.length, mask = ConversionCorrection.OMISSION)
        val changed = cand(
            "自分を見た。", 16763, "じぶんをみた。", input.length,
            mask = ConversionCorrection.OMISSION or ConversionCorrection.JAPANESE_FLICK,
        )
        val (base, flick) = JointCandidatePoolBuilder.buildPool(input, listOf(original, changed))
        val duplicate = base.copy(
            sourceBucket = CandidatePoolBucket.LAYER_B_NEURAL,
            viterbiCost = base.viterbiCost - 100,
            alternateHypotheses = listOf(base),
        )
        val pinned = base.copy(surface = "登録語", isUserOrLearnedExact = true)
        val ranked = JointCandidateFusion.fuseAndRank(
            listOf(pinned, duplicate, flick), floatArrayOf(-40f, -25.13f, -19.37f),
        )!!
        assertEquals(listOf("登録語", "自分を見て。", "自分を見た。"), ranked.map { it.input.surface })
    }

    @Test
    fun flickAlreadyFirstInDictionaryStillCompetesWithTheTypedInflection() {
        val input = "しふんてして。"
        val original = cand("自分でして。", 16151, "じぶんでして。", input.length, mask = ConversionCorrection.OMISSION)
        val mask = ConversionCorrection.OMISSION or ConversionCorrection.JAPANESE_FLICK
        val past = cand("自分でした。", 15365, "じぶんでした。", input.length, mask = mask)
        val other = cand("自分として。", 13997, "じぶんとして。", input.length, mask = mask)
        val pool = JointCandidatePoolBuilder.buildPool(input, listOf(other, past, original))
        val ranked = JointCandidateFusion.fuseAndRank(pool, floatArrayOf(-24.10f, -18.23f, -26.66f))!!
        assertEquals(original, ranked.first().input.candidate)
        assertEquals(3, ranked.size)

        val withoutSpatialHint = JointCandidateFusion.fuseAndRank(pool.drop(1), floatArrayOf(-18.23f, -26.66f))!!
        assertEquals(original, withoutSpatialHint.first().input.candidate)

        val reversed = JointCandidateFusion.fuseAndRank(pool.takeLast(2).reversed(), floatArrayOf(-26.66f, -18.23f))!!
        assertEquals(original, reversed.first().input.candidate)
    }

    @Test
    fun fullyTypedKanaResistsTheSameRewriteWithAndWithoutDiagonalFlicks() {
        val input = "じぶんでして。"
        val original = cand("自分でして。", 12351, input, input.length)
        val mask = ConversionCorrection.JAPANESE_FLICK
        val past = cand("自分でした。", 12640, "じぶんでした。", input.length, mask = mask)
        val other = cand("自分として。", 12247, "じぶんとして。", input.length, mask = mask)
        val pool = JointCandidatePoolBuilder.buildPool(input, listOf(other, original, past))
        val scores = floatArrayOf(-24.10f, -26.66f, -18.23f)
        assertEquals(original, JointCandidateFusion.fuseAndRank(pool, scores)!!.first().input.candidate)
        val plain = JointCandidateFusion.fuseAndRank(pool.drop(1), scores.copyOfRange(1, 3))!!
        assertEquals(listOf(original, past), plain.map { it.input.candidate })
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
    fun poolBuilderBalancesCleanAndDiverseOmissionCandidatesWhenIncumbentIsClean() {
        val layerA = listOf(
            cand("ダイスで", 8257, "だいすで", 4, mask = ConversionCorrection.NONE),
            cand("第ずで", 8807, "だいずで", 4, mask = ConversionCorrection.OMISSION),
            cand("第ずデ", 8807, "だいずで", 4, mask = ConversionCorrection.OMISSION),
            cand("第ず出", 8845, "だいずで", 4, mask = ConversionCorrection.OMISSION),
            cand("大豆で", 9264, "だいずで", 4, mask = ConversionCorrection.OMISSION),
            cand("台子で", 9924, "だいすで", 4, mask = ConversionCorrection.NONE),
            cand("大素手", 10111, "だいすで", 4, mask = ConversionCorrection.NONE),
        )
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = "だいすで",
            layerACandidates = layerA,
            maxPoolSize = 5,
        )
        assertEquals(5, pool.size)
        val cleanCount = pool.count { it.candidate.correctionMask == ConversionCorrection.NONE }
        assertEquals(
            "Expected 3 clean exact-reading candidates in K=5 pool, got ${pool.map { it.surface }}",
            3,
            cleanCount,
        )
        assertEquals(
            listOf("ダイスで", "第ずで", "大豆で", "台子で", "大素手"),
            pool.map { it.surface },
        )

        // When 1 Layer B neural correction slot is reserved inside K=5, the base-candidate quota
        // shrinks to 4 slots and must STILL preserve all 3 clean exact-reading candidates
        // (`ダイスで`, `台子で`, `大素手`) alongside the reserved correction.
        val layerBCand = cand("題数で", 8500, "だいすうで", 4, mask = ConversionCorrection.NONE)
        val rc = ReadingCandidate(
            reading = "だいすうで",
            confidence = 0.85f,
            maxKeepProbAtEdits = 0.15f,
            editCount = 1,
            isPrimary = true,
            viaTwoAxis = false,
            viaBranch = false,
        )
        val verified = listOf(
            ViterbiCorrectionVerifier.VerifiedCandidate(
                candidate = layerBCand,
                readingCandidate = rc,
                viterbiScore = 8500,
                costImprovement = 400,
                combinedRankScore = 8500,
            ),
        )
        val poolWithLayerB = JointCandidatePoolBuilder.buildPool(
            rawInput = "だいすで",
            layerACandidates = layerA,
            layerBVerified = verified,
            maxPoolSize = 5,
        )
        assertEquals(5, poolWithLayerB.size)
        val cleanWithLayerB = poolWithLayerB.filter {
            it.sourceBucket == CandidatePoolBucket.LAYER_A_BASE &&
                it.candidate.correctionMask == ConversionCorrection.NONE
        }
        assertEquals(
            "Expected 3 clean Layer A candidates preserved even with 1 reserved Layer B slot, got ${poolWithLayerB.map { it.surface }}",
            3,
            cleanWithLayerB.size,
        )
        assertEquals(
            listOf("ダイスで", "台子で", "大素手"),
            cleanWithLayerB.map { it.surface },
        )
        org.junit.Assert.assertTrue(
            "Reserved Layer B correction must still be present in K=5 pool",
            poolWithLayerB.any { it.surface == "題数で" && it.sourceBucket == CandidatePoolBucket.LAYER_B_NEURAL },
        )

        // When Layer B's candidate duplicates an already-admitted Layer A surface (`第ずで`),
        // it must not waste a reserved slot and evict diverse omission rescue `大豆で` in favor
        // of duplicate-stem `第ずデ`.
        val dupLayerBCand = cand("第ずで", 8700, "だいずで", 4, mask = ConversionCorrection.OMISSION)
        val dupVerified = listOf(
            ViterbiCorrectionVerifier.VerifiedCandidate(
                candidate = dupLayerBCand,
                readingCandidate = rc.copy(reading = "だいずで"),
                viterbiScore = 8700,
                costImprovement = 107,
                combinedRankScore = 8700,
            ),
        )
        val poolWithDupLayerB = JointCandidatePoolBuilder.buildPool(
            rawInput = "だいすで",
            layerACandidates = layerA,
            layerBVerified = dupVerified,
            maxPoolSize = 5,
        )
        assertEquals(5, poolWithDupLayerB.size)
        assertEquals(
            "Duplicate Layer B surface must not evict diverse omission 大豆で",
            listOf("ダイスで", "第ずで", "大豆で", "台子で", "大素手"),
            poolWithDupLayerB.map { it.surface },
        )
    }

    @Test
    fun duplicateLayerBVerifiedScoreStillMergesWhenPoolIsAlreadyFull() {
        // When maxPoolSize=3 is already filled by Layer A candidates (`こんちは` -> `根治は`,
        // `こんちは`, `こんにちは`(12500)), a duplicate Layer B verified candidate for `こんにちは`
        // with a lower verified Viterbi cost (6413) must still merge its improved score instead
        // of being skipped by an early full-pool break.
        val layerA = listOf(
            cand("根治は", 7500, "こんちは", 4, mask = ConversionCorrection.NONE),
            cand("こんちは", 8200, "こんちは", 4, mask = ConversionCorrection.NONE),
            cand("こんにちは", 12500, "こんにちは", 5, mask = ConversionCorrection.JAPANESE_FLICK),
        )
        val layerBCand = cand("こんにちは", 4613, "こんにちは", 5, mask = ConversionCorrection.NONE)
        val rc = ReadingCandidate(
            reading = "こんにちは",
            confidence = 0.92f,
            maxKeepProbAtEdits = 0.08f,
            editCount = 1,
            isPrimary = true,
            viaTwoAxis = false,
            viaBranch = false,
        )
        val verified = listOf(
            ViterbiCorrectionVerifier.VerifiedCandidate(
                candidate = layerBCand,
                readingCandidate = rc,
                viterbiScore = 4613,
                costImprovement = 2887,
                combinedRankScore = 4613,
            ),
        )
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = "こんちは",
            layerACandidates = layerA,
            layerBVerified = verified,
            maxPoolSize = 3,
        )
        assertEquals(3, pool.size)
        val konnichiwa = pool.first { it.surface == "こんにちは" }
        assertEquals(
            "Verified Layer B cost (6413) must replace higher Layer A cost (12500) even when pool is full",
            6413,
            konnichiwa.viterbiCost,
        )
        val fused = JointCandidateFusion.fuseAndRank(
            candidates = pool,
            lmScores = floatArrayOf(-15.5f, -14.0f, -7.0f),
            hasExternalContext = false,
            rawInputLength = 4,
        )!!
        assertEquals("こんにちは", fused.first().input.surface)
    }

    @Test
    fun duplicateLayerBVerifiedMergePreservesCleanIncumbentProvenance() {
        // Input `からい`: Layer A Rank #1 is clean exact-reading `辛い` (`からい`, mask=0).
        // When Layer B also produces `辛い` from rewritten reading `つらい` with a lower calibrated
        // Viterbi cost, merging must preserve `辛い`'s CLEAN exact-reading provenance so
        // JointCandidateFusion keeps `incumbentIsClean == true` and does not let a flick-typo
        // challenger (`軽い`) hijack Rank #1.
        val layerA = listOf(
            cand("辛い", 7000, "からい", 3, mask = ConversionCorrection.NONE),
            cand("からい", 7600, "からい", 3, mask = ConversionCorrection.NONE),
            cand("軽い", 7100, "かるい", 3, mask = ConversionCorrection.JAPANESE_FLICK),
        )
        val layerBCand = cand("辛い", 4800, "つらい", 3, mask = ConversionCorrection.NONE)
        val rc = ReadingCandidate(
            reading = "つらい",
            confidence = 0.90f,
            maxKeepProbAtEdits = 0.10f,
            editCount = 1,
            isPrimary = true,
            viaTwoAxis = false,
            viaBranch = false,
        )
        val verified = listOf(
            ViterbiCorrectionVerifier.VerifiedCandidate(
                candidate = layerBCand,
                readingCandidate = rc,
                viterbiScore = 4800, // calibrated = 4800 + 1800 = 6600 < 7000
                costImprovement = 400,
                combinedRankScore = 4800,
            ),
        )
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = "からい",
            layerACandidates = layerA,
            layerBVerified = verified,
            maxPoolSize = 3,
        )
        assertEquals(3, pool.size)
        val tsurai = pool.first()
        assertEquals("辛い", tsurai.surface)
        assertEquals(
            "Clean exact-reading candidate must keep its own exact-reading Viterbi cost (7000), not graft Layer B's rewritten-reading cost",
            7000,
            tsurai.viterbiCost,
        )
        assertEquals(
            "Clean exact-reading incumbent must remain CLEAN after duplicate Layer B merge",
            JointCandidateFusion.EditChannel.CLEAN,
            JointCandidateFusion.classifyChannel(tsurai),
        )
        assertEquals("からい", tsurai.reading)

        // With `軽い` having a modest LM edge (+2.0 nats, far below cleanTypoNatGate=6.50),
        // `辛い` must remain Rank #1 instead of losing to flick-typo `軽い`.
        val fused = JointCandidateFusion.fuseAndRank(
            candidates = pool,
            lmScores = floatArrayOf(-10.0f, -11.5f, -8.0f),
            hasExternalContext = false,
            rawInputLength = 3,
        )!!
        assertEquals("辛い", fused.first().input.surface)

        // Input `あったかい` (with left context `お茶が`): `温かい` (vit=7850) vs `暖かい` (vit=7971).
        // When Layer B proposes `暖かい` from rewritten reading `あたたかい` with lower calibrated
        // Viterbi cost (7470), `暖かい` must keep its own exact-reading cost (7971) rather than
        // borrowing 7470 on the zero-edit CLEAN channel and overtaking `温かい`.
        val attakaiLayerA = listOf(
            cand("温かい", 7850, "あったかい", 5, mask = ConversionCorrection.NONE),
            cand("暖かい", 7971, "あったかい", 5, mask = ConversionCorrection.NONE),
            cand("あったかい", 8400, "あったかい", 5, mask = ConversionCorrection.NONE),
        )
        val atatakaiLayerB = listOf(
            ViterbiCorrectionVerifier.VerifiedCandidate(
                candidate = cand("暖かい", 5670, "あたたかい", 5, mask = ConversionCorrection.NONE),
                readingCandidate = rc.copy(reading = "あたたかい"),
                viterbiScore = 5670, // calibrated = 5670 + 1800 = 7470 < 7971
                costImprovement = 380,
                combinedRankScore = 5670,
            ),
        )
        val attakaiPool = JointCandidatePoolBuilder.buildPool(
            rawInput = "あったかい",
            layerACandidates = attakaiLayerA,
            layerBVerified = atatakaiLayerB,
            maxPoolSize = 5,
        )
        val warmSun = attakaiPool.first { it.surface == "暖かい" }
        assertEquals(7971, warmSun.viterbiCost)
        assertEquals("あったかい", warmSun.reading)
        assertEquals(JointCandidateFusion.EditChannel.CLEAN, JointCandidateFusion.classifyChannel(warmSun))
        // With `温かい` and `暖かい` close in LM (`お茶が` favors `温かい` slightly), `温かい` stays #1.
        val attakaiFused = JointCandidateFusion.fuseAndRank(
            candidates = attakaiPool,
            lmScores = floatArrayOf(-9.0f, -9.05f, -10.5f),
            hasExternalContext = true,
            rawInputLength = 5,
        )!!
        assertEquals("温かい", attakaiFused.first().input.surface)

        // Input `あいた` (K=3): Layer B verified correction `すいた` -> `空いた` wins Rank #1
        // on its own against CLEAN incumbent `開いた`. Adding a high-cost CLEAN dictionary entry
        // for `空いた` must NOT discard the lower-cost Layer B route before scoring — both routes
        // must be evaluated under their own `(reading, viterbiCost, channel)` pair so `空いた`
        // remains Rank #1 in both conditions without duplicate surfaces in the output.
        val suitaLayerB = listOf(
            ViterbiCorrectionVerifier.VerifiedCandidate(
                candidate = cand("空いた", 4500, "すいた", 3, mask = ConversionCorrection.NONE),
                readingCandidate = rc.copy(reading = "すいた"),
                viterbiScore = 4500, // calibrated = 4500 + 1800 = 6300 (<= 6000 + 500)
                costImprovement = 500,
                combinedRankScore = 4500,
            ),
        )
        val aitaWithoutCleanSuita = listOf(
            cand("開いた", 6000, "あいた", 3, mask = ConversionCorrection.NONE),
            cand("あいた", 6800, "あいた", 3, mask = ConversionCorrection.NONE),
        )
        val aitaPoolWithout = JointCandidatePoolBuilder.buildPool(
            rawInput = "あいた",
            layerACandidates = aitaWithoutCleanSuita,
            layerBVerified = suitaLayerB,
            maxPoolSize = 3,
        )
        assertEquals(listOf("開いた", "あいた", "空いた"), aitaPoolWithout.map { it.surface })
        val aitaFusedWithout = JointCandidateFusion.fuseAndRank(
            candidates = aitaPoolWithout,
            lmScores = floatArrayOf(-15.0f, -16.0f, -7.5f),
            hasExternalContext = false,
            rawInputLength = 3,
        )!!
        assertEquals("空いた", aitaFusedWithout.first().input.surface)

        // Now add a high-cost CLEAN dictionary candidate `空いた` (vit=12000) to Layer A:
        val aitaWithHighCostCleanSuita = listOf(
            cand("開いた", 6000, "あいた", 3, mask = ConversionCorrection.NONE),
            cand("あいた", 6800, "あいた", 3, mask = ConversionCorrection.NONE),
            cand("空いた", 12000, "あいた", 3, mask = ConversionCorrection.NONE),
        )
        val aitaPoolWith = JointCandidatePoolBuilder.buildPool(
            rawInput = "あいた",
            layerACandidates = aitaWithHighCostCleanSuita,
            layerBVerified = suitaLayerB,
            maxPoolSize = 3,
        )
        assertEquals(listOf("開いた", "あいた", "空いた"), aitaPoolWith.map { it.surface })
        val aitaFusedWith = JointCandidateFusion.fuseAndRank(
            candidates = aitaPoolWith,
            lmScores = floatArrayOf(-15.0f, -16.0f, -7.5f),
            hasExternalContext = false,
            rawInputLength = 3,
        )!!
        assertEquals("空いた", aitaFusedWith.first().input.surface)
        assertEquals(
            "Output must not contain duplicate surfaces after multi-hypothesis scoring",
            aitaFusedWith.size,
            aitaFusedWith.map { it.input.surface }.distinct().size,
        )

        // Flick correction + PURE_OMISSION duplicate (`金額は` + `ぜんぶのこうけい` -> `全部の合計`):
        // Even if a FLICK route for `全部の合計` has slightly lower Viterbi cost than the
        // PURE_OMISSION route, buildPool must retain the PURE_OMISSION route in alternateHypotheses
        // because PURE_OMISSION is eligible under external context while FLICK is suppressed.
        val koukeiLayerA = listOf(
            cand("全部の光景", 8000, "ぜんぶのこうけい", 8, mask = ConversionCorrection.NONE),
            cand("全部の合計", 8400, "ぜんぶのごうけい", 8, mask = ConversionCorrection.JAPANESE_FLICK),
            cand("全部の合計", 8600, "ぜんぶのごうけい", 8, mask = ConversionCorrection.OMISSION),
            cand("全部の後継", 8900, "ぜんぶのこうけい", 8, mask = ConversionCorrection.NONE),
        )
        val koukeiPool = JointCandidatePoolBuilder.buildPool(
            rawInput = "ぜんぶのこうけい",
            layerACandidates = koukeiLayerA,
            maxPoolSize = 5,
        )
        val goukeiEntry = koukeiPool.first { it.surface == "全部の合計" }
        org.junit.Assert.assertTrue(
            "PURE_OMISSION route must be retained alongside lower-cost FLICK route",
            goukeiEntry.alternateHypotheses.any {
                JointCandidateFusion.classifyChannel(it) == JointCandidateFusion.EditChannel.PURE_OMISSION
            },
        )
        val koukeiFused = JointCandidateFusion.fuseAndRank(
            candidates = koukeiPool,
            lmScores = floatArrayOf(-16.0f, -11.5f, -18.0f), // +4.5 nats (> omission floor 3.5, < flick gate 6.5)
            hasExternalContext = true,
            rawInputLength = 8,
        )!!
        assertEquals("全部の合計", koukeiFused.first().input.surface)

        // CLEAN route stored in alternateHypotheses must still participate in bestCleanLm so
        // another flick-typo candidate (`さすがに飽きたらしい`, +4.09 < +6.50 over CLEAN
        // `さすがに空いたらしい`) cannot bypass cleanTypoNatGate.
        val sasugaIncumbent = RerankCandidateInput(
            candidate = cand("さすがに開いたらしい", 9000, "さすがにあいたらしい", 10, mask = ConversionCorrection.NONE),
            surface = "さすがに開いたらしい",
            reading = "さすがにあいたらしい",
            viterbiCost = 9000,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val sasugaSuitaCleanAlt = RerankCandidateInput(
            candidate = cand("さすがに空いたらしい", 9300, "さすがにあいたらしい", 10, mask = ConversionCorrection.NONE),
            surface = "さすがに空いたらしい",
            reading = "さすがにあいたらしい",
            viterbiCost = 9300,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val sasugaSuitaFlickPrimary = RerankCandidateInput(
            candidate = cand("さすがに空いたらしい", 9100, "さすがにすいたらしい", 10, mask = ConversionCorrection.JAPANESE_FLICK),
            surface = "さすがに空いたらしい",
            reading = "さすがにすいたらしい",
            viterbiCost = 9100,
            typoChannelCost = 1.0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
            alternateHypotheses = listOf(sasugaSuitaCleanAlt),
        )
        val sasugaAkitaFlick = RerankCandidateInput(
            candidate = cand("さすがに飽きたらしい", 9200, "さすがにあきたらしい", 10, mask = ConversionCorrection.JAPANESE_FLICK),
            surface = "さすがに飽きたらしい",
            reading = "さすがにあきたらしい",
            viterbiCost = 9200,
            typoChannelCost = 1.0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val sasugaFused = JointCandidateFusion.fuseAndRank(
            candidates = listOf(sasugaIncumbent, sasugaSuitaFlickPrimary, sasugaAkitaFlick),
            lmScores = floatArrayOf(-20.0f, -13.0f, -8.91f), // Akita is +4.09 over Suita (< 6.50), +11.09 over Hiraita
            hasExternalContext = false,
            rawInputLength = 10,
        )!!
        assertEquals(
            "CLEAN alternate for さすがに空いたらしい must raise bestCleanLm and suppress さすがに飽きたらしい",
            "さすがに空いたらしい",
            sasugaFused.first().input.surface,
        )
    }

    @Test
    fun aSharedPhraseProvidesContextOnlyForAnEnclosedKanjiWord() {
        val reading = "わたしのなまえはさとうです"
        val first = "私の名前は砂糖です"
        val other = "私の名前は佐藤です"
        fun rank(
            input: String,
            a: String,
            b: String,
            type: Byte = CANDIDATE_TYPE_CONVERSION,
            lm: Float = -30.593f,
        ): List<String> {
            val pool = JointCandidatePoolBuilder.buildPool(
                input,
                listOf(cand(a, 17430, input, input.length, type), cand(b, 17713, input, input.length)),
            )
            return JointCandidateFusion.fuseAndRank(
                candidates = pool,
                lmScores = floatArrayOf(-31.784f, lm),
            )!!.map { it.input.surface }
        }

        // Live candidate costs and the bundled model scores measured on the host.
        assertEquals(listOf(other, first), rank(reading, first, other))
        assertEquals(first, rank(reading, first, other, CANDIDATE_TYPE_USER_DICTIONARY).first())
        assertEquals(first, rank(reading, first, other, lm = -31.1f).first())
        assertEquals("砂糖です", rank("さとうです", "砂糖です", "佐藤です").first())
        assertEquals("私の名前は砂糖", rank("わたしのなまえはさとう", "私の名前は砂糖", "私の名前は佐藤").first())
        assertEquals(first, rank(reading, first, "わたしの名前は佐藤です").first())
        assertEquals(first, rank(reading, first, "私の名前はさとうです").first())
        assertEquals(
            "私の名前は斎藤です",
            rank("わたしのなまえはさいとうです", "私の名前は斎藤です", "私の名前は斉藤です").first(),
        )
    }

    @Test
    fun watashiWaNakanoDesuResistsCrossBackendQ4KRoundingVariance() {
        // Real Layer A+Lex Viterbi costs for `わたしはなかのです`:
        // `私は中野です` (vit=13153) vs awkward splice `私は仲のです` (vit=15216, dVit=2.063).
        // CPU xsmall Q4_K_M gives `私は仲のです` +2.104 nats raw LM advantage, and Metal/Accelerate/
        // KleidiAI Q4_K rounding can nudge this by +/-0.05..0.15 nats. `私は中野です` must keep a
        // comfortable safety margin even under +0.15 nat perturbation (+2.25 nats raw LM).
        val nakano = RerankCandidateInput(
            cand("私は中野です", 13153, "わたしはなかのです", 9),
            "私は中野です",
            "わたしはなかのです",
            13153,
            0f,
            0,
            false,
            false,
        )
        val nakaNo = RerankCandidateInput(
            cand("私は仲のです", 15216, "わたしはなかのです", 9),
            "私は仲のです",
            "わたしはなかのです",
            15216,
            0f,
            0,
            false,
            false,
        )
        for (lmDelta in floatArrayOf(2.104f, 2.15f, 2.25f)) {
            val fused = JointCandidateFusion.fuseAndRank(
                candidates = listOf(nakano, nakaNo),
                lmScores = floatArrayOf(-27.576f, -27.576f + lmDelta),
                hasExternalContext = false,
                rawInputLength = 9,
            )!!
            assertEquals(
                "私は中野です must stay Rank #1 even under Q4_K rounding delta=+$lmDelta nats",
                "私は中野です",
                fused.first().input.surface,
            )
        }

        // Genuine semantic homophone below highViterbiDeltaThresholdUnits (`風邪薬がよく効きます`,
        // dVit=1.77 <= 1.80) must remain completely unaffected and still promote to Rank #1.
        val kikuWrong = RerankCandidateInput(
            cand("風邪薬が良く聞きます", 14000, "かぜぐすりがよくききます", 12),
            "風邪薬が良く聞きます",
            "かぜぐすりがよくききます",
            14000,
            0f,
            0,
            false,
            false,
        )
        val kikuRight = RerankCandidateInput(
            cand("風邪薬がよく効きます", 15770, "かぜぐすりがよくききます", 12),
            "風邪薬がよく効きます",
            "かぜぐすりがよくききます",
            15770,
            0f,
            0,
            false,
            false,
        )
        val fusedKiku = JointCandidateFusion.fuseAndRank(
            candidates = listOf(kikuWrong, kikuRight),
            lmScores = floatArrayOf(-33.47f, -30.85f),
            hasExternalContext = false,
            rawInputLength = 12,
        )!!
        assertEquals("風邪薬がよく効きます", fusedKiku.first().input.surface)
    }

    @Test
    fun strongViterbiLayerBRescuesKonchihaWhileKeepingOriginalInTop3() {
        // Real K=5 pool produced by KanaKanjiEngine + KanaTypoCorrector for `こんちは`:
        // Clean candidates include both awkward kanji (`根治は`, 9204) and colloquial hiragana
        // (`こんちは`, 9214), while verified Layer B `こんにちは` has calibrated Viterbi 6413 (-2791).
        val layerA = listOf(
            cand("根治は", 9204, "こんちは", 4, mask = 0),
            cand("こんちは", 9214, "こんちは", 4, mask = 0),
            cand("コンチは", 10133, "こんちは", 4, mask = 0),
            cand("コーチは", 11279, "こーちは", 4, mask = ConversionCorrection.JAPANESE_FLICK),
            cand("根地は", 11405, "こんちは", 4, mask = 0),
        )
        val verified = listOf(
            ViterbiCorrectionVerifier.VerifiedCandidate(
                candidate = cand("こんにちは", Int.MIN_VALUE, "こんにちは", 4, type = CANDIDATE_TYPE_KANA_TYPO_CORRECTION),
                readingCandidate = ReadingCandidate(
                    reading = "こんにちは",
                    confidence = 0.872f,
                    maxKeepProbAtEdits = 0.069f,
                    editCount = 1,
                    isPrimary = true,
                    viaTwoAxis = false,
                    viaBranch = false,
                    lengthDelta = 1,
                ),
                viterbiScore = 4613,
                costImprovement = 4591,
                combinedRankScore = 3305,
            )
        )
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = "こんちは",
            layerACandidates = layerA,
            layerBVerified = verified,
            maxPoolSize = 5,
        )
        assertEquals(listOf("根治は", "こんちは", "コンチは", "根地は", "こんにちは"), pool.map { it.surface })

        // Realistic Nazuna LM scores: `こんちは` is a plausible colloquial greeting (-8.5), so
        // `こんにちは` (-5.8) beats `bestCleanLm` by +2.7 nats (< 6.50), yet far beats `根治は` (-15.0).
        val fused = JointCandidateFusion.fuseAndRank(
            candidates = pool,
            lmScores = floatArrayOf(-15.0f, -8.5f, -13.5f, -12.0f, -5.8f),
            hasExternalContext = false,
            rawInputLength = 4,
        )
        assertNotNull(fused)
        assertEquals("こんにちは", fused!![0].input.surface)
        assertEquals(CANDIDATE_TYPE_KANA_TYPO_CORRECTION, fused[0].input.candidate.type)
        assertTrue(
            "Original colloquial reading こんちは must remain within Top-3 for reversibility, got ${fused.map { it.input.surface }}",
            fused.take(3).any { it.input.surface == "こんちは" },
        )
    }

    @Test
    fun layerBStrongViterbiGateStillBlocksHallucinationsAndCleanWords() {
        // 1. Even with huge Viterbi drop, a Layer B hallucination that loses (or barely ties) in LM
        //    against the best clean candidate must remain suppressed.
        val cleanIncumbent = RerankCandidateInput(
            candidate = cand("根治は", 9204, "こんちは", 4),
            surface = "根治は",
            reading = "こんちは",
            viterbiCost = 9204,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val cleanColloquial = RerankCandidateInput(
            candidate = cand("こんちは", 9214, "こんちは", 4),
            surface = "こんちは",
            reading = "こんちは",
            viterbiCost = 9214,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val lmWorseHallucination = RerankCandidateInput(
            candidate = cand("誤補正", Int.MIN_VALUE, "ごほせい", 4, type = CANDIDATE_TYPE_KANA_TYPO_CORRECTION),
            surface = "誤補正",
            reading = "ごほせい",
            viterbiCost = 6400,
            typoChannelCost = 0.75f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
            sourceBucket = CandidatePoolBucket.LAYER_B_NEURAL,
        )
        val fusedHallucination = JointCandidateFusion.fuseAndRank(
            candidates = listOf(cleanIncumbent, cleanColloquial, lmWorseHallucination),
            lmScores = floatArrayOf(-15.0f, -8.5f, -9.0f),
            hasExternalContext = false,
            rawInputLength = 4,
        )
        assertNotNull(fusedHallucination)
        assertEquals("こんちは", fusedHallucination!!.first().input.surface)
        assertTrue(
            "LM-inferior Layer B candidate must be suppressed",
            fusedHallucination.first { it.input.surface == "誤補正" }.finalScore <= -1000f,
        )

        // 2. Clean literal-hiragana word (`ありがとう`, low Viterbi cost) must not be hijacked by a
        //    Layer B candidate whose calibrated Viterbi cost does not strongly beat clean.
        val cleanArigatou = RerankCandidateInput(
            candidate = cand("ありがとう", 4600, "ありがとう", 5),
            surface = "ありがとう",
            reading = "ありがとう",
            viterbiCost = 4600,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = true,
        )
        val layerBOther = RerankCandidateInput(
            candidate = cand("有難う", Int.MIN_VALUE, "ありがとう", 5, type = CANDIDATE_TYPE_KANA_TYPO_CORRECTION),
            surface = "有難う",
            reading = "ありがとう",
            viterbiCost = 4100, // Only -500 (< 1500 threshold)
            typoChannelCost = 0.70f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
            sourceBucket = CandidatePoolBucket.LAYER_B_NEURAL,
        )
        val fusedArigatou = JointCandidateFusion.fuseAndRank(
            candidates = listOf(cleanArigatou, layerBOther),
            lmScores = floatArrayOf(-6.0f, -4.5f),
            hasExternalContext = false,
            rawInputLength = 5,
        )
        assertNotNull(fusedArigatou)
        assertEquals("ありがとう", fusedArigatou!!.first().input.surface)
    }

    @Test
    fun cleanViterbiWeightHasNoLengthCliffBetween4And5Chars() {
        // Real Viterbi delta for `おすすめ` (4352 vs 6048 = +1696) and `おすすめの` (5448 vs 7080 = +1632).
        // With the same LM advantage (+1.94 nats), 4-char and 5-char clean readings must not flip
        // behavior purely because `betaVit` jumped from 1.00 to 0.40 at rawInputLength == 5.
        val fourCharBase = RerankCandidateInput(cand("おすすめ", 4352, "おすすめ", 4), "おすすめ", "おすすめ", 4352, 0f, 0, false, false)
        val fourCharAlt = RerankCandidateInput(cand("お勧め", 6048, "おすすめ", 4), "お勧め", "おすすめ", 6048, 0f, 0, false, false)
        val fiveCharBase = RerankCandidateInput(cand("おすすめの", 5448, "おすすめの", 5), "おすすめの", "おすすめの", 5448, 0f, 0, false, false)
        val fiveCharAlt = RerankCandidateInput(cand("お勧めの", 7080, "おすすめの", 5), "お勧めの", "おすすめの", 7080, 0f, 0, false, false)

        val fused4 = JointCandidateFusion.fuseAndRank(
            candidates = listOf(fourCharBase, fourCharAlt),
            lmScores = floatArrayOf(-9.51f, -7.57f),
            hasExternalContext = false,
            rawInputLength = 4,
        )!!
        val fused5 = JointCandidateFusion.fuseAndRank(
            candidates = listOf(fiveCharBase, fiveCharAlt),
            lmScores = floatArrayOf(-9.51f, -7.57f),
            hasExternalContext = false,
            rawInputLength = 5,
        )!!

        // Both must apply `betaVitCleanSentence` (0.40) consistently instead of jumping from 1.00 -> 0.40.
        // Verify score continuity and identical promotion behavior across 4 vs 5 chars without pinning
        // a specific `standard`-style surface outcome (which is governed separately by notation guards).
        assertEquals(
            "Expected identical promotion outcome across 4 vs 5 chars",
            fused4.first().input.surface == "お勧め",
            fused5.first().input.surface == "お勧めの",
        )
        val gap4 = fused4.first { it.input.surface == "お勧め" }.finalScore -
            fused4.first { it.input.surface == "おすすめ" }.finalScore
        val gap5 = fused5.first { it.input.surface == "お勧めの" }.finalScore -
            fused5.first { it.input.surface == "おすすめの" }.finalScore
        assertTrue(
            "Expected 4-char clean input to use betaVitCleanSentence=0.40 (gap4=$gap4)",
            gap4 > 1.20f,
        )
        assertTrue(
            "Expected 5-char clean input to use betaVitCleanSentence=0.40 (gap5=$gap5)",
            gap5 > 1.20f,
        )
        assertTrue(
            "Expected continuous fused score gap across 4 vs 5 chars (gap4=$gap4, gap5=$gap5)",
            kotlin.math.abs(gap4 - gap5) < 0.10f,
        )
    }

    @Test
    fun standardStyleStabilizesStrongDictionarySpellingAgainstPartialKana() {
        // Dictionary costs and model scores observed in the clean sentence regression.
        val reading = "もうしわけありません"
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = reading,
            layerACandidates = listOf(
                cand("申し訳ありません", 7625, reading, reading.length),
                cand("申しわけありません", 10072, reading, reading.length),
            ),
        )
        fun top(style: String, hasContext: Boolean = false) = JointCandidateFusion.fuseAndRank(
            candidates = pool,
            lmScores = floatArrayOf(-17.003757f, -12.515904f),
            hasExternalContext = hasContext,
            rawInputLength = reading.length,
            style = style,
        )!!.first().input.surface

        assertEquals("申し訳ありません", top("standard"))
        assertEquals("申しわけありません", top("standard", hasContext = true))
        assertEquals("申しわけありません", top("kana"))
        assertEquals("申しわけありません", top("none"))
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
            "Distant kanji homophones beyond explicitStyleMaxViterbiDeltaUnits (+2000) must not trigger skip bypass.",
            JointCandidateFusion.hasExplicitStyleScriptPairInTopCandidates(distantKanjiCands, "formal", "さっき", limit = 5),
        )
    }

    @Test
    fun tokenBudgetedPoolAdmitsManyShortHomophonesWhileBoundingDisjointLongSentences() {
        // 1. Short 2-char homophones (`こうしょう`): 24 words fit comfortably inside INLINE_TRIE_CHAR_BUDGET=64.
        val homophones = listOf(
            "交渉", "校章", "高尚", "考証", "公称", "公証", "口承", "口証",
            "鉱床", "厚相", "工匠", "交涉", "高商", "高唱", "高翔", "好尚",
            "校商", "光章", "功賞", "公商", "咬傷", "哄笑", "工省", "康正",
        ).mapIndexed { idx, s -> cand(s, 3000 + idx * 100, yomi = "こうしょう", length = 5) }

        val shortPool = JointCandidatePoolBuilder.buildPool(
            rawInput = "こうしょう",
            layerACandidates = homophones,
            maxPoolSize = 24,
            maxTrieCharBudget = JointCandidatePoolBuilder.INLINE_TRIE_CHAR_BUDGET,
        )
        assertEquals(
            "All 24 short homophones should fit within 64-char inline trie budget",
            24,
            shortPool.size,
        )

        // 2. Shared-prefix sentences: common prefix is paid once so >= 12 variants enter within 64 chars.
        val sharedSentences = (1..20).map { i ->
            cand("私の名前は候補${'あ' + (i - 1)}です", 5000 + i * 50, yomi = "わたしのなまえはこうほです", length = 13)
        }
        val sharedPool = JointCandidatePoolBuilder.buildPool(
            rawInput = "わたしのなまえはこうほです",
            layerACandidates = sharedSentences,
            maxPoolSize = 20,
            maxTrieCharBudget = JointCandidatePoolBuilder.INLINE_TRIE_CHAR_BUDGET,
        )
        assertTrue(
            "Shared-prefix sentences should admit >= 12 candidates under inline trie budget, got ${sharedPool.size}",
            sharedPool.size >= 12,
        )

        // 3. Disjoint 12-char sentences: capped at MIN_GUARANTEED_POOL_SIZE (8) under 64-char budget,
        //    except a UserDict exact candidate which is never dropped by budget.
        val disjointLong = (1..16).map { i ->
            val lead = ('亜'.code + i * 7).toChar()
            cand("${lead}別の長い文章候補テスト${i}", 5000 + i * 50, yomi = "べつのながいぶんしょうてすと", length = 14)
        } + cand(
            "独自ユーザー辞書語彙登録",
            9999,
            yomi = "べつのながいぶんしょうてすと",
            length = 14,
            type = CANDIDATE_TYPE_USER_DICTIONARY,
        )
        val disjointPool = JointCandidatePoolBuilder.buildPool(
            rawInput = "べつのながいぶんしょうてすと",
            layerACandidates = disjointLong,
            maxPoolSize = 16,
            maxTrieCharBudget = JointCandidatePoolBuilder.INLINE_TRIE_CHAR_BUDGET,
        )
        assertEquals(
            "Disjoint 12-char sentences should stop at guaranteed 8 plus protected UserDict entry",
            JointCandidatePoolBuilder.MIN_GUARANTEED_POOL_SIZE + 1,
            disjointPool.size,
        )
        assertTrue(
            "Protected UserDict exact candidate must bypass trie char budget",
            disjointPool.any { it.surface == "独自ユーザー辞書語彙登録" },
        )

        // 4. Long shared-prefix sentence (> 64 chars) with small tail homophone diffs must NOT
        //    exhaust INLINE_TRIE_CHAR_BUDGET on Candidate 0's shared spine alone.
        val longSharedPrefix = "これは非常に長い共有接頭辞を持つ日本語の文章であって先頭から六十文字以上が完全に一致しており末尾の同音異義語だけがわずかに異なる検証用ケースの"
        assertTrue(longSharedPrefix.length > JointCandidatePoolBuilder.INLINE_TRIE_CHAR_BUDGET)
        val longSharedCands = listOf(
            "交渉", "校章", "高尚", "考証", "公称", "公証", "口承", "口証",
            "鉱床", "厚相", "工匠", "高商", "高唱", "高翔", "好尚", "光章",
        ).mapIndexed { idx, tail ->
            cand(longSharedPrefix + tail, 5000 + idx * 50, yomi = "ながいぶんしょうてすと", length = 60)
        }
        val longSharedPool = JointCandidatePoolBuilder.buildPool(
            rawInput = "ながいぶんしょうてすと",
            layerACandidates = longSharedCands,
            maxPoolSize = 16,
            maxTrieCharBudget = JointCandidatePoolBuilder.INLINE_TRIE_CHAR_BUDGET,
        )
        assertEquals(
            "Long shared-prefix variants with 2-char tail diffs should admit all 16 candidates",
            16,
            longSharedPool.size,
        )

        // 5. Admitting beamCandidates must be strictly additive and never evict Layer A rank #5..#8
        //    when maxTrieCharBudget is finite on disjoint long sentences.
        val beamExtras = listOf(
            cand("新ビーム候補アルファ一二三四", 5200, yomi = "べつのながいぶんしょうてすと", length = 14),
            cand("新ビーム候補ベータ一二三四五", 5300, yomi = "べつのながいぶんしょうてすと", length = 14),
            cand("新ビーム候補ガンマー一二三四", 5400, yomi = "べつのながいぶんしょうてすと", length = 14),
        )
        val disjointWithBeam = JointCandidatePoolBuilder.buildPool(
            rawInput = "べつのながいぶんしょうてすと",
            layerACandidates = disjointLong.take(16),
            beamCandidates = beamExtras,
            maxPoolSize = 16,
            maxTrieCharBudget = JointCandidatePoolBuilder.INLINE_TRIE_CHAR_BUDGET,
        )
        for (idx in 0 until JointCandidatePoolBuilder.MIN_GUARANTEED_POOL_SIZE) {
            val expectedSurface = disjointLong[idx].string
            assertTrue(
                "Layer A rank #${idx + 1} ('$expectedSurface') must not be evicted by beam candidates",
                disjointWithBeam.any { it.surface == expectedSurface },
            )
        }
        assertEquals(
            "All 3 beam candidates plus guaranteed 8 Layer A candidates must coexist",
            JointCandidatePoolBuilder.MIN_GUARANTEED_POOL_SIZE + beamExtras.size,
            disjointWithBeam.size,
        )
    }

    @Test
    fun adaptiveInlineTrieBudgetAndSingleKanjiSkeletonGuardWork() {
        assertEquals(64, JointCandidatePoolBuilder.inlineTrieCharBudgetFor(8))
        assertEquals(64, JointCandidatePoolBuilder.inlineTrieCharBudgetFor(18))
        assertEquals(96, JointCandidatePoolBuilder.inlineTrieCharBudgetFor(19))
        assertEquals(96, JointCandidatePoolBuilder.inlineTrieCharBudgetFor(32))
        assertEquals(128, JointCandidatePoolBuilder.inlineTrieCharBudgetFor(33))
        assertEquals(128, JointCandidatePoolBuilder.inlineTrieCharBudgetFor(72))

        // Standalone single-kanji equivalents fold identically.
        assertEquals(
            JointCandidatePoolBuilder.orthographySkeleton("すること"),
            JointCandidatePoolBuilder.orthographySkeleton("する事"),
        )
        assertEquals(
            JointCandidatePoolBuilder.orthographySkeleton("できるもの"),
            JointCandidatePoolBuilder.orthographySkeleton("できる物"),
        )
        assertEquals(
            JointCandidatePoolBuilder.orthographySkeleton("復讐するため"),
            JointCandidatePoolBuilder.orthographySkeleton("復讐する為"),
        )
        // Kanji compounds must NOT be mangled by single-kanji rules.
        assertTrue(JointCandidatePoolBuilder.orthographySkeleton("事実がある") != JointCandidatePoolBuilder.orthographySkeleton("こと実がある"))
        assertTrue(JointCandidatePoolBuilder.orthographySkeleton("物語を読む") != JointCandidatePoolBuilder.orthographySkeleton("もの語を読む"))
        assertTrue(JointCandidatePoolBuilder.orthographySkeleton("時間がない") != JointCandidatePoolBuilder.orthographySkeleton("とき間がない"))
        // Expanded multi-char orthography equivalences.
        assertEquals(
            JointCandidatePoolBuilder.orthographySkeleton("共に歩む"),
            JointCandidatePoolBuilder.orthographySkeleton("ともに歩む"),
        )
        assertEquals(
            JointCandidatePoolBuilder.orthographySkeleton("暫くお待ちください"),
            JointCandidatePoolBuilder.orthographySkeleton("しばらくお待ち下さい"),
        )
        assertEquals(
            JointCandidatePoolBuilder.orthographySkeleton("全ての項目"),
            JointCandidatePoolBuilder.orthographySkeleton("すべての項目"),
        )

        // Rank #1's close orthography twin stays admitted under maxPoolSize=12, while non-Rank-1 clones are deferred.
        val twinTestCands = listOf(
            cand("この案で進行致します。", 3000, yomi = "このあんでしんこういたします", length = 13),
            cand("この案で進行いたします。", 3400, yomi = "このあんでしんこういたします", length = 13),
            cand("この案で信仰いたします。", 3500, yomi = "このあんでしんこういたします", length = 13),
            cand("この案で信仰致します。", 3600, yomi = "このあんでしんこういたします", length = 13),
            cand("この案で深耕いたします。", 3700, yomi = "このあんでしんこういたします", length = 13),
            cand("この案で新興いたします。", 3800, yomi = "このあんでしんこういたします", length = 13),
            cand("この案で振興いたします。", 3900, yomi = "このあんでしんこういたします", length = 13),
            cand("この案で親交いたします。", 4000, yomi = "このあんでしんこういたします", length = 13),
            cand("この案で進攻いたします。", 4100, yomi = "このあんでしんこういたします", length = 13),
            cand("この案で進航いたします。", 4200, yomi = "このあんでしんこういたします", length = 13),
            cand("この案で震航いたします。", 4300, yomi = "このあんでしんこういたします", length = 13),
            cand("この案で心行いたします。", 4400, yomi = "このあんでしんこういたします", length = 13),
            cand("この案で真校いたします。", 4500, yomi = "このあんでしんこういたします", length = 13),
        )
        val twinPool = JointCandidatePoolBuilder.buildPool(
            rawInput = "このあんでしんこういたします",
            layerACandidates = twinTestCands,
            maxPoolSize = 12,
        )
        val twinSurfs = twinPool.map { it.surface }
        assertTrue("Rank #1 twin 'この案で進行いたします。' must stay in pool: $twinSurfs", "この案で進行いたします。" in twinSurfs)
        assertTrue("Non-Rank-1 clone 'この案で信仰致します。' must be deferred behind distinct hypotheses: $twinSurfs", "この案で信仰致します。" !in twinSurfs)
        assertTrue("Distinct hypothesis 'この案で真校いたします。' must enter pool: $twinSurfs", "この案で真校いたします。" in twinSurfs)
    }

    @Test
    fun beamDecoderForwardsExpectedRevisionForCooperativeCancellation() = runBlocking {
        val observedRevisions = ArrayList<Long>()
        val observedTimeouts = ArrayList<Long>()
        val observedRightContexts = ArrayList<String>()
        val scorer = object : ProseLmScorer {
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
                error("Revision-aware overload should be invoked by BunsetsuNazunaBeamDecoder")
            }

            override suspend fun scoreCandidates(
                leftContext: String,
                rightContext: String,
                rawInput: String,
                candidates: List<String>,
                style: String,
                timeoutMs: Long,
                expectedRevision: Long,
            ): ProseScoreResult {
                observedRevisions.add(expectedRevision)
                observedTimeouts.add(timeoutMs)
                observedRightContexts.add(rightContext)
                return ProseScoreResult(
                    scores = FloatArray(candidates.size) { -2.0f - it * 0.5f },
                    elapsedMs = 1.0,
                    timedOut = false,
                )
            }
        }
        val c0 = listOf(
            com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("機会を", "きかいを", 2000, 1, 1, 0, 0, emptySet(), false, false),
            com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("機械を", "きかいを", 2100, 1, 1, 0, 0, emptySet(), false, false),
            com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("奇怪を", "きかいを", 2200, 1, 1, 0, 0, emptySet(), false, false),
            com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("棋界を", "きかいを", 2300, 1, 1, 0, 0, emptySet(), false, false),
        )
        val c1 = listOf(
            com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("購入します", "こうにゅうします", 2000, 1, 1, 0, 0, emptySet(), false, false),
            com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("購入し増す", "こうにゅうします", 2500, 1, 1, 0, 0, emptySet(), false, false),
        )
        val lattice = com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice(
            length = 12,
            tailPredActive = false,
            chunks = listOf(c0, c1),
            bosCosts = intArrayOf(100, 100, 100, 100),
            eosCosts = intArrayOf(100, 100),
            boundaryCosts = arrayOf(IntArray(8) { 50 }),
        )

        val result = BunsetsuNazunaBeamDecoder.decode(
            scorer = scorer,
            lattice = lattice,
            leftContext = "工場で",
            rightContext = "。",
            rawInput = "きかいをこうにゅうします",
            expectedRevision = 42L,
        )
        assertFalse(result.timedOut)
        assertTrue(result.candidates.isNotEmpty())
        // The prefix has no right context. Both calls must keep revision cancellation
        // without imposing a minimum time budget on either step.
        assertEquals(listOf("", "。"), observedRightContexts)
        assertEquals(listOf(42L, 42L), observedRevisions)
        assertEquals(listOf(0L, 0L), observedTimeouts)

        observedTimeouts.clear()
        val bounded = BunsetsuNazunaBeamDecoder.decode(
            scorer = scorer,
            lattice = lattice,
            leftContext = "工場で",
            rightContext = "。",
            rawInput = "きかいをこうにゅうします",
            timeoutMs = 5_000L,
            expectedRevision = 43L,
        )
        assertFalse(bounded.timedOut)
        assertEquals(2, observedTimeouts.size)
        assertTrue(observedTimeouts.all { it in 1L..5_000L })
    }

    @Test
    fun precomputedReuseBlockedWhenRightContextTwoStageCanApproximateAndBeamSkipsExport() = runBlocking {
        // 1. In PROSE mode with non-empty rightContext and >= 12 precomputed surfaces, native
        //    two-stage right-context evaluation can assign approximate fallback scores to pruned
        //    leaves, so 1-anchor precomputed reuse must be disabled.
        val twelveSurfaces = (1..12).map { "候補$it" }.toSet()
        assertFalse(
            "Right-context PROSE with >= 12 precomputed surfaces must disable precomputed reuse",
            CandidateReranker.canSafelyReusePrecomputedScores(
                clippedLeft = "昨日の",
                clippedRight = "を提出しました",
                rawInput = "きかいをこうにゅうします",
                style = "standard",
                precomputedSurfaces = twelveSurfaces,
                candidateSurfaces = twelveSurfaces.toList(),
                isProseMode = true,
            ),
        )
        assertTrue(
            "Empty right context with >= 12 precomputed surfaces remains exact and reusable",
            CandidateReranker.canSafelyReusePrecomputedScores(
                clippedLeft = "昨日の",
                clippedRight = "",
                rawInput = "きかいをこうにゅうします",
                style = "standard",
                precomputedSurfaces = twelveSurfaces,
                candidateSurfaces = twelveSurfaces.toList(),
                isProseMode = true,
            ),
        )
        assertTrue(
            "Right context with < 12 precomputed surfaces remains exact and reusable",
            CandidateReranker.canSafelyReusePrecomputedScores(
                clippedLeft = "昨日の",
                clippedRight = "を提出しました",
                rawInput = "きかいをこうにゅうします",
                style = "standard",
                precomputedSurfaces = (1..11).map { "候補$it" }.toSet(),
                candidateSurfaces = (1..11).map { "候補$it" },
                isProseMode = true,
            ),
        )

        // 2. BunsetsuNazunaBeamDecoder must NOT export finalStepLmScores when rightContext is
        //    non-empty and the final chunk expands to >= 12 branches.
        val scorer = object : ProseLmScorer {
            override val isLoaded: Boolean = true
            override val isProseMode: Boolean = true
            override suspend fun scoreCandidates(
                leftContext: String,
                rightContext: String,
                rawInput: String,
                candidates: List<String>,
                style: String,
                timeoutMs: Long,
            ): ProseScoreResult = ProseScoreResult(
                scores = FloatArray(candidates.size) { -3.0f - it * 0.25f },
                elapsedMs = 1.0,
                timedOut = false,
            )
        }
        val c0 = listOf(
            com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("機会を", "きかいを", 2000, 1, 1, 0, 0, emptySet(), false, false),
            com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("機械を", "きかいを", 2100, 1, 1, 0, 0, emptySet(), false, false),
            com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("奇怪を", "きかいを", 2200, 1, 1, 0, 0, emptySet(), false, false),
        )
        val c1 = listOf(
            com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("購入します", "こうにゅうします", 2000, 1, 1, 0, 0, emptySet(), false, false),
            com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("購入し増す", "こうにゅうします", 2200, 1, 1, 0, 0, emptySet(), false, false),
            com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("公入します", "こうにゅうします", 2400, 1, 1, 0, 0, emptySet(), false, false),
            com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("購入し益す", "こうにゅうします", 2600, 1, 1, 0, 0, emptySet(), false, false),
        )
        val lattice12 = com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice(
            length = 12,
            tailPredActive = false,
            chunks = listOf(c0, c1),
            bosCosts = intArrayOf(100, 100, 100),
            eosCosts = intArrayOf(100, 100, 100, 100),
            boundaryCosts = arrayOf(IntArray(12) { 50 }),
        )
        val withRight = BunsetsuNazunaBeamDecoder.decode(
            scorer = scorer,
            lattice = lattice12,
            leftContext = "工場で",
            rightContext = "ので準備してください",
            rawInput = "きかいをこうにゅうします",
        )
        assertTrue(withRight.candidates.isNotEmpty())
        assertTrue(
            "Final step with 12 branches + rightContext must not export potentially approximate scores",
            withRight.finalStepLmScores.isEmpty(),
        )
        val withoutRight = BunsetsuNazunaBeamDecoder.decode(
            scorer = scorer,
            lattice = lattice12,
            leftContext = "工場で",
            rightContext = "",
            rawInput = "きかいをこうにゅうします",
        )
        assertEquals(12, withoutRight.finalStepLmScores.size)
    }
}

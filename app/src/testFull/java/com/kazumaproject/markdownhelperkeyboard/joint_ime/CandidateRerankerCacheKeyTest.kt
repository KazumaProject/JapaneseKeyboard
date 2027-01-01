package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CandidateRerankerCacheKeyTest {

    @Test
    fun mixedScriptInflectionsKeepTheFormalPromptInBothOrders() {
        val reading = "きる"
        val mixed = Candidate("切る", 1, 2u, 5434, reading, leftId = 837, rightId = 837)
        val kana = Candidate("きる", 1, 2u, 6359, reading, leftId = 680, rightId = 680)
        for (pair in listOf(listOf(mixed, kana), listOf(kana, mixed))) {
            val pool = JointCandidatePoolBuilder.buildPool(reading, pair)
            assertEquals(2, pool.size)
            assertEquals(false, JointCandidateFusion.isContextualScriptPair(
                reading, pool[0], pool[1], JointCandidateFusion.Config(),
            ))
        }
    }

    @Test
    fun contextualHomophonesDoNotReuseScoresFromTheFormalPrompt() = runBlocking {
        val reading = "りっち"
        val kanji = Candidate("立地", 1, 3u, 5522, reading, leftId = 1851, rightId = 1851)
        val kana = Candidate("リッチ", 4, 3u, 6038, reading, leftId = 1931, rightId = 1931)
        val pool = JointCandidatePoolBuilder.buildPool(reading, listOf(kanji, kana))
        val unknown = JointCandidatePoolBuilder.buildPool(reading, listOf(kanji, kana.copy(rightId = null)))
        fun key(items: List<RerankCandidateInput>) =
            CandidateRerankerProvider.buildRerankCacheKey("贅沢で", "", reading, "formal", items)
        assertNotEquals(key(unknown), key(pool))

        val prompts = mutableListOf<String>()
        val scorer = object : ProseLmScorer {
            override val isLoaded = true
            override suspend fun scoreCandidates(
                leftContext: String,
                rightContext: String,
                rawInput: String,
                candidates: List<String>,
                style: String,
                timeoutMs: Long,
            ): ProseScoreResult {
                prompts.add(style)
                return ProseScoreResult(floatArrayOf(-9.420581f, -8.132861f), 0.0, false)
            }
        }
        val reranker = ProseBayesianCandidateReranker(scorer)
        val formalScores = mapOf("立地" to -11.901694f, "リッチ" to -11.848163f)
        suspend fun top(left: String, items: List<RerankCandidateInput>) = reranker.rerankWithPrecomputedScores(
            left, "", reading, "formal", items, formalScores,
        )!!.first().string

        assertEquals("立地", top("贅沢で", unknown))
        assertEquals("立地", top("", pool))
        assertEquals("リッチ", top("贅沢で", pool))
        assertEquals(listOf("standard"), prompts)
    }

    @Test
    fun formalComparisonPreservesLowerChoicesAndFallsBackOnTimeout() = runBlocking {
        val reading = "さっき"
        val pool = JointCandidatePoolBuilder.buildPool(reading, listOf(
            Candidate(reading, 1, 3u, 5617, reading, leftId = 1909, rightId = 1909),
            Candidate("殺気", 1, 3u, 7522, reading, leftId = 1851, rightId = 1851),
            Candidate("察機", 1, 3u, 10220, reading, leftId = 1841, rightId = 1973),
            Candidate("察器", 1, 3u, 10631, reading, leftId = 1841, rightId = 1961),
        ))
        var timeout = false
        val scorer = object : ProseLmScorer {
            override val isLoaded = true
            override suspend fun scoreCandidates(
                leftContext: String, rightContext: String, rawInput: String,
                candidates: List<String>, style: String, timeoutMs: Long,
            ): ProseScoreResult {
                assertEquals("standard", style)
                assertEquals(listOf("さっき", "殺気"), candidates)
                return ProseScoreResult(floatArrayOf(-9.729094f, -14.38218f), 0.0, timeout)
            }
        }
        val scores = mapOf(
            "さっき" to -13.002092f, "殺気" to -12.120524f,
            "察機" to -21.0124f, "察器" to -20.995611f,
        )
        val reranker = ProseBayesianCandidateReranker(scorer)
        suspend fun outcome() = reranker.rerankOutcomeWithPrecomputedScores(
            "ほんの", "", reading, "formal", pool, scores,
        )!!
        val compared = outcome()
        timeout = true
        val original = outcome()
        assertEquals(listOf("殺気", "さっき"), original.candidates.take(2).map { it.string })
        assertEquals(listOf("さっき", "殺気"), compared.candidates.take(2).map { it.string })
        assertEquals(4, compared.candidates.size)
        assertEquals(original.candidates.drop(2), compared.candidates.drop(2))
        assertEquals(original.prunedSurfaces, compared.prunedSurfaces)
    }

    @Test
    fun cacheKeyChangesWhenTypoChannelCostChanges() {
        val cleanA = RerankCandidateInput(
            candidate = Candidate(
                string = "候補A",
                type = 1,
                length = 3u,
                score = 3000,
                yomi = "こうほ",
            ),
            surface = "候補A",
            reading = "こうほ",
            viterbiCost = 3000,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
            sourceBucket = CandidatePoolBucket.LAYER_A_BASE,
        )
        val typoLow = RerankCandidateInput(
            candidate = Candidate(
                string = "候補B",
                type = 1,
                length = 3u,
                score = 3000,
                yomi = "こうぼ",
            ),
            surface = "候補B",
            reading = "こうぼ",
            viterbiCost = 3000,
            typoChannelCost = 0.25f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
            sourceBucket = CandidatePoolBucket.LAYER_B_NEURAL,
        )
        val typoHigh = typoLow.copy(typoChannelCost = 2.0f)

        val keyLow = CandidateRerankerProvider.buildRerankCacheKey(
            leftContext = "前の文",
            rightContext = "",
            rawInput = "こうほ",
            style = "standard",
            candidates = listOf(cleanA, typoLow),
        )
        val keyHigh = CandidateRerankerProvider.buildRerankCacheKey(
            leftContext = "前の文",
            rightContext = "",
            rawInput = "こうほ",
            style = "standard",
            candidates = listOf(cleanA, typoHigh),
        )
        assertNotEquals(keyLow, keyHigh)

        // -0.0f and +0.0f normalize to the same cache key.
        val keyPosZero = CandidateRerankerProvider.buildRerankCacheKey(
            leftContext = "",
            rightContext = "",
            rawInput = "こうほ",
            style = "standard",
            candidates = listOf(cleanA.copy(typoChannelCost = 0.0f)),
        )
        val keyNegZero = CandidateRerankerProvider.buildRerankCacheKey(
            leftContext = "",
            rightContext = "",
            rawInput = "こうほ",
            style = "standard",
            candidates = listOf(cleanA.copy(typoChannelCost = -0.0f)),
        )
        assertEquals(keyPosZero, keyNegZero)
    }

    @Test
    fun cacheKeyChangesWhenCandidateReadingChanges() {
        val openCandidate = RerankCandidateInput(
            candidate = Candidate(
                string = "開く",
                type = 1,
                length = 2u,
                score = 3000,
                yomi = "あく",
                correctionMask = com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection.JAPANESE_FLICK,
            ),
            surface = "開く",
            reading = "あく",
            viterbiCost = 3000,
            typoChannelCost = 0.75f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
            sourceBucket = CandidatePoolBucket.LAYER_A_BASE,
        )
        val sameReadingChallenger = RerankCandidateInput(
            candidate = Candidate(
                string = "空く",
                type = 1,
                length = 2u,
                score = 3000,
                yomi = "あく",
                correctionMask = com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection.JAPANESE_FLICK,
            ),
            surface = "空く",
            reading = "あく",
            viterbiCost = 3000,
            typoChannelCost = 0.75f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
            sourceBucket = CandidatePoolBucket.LAYER_A_BASE,
        )
        val differentReadingChallenger = sameReadingChallenger.copy(
            candidate = sameReadingChallenger.candidate.copy(yomi = "すく"),
            reading = "すく",
        )

        val keySame = CandidateRerankerProvider.buildRerankCacheKey(
            leftContext = "",
            rightContext = "",
            rawInput = "かく",
            style = "standard",
            candidates = listOf(openCandidate, sameReadingChallenger),
        )
        val keyDifferent = CandidateRerankerProvider.buildRerankCacheKey(
            leftContext = "",
            rightContext = "",
            rawInput = "かく",
            style = "standard",
            candidates = listOf(openCandidate, differentReadingChallenger),
        )
        assertNotEquals(keySame, keyDifferent)

        // Confirm JointCandidateFusion actually produces different Top-1 for the same LM scores
        // because sameReadingSwap gates cleanPromotionMarginNats/cleanMinLmAdvantageNats.
        val scores = floatArrayOf(-5.0f, -4.0f)
        val rankedSame = JointCandidateFusion.fuseAndRank(
            candidates = listOf(openCandidate, sameReadingChallenger),
            lmScores = scores,
            hasExternalContext = false,
            rawInputLength = 2,
        )
        val rankedDifferent = JointCandidateFusion.fuseAndRank(
            candidates = listOf(openCandidate, differentReadingChallenger),
            lmScores = scores,
            hasExternalContext = false,
            rawInputLength = 2,
        )
        assertEquals("開く", rankedSame?.firstOrNull()?.input?.surface)
        assertEquals("空く", rankedDifferent?.firstOrNull()?.input?.surface)

        // Adding a duplicate-surface alternate hypothesis must also invalidate the rerank cache key.
        val withAlternate = sameReadingChallenger.copy(
            alternateHypotheses = listOf(differentReadingChallenger.copy(sourceBucket = CandidatePoolBucket.LAYER_B_NEURAL)),
        )
        val keyWithAlt = CandidateRerankerProvider.buildRerankCacheKey(
            leftContext = "",
            rightContext = "",
            rawInput = "かく",
            style = "standard",
            candidates = listOf(openCandidate, withAlternate),
        )
        assertNotEquals(keySame, keyWithAlt)
        val suggestionOnly = withAlternate.copy(
            alternateHypotheses = listOf(withAlternate.alternateHypotheses.single().copy(suggestionOnly = true)),
        )
        assertNotEquals(
            keyWithAlt,
            CandidateRerankerProvider.buildRerankCacheKey("", "", "かく", "standard", listOf(openCandidate, suggestionOnly)),
        )

        // Cache hit must restore the EXACT winning hypothesis Candidate (yomi / type / mask),
        // not overwrite it with the primary candidate sharing the same surface (Suite D D2-033).
        val correctedPrimaryCand = Candidate(
            string = "住所を変更しました",
            type = 27,
            length = 12u,
            score = 9000,
            yomi = "しゅうしよをへんこうしました",
            correctionMask = ConversionCorrection.JAPANESE_FLICK,
        )
        val cleanAlternateCand = Candidate(
            string = "住所を変更しました",
            type = 1,
            length = 12u,
            score = 9200,
            yomi = "じゅうしょをへんこうしました",
            correctionMask = ConversionCorrection.NONE,
        )
        val otherCand = Candidate(
            string = "住所を返還しました",
            type = 1,
            length = 12u,
            score = 9500,
            yomi = "じゅうしょをへんかんしました",
            correctionMask = ConversionCorrection.NONE,
        )
        val poolWithAltWinner = listOf(
            RerankCandidateInput(
                candidate = correctedPrimaryCand,
                surface = correctedPrimaryCand.string,
                reading = correctedPrimaryCand.yomi!!,
                viterbiCost = correctedPrimaryCand.score,
                typoChannelCost = 1.0f,
                predictedExtraChars = 0,
                isUserOrLearnedExact = false,
                isStandaloneUnigram = false,
                sourceBucket = CandidatePoolBucket.LAYER_B_NEURAL,
                alternateHypotheses = listOf(
                    RerankCandidateInput(
                        candidate = cleanAlternateCand,
                        surface = cleanAlternateCand.string,
                        reading = cleanAlternateCand.yomi!!,
                        viterbiCost = cleanAlternateCand.score,
                        typoChannelCost = 0f,
                        predictedExtraChars = 0,
                        isUserOrLearnedExact = false,
                        isStandaloneUnigram = false,
                        sourceBucket = CandidatePoolBucket.LAYER_A_BASE,
                    ),
                ),
            ),
            RerankCandidateInput(
                candidate = otherCand,
                surface = otherCand.string,
                reading = otherCand.yomi!!,
                viterbiCost = otherCand.score,
                typoChannelCost = 0f,
                predictedExtraChars = 0,
                isUserOrLearnedExact = false,
                isStandaloneUnigram = false,
                sourceBucket = CandidatePoolBucket.LAYER_A_BASE,
            ),
        )
        val reranked = listOf(cleanAlternateCand, otherCand)
        val encoded = CandidateRerankerProvider.encodeRerankCacheSelection(reranked, poolWithAltWinner)
        val restored = CandidateRerankerProvider.resolveRerankCacheSelection(encoded, poolWithAltWinner)
        assertEquals(reranked, restored)
        assertEquals("じゅうしょをへんこうしました", restored?.first()?.yomi)
        assertEquals(1.toByte(), restored?.first()?.type)
        assertEquals(ConversionCorrection.NONE, restored?.first()?.correctionMask)
    }
}

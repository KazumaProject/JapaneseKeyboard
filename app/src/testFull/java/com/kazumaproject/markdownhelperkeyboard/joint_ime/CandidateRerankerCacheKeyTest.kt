package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CandidateRerankerCacheKeyTest {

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
}

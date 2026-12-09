package com.kazumaproject.markdownhelperkeyboard.converter.candidate

import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidatePoolBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ExactInputCandidatePromotionPolicyTest {

    @Test
    fun promotesEveryConfiguredLiteralInput() {
        configuredInputs.forEach { input ->
            val candidates = listOf(
                candidate("変換候補"),
                candidate(input),
                candidate("別候補"),
            )

            val result = ExactInputCandidatePromotionPolicy.promote(input, candidates)

            assertEquals(input, result.first().string)
            assertEquals(candidates.toSet(), result.toSet())
        }
    }

    @Test
    fun promotesHiraganaHaiAheadOfKanjiCandidates() {
        val candidates = listOf(
            candidate("肺"),
            candidate("杯"),
            candidate("はい"),
            candidate("灰"),
        )

        val result = ExactInputCandidatePromotionPolicy.promote("はい", candidates)

        assertEquals(listOf("はい", "肺", "杯", "灰"), result.map { it.string })
    }

    @Test
    fun finalizeRerankedCandidatesKeepsHiraganaHaiFirstWhenRerankerPromotesKanji() {
        val rerankedByNazuna = listOf(
            candidate("肺"),
            candidate("ハイ"),
            candidate("配"),
            candidate("はい"),
        )
        val remainder = listOf(
            candidate("はい"),
            candidate("ハイ"),
            candidate("肺"),
            candidate("灰"),
        )

        val finalized = JointCandidatePoolBuilder.finalizeRerankedCandidates(
            reading = "はい",
            rerankedPool = rerankedByNazuna,
            originalCandidates = remainder,
        )

        assertEquals(listOf("はい", "肺", "ハイ", "配", "灰"), finalized.map { it.string })
    }

    @Test
    fun finalizeRerankedCandidatesRespectsLearnedCandidateAndMultiSegmentOptOut() {
        val learnedReranked = listOf(
            candidate("肺", CANDIDATE_TYPE_LEARNED_DICTIONARY),
            candidate("はい"),
            candidate("ハイ"),
        )
        val finalizedLearned = JointCandidatePoolBuilder.finalizeRerankedCandidates(
            reading = "はい",
            rerankedPool = learnedReranked,
            originalCandidates = learnedReranked,
        )
        assertEquals(listOf("肺", "はい", "ハイ"), finalizedLearned.map { it.string })

        val multiSegmentReranked = listOf(
            candidate("肺"),
            candidate("はい"),
            candidate("ハイ"),
        )
        val finalizedMultiSegment = JointCandidatePoolBuilder.finalizeRerankedCandidates(
            reading = "はい",
            rerankedPool = multiSegmentReranked,
            originalCandidates = multiSegmentReranked,
            applyExactInputPromotion = false,
        )
        assertEquals(listOf("肺", "はい", "ハイ"), finalizedMultiSegment.map { it.string })
    }

    @Test
    fun preservesUserDictionaryCandidatesAheadOfExactInput() {
        val directUserWord = candidate("拝", CANDIDATE_TYPE_USER_DICTIONARY)
        val mergedUserWord = Candidate(
            string = "拝",
            type = CANDIDATE_TYPE_CONVERSION,
            length = 2u,
            score = 0,
            dictionaryOrigins = setOf(CandidateDictionaryOrigin.USER_DICTIONARY),
        )
        val candidatesDirect = listOf(directUserWord, candidate("はい"), candidate("肺"))
        val candidatesMerged = listOf(mergedUserWord, candidate("はい"), candidate("肺"))

        assertEquals(
            listOf("拝", "はい", "肺"),
            ExactInputCandidatePromotionPolicy.promote("はい", candidatesDirect).map { it.string },
        )
        assertEquals(
            listOf("拝", "はい", "肺"),
            ExactInputCandidatePromotionPolicy.promote("はい", candidatesMerged).map { it.string },
        )

        val finalizedDirect = JointCandidatePoolBuilder.finalizeRerankedCandidates(
            reading = "はい",
            rerankedPool = listOf(directUserWord, candidate("肺"), candidate("はい")),
            originalCandidates = candidatesDirect,
        )
        assertEquals(listOf("拝", "はい", "肺"), finalizedDirect.map { it.string })

        val finalizedMerged = JointCandidatePoolBuilder.finalizeRerankedCandidates(
            reading = "はい",
            rerankedPool = listOf(mergedUserWord, candidate("肺"), candidate("はい")),
            originalCandidates = candidatesMerged,
        )
        assertEquals(listOf("拝", "はい", "肺"), finalizedMerged.map { it.string })
    }

    @Test
    fun finalizeRerankedCandidatesPreservesSavedCandidateOrderAndRightContextWinner() {
        // User saved "肺" at rank #1 ahead of "はい" before reranking.
        val savedOrderOriginal = listOf(
            candidate("肺"),
            candidate("はい"),
            candidate("ハイ"),
        )
        val finalizedSavedOrder = JointCandidatePoolBuilder.finalizeRerankedCandidates(
            reading = "はい",
            rerankedPool = savedOrderOriginal,
            originalCandidates = savedOrderOriginal,
        )
        assertEquals(listOf("肺", "はい", "ハイ"), finalizedSavedOrder.map { it.string })

        // Right context ("右の［はい］が痛い") strongly supports "肺": preserve reranked "肺" at #1.
        val originalWithoutOverride = listOf(
            candidate("はい"),
            candidate("ハイ"),
            candidate("肺"),
        )
        val rerankedWithRightContext = listOf(
            candidate("肺"),
            candidate("ハイ"),
            candidate("はい"),
        )
        val finalizedRightContext = JointCandidatePoolBuilder.finalizeRerankedCandidates(
            reading = "はい",
            rerankedPool = rerankedWithRightContext,
            originalCandidates = originalWithoutOverride,
            hasRightContext = true,
        )
        assertEquals(listOf("肺", "ハイ", "はい"), finalizedRightContext.map { it.string })
    }

    @Test
    fun finalizeRerankedCandidatesPreservesBigramBoostedCandidateAheadOfRerankedExactInput() {
        val hai = Candidate("はい", CANDIDATE_TYPE_KANA_LITERAL, 2u, score = 5281, yomi = "はい")
        val lung = Candidate("肺", CANDIDATE_TYPE_CONVERSION, 2u, score = 6142, yomi = "はい")
        val crawl = Candidate("這い", CANDIDATE_TYPE_CONVERSION, 2u, score = 7500, yomi = "はい")

        // Before Nazuna, bigram learning ("床を" -> "這い") promoted "這い" to #1.
        val bigramOrdered = listOf(crawl, hai, lung)
        // Nazuna reranked "はい" back to #1.
        val nazunaReranked = listOf(hai, lung, crawl)

        val finalized = JointCandidatePoolBuilder.finalizeRerankedCandidates(
            reading = "はい",
            rerankedPool = nazunaReranked,
            originalCandidates = bigramOrdered,
            bigramContextBonuses = mapOf("這い" to 5000),
        )
        assertEquals(listOf("這い", "はい", "肺"), finalized.map { it.string })
    }

    @Test
    fun keepsAllLearnedCandidatesAheadOfExactInput() {
        val candidates = listOf(
            candidate("通常候補"),
            candidate("学習2", CANDIDATE_TYPE_LEARNED_DICTIONARY),
            candidate("ふ"),
            candidate("学習1", CANDIDATE_TYPE_LEARNED_DICTIONARY),
            candidate("その他"),
        )

        val result = ExactInputCandidatePromotionPolicy.promote("ふ", candidates)

        assertEquals(
            listOf("学習2", "学習1", "ふ", "通常候補", "その他"),
            result.map { it.string },
        )
    }

    @Test
    fun learnedExactInputStaysInLearnedGroupWithoutDuplication() {
        val candidates = listOf(
            candidate("通常候補"),
            candidate("む", CANDIDATE_TYPE_LEARNED_DICTIONARY),
            candidate("別の学習", CANDIDATE_TYPE_LEARNED_DICTIONARY),
        )

        val result = ExactInputCandidatePromotionPolicy.promote("む", candidates)

        assertEquals(listOf("む", "別の学習", "通常候補"), result.map { it.string })
        assertEquals(1, result.count { it.string == "む" })
    }

    @Test
    fun segmentedAndFallbackOutputsNeedOnlyFinalStringEquality() {
        val candidates = listOf(
            candidate("過？"),
            candidate("か？"),
            candidate("可？"),
        )

        val result = ExactInputCandidatePromotionPolicy.promote("か？", candidates)

        assertEquals("か？", result.first().string)
    }

    @Test
    fun returnsOriginalListWhenInputIsNotConfigured() {
        val candidates = listOf(candidate("候補"), candidate("そのまま"))

        val result = ExactInputCandidatePromotionPolicy.promote("そのまま", candidates)

        assertSame(candidates, result)
    }

    @Test
    fun returnsOriginalListWhenExactCandidateIsMissing() {
        val candidates = listOf(candidate("無"), candidate("夢"))

        val result = ExactInputCandidatePromotionPolicy.promote("む", candidates)

        assertSame(candidates, result)
    }

    @Test
    fun returnsOriginalListWhenPriorityOrderIsAlreadySatisfied() {
        val candidates = listOf(
            candidate("学習", CANDIDATE_TYPE_LEARNED_DICTIONARY),
            candidate("ほ"),
            candidate("補"),
        )

        val result = ExactInputCandidatePromotionPolicy.promote("ほ", candidates)

        assertSame(candidates, result)
    }

    private fun candidate(
        string: String,
        type: Byte = 1,
    ): Candidate = Candidate(
        string = string,
        type = type,
        length = string.length.toUByte(),
        score = 0,
    )

    private companion object {
        val configuredInputs = listOf(
            "ての",
            "か？",
            "なにこれ？",
            "はい",
            "え",
            "き",
            "く",
            "け",
            "こ",
            "さ",
            "し",
            "せ",
            "そ",
            "た",
            "ち",
            "て",
            "ひ",
            "ふ",
            "ほ",
            "み",
            "む",
            "め",
            "ゆ",
            "り",
        )
    }
}

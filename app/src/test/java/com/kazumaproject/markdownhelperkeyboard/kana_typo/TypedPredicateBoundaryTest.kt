package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TypedPredicateBoundaryTest {
    private val input = "じかんがたりません"
    private val exact = Candidate(
        string = "時間が足りません", type = CANDIDATE_TYPE_CONVERSION, length = 9u,
        yomi = input, score = 11627, rightId = 45,
    )
    private val alternate = Candidate(
        string = "時間がありません", type = CANDIDATE_TYPE_CONVERSION, length = 9u,
        yomi = "じかんがありません", score = 11048, rightId = 45,
        correctionMask = ConversionCorrection.JAPANESE_FLICK,
    )

    @Test
    fun inflectionStopsAtTrailingPunctuationButDoesNotCrossAnInternalBoundary() {
        for (end in listOf("", "。", "。」", "！？")) {
            assertEquals(4, TypedPredicateBoundary.kanaEndingLength("足りません$end", 0))
        }
        assertEquals(0, TypedPredicateBoundary.kanaEndingLength("足。", 0))
        assertEquals(0, TypedPredicateBoundary.kanaEndingLength("足り、ます", 0))
    }

    @Test
    fun theTwoCompleteCandidatesTradePlacesWithoutRewritingScoresOrCommits() {
        val extra = exact.copy(string = input)
        val candidates = listOf(alternate, exact, extra)
        val result = TypedPredicateBoundary.preferLiteral(input, candidates, 3000)
        assertSame(exact, result[0])
        assertSame(alternate, result[1])
        assertSame(extra, result[2])
        assertSame(alternate, candidates[0])
        assertSame(candidates, TypedPredicateBoundary.preferLiteral(input, candidates, 0))
    }

    @Test
    fun rejectIneligiblePathsAndLargeScoreDifferences() {
        for (typed in listOf(
            exact.copy(score = alternate.score + 751), exact.copy(tailIncompleteSignal = true),
            exact.copy(isManualLearnedScore = true), exact.copy(rightId = null),
            exact.copy(rightId = 1), exact.copy(length = 8u),
            exact.copy(correctionMask = ConversionCorrection.OMISSION),
            exact.copy(hasProperNounPerson = true),
        )) {
            val pair = listOf(alternate, typed)
            assertSame(pair, TypedPredicateBoundary.preferLiteral(input, pair, 3000))
        }
        val unrelated = listOf(alternate.copy(yomi = "じかんはありません"), exact)
        assertSame(unrelated, TypedPredicateBoundary.preferLiteral(input, unrelated, 3000))
    }
}

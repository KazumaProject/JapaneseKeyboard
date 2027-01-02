package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InitialWordInsertionTest {
    private val input = "しきのきろく"
    private val original = Candidate(
        string = "四季の記録", type = CANDIDATE_TYPE_CONVERSION, length = input.length.toUByte(),
        score = 8100, yomi = input, lexicalKanaDeletionMask = 0b11011L,
    )
    private val insertion = ReadingCandidate(
        reading = "いしきのきろく", confidence = 0.97f, maxKeepProbAtEdits = 0.01f,
        isPrimary = true, viaTwoAxis = false, viaBranch = false, editCount = 1,
        lengthDelta = 1, hasLeadingBosAppend = true,
    )

    private fun verify(
        literal: Candidate = original,
        edit: ReadingCandidate = insertion,
        gain: Int = 900,
    ): ViterbiCorrectionVerifier.VerifiedCandidate {
        val alternative = Candidate(
            string = if (edit.hasLeadingBosAppend) "意識の記録" else "刺激の記録",
            type = CANDIDATE_TYPE_CONVERSION, length = edit.reading.length.toUByte(),
            score = literal.score - gain, yomi = edit.reading,
        )
        return ViterbiCorrectionVerifier.verifyAndSelect(
            input, input, listOf(literal),
            listOf(ViterbiCorrectionVerifier.EvaluatedReading(edit, listOf(alternative))),
        ).single()
    }

    @Test
    fun modestGainKeepsBothReadingsWithTheTypedWordFirst() {
        val result = verify()
        assertTrue(result.suggestionOnly)
        val ordered = KanaTypoCandidateMerger.mergeWithOriginal(listOf(original), listOf(result.candidate))
        assertEquals(listOf(input, insertion.reading), ordered.map { it.yomi })
    }

    @Test
    fun aLessCertainEditNeedsTheHealthyReadingMargin() {
        val internal = insertion.copy(
            reading = "しげきのきろく", confidence = 0.86f, hasLeadingBosAppend = false,
        )
        assertTrue(verify(edit = internal, gain = 1900).suggestionOnly)
        assertFalse(verify(edit = internal, gain = 3000).suggestionOnly)
    }

    @Test
    fun strongEvidenceOrABrokenOriginalStillAllowsRepair() {
        assertFalse(verify(gain = 3200).suggestionOnly)
        assertFalse(verify(original.copy(tailIncompleteSignal = true)).suggestionOnly)
        assertFalse(verify(original.copy(lexicalKanaDeletionMask = 0b11001L)).suggestionOnly)
        assertFalse(verify(original.copy(score = 18000)).suggestionOnly)
        assertFalse(verify(edit = insertion.copy(viaSpatialRescue = true)).suggestionOnly)
    }
}

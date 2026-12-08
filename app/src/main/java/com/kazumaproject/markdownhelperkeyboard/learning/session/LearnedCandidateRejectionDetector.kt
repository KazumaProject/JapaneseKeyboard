package com.kazumaproject.markdownhelperkeyboard.learning.session

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TEXT_MACRO
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_TEMPLATE
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin

/**
 * Detects when the user explicitly selects a non-top conversion candidate after being shown
 * a learned candidate at Rank #1 for the same reading (impression rejection).
 *
 * The skipped Rank #1 learned entry can then receive implicit negative feedback so accidental
 * or stale learned conversions step down quickly without requiring deletion/retyping.
 */
object LearnedCandidateRejectionDetector {

    fun findSkippedTopLearnedCandidate(
        reading: String,
        selectedOutput: String,
        selectedIndex: Int,
        displayedCandidates: List<Candidate>,
    ): Pair<String, String>? {
        if (reading.isEmpty() || selectedOutput.isEmpty() || selectedIndex <= 0) return null
        val top = displayedCandidates.firstOrNull() ?: return null
        if (top.string.isEmpty() || top.string == selectedOutput) return null

        val isExactSameReading = top.effectiveLength == reading.length &&
            (top.yomi == null || top.yomi == reading)
        if (!isExactSameReading) return null

        if (!isDemotableLearnedCandidate(top)) return null
        return reading to top.string
    }

    private fun isDemotableLearnedCandidate(candidate: Candidate): Boolean {
        val isUserOwned = candidate.isManualLearnedScore ||
            candidate.type == CANDIDATE_TYPE_USER_DICTIONARY ||
            candidate.type == CANDIDATE_TYPE_USER_TEMPLATE ||
            candidate.type == CANDIDATE_TYPE_TEXT_MACRO ||
            candidate.dictionaryOrigins.any { origin ->
                origin == CandidateDictionaryOrigin.USER_DICTIONARY ||
                    origin == CandidateDictionaryOrigin.USER_TEMPLATE
            }
        if (isUserOwned) return false

        return candidate.type == CANDIDATE_TYPE_LEARNED_DICTIONARY ||
            CandidateDictionaryOrigin.LEARNED_DICTIONARY in candidate.dictionaryOrigins
    }
}

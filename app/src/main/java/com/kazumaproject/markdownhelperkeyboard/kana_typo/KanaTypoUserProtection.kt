package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PARTIAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TEXT_MACRO
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_TEMPLATE
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin

/**
 * Protects user-registered words, learned conversions, templates, and text macros from being
 * overwritten or treated as typos by the neural kana typo corrector.
 */
object KanaTypoUserProtection {

    /**
     * Returns true when [candidate] originates from the user dictionary, learned dictionary,
     * user template, or text macro.
     */
    fun isProtectedCandidate(candidate: Candidate): Boolean =
        isUserHardProtectedCandidate(candidate) || isLearnedCandidate(candidate)

    /**
     * Returns true when [candidate] originates from an explicit user-configured source
     * (user dictionary, user template, text macro, or a manually-scored learned entry) —
     * excluding automatic learned history.
     */
    fun isUserHardProtectedCandidate(candidate: Candidate): Boolean {
        if (candidate.type == CANDIDATE_TYPE_PARTIAL) return false
        if (candidate.isManualLearnedScore) return true
        if (candidate.type == CANDIDATE_TYPE_USER_DICTIONARY ||
            candidate.type == CANDIDATE_TYPE_USER_TEMPLATE ||
            candidate.type == CANDIDATE_TYPE_TEXT_MACRO
        ) {
            return true
        }
        return candidate.dictionaryOrigins.any { origin ->
            origin == CandidateDictionaryOrigin.USER_DICTIONARY ||
                origin == CandidateDictionaryOrigin.USER_TEMPLATE
        }
    }

    /**
     * Returns true when [candidate] carries learned-dictionary provenance.
     */
    fun isLearnedCandidate(candidate: Candidate): Boolean {
        if (candidate.type == CANDIDATE_TYPE_PARTIAL) return false
        return candidate.type == CANDIDATE_TYPE_LEARNED_DICTIONARY ||
            CandidateDictionaryOrigin.LEARNED_DICTIONARY in candidate.dictionaryOrigins
    }

    /**
     * Returns true when [candidate] is protected solely by learned history (not user dictionary,
     * user template, or text macro).
     */
    fun isLearnedOnlyProtectedCandidate(candidate: Candidate): Boolean =
        isLearnedCandidate(candidate) && !isUserHardProtectedCandidate(candidate)

    /**
     * Returns true when [rawInput] has an exact full-length match among [originalCandidates]
     * originating from user dictionary, learned history, user templates, or text macros.
     */
    fun isProtectedByOriginalCandidates(
        rawInput: String,
        originalCandidates: List<Candidate>,
    ): Boolean {
        if (rawInput.isEmpty() || originalCandidates.isEmpty()) return false
        val expectedLen = rawInput.length
        for (cand in originalCandidates) {
            if (!isProtectedCandidate(cand)) continue
            val matchesFullLength = cand.effectiveLength == expectedLen ||
                cand.yomi == rawInput
            if (matchesFullLength) {
                return true
            }
        }
        return false
    }
}

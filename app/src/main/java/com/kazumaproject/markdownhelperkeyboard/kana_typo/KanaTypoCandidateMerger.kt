package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PARTIAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection

/**
 * Pure helper for converting and merging `[校正]` candidates produced from a corrected reading
 * into the head of the normal candidate list while keeping ALL original candidates intact.
 */
object KanaTypoCandidateMerger {

    const val MAX_CORRECTION_CANDIDATES: Int = 2

    /** Score base for Rank #1 `[校正]` candidates (interior confident typo fixes). */
    const val SCORE_PRIMARY_CORRECTION_BASE: Int = Int.MIN_VALUE

    /**
     * Score base for Rank #2 `[校正]` candidates (trailing-edge edits while mid-typing).
     * Keeps the user's literal conversion untouched at Rank #1 so candidate bar never flickers
     * or hijacks active keystrokes, while placing the correction 1 tap away at Rank #2.
     */
    const val SCORE_SECONDARY_CORRECTION_BASE: Int = Int.MIN_VALUE + 1000

    /**
     * Builds up to [maxCandidates] distinct `[校正]` candidates from [convertedFromCorrectedReading].
     * Falls back to [correctedReading] itself if the converter returned no full-length candidates.
     */
    fun buildCorrectionCandidates(
        originalInput: String,
        correctedReading: String,
        convertedFromCorrectedReading: List<Candidate>,
        maxCandidates: Int = MAX_CORRECTION_CANDIDATES,
    ): List<Candidate> {
        val candidateLength = originalInput.length.coerceIn(0, UByte.MAX_VALUE.toInt()).toUByte()
        val seen = LinkedHashSet<String>()
        val results = ArrayList<Candidate>(maxCandidates)

        val fullCandidates = convertedFromCorrectedReading.filter { candidate ->
            candidate.type != CANDIDATE_TYPE_PARTIAL && candidate.string.isNotBlank()
        }

        for (cand in fullCandidates) {
            if (cand.string == originalInput) continue
            if (seen.add(cand.string)) {
                results.add(
                    Candidate(
                        string = cand.string,
                        type = CANDIDATE_TYPE_KANA_TYPO_CORRECTION,
                        length = candidateLength,
                        score = Int.MIN_VALUE + results.size,
                        yomi = correctedReading,
                    )
                )
                if (results.size >= maxCandidates) break
            }
        }

        if (results.isEmpty() && correctedReading.isNotBlank() && correctedReading != originalInput) {
            results.add(
                Candidate(
                    string = correctedReading,
                    type = CANDIDATE_TYPE_KANA_TYPO_CORRECTION,
                    length = candidateLength,
                    score = Int.MIN_VALUE,
                    yomi = correctedReading,
                )
            )
        }

        return results
    }

    /**
     * Prepends [correctionCandidates] to the head of [originalCandidates] while preserving
     * EVERY original candidate (never deleting normal candidates so the user can always pick them).
     *
     * Skips prepending a correction candidate if it is already identical to the #1 original candidate.
     */
    fun mergeWithOriginal(
        originalCandidates: List<Candidate>,
        correctionCandidates: List<Candidate>,
    ): List<Candidate> {
        if (correctionCandidates.isEmpty()) return originalCandidates
        val withoutExistingCorrection = originalCandidates.filterNot {
            it.type == CANDIDATE_TYPE_KANA_TYPO_CORRECTION
        }
        val firstCandidate = withoutExistingCorrection.firstOrNull()
        val firstOriginal = firstCandidate?.string
        // If the #1 original candidate (e.g. from LOUDS omission/flick search) ALREADY matches
        // the top neural correction, keep it at #1 instead of prepending runner-up surfaces ahead of it.
        if (firstOriginal != null && correctionCandidates.first().string == firstOriginal) {
            return withoutExistingCorrection
        }
        // Defense-in-depth: never let a `[校正]` candidate hijack Rank #1 ahead of an exact
        // user-dictionary, learned-dictionary, user-template, text-macro candidate, OR an
        // ADR-2-promoted Layer A tail prediction (which already extends beyond the literal prefix).
        val firstIsProtected = firstCandidate != null && (
            KanaTypoUserProtection.isProtectedCandidate(firstCandidate) ||
                (firstCandidate.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
            )
        val effectiveCorrections = correctionCandidates.filterNot { it.string == firstOriginal }
        if (effectiveCorrections.isEmpty()) return withoutExistingCorrection

        val primaryCorrections = if (firstIsProtected) {
            emptyList()
        } else {
            effectiveCorrections.filter { it.score < SCORE_SECONDARY_CORRECTION_BASE }
        }
        val secondaryCorrections = if (firstIsProtected) {
            effectiveCorrections
        } else {
            effectiveCorrections.filter { it.score >= SCORE_SECONDARY_CORRECTION_BASE }
        }

        if (secondaryCorrections.isEmpty()) {
            return buildList(effectiveCorrections.size + withoutExistingCorrection.size) {
                addAll(effectiveCorrections)
                addAll(withoutExistingCorrection)
            }
        }

        // Place primary (interior) corrections at Rank #1, keep the #1 original candidate above
        // trailing-edge secondary corrections, then insert secondary corrections right at Rank #2.
        return buildList(effectiveCorrections.size + withoutExistingCorrection.size) {
            addAll(primaryCorrections)
            if (withoutExistingCorrection.isNotEmpty()) {
                add(withoutExistingCorrection.first())
                // A duplicate deep in the dictionary list may fall past the display cap.
                // Move its original object, including segments and commit behavior, to
                // the verified suggestion slot instead of discarding both alternatives.
                val promoted = HashSet<Int>()
                for (correction in secondaryCorrections) {
                    val existing = withoutExistingCorrection.indexOfFirst {
                        it.string == correction.string && it.yomi == correction.yomi &&
                            it.effectiveLength == correction.effectiveLength
                    }
                    if (existing < 0) add(correction)
                    else if (promoted.add(existing)) add(withoutExistingCorrection[existing])
                }
                for (i in 1 until withoutExistingCorrection.size) {
                    if (i !in promoted) add(withoutExistingCorrection[i])
                }
            } else {
                addAll(secondaryCorrections)
            }
        }
    }
}

package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PARTIAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidateFusion.CASE_PARTICLES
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

        // A matching dictionary candidate can be below the whole-sentence display
        // limit. Move it into the verified slot, keeping segmentation and commit
        // metadata. A different reading, commit action or input range is not a match.
        return buildList(effectiveCorrections.size + withoutExistingCorrection.size) {
            val promoted = HashSet<Int>()
            fun addVerified(correction: Candidate) {
                val existing = withoutExistingCorrection.indexOfFirst {
                    it.string == correction.string && it.yomi == correction.yomi &&
                        it.effectiveLength == correction.effectiveLength &&
                        it.commitText == correction.commitText && it.sourceId == correction.sourceId
                }
                if (existing < 0) add(correction)
                else if (promoted.add(existing)) {
                    val entry = withoutExistingCorrection[existing]
                    add(entry.copy(rankBeforeCorrection = existing + 1))
                }
            }
            // A noun followed by a case marker and a final particle also
            // admits a literal parse. Preserve that reading ahead of a
            // proposed insertion, without losing the original spelling.
            if (firstCandidate != null && primaryCorrections.isNotEmpty()) {
                literalParticleEnding(firstCandidate, primaryCorrections.first())?.let(::addVerified)
            }
            primaryCorrections.forEach(::addVerified)
            if (firstCandidate != null) add(firstCandidate)
            secondaryCorrections.forEach(::addVerified)
            for (i in 1 until withoutExistingCorrection.size) {
                if (i !in promoted) add(withoutExistingCorrection[i])
            }
        }
    }

    private fun literalParticleEnding(original: Candidate, correction: Candidate): Candidate? {
        val input = original.yomi ?: return null
        val corrected = correction.yomi ?: return null
        val text = original.string
        if (original.type != CANDIDATE_TYPE_CONVERSION || original.effectiveLength != input.length ||
            original.standaloneUnigramMatched || original.hasProperNounPerson || original.correctionMask != 0 ||
            original.commitText != text || original.sourceId != null || text.length < 3 || input.length < 6 ||
            text[text.length - 3] !in '一'..'鿿' || input[input.length - 2] !in CASE_PARTICLES ||
            !ViterbiCorrectionVerifier.isInflectedTail(input, corrected, text, correction.string)
        ) return null
        val surface = text.dropLast(2) + input.takeLast(2)
        return Candidate(surface, original.type, original.length, original.score, input, original.leftId)
    }
}

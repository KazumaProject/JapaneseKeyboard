package com.kazumaproject.markdownhelperkeyboard.converter.candidate

import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionAggressiveness
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoUserProtection

/**
 * ADR-2: Mozc `mixed_conversion`-style confidence-gated Rank #1 promotion policy for
 * Tail Lattice Prediction candidates (`ConversionCorrection.TAIL_PREDICTION`).
 *
 * Absolute Rank #1 protections (never overridden in any mode):
 * - `standaloneUnigramMatched == true`
 * - Exact user-dictionary / learned-dictionary / template / macro candidate
 *
 * Mode rules:
 * - [PredictionAggressiveness.CONSERVATIVE]: Tail predictions NEVER take Rank #1 (always Rank #2+).
 * - [PredictionAggressiveness.STANDARD]: Promoted to Rank #1 ONLY when non-pred Top-1 exhibits an
 *   incomplete/unnatural tail signal AND tail prediction beats non-pred Top-1 by >= [STANDARD_MIN_MARGIN].
 * - [PredictionAggressiveness.AGGRESSIVE]: Promoted at lower margin [AGGRESSIVE_MIN_MARGIN] (or strong
 *   margin [AGGRESSIVE_STRONG_MARGIN] even without an incomplete signal).
 */
internal object TailPredictionPromotionPolicy {

    const val STANDARD_MIN_MARGIN: Int = 100
    const val STANDARD_STRONG_MARGIN: Int = 800
    const val AGGRESSIVE_MIN_MARGIN: Int = -500
    const val AGGRESSIVE_STRONG_MARGIN: Int = 0
    const val MAX_SECONDARY_GAP: Int = 3500
    const val MAX_SECONDARY_TAIL_CANDIDATES: Int = 2
    const val MAX_RESERVE_TAIL_CANDIDATES: Int = 4
    /**
     * Minimum exact-length base candidates preserved when tail prediction is NOT promoted to
     * Rank #1 and [targetCount] >= 8 (matching Nazuna's default K=5 rerank pool), so reserve
     * tail predictions never starve base homophones/variants (`お勧めで`, `お薦めで`, etc.)
     * out of Layer C.
     */
    const val MIN_NON_PRED_QUOTA_FOR_RERANK: Int = 5

    fun apply(
        input: String,
        candidates: List<Candidate>,
        aggressiveness: PredictionAggressiveness,
        targetCount: Int,
    ): List<Candidate> {
        if (candidates.isEmpty()) return candidates
        val hasTailPred = candidates.any { it.isTailPrediction() }
        if (!hasTailPred) return candidates.take(targetCount)

        val nonPred = ArrayList<Candidate>(candidates.size)
        val tailPred = ArrayList<Candidate>(candidates.size)
        for (c in candidates) {
            if (c.isTailPrediction()) tailPred.add(c) else nonPred.add(c)
        }
        if (nonPred.isEmpty()) return tailPred.take(targetCount)

        val topNonPred = nonPred.first()
        val topTailPred = tailPred.first()

        val absoluteProtected = topNonPred.standaloneUnigramMatched ||
            KanaTypoUserProtection.isProtectedCandidate(topNonPred) ||
            KanaTypoUserProtection.isProtectedByOriginalCandidates(input, nonPred)

        // Positive margin means tail prediction has strictly lower (better) total Viterbi score
        // (even after paying tail-prediction + typo penalties).
        val margin = topNonPred.score - topTailPred.score

        val promoteToRank1 = when {
            absoluteProtected -> false
            aggressiveness == PredictionAggressiveness.CONSERVATIVE -> false
            aggressiveness == PredictionAggressiveness.STANDARD ->
                (topNonPred.tailIncompleteSignal && margin >= STANDARD_MIN_MARGIN) ||
                    margin >= STANDARD_STRONG_MARGIN
            aggressiveness == PredictionAggressiveness.AGGRESSIVE ->
                (topNonPred.tailIncompleteSignal && margin >= AGGRESSIVE_MIN_MARGIN) ||
                    margin >= AGGRESSIVE_STRONG_MARGIN
            else -> false
        }

        val out = ArrayList<Candidate>(targetCount.coerceAtLeast(1))
        val seen = HashSet<String>(targetCount * 2)
        fun addUnique(c: Candidate) {
            if (out.size < targetCount && seen.add(c.string)) {
                out.add(c)
            }
        }

        if (promoteToRank1) {
            // Interleave promoted tail predictions and non-predictions by score so top tail predictions
            // lead, while keeping top non-pred candidates right behind for easy user recovery.
            val reqMargin = if (aggressiveness == PredictionAggressiveness.AGGRESSIVE) {
                AGGRESSIVE_MIN_MARGIN
            } else {
                STANDARD_MIN_MARGIN
            }
            val promotedTails = tailPred.filter {
                (topNonPred.score - it.score) >= reqMargin
            }.take(3)
            for ((idx, c) in promotedTails.withIndex()) {
                val adjusted = if (c.score >= topNonPred.score) {
                    c.copy(score = topNonPred.score - (promotedTails.size - idx))
                } else {
                    c
                }
                addUnique(adjusted)
            }
            // Keep top non-pred candidates right behind for easy user recovery, then admit
            // remaining diverse tail-prediction homophones before filling with deeper non-pred tail.
            val recoveryNonPredCount = if (targetCount >= 8) minOf(4, nonPred.size) else nonPred.size
            for (i in 0 until recoveryNonPredCount) addUnique(nonPred[i])
            for (c in tailPred) addUnique(c)
            for (i in recoveryNonPredCount until nonPred.size) addUnique(nonPred[i])
        } else {
            // Protect Rank #1 with non-prediction Top-1; place up to 2 competitive tail predictions
            // at Rank #2..#3 with scores strictly above topNonPred.score so downstream sorting
            // preserves Rank #1. Preserve additional competitive tail predictions at the end of the
            // list (when targetCount >= 8) so diverse homophone tail predictions still reach Layer C
            // without displacing visible non-prediction candidates on Lite Edition.
            addUnique(topNonPred)
            val competitiveTails = tailPred.filter { c ->
                c.score <= topNonPred.score + MAX_SECONDARY_GAP
            }
            var addedSecondary = 0
            for (c in competitiveTails) {
                if (addedSecondary >= MAX_SECONDARY_TAIL_CANDIDATES) break
                val guarded = if (c.score <= topNonPred.score) {
                    c.copy(score = topNonPred.score + 1 + addedSecondary)
                } else {
                    c
                }
                addUnique(guarded)
                addedSecondary++
            }
            val minNonPredQuota = if (targetCount >= 8) {
                minOf(nonPred.size, MIN_NON_PRED_QUOTA_FOR_RERANK)
            } else {
                0
            }
            val maxExtraTails = if (targetCount >= 8 && competitiveTails.size > addedSecondary) {
                val reserveCapacity = (targetCount - addedSecondary - minNonPredQuota).coerceAtLeast(0)
                minOf(MAX_RESERVE_TAIL_CANDIDATES, reserveCapacity)
            } else {
                0
            }
            val extraTails = if (maxExtraTails > 0) {
                competitiveTails.drop(addedSecondary).take(maxExtraTails)
            } else {
                emptyList()
            }
            val nonPredLimit = (targetCount - extraTails.size).coerceAtLeast(out.size)
            val nonPredQuotaSlots = (nonPredLimit - out.size + 1).coerceAtLeast(1)
            val orderedNonPred = if (targetCount >= 8) {
                CleanOmissionQuotaPolicy.prioritize(nonPred, targetSlots = nonPredQuotaSlots)
            } else {
                nonPred
            }
            var nextNonPredIdx = 1
            while (nextNonPredIdx < orderedNonPred.size && out.size < nonPredLimit) {
                addUnique(orderedNonPred[nextNonPredIdx])
                nextNonPredIdx++
            }
            for ((idx, c) in extraTails.withIndex()) {
                val guarded = if (c.score <= topNonPred.score) {
                    c.copy(score = topNonPred.score + 1 + addedSecondary + idx)
                } else {
                    c
                }
                addUnique(guarded)
            }
            while (nextNonPredIdx < orderedNonPred.size && out.size < targetCount) {
                addUnique(orderedNonPred[nextNonPredIdx])
                nextNonPredIdx++
            }
        }

        return out
    }

    private fun Candidate.isTailPrediction(): Boolean =
        (correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
}

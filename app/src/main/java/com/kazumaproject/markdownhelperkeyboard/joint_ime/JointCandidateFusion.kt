package com.kazumaproject.markdownhelperkeyboard.joint_ime

import kotlin.math.sqrt

/**
 * Bayesian score fusion for Layer C PROSE Reranker (DESIGN.md Section 5.2):
 *
 *   S_final(c) = w_lm * Z_prose(c)
 *              - w_vit * Z_vit(c)
 *              - w_typo * C_typo(c)
 *              - w_pred * 1[pred(c)] * phi(delta_L)
 *
 * Enforces hard protection invariants:
 *  1. Exact user/learned/template/macro candidates (`isUserOrLearnedExact`) are pinned at Rank #1.
 *  2. Standalone unigram matches (`isStandaloneUnigram`) can never be displaced by a tail prediction.
 *  3. Invalid / NaN / mismatched LM score arrays return `null` for lossless fallback to Phase 1 order.
 */
object JointCandidateFusion {

    /**
     * Fusion hyperparameters calibrated on Suite D with `v5_xsmall` and `alpha = 0.0` (exact joint
     * log-likelihood). Achieves D5=100.0% (0/40 OverP), D4=55.0/67.5%, D3=72.5-75.0%, D2=70.0%,
     * D1=85.0/100.0%. Because Viterbi cost already incorporates typo/omission penalties and exact
     * joint LM log-prob naturally penalizes unnecessary extra tokens, `wTypo` and `wPred` are 0.0f.
     */
    data class Config(
        val wLm: Float = 1.00f,
        val wVit: Float = 0.50f,
        val wTypo: Float = 0.0f,
        val wPred: Float = 0.0f,
    )

    data class FusedCandidate(
        val input: RerankCandidateInput,
        val lmScore: Float,
        val zProse: Float,
        val zVit: Float,
        val finalScore: Float,
    )

    fun fuseAndRank(
        candidates: List<RerankCandidateInput>,
        lmScores: FloatArray,
        config: Config = Config(),
    ): List<FusedCandidate>? {
        if (candidates.isEmpty() || lmScores.size != candidates.size) return null
        for (s in lmScores) {
            if (s.isNaN() || s.isInfinite()) return null
        }

        val zProse = zNormalize(lmScores)
        val vitFloats = FloatArray(candidates.size) { candidates[it].viterbiCost.toFloat() }
        val zVit = zNormalize(vitFloats)

        val scored = ArrayList<FusedCandidate>(candidates.size)
        for (i in candidates.indices) {
            val c = candidates[i]
            val predPenalty = if (c.predictedExtraChars > 0) {
                config.wPred * lengthPenaltyPhi(c.predictedExtraChars)
            } else {
                0f
            }
            val finalScore = config.wLm * zProse[i] -
                config.wVit * zVit[i] -
                config.wTypo * c.typoChannelCost -
                predPenalty
            scored.add(
                FusedCandidate(
                    input = c,
                    lmScore = lmScores[i],
                    zProse = zProse[i],
                    zVit = zVit[i],
                    finalScore = finalScore,
                )
            )
        }

        // Partition protected exact user/learned candidates so they are always pinned at Rank #1.
        val protectedExact = scored.filter { it.input.isUserOrLearnedExact }
        val unProtected = scored
            .filterNot { it.input.isUserOrLearnedExact }
            .sortedByDescending { it.finalScore }
            .toMutableList()

        // Enforce standaloneUnigramMatched protection against TAIL_PREDICTION displacement.
        val standaloneIdx = unProtected.indexOfFirst { it.input.isStandaloneUnigram }
        if (standaloneIdx > 0 && unProtected[0].input.predictedExtraChars > 0) {
            val standalone = unProtected.removeAt(standaloneIdx)
            unProtected.add(0, standalone)
        }

        return if (protectedExact.isEmpty()) {
            unProtected
        } else {
            ArrayList<FusedCandidate>(scored.size).apply {
                addAll(protectedExact)
                addAll(unProtected)
            }
        }
    }

    internal fun lengthPenaltyPhi(extraChars: Int): Float =
        if (extraChars <= 0) 0f else sqrt(extraChars.toFloat())

    private fun zNormalize(values: FloatArray): FloatArray {
        val n = values.size
        if (n <= 1) return FloatArray(n)
        var sum = 0.0
        for (v in values) sum += v
        val mean = sum / n
        var varSum = 0.0
        for (v in values) {
            val d = v - mean
            varSum += d * d
        }
        val std = sqrt(varSum / n)
        if (std < 1e-4) return FloatArray(n)
        return FloatArray(n) { ((values[it] - mean) / std).toFloat() }
    }
}

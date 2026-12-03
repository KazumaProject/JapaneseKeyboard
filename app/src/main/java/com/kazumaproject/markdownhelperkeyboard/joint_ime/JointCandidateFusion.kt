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
     * log-likelihood).
     *
     * - [wLayerBTypo]: extra edit-channel penalty specifically for `LAYER_B_NEURAL` candidates so
     *   mid-typing neural hallucinations (e.g. `えびて -> テレビで`) cannot hijack natural Layer A hits.
     * - [minPromotionMargin]: Rank #1 hysteresis margin over Layer A's incumbent Rank #1 to stop
     *   coin-flip jitter while still promoting clear semantic/homophone winners (`服を + 着る`).
     */
    data class Config(
        val wLm: Float = 1.00f,
        val wVit: Float = 0.50f,
        /**
         * Reduced Viterbi weight when non-empty left/right context is present.
         * Layer A's Viterbi cost is context-free (unigram prior), whereas PROSE LM already
         * incorporates both unigram prior and left/right context; keeping full `wVit = 0.50`
         * double-counts the context-free prior and lets frequent words (`引く`, `たく`, `工事`)
         * override strong contextual homophone wins (`弾く`, `炊く`, `麹`).
         */
        val wVitWithContext: Float = 0.15f,
        val wTypo: Float = 0.0f,
        val wPred: Float = 0.0f,
        val wLayerBTypo: Float = 0.70f,
        val minPromotionMargin: Float = 0.20f,
    )

    data class FusedCandidate(
        val input: RerankCandidateInput,
        val lmScore: Float,
        val zProse: Float,
        val zVit: Float,
        val finalScore: Float,
    )

    private const val LM_MIN_STD: Double = 1.0
    private const val VIT_MIN_STD: Double = 500.0

    fun fuseAndRank(
        candidates: List<RerankCandidateInput>,
        lmScores: FloatArray,
        config: Config = Config(),
        hasExternalContext: Boolean = false,
    ): List<FusedCandidate>? {
        if (candidates.isEmpty() || lmScores.size != candidates.size) return null
        for (s in lmScores) {
            if (s.isNaN() || s.isInfinite()) return null
        }

        val zProse = zNormalize(lmScores, minStd = LM_MIN_STD)
        val vitFloats = FloatArray(candidates.size) { candidates[it].viterbiCost.toFloat() }
        val zVit = zNormalize(vitFloats, minStd = VIT_MIN_STD)
        val effectiveWVit = if (hasExternalContext) config.wVitWithContext else config.wVit

        val scored = ArrayList<FusedCandidate>(candidates.size)
        for (i in candidates.indices) {
            val c = candidates[i]
            val predPenalty = if (c.predictedExtraChars > 0) {
                config.wPred * lengthPenaltyPhi(c.predictedExtraChars)
            } else {
                0f
            }
            val typoWeight = if (c.sourceBucket == CandidatePoolBucket.LAYER_B_NEURAL) {
                config.wTypo + config.wLayerBTypo
            } else {
                config.wTypo
            }
            val finalScore = config.wLm * zProse[i] -
                effectiveWVit * zVit[i] -
                typoWeight * c.typoChannelCost -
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
        val incumbentSurface = candidates.firstOrNull { !it.isUserOrLearnedExact }?.surface
        val unProtected = scored
            .filterNot { it.input.isUserOrLearnedExact }
            .sortedByDescending { it.finalScore }
            .toMutableList()

        // Rank #1 stability hysteresis: keep Layer A's incumbent Rank #1 unless the top challenger
        // wins by at least `minPromotionMargin` (eliminates borderline coin-flip jitter).
        if (config.minPromotionMargin > 0f && incumbentSurface != null && unProtected.size > 1) {
            val incIdx = unProtected.indexOfFirst { it.input.surface == incumbentSurface }
            if (incIdx > 0 && unProtected[0].finalScore < unProtected[incIdx].finalScore + config.minPromotionMargin) {
                val inc = unProtected.removeAt(incIdx)
                unProtected.add(0, inc)
            }
        }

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

    private fun zNormalize(values: FloatArray, minStd: Double): FloatArray {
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
        val denom = maxOf(std, minStd)
        return FloatArray(n) { ((values[it] - mean) / denom).toFloat() }
    }
}

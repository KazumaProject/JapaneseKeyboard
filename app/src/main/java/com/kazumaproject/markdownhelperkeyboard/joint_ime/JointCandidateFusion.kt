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
         * Reduced Viterbi weight when non-empty external left/right context is present (`服を+着る`,
         * `ギターを+弾く`, `こうじ+菌→麹`). Never applied to context-free short words (`ろく`),
         * which keep full `wVit = 0.50` so dictionary frequency is never scrambled (`ろく -> 鹿`).
         */
        val wVitWithContext: Float = 0.12f,
        /**
         * Moderate Viterbi weight for clean multi-clause sentences (`rawInputLen >= 5`) with no
         * external context (e.g. `かぜぐすりがよくききます`, `ぬのでふるーとをふく`).
         */
        val wVitCleanSentence: Float = 0.15f,
        val wTypo: Float = 0.0f,
        val wPred: Float = 0.0f,
        val wLayerBTypo: Float = 0.70f,
        /**
         * Clean-input typo guard (raw log-likelihood nats). When Layer A's incumbent Rank #1 is a
         * clean exact reading (`typoChannelCost == 0`), a typo-edited candidate (`なので`, `フルーツを`,
         * `プレートを`) must beat the clean incumbent by at least this many nats (~665x probability
         * ratio) to compete — blocking clean-input hijacks while still rescuing broken garbage
         * segmentations (which show +7.6 to +28 nats improvement on Suite D).
         */
        val cleanTypoNatGate: Float = 6.5f,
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
        rawInputLength: Int = candidates.firstOrNull()?.reading?.length ?: 0,
    ): List<FusedCandidate>? {
        if (candidates.isEmpty() || lmScores.size != candidates.size) return null
        for (s in lmScores) {
            if (s.isNaN() || s.isInfinite()) return null
        }

        val incumbentIdx = candidates.indexOfFirst { !it.isUserOrLearnedExact }
        val incumbent = if (incumbentIdx >= 0) candidates[incumbentIdx] else null
        val incumbentIsClean = incumbent != null &&
            incumbent.typoChannelCost == 0f &&
            incumbent.predictedExtraChars == 0
        val incumbentLm = if (incumbentIdx >= 0) lmScores[incumbentIdx] else Float.NEGATIVE_INFINITY

        // Partition suppressed typo challengers when the incumbent is a clean exact reading so
        // high-frequency flick-typo outliers (`なので`, `フルーツを`) neither hijack Rank #1 nor
        // inflate the z-score std used to separate clean homophones (`拭く` vs `吹く`).
        // Pure dakuten/sokuon omission homophones (`しんく->寝具`, `こうけい->合計`, `しかん->時間`)
        // remain active when external context is present so contextual disambiguation works like Gboard.
        val activeIndices = ArrayList<Int>(candidates.size)
        val suppressedIndices = ArrayList<Int>()
        for (i in candidates.indices) {
            val c = candidates[i]
            val mask = c.candidate.correctionMask
            val isPureOmission = c.sourceBucket != CandidatePoolBucket.LAYER_B_NEURAL &&
                (mask and com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection.OMISSION) != 0 &&
                (mask and com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection.JAPANESE_FLICK) == 0 &&
                (mask and com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection.TAIL_PREDICTION) == 0
            val suppress = incumbentIsClean &&
                !c.isUserOrLearnedExact &&
                c.typoChannelCost > 0f &&
                !(hasExternalContext && isPureOmission) &&
                lmScores[i] < incumbentLm + config.cleanTypoNatGate
            if (suppress) {
                suppressedIndices.add(i)
            } else {
                activeIndices.add(i)
            }
        }

        val activeLm = FloatArray(activeIndices.size) { lmScores[activeIndices[it]] }
        val activeVit = FloatArray(activeIndices.size) { candidates[activeIndices[it]].viterbiCost.toFloat() }
        val zProseActive = zNormalize(activeLm, minStd = LM_MIN_STD)
        val zVitActive = zNormalize(activeVit, minStd = VIT_MIN_STD)
        val effectiveWVit = when {
            hasExternalContext -> config.wVitWithContext
            incumbentIsClean && rawInputLength >= 5 -> config.wVitCleanSentence
            else -> config.wVit
        }

        val scored = ArrayList<FusedCandidate>(activeIndices.size)
        for (pos in activeIndices.indices) {
            val i = activeIndices[pos]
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
            val finalScore = config.wLm * zProseActive[pos] -
                effectiveWVit * zVitActive[pos] -
                typoWeight * c.typoChannelCost -
                predPenalty
            scored.add(
                FusedCandidate(
                    input = c,
                    lmScore = lmScores[i],
                    zProse = zProseActive[pos],
                    zVit = zVitActive[pos],
                    finalScore = finalScore,
                )
            )
        }

        // Partition protected exact user/learned candidates so they are always pinned at Rank #1.
        val protectedExact = scored.filter { it.input.isUserOrLearnedExact }
        val incumbentSurface = incumbent?.surface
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

        // Append suppressed typo challengers after active candidates (ordered by Viterbi cost) so
        // they stay available lower in the strip without hijacking Rank #1.
        val suppressed = suppressedIndices
            .map { i ->
                FusedCandidate(
                    input = candidates[i],
                    lmScore = lmScores[i],
                    zProse = 0f,
                    zVit = 0f,
                    finalScore = -100f - candidates[i].viterbiCost / 10000f,
                )
            }
            .sortedBy { it.input.viterbiCost }

        return ArrayList<FusedCandidate>(candidates.size).apply {
            addAll(protectedExact)
            addAll(unProtected)
            addAll(suppressed)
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

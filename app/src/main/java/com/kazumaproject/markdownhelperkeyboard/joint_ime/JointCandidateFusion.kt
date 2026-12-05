package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.NumeralCounterOrthography
import kotlin.math.sqrt

/**
 * Calibrated raw-nat log-linear Bayesian fusion for Layer C PROSE Reranker (Phase 3A):
 *
 *   S_final(c) = w_lm * log P_LM(c | L, R)
 *              - beta_vit(ctx) * (cost_vit(c) - min_vit) / 1000.0
 *              - beta_edit(channel, ctx) * C_typo(c)
 *              - w_pred * 1[pred(c)] * phi(delta_L)
 *
 * Why raw-nat log-linear (instead of per-pool z-score normalization):
 *  1. Outlier-invariant: a single high-frequency or rare garbage candidate in the pool can never
 *     inflate `std` and compress the semantic margin between valid homophones.
 *  2. Train-test aligned: matches `JapaneseReranker` Stage-2/v6 training (`alpha = 0.0`,
 *     `fusion_cost_scale = 1000.0`) directly in nat units.
 *  3. Four orthogonal edit channels: `CLEAN`, `PURE_OMISSION` (dakuten/sokuon omission homophones),
 *     `FLICK_OR_TAIL`, and `LAYER_B_NEURAL`.
 *
 * Hard protection invariants:
 *  1. Exact user/learned/template/macro candidates (`isUserOrLearnedExact`) are pinned at Rank #1.
 *  2. Standalone unigram matches (`isStandaloneUnigram`) can never be displaced by a tail prediction.
 *  3. Invalid / NaN / mismatched LM score arrays return `null` for lossless fallback to Phase 1 order.
 */
object JointCandidateFusion {

    /** Orthogonal edit provenance channel for Bayesian acoustic/typing-channel weighting. */
    enum class EditChannel {
        CLEAN,
        PURE_OMISSION,
        FLICK_OR_TAIL,
        LAYER_B_NEURAL,
    }

    /**
     * Calibrated log-linear fusion hyperparameters (nat units; `cost_scale = 1000.0`, matching
     * `train_v5_*.yaml` and Phase 3 `v6` training).
     *
     * - [betaVitNoisy]: Viterbi weight for typo/omission-noisy inputs (Suite D D1..D4).
     * - [betaVitCleanSentence]: Viterbi weight for clean multi-clause sentences without external context.
     * - [betaVitWithContext]: lighter Viterbi weight when non-empty external left/right context is
     *   present, preventing context-free unigram frequency from overriding strong contextual LM wins.
     * - [betaLayerBTypo]: edit-channel penalty (nats per typo unit) for `LAYER_B_NEURAL` candidates.
     * - [cleanTypoNatGate]: minimum raw-nat LM advantage (~665x) required for a flick-typo or Layer B
     *   candidate to challenge a clean exact-reading incumbent (pure omission homophones remain active
     *   whenever external context is present).
     * - [minPromotionMarginNats]: pool-independent hysteresis margin in nats (~1.65x probability ratio)
     *   to stop coin-flip Rank #1 jitter.
     */
    data class Config(
        val wLm: Float = 1.00f,
        val betaVitNoisy: Float = 1.00f,
        val betaVitCleanSentence: Float = 0.40f,
        val betaVitWithContext: Float = 0.25f,
        val betaOmissionWithContext: Float = 0.0f,
        val betaFlickTypo: Float = 0.0f,
        val betaLayerBTypo: Float = 2.50f,
        val wPred: Float = 0.0f,
        val cleanTypoNatGate: Float = 6.50f,
        /**
         * Maximum Viterbi cost excess above a clean exact-reading incumbent allowed for a
         * flick-typo / Layer B challenger to rescue a genuinely broken segmentation.
         * Clean valid words (`平米`, `布で`, `フルートを`) have much lower Viterbi cost than
         * flick-typo alternatives (`平成`, `なので`, `フルーツを`) and are thus 100% protected,
         * while broken clean segmentations (`て神を丁寧に書き目`) have higher Viterbi cost than
         * the true corrected reading (`手紙を丁寧に書きます`) and are still rescued.
         */
        val cleanTypoMaxViterbiExcess: Int = DEFAULT_CLEAN_TYPO_MAX_VITERBI_EXCESS,
        val minPromotionMarginNats: Float = 0.50f,
        /**
         * Stronger raw-nat hysteresis margin applied when Layer A's Rank #1 incumbent is already
         * a clean exact-reading parse with no external context. Prevents small LM noise on proper
         * nouns/surnames (`私の名前は中野です` vs `仲のです`) from displacing a valid clean Viterbi
         * winner while preserving real semantic homophone wins (`風邪薬がよく効きます` +2.16 LM /
         * +1.28 fused, `昨日は映画を見ました` +4.5 nats, `よろしくお願いします` +7.4 nats).
         */
        val cleanPromotionMarginNats: Float = 1.25f,
        /**
         * Minimum raw Nazuna LM advantage (nats) required alongside [cleanPromotionMarginNats]
         * for a zero-context clean/same-reading swap. Guards against ARM64/KleidiAI Q4_K rounding
         * variance on proper nouns (`仲のです` +1.56 nats) while passing all genuine zero-context
         * semantic homophones (`風邪薬がよく効きます` +2.16 nats, `電車が遅れました` +3.28 nats).
         */
        val cleanMinLmAdvantageNats: Float = 1.80f,
        /**
         * Lightweight promotion margin (nats) when the top challenger and Layer A incumbent are
         * semantically equivalent orthography variants (e.g. `3週間` vs `三週間`, `1回` vs `一回`,
         * `ください` vs `下さい`). Allows Nazuna's style prefix (`[表記:標準]` / `[表記:かな]` /
         * `[表記:硬め]`) to govern spelling consistency without lowering the proper-noun guard.
         */
        val orthographyPromotionMarginNats: Float = 0.80f,
        /**
         * Moderate promotion margin and raw LM floor when Layer A's clean Rank #1 incumbent is a
         * short literal-hiragana word (length <= [SHORT_KANA_GUARD_MAX_LENGTH], e.g. `はい`, `はし`,
         * `いく`) with no right context. Guards against sub-1-nat PROSE coin-flip jitter while still
         * permitting normal contextual kanji switches (`ご飯を` + `はし` -> `箸` +1.39 LM / +1.12 fused,
         * `川に` + `はし` -> `橋` +1.77 LM / +1.65 fused, `学校に` + `いく` -> `行く` +1.63 LM / +1.51 fused).
         */
        val shortLiteralHiraganaPromotionMarginNats: Float = 0.95f,
        val shortLiteralHiraganaMinLmAdvantageNats: Float = 1.15f,
    )

    const val DEFAULT_CLEAN_TYPO_MAX_VITERBI_EXCESS: Int = 500
    const val SHORT_KANA_GUARD_MAX_LENGTH: Int = 3

    private val WEAK_LEFT_BOUNDARY_CHARS: Set<Char> = hashSetOf(
        '。', '、', '．', '，', '.', ',', '！', '!', '？', '?',
        '：', ':', '；', ';', '・', '…',
        '「', '『', '（', '(', '[', '［', '【', '<', '＜', '{', '｛',
        '"', '“', '”', '\'',
    )

    /**
     * Returns `true` when [leftContext] or [rightContext] provides direct semantic attachment for
     * the current input.
     *
     * Non-blank [rightContext] always counts as effective context. When [rightContext] is blank,
     * a [leftContext] ending at a sentence/clause boundary or opening delimiter (`。`, `、`, `！`,
     * `？`, `「`, `(`, whitespace) behaves like line-start so short clean words do not wobble
     * between empty-line and post-punctuation positions.
     */
    fun hasEffectiveExternalContext(
        leftContext: String,
        rightContext: String,
    ): Boolean {
        if (rightContext.isNotBlank()) return true
        if (leftContext.isBlank()) return false
        val lastChar = leftContext.last()
        if (lastChar.isWhitespace()) return false
        return lastChar !in WEAK_LEFT_BOUNDARY_CHARS
    }

    internal fun isAllHiragana(text: String): Boolean =
        text.isNotEmpty() && text.all { ch -> ch in '\u3041'..'\u3096' || ch == 'ー' }

    data class FusedCandidate(
        val input: RerankCandidateInput,
        val lmScore: Float,
        /** LM score relative to the best active candidate in raw nats (<= 0f; 0f for LM winner). */
        val zProse: Float,
        /** Viterbi cost delta above pool minimum in 1000-cost units (>= 0f). */
        val zVit: Float,
        val finalScore: Float,
        val channel: EditChannel = EditChannel.CLEAN,
    )

    internal fun classifyChannel(input: RerankCandidateInput): EditChannel {
        if (input.sourceBucket == CandidatePoolBucket.LAYER_B_NEURAL) {
            return EditChannel.LAYER_B_NEURAL
        }
        val mask = input.candidate.correctionMask
        val hasOmission = (mask and ConversionCorrection.OMISSION) != 0
        val hasFlick = (mask and ConversionCorrection.JAPANESE_FLICK) != 0
        val hasTail = (mask and ConversionCorrection.TAIL_PREDICTION) != 0 || input.predictedExtraChars > 0
        return when {
            !hasOmission && !hasFlick && !hasTail && input.typoChannelCost == 0f -> EditChannel.CLEAN
            hasOmission && !hasFlick && !hasTail -> EditChannel.PURE_OMISSION
            else -> EditChannel.FLICK_OR_TAIL
        }
    }

    fun fuseAndRank(
        candidates: List<RerankCandidateInput>,
        lmScores: FloatArray,
        config: Config = Config(),
        hasExternalContext: Boolean = false,
        rawInputLength: Int = candidates.firstOrNull()?.reading?.length ?: 0,
        hasRightContext: Boolean = false,
    ): List<FusedCandidate>? {
        if (candidates.isEmpty() || lmScores.size != candidates.size) return null
        for (s in lmScores) {
            if (s.isNaN() || s.isInfinite()) return null
        }

        val channels = Array(candidates.size) { classifyChannel(candidates[it]) }
        val incumbentIdx = candidates.indexOfFirst { !it.isUserOrLearnedExact }
        val incumbent = if (incumbentIdx >= 0) candidates[incumbentIdx] else null
        val incumbentIsClean = incumbentIdx >= 0 && channels[incumbentIdx] == EditChannel.CLEAN
        val incumbentLm = if (incumbentIdx >= 0) lmScores[incumbentIdx] else Float.NEGATIVE_INFINITY

        // Clean-input guard: when Layer A's incumbent Rank #1 is a clean exact reading, suppress
        // flick-typo / Layer B challengers unless they overcome `cleanTypoNatGate` (+6.5 nats).
        // Pure dakuten/sokuon omission homophones (`しんく->寝具`, `こうけい->合計`, `しかん->時間`)
        // remain active whenever external left/right context is present.
        val activeIndices = ArrayList<Int>(candidates.size)
        val suppressedIndices = ArrayList<Int>()
        for (i in candidates.indices) {
            val c = candidates[i]
            val ch = channels[i]
            val canRescueBrokenClean = incumbent != null &&
                lmScores[i] >= incumbentLm + config.cleanTypoNatGate &&
                c.viterbiCost <= incumbent.viterbiCost + config.cleanTypoMaxViterbiExcess
            val suppress = incumbentIsClean &&
                !c.isUserOrLearnedExact &&
                ch != EditChannel.CLEAN &&
                !(hasExternalContext && ch == EditChannel.PURE_OMISSION) &&
                !canRescueBrokenClean
            if (suppress) {
                suppressedIndices.add(i)
            } else {
                activeIndices.add(i)
            }
        }

        var minActiveVit = Int.MAX_VALUE
        var maxActiveLm = Float.NEGATIVE_INFINITY
        for (i in activeIndices) {
            val v = candidates[i].viterbiCost
            if (v < minActiveVit) minActiveVit = v
            val lm = lmScores[i]
            if (lm > maxActiveLm) maxActiveLm = lm
        }
        if (minActiveVit == Int.MAX_VALUE) minActiveVit = 0
        if (maxActiveLm == Float.NEGATIVE_INFINITY) maxActiveLm = 0f

        val effectiveBetaVit = when {
            hasExternalContext -> config.betaVitWithContext
            incumbentIsClean && rawInputLength >= 5 -> config.betaVitCleanSentence
            else -> config.betaVitNoisy
        }

        val scored = ArrayList<FusedCandidate>(activeIndices.size)
        for (i in activeIndices) {
            val c = candidates[i]
            val ch = channels[i]
            val deltaVitUnits = ((c.viterbiCost - minActiveVit).coerceAtLeast(0)) / 1000.0f
            val predPenalty = if (c.predictedExtraChars > 0) {
                config.wPred * lengthPenaltyPhi(c.predictedExtraChars)
            } else {
                0f
            }
            val editPenalty = when (ch) {
                EditChannel.CLEAN -> 0f
                EditChannel.PURE_OMISSION -> if (hasExternalContext) {
                    config.betaOmissionWithContext * c.typoChannelCost
                } else {
                    config.betaFlickTypo * c.typoChannelCost
                }
                EditChannel.FLICK_OR_TAIL -> config.betaFlickTypo * c.typoChannelCost
                EditChannel.LAYER_B_NEURAL -> config.betaLayerBTypo * c.typoChannelCost
            }
            val finalScore = config.wLm * lmScores[i] -
                effectiveBetaVit * deltaVitUnits -
                editPenalty -
                predPenalty
            scored.add(
                FusedCandidate(
                    input = c,
                    lmScore = lmScores[i],
                    zProse = lmScores[i] - maxActiveLm,
                    zVit = deltaVitUnits,
                    finalScore = finalScore,
                    channel = ch,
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

        // Pool-independent raw-nat hysteresis: keep Layer A's incumbent Rank #1 unless the top
        // challenger beats it by at least `effectivePromotionMargin`.
        // Apply the stronger `cleanPromotionMarginNats` whenever there is no external context AND
        // either Layer A's incumbent is clean OR the challenger has the exact same corrected reading
        // as the incumbent (i.e. a same-reading homophone swap such as `中野です` vs `仲のです`
        // inside a dakuten-omitted or typo-corrected sentence like `わたしのなまえはなかのてす`).
        if (incumbentSurface != null && unProtected.size > 1) {
            val incIdx = unProtected.indexOfFirst { it.input.surface == incumbentSurface }
            if (incIdx > 0) {
                val sameReadingSwap = unProtected[0].input.reading == unProtected[incIdx].input.reading
                val isOrthographyPair = NumeralCounterOrthography.isOrthographyEquivalentPair(
                    surfaceA = unProtected[0].input.surface,
                    surfaceB = unProtected[incIdx].input.surface,
                    reading = unProtected[0].input.reading,
                )
                val applyCleanGate = (incumbentIsClean || sameReadingSwap) &&
                    !hasExternalContext &&
                    !isOrthographyPair
                val isShortLiteralHiraganaIncumbent = incumbentIsClean &&
                    !hasRightContext &&
                    !isOrthographyPair &&
                    rawInputLength in 1..SHORT_KANA_GUARD_MAX_LENGTH &&
                    incumbent.surface == incumbent.reading &&
                    isAllHiragana(incumbent.surface)
                var effectivePromotionMargin = if (isOrthographyPair) {
                    config.orthographyPromotionMarginNats
                } else {
                    config.minPromotionMarginNats
                }
                if (applyCleanGate) {
                    effectivePromotionMargin = maxOf(
                        effectivePromotionMargin,
                        config.cleanPromotionMarginNats,
                    )
                }
                if (isShortLiteralHiraganaIncumbent) {
                    effectivePromotionMargin = maxOf(
                        effectivePromotionMargin,
                        config.shortLiteralHiraganaPromotionMarginNats,
                    )
                }
                val rawLmDelta = unProtected[0].lmScore - unProtected[incIdx].lmScore
                val failedLmFloor = (applyCleanGate && rawLmDelta < config.cleanMinLmAdvantageNats) ||
                    (isShortLiteralHiraganaIncumbent && rawLmDelta < config.shortLiteralHiraganaMinLmAdvantageNats)
                if ((effectivePromotionMargin > 0f && unProtected[0].finalScore < unProtected[incIdx].finalScore + effectivePromotionMargin) ||
                    failedLmFloor
                ) {
                    val inc = unProtected.removeAt(incIdx)
                    unProtected.add(0, inc)
                }
            }
        }

        // Enforce standaloneUnigramMatched protection against TAIL_PREDICTION displacement.
        val standaloneIdx = unProtected.indexOfFirst { it.input.isStandaloneUnigram }
        if (standaloneIdx > 0 && unProtected[0].input.predictedExtraChars > 0) {
            val standalone = unProtected.removeAt(standaloneIdx)
            unProtected.add(0, standalone)
        }

        // Append suppressed typo challengers after active candidates (ordered by Viterbi cost) so
        // they remain accessible lower in the strip without hijacking Rank #1.
        val suppressed = suppressedIndices
            .map { i ->
                FusedCandidate(
                    input = candidates[i],
                    lmScore = lmScores[i],
                    zProse = lmScores[i] - maxActiveLm,
                    zVit = ((candidates[i].viterbiCost - minActiveVit).coerceAtLeast(0)) / 1000.0f,
                    finalScore = -1000f - candidates[i].viterbiCost / 10000f,
                    channel = channels[i],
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
}

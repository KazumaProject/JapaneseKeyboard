package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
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
        /**
         * Viterbi weight for clean exact-reading candidates when external context is present.
         * Stronger than [betaVitWithContext] (which stays lighter for `PURE_OMISSION` / typo
         * channels that already carry explicit Layer A edit-offset costs) so strong lexicalized
         * dictionary compounds are not displaced by weak contextual LM noise.
         */
        val betaVitCleanWithContext: Float = 0.35f,
        /**
         * Extra Viterbi slope applied to clean exact-reading challengers that sit more than
         * [highViterbiDeltaThresholdUnits] (default `1.80f` = +1800 Viterbi cost) behind the pool
         * minimum. Protects strongly lexicalized dictionary compounds (`連文節`, `私は中野です`,
         * `アメリカ`, `スキンヘッドで`) from being overridden by noisy LM variance or cross-backend
         * Q4_K rounding differences (CPU / Metal / Accelerate / KleidiAI) on awkward multi-node
         * splices (`連分節`/`レン文節`, `私は仲のです`, `米`, `スキンヘッド出`) while leaving genuine
         * close homophones (`dVit <= 1.80`, e.g. `風邪薬がよく効きます` at `1.77`) untouched.
         */
        val highViterbiDeltaThresholdUnits: Float = 1.80f,
        val highViterbiExtraBetaClean: Float = 0.80f,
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
        /**
         * Minimum calibrated Viterbi cost improvement below the lowest-cost clean candidate in the
         * pool (`minCleanVit - c.viterbiCost >= layerBStrongViterbiImprovement`) for a verified
         * [EditChannel.LAYER_B_NEURAL] correction to qualify for Viterbi-backed rescue.
         *
         * Because [JointCandidatePoolBuilder] already adds `+1800 * editCount` to Layer B's
         * Viterbi cost, exceeding `1500` requires at least `3300` raw Viterbi improvement for a
         * 1-character edit (e.g. `こんちは`: clean `根治は`/`こんちは` ~9204 vs `こんにちは`
         * calibrated 6413 = `-2791`), while genuinely clean words (`平米`, `布で`, `字を書く`,
         * `ありがとう`) never yield a lower calibrated Viterbi cost for a typo edit.
         */
        val layerBStrongViterbiImprovement: Int = 1500,
        /**
         * Minimum raw Nazuna LM advantage above `bestCleanLm` still required when a verified
         * [EditChannel.LAYER_B_NEURAL] candidate qualifies via [layerBStrongViterbiImprovement].
         * Ensures Nazuna strictly prefers the corrected surface over every clean candidate in the
         * pool (including colloquial/literal-kana entries like `こんちは`) while blocking
         * LM-unnatural Layer B hallucinations.
         */
        val layerBStrongViterbiMinLmAdvantageNats: Float = 0.50f,
        val minPromotionMarginNats: Float = 0.50f,
        /**
         * Hysteresis margin (nats) for clean same-reading swaps when external context is present.
         * Eliminates sub-0.75-nat coin-flip jitter and Q4_K rounding flips across editors on both
         * `xsmall` and `small` models while preserving genuine contextual homophone wins.
         */
        val withContextCleanPromotionMarginNats: Float = 0.75f,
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
        /**
         * Hysteresis margin and raw LM advantage required when a `PURE_OMISSION` (dakuten/sokuon
         * omission) candidate challenges a clean exact-reading Layer A Rank #1 incumbent under
         * left-only context (normal live typing, `hasRightContext == false`).
         *
         * Prevents higher-frequency voiced words (`団体`, `全体`, `信号`, `電子`) from hijacking
         * valid exact-reading words (`単体`, `戦隊`, `進行`, `天使`) after generic left contexts
         * (`この`, `別の`, `ある`, `1つの`, `後、 `) where PROSE LM bias is `+0.8..+3.1 nats`,
         * while preserving strong contextual omission rescues (`市民の` + `たんたい` -> `団体`
         * +7.15 nats, `部屋の` + `てんき` + `をつける` -> `電気` +4.88 nats).
         */
        val pureOmissionLeftOnlyPromotionMarginNats: Float = 3.00f,
        val pureOmissionLeftOnlyMinLmAdvantageNats: Float = 3.50f,
        /**
         * Lighter `PURE_OMISSION` clean-incumbent guard when non-blank right context is present
         * (mid-sentence editing), preserving right-context rescues such as `しんく` + `はベッドと布団`
         * -> `寝具` (+2.03 LM / +1.53 fused) and `こうけい` + `金額` -> `合計` (+11.01 LM).
         */
        val pureOmissionWithRightPromotionMarginNats: Float = 1.50f,
        val pureOmissionWithRightMinLmAdvantageNats: Float = 2.00f,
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
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): List<FusedCandidate>? {
        if (candidates.isEmpty() || lmScores.size != candidates.size) return null
        for (s in lmScores) {
            if (s.isNaN() || s.isInfinite()) return null
        }

        val hasAnyContext = hasExternalContext || hasRightContext
        fun isPinnedExact(c: RerankCandidateInput): Boolean =
            c.isUserOrLearnedExact &&
                !(c.isLearnedExactOnly && hasAnyContext && learningStrength != LearningStrength.HIGH)

        val primaryChannels = Array(candidates.size) { classifyChannel(candidates[it]) }
        val incumbentIdx = candidates.indexOfFirst { !isPinnedExact(it) }
        val incumbent = if (incumbentIdx >= 0) candidates[incumbentIdx] else null
        val incumbentIsClean = incumbentIdx >= 0 && primaryChannels[incumbentIdx] == EditChannel.CLEAN
        val incumbentLm = if (incumbentIdx >= 0) lmScores[incumbentIdx] else Float.NEGATIVE_INFINITY

        // Expand any duplicate-surface alternate hypotheses (sharing their primary candidate's LM
        // score) so each `(reading, viterbiCost, channel)` route is evaluated independently under
        // its own suppression & edit-channel penalty rules before deduplicating by surface.
        var hasAnyAlternates = false
        var totalHypotheses = candidates.size
        for (c in candidates) {
            if (c.alternateHypotheses.isNotEmpty()) {
                hasAnyAlternates = true
                totalHypotheses += c.alternateHypotheses.size
            }
        }
        val hypInputs = ArrayList<RerankCandidateInput>(totalHypotheses)
        val hypLmScores = FloatArray(totalHypotheses)
        val hypChannels = Array(totalHypotheses) { EditChannel.CLEAN }
        val hypIsPrimary = BooleanArray(totalHypotheses)
        var hCursor = 0
        for (i in candidates.indices) {
            hypInputs.add(candidates[i])
            hypLmScores[hCursor] = lmScores[i]
            hypChannels[hCursor] = primaryChannels[i]
            hypIsPrimary[hCursor] = true
            hCursor++
        }
        if (hasAnyAlternates) {
            for (i in candidates.indices) {
                val alts = candidates[i].alternateHypotheses
                if (alts.isEmpty()) continue
                val sharedLm = lmScores[i]
                for (alt in alts) {
                    hypInputs.add(alt)
                    hypLmScores[hCursor] = sharedLm
                    hypChannels[hCursor] = classifyChannel(alt)
                    hypIsPrimary[hCursor] = false
                    hCursor++
                }
            }
        }

        // Compute best and second-best distinct-surface CLEAN LM scores across ALL hypotheses
        // (both primary and alternateHypotheses) so a CLEAN route kept as an alternate still
        // participates in `cleanTypoNatGate` suppression against other typo surfaces.
        var minCleanVit = Int.MAX_VALUE
        var bestCleanLm = incumbentLm
        var bestCleanSurface: String? = if (incumbentIsClean) incumbent?.surface else null
        var secondBestCleanLm = Float.NEGATIVE_INFINITY
        if (incumbentIsClean) {
            for (i in 0 until totalHypotheses) {
                if (hypChannels[i] == EditChannel.CLEAN) {
                    minCleanVit = minOf(minCleanVit, hypInputs[i].viterbiCost)
                    val surf = hypInputs[i].surface
                    val lm = hypLmScores[i]
                    if (lm > bestCleanLm) {
                        if (bestCleanSurface != null && bestCleanSurface != surf) {
                            secondBestCleanLm = maxOf(secondBestCleanLm, bestCleanLm)
                        }
                        bestCleanLm = lm
                        bestCleanSurface = surf
                    } else if (surf != bestCleanSurface && lm > secondBestCleanLm) {
                        secondBestCleanLm = lm
                    }
                }
            }
        }

        // Clean-input guard: when Layer A's incumbent Rank #1 is a clean exact reading, suppress
        // flick-typo / Layer B challengers unless they overcome `cleanTypoNatGate` (+6.5 nats)
        // above the best competing clean candidate in the pool (`competingCleanLm`). Excluding the
        // hypothesis's own surface prevents a high-cost clean parse of the same surface (`空いた`)
        // from blocking its own Layer B rescue (`すいた` -> `空いた`), while still blocking
        // different-surface typos (`人格` vs `字を書く`, `暖かい` vs `温かい`, `飽きた` vs `空いた`).
        // Verified Layer B can also win with a strong dictionary improvement and a smaller LM lead.
        val activeIndices = ArrayList<Int>(totalHypotheses)
        val suppressedIndices = ArrayList<Int>()
        for (i in 0 until totalHypotheses) {
            val c = hypInputs[i]
            val ch = hypChannels[i]
            val isAltOfCleanIncumbent = !hypIsPrimary[i] &&
                incumbentIsClean &&
                incumbent != null &&
                c.surface == incumbent.surface
            val competingCleanLm = if (c.surface == bestCleanSurface) {
                secondBestCleanLm
            } else {
                bestCleanLm
            }
            val canRescueBrokenClean = incumbent != null &&
                !isAltOfCleanIncumbent &&
                competingCleanLm > Float.NEGATIVE_INFINITY &&
                hypLmScores[i] >= competingCleanLm + config.cleanTypoNatGate &&
                c.viterbiCost <= incumbent.viterbiCost + config.cleanTypoMaxViterbiExcess
            val canRescueStrongLayerB = incumbent != null &&
                ch == EditChannel.LAYER_B_NEURAL &&
                minCleanVit != Int.MAX_VALUE &&
                c.viterbiCost <= minCleanVit - config.layerBStrongViterbiImprovement &&
                competingCleanLm > Float.NEGATIVE_INFINITY &&
                hypLmScores[i] >= competingCleanLm + config.layerBStrongViterbiMinLmAdvantageNats
            val suppress = isAltOfCleanIncumbent || (
                incumbentIsClean &&
                    !isPinnedExact(c) &&
                    ch != EditChannel.CLEAN &&
                    !(hasExternalContext && ch == EditChannel.PURE_OMISSION) &&
                    !canRescueBrokenClean &&
                    !canRescueStrongLayerB
                )
            if (suppress) {
                suppressedIndices.add(i)
            } else {
                activeIndices.add(i)
            }
        }

        var minActiveVit = Int.MAX_VALUE
        var maxActiveLm = Float.NEGATIVE_INFINITY
        for (i in activeIndices) {
            val v = hypInputs[i].viterbiCost
            if (v < minActiveVit) minActiveVit = v
            val lm = hypLmScores[i]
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
            val c = hypInputs[i]
            val ch = hypChannels[i]
            val deltaVitUnits = ((c.viterbiCost - minActiveVit).coerceAtLeast(0)) / 1000.0f
            val highVitExtraPenalty = if (
                ch == EditChannel.CLEAN &&
                deltaVitUnits > config.highViterbiDeltaThresholdUnits &&
                config.highViterbiExtraBetaClean > 0f
            ) {
                config.highViterbiExtraBetaClean * (deltaVitUnits - config.highViterbiDeltaThresholdUnits)
            } else {
                0f
            }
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
            val candidateBetaVit = if (hasExternalContext && ch == EditChannel.CLEAN) {
                config.betaVitCleanWithContext
            } else {
                effectiveBetaVit
            }
            val finalScore = config.wLm * hypLmScores[i] -
                candidateBetaVit * deltaVitUnits -
                highVitExtraPenalty -
                editPenalty -
                predPenalty
            scored.add(
                FusedCandidate(
                    input = c,
                    lmScore = hypLmScores[i],
                    zProse = hypLmScores[i] - maxActiveLm,
                    zVit = deltaVitUnits,
                    finalScore = finalScore,
                    channel = ch,
                )
            )
        }

        // Partition protected exact user/learned candidates so they are pinned at Rank #1.
        // Learned-only entries may unpin when context is present under MEDIUM/LOW so Nazuna
        // and learned Viterbi cost discounts collaborate instead of bypassing context.
        val protectedExact = scored.filter { isPinnedExact(it.input) }
        val unProtected = scored
            .filterNot { isPinnedExact(it.input) }
            .sortedByDescending { it.finalScore }
            .toMutableList()

        // Pool-independent raw-nat hysteresis: keep Layer A's incumbent Rank #1 unless an eligible
        // challenger ahead of it beats it by its required promotion margin & LM floor.
        // If the highest-scoring candidate is blocked by a channel-specific guard (e.g. a
        // `PURE_OMISSION` candidate failing the omission guard), re-select the best eligible
        // remaining challenger (such as another clean exact-reading homophone) before falling back
        // to the Layer A incumbent.
        if (incumbent != null && unProtected.size > 1) {
            val incIdx = unProtected.indexOfFirst { it.input === incumbent }
            if (incIdx > 0) {
                val incumbentCandidate = unProtected[incIdx]
                val winnerIdx = (0 until incIdx).firstOrNull { candidateIdx ->
                    canPromoteChallengerOverIncumbent(
                        challenger = unProtected[candidateIdx],
                        incumbent = incumbentCandidate,
                        incumbentIsClean = incumbentIsClean,
                        hasExternalContext = hasExternalContext,
                        hasRightContext = hasRightContext,
                        rawInputLength = rawInputLength,
                        config = config,
                    )
                }
                if (winnerIdx == null) {
                    val inc = unProtected.removeAt(incIdx)
                    unProtected.add(0, inc)
                } else if (winnerIdx > 0) {
                    val winner = unProtected.removeAt(winnerIdx)
                    unProtected.add(0, winner)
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
                    input = hypInputs[i],
                    lmScore = hypLmScores[i],
                    zProse = hypLmScores[i] - maxActiveLm,
                    zVit = ((hypInputs[i].viterbiCost - minActiveVit).coerceAtLeast(0)) / 1000.0f,
                    finalScore = -1000f - hypInputs[i].viterbiCost / 10000f,
                    channel = hypChannels[i],
                )
            }
            .sortedBy { it.input.viterbiCost }

        val combined = ArrayList<FusedCandidate>(candidates.size)
        if (!hasAnyAlternates) {
            combined.addAll(protectedExact)
            combined.addAll(unProtected)
            combined.addAll(suppressed)
        } else {
            val seenSurfaces = HashSet<String>(candidates.size * 2)
            fun addUnique(list: List<FusedCandidate>) {
                for (item in list) {
                    if (seenSurfaces.add(item.input.surface)) {
                        combined.add(item)
                    }
                }
            }
            addUnique(protectedExact)
            addUnique(unProtected)
            addUnique(suppressed)
        }
        return combined
    }

    private fun canPromoteChallengerOverIncumbent(
        challenger: FusedCandidate,
        incumbent: FusedCandidate,
        incumbentIsClean: Boolean,
        hasExternalContext: Boolean,
        hasRightContext: Boolean,
        rawInputLength: Int,
        config: Config,
    ): Boolean {
        val sameReadingSwap = challenger.input.reading == incumbent.input.reading
        val isOrthographyPair = NumeralCounterOrthography.isOrthographyEquivalentPair(
            surfaceA = challenger.input.surface,
            surfaceB = incumbent.input.surface,
            reading = challenger.input.reading,
        )
        val applyCleanGate = (incumbentIsClean || sameReadingSwap) &&
            !hasExternalContext &&
            !isOrthographyPair
        val isShortLiteralHiraganaIncumbent = incumbentIsClean &&
            !hasRightContext &&
            !isOrthographyPair &&
            rawInputLength in 1..SHORT_KANA_GUARD_MAX_LENGTH &&
            incumbent.input.surface == incumbent.input.reading &&
            isAllHiragana(incumbent.input.surface)
        val applyPureOmissionGuard = incumbentIsClean &&
            hasExternalContext &&
            !isOrthographyPair &&
            challenger.channel == EditChannel.PURE_OMISSION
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
        } else if (
            (incumbentIsClean || sameReadingSwap) &&
            hasExternalContext &&
            !isOrthographyPair &&
            challenger.channel == EditChannel.CLEAN
        ) {
            effectivePromotionMargin = maxOf(
                effectivePromotionMargin,
                config.withContextCleanPromotionMarginNats,
            )
        }
        if (isShortLiteralHiraganaIncumbent) {
            effectivePromotionMargin = maxOf(
                effectivePromotionMargin,
                config.shortLiteralHiraganaPromotionMarginNats,
            )
        }
        if (applyPureOmissionGuard) {
            val omissionMargin = if (hasRightContext) {
                config.pureOmissionWithRightPromotionMarginNats
            } else {
                config.pureOmissionLeftOnlyPromotionMarginNats
            }
            effectivePromotionMargin = maxOf(effectivePromotionMargin, omissionMargin)
        }
        val rawLmDelta = challenger.lmScore - incumbent.lmScore
        val pureOmissionMinLm = if (hasRightContext) {
            config.pureOmissionWithRightMinLmAdvantageNats
        } else {
            config.pureOmissionLeftOnlyMinLmAdvantageNats
        }
        val failedLmFloor = (applyCleanGate && rawLmDelta < config.cleanMinLmAdvantageNats) ||
            (isShortLiteralHiraganaIncumbent && rawLmDelta < config.shortLiteralHiraganaMinLmAdvantageNats) ||
            (applyPureOmissionGuard && rawLmDelta < pureOmissionMinLm)
        if (failedLmFloor) return false
        return !(effectivePromotionMargin > 0f && challenger.finalScore < incumbent.finalScore + effectivePromotionMargin)
    }

    internal fun lengthPenaltyPhi(extraChars: Int): Float =
        if (extraChars <= 0) 0f else sqrt(extraChars.toFloat())
}

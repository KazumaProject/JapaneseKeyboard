package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_EXACT_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_LITERAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KATAKANA
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_READING_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TEXT_MACRO
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_TEMPLATE
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassFlags
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable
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
     *   candidate to challenge a clean or omission-only incumbent (pure omission homophones remain active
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
         * Minimum dictionary cost improvement required for a verified neural correction to
         * win with a small LM lead. Also required for a one-kana substitution in an otherwise
         * identical word, even with a large LM lead.
         *
         * Because [JointCandidatePoolBuilder] already adds `+1800 * editCount` to Layer B's
         * Viterbi cost, exceeding `1500` requires at least `3300` raw Viterbi improvement for a
         * 1-character edit (e.g. `こんちは`: clean `根治は`/`こんちは` ~9204 vs `こんにちは`
         * calibrated 6413 = `-2791`), while genuinely clean words (`平米`, `布で`, `字を書く`,
         * `ありがとう`) never yield a lower calibrated Viterbi cost for a typo edit.
         */
        val layerBStrongViterbiImprovement: Int = 1500,
        /**
         * Minimum raw Nazuna LM advantage above `bestReferenceLm` still required when a verified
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
         * Uniform stability margin and raw LM floor under `standard` style when Layer A's clean
         * Rank #1 incumbent is already an all-hiragana exact-reading word (`length >= 4`, e.g.
         * `おすすめ`, `おすすめの`, `おすすめで`, `ありがとう`, `ください`, `できる`) with no right
         * context. Prevents context-dependent wobble where Nazuna flips a hiragana-default word to
         * kanji at line-start or after some left contexts (`L=""`, `これは`, `本当に`) while
         * leaving it hiragana after others (`東京の`, `ランチの`, `ここ`).
         */
        val standardHiraganaIncumbentPromotionMarginNats: Float = 3.50f,
        val standardHiraganaIncumbentMinLmAdvantageNats: Float = 4.20f,
        /**
         * Moderate word-list-free character-script prior (nats) applied ONLY when the user
         * explicitly selects `formal` (more kanji) or `kana` (more hiragana), Layer A's clean
         * Rank #1 incumbent does not already match that script, and a clean same-reading variant
         * within [explicitStyleMaxViterbiDeltaUnits] exists. Keeps explicit style consistent
         * across noisy/short left contexts (`L=""`, `ここ`, `庭に`) without overriding strong
         * semantic wins by non-kanji words (`贅沢で` + `りっち` -> `リッチ`) or promoting distant
         * homophones/ateji (`ほんの` + `さっき` -> `数奇`, `素敵那`).
         */
        val formalKanjiStylePriorNats: Float = 0.95f,
        val kanaHiraganaStylePriorNats: Float = 0.95f,
        val explicitStylePromotionMarginNats: Float = 0.05f,
        val explicitStyleMaxViterbiDeltaUnits: Float = 2.0f,
        val formalExplicitStyleMinLmDeltaNats: Float = -0.60f,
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
        /**
         * Layer 3 LM naturalness pruning gate for Rank #2+ candidates. Never prunes Rank #1,
         * user/learned/template/macro entries, standalone unigrams, literal kana echoes, or
         * numeral orthography twins of kept candidates.
         */
        val enableLmNaturalnessGate: Boolean = true,
        val lmHardPruneBaseNats: Float = 10.5f,
        val lmHardPrunePerCharNats: Float = 0.25f,
        val lmJointPruneNats: Float = 6.5f,
        val lmJointPrunePerCharNats: Float = 0.20f,
        val lmJointPruneMinViterbiDelta: Int = 1500,
        val lmShortWordExtraNats: Float = 3.5f,
        val lmSuppressedTypoPruneNats: Float = 4.0f,
        val lmHardPruneMaxViterbiAdvantage: Int = 500,
        /**
         * Layer 3 semantic collocation gate (Rule 3A same-prefix + Rule 3B same-suffix tail log-prob).
         * Requires Kanji on BOTH sides of the differing span and excludes proper nouns, protected
         * origins, literal kana echoes, standalone unigrams, and numeral orthography twins.
         */
        val enableLmCollocationGate: Boolean = true,
        val lmCollocationSamePrefixMinGapNats: Float = 5.5f,
        val lmCollocationSamePrefixDoubleLoserMinGapNats: Float = 3.8f,
        val lmCollocationSamePrefixDoubleLoserGlobalGapNats: Float = 7.0f,
        val lmCollocationSameSuffixMinTailGapNats: Float = 5.0f,
        val lmCollocationSameSuffixMinFullGapNats: Float = 5.5f,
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

    /**
     * Zero-IPC helper returning `true` when [leftContext] ends mid-sentence (non-empty after
     * trimming trailing whitespace and not ending at a sentence/clause boundary or opening bracket).
     */
    fun hasMidSentenceLeftContext(leftContext: String): Boolean {
        val trimmed = leftContext.trimEnd()
        if (trimmed.isEmpty()) return false
        return trimmed.last() !in WEAK_LEFT_BOUNDARY_CHARS
    }

    internal const val CASE_PARTICLES: String = "をがにでへ"
    private const val EXCLUDED_PREV_CHARS_3A: String = "をがにでへ、。！？「」『』（）・ "

    private fun isCopulaDeAt(s: String, idx: Int): Boolean {
        if (idx < 0 || idx >= s.length || s[idx] != 'で' || idx + 1 >= s.length) return false
        val next = s[idx + 1]
        return next == 'す' || next == 'し' || next == 'は' || next == 'も'
    }

    private fun isKanjiOrKatakana(ch: Char): Boolean =
        ch in '\u4E00'..'\u9FFF' || ch == '々' || ch in '\u30A1'..'\u30F6' || ch == 'ー'

    internal fun isDominatedBySamePrefixCollocation(
        refSurface: String,
        candSurface: String,
        pairGap: Float,
        globalGap: Float,
        config: Config,
    ): Boolean {
        val minLen = minOf(refSurface.length, candSurface.length)
        var lcpLen = 0
        while (lcpLen < minLen && refSurface[lcpLen] == candSurface[lcpLen]) lcpLen++
        if (lcpLen < 2 || lcpLen >= refSurface.length || lcpLen >= candSurface.length) return false
        val partChar = candSurface[lcpLen - 1]
        if (partChar !in CASE_PARTICLES || isCopulaDeAt(candSurface, lcpLen - 1)) return false
        if (candSurface[lcpLen - 2] in EXCLUDED_PREV_CHARS_3A) return false
        val maxLcs = minOf(refSurface.length - lcpLen, candSurface.length - lcpLen)
        var lcsLen = 0
        while (lcsLen < maxLcs &&
            refSurface[refSurface.length - 1 - lcsLen] == candSurface[candSurface.length - 1 - lcsLen]
        ) {
            lcsLen++
        }
        if (lcsLen > 0) {
            val lcsStart = candSurface.length - lcsLen
            var p = 0
            while (p < lcsLen && isKanjiOrKatakana(candSurface[lcsStart + p])) p++
            if (p < lcsLen) {
                val cPos = lcsStart + p
                if (candSurface[cPos] in CASE_PARTICLES && !isCopulaDeAt(candSurface, cPos)) {
                    return false
                }
            }
        }
        val diffRef = refSurface.substring(lcpLen, refSurface.length - lcsLen)
        val diffCand = candSurface.substring(lcpLen, candSurface.length - lcsLen)
        if (!containsKanji(diffRef) || !containsKanji(diffCand)) return false
        return pairGap >= config.lmCollocationSamePrefixMinGapNats ||
            (pairGap >= config.lmCollocationSamePrefixDoubleLoserMinGapNats &&
                globalGap >= config.lmCollocationSamePrefixDoubleLoserGlobalGapNats)
    }

    internal fun isDominatedBySameSuffixTailCollocation(
        refSurface: String,
        candSurface: String,
        refSpan: CandidateTokenLogProbs?,
        candSpan: CandidateTokenLogProbs?,
        pairGap: Float,
        config: Config,
    ): Boolean {
        if (refSpan == null || candSpan == null) return false
        if (pairGap < config.lmCollocationSameSuffixMinFullGapNats) return false
        val minLen = minOf(refSurface.length, candSurface.length)
        var lcpLen = 0
        while (lcpLen < minLen && refSurface[lcpLen] == candSurface[lcpLen]) lcpLen++
        val maxLcs = minOf(refSurface.length - lcpLen, candSurface.length - lcpLen)
        var lcsLen = 0
        while (lcsLen < maxLcs &&
            refSurface[refSurface.length - 1 - lcsLen] == candSurface[candSurface.length - 1 - lcsLen]
        ) {
            lcsLen++
        }
        if (lcsLen < 2) return false
        val candLcsStart = candSurface.length - lcsLen
        var pRel = 0
        while (pRel < lcsLen && isKanjiOrKatakana(candSurface[candLcsStart + pRel])) pRel++
        if (pRel >= lcsLen - 1) return false
        val partPos = candLcsStart + pRel
        if (candSurface[partPos] !in CASE_PARTICLES || isCopulaDeAt(candSurface, partPos)) return false
        val tailLen = lcsLen - (pRel + 1)
        if (tailLen < 2 && !containsKanji(candSurface.substring(candSurface.length - tailLen))) return false
        val diffRef = refSurface.substring(lcpLen, refSurface.length - lcsLen)
        val diffCand = candSurface.substring(lcpLen, candSurface.length - lcsLen)
        if (!containsKanji(diffRef) || !containsKanji(diffCand)) return false
        val tailLpRef = refSpan.exactTailLogProbFrom(refSurface.length - tailLen) ?: return false
        val tailLpCand = candSpan.exactTailLogProbFrom(candSurface.length - tailLen) ?: return false
        return (tailLpRef - tailLpCand) >= config.lmCollocationSameSuffixMinTailGapNats
    }

    private fun isHiragana(ch: Char): Boolean = ch in '\u3041'..'\u3096' || ch == 'ー'

    internal fun isAllHiragana(text: String): Boolean = text.isNotEmpty() && text.all(::isHiragana)

    internal fun isAllKatakana(text: String): Boolean =
        text.isNotEmpty() && text.all { ch -> ch in '\u30A1'..'\u30F6' || ch == 'ー' }

    private fun isKanji(ch: Char): Boolean = ch in '\u4E00'..'\u9FFF' || ch == '々'

    internal fun containsKanji(text: String): Boolean = text.any(::isKanji)

    private enum class NotationStyle {
        STANDARD,
        FORMAL,
        KANA,
        NONE,
    }

    private fun parseNotationStyle(style: String): NotationStyle = when (style.trim().lowercase()) {
        "formal", "kanji", "hard", "硬め", "表記:硬め", "[表記:硬め]" -> NotationStyle.FORMAL
        "kana", "soft", "hiragana", "かな", "表記:かな", "[表記:かな]" -> NotationStyle.KANA
        "none", "default", "neutral", "なし" -> NotationStyle.NONE
        else -> NotationStyle.STANDARD
    }

    internal fun isShortFormalReading(style: String, input: String): Boolean =
        input.length in 1..SHORT_KANA_GUARD_MAX_LENGTH &&
            parseNotationStyle(style) == NotationStyle.FORMAL && isAllHiragana(input)

    private fun isAllKanji(text: String): Boolean = text.isNotEmpty() && text.all(::isKanji)

    /**
     * A formal prompt can prefer a different word merely because it is written in kanji.
     * When short, unedited homophones have different dictionary parts of speech, score
     * their context with the standard prompt. The requested orthography prior still
     * applies in fusion. Keep the formal prompt for matching or unknown parts of speech
     * and mixed-script spellings, where okurigana may be shared by inflected forms.
     */
    internal fun contextualModelStyle(
        style: String,
        input: String,
        candidates: List<RerankCandidateInput>,
        hasExternalContext: Boolean,
        config: Config,
    ): String {
        if (!hasExternalContext || !isShortFormalReading(style, input)) return style
        val first = candidates.firstOrNull() ?: return style
        if (first.isUserOrLearnedExact || first.reading != input ||
            classifyChannel(first) != EditChannel.CLEAN
        ) return style
        val pos = first.candidate.leftId ?: return style
        if (pos <= 0 || pos != first.candidate.rightId) return style
        val kanji = isAllKanji(first.surface)
        if (!kanji && first.surface != input && !isAllKatakana(first.surface)) return style

        // Compare the first plausible alternative in the other script. An unrelated
        // lower-ranked homophone must not override a genuine spelling pair.
        val maxDelta = (config.explicitStyleMaxViterbiDeltaUnits * 1000f).toInt()
        for (i in 1 until candidates.size) {
            val other = candidates[i]
            if (other.reading != input || other.isUserOrLearnedExact ||
                classifyChannel(other) != EditChannel.CLEAN ||
                other.viterbiCost - first.viterbiCost > maxDelta
            ) continue
            val oppositeScript = if (kanji) {
                other.surface == input || isAllKatakana(other.surface)
            } else {
                isAllKanji(other.surface)
            }
            if (!oppositeScript) continue
            val otherPos = other.candidate.leftId ?: return style
            return if (otherPos > 0 && otherPos == other.candidate.rightId && pos != otherPos) "standard" else style
        }
        return style
    }

    private const val SYNTHETIC_KANA_ECHO_SCORE: Int = 6000

    private val EXPLICIT_STYLE_POOL_TYPES: Set<Byte> = setOf(
        CANDIDATE_TYPE_CONVERSION,
        CANDIDATE_TYPE_EXACT_DICTIONARY,
        CANDIDATE_TYPE_KANA_LITERAL,
        CANDIDATE_TYPE_KATAKANA,
        CANDIDATE_TYPE_READING_CORRECTION,
    )

    private fun isSyntheticKanaEcho(cand: Candidate): Boolean =
        (cand.type == CANDIDATE_TYPE_KANA_LITERAL || cand.type == CANDIDATE_TYPE_KATAKANA) &&
            cand.score == SYNTHETIC_KANA_ECHO_SCORE &&
            cand.leftId == null &&
            cand.rightId == null

    /**
     * Returns `true` when [style] requests an explicit script direction (`formal` or `kana`),
     * the clean Rank #1 candidate does not already match that script, and a plausible clean
     * same-reading candidate within the first [limit] eligible candidates matches it.
     *
     * Used by the IME zero-context short-word fast path so explicit styles still run at
     * line-start for short words outside `NumeralCounterOrthography` (e.g. `ばら` -> `薔薇`),
     * while preserving 0ms skipping under `standard` / `none`.
     */
    fun hasExplicitStyleScriptPairInTopCandidates(
        candidates: List<Candidate>,
        style: String,
        reading: String = "",
        limit: Int = 5,
        config: Config = Config(),
    ): Boolean {
        val notationStyle = parseNotationStyle(style)
        if (notationStyle != NotationStyle.FORMAL && notationStyle != NotationStyle.KANA) return false
        if (candidates.size < 2 || limit < 2) return false
        val top = candidates[0]
        if (top.correctionMask != 0 || top.string.isBlank() || top.type !in EXPLICIT_STYLE_POOL_TYPES || isSyntheticKanaEcho(top)) {
            return false
        }
        val incumbentNeedsSwap = when (notationStyle) {
            NotationStyle.FORMAL -> !containsKanji(top.string)
            NotationStyle.KANA -> !isAllHiragana(top.string)
            else -> false
        }
        if (!incumbentNeedsSwap) return false
        val maxVitDelta = (config.explicitStyleMaxViterbiDeltaUnits * 1000f).toInt()
        var eligibleSeen = 1
        for (i in 1 until candidates.size) {
            val c = candidates[i]
            if (c.type !in EXPLICIT_STYLE_POOL_TYPES || isSyntheticKanaEcho(c) || c.string.isBlank()) continue
            if (c.correctionMask != 0) continue
            if (reading.isNotEmpty() && c.length.toInt() != reading.length) continue
            if (reading.isNotEmpty() && !c.yomi.isNullOrEmpty() && c.yomi != reading) continue
            eligibleSeen++
            if (c.score - top.score <= maxVitDelta) {
                val matchesTarget = when (notationStyle) {
                    NotationStyle.FORMAL -> containsKanji(c.string)
                    NotationStyle.KANA -> isAllHiragana(c.string)
                    else -> false
                }
                if (matchesTarget) return true
            }
            if (eligibleSeen >= limit) break
        }
        return false
    }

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

    data class FusionResult(
        val ranked: List<FusedCandidate>,
        val prunedSurfaces: Set<String>,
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

    // Match the same one-kana substitution in the displayed text and in the reading.
    // This distinguishes 自分でして。 / 自分でした。 from unrelated kanji conversions.
    private fun isKanaSubstitution(a: RerankCandidateInput, b: RerankCandidateInput): Boolean {
        if (a.surface.length != b.surface.length || a.reading.length != b.reading.length) return false
        val i = a.surface.indices.firstOrNull { a.surface[it] != b.surface[it] } ?: return false
        if (a.surface[i] !in 'ぁ'..'ゖ' || b.surface[i] !in 'ぁ'..'ゖ' ||
            !a.surface.regionMatches(i + 1, b.surface, i + 1, a.surface.lastIndex - i)
        ) return false
        val j = a.reading.indices.firstOrNull { a.reading[it] != b.reading[it] } ?: return false
        return a.reading[j] == a.surface[i] && b.reading[j] == b.surface[i] &&
            a.reading.regionMatches(j + 1, b.reading, j + 1, a.reading.lastIndex - j)
    }

    fun fuseAndRank(
        candidates: List<RerankCandidateInput>,
        lmScores: FloatArray,
        config: Config = Config(),
        hasExternalContext: Boolean = false,
        rawInputLength: Int = candidates.firstOrNull()?.reading?.length ?: 0,
        hasRightContext: Boolean = false,
        learningStrength: LearningStrength = LearningStrength.HIGH,
        style: String = "standard",
        posClassTable: PosClassTable? = null,
    ): List<FusedCandidate>? = fuseAndRankWithPruning(
        candidates = candidates,
        lmScores = lmScores,
        config = config,
        hasExternalContext = hasExternalContext,
        rawInputLength = rawInputLength,
        hasRightContext = hasRightContext,
        learningStrength = learningStrength,
        style = style,
        posClassTable = posClassTable,
    )?.ranked

    fun fuseAndRankWithPruning(
        candidates: List<RerankCandidateInput>,
        lmScores: FloatArray,
        config: Config = Config(),
        hasExternalContext: Boolean = false,
        rawInputLength: Int = candidates.firstOrNull()?.reading?.length ?: 0,
        hasRightContext: Boolean = false,
        learningStrength: LearningStrength = LearningStrength.HIGH,
        style: String = "standard",
        posClassTable: PosClassTable? = null,
        tokenLogProbs: List<CandidateTokenLogProbs?> = emptyList(),
    ): FusionResult? {
        if (candidates.isEmpty() || lmScores.size != candidates.size) return null
        for (s in lmScores) {
            if (s.isNaN() || s.isInfinite()) return null
        }

        val hasAnyContext = hasExternalContext || hasRightContext
        fun isPinnedExact(c: RerankCandidateInput): Boolean =
            c.isUserOrLearnedExact &&
                !(c.isLearnedExactOnly && hasAnyContext && learningStrength != LearningStrength.HIGH)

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
            hypChannels[hCursor] = classifyChannel(candidates[i])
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

        fun isRewrite(i: Int) = hypChannels[i] == EditChannel.LAYER_B_NEURAL ||
            hypInputs[i].candidate.correctionMask and ConversionCorrection.JAPANESE_FLICK != 0

        // A diagonal flick can put the substitution first. Look for an unedited path to
        // that surface or the same word with the typed kana before comparing LM scores.
        val firstIdx = candidates.indexOfFirst { !isPinnedExact(it) }
        var incumbentIdx = firstIdx
        if (firstIdx >= 0 && isRewrite(firstIdx) &&
            hypInputs[firstIdx].candidate.correctionMask and ConversionCorrection.TAIL_PREDICTION == 0
        ) {
            val first = hypInputs[firstIdx]
            for (i in hypInputs.indices) {
                val isReference = hypChannels[i] == EditChannel.PURE_OMISSION ||
                    (hypIsPrimary[i] && hypChannels[i] == EditChannel.CLEAN)
                if (!isReference || isPinnedExact(hypInputs[i])) continue
                if (first.surface == hypInputs[i].surface) {
                    incumbentIdx = i
                    break
                }
                if (incumbentIdx == firstIdx && isKanaSubstitution(first, hypInputs[i])) incumbentIdx = i
            }
        }
        val incumbent = hypInputs.getOrNull(incumbentIdx)
        val incumbentIsClean = incumbentIdx >= 0 && hypChannels[incumbentIdx] == EditChannel.CLEAN
        val incumbentIsOmission = incumbentIdx >= 0 && hypChannels[incumbentIdx] == EditChannel.PURE_OMISSION
        val incumbentLm = if (incumbentIdx >= 0) hypLmScores[incumbentIdx] else Float.NEGATIVE_INFINITY

        // Compare corrections against the two best distinct uncorrected surfaces, including
        // alternate hypotheses. For an omission-only incumbent, both literal and omission-only
        // readings are valid references. A clean incumbent retains its stricter reference set.
        val guardTypos = incumbentIsClean || incumbentIsOmission
        var minReferenceVit = Int.MAX_VALUE
        var bestReferenceLm = incumbentLm
        var bestReferenceSurface: String? = if (guardTypos) incumbent?.surface else null
        var secondBestReferenceLm = Float.NEGATIVE_INFINITY
        if (guardTypos) {
            for (i in 0 until totalHypotheses) {
                if (hypChannels[i] == EditChannel.CLEAN ||
                    (incumbentIsOmission && hypChannels[i] == EditChannel.PURE_OMISSION)
                ) {
                    minReferenceVit = minOf(minReferenceVit, hypInputs[i].viterbiCost)
                    val surf = hypInputs[i].surface
                    val lm = hypLmScores[i]
                    if (lm > bestReferenceLm) {
                        if (bestReferenceSurface != null && bestReferenceSurface != surf) {
                            secondBestReferenceLm = maxOf(secondBestReferenceLm, bestReferenceLm)
                        }
                        bestReferenceLm = lm
                        bestReferenceSurface = surf
                    } else if (surf != bestReferenceSurface && lm > secondBestReferenceLm) {
                        secondBestReferenceLm = lm
                    }
                }
            }
        }

        // Exclude a contender's own surface so a costly clean parse of 空いた cannot
        // block its own verified correction. Strong dictionary improvements can also win
        // with a smaller LM lead.
        val activeIndices = ArrayList<Int>(totalHypotheses)
        val suppressedIndices = ArrayList<Int>()
        var manualSurfaces: MutableSet<String>? = null
        for (i in 0 until totalHypotheses) {
            val c = hypInputs[i]
            val ch = hypChannels[i]
            val isAltOfCleanIncumbent = !hypIsPrimary[i] &&
                incumbentIsClean &&
                incumbent != null &&
                c.surface == incumbent.surface
            val competingReferenceLm = if (c.surface == bestReferenceSurface) {
                secondBestReferenceLm
            } else {
                bestReferenceLm
            }
            // A common alternative inflection can have a large LM lead even when
            // the dictionary only weakly prefers the substitution. Require both signals.
            val maxExcess = if (guardTypos && incumbent != null &&
                isRewrite(i) && isKanaSubstitution(incumbent, c)
            ) {
                -config.layerBStrongViterbiImprovement
            } else {
                config.cleanTypoMaxViterbiExcess
            }
            val canRescueByLm = incumbent != null &&
                !isAltOfCleanIncumbent &&
                competingReferenceLm > Float.NEGATIVE_INFINITY &&
                hypLmScores[i] >= competingReferenceLm + config.cleanTypoNatGate &&
                c.viterbiCost <= incumbent.viterbiCost + maxExcess
            val canRescueStrongLayerB = incumbent != null &&
                ch == EditChannel.LAYER_B_NEURAL &&
                minReferenceVit != Int.MAX_VALUE &&
                c.viterbiCost <= minReferenceVit - config.layerBStrongViterbiImprovement &&
                competingReferenceLm > Float.NEGATIVE_INFINITY &&
                hypLmScores[i] >= competingReferenceLm + config.layerBStrongViterbiMinLmAdvantageNats
            // Restoring a modifier (しゆ → しゅ) does not justify a second, unrelated
            // substitution (して → した). Leave ordinary completions and homophones eligible.
            val requiresRescue = when {
                incumbentIsClean -> ch != EditChannel.CLEAN &&
                    !(hasExternalContext && ch == EditChannel.PURE_OMISSION)
                incumbentIsOmission -> isRewrite(i) && incumbent != null &&
                    c.surface != incumbent.surface && c.reading != incumbent.reading
                else -> false
            }
            // Manual corrections do not set the score baseline for automatic
            // selection or pruning. Remember which also meet the usual evidence
            // threshold, including corrections with a dictionary equivalent.
            val manualOnly = c.suggestionOnly || (c.protectLexicalEnding && !incumbentIsClean)
            if (manualOnly && !isAltOfCleanIncumbent && (canRescueByLm || canRescueStrongLayerB)) {
                if (manualSurfaces == null) manualSurfaces = HashSet()
                manualSurfaces.add(c.surface)
            }
            val suppress = isAltOfCleanIncumbent || manualOnly || (
                requiresRescue &&
                    !isPinnedExact(c) &&
                    !canRescueByLm &&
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
            incumbentIsClean -> config.betaVitCleanSentence
            else -> config.betaVitNoisy
        }

        val notationStyle = parseNotationStyle(style)
        val incumbentReading = incumbent?.reading
        val incumbentNeedsExplicitScriptSwap = incumbent != null &&
            incumbentIsClean &&
            when (notationStyle) {
                NotationStyle.FORMAL -> !containsKanji(incumbent.surface)
                NotationStyle.KANA -> !isAllHiragana(incumbent.surface)
                else -> false
            }
        var hasEligibleExplicitScriptTarget = false
        if (incumbentNeedsExplicitScriptSwap && incumbentReading != null) {
            for (i in activeIndices) {
                if (hypChannels[i] != EditChannel.CLEAN) continue
                val c = hypInputs[i]
                if (c.reading != incumbentReading) continue
                val deltaVit = ((c.viterbiCost - minActiveVit).coerceAtLeast(0)) / 1000.0f
                if (deltaVit > config.explicitStyleMaxViterbiDeltaUnits) continue
                val matchesTarget = when (notationStyle) {
                    NotationStyle.FORMAL -> containsKanji(c.surface)
                    NotationStyle.KANA -> isAllHiragana(c.surface)
                    else -> false
                }
                if (matchesTarget) {
                    hasEligibleExplicitScriptTarget = true
                    break
                }
            }
        }
        val applyExplicitScriptPrior = incumbentNeedsExplicitScriptSwap && hasEligibleExplicitScriptTarget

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
            val scriptStylePrior = if (
                applyExplicitScriptPrior &&
                ch == EditChannel.CLEAN &&
                c.reading == incumbentReading &&
                deltaVitUnits <= config.explicitStyleMaxViterbiDeltaUnits
            ) {
                when (notationStyle) {
                    NotationStyle.FORMAL -> if (containsKanji(c.surface)) config.formalKanjiStylePriorNats else 0f
                    NotationStyle.KANA -> if (isAllHiragana(c.surface)) config.kanaHiraganaStylePriorNats else 0f
                    else -> 0f
                }
            } else {
                0f
            }
            val finalScore = config.wLm * hypLmScores[i] +
                scriptStylePrior -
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
                // Arabic and kanji spellings of a counter share one meaning. At a sentence
                // boundary, compare homophones (e.g. 一意) against
                // the stronger spelling of that meaning (1位 / 一位). The user's numeral
                // preference still decides which spelling is displayed after reranking.
                val numeralTwin = if (incumbentIsClean && !hasAnyContext &&
                    NumeralCounterOrthography.mayContainNumeralChar(incumbent.surface)
                ) {
                    unProtected.firstOrNull { other ->
                        other.channel == EditChannel.CLEAN &&
                            other.input.reading == incumbent.reading &&
                            NumeralCounterOrthography.isNumeralOrthographyPair(
                                incumbent.surface, other.input.surface, incumbent.reading,
                            )
                    }
                } else null
                // The kana preference is a spelling choice. Without surrounding
                // context, keep an exact initial particle + predicate together
                // when both its written and kana spellings are in the dictionary.
                val particle = incumbent.candidate.leftId
                val hasParticleSpellingPair = !hasAnyContext && applyExplicitScriptPrior &&
                    notationStyle == NotationStyle.KANA && incumbent.candidate.initialParticleDiscount > 0 &&
                    particle != null && particle > 0 && incumbent.reading.length == rawInputLength &&
                    unProtected.any { other ->
                        other.channel == EditChannel.CLEAN && other.input.reading == incumbent.reading &&
                            other.input.surface == incumbent.reading && other.input.candidate.leftId == particle &&
                            other.input.candidate.rightId != null && other.input.predictedExtraChars == 0 &&
                            other.zVit <= config.explicitStyleMaxViterbiDeltaUnits
                    }
                var winnerIdx: Int? = null
                var blockedStandardKanjiVariant = false
                for (candidateIdx in 0 until incIdx) {
                    val challenger = unProtected[candidateIdx]
                    // Keep the same LM and Viterbi baselines for lower choices.
                    // Veto only promotion over the intact dictionary reading.
                    if (challenger.input.protectLexicalEnding) continue
                    val word = challenger.input.candidate
                    if (hasParticleSpellingPair && challenger.channel == EditChannel.CLEAN &&
                        challenger.input.reading == incumbent.reading && challenger.input.predictedExtraChars == 0 &&
                        !challenger.input.isUserOrLearnedExact && !word.hasProperNounPerson &&
                        word.type == CANDIDATE_TYPE_CONVERSION && word.leftId != null &&
                        word.leftId != particle && word.leftId == word.rightId && containsKanji(challenger.input.surface)
                    ) continue
                    // If a higher-scoring clean kanji challenger was held back by the standard
                    // hiragana-incumbent stability guard (e.g. `お勧めの` over `おすすめの`), skip
                    // lower-scoring same-reading non-kanji stylistic variants (`オススメの`) while
                    // still evaluating other kanji challengers (`公開の` after blocked `後悔の`)
                    // against their own kanji guard as well as different-reading corrections
                    // (`PURE_OMISSION` `合計の` for `こうけいの`).
                    if (blockedStandardKanjiVariant &&
                        challenger.channel == EditChannel.CLEAN &&
                        challenger.input.reading == incumbentCandidate.input.reading &&
                        !containsKanji(challenger.input.surface)
                    ) {
                        continue
                    }
                    // A homophone or literal kana is not a numeral spelling change.
                    // Require the normal clean margin even under an explicit script style.
                    val competesWithNumeral = numeralTwin != null &&
                        challenger.channel == EditChannel.CLEAN &&
                        challenger.input.reading == incumbent.reading &&
                        challenger.input.surface != numeralTwin.input.surface &&
                        challenger.input.surface != incumbent.surface
                    val reference = if (competesWithNumeral &&
                        numeralTwin != null && numeralTwin.finalScore > incumbentCandidate.finalScore
                    ) numeralTwin else incumbentCandidate
                    val sharedContext = !hasAnyContext && !competesWithNumeral &&
                        incumbentIsClean && challenger.channel == EditChannel.CLEAN &&
                        challenger.input.reading.length == rawInputLength &&
                        hasSharedPhraseContext(incumbent, challenger.input)
                    if (canPromoteChallengerOverIncumbent(
                            challenger = challenger,
                            incumbent = reference,
                            incumbentIsClean = incumbentIsClean,
                            hasExternalContext = hasExternalContext || sharedContext,
                            hasRightContext = hasRightContext,
                            rawInputLength = rawInputLength,
                            config = config,
                            notationStyle = if (competesWithNumeral) NotationStyle.STANDARD else notationStyle,
                        )
                    ) {
                        winnerIdx = candidateIdx
                        break
                    }
                    if (isStandardLongHiraganaKanjiGuard(
                            challenger = challenger,
                            incumbent = incumbentCandidate,
                            incumbentIsClean = incumbentIsClean,
                            hasRightContext = hasRightContext,
                            rawInputLength = rawInputLength,
                            notationStyle = notationStyle,
                        )
                    ) {
                        blockedStandardKanjiVariant = true
                    }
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
        // Move only surviving choices. Preserve the automatic winner, pinned
        // entries, and all exclusions from the normal naturalness gate.
        fun placeManualChoices(ranked: List<FusedCandidate>): List<FusedCandidate> {
            val eligible = manualSurfaces ?: return ranked
            val fixed = maxOf(1, protectedExact.size)
            if (ranked.size <= fixed + 1) return ranked
            val rest = ranked.subList(fixed, ranked.size)
            val (suggestions, others) = rest.partition { it.input.surface in eligible }
            if (suggestions.isEmpty()) return ranked
            return ranked.take(fixed) + suggestions + others
        }
        if (!config.enableLmNaturalnessGate || combined.size <= 1) {
            return FusionResult(ranked = placeManualChoices(combined), prunedSurfaces = emptySet())
        }
        val tokenSpanBySurface = if (config.enableLmCollocationGate && tokenLogProbs.size == candidates.size) {
            HashMap<String, CandidateTokenLogProbs>(candidates.size * 2).apply {
                for (i in candidates.indices) {
                    tokenLogProbs[i]?.let { put(candidates[i].surface, it) }
                }
            }
        } else {
            null
        }
        val refLm = maxOf(combined[0].lmScore, maxActiveLm)
        val refVit = minActiveVit
        val rank1 = combined[0]
        val anchorVit = if (isPinnedExact(rank1.input)) minActiveVit else rank1.input.viterbiCost
        val kept = ArrayList<FusedCandidate>(combined.size)
        val keptNumeralRefs = ArrayList<FusedCandidate>(4)
        val prunedSurfaces = LinkedHashSet<String>()
        kept.add(rank1)
        if (NumeralCounterOrthography.mayContainNumeralChar(rank1.input.surface)) {
            keptNumeralRefs.add(rank1)
        }

        for (idx in 1 until combined.size) {
            val item = combined[idx]
            val c = item.input
            val cand = c.candidate
            val isProtectedOrigin = c.isUserOrLearnedExact ||
                cand.type == CANDIDATE_TYPE_USER_DICTIONARY ||
                cand.type == CANDIDATE_TYPE_LEARNED_DICTIONARY ||
                cand.type == CANDIDATE_TYPE_USER_TEMPLATE ||
                cand.type == CANDIDATE_TYPE_TEXT_MACRO ||
                CandidateDictionaryOrigin.USER_DICTIONARY in cand.dictionaryOrigins ||
                CandidateDictionaryOrigin.LEARNED_DICTIONARY in cand.dictionaryOrigins ||
                CandidateDictionaryOrigin.USER_TEMPLATE in cand.dictionaryOrigins
            val isLiteralKanaEcho = (c.surface == c.reading && isAllHiragana(c.surface)) ||
                cand.type == CANDIDATE_TYPE_KANA_LITERAL ||
                cand.type == CANDIDATE_TYPE_KATAKANA
            val mayHaveNumeral = NumeralCounterOrthography.mayContainNumeralChar(c.surface)
            val isNumeralTwin = mayHaveNumeral && keptNumeralRefs.any { ref ->
                NumeralCounterOrthography.isNumeralOrthographyPair(
                    surfaceA = c.surface,
                    surfaceB = ref.input.surface,
                    reading = c.reading,
                )
            }
            if (isProtectedOrigin || c.isStandaloneUnigram || isLiteralKanaEcho || isNumeralTwin) {
                kept.add(item)
                if (mayHaveNumeral) keptNumeralRefs.add(item)
                continue
            }
            val lmGap = refLm - item.lmScore
            val vitDelta = c.viterbiCost - refVit
            val isPerson = cand.hasProperNounPerson || posClassTable?.let { pct ->
                cand.leftId?.let { lid ->
                    (pct.flagsFor(lid.toInt()) and PosClassFlags.PROPER_NOUN_PERSON) != 0L
                } == true
            } == true
            val extraNats = (if (rawInputLength <= SHORT_KANA_GUARD_MAX_LENGTH) config.lmShortWordExtraNats else 0f) +
                (if (isPerson) config.lmShortWordExtraNats else 0f)
            val hardThreshold = config.lmHardPruneBaseNats + config.lmHardPrunePerCharNats * rawInputLength + extraNats
            val jointThreshold = config.lmJointPruneNats + config.lmJointPrunePerCharNats * rawInputLength + extraNats
            val isSuppressed = item.finalScore <= -1000f
            var shouldPrune = (isSuppressed && lmGap >= config.lmSuppressedTypoPruneNats) ||
                (lmGap >= hardThreshold && c.viterbiCost >= anchorVit - config.lmHardPruneMaxViterbiAdvantage) ||
                (!isPerson && lmGap >= jointThreshold && vitDelta >= config.lmJointPruneMinViterbiDelta)
            if (!shouldPrune &&
                config.enableLmCollocationGate &&
                !isPerson &&
                !isSuppressed &&
                c.viterbiCost >= anchorVit - config.lmHardPruneMaxViterbiAdvantage
            ) {
                val candSpan = tokenSpanBySurface?.get(c.surface)
                for (kIdx in kept.indices) {
                    val ref = kept[kIdx]
                    if (ref.finalScore <= -1000f || ref.lmScore <= item.lmScore) continue
                    val pairGap = ref.lmScore - item.lmScore
                    val dominated = isDominatedBySamePrefixCollocation(
                        refSurface = ref.input.surface,
                        candSurface = c.surface,
                        pairGap = pairGap,
                        globalGap = lmGap,
                        config = config,
                    ) || isDominatedBySameSuffixTailCollocation(
                        refSurface = ref.input.surface,
                        candSurface = c.surface,
                        refSpan = tokenSpanBySurface?.get(ref.input.surface),
                        candSpan = candSpan,
                        pairGap = pairGap,
                        config = config,
                    )
                    if (dominated) {
                        shouldPrune = true
                        break
                    }
                }
            }
            if (shouldPrune) {
                prunedSurfaces.add(c.surface)
            } else {
                kept.add(item)
                if (mayHaveNumeral) keptNumeralRefs.add(item)
            }
        }
        return FusionResult(ranked = placeManualChoices(kept), prunedSurfaces = prunedSurfaces)
    }

    /**
     * A sentence can supply its own context. Require a single kanji word between a
     * shared particle and a shared kana ending. Both boundaries must be unambiguous
     * in the reading, even when the caller does not collect conversion segments.
     */
    private fun hasSharedPhraseContext(a: RerankCandidateInput, b: RerankCandidateInput): Boolean {
        if (a.reading != b.reading || a.isStandaloneUnigram || b.isStandaloneUnigram ||
            a.candidate.type != CANDIDATE_TYPE_CONVERSION || b.candidate.type != CANDIDATE_TYPE_CONVERSION ||
            a.candidate.dictionaryOrigins.isNotEmpty() || b.candidate.dictionaryOrigins.isNotEmpty()
        ) return false
        val x = a.surface
        val y = b.surface
        val limit = minOf(x.length, y.length)
        if (limit <= 1 || x[0] != y[0] || x.last() != y.last() || x.last() !in 'ぁ'..'ゖ') return false

        // Match the complete differing word. Preserve the spelling of names that
        // differ only in part of a kanji compound.
        var start = 1
        while (start < limit && x[start] == y[start]) start++
        if (start == limit) return false
        val pos = start - 1
        if (pos <= 0 || x[pos] !in CASE_PARTICLES + "はも" || !isKanji(x[pos - 1]) ||
            isCopulaDeAt(x, pos) || isCopulaDeAt(y, pos)
        ) return false

        var tail = 0
        while (tail < limit - start && x[x.lastIndex - tail] == y[y.lastIndex - tail]) {
            if (x[x.lastIndex - tail] !in 'ぁ'..'ゖ') return false
            tail++
        }
        if (tail == 0 || tail == limit - start) return false
        for (i in start until x.length - tail) if (!isKanji(x[i])) return false
        for (i in start until y.length - tail) if (!isKanji(y[i])) return false

        val readingEnd = a.reading.length - tail
        if (!x.regionMatches(x.length - tail, a.reading, readingEnd, tail)) return false
        val boundary = a.reading.indexOf(x[pos])
        return boundary > 0 && boundary + 1 < readingEnd &&
            boundary == a.reading.lastIndexOf(x[pos], readingEnd - 1)
    }

    private fun isStandardLongHiraganaKanjiGuard(
        challenger: FusedCandidate,
        incumbent: FusedCandidate,
        incumbentIsClean: Boolean,
        hasRightContext: Boolean,
        rawInputLength: Int,
        notationStyle: NotationStyle,
    ): Boolean {
        val sameReadingSwap = challenger.input.reading == incumbent.input.reading
        if (!sameReadingSwap) return false
        val isNumeralPair = NumeralCounterOrthography.isNumeralOrthographyPair(
            surfaceA = challenger.input.surface,
            surfaceB = incumbent.input.surface,
            reading = challenger.input.reading,
        )
        return notationStyle == NotationStyle.STANDARD &&
            incumbentIsClean &&
            challenger.channel == EditChannel.CLEAN &&
            !hasRightContext &&
            !isNumeralPair &&
            rawInputLength > SHORT_KANA_GUARD_MAX_LENGTH &&
            incumbent.input.surface == incumbent.input.reading &&
            isAllHiragana(incumbent.input.surface) &&
            containsKanji(challenger.input.surface)
    }

    // A partial spelling change must leave some kanji intact and replace only kanji
    // with hiragana. Matching readings alone cannot establish lexical equivalence.
    private fun isPartialKanaVariant(original: RerankCandidateInput, variant: RerankCandidateInput): Boolean {
        if (original.candidate.type != CANDIDATE_TYPE_CONVERSION ||
            variant.candidate.type != CANDIDATE_TYPE_CONVERSION ||
            original.candidate.dictionaryOrigins.isNotEmpty() || variant.candidate.dictionaryOrigins.isNotEmpty()
        ) return false
        val a = original.surface
        val b = variant.surface
        if (!containsKanji(b) || NumeralCounterOrthography.mayContainNumeralChar(a)) return false
        var start = 0
        while (start < a.length && start < b.length && a[start] == b[start]) start++
        var aEnd = a.length
        var bEnd = b.length
        while (aEnd > start && bEnd > start && a[aEnd - 1] == b[bEnd - 1]) {
            aEnd--
            bEnd--
        }
        if (start == aEnd || start == bEnd) return false
        for (i in start until aEnd) if (!isKanji(a[i])) return false
        for (i in start until bEnd) if (!isHiragana(b[i])) return false
        return NumeralCounterOrthography.isOrthographyEquivalentPair(a, b, original.reading)
    }

    private fun canPromoteChallengerOverIncumbent(
        challenger: FusedCandidate,
        incumbent: FusedCandidate,
        incumbentIsClean: Boolean,
        hasExternalContext: Boolean,
        hasRightContext: Boolean,
        rawInputLength: Int,
        config: Config,
        notationStyle: NotationStyle = NotationStyle.STANDARD,
    ): Boolean {
        val rawLmDelta = challenger.lmScore - incumbent.lmScore
        val sameReadingSwap = challenger.input.reading == incumbent.input.reading
        val isNumeralPair = NumeralCounterOrthography.isNumeralOrthographyPair(
            surfaceA = challenger.input.surface,
            surfaceB = incumbent.input.surface,
            reading = challenger.input.reading,
        )
        val withinExplicitStyleVitCap = challenger.zVit <= config.explicitStyleMaxViterbiDeltaUnits
        val isExplicitStyleScriptPair = sameReadingSwap &&
            challenger.channel == EditChannel.CLEAN &&
            withinExplicitStyleVitCap &&
            (
                (notationStyle == NotationStyle.FORMAL &&
                    containsKanji(challenger.input.surface) &&
                    !containsKanji(incumbent.input.surface) &&
                    rawLmDelta >= config.formalExplicitStyleMinLmDeltaNats) ||
                    (notationStyle == NotationStyle.KANA &&
                        isAllHiragana(challenger.input.surface) &&
                        !isAllHiragana(incumbent.input.surface))
                )
        val isOrthographyPair = isNumeralPair ||
            isExplicitStyleScriptPair ||
            (notationStyle != NotationStyle.STANDARD &&
                NumeralCounterOrthography.isOrthographyEquivalentPair(
                    surfaceA = challenger.input.surface,
                    surfaceB = incumbent.input.surface,
                    reading = challenger.input.reading,
                ))
        val applyCleanGate = (incumbentIsClean || sameReadingSwap) &&
            !hasExternalContext &&
            !isOrthographyPair
        val isShortLiteralHiraganaIncumbent = incumbentIsClean &&
            !hasRightContext &&
            !isOrthographyPair &&
            rawInputLength in 1..SHORT_KANA_GUARD_MAX_LENGTH &&
            incumbent.input.surface == incumbent.input.reading &&
            isAllHiragana(incumbent.input.surface)
        // At line start, use the same standard-script stability margins for an
        // equivalent partial kana spelling far behind the dictionary's first choice.
        val dictionaryGap = (challenger.input.viterbiCost - incumbent.input.viterbiCost) / 1000f
        val stabilizePartialKana = notationStyle == NotationStyle.STANDARD &&
            !hasExternalContext && !hasRightContext && incumbentIsClean &&
            challenger.channel == EditChannel.CLEAN && sameReadingSwap && !isNumeralPair &&
            incumbent.input.reading.length == rawInputLength &&
            dictionaryGap > config.highViterbiDeltaThresholdUnits &&
            isPartialKanaVariant(incumbent.input, challenger.input)
        val applyStandardScriptGuard = stabilizePartialKana || isStandardLongHiraganaKanjiGuard(
            challenger = challenger,
            incumbent = incumbent,
            incumbentIsClean = incumbentIsClean,
            hasRightContext = hasRightContext,
            rawInputLength = rawInputLength,
            notationStyle = notationStyle,
        )
        val applyPureOmissionGuard = incumbentIsClean &&
            hasExternalContext &&
            !isOrthographyPair &&
            challenger.channel == EditChannel.PURE_OMISSION
        var effectivePromotionMargin = when {
            isExplicitStyleScriptPair -> config.explicitStylePromotionMarginNats
            isOrthographyPair -> config.orthographyPromotionMarginNats
            else -> config.minPromotionMarginNats
        }
        if (applyCleanGate) {
            // At line start, a leading case particle may be the mis-segmented reading of a
            // numeral. Keep the clean LM floor and the base fused margin for this exact split.
            val isIsolatedCounter = notationStyle == NotationStyle.KANA && !hasRightContext &&
                incumbentIsClean && challenger.channel == EditChannel.CLEAN && sameReadingSwap &&
                !incumbent.input.isStandaloneUnigram &&
                incumbent.input.candidate.type == CANDIDATE_TYPE_CONVERSION &&
                challenger.input.candidate.type == CANDIDATE_TYPE_CONVERSION &&
                incumbent.input.surface.isNotEmpty() && incumbent.input.surface[0] in CASE_PARTICLES &&
                NumeralCounterOrthography.matchesKanaCounterSplit(
                    incumbent.input.surface, challenger.input.surface, challenger.input.reading,
                )
            if (!isIsolatedCounter) {
                effectivePromotionMargin = maxOf(effectivePromotionMargin, config.cleanPromotionMarginNats)
            }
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
        if (applyStandardScriptGuard) {
            effectivePromotionMargin = maxOf(
                effectivePromotionMargin,
                config.standardHiraganaIncumbentPromotionMarginNats,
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
        val pureOmissionMinLm = if (hasRightContext) {
            config.pureOmissionWithRightMinLmAdvantageNats
        } else {
            config.pureOmissionLeftOnlyMinLmAdvantageNats
        }
        val failedLmFloor = (applyCleanGate && rawLmDelta < config.cleanMinLmAdvantageNats) ||
            (isShortLiteralHiraganaIncumbent && rawLmDelta < config.shortLiteralHiraganaMinLmAdvantageNats) ||
            (applyStandardScriptGuard && rawLmDelta < config.standardHiraganaIncumbentMinLmAdvantageNats) ||
            (applyPureOmissionGuard && rawLmDelta < pureOmissionMinLm)
        if (failedLmFloor) return false
        return !(effectivePromotionMargin > 0f && challenger.finalScore < incumbent.finalScore + effectivePromotionMargin)
    }

    internal fun lengthPenaltyPhi(extraChars: Int): Float =
        if (extraChars <= 0) 0f else sqrt(extraChars.toFloat())
}

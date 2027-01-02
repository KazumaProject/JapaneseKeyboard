package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.BigramContextReranker
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_EXACT_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_LITERAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KATAKANA
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_READING_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TEXT_MACRO
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_TEMPLATE
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CleanOmissionQuotaPolicy
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ExactInputCandidatePromotionPolicy
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.NumeralCounterOrthography
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoUserProtection
import com.kazumaproject.markdownhelperkeyboard.kana_typo.ViterbiCorrectionVerifier
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength

/**
 * Extracts and deduplicates the unified candidate pool (default max K=24, scalable up to 32) across:
 *  - Layer A non-prediction candidates (guaranteed up to [MAX_PER_BUCKET] = 4)
 *  - Layer A Tail Lattice Prediction candidates (guaranteed up to [MAX_PER_BUCKET] = 4)
 *  - Layer B Neural verified candidates (guaranteed up to [MAX_PER_BUCKET] = 4)
 *  - Phase 1b Nazuna chunk-lattice beam candidates (guaranteed up to [MAX_PER_BUCKET] = 4)
 *
 * Excludes display-only echo/utility candidates (literal hiragana, katakana, half-width katakana,
 * partial, single kanji, emoji, symbols) whose synthetic constant scores (e.g. 6000) would distort
 * scoring; those remain preserved via [mergeRerankedWithRemainder].
 *
 * When [maxTrieCharBudget] is finite, admission beyond [MIN_GUARANTEED_POOL_SIZE] tracks the exact
 * incremental non-shared prefix-trie character cost against already-admitted surfaces: short
 * homophones (16-32 words) and shared-prefix sentences enter freely while completely disjoint long
 * sentences stay latency-bounded.
 */
object JointCandidatePoolBuilder {

    const val MAX_POOL_SIZE: Int = 24
    const val MAX_PER_BUCKET: Int = 4
    const val MIN_GUARANTEED_POOL_SIZE: Int = 8
    const val INLINE_TRIE_CHAR_BUDGET: Int = 64
    const val DEEP_TRIE_CHAR_BUDGET: Int = 128

    /** Length-adaptive inline trie char budget scaling smoothly from 64 (short) to 128 (long). */
    fun inlineTrieCharBudgetFor(rawInputLength: Int): Int = when {
        rawInputLength <= 18 -> INLINE_TRIE_CHAR_BUDGET
        rawInputLength <= 32 -> 96
        else -> DEEP_TRIE_CHAR_BUDGET
    }

    private const val SYNTHETIC_KANA_ECHO_SCORE: Int = 6000
    private const val MAX_PER_SKELETON_DIVERSE_PASS: Int = 1
    private const val MAX_PER_RANK1_SKELETON_DIVERSE_PASS: Int = 2
    private const val RANK1_TWIN_MAX_VITERBI_DELTA: Int = 2500

    /**
     * Common kanji/hiragana orthography equivalence pairs that frequently cause N-best pool
     * saturation (`良く`/`よく`, `良い`/`いい`, `超え`/`越え`, `友だち`/`友達`) without introducing
     * a semantically distinct hypothesis.
     */
    private val ORTHOGRAPHY_EQUIVALENCES: Array<Pair<String, String>> = arrayOf(
        "良く" to "よく",
        "良い" to "いい",
        "友だち" to "友達",
        "ともだち" to "友達",
        "越え" to "超え",
        "下さい" to "ください",
        "出来る" to "できる",
        "出来" to "でき",
        "分かる" to "わかる",
        "行く" to "いく",
        "行か" to "いか",
        "見る" to "みる",
        "見ら" to "みら",
        "来る" to "くる",
        "言う" to "いう",
        "頂い" to "いただい",
        "頂き" to "いただき",
        "頂く" to "いただく",
        "致し" to "いたし",
        "貰っ" to "もらっ",
        "貰い" to "もらい",
        "貰う" to "もらう",
        "貰え" to "もらえ",
        "全て" to "すべて",
        "共に" to "ともに",
        "更に" to "さらに",
        "既に" to "すでに",
        "殆ど" to "ほとんど",
        "様々" to "さまざま",
        "暫く" to "しばらく",
        "直ぐ" to "すぐ",
        "丁度" to "ちょうど",
        "沢山" to "たくさん",
        "通り" to "とおり",
        "終っ" to "終わっ",
        "終る" to "終わる",
        "行な" to "行",
        "表わ" to "表",
        "現わ" to "現",
        "及び" to "および",
        "又は" to "または",
        "但し" to "ただし",
        "所謂" to "いわゆる",
        "例えば" to "たとえば",
        "因みに" to "ちなみに",
        "極めて" to "きわめて",
        "敢えて" to "あえて",
        "寧ろ" to "むしろ",
        "却って" to "かえって",
        "恐らく" to "おそらく",
        "漸く" to "ようやく",
        "従って" to "したがって",
        "於いて" to "おいて",
        "就いて" to "ついて",
        "有難う" to "ありがとう",
        "宜しく" to "よろしく",
        "綺麗" to "きれい",
        "可愛い" to "かわいい",
    )

    /**
     * Single-kanji orthography equivalences applied ONLY when neither adjacent character is a CJK
     * ideograph, protecting compound words (`事実`, `行為`, `物語`, `時間`, `場所`, `翻訳`, `程度`, `和尚`).
     */
    private val SINGLE_KANJI_ORTHOGRAPHY_EQUIVALENCES: Array<Pair<Char, String>> = arrayOf(
        '事' to "こと",
        '為' to "ため",
        '物' to "もの",
        '時' to "とき",
        '所' to "ところ",
        '訳' to "わけ",
        '筈' to "はず",
        '程' to "ほど",
        '迄' to "まで",
        '尚' to "なお",
    )

    private fun isCjkIdeograph(ch: Char): Boolean = ch in '\u4E00'..'\u9FFF' || ch == '々'

    /**
     * Trailing polite tense/negation suffixes folded during Pass 1 diversity admission so a single
     * content stem (`直します`/`直しました`/`直しません`) cannot monopolize multiple pool slots
     * before semantically distinct homophones (`治します`) enter the rerank pool.
     */
    private val TRAILING_TENSE_SUFFIXES: Array<String> = arrayOf(
        "ていません",
        "ていました",
        "ています",
        "ませんでした",
        "ました",
        "ません",
        "ます",
        "でした",
        "です",
    )

    /**
     * Computes a lightweight normalized skeleton key for [surface] used only to prioritize
     * semantically distinct hypotheses before admitting minor orthography/tense duplicates.
     */
    internal fun orthographySkeleton(surface: String): String {
        if (surface.length <= 2) return surface
        var norm = surface
        for ((from, to) in ORTHOGRAPHY_EQUIVALENCES) {
            if (norm.contains(from)) {
                norm = norm.replace(from, to)
            }
        }
        var hasSingleKanjiCandidate = false
        for (i in norm.indices) {
            val ch = norm[i]
            if (SINGLE_KANJI_ORTHOGRAPHY_EQUIVALENCES.any { it.first == ch }) {
                hasSingleKanjiCandidate = true
                break
            }
        }
        if (hasSingleKanjiCandidate) {
            val sb = StringBuilder(norm.length + 4)
            for (i in norm.indices) {
                val ch = norm[i]
                val prevKanji = i > 0 && isCjkIdeograph(norm[i - 1])
                val nextKanji = i + 1 < norm.length && isCjkIdeograph(norm[i + 1])
                if (!prevKanji && !nextKanji) {
                    val replacement = SINGLE_KANJI_ORTHOGRAPHY_EQUIVALENCES.firstOrNull { it.first == ch }?.second
                    if (replacement != null) {
                        sb.append(replacement)
                        continue
                    }
                }
                sb.append(ch)
            }
            norm = sb.toString()
        }
        for (suffix in TRAILING_TENSE_SUFFIXES) {
            if (norm.length > suffix.length + 1 && norm.endsWith(suffix)) {
                norm = norm.substring(0, norm.length - suffix.length) + "§"
                break
            }
        }
        return norm
    }

    /**
     * Layer A candidate types carrying real Viterbi / dictionary / learned scores for the active reading.
     * - `CANDIDATE_TYPE_KANA_TYPO_CORRECTION` is excluded because its `Candidate.score` is a synthetic
     *   `Int.MIN_VALUE` sentinel; Layer B enters exclusively via `layerBVerified`.
     * - `CANDIDATE_TYPE_PREDICTION` (longer prefix completions such as `ログイン後` for `ろぐいん`)
     *   is excluded so prefix predictions can never displace exact-length conversions at Rank #1;
     *   incomplete typo+tail rescues enter via `TAIL_PREDICTION` (`CANDIDATE_TYPE_CONVERSION`).
     * - `CANDIDATE_TYPE_KATAKANA` / `CANDIDATE_TYPE_KANA_LITERAL`: `CandidateDisplayMerger` rewrites
     *   real Viterbi katakana conversions (`ログイン`, `シンク`, `フルート`, `パソコン`) to
     *   `CANDIDATE_TYPE_KATAKANA` while preserving their real Viterbi score & POS IDs. We MUST include
     *   those real conversions and exclude ONLY synthetic `score == 6000 && leftId == null && rightId == null`
     *   fallback echoes (`hirakanaAndKana`).
     */
    private val ELIGIBLE_POOL_TYPES: Set<Byte> = setOf(
        CANDIDATE_TYPE_CONVERSION,
        CANDIDATE_TYPE_EXACT_DICTIONARY,
        CANDIDATE_TYPE_KANA_LITERAL,
        CANDIDATE_TYPE_KATAKANA,
        CANDIDATE_TYPE_READING_CORRECTION,
        CANDIDATE_TYPE_USER_DICTIONARY,
        CANDIDATE_TYPE_LEARNED_DICTIONARY,
        CANDIDATE_TYPE_USER_TEMPLATE,
        CANDIDATE_TYPE_TEXT_MACRO,
    )

    private fun isSyntheticKanaEcho(cand: Candidate): Boolean =
        (cand.type == CANDIDATE_TYPE_KANA_LITERAL || cand.type == CANDIDATE_TYPE_KATAKANA) &&
            cand.score == SYNTHETIC_KANA_ECHO_SCORE &&
            cand.leftId == null &&
            cand.rightId == null

    fun shouldPinLearnedExactInReranker(
        learningStrength: LearningStrength,
        hasExternalContext: Boolean,
    ): Boolean = when (learningStrength) {
        LearningStrength.HIGH -> true
        LearningStrength.MEDIUM -> !hasExternalContext
        LearningStrength.LOW, LearningStrength.OFF -> false
    }

    fun buildPool(
        rawInput: String,
        layerACandidates: List<Candidate>,
        layerBVerified: List<ViterbiCorrectionVerifier.VerifiedCandidate> = emptyList(),
        maxPoolSize: Int = MAX_POOL_SIZE,
        maxPerBucket: Int = MAX_PER_BUCKET,
        beamCandidates: List<Candidate> = emptyList(),
        learningStrength: LearningStrength = LearningStrength.HIGH,
        hasExternalContext: Boolean = false,
        maxTrieCharBudget: Int = Int.MAX_VALUE,
    ): List<RerankCandidateInput> {
        if (rawInput.isEmpty() || maxPoolSize <= 0) return emptyList()

        val eligibleLayerA = layerACandidates.filter { cand ->
            cand.type in ELIGIBLE_POOL_TYPES &&
                !isSyntheticKanaEcho(cand) &&
                cand.string.isNotBlank()
        }
        val rawLayerABase = eligibleLayerA
            .filter { (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) == 0 }
        val layerATopCandidate = eligibleLayerA.firstOrNull()
        val layerATopIsTail = layerATopCandidate != null &&
            (layerATopCandidate.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
        val incumbentBase = rawLayerABase.firstOrNull()
        val incumbentBaseIsClean = !layerATopIsTail &&
            incumbentBase != null &&
            incumbentBase.correctionMask == 0
        val maxEligibleTailScore = if (incumbentBaseIsClean) {
            incumbentBase!!.score + JointCandidateFusion.DEFAULT_CLEAN_TYPO_MAX_VITERBI_EXCESS
        } else {
            Int.MAX_VALUE
        }
        val allLayerATail = eligibleLayerA
            .filter { cand ->
                (cand.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0 &&
                    cand.score <= maxEligibleTailScore
            }
        val normalizedBeamCandidates = if (beamCandidates.isNotEmpty()) {
            NumeralCounterOrthography.normalize(rawInput, beamCandidates)
        } else {
            emptyList()
        }
        val layerB = layerBVerified
            .filter { it.candidate.string.isNotBlank() }
            .take(maxPerBucket)
        // Reserve slots only for verified Layer B neural corrections whose surfaces are NOT
        // already admitted inside the unreserved base quota, so duplicate Layer B candidates
        // never shrink the base quota unnecessarily and drop diverse omissions (`大豆で`).
        // When genuinely new Layer B / competing candidates require slots, re-prioritize the base
        // list to the actual base-candidate slot budget so >= 3 clean candidates are preserved.
        val maxLayerBReserve = if (maxPoolSize >= 3) {
            if (maxPoolSize <= 5) 1 else minOf(2, maxPerBucket)
        } else {
            0
        }
        val unreservedBaseCap = if (allLayerATail.isNotEmpty()) {
            minOf(maxPerBucket, maxPoolSize)
        } else {
            maxPoolSize
        }
        val unreservedLayerABase = if (incumbentBaseIsClean) {
            CleanOmissionQuotaPolicy.prioritize(rawLayerABase, targetSlots = unreservedBaseCap)
        } else {
            rawLayerABase
        }
        val unreservedBasePrefix = HashSet<String>(unreservedBaseCap * 2).apply {
            for (i in 0 until minOf(unreservedBaseCap, unreservedLayerABase.size)) {
                add(unreservedLayerABase[i].string)
            }
        }
        val newLayerBSurfaceCount = layerB
            .asSequence()
            .map { it.candidate.string }
            .distinct()
            .count { it !in unreservedBasePrefix }
        val reservedLayerB = minOf(newLayerBSurfaceCount, maxLayerBReserve)
        val pass1CapBeforeLayerB = (maxPoolSize - reservedLayerB).coerceAtLeast(1)
        val hasCompetingPass1Buckets = allLayerATail.isNotEmpty() ||
            normalizedBeamCandidates.any { it.string.isNotBlank() && it.string !in unreservedBasePrefix }
        val baseQuotaTargetSlots = if (hasCompetingPass1Buckets) {
            minOf(maxPerBucket, pass1CapBeforeLayerB)
        } else {
            pass1CapBeforeLayerB
        }
        val allLayerABase = if (!incumbentBaseIsClean || baseQuotaTargetSlots == unreservedBaseCap) {
            unreservedLayerABase
        } else {
            CleanOmissionQuotaPolicy.prioritize(rawLayerABase, targetSlots = baseQuotaTargetSlots)
        }

        val bySurface = LinkedHashMap<String, RerankCandidateInput>(maxPoolSize * 2)
        val skeletonCounts = HashMap<String, Int>(maxPoolSize * 2)
        val deferredVariants = ArrayList<RerankCandidateInput>(maxPoolSize * 2)
        var guaranteedMinSlots = minOf(maxPoolSize, MIN_GUARANTEED_POOL_SIZE)
        var estimatedTrieChars = 0
        var rank1Skeleton: String? = null
        var rank1ViterbiCost = Int.MAX_VALUE

        fun incrementalTrieCharDelta(surface: String): Int {
            // Candidate 0 is the mandatory base spine (hoisted into prefix_tokens by reranker.cpp);
            // only incremental non-shared branching characters beyond admitted surfaces count toward
            // the branching budget so long shared-prefix sentences are not prematurely clamped to 8.
            if (bySurface.isEmpty()) return 0
            var bestLcp = 0
            for (admitted in bySurface.keys) {
                val lim = minOf(surface.length, admitted.length)
                var i = 0
                while (i < lim && surface[i] == admitted[i]) i++
                if (i > bestLcp) bestLcp = i
            }
            return (surface.length - bestLcp).coerceAtLeast(1)
        }

        val pinLearnedExact = shouldPinLearnedExactInReranker(learningStrength, hasExternalContext)
        fun offer(
            rawItem: RerankCandidateInput,
            enforceDiversity: Boolean,
            bypassCharBudget: Boolean = false,
            isBeamCandidate: Boolean = false,
        ): Boolean {
            val item = if (!pinLearnedExact && rawItem.isLearnedExactOnly) {
                rawItem.copy(isUserOrLearnedExact = false)
            } else {
                rawItem
            }
            val existing = bySurface[item.surface]
            if (existing == null) {
                if (bySurface.size >= maxPoolSize) return false
                val deltaChars = if (maxTrieCharBudget < Int.MAX_VALUE) {
                    incrementalTrieCharDelta(item.surface)
                } else {
                    0
                }
                if (!bypassCharBudget &&
                    !item.isUserOrLearnedExact &&
                    maxTrieCharBudget < Int.MAX_VALUE &&
                    bySurface.size >= guaranteedMinSlots &&
                    estimatedTrieChars + deltaChars > maxTrieCharBudget
                ) {
                    return false
                }
                val skel = orthographySkeleton(item.surface)
                if (enforceDiversity && !item.isUserOrLearnedExact && !item.isStandaloneUnigram) {
                    val allowedForSkel = if (
                        rank1Skeleton != null &&
                        skel == rank1Skeleton &&
                        item.viterbiCost <= rank1ViterbiCost + RANK1_TWIN_MAX_VITERBI_DELTA
                    ) {
                        MAX_PER_RANK1_SKELETON_DIVERSE_PASS
                    } else {
                        MAX_PER_SKELETON_DIVERSE_PASS
                    }
                    val count = skeletonCounts[skel] ?: 0
                    if (count >= allowedForSkel) {
                        deferredVariants.add(item)
                        return false
                    }
                }
                if (bySurface.isEmpty()) {
                    rank1Skeleton = skel
                    rank1ViterbiCost = item.viterbiCost
                }
                bySurface[item.surface] = item
                skeletonCounts[skel] = (skeletonCounts[skel] ?: 0) + 1
                estimatedTrieChars += deltaChars
                return true
            } else {
                val mergedProtected = existing.isUserOrLearnedExact || item.isUserOrLearnedExact
                val mergedLearnedOnly = (existing.isLearnedExactOnly || item.isLearnedExactOnly) &&
                    !(existing.isUserOrLearnedExact && !existing.isLearnedExactOnly) &&
                    !(item.isUserOrLearnedExact && !item.isLearnedExactOnly)
                val mergedStandalone = existing.isStandaloneUnigram || item.isStandaloneUnigram
                val existingChannel = JointCandidateFusion.classifyChannel(existing)
                val itemChannel = JointCandidateFusion.classifyChannel(item)
                val existingIsClean = existingChannel == JointCandidateFusion.EditChannel.CLEAN
                val itemIsClean = itemChannel == JointCandidateFusion.EditChannel.CLEAN
                // Keep a CLEAN exact-reading candidate as primary over non-CLEAN duplicates, and
                // retain distinct EditChannel routes in `alternateHypotheses` (best per channel)
                // because CLEAN / PURE_OMISSION / FLICK_OR_TAIL / LAYER_B_NEURAL have different
                // suppression rules and edit-channel penalties inside JointCandidateFusion.
                val preferNew = !existing.isUserOrLearnedExact && !isBeamCandidate && when {
                    existingIsClean && !itemIsClean -> false
                    itemIsClean && !existingIsClean -> true
                    else -> item.viterbiCost < existing.viterbiCost
                }
                fun retainAlternate(
                    existingAlts: List<RerankCandidateInput>,
                    candidateAlt: RerankCandidateInput,
                    primary: RerankCandidateInput,
                    primaryChannel: JointCandidateFusion.EditChannel,
                ): List<RerankCandidateInput> {
                    val altChannel = JointCandidateFusion.classifyChannel(candidateAlt)
                    val stripped = candidateAlt.copy(alternateHypotheses = emptyList())
                    if (altChannel == primaryChannel) {
                        // Same channel: only keep if it has a strictly lower typoChannelCost
                        // despite higher Viterbi cost (otherwise strictly dominated by primary).
                        if (stripped.typoChannelCost >= primary.typoChannelCost) return existingAlts
                    }
                    val sameChIdx = existingAlts.indexOfFirst {
                        JointCandidateFusion.classifyChannel(it) == altChannel
                    }
                    if (sameChIdx < 0) {
                        return ArrayList<RerankCandidateInput>(existingAlts.size + 1).apply {
                            addAll(existingAlts)
                            add(stripped)
                        }
                    }
                    val prev = existingAlts[sameChIdx]
                    return if (stripped.viterbiCost < prev.viterbiCost ||
                        (stripped.viterbiCost == prev.viterbiCost && stripped.typoChannelCost < prev.typoChannelCost)
                    ) {
                        ArrayList(existingAlts).apply { set(sameChIdx, stripped) }
                    } else {
                        existingAlts
                    }
                }
                val existingAlts = existing.alternateHypotheses
                bySurface[item.surface] = if (preferNew) {
                    val mergedAlts = retainAlternate(existingAlts, existing, item, itemChannel)
                    item.copy(
                        isUserOrLearnedExact = mergedProtected,
                        isStandaloneUnigram = mergedStandalone,
                        isLearnedExactOnly = mergedLearnedOnly,
                        alternateHypotheses = mergedAlts,
                    )
                } else {
                    val mergedAlts = if (!existing.isUserOrLearnedExact) {
                        retainAlternate(existingAlts, item, existing, existingChannel)
                    } else {
                        existingAlts
                    }
                    existing.copy(
                        isUserOrLearnedExact = mergedProtected,
                        isStandaloneUnigram = mergedStandalone,
                        isLearnedExactOnly = mergedLearnedOnly,
                        alternateHypotheses = mergedAlts,
                    )
                }
                return false
            }
        }

        // Pass 1: guaranteed per-bucket quota of semantically diverse candidates.
        // Preserve Layer A's own Rank #1 at pool[0] even when it is a TAIL_PREDICTION candidate
        // so JointCandidateFusion never demotes Layer A's true incumbent behind a lower-ranked
        // clean parse (`きょうはあさからあめがふっていま` -> `今日は朝から雨が降っています`).
        var tailAdded = 0
        if (layerATopIsTail) {
            if (offer(fromLayerACandidate(rawInput, layerATopCandidate!!, CandidatePoolBucket.LAYER_A_TAIL_PREDICTION), enforceDiversity = true, bypassCharBudget = true)) {
                tailAdded++
            }
        }
        var baseAdded = 0
        for (cand in allLayerABase) {
            if (baseAdded >= maxPerBucket || bySurface.size >= pass1CapBeforeLayerB) break
            if (offer(fromLayerACandidate(rawInput, cand, CandidatePoolBucket.LAYER_A_BASE), enforceDiversity = true, bypassCharBudget = true)) {
                baseAdded++
            }
        }
        for (cand in allLayerATail) {
            if (tailAdded >= maxPerBucket || bySurface.size >= pass1CapBeforeLayerB) break
            if (offer(fromLayerACandidate(rawInput, cand, CandidatePoolBucket.LAYER_A_TAIL_PREDICTION), enforceDiversity = true, bypassCharBudget = true)) {
                tailAdded++
            }
        }
        for (vc in layerB) {
            if (bySurface.size >= maxPoolSize && vc.candidate.string !in bySurface) continue
            offer(fromLayerBVerified(rawInput, vc), enforceDiversity = true, bypassCharBudget = true)
        }
        // Admit Phase 1b Nazuna chunk-beam candidates (preserving exact correctionMask bucket so
        // JointCandidateFusion enforces identical clean-input & typo-channel safeguards).
        // Whenever a beam candidate also exists anywhere in Layer A (including Rank #5..#20),
        // promote Layer A's authoritative Candidate (preserving its true Viterbi cost, standalone
        // unigram flag, proper-noun flag, and dictionary origins). For genuinely brand-new clean
        // beam candidates absent from Layer A, clamp their Viterbi cost at >= Layer A's clean
        // incumbent so they can never artificially drop `minActiveVit` below Rank #1.
        val layerABySurface = HashMap<String, Candidate>(eligibleLayerA.size * 2)
        for (c in eligibleLayerA) {
            layerABySurface.putIfAbsent(c.string, c)
        }
        var beamAdded = 0
        for (cand in normalizedBeamCandidates) {
            if (cand.string.isBlank()) continue
            if (cand.string in bySurface) continue
            if (beamAdded >= maxPerBucket || bySurface.size >= maxPoolSize) continue
            val layerAMatch = layerABySurface[cand.string]
            if (layerAMatch != null) {
                val matchIsTail = (layerAMatch.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
                val matchBucket = if (matchIsTail) {
                    CandidatePoolBucket.LAYER_A_TAIL_PREDICTION
                } else {
                    CandidatePoolBucket.LAYER_A_BASE
                }
                if (offer(fromLayerACandidate(rawInput, layerAMatch, matchBucket), enforceDiversity = true, bypassCharBudget = true, isBeamCandidate = false)) {
                    beamAdded++
                }
            } else {
                val isTail = (cand.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
                val bucket = if (isTail) {
                    CandidatePoolBucket.LAYER_A_TAIL_PREDICTION
                } else {
                    CandidatePoolBucket.LAYER_A_BASE
                }
                val safeCand = if (!isTail && cand.correctionMask == 0 && incumbentBaseIsClean && cand.score < incumbentBase!!.score) {
                    cand.copy(score = incumbentBase.score)
                } else {
                    cand
                }
                if (offer(fromLayerACandidate(rawInput, safeCand, bucket), enforceDiversity = true, bypassCharBudget = true, isBeamCandidate = true)) {
                    beamAdded++
                }
            }
        }
        // Beam candidates augment the pool and must never evict Layer A rank #5..#8 out of the
        // guaranteed floor when maxTrieCharBudget is finite.
        guaranteedMinSlots = minOf(maxPoolSize, MIN_GUARANTEED_POOL_SIZE + beamAdded)

        // Pass 2: fill remaining capacity with additional diverse Layer A tail & base candidates.
        if (bySurface.size < maxPoolSize) {
            val maxExtra = maxOf(allLayerATail.size, allLayerABase.size)
            for (i in 0 until maxExtra) {
                if (bySurface.size >= maxPoolSize) break
                if (i < allLayerATail.size) {
                    val cand = allLayerATail[i]
                    if (cand.string !in bySurface) {
                        offer(fromLayerACandidate(rawInput, cand, CandidatePoolBucket.LAYER_A_TAIL_PREDICTION), enforceDiversity = true)
                    }
                }
                if (bySurface.size >= maxPoolSize) break
                if (i < allLayerABase.size) {
                    val cand = allLayerABase[i]
                    if (cand.string !in bySurface) {
                        offer(fromLayerACandidate(rawInput, cand, CandidatePoolBucket.LAYER_A_BASE), enforceDiversity = true)
                    }
                }
            }
        }

        // Pass 3: if capacity remains, re-admit deferred orthography/tense variants (`良い`/`いい`,
        // `友達`/`友だち`, `〜ました`/`〜ます`) so Layer C can still apply style preferences.
        if (bySurface.size < maxPoolSize) {
            for (item in deferredVariants) {
                if (bySurface.size >= maxPoolSize) break
                offer(item, enforceDiversity = false)
            }
        }

        return ArrayList(bySurface.values)
    }

    private fun isPrunableRemainderCandidate(c: Candidate): Boolean {
        if (c.type != CANDIDATE_TYPE_CONVERSION && c.type != CANDIDATE_TYPE_KANA_TYPO_CORRECTION) return false
        if (c.standaloneUnigramMatched) return false
        return CandidateDictionaryOrigin.USER_DICTIONARY !in c.dictionaryOrigins &&
            CandidateDictionaryOrigin.LEARNED_DICTIONARY !in c.dictionaryOrigins &&
            CandidateDictionaryOrigin.USER_TEMPLATE !in c.dictionaryOrigins
    }

    /**
     * Places [rerankedPool] at the head of the candidate list while preserving every other
     * candidate from [originalCandidates] in its original order (deduplicating by surface string),
     * skipping prunable conversion/typo surfaces in [excludedSurfaces] so LM-pruned garbage never
     * resurrects from the remainder.
     */
    fun mergeRerankedWithRemainder(
        rerankedPool: List<Candidate>,
        originalCandidates: List<Candidate>,
        excludedSurfaces: Set<String> = emptySet(),
    ): List<Candidate> {
        if (rerankedPool.isEmpty()) return originalCandidates
        val seen = HashSet<String>(rerankedPool.size + originalCandidates.size)
        val out = ArrayList<Candidate>(rerankedPool.size + originalCandidates.size)
        for (c in rerankedPool) {
            if (seen.add(c.string)) out.add(c)
        }
        for (c in originalCandidates) {
            if (excludedSurfaces.isNotEmpty() && c.string in excludedSurfaces && isPrunableRemainderCandidate(c)) {
                continue
            }
            if (seen.add(c.string)) out.add(c)
        }
        return out
    }

    /**
     * Merges Layer C reranked candidates with the remainder, applies numeral-counter orthography
     * preferences, and optionally re-applies [ExactInputCandidatePromotionPolicy] so whole-input
     * literal-kana policies (e.g. `はい`) are not overridden by weak contextual reranking.
     *
     * Exact-input promotion is skipped when:
     * - [applyExactInputPromotion] is `false` (e.g. multi-segment bunsetsu conversion),
     * - [hasRightContext] is `true` (mid-sentence editing where right context such as `が痛い`
     *   supports contextual kanji like `肺`), or
     * - [originalCandidates] already ranked a non-protected candidate ahead of [reading]
     *   (e.g. user-saved candidate order overrides or bigram context promotion).
     */
    fun finalizeRerankedCandidates(
        reading: String,
        rerankedPool: List<Candidate>,
        originalCandidates: List<Candidate>,
        preferKanjiNumerals: Boolean = false,
        applyExactInputPromotion: Boolean = true,
        hasRightContext: Boolean = false,
        bigramContextBonuses: Map<String, Int> = emptyMap(),
        excludedSurfaces: Set<String> = emptySet(),
    ): List<Candidate> {
        val merged = mergeRerankedWithRemainder(rerankedPool, originalCandidates, excludedSurfaces)
        val orthographyOrdered = NumeralCounterOrthography.applyPreferenceOrder(
            candidates = merged,
            reading = reading,
            preferKanji = preferKanjiNumerals,
        )
        val promoted = if (
            applyExactInputPromotion &&
            !hasRightContext &&
            wasExactInputAheadOfNonProtected(reading, originalCandidates)
        ) {
            ExactInputCandidatePromotionPolicy.promote(
                input = reading,
                candidates = orthographyOrdered,
            )
        } else {
            orthographyOrdered
        }
        return if (bigramContextBonuses.isNotEmpty()) {
            BigramContextReranker.preserveBoostedOrderAfterRerank(
                input = reading,
                candidates = promoted,
                contextBonuses = bigramContextBonuses,
            )
        } else {
            promoted
        }
    }

    private fun wasExactInputAheadOfNonProtected(
        reading: String,
        originalCandidates: List<Candidate>,
    ): Boolean {
        if (originalCandidates.isEmpty()) return true
        val exactIndex = originalCandidates.indexOfFirst { it.string == reading }
        if (exactIndex < 0) return true
        for (i in 0 until exactIndex) {
            if (!ExactInputCandidatePromotionPolicy.isUserPrioritized(originalCandidates[i])) {
                return false
            }
        }
        return true
    }

    private fun fromLayerACandidate(
        rawInput: String,
        cand: Candidate,
        bucket: CandidatePoolBucket,
    ): RerankCandidateInput {
        val reading = cand.yomi?.takeIf { it.isNotEmpty() } ?: rawInput
        val isTail = (cand.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
        val extraChars = if (isTail) (reading.length - rawInput.length).coerceAtLeast(0) else 0
        val isExactMatch = cand.effectiveLength == rawInput.length || cand.yomi == rawInput
        val isUserHardExact = isExactMatch && KanaTypoUserProtection.isUserHardProtectedCandidate(cand)
        val isLearnedOnlyExact = isExactMatch && KanaTypoUserProtection.isLearnedOnlyProtectedCandidate(cand)
        val isProtected = isUserHardExact || isLearnedOnlyExact
        return RerankCandidateInput(
            candidate = cand,
            surface = cand.string,
            reading = reading,
            viterbiCost = cand.score,
            typoChannelCost = estimateLayerATypoChannelCost(rawInput, reading, cand.correctionMask, extraChars),
            predictedExtraChars = extraChars,
            isUserOrLearnedExact = isProtected,
            isStandaloneUnigram = cand.standaloneUnigramMatched,
            sourceBucket = bucket,
            isLearnedExactOnly = isLearnedOnlyExact,
        )
    }

    private fun fromLayerBVerified(
        rawInput: String,
        vc: ViterbiCorrectionVerifier.VerifiedCandidate,
    ): RerankCandidateInput {
        val rc = vc.readingCandidate
        val reading = rc.reading.ifEmpty { rawInput }
        val isTail = (vc.candidate.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
        val extraChars = if (isTail) (reading.length - rawInput.length).coerceAtLeast(0) else 0
        val confPenalty = (1.0f - rc.confidence.coerceIn(0f, 1f)) * 1.5f
        val editCost = rc.editCount.coerceAtLeast(1) * 0.55f
        val spatialDiscount = if (rc.viaSpatialRescue) 0.5f else 1.0f
        // Layer B evaluates Viterbi on a rewritten reading with typo correction OFF, so add an
        // explicit edit-distance offset to put its Viterbi cost on the same scale as Layer A.
        val calibratedViterbi = vc.viterbiScore + rc.editCount.coerceAtLeast(1) * 1800
        return RerankCandidateInput(
            candidate = vc.candidate,
            surface = vc.candidate.string,
            reading = reading,
            viterbiCost = calibratedViterbi,
            typoChannelCost = (editCost + confPenalty) * spatialDiscount,
            predictedExtraChars = extraChars,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
            sourceBucket = CandidatePoolBucket.LAYER_B_NEURAL,
            suggestionOnly = vc.suggestionOnly,
            protectLexicalEnding = vc.protectLexicalEnding,
        )
    }

    private fun estimateLayerATypoChannelCost(
        rawInput: String,
        reading: String,
        correctionMask: Int,
        extraChars: Int,
    ): Float {
        val hasOmission = (correctionMask and ConversionCorrection.OMISSION) != 0
        val hasFlick = (correctionMask and ConversionCorrection.JAPANESE_FLICK) != 0
        if (!hasOmission && !hasFlick) return 0f

        val compareLen = minOf(rawInput.length, (reading.length - extraChars).coerceAtLeast(0))
        var diffs = 0
        for (i in 0 until compareLen) {
            if (rawInput[i] != reading[i]) diffs++
        }
        val effectiveDiffs = diffs.coerceAtLeast(1)
        val unitWeight = when {
            hasFlick && hasOmission -> 0.60f
            hasFlick -> 0.75f
            else -> 0.40f
        }
        return (effectiveDiffs * unitWeight).coerceAtMost(3.5f)
    }
}

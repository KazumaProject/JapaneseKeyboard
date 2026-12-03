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
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoUserProtection
import com.kazumaproject.markdownhelperkeyboard.kana_typo.ViterbiCorrectionVerifier

/**
 * Extracts and deduplicates the unified candidate pool (max K=12) across:
 *  - Layer A non-prediction candidates (guaranteed up to [MAX_PER_BUCKET] = 4)
 *  - Layer A Tail Lattice Prediction candidates (guaranteed up to [MAX_PER_BUCKET] = 4)
 *  - Layer B Neural verified candidates (guaranteed up to [MAX_PER_BUCKET] = 4)
 *
 * Excludes display-only echo/utility candidates (literal hiragana, katakana, half-width katakana,
 * partial, single kanji, emoji, symbols) whose synthetic constant scores (e.g. 6000) would distort
 * z-score normalization; those remain preserved via [mergeRerankedWithRemainder].
 *
 * When a bucket contributes fewer than [MAX_PER_BUCKET] candidates (e.g. no Layer B hits),
 * remaining slots up to [MAX_POOL_SIZE] are filled round-robin from extra Layer A tail & base
 * candidates so homophone variants further down the N-best list still reach Layer C.
 */
object JointCandidatePoolBuilder {

    const val MAX_POOL_SIZE: Int = 12
    const val MAX_PER_BUCKET: Int = 4

    private const val SYNTHETIC_KANA_ECHO_SCORE: Int = 6000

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

    fun buildPool(
        rawInput: String,
        layerACandidates: List<Candidate>,
        layerBVerified: List<ViterbiCorrectionVerifier.VerifiedCandidate> = emptyList(),
        maxPoolSize: Int = MAX_POOL_SIZE,
        maxPerBucket: Int = MAX_PER_BUCKET,
    ): List<RerankCandidateInput> {
        if (rawInput.isEmpty() || maxPoolSize <= 0) return emptyList()

        val eligibleLayerA = layerACandidates.filter { cand ->
            cand.type in ELIGIBLE_POOL_TYPES &&
                !isSyntheticKanaEcho(cand) &&
                cand.string.isNotBlank()
        }
        val allLayerABase = eligibleLayerA
            .filter { (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) == 0 }
        val allLayerATail = eligibleLayerA
            .filter { (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0 }
        val layerB = layerBVerified
            .filter { it.candidate.string.isNotBlank() }
            .take(maxPerBucket)

        val bySurface = LinkedHashMap<String, RerankCandidateInput>(maxPoolSize * 2)

        fun offer(item: RerankCandidateInput) {
            val existing = bySurface[item.surface]
            if (existing == null) {
                if (bySurface.size < maxPoolSize) {
                    bySurface[item.surface] = item
                }
            } else {
                val mergedProtected = existing.isUserOrLearnedExact || item.isUserOrLearnedExact
                val mergedStandalone = existing.isStandaloneUnigram || item.isStandaloneUnigram
                val preferNew = item.viterbiCost < existing.viterbiCost && !existing.isUserOrLearnedExact
                bySurface[item.surface] = if (preferNew) {
                    item.copy(
                        isUserOrLearnedExact = mergedProtected,
                        isStandaloneUnigram = mergedStandalone,
                    )
                } else {
                    existing.copy(
                        isUserOrLearnedExact = mergedProtected,
                        isStandaloneUnigram = mergedStandalone,
                    )
                }
            }
        }

        // Pass 1: guaranteed per-bucket quota (up to maxPerBucket each).
        for (cand in allLayerABase.take(maxPerBucket)) {
            offer(fromLayerACandidate(rawInput, cand, CandidatePoolBucket.LAYER_A_BASE))
        }
        for (cand in allLayerATail.take(maxPerBucket)) {
            offer(fromLayerACandidate(rawInput, cand, CandidatePoolBucket.LAYER_A_TAIL_PREDICTION))
        }
        for (vc in layerB) {
            offer(fromLayerBVerified(rawInput, vc))
        }

        // Pass 2: fill unused pool capacity up to maxPoolSize from extra Layer A tail & base candidates.
        if (bySurface.size < maxPoolSize) {
            val extraTail = allLayerATail.drop(maxPerBucket)
            val extraBase = allLayerABase.drop(maxPerBucket)
            val maxExtra = maxOf(extraTail.size, extraBase.size)
            for (i in 0 until maxExtra) {
                if (bySurface.size >= maxPoolSize) break
                if (i < extraTail.size) {
                    offer(fromLayerACandidate(rawInput, extraTail[i], CandidatePoolBucket.LAYER_A_TAIL_PREDICTION))
                }
                if (bySurface.size >= maxPoolSize) break
                if (i < extraBase.size) {
                    offer(fromLayerACandidate(rawInput, extraBase[i], CandidatePoolBucket.LAYER_A_BASE))
                }
            }
        }

        return ArrayList(bySurface.values)
    }

    /**
     * Places [rerankedPool] at the head of the candidate list while preserving every other
     * candidate from [originalCandidates] in its original order (deduplicating by surface string).
     */
    fun mergeRerankedWithRemainder(
        rerankedPool: List<Candidate>,
        originalCandidates: List<Candidate>,
    ): List<Candidate> {
        if (rerankedPool.isEmpty()) return originalCandidates
        val seen = HashSet<String>(rerankedPool.size + originalCandidates.size)
        val out = ArrayList<Candidate>(rerankedPool.size + originalCandidates.size)
        for (c in rerankedPool) {
            if (seen.add(c.string)) out.add(c)
        }
        for (c in originalCandidates) {
            if (seen.add(c.string)) out.add(c)
        }
        return out
    }

    private fun fromLayerACandidate(
        rawInput: String,
        cand: Candidate,
        bucket: CandidatePoolBucket,
    ): RerankCandidateInput {
        val reading = cand.yomi?.takeIf { it.isNotEmpty() } ?: rawInput
        val isTail = (cand.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
        val extraChars = if (isTail) (reading.length - rawInput.length).coerceAtLeast(0) else 0
        val isProtected = KanaTypoUserProtection.isProtectedCandidate(cand) &&
            (cand.length.toInt() == rawInput.length || cand.yomi == rawInput)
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

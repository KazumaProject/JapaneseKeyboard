package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PARTIAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoUserProtection
import com.kazumaproject.markdownhelperkeyboard.kana_typo.ViterbiCorrectionVerifier

/**
 * Extracts and deduplicates the unified candidate pool (max K=12) across:
 *  - Layer A non-prediction candidates (up to [MAX_PER_BUCKET] = 4)
 *  - Layer A Tail Lattice Prediction candidates (up to [MAX_PER_BUCKET] = 4)
 *  - Layer B Neural verified candidates (up to [MAX_PER_BUCKET] = 4)
 *
 * Also merges a reranked pool back with the remaining display candidates (katakana, literal kana,
 * emoji, partial, single kanji, etc.) without losing any non-pool candidates.
 */
object JointCandidatePoolBuilder {

    const val MAX_POOL_SIZE: Int = 12
    const val MAX_PER_BUCKET: Int = 4

    fun buildPool(
        rawInput: String,
        layerACandidates: List<Candidate>,
        layerBVerified: List<ViterbiCorrectionVerifier.VerifiedCandidate> = emptyList(),
        maxPoolSize: Int = MAX_POOL_SIZE,
        maxPerBucket: Int = MAX_PER_BUCKET,
    ): List<RerankCandidateInput> {
        if (rawInput.isEmpty() || maxPoolSize <= 0) return emptyList()

        val eligibleLayerA = layerACandidates.filter { cand ->
            cand.type != CANDIDATE_TYPE_PARTIAL && cand.string.isNotBlank()
        }
        val layerABase = eligibleLayerA
            .filter { (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) == 0 }
            .take(maxPerBucket)
        val layerATail = eligibleLayerA
            .filter { (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0 }
            .take(maxPerBucket)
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

        for (cand in layerABase) {
            offer(fromLayerACandidate(rawInput, cand, CandidatePoolBucket.LAYER_A_BASE))
        }
        for (cand in layerATail) {
            offer(fromLayerACandidate(rawInput, cand, CandidatePoolBucket.LAYER_A_TAIL_PREDICTION))
        }
        for (vc in layerB) {
            offer(fromLayerBVerified(rawInput, vc))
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
        val editCost = rc.editCount.coerceAtLeast(1) * 0.45f
        val spatialDiscount = if (rc.viaSpatialRescue) 0.5f else 1.0f
        return RerankCandidateInput(
            candidate = vc.candidate,
            surface = vc.candidate.string,
            reading = reading,
            viterbiCost = vc.viterbiScore,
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

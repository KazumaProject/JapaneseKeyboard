package com.kazumaproject.markdownhelperkeyboard.converter.candidate

/**
 * Re-ranks exact-length homophone candidates using learned left-context bigram bonuses without
 * disturbing non-homophone candidates (prefix predictions, templates, macros, utilities) or
 * explicit user candidate-order overrides (which run afterwards).
 */
object BigramContextReranker {

    private val ELIGIBLE_TYPES: Set<Byte> = setOf(
        CANDIDATE_TYPE_CONVERSION,
        CANDIDATE_TYPE_EXACT_DICTIONARY,
        CANDIDATE_TYPE_KANA_LITERAL,
        CANDIDATE_TYPE_KATAKANA,
        CANDIDATE_TYPE_LEARNED_DICTIONARY,
        CANDIDATE_TYPE_USER_DICTIONARY,
    )

    fun rerank(
        input: String,
        candidates: List<Candidate>,
        contextBonuses: Map<String, Int>,
    ): List<Candidate> {
        if (input.isEmpty() || candidates.size <= 1 || contextBonuses.isEmpty()) return candidates

        val eligibleIndices = collectEligibleIndices(input, candidates)
        val anyBoosted = eligibleIndices.any { (contextBonuses[candidates[it].string] ?: 0) > 0 }
        if (!anyBoosted || eligibleIndices.size <= 1) return candidates

        val sortedEligible = eligibleIndices
            .mapIndexed { order, originalIdx ->
                val cand = candidates[originalIdx]
                val bonus = (contextBonuses[cand.string] ?: 0).coerceAtLeast(0)
                Triple(originalIdx, cand.score - bonus, order)
            }
            .sortedWith(compareBy<Triple<Int, Int, Int>> { it.second }.thenBy { it.third })
            .map { candidates[it.first] }

        val result = ArrayList<Candidate>(candidates)
        for (slot in eligibleIndices.indices) {
            result[eligibleIndices[slot]] = sortedEligible[slot]
        }
        return result
    }

    /**
     * Preserves learned left-context bigram promotions after contextual LM reranking without
     * reverting the relative order of unboosted candidates chosen by the reranker.
     *
     * Boosted candidates are ordered by their bigram-adjusted cost (`score - bonus`) and merged
     * ahead of unboosted eligible candidates whose base cost is higher, while unboosted candidates
     * retain their exact post-rerank order.
     */
    fun preserveBoostedOrderAfterRerank(
        input: String,
        candidates: List<Candidate>,
        contextBonuses: Map<String, Int>,
    ): List<Candidate> {
        if (input.isEmpty() || candidates.size <= 1 || contextBonuses.isEmpty()) return candidates

        val eligibleIndices = collectEligibleIndices(input, candidates)
        if (eligibleIndices.size <= 1) return candidates

        val boosted = ArrayList<Pair<Candidate, Int>>()
        val unboosted = ArrayList<Candidate>(eligibleIndices.size)
        for (idx in eligibleIndices) {
            val cand = candidates[idx]
            val bonus = (contextBonuses[cand.string] ?: 0).coerceAtLeast(0)
            if (bonus > 0) {
                boosted.add(cand to (cand.score - bonus))
            } else {
                unboosted.add(cand)
            }
        }
        if (boosted.isEmpty()) return candidates

        val sortedBoosted = boosted
            .withIndex()
            .sortedWith(
                compareBy<IndexedValue<Pair<Candidate, Int>>> { it.value.second }
                    .thenBy { it.index },
            )
            .map { it.value }

        val merged = ArrayList<Candidate>(eligibleIndices.size)
        var b = 0
        var u = 0
        while (b < sortedBoosted.size && u < unboosted.size) {
            if (sortedBoosted[b].second < unboosted[u].score) {
                merged.add(sortedBoosted[b].first)
                b++
            } else {
                merged.add(unboosted[u])
                u++
            }
        }
        while (b < sortedBoosted.size) {
            merged.add(sortedBoosted[b].first)
            b++
        }
        while (u < unboosted.size) {
            merged.add(unboosted[u])
            u++
        }

        val result = ArrayList<Candidate>(candidates)
        for (slot in eligibleIndices.indices) {
            result[eligibleIndices[slot]] = merged[slot]
        }
        return result
    }

    private fun collectEligibleIndices(
        input: String,
        candidates: List<Candidate>,
    ): List<Int> {
        val eligibleIndices = ArrayList<Int>()
        for (idx in candidates.indices) {
            val cand = candidates[idx]
            val isExactLength = cand.effectiveLength == input.length &&
                (cand.yomi == null || cand.yomi == input)
            val isEligible = isExactLength &&
                cand.type in ELIGIBLE_TYPES &&
                (cand.correctionMask and ConversionCorrection.TAIL_PREDICTION) == 0
            if (isEligible) {
                eligibleIndices.add(idx)
            }
        }
        return eligibleIndices
    }
}

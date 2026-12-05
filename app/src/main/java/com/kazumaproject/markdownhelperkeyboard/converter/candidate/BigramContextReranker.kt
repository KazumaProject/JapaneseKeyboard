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

        val eligibleIndices = ArrayList<Int>()
        var anyBoosted = false
        for (idx in candidates.indices) {
            val cand = candidates[idx]
            val isExactLength = cand.length.toInt() == input.length &&
                (cand.yomi == null || cand.yomi == input)
            val isEligible = isExactLength &&
                cand.type in ELIGIBLE_TYPES &&
                (cand.correctionMask and ConversionCorrection.TAIL_PREDICTION) == 0
            if (isEligible) {
                eligibleIndices.add(idx)
                if ((contextBonuses[cand.string] ?: 0) > 0) {
                    anyBoosted = true
                }
            }
        }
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
}

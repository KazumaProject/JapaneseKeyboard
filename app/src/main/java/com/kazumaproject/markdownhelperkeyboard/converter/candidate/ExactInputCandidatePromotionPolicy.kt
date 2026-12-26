package com.kazumaproject.markdownhelperkeyboard.converter.candidate

import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime

/**
 * Promotes selected literal-input candidates without overriding learned or user-prioritized
 * choices (user dictionary, user template, text macro).
 *
 * The stable priority order is:
 * 1. learned / user-prioritized candidates,
 * 2. the first candidate whose output is exactly the current input,
 * 3. every other candidate.
 *
 * Callers may apply an explicit, user-saved order after this policy. When no reordering is needed,
 * the original candidate list is returned.
 */
internal class ExactInputCandidatePromoter(
    private val promotedInputs: Set<String>,
    private val isStandaloneWord: (String) -> Boolean = { false },
) {
    // Only strip sentence endings for the dictionary lookup. Match and commit the complete input.
    private fun isPunctuatedStandaloneWord(input: String): Boolean {
        val end = input.indexOfLast { it !in "！？!?。" } + 1
        return end > 0 && end < input.length && isStandaloneWord(input.substring(0, end))
    }

    fun promote(
        input: String,
        candidates: List<Candidate>,
    ): List<Candidate> {
        if (candidates.size <= 1) return candidates
        if (input !in promotedInputs && !isPunctuatedStandaloneWord(input)) return candidates

        var exactIndex = -1
        var previousCategory = USER_PRIORITIZED_CATEGORY
        var needsReordering = false

        for (index in candidates.indices) {
            val candidate = candidates[index]
            if (exactIndex == -1 && candidate.string == input) {
                exactIndex = index
            }
            val category = when {
                isUserPrioritized(candidate) -> USER_PRIORITIZED_CATEGORY
                index == exactIndex -> EXACT_INPUT_CATEGORY
                else -> OTHER_CATEGORY
            }
            if (category < previousCategory) {
                needsReordering = true
            }
            previousCategory = category
        }

        if (exactIndex == -1 || !needsReordering) return candidates

        val exactCandidate = candidates[exactIndex]
        val result = ArrayList<Candidate>(candidates.size)
        for (index in candidates.indices) {
            val candidate = candidates[index]
            if (isUserPrioritized(candidate)) {
                result.add(candidate)
            }
        }
        if (!isUserPrioritized(exactCandidate)) {
            result.add(exactCandidate)
        }
        for (index in candidates.indices) {
            val candidate = candidates[index]
            if (
                !isUserPrioritized(candidate) &&
                index != exactIndex
            ) {
                result.add(candidate)
            }
        }
        return result
    }

    internal companion object {
        const val USER_PRIORITIZED_CATEGORY = 0
        const val EXACT_INPUT_CATEGORY = 1
        const val OTHER_CATEGORY = 2

        fun isUserPrioritized(candidate: Candidate): Boolean {
            if (candidate.type == CANDIDATE_TYPE_PARTIAL) return false
            if (candidate.type == CANDIDATE_TYPE_LEARNED_DICTIONARY ||
                candidate.type == CANDIDATE_TYPE_USER_DICTIONARY ||
                candidate.type == CANDIDATE_TYPE_USER_TEMPLATE ||
                candidate.type == CANDIDATE_TYPE_TEXT_MACRO
            ) {
                return true
            }
            return candidate.dictionaryOrigins.any { origin ->
                origin == CandidateDictionaryOrigin.LEARNED_DICTIONARY ||
                    origin == CandidateDictionaryOrigin.USER_DICTIONARY ||
                    origin == CandidateDictionaryOrigin.USER_TEMPLATE
            }
        }
    }
}

internal object ExactInputCandidatePromotionPolicy {
    private val promoter = ExactInputCandidatePromoter(
        hashSetOf(
            "ての",
            "か？",
            "なにこれ？",
            "はい",
            "え",
            "き",
            "く",
            "け",
            "こ",
            "さ",
            "し",
            "せ",
            "そ",
            "た",
            "ち",
            "て",
            "ひ",
            "ふ",
            "ほ",
            "み",
            "む",
            "め",
            "ゆ",
            "り",
            "ぎ",
            "ぐ",
            "げ",
            "ご",
            "ざ",
            "じ",
            "ず",
            "ど",
            "ば",
            "び",
            "ぶ",
            "ぼ",
            "ぴ",
            "ぷ",
        ),
        isStandaloneWord = { SystemNgramRuntime.current().matchesStandaloneWord(it) },
    )

    fun promote(
        input: String,
        candidates: List<Candidate>,
    ): List<Candidate> = promoter.promote(input, candidates)

    fun isUserPrioritized(candidate: Candidate): Boolean =
        ExactInputCandidatePromoter.isUserPrioritized(candidate)
}

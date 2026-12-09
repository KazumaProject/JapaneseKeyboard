package com.kazumaproject.markdownhelperkeyboard.zeroquery

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnBigramEntity
import com.kazumaproject.markdownhelperkeyboard.repository.CustomZeroQueryRepository
import com.kazumaproject.markdownhelperkeyboard.repository.LearnBigramRepository
import com.kazumaproject.markdownhelperkeyboard.zeroquery.custom.CustomZeroQueryEntry

class ZeroQueryLookupUseCase(
    private val customZeroQueryRepository: CustomZeroQueryRepository,
    private val bundledProviderHolder: LazyZeroQueryProvider,
    private val learnBigramRepository: LearnBigramRepository? = null,
) {
    suspend fun lookup(
        key: String,
        allowLearnedBigram: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): List<Candidate> {
        if (key.isBlank()) return emptyList()

        val customCandidates = customZeroQueryRepository.lookup(key)
            .map { it.toCandidate() }
        val learnedCandidates = if (allowLearnedBigram && learningStrength.isEnabled && learnBigramRepository != null) {
            learnBigramRepository.lookupZeroQueryNext(
                prevOut = key,
                limit = LearnBigramRepository.DEFAULT_ZERO_QUERY_LIMIT,
                nowMs = nowMs,
                strength = learningStrength,
            ).map { it.toZeroQueryCandidate() }
        } else {
            emptyList()
        }
        val bundledCandidates = bundledProviderHolder.getIfEnabled(enabled = true)
            ?.lookup(key)
            ?.map { it.toCandidate() }
            .orEmpty()

        val seen = LinkedHashSet<String>()
        return (customCandidates + learnedCandidates + bundledCandidates).mapNotNull { candidate ->
            val value = candidate.string
            if (value.isBlank() || !seen.add(value)) {
                null
            } else {
                candidate
            }
        }
    }
}

private fun CustomZeroQueryEntry.toCandidate(): Candidate =
    Candidate(
        string = candidate,
        type = ZERO_QUERY_CANDIDATE_TYPE,
        length = candidate.length.coerceAtMost(UByte.MAX_VALUE.toInt()).toUByte(),
        score = 0,
        yomi = candidate,
    )

private fun LearnBigramEntity.toZeroQueryCandidate(): Candidate =
    Candidate(
        string = nextOut,
        type = ZERO_QUERY_CANDIDATE_TYPE,
        length = nextOut.length.coerceAtMost(UByte.MAX_VALUE.toInt()).toUByte(),
        score = 0,
        yomi = nextInput.ifEmpty { nextOut },
        dictionaryOrigins = setOf(CandidateDictionaryOrigin.LEARNED_DICTIONARY),
    )

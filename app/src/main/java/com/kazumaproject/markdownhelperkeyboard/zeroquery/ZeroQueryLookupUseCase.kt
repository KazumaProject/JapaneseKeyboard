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
        previousKey: String? = null,
        allowLearnedBigram: Boolean = false,
        wordOnly: Boolean = false,
        includeParticlesAndPunctuation: Boolean = true,
        punctuationOnly: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): List<Candidate> {
        if (key.isBlank()) return emptyList()

        if (punctuationOnly) {
            if (!includeParticlesAndPunctuation) return emptyList()
            return bundledProviderHolder.getIfEnabled(enabled = true)
                ?.lookupContextual(
                    currentKey = key,
                    previousKey = previousKey,
                    wordOnly = false,
                    includeParticlesAndPunctuation = true,
                    punctuationOnly = true,
                )
                ?.map { it.toCandidate() }
                .orEmpty()
        }

        val customCandidates = buildList {
            if (!previousKey.isNullOrBlank()) {
                addAll(customZeroQueryRepository.lookup(previousKey + key).map { it.toCandidate() })
            }
            addAll(customZeroQueryRepository.lookup(key).map { it.toCandidate() })
        }

        val learnedCandidates = if (allowLearnedBigram && learningStrength.isEnabled && learnBigramRepository != null) {
            learnBigramRepository.lookupZeroQueryNext(
                prevOut = key,
                limit = LearnBigramRepository.DEFAULT_ZERO_QUERY_LIMIT,
                nowMs = nowMs,
                strength = learningStrength,
            )
                .filter { entity ->
                    includeParticlesAndPunctuation || !isStandaloneParticleOrPunctuation(entity.nextOut)
                }
                .map { it.toZeroQueryCandidate() }
        } else {
            emptyList()
        }

        val bundledCandidates = bundledProviderHolder.getIfEnabled(enabled = true)
            ?.lookupContextual(
                currentKey = key,
                previousKey = previousKey,
                wordOnly = wordOnly,
                includeParticlesAndPunctuation = includeParticlesAndPunctuation,
            )
            ?.map { it.toCandidate() }
            .orEmpty()

        val isPureNumber = normalizeNumberKeyOrNull(key) != null
        val seen = LinkedHashSet<String>()
        val deduplicated = (customCandidates + learnedCandidates + bundledCandidates).mapNotNull { candidate ->
            val value = candidate.string
            if (value.isBlank() || !seen.add(value)) {
                null
            } else {
                candidate
            }
        }
        return if (isPureNumber) {
            deduplicated
        } else {
            deduplicated.take(MAX_ZERO_QUERY_CANDIDATES)
        }
    }

    companion object {
        const val MAX_ZERO_QUERY_CANDIDATES = 24
    }
}

private fun CustomZeroQueryEntry.toCandidate(): Candidate =
    Candidate(
        string = candidate,
        type = ZERO_QUERY_CANDIDATE_TYPE,
        length = candidate.length.coerceAtMost(UByte.MAX_VALUE.toInt()).toUByte(),
        score = 4500,
        yomi = candidate,
    )

private fun LearnBigramEntity.toZeroQueryCandidate(): Candidate =
    Candidate(
        string = nextOut,
        type = ZERO_QUERY_CANDIDATE_TYPE,
        length = nextOut.length.coerceAtMost(UByte.MAX_VALUE.toInt()).toUByte(),
        score = 4200,
        yomi = nextInput.ifEmpty { nextOut },
        dictionaryOrigins = setOf(CandidateDictionaryOrigin.LEARNED_DICTIONARY),
    )

private val STANDALONE_MULTI_CHAR_PARTICLES: Set<String> = setOf(
    "から", "まで", "より",
    "には", "では", "とは", "への", "での", "との", "にも", "でも",
    "だけ", "など", "とか", "って", "こそ", "さえ", "すら", "しか",
)

internal fun isStandaloneParticleOrPunctuation(value: String): Boolean {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return true
    if (!isWordLikeZeroQueryValue(trimmed)) {
        // Standalone punctuation (`。`, `、`, `？`, `！`, `!`, `?`), while keeping emoji untouched if any
        return trimmed.all { ch ->
            ch == '。' || ch == '、' || ch == '？' || ch == '！' || ch == '?' || ch == '!' || ch == '・'
        }
    }
    if (trimmed in STANDALONE_MULTI_CHAR_PARTICLES) return true
    // Single-hiragana particles (`は`, `が`, `を`, `に`, `で`, `と`, `の`, `も`, `へ`, `や`, `か`, `ね`, `よ`)
    return trimmed.length == 1 && trimmed[0].code in 0x3041..0x3096
}

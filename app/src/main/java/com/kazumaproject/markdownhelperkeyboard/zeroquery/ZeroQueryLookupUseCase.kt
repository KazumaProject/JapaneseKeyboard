package com.kazumaproject.markdownhelperkeyboard.zeroquery

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnBigramEntity
import com.kazumaproject.markdownhelperkeyboard.repository.CustomZeroQueryRepository
import com.kazumaproject.markdownhelperkeyboard.repository.LearnBigramRepository
import com.kazumaproject.markdownhelperkeyboard.zeroquery.custom.CustomZeroQueryEntry

internal data class ZeroQueryResult(
    val candidates: List<Candidate>,
    val categoryOnly: Set<String> = emptySet(),
    val categoryInput: String? = null,
)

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
    ): List<Candidate> = lookupDetailed(
        key, previousKey, allowLearnedBigram, wordOnly, includeParticlesAndPunctuation,
        punctuationOnly, nowMs, learningStrength, ZeroQueryContext(key),
    ).candidates

    internal suspend fun lookupDetailed(
        key: String,
        previousKey: String? = null,
        allowLearnedBigram: Boolean = false,
        wordOnly: Boolean = false,
        includeParticlesAndPunctuation: Boolean = true,
        punctuationOnly: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        learningStrength: LearningStrength = LearningStrength.HIGH,
        categoryContext: ZeroQueryContext? = null,
    ): ZeroQueryResult {
        if (key.isBlank()) return ZeroQueryResult(emptyList())

        if (punctuationOnly) {
            if (!includeParticlesAndPunctuation) return ZeroQueryResult(emptyList())
            val punctuation = bundledProviderHolder.getIfEnabled(enabled = true)
                ?.lookupContextual(
                    currentKey = key,
                    previousKey = previousKey,
                    wordOnly = false,
                    includeParticlesAndPunctuation = true,
                    punctuationOnly = true,
                )
                ?.map { it.toCandidate() }
                .orEmpty()
            return ZeroQueryResult(punctuation)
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
            .orEmpty()

        return mergeZeroQueryCandidates(
            customCandidates + learnedCandidates,
            bundledCandidates,
            categoryContext,
            includeParticlesAndPunctuation,
            pureNumber = normalizeNumberKeyOrNull(key) != null,
        )
    }

    companion object {
        const val MAX_ZERO_QUERY_CANDIDATES = 24
    }
}

// Keep the original score order within the dictionaries. Category ranks are local
// to a semantic class and are never compared to dictionary or learning scores.
internal fun mergeZeroQueryCandidates(
    personal: List<Candidate>,
    bundled: List<ZeroQuerySuggestion>,
    context: ZeroQueryContext?,
    includeParticlesAndPunctuation: Boolean,
    pureNumber: Boolean,
): ZeroQueryResult {
    val limit = if (pureNumber) Int.MAX_VALUE else ZeroQueryLookupUseCase.MAX_ZERO_QUERY_CANDIDATES
    val result = ArrayList<Candidate>(minOf(personal.size + bundled.size, limit))
    val seen = HashSet<String>()
    for (candidate in personal) {
        if (result.size == limit) break
        if (candidate.string.isNotBlank() && seen.add(candidate.string)) result.add(candidate)
    }

    var protectedCount = result.size
    var insertion = result.size
    var blocked = pureNumber
    for (item in bundled) {
        if (result.size == limit) break
        if (item.blocksCategory) blocked = true
        if (item.value.isBlank() || !seen.add(item.value)) continue
        result.add(item.toCandidate())
        if (item.source == ZeroQuerySource.Dictionary) {
            protectedCount++
            insertion = result.size
        }
    }
    if (blocked || context == null || protectedCount >= 3 || result.size == limit) {
        return ZeroQueryResult(result)
    }

    val values = NativeZeroQuery.lookup(context, includeParticlesAndPunctuation)
        ?: return ZeroQueryResult(result)
    var remaining = minOf(2, 3 - protectedCount)
    val added = mutableSetOf<String>()
    for (value in values) {
        if (remaining == 0 || result.size == limit) break
        if (value == context.key || !isWordLikeZeroQueryValue(value)) continue
        if (seen.add(value)) {
            result.add(insertion, ZeroQuerySuggestion(value, ZeroQueryType.None).toCandidate())
            added.add(value)
        } else {
            // Only a generic particle may be promoted. Keep its existing learning policy.
            val index = result.indexOfFirst { it.string == value }
            if (index < insertion || bundled.none {
                    it.value == value && it.source == ZeroQuerySource.GenericParticle
                }
            ) continue
            result.add(insertion, result.removeAt(index))
        }
        insertion++
        remaining--
    }
    return ZeroQueryResult(
        candidates = result,
        categoryOnly = added,
        categoryInput = if (added.isEmpty()) null else context.previous.orEmpty() + context.key,
    )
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

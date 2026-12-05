package com.kazumaproject.markdownhelperkeyboard.learning.session

import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearningScorePolicy

data class LearningFragment(
    val reading: String,
    val output: String,
    val candidateScore: Int,
    val candidateIndex: Int,
    val leftId: Short? = null,
    val rightId: Short? = null,
    val explicitlySelected: Boolean = false,
)

data class CompletedLearningSession(
    val originalReading: String,
    val completeOutput: String,
    val entries: List<LearnEntity>,
    val segmentPairs: List<Pair<String, String>> = emptyList(),
)

/** Collects every committed fragment until the original reading has been fully committed. */
class ConversionLearningSession {
    private var originalReading: String? = null
    private val fragments = mutableListOf<LearningFragment>()

    val isActive: Boolean
        get() = originalReading != null

    fun beginIfNeeded(reading: String) {
        if (originalReading == null && reading.isNotEmpty()) {
            originalReading = reading
        }
    }

    fun record(fragment: LearningFragment) {
        if (originalReading == null || fragment.reading.isEmpty() || fragment.output.isEmpty()) return
        fragments += fragment
    }

    fun finish(
        learnFirstCandidate: Boolean,
        timestamp: Long = System.currentTimeMillis(),
    ): List<LearnEntity> = finishWithContext(
        learnFirstCandidate = learnFirstCandidate,
        timestamp = timestamp,
    )?.entries.orEmpty()

    fun finishWithContext(
        learnFirstCandidate: Boolean,
        timestamp: Long = System.currentTimeMillis(),
    ): CompletedLearningSession? {
        val reading = originalReading
        val recorded = fragments.toList()
        cancel()
        if (reading.isNullOrEmpty() || recorded.isEmpty()) return null

        val learnable = recorded.filter {
            learnFirstCandidate || it.explicitlySelected || it.candidateIndex != 0
        }
        if (learnable.isEmpty()) return null

        val segmentEntries = learnable.mapNotNull { fragment ->
            val isUnselectedSingleIdentity =
                fragment.reading.length == 1 &&
                    fragment.reading == fragment.output &&
                    !fragment.explicitlySelected &&
                    fragment.candidateIndex == 0
            if (isUnselectedSingleIdentity) {
                null
            } else {
                fragment.toEntity(timestamp = timestamp, isPhrase = false)
            }
        }
        val completeOutput = recorded.joinToString(separator = "") { it.output }
        val isPhraseCandidate = recorded.size > 1 || reading != recorded.first().reading
        val shouldRecordComplete = if (isPhraseCandidate) {
            recorded.size <= MAX_PHRASE_SEGMENTS &&
                reading.length <= MAX_PHRASE_READING_LENGTH &&
                completeOutput.length <= MAX_PHRASE_OUTPUT_LENGTH
        } else {
            segmentEntries.isNotEmpty()
        }
        val completeExplicitCount = if (recorded.any { it.explicitlySelected || it.candidateIndex != 0 }) 1 else 0
        val completeBaseScore = LearningScorePolicy.phraseBaseScore(
            recorded.map { LearningScorePolicy.initialBaseScore(it.candidateScore) }
        )
        val completeEntry = if (shouldRecordComplete) {
            val rawComplete = LearnEntity(
                input = reading,
                out = completeOutput,
                score = completeBaseScore,
                leftId = recorded.firstOrNull()?.leftId,
                rightId = recorded.lastOrNull()?.rightId,
                usageCount = 1,
                lastUsedAt = timestamp,
                isPhrase = isPhraseCandidate,
                baseScore = completeBaseScore,
                explicitCount = completeExplicitCount,
            )
            listOf(
                rawComplete.copy(
                    score = LearningScorePolicy.effectiveCost(rawComplete, nowMs = timestamp)
                )
            )
        } else {
            emptyList()
        }

        val entries = (segmentEntries + completeEntry).distinctBy { it.input to it.out }
        if (entries.isEmpty()) return null
        return CompletedLearningSession(
            originalReading = reading,
            completeOutput = completeOutput,
            entries = entries,
            segmentPairs = recorded.map { it.reading to it.output },
        )
    }

    fun cancel() {
        originalReading = null
        fragments.clear()
    }

    private fun LearningFragment.toEntity(timestamp: Long, isPhrase: Boolean): LearnEntity {
        val base = LearningScorePolicy.initialBaseScore(candidateScore)
        val explicit = if (explicitlySelected || candidateIndex != 0) 1 else 0
        val raw = LearnEntity(
            input = reading,
            out = output,
            score = base,
            leftId = leftId,
            rightId = rightId,
            usageCount = 1,
            lastUsedAt = timestamp,
            isPhrase = isPhrase,
            baseScore = base,
            explicitCount = explicit,
        )
        return raw.copy(score = LearningScorePolicy.effectiveCost(raw, nowMs = timestamp))
    }

    companion object {
        const val MAX_PHRASE_SEGMENTS = 4
        const val MAX_PHRASE_READING_LENGTH = 20
        const val MAX_PHRASE_OUTPUT_LENGTH = 24
    }
}

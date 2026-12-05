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
    ): List<LearnEntity> {
        val reading = originalReading
        val recorded = fragments.toList()
        cancel()
        if (reading.isNullOrEmpty() || recorded.isEmpty()) return emptyList()

        val learnable = recorded.filter {
            learnFirstCandidate || it.explicitlySelected || it.candidateIndex != 0
        }
        if (learnable.isEmpty()) return emptyList()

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
        val completeEntry = if (shouldRecordComplete) {
            listOf(
                LearnEntity(
                    input = reading,
                    out = completeOutput,
                    score = phraseScore(recorded),
                    leftId = recorded.firstOrNull()?.leftId,
                    rightId = recorded.lastOrNull()?.rightId,
                    usageCount = 1,
                    lastUsedAt = timestamp,
                    isPhrase = isPhraseCandidate,
                )
            )
        } else {
            emptyList()
        }

        return (segmentEntries + completeEntry)
            .distinctBy { it.input to it.out }
    }

    companion object {
        const val MAX_PHRASE_SEGMENTS = 4
        const val MAX_PHRASE_READING_LENGTH = 20
        const val MAX_PHRASE_OUTPUT_LENGTH = 24
    }

    fun cancel() {
        originalReading = null
        fragments.clear()
    }

    private fun LearningFragment.toEntity(timestamp: Long, isPhrase: Boolean) = LearnEntity(
        input = reading,
        out = output,
        score = LearningScorePolicy.initial(candidateScore, candidateIndex),
        leftId = leftId,
        rightId = rightId,
        usageCount = 1,
        lastUsedAt = timestamp,
        isPhrase = isPhrase,
    )

    private fun phraseScore(fragments: List<LearningFragment>): Int =
        LearningScorePolicy.phrase(
            fragments.map {
                LearningScorePolicy.initial(it.candidateScore, it.candidateIndex)
            }
        )
}

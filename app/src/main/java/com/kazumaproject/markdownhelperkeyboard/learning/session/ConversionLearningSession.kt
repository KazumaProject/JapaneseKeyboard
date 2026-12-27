package com.kazumaproject.markdownhelperkeyboard.learning.session

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isAllHiragana
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isNumber
import com.kazumaproject.markdownhelperkeyboard.learning.LearningEligibilityPolicy
import com.kazumaproject.markdownhelperkeyboard.learning.LearningMode
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.learning.SpecialCandidateKind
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
    val candidateType: Byte? = null,
    val expandsReading: Boolean = false,
) {
    companion object {
        fun fromCandidate(
            reading: String,
            output: String,
            candidate: Candidate?,
            candidateIndex: Int,
            explicitlySelected: Boolean,
        ): LearningFragment {
            // Lattice predictions consume only the typed prefix. Learning that prefix as
            // the full output would append the predicted ending again on the next input.
            val predictsTail = candidate != null &&
                (candidate.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0
            val learningReading = if (predictsTail) {
                // An unverifiable completion is a learning boundary, just like a disabled segment.
                candidate?.yomi?.takeIf {
                    reading.isNotBlank() && candidate.effectiveLength == reading.length &&
                        it.length > reading.length && it.startsWith(reading)
                }.orEmpty()
            } else {
                reading
            }
            return LearningFragment(
                reading = learningReading,
                output = output,
                candidateScore = candidate?.score ?: 3000,
                candidateIndex = candidateIndex,
                leftId = candidate?.leftId,
                rightId = candidate?.rightId,
                explicitlySelected = explicitlySelected,
                candidateType = candidate?.type,
                expandsReading = learningReading.length > reading.length,
            )
        }
    }
}

data class CompletedLearningSession(
    val originalReading: String,
    val completeOutput: String,
    val entries: List<LearnEntity>,
    // Null is a boundary. Dropping a segment would connect unrelated neighbors.
    val segmentPairs: List<Pair<String, String>?>,
    val canLearnPhraseContext: Boolean,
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
        if (originalReading == null || fragment.output.isEmpty()) return
        fragments += fragment
    }

    fun finish(
        learnFirstCandidate: Boolean,
        timestamp: Long = System.currentTimeMillis(),
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): List<LearnEntity> = finishWithContext(
        learnFirstCandidate = learnFirstCandidate,
        timestamp = timestamp,
        learningStrength = learningStrength,
    )?.entries.orEmpty()

    fun finishWithContext(
        learnFirstCandidate: Boolean,
        timestamp: Long = System.currentTimeMillis(),
        learningStrength: LearningStrength = LearningStrength.HIGH,
        policy: LearningEligibilityPolicy = LearningEligibilityPolicy(),
    ): CompletedLearningSession? {
        val original = originalReading
        val recorded = fragments.toList()
        cancel()
        if (original.isNullOrEmpty() || recorded.isEmpty() || !learningStrength.isEnabled) return null

        // A completed prediction can expand one segment beyond the original typed prefix.
        val hasCompletion = recorded.any {
            it.expandsReading || SpecialCandidateKind.fromType(it.candidateType) != null
        }
        val reading = if (hasCompletion) {
            recorded.joinToString("") { it.reading }
        } else {
            original
        }

        val modes = recorded.map { policy.mode(it.reading, it.output, it.candidateType) }
        val learnable = recorded.filterIndexed { index, fragment ->
            modes[index] != LearningMode.OFF &&
                (learnFirstCandidate || fragment.explicitlySelected || fragment.candidateIndex != 0)
        }
        if (learnable.isEmpty()) return null

        val segmentEntries = learnable.mapNotNull { fragment ->
            if (isUnconfirmedHiraganaIdentity(fragment, learningStrength)) {
                null
            } else {
                fragment.toEntity(timestamp = timestamp, isPhrase = false)
            }
        }
        val completeOutput = recorded.joinToString(separator = "") { it.output }
        val isPhraseCandidate = recorded.size > 1 || reading != recorded.first().reading
        val maxSegments = if (learningStrength == LearningStrength.HIGH) {
            MAX_PHRASE_SEGMENTS
        } else {
            REFINED_MAX_PHRASE_SEGMENTS
        }
        val maxReadingLen = if (learningStrength == LearningStrength.HIGH) {
            MAX_PHRASE_READING_LENGTH
        } else {
            REFINED_MAX_PHRASE_READING_LENGTH
        }
        val maxOutputLen = if (learningStrength == LearningStrength.HIGH) {
            MAX_PHRASE_OUTPUT_LENGTH
        } else {
            REFINED_MAX_PHRASE_OUTPUT_LENGTH
        }
        val hasDisallowedPhrasePunctuation = learningStrength != LearningStrength.HIGH &&
            completeOutput.any { it in PHRASE_BOUNDARY_PUNCTUATION }
        val isUnconfirmedCompleteHiraganaIdentity =
            recorded.none { it.explicitlySelected || it.candidateIndex != 0 } &&
                reading == completeOutput &&
                (reading.length == 1 ||
                    (learningStrength != LearningStrength.HIGH && completeOutput.isAllHiragana()))
        val shouldRecordComplete = if (isPhraseCandidate) {
            // A numeric segment can be part of e.g. 令和8年 without learning 8 on its own.
            recorded.indices.all { index ->
                val part = recorded[index]
                modes[index] == LearningMode.CONTEXT ||
                    (policy.allowMixed && part.reading.isNotBlank() && part.output.codePoints().allMatch { it.isNumber() })
            } &&
                recorded.size <= maxSegments &&
                reading.length <= maxReadingLen &&
                completeOutput.length <= maxOutputLen &&
                !hasDisallowedPhrasePunctuation &&
                !isUnconfirmedCompleteHiraganaIdentity &&
                policy.mode(reading, completeOutput) == LearningMode.CONTEXT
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
            segmentPairs = recorded.mapIndexed { index, fragment ->
                if (modes[index] == LearningMode.CONTEXT) fragment.reading to fragment.output else null
            },
            canLearnPhraseContext = isPhraseCandidate && shouldRecordComplete,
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

    private fun isUnconfirmedHiraganaIdentity(
        fragment: LearningFragment,
        learningStrength: LearningStrength,
    ): Boolean {
        if (fragment.explicitlySelected || fragment.candidateIndex != 0) return false
        if (fragment.reading != fragment.output) return false
        if (fragment.reading.length == 1) return true
        return learningStrength != LearningStrength.HIGH && fragment.output.isAllHiragana()
    }

    companion object {
        const val MAX_PHRASE_SEGMENTS = 4
        const val MAX_PHRASE_READING_LENGTH = 20
        const val MAX_PHRASE_OUTPUT_LENGTH = 24
        const val REFINED_MAX_PHRASE_SEGMENTS = 3
        const val REFINED_MAX_PHRASE_READING_LENGTH = 16
        const val REFINED_MAX_PHRASE_OUTPUT_LENGTH = 20
        private val PHRASE_BOUNDARY_PUNCTUATION = setOf('。', '、', '！', '？', '!', '?', '.', ',')
    }
}

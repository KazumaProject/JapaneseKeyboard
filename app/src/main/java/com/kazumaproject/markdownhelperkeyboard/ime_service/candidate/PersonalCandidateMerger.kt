package com.kazumaproject.markdownhelperkeyboard.ime_service.candidate

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearningScorePolicy

/**
 * Merges personal dictionary candidates with conversion engine candidates while keeping
 * exact conversions protected from prefix-prediction displacement.
 *
 * Lane order:
 * 1. Exact personal candidates (user templates -> exact user dictionary -> pinned exact learned)
 * 2. Protected top engine candidates (2 when no pinned exact personal hit exists, otherwise 1)
 * 3. Prefix predictions (prediction mode only: learned prefix -> user dictionary prefix)
 * 4. Remaining engine candidates and optional romaji candidates
 */
object PersonalCandidateMerger {

    const val ONE_SHOT_PHRASE_PREDICTION_MIN_INPUT_LENGTH = 4
    const val MEDIUM_EXPLICIT_PREDICTION_MIN_INPUT_LENGTH = 3
    const val LOW_PREDICTION_MAX_CANDIDATES = 2

    fun effectivePredictionLimit(
        configuredLimit: Int,
        strength: LearningStrength = LearningStrength.HIGH,
    ): Int = when (strength) {
        LearningStrength.HIGH, LearningStrength.MEDIUM -> configuredLimit.coerceAtLeast(0)
        LearningStrength.LOW -> minOf(configuredLimit, LOW_PREDICTION_MAX_CANDIDATES).coerceAtLeast(0)
        LearningStrength.OFF -> 0
    }

    /**
     * Whether an exact learned [LearnEntity] should be promoted into the top pinned lane ahead of
     * conversion engine candidates under [strength].
     *
     * Under [LearningStrength.HIGH], all exact learned entries keep legacy lane-1 pinning.
     * Under [LearningStrength.MEDIUM], only established (or manually scored) entries pin; weaker
     * exact learned entries still participate via Viterbi lattice cost discounts without hijacking
     * Rank #1 ahead of contextual reranking.
     * Under [LearningStrength.LOW], only manually scored entries pin.
     */
    fun shouldPinExactLearned(
        entity: LearnEntity,
        strength: LearningStrength = LearningStrength.HIGH,
    ): Boolean = when (strength) {
        LearningStrength.HIGH -> true
        LearningStrength.MEDIUM -> LearningScorePolicy.isStrongLearned(entity, strength)
        LearningStrength.LOW -> entity.isManualScore
        LearningStrength.OFF -> false
    }

    fun isEligibleLearnedPrediction(
        input: String,
        entry: LearnEntity,
        strength: LearningStrength = LearningStrength.HIGH,
    ): Boolean {
        if (strength == LearningStrength.OFF) return false
        return if (entry.input == input) {
            shouldPinExactLearned(entry, strength)
        } else {
            when (strength) {
                LearningStrength.HIGH -> !(entry.isPhrase &&
                    entry.usageCount <= 1 &&
                    input.length < ONE_SHOT_PHRASE_PREDICTION_MIN_INPUT_LENGTH)

                LearningStrength.MEDIUM -> when {
                    entry.isManualScore -> true
                    entry.isPhrase -> entry.usageCount >= 2
                    else -> entry.usageCount >= 2 ||
                        (entry.explicitCount >= 1 &&
                            input.length >= MEDIUM_EXPLICIT_PREDICTION_MIN_INPUT_LENGTH)
                }

                LearningStrength.LOW -> when {
                    entry.isManualScore -> true
                    entry.isPhrase -> false
                    else -> entry.usageCount >= 3
                }

                LearningStrength.OFF -> false
            }
        }
    }

    fun filterLearnedPredictions(
        input: String,
        entries: List<LearnEntity>,
        strength: LearningStrength = LearningStrength.HIGH,
    ): List<LearnEntity> {
        if (entries.isEmpty() || strength == LearningStrength.OFF) return emptyList()
        val filtered = entries.filter { entry -> isEligibleLearnedPrediction(input, entry, strength) }
        return if (strength == LearningStrength.LOW) {
            val exacts = filtered.filter { it.input == input }
            val prefixes = filtered.filterNot { it.input == input }.take(LOW_PREDICTION_MAX_CANDIDATES)
            exacts + prefixes
        } else {
            filtered
        }
    }

    fun merge(
        input: String,
        isPredictionMode: Boolean,
        learnedCandidates: List<Candidate>,
        userTemplates: List<Candidate>,
        userDictionaryCandidates: List<Candidate>,
        engineCandidates: List<Candidate>,
        romajiCandidates: List<Candidate> = emptyList(),
    ): List<Candidate> {
        val exactLearned = ArrayList<Candidate>()
        val prefixLearned = ArrayList<Candidate>()
        for (candidate in learnedCandidates) {
            val isExact = (candidate.yomi == input) ||
                (candidate.yomi == null && candidate.effectiveLength == input.length)
            if (isExact) {
                exactLearned.add(candidate)
            } else if (isPredictionMode) {
                prefixLearned.add(candidate)
            }
        }

        val exactUserDict = ArrayList<Candidate>()
        val prefixUserDict = ArrayList<Candidate>()
        for (candidate in userDictionaryCandidates) {
            if (candidate.effectiveLength == input.length) {
                exactUserDict.add(candidate)
            } else if (isPredictionMode) {
                prefixUserDict.add(candidate)
            }
        }

        val hasExactPersonal = exactLearned.isNotEmpty() || exactUserDict.isNotEmpty()
        val protectedEngineCount = if (hasExactPersonal) 1 else 2
        val protectedEngine = engineCandidates.take(protectedEngineCount)
        val remainingEngine = engineCandidates.drop(protectedEngineCount)

        val totalCapacity = userTemplates.size +
            exactUserDict.size +
            exactLearned.size +
            engineCandidates.size +
            prefixLearned.size +
            prefixUserDict.size +
            romajiCandidates.size
        val result = ArrayList<Candidate>(totalCapacity)
        result.addAll(userTemplates)
        result.addAll(exactUserDict)
        result.addAll(exactLearned)
        result.addAll(protectedEngine)
        if (isPredictionMode) {
            result.addAll(prefixLearned)
            result.addAll(prefixUserDict)
        }
        result.addAll(remainingEngine)
        result.addAll(romajiCandidates)
        return result
    }
}

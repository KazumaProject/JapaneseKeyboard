package com.kazumaproject.markdownhelperkeyboard.ime_service.candidate

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity

/**
 * Merges personal dictionary candidates with conversion engine candidates while keeping
 * exact conversions protected from prefix-prediction displacement.
 *
 * Lane order:
 * 1. Exact personal candidates (user templates -> exact user dictionary -> exact learned)
 * 2. Protected top engine candidates (2 when no exact personal hit exists, otherwise 1)
 * 3. Prefix predictions (prediction mode only: learned prefix -> user dictionary prefix)
 * 4. Remaining engine candidates and optional romaji candidates
 */
object PersonalCandidateMerger {

    const val ONE_SHOT_PHRASE_PREDICTION_MIN_INPUT_LENGTH = 4

    fun filterLearnedPredictions(
        input: String,
        entries: List<LearnEntity>,
    ): List<LearnEntity> {
        if (entries.isEmpty()) return emptyList()
        return entries.filter { entry ->
            val isExact = entry.input == input
            if (isExact) {
                true
            } else {
                !(entry.isPhrase &&
                    entry.usageCount <= 1 &&
                    input.length < ONE_SHOT_PHRASE_PREDICTION_MIN_INPUT_LENGTH)
            }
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
                (candidate.yomi == null && candidate.length.toInt() == input.length)
            if (isExact) {
                exactLearned.add(candidate)
            } else if (isPredictionMode) {
                prefixLearned.add(candidate)
            }
        }

        val exactUserDict = ArrayList<Candidate>()
        val prefixUserDict = ArrayList<Candidate>()
        for (candidate in userDictionaryCandidates) {
            if (candidate.length.toInt() == input.length) {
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

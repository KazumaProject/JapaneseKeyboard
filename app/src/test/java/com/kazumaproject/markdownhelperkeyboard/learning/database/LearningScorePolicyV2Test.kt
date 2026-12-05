package com.kazumaproject.markdownhelperkeyboard.learning.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LearningScorePolicyV2Test {

    private val dayMs = 86_400_000L

    @Test
    fun effectiveCostNeverSaturatesToZeroAndDecaysOverTime() {
        val now = 100L * dayMs
        val frequent = LearnEntity(
            input = "こうせい",
            out = "構成",
            baseScore = 5000,
            usageCount = 100,
            explicitCount = 100,
            lastUsedAt = now,
        )
        val freshCost = LearningScorePolicy.effectiveCost(frequent, nowMs = now)
        assertTrue(freshCost >= LearningScorePolicy.MIN_EFFECTIVE_COST)
        assertTrue(freshCost < 2500)

        val after30Days = LearningScorePolicy.effectiveCost(frequent, nowMs = now + 30L * dayMs)
        assertTrue("Cost should decay back upward after 30 days", after30Days > freshCost)
    }

    @Test
    fun newlySelectedHomophoneOvertakesStaleOldHomophone() {
        val t0 = 100L * dayMs
        val oldWord = LearnEntity(
            input = "こうせい",
            out = "構成",
            baseScore = 5000,
            usageCount = 5,
            explicitCount = 5,
            lastUsedAt = t0,
        )
        val now = t0 + 30L * dayMs
        val newWord = LearnEntity(
            input = "こうせい",
            out = "校正",
            baseScore = 5000,
            usageCount = 1,
            explicitCount = 1,
            lastUsedAt = now,
        )

        val oldCost = LearningScorePolicy.effectiveCost(oldWord, nowMs = now)
        val newCost = LearningScorePolicy.effectiveCost(newWord, nowMs = now)
        assertTrue("Fresh selection ($newCost) should beat stale word ($oldCost)", newCost < oldCost)
    }

    @Test
    fun manualScoreIgnoresDecayAndPenalties() {
        val now = 200L * dayMs
        val pinned = LearnEntity(
            input = "すみれ",
            out = "スミレ",
            score = 1234,
            baseScore = 6000,
            usageCount = 1,
            explicitCount = 0,
            penaltyCount = 3,
            lastUsedAt = 1L * dayMs,
            isManualScore = true,
        )

        assertEquals(1234, LearningScorePolicy.effectiveCost(pinned, nowMs = now))
        assertTrue(LearningScorePolicy.isStrongLearned(pinned))
    }

    @Test
    fun singleFirstCandidateSelectionIsWeakLearnedWhileExplicitOrRepeatedIsStrong() {
        val weak = LearnEntity(input = "きょう", out = "今日", usageCount = 1, explicitCount = 0)
        val repeated = LearnEntity(input = "きょう", out = "今日", usageCount = 2, explicitCount = 0)
        val explicit = LearnEntity(input = "きょう", out = "今日", usageCount = 1, explicitCount = 1)

        assertFalse(LearningScorePolicy.isStrongLearned(weak))
        assertTrue(LearningScorePolicy.isStrongLearned(repeated))
        assertTrue(LearningScorePolicy.isStrongLearned(explicit))
    }

    @Test
    fun predictionRankCostPrefersShorterReadingWhenEffectivenessMatches() {
        val now = 50L * dayMs
        val shortEntry = LearnEntity(
            input = "あり",
            out = "有り",
            baseScore = 4500,
            usageCount = 2,
            explicitCount = 1,
            lastUsedAt = now,
        )
        val longEntry = LearnEntity(
            input = "ありがとうございます",
            out = "ありがとうございます",
            baseScore = 4500,
            usageCount = 2,
            explicitCount = 1,
            lastUsedAt = now,
        )

        val shortRank = LearningScorePolicy.predictionRankCost(shortEntry, prefixLength = 2, nowMs = now)
        val longRank = LearningScorePolicy.predictionRankCost(longEntry, prefixLength = 2, nowMs = now)
        assertTrue(shortRank < longRank)
    }
}

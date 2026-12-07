package com.kazumaproject.markdownhelperkeyboard.learning.database

import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LearningLruEventDecayTest {

    private val dayMs = 86_400_000L

    @Test
    fun sameDayHeavyTypingDecaysOldWordAndPhraseUnderMediumAndLow() {
        val now = 100L * dayMs
        val word = LearnEntity(
            input = "こうせい",
            out = "校正",
            baseScore = 5000,
            usageCount = 2,
            explicitCount = 1,
            lastUsedAt = now,
            lastUsedEventSeq = 10L,
            isPhrase = false,
        )
        val phrase = word.copy(input = "きょうはあめ", out = "今日は雨", isPhrase = true)

        val freshMediumWord = LearningScorePolicy.effectiveCost(
            word,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = 10L,
        )
        val after400EventsMediumWord = LearningScorePolicy.effectiveCost(
            word,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = 410L,
        )
        assertTrue(
            "Expected MEDIUM word cost to decay upward after 400 commits ($freshMediumWord -> $after400EventsMediumWord)",
            after400EventsMediumWord > freshMediumWord + 300,
        )

        val freshMediumPhrase = LearningScorePolicy.effectiveCost(
            phrase,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = 10L,
        )
        val after200EventsMediumPhrase = LearningScorePolicy.effectiveCost(
            phrase,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = 210L,
        )
        assertTrue(
            "Expected MEDIUM phrase cost to decay faster ($freshMediumPhrase -> $after200EventsMediumPhrase)",
            after200EventsMediumPhrase > freshMediumPhrase + 300,
        )

        val freshLowWord = LearningScorePolicy.effectiveCost(
            word,
            nowMs = now,
            strength = LearningStrength.LOW,
            currentEventSeq = 10L,
        )
        val after150EventsLowWord = LearningScorePolicy.effectiveCost(
            word,
            nowMs = now,
            strength = LearningStrength.LOW,
            currentEventSeq = 160L,
        )
        assertTrue(
            "Expected LOW word cost to decay after 150 commits ($freshLowWord -> $after150EventsLowWord)",
            after150EventsLowWord > freshLowWord + 150,
        )
    }

    @Test
    fun highStrengthAndMigratedZeroSeqRowsAndManualScoresIgnoreEventDecay() {
        val now = 100L * dayMs
        val recent = LearnEntity(
            input = "こうせい",
            out = "校正",
            baseScore = 5000,
            usageCount = 2,
            explicitCount = 1,
            lastUsedAt = now,
            lastUsedEventSeq = 10L,
        )

        // HIGH preserves legacy time-only decay
        val highAt10 = LearningScorePolicy.effectiveCost(recent, nowMs = now, strength = LearningStrength.HIGH, currentEventSeq = 10L)
        val highAt5000 = LearningScorePolicy.effectiveCost(recent, nowMs = now, strength = LearningStrength.HIGH, currentEventSeq = 5000L)
        assertEquals(highAt10, highAt5000)

        // Legacy migrated row (lastUsedEventSeq == 0) does not suffer sudden event-decay cliff
        val migrated = recent.copy(lastUsedEventSeq = 0L)
        val migratedAt0 = LearningScorePolicy.effectiveCost(migrated, nowMs = now, strength = LearningStrength.MEDIUM, currentEventSeq = 0L)
        val migratedAt5000 = LearningScorePolicy.effectiveCost(migrated, nowMs = now, strength = LearningStrength.MEDIUM, currentEventSeq = 5000L)
        assertEquals(migratedAt0, migratedAt5000)

        // Manual scores ignore event decay
        val manual = recent.copy(score = 950, isManualScore = true)
        assertEquals(
            950,
            LearningScorePolicy.effectiveCost(manual, nowMs = now, strength = LearningStrength.LOW, currentEventSeq = 10_000L),
        )
    }
}

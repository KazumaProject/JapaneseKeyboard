package com.kazumaproject.markdownhelperkeyboard.learning.database

import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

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

    @Test
    fun importingEntriesFromHigherEventSeqDeviceShiftsLocalUpAndPreservesBothRelativeAges() = runBlocking {
        val now = 100L * dayMs
        val localRecentWord = LearnEntity(
            input = "こうせい",
            out = "校正",
            baseScore = 4500,
            usageCount = 3,
            explicitCount = 2,
            lastUsedAt = now,
            lastUsedEventSeq = 100L,
        )
        var capturedImported: List<LearnEntity> = emptyList()
        var capturedShiftDelta = -1L
        val dao = mock<LearnDao>()
        whenever(dao.maxLastUsedEventSeq()).thenReturn(100L)
        whenever(dao.mergeImportedEntriesWithLocalShift(any(), any(), any())).doAnswer { invocation ->
            capturedImported = invocation.getArgument(0)
            capturedShiftDelta = invocation.getArgument(1)
            Unit
        }

        val repo = LearnRepository(dao)
        val costBeforeImport = LearningScorePolicy.effectiveCost(
            localRecentWord,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = 100L,
        )

        val remoteBackup = listOf(
            LearnEntity(input = "とうきょう", out = "東京", lastUsedAt = now, lastUsedEventSeq = 10_000L),
            LearnEntity(input = "おおさか", out = "大阪", lastUsedAt = now, lastUsedEventSeq = 9_960L),
            LearnEntity(input = "ほっかいどう", out = "北海道", lastUsedAt = now, lastUsedEventSeq = 500L),
            LearnEntity(input = "おきなわ", out = "沖縄", lastUsedAt = now, lastUsedEventSeq = 0L),
        )
        repo.mergeImportedEntries(remoteBackup)

        // Existing local rows shift UP by +9900 and currentEventSeq advances to 10_000,
        // preserving exact relative ages for BOTH local and imported words.
        assertEquals(9_900L, capturedShiftDelta)
        assertEquals(10_000L, repo.currentEventSeq)
        val shiftedLocal = localRecentWord.copy(lastUsedEventSeq = localRecentWord.lastUsedEventSeq + capturedShiftDelta)
        val costAfterImport = LearningScorePolicy.effectiveCost(
            shiftedLocal,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = repo.currentEventSeq,
        )
        assertEquals(costBeforeImport, costAfterImport)

        // Imported entries retain their full relative age spread (including legacy 0L).
        assertEquals(
            listOf(10_000L, 9_960L, 500L, 0L),
            capturedImported.map { it.lastUsedEventSeq },
        )
    }

    @Test
    fun importingEntriesFromLowerEventSeqDeviceShiftsImportedUpOntoLocalBaseline() = runBlocking {
        val now = 100L * dayMs
        var capturedImported: List<LearnEntity> = emptyList()
        var capturedShiftDelta = -1L
        val dao = mock<LearnDao>()
        whenever(dao.maxLastUsedEventSeq()).thenReturn(20_000L)
        whenever(dao.mergeImportedEntriesWithLocalShift(any(), any(), any())).doAnswer { invocation ->
            capturedImported = invocation.getArgument(0)
            capturedShiftDelta = invocation.getArgument(1)
            Unit
        }

        val repo = LearnRepository(dao)
        val remoteBackup = listOf(
            LearnEntity(input = "とうきょう", out = "東京", lastUsedAt = now, lastUsedEventSeq = 10_000L),
            LearnEntity(input = "ほっかいどう", out = "北海道", lastUsedAt = now, lastUsedEventSeq = 1L),
            LearnEntity(input = "おきなわ", out = "沖縄", lastUsedAt = now, lastUsedEventSeq = 0L),
        )
        repo.mergeImportedEntries(remoteBackup)

        assertEquals(0L, capturedShiftDelta)
        assertEquals(20_000L, repo.currentEventSeq)
        assertEquals(listOf(20_000L, 10_001L, 0L), capturedImported.map { it.lastUsedEventSeq })
    }

    @Test
    fun importingIntoEmptyLocalDevicePreservesRemoteRelativeEventSeq() = runBlocking {
        val now = 100L * dayMs
        var capturedImported: List<LearnEntity> = emptyList()
        var capturedShiftDelta = -1L
        val dao = mock<LearnDao>()
        whenever(dao.maxLastUsedEventSeq()).thenReturn(0L)
        whenever(dao.mergeImportedEntriesWithLocalShift(any(), any(), any())).doAnswer { invocation ->
            capturedImported = invocation.getArgument(0)
            capturedShiftDelta = invocation.getArgument(1)
            Unit
        }

        val repo = LearnRepository(dao)
        val remoteBackup = listOf(
            LearnEntity(input = "とうきょう", out = "東京", lastUsedAt = now, lastUsedEventSeq = 10_000L),
            LearnEntity(input = "おおさか", out = "大阪", lastUsedAt = now, lastUsedEventSeq = 8_000L),
        )
        repo.mergeImportedEntries(remoteBackup)

        assertEquals(0L, capturedShiftDelta)
        assertEquals(10_000L, repo.currentEventSeq)
        assertEquals(listOf(10_000L, 8_000L), capturedImported.map { it.lastUsedEventSeq })
    }
}

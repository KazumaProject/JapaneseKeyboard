package com.kazumaproject.markdownhelperkeyboard.learning.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LastLearnedCommitGuardTest {

    @Test
    fun immediateFullDeletionAndRecommitRollsBackNewAndExistingEntries() {
        val guard = LastLearnedCommitGuard(windowMs = 10_000L)
        guard.onLearnedCommit(
            originalReading = "こうせい",
            committedText = "構成",
            entries = listOf(
                LastLearnedCommitGuard.RecordedEntry("こうせい", "構成", wasNewEntry = true),
                LastLearnedCommitGuard.RecordedEntry("こう", "構", wasNewEntry = false),
            ),
            nowMs = 1_000L,
        )

        guard.onDeletion(deletedChars = 1, nowMs = 2_000L)
        assertNull(guard.consumeRollbackIfCorrected("こうせい", "校正", nowMs = 2_500L))

        guard.onDeletion(deletedChars = 1, nowMs = 3_000L)
        val plan = guard.consumeRollbackIfCorrected("こうせい", "校正", nowMs = 4_000L)
        assertNotNull(plan)
        assertEquals(listOf("こうせい" to "構成"), plan!!.toDelete)
        assertEquals(listOf("こう" to "構"), plan.toPenalize)

        // Plan is consumed once.
        assertNull(guard.consumeRollbackIfCorrected("こうせい", "厚生", nowMs = 4_500L))
    }

    @Test
    fun expiredWindowOrSameOutputDoesNotTriggerRollback() {
        val guard = LastLearnedCommitGuard(windowMs = 10_000L)
        guard.onLearnedCommit(
            originalReading = "こうせい",
            committedText = "構成",
            entries = listOf(LastLearnedCommitGuard.RecordedEntry("こうせい", "構成", wasNewEntry = true)),
            nowMs = 1_000L,
        )
        guard.onDeletion(deletedChars = 2, nowMs = 2_000L)
        assertNull(guard.consumeRollbackIfCorrected("こうせい", "構成", nowMs = 3_000L))
        assertNull(guard.consumeRollbackIfCorrected("こうせい", "校正", nowMs = 20_000L))
    }
}

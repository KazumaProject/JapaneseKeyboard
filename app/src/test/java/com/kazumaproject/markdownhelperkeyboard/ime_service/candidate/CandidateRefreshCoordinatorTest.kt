package com.kazumaproject.markdownhelperkeyboard.ime_service.candidate

import com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateRefreshCoordinatorTest {

    @Test
    fun emptyUpdatingDoesNotConsumeTheNextActiveCandidateTransition() {
        val afterDictionaryRefresh = CandidateRefreshTransitionPolicy.nextUiPreviousFlag(
            currentFlag = CandidateShowFlag.Updating,
            input = "",
        )

        assertEquals(CandidateShowFlag.Idle, afterDictionaryRefresh)
        assertTrue(
            CandidateRefreshTransitionPolicy.shouldEnterActiveCandidatePhase(
                previousFlag = afterDictionaryRefresh,
                currentFlag = CandidateShowFlag.Updating,
                input = "かな",
            )
        )
    }

    @Test
    fun nonEmptyUpdatingRemainsTheActiveCandidatePhase() {
        assertEquals(
            CandidateShowFlag.Updating,
            CandidateRefreshTransitionPolicy.nextUiPreviousFlag(
                currentFlag = CandidateShowFlag.Updating,
                input = "かな",
            )
        )
    }

    @Test
    fun repeatedUpdatingRequestsRemainDistinctAndCarryTheirInputSnapshot() {
        val coordinator = CandidateRefreshCoordinator()

        val first = coordinator.request("あ", CandidateShowFlag.Updating)
        val second = coordinator.request("あい", CandidateShowFlag.Updating)

        assertEquals(first.sessionId, second.sessionId)
        assertTrue(second.revision > first.revision)
        assertEquals("あい", coordinator.requests.value.input)
        assertEquals(CandidateShowFlag.Updating, coordinator.requests.value.flag)
        assertFalse(coordinator.isCurrent(first))
        assertTrue(coordinator.isCurrent(second))
    }

    @Test
    fun restartInvalidatesRequestsFromThePreviousEditorSession() {
        val coordinator = CandidateRefreshCoordinator()
        val oldRequest = coordinator.request("ふるい", CandidateShowFlag.Updating)

        val restarted = coordinator.restart()

        assertTrue(restarted.sessionId > oldRequest.sessionId)
        assertEquals(CandidateShowFlag.Idle, restarted.flag)
        assertEquals("", restarted.input)
        assertFalse(coordinator.isCurrent(oldRequest))
        assertTrue(coordinator.isCurrent(restarted))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun latestRequestCancelsOnlyCandidateWorkAndDoesNotBlockProducer() = runTest {
        val coordinator = CandidateRefreshCoordinator()
        val firstStarted = CompletableDeferred<Unit>()
        val completedInputs = mutableListOf<String>()
        val collector = launch {
            coordinator.requests.collectLatest { request ->
                if (request.flag == CandidateShowFlag.Idle) return@collectLatest
                if (request.input == "あ") {
                    firstStarted.complete(Unit)
                    CompletableDeferred<Unit>().await()
                }
                completedInputs += request.input
            }
        }

        coordinator.request("あ", CandidateShowFlag.Updating)
        firstStarted.await()
        repeat(10_000) { index ->
            coordinator.request("あ$index", CandidateShowFlag.Updating)
        }
        advanceUntilIdle()

        assertEquals(listOf("あ9999"), completedInputs)
        collector.cancel()
    }

    @Test
    fun cancelRevisionIsStrictlyMonotonicAcrossRequestsRestartAndInvalidate() {
        val coordinator = CandidateRefreshCoordinator()
        val seen = mutableListOf<Long>()

        val r1 = coordinator.request("あ", CandidateShowFlag.Updating) { seen += it.cancelRevision }
        val r2 = coordinator.request("あい", CandidateShowFlag.Updating) { seen += it.cancelRevision }
        val r3 = coordinator.restart { seen += it.cancelRevision }
        val r4 = coordinator.request("か", CandidateShowFlag.Updating) { seen += it.cancelRevision }
        val r5 = coordinator.invalidate { seen += it.cancelRevision }

        assertEquals(listOf(r1.cancelRevision, r2.cancelRevision, r3.cancelRevision, r4.cancelRevision, r5.cancelRevision), seen)
        for (i in 1 until seen.size) {
            assertTrue("cancelRevision must strictly increase: $seen", seen[i] > seen[i - 1])
        }
        // Per-session revision still resets on restart/invalidate while cancelRevision stays unique.
        assertEquals(1L, r3.revision)
        assertEquals(2L, r4.revision)
        assertEquals(1L, r5.revision)
        assertEquals(r5.cancelRevision, coordinator.currentCancelRevision())
    }

    @Test
    fun advanceCancelRevisionUpdatesCurrentCancelRevisionWithoutEmittingIdle() {
        val coordinator = CandidateRefreshCoordinator()
        val active = coordinator.request("きょうはいいてんきです", CandidateShowFlag.Updating)
        assertEquals(active.cancelRevision, coordinator.currentCancelRevision())

        val advanced = coordinator.advanceCancelRevision()

        assertTrue(advanced > active.cancelRevision)
        assertEquals(advanced, coordinator.currentCancelRevision())
        assertEquals(CandidateShowFlag.Updating, coordinator.requests.value.flag)
        assertEquals("きょうはいいてんきです", coordinator.requests.value.input)
        val next = coordinator.request("つぎ", CandidateShowFlag.Updating)
        assertTrue(next.cancelRevision > advanced)
        assertEquals(next.cancelRevision, coordinator.currentCancelRevision())
    }
}

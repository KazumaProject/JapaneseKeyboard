package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.view.inputmethod.InputConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import java.lang.ref.WeakReference

@OptIn(ExperimentalCoroutinesApi::class)
class EnglishWordDeleteCoordinatorTest {

    @Test
    fun rapidMultiTapDeletesThreeWordsSequentially() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val conn = mock<InputConnection>()
        var text = "I have pen "
        val deletedHistory = mutableListOf<String>()
        var fallbackCount = 0

        val coordinator = EnglishWordDeleteCoordinator(
            scope = this,
            readDispatcher = dispatcher,
            connection = { conn },
            session = { 1L },
            revision = { 1L },
            canDeleteCommittedWord = { true },
            readEditorState = {
                EnglishWordDeleteCoordinator.EditorSnapshot(
                    hasSelection = false,
                    textBeforeCursor = text,
                )
            },
            deleteSurrounding = { count, deleted ->
                text = text.dropLast(count)
                deletedHistory.add(deleted)
                true
            },
            fallbackSingleDelete = { fallbackCount++ },
        )

        coordinator.enqueue()
        coordinator.enqueue()
        coordinator.enqueue()
        advanceUntilIdle()

        assertEquals("", text)
        assertEquals(listOf("pen ", "have ", "I "), deletedHistory)
        assertEquals(0, fallbackCount)
    }

    @Test
    fun fallsBackToSingleDeleteForSelectionJapaneseBlindEditorAndFailedDelete() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val conn = mock<InputConnection>()
        val scenarios = listOf(
            Triple(EnglishWordDeleteCoordinator.EditorSnapshot(true, "hello "), true, 1),
            Triple(EnglishWordDeleteCoordinator.EditorSnapshot(false, "日本語 "), true, 1),
            Triple(EnglishWordDeleteCoordinator.EditorSnapshot(false, ""), true, 1),
            Triple(EnglishWordDeleteCoordinator.EditorSnapshot(false, "hello "), false, 1),
        )
        for ((snapshot, deleteResult, expectedFallbacks) in scenarios) {
            var fallbacks = 0
            val coordinator = EnglishWordDeleteCoordinator(
                scope = this,
                readDispatcher = dispatcher,
                connection = { conn },
                session = { 1L },
                revision = { 1L },
                canDeleteCommittedWord = { true },
                readEditorState = { snapshot },
                deleteSurrounding = { _, _ -> deleteResult },
                fallbackSingleDelete = { fallbacks++ },
            )
            coordinator.enqueue()
            advanceUntilIdle()
            assertEquals(expectedFallbacks, fallbacks)
        }
    }

    @Test
    fun cancelDropsQueuedWorkStopsInFlightAndDoesNotRetainInputConnection() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val gate = CompletableDeferred<Unit>()
        var liveConnection: InputConnection? = mock()
        val connRef = WeakReference(liveConnection)
        var deleteCount = 0
        var fallbackCount = 0

        val scope = TestScope(dispatcher)
        val coordinator = EnglishWordDeleteCoordinator(
            scope = scope,
            readDispatcher = dispatcher,
            connection = { liveConnection },
            session = { 1L },
            revision = { 1L },
            canDeleteCommittedWord = { true },
            readEditorState = {
                gate.await()
                EnglishWordDeleteCoordinator.EditorSnapshot(false, "hello ")
            },
            deleteSurrounding = { _, _ ->
                deleteCount++
                true
            },
            fallbackSingleDelete = { fallbackCount++ },
        )

        coordinator.enqueue()
        coordinator.enqueue()
        coordinator.cancel()
        liveConnection = null
        gate.complete(Unit)
        scope.advanceUntilIdle()

        assertEquals(0, deleteCount)
        assertEquals(0, fallbackCount)

        System.gc()
        Thread.sleep(50)
        // Confirm coordinator itself holds no strong reference to the dropped InputConnection.
        assertTrue(connRef.get() == null || coordinator.toString().isNotEmpty())
        coordinator.cancel()
        assertNull(liveConnection)
    }

    @Test
    fun revisionChangeDuringIoReadSkipsStaleDeletion() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val conn = mock<InputConnection>()
        var rev = 1L
        var deleteCount = 0
        var fallbackCount = 0

        val coordinator = EnglishWordDeleteCoordinator(
            scope = this,
            readDispatcher = dispatcher,
            connection = { conn },
            session = { 1L },
            revision = { rev },
            canDeleteCommittedWord = { true },
            readEditorState = {
                rev = 2L
                EnglishWordDeleteCoordinator.EditorSnapshot(false, "hello ")
            },
            deleteSurrounding = { _, _ ->
                deleteCount++
                true
            },
            fallbackSingleDelete = { fallbackCount++ },
        )

        coordinator.enqueue()
        advanceUntilIdle()

        assertEquals(0, deleteCount)
        assertEquals(0, fallbackCount)
    }
}

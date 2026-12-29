package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.view.inputmethod.InputConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock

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
    fun rapidMultiTapAcrossDoubleSpaceAndPunctuationDeletesSynchronously() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val conn = mock<InputConnection>()

        var doubleSpaceText = "hello  "
        val doubleSpaceDeletes = mutableListOf<String>()
        val doubleSpaceCoordinator = EnglishWordDeleteCoordinator(
            scope = this,
            readDispatcher = dispatcher,
            connection = { conn },
            session = { 1L },
            revision = { 1L },
            canDeleteCommittedWord = { true },
            readEditorState = {
                EnglishWordDeleteCoordinator.EditorSnapshot(false, doubleSpaceText)
            },
            deleteSurrounding = { count, deleted ->
                doubleSpaceText = doubleSpaceText.dropLast(count)
                doubleSpaceDeletes.add(deleted)
                true
            },
            fallbackSingleDelete = {},
        )
        doubleSpaceCoordinator.enqueue()
        doubleSpaceCoordinator.enqueue()
        advanceUntilIdle()
        assertEquals("", doubleSpaceText)
        assertEquals(listOf(" ", "hello "), doubleSpaceDeletes)

        var punctText = "hello. "
        val punctDeletes = mutableListOf<String>()
        val punctCoordinator = EnglishWordDeleteCoordinator(
            scope = this,
            readDispatcher = dispatcher,
            connection = { conn },
            session = { 1L },
            revision = { 1L },
            canDeleteCommittedWord = { true },
            readEditorState = {
                EnglishWordDeleteCoordinator.EditorSnapshot(false, punctText)
            },
            deleteSurrounding = { count, deleted ->
                punctText = punctText.dropLast(count)
                punctDeletes.add(deleted)
                true
            },
            fallbackSingleDelete = {},
        )
        punctCoordinator.enqueue()
        punctCoordinator.enqueue()
        punctCoordinator.enqueue()
        advanceUntilIdle()
        assertEquals("", punctText)
        assertEquals(listOf(" ", ".", "hello"), punctDeletes)
    }

    @Test
    fun fallsBackToSingleDeleteForSelectionBlindEditorAndFailedDelete() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val conn = mock<InputConnection>()
        val scenarios = listOf(
            Triple(EnglishWordDeleteCoordinator.EditorSnapshot(true, "hello "), true, true),
            Triple(EnglishWordDeleteCoordinator.EditorSnapshot(false, ""), true, false),
            Triple(EnglishWordDeleteCoordinator.EditorSnapshot(false, "hello "), false, false),
        )
        for ((snapshot, deleteResult, expectedHasSelection) in scenarios) {
            val fallbackArgs = mutableListOf<Boolean>()
            val coordinator = EnglishWordDeleteCoordinator(
                scope = this,
                readDispatcher = dispatcher,
                connection = { conn },
                session = { 1L },
                revision = { 1L },
                canDeleteCommittedWord = { true },
                readEditorState = { snapshot },
                deleteSurrounding = { _, _ -> deleteResult },
                fallbackSingleDelete = { fallbackArgs.add(it) },
            )
            coordinator.enqueue()
            advanceUntilIdle()
            assertEquals(listOf(expectedHasSelection), fallbackArgs)
        }
    }

    @Test
    fun cancelDropsQueuedWorkCancelsWorkerAndHoldsNoInputConnectionField() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val gate = CompletableDeferred<Unit>()
        var liveConnection: InputConnection? = mock()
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
        assertTrue(coordinator.isActiveForTest())
        assertEquals(2, coordinator.pendingCountForTest())

        coordinator.cancel()
        assertFalse(coordinator.isActiveForTest())
        assertEquals(0, coordinator.pendingCountForTest())

        liveConnection = null
        gate.complete(Unit)
        scope.advanceUntilIdle()

        assertEquals(0, deleteCount)
        assertEquals(0, fallbackCount)
        val hasInputConnectionField = coordinator.javaClass.declaredFields.any {
            InputConnection::class.java.isAssignableFrom(it.type)
        }
        assertFalse("Coordinator must not store a strong InputConnection field", hasInputConnectionField)
    }

    @Test
    fun revisionOrSelectionRevisionChangeDuringIoReadSkipsStaleDeletion() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val conn = mock<InputConnection>()

        var rev = 1L
        var deleteCount = 0
        var fallbackCount = 0
        val revCoordinator = EnglishWordDeleteCoordinator(
            scope = this,
            readDispatcher = dispatcher,
            connection = { conn },
            session = { 1L },
            revision = { rev },
            selectionRevision = { 1L },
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
        revCoordinator.enqueue()
        advanceUntilIdle()
        assertEquals(0, deleteCount)
        assertEquals(0, fallbackCount)

        var selRev = 1L
        val selCoordinator = EnglishWordDeleteCoordinator(
            scope = this,
            readDispatcher = dispatcher,
            connection = { conn },
            session = { 1L },
            revision = { 1L },
            selectionRevision = { selRev },
            canDeleteCommittedWord = { true },
            readEditorState = {
                selRev = 2L
                EnglishWordDeleteCoordinator.EditorSnapshot(false, "hello ")
            },
            deleteSurrounding = { _, _ ->
                deleteCount++
                true
            },
            fallbackSingleDelete = { fallbackCount++ },
        )
        selCoordinator.enqueue()
        advanceUntilIdle()
        assertEquals(0, deleteCount)
        assertEquals(0, fallbackCount)
    }

    @Test
    fun selectionChangeDuringReadDiscardsEveryQueuedTapBeforeNextDelete() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val conn = mock<InputConnection>()
        var selectionRev = 1L
        var text = "I have pen "
        val coordinator = EnglishWordDeleteCoordinator(
            scope = this,
            readDispatcher = dispatcher,
            connection = { conn },
            session = { 1L },
            revision = { 1L },
            selectionRevision = { selectionRev },
            canDeleteCommittedWord = { true },
            readEditorState = {
                val before = text
                if (selectionRev == 1L) {
                    selectionRev++
                    text = "I have "
                }
                EnglishWordDeleteCoordinator.EditorSnapshot(false, before)
            },
            deleteSurrounding = { count, _ ->
                text = text.dropLast(count)
                true
            },
            fallbackSingleDelete = { error("Unexpected single delete") },
        )

        coordinator.enqueue()
        coordinator.enqueue()
        advanceUntilIdle()
        assertEquals("I have ", text)

        coordinator.enqueue()
        advanceUntilIdle()
        assertEquals("I ", text)
        assertEquals(0, coordinator.pendingCountForTest())
    }

    @Test
    fun selectionChangeBeforeWorkerStartsInvalidatesTap() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val conn = mock<InputConnection>()
        var selectionRev = 1L
        var deletes = 0
        val coordinator = EnglishWordDeleteCoordinator(
            scope = this,
            readDispatcher = dispatcher,
            connection = { conn },
            session = { 1L },
            revision = { 1L },
            selectionRevision = { selectionRev },
            canDeleteCommittedWord = { true },
            readEditorState = { EnglishWordDeleteCoordinator.EditorSnapshot(false, "I have ") },
            deleteSurrounding = { _, _ -> deletes++; true },
            fallbackSingleDelete = { error("Unexpected single delete") },
        )
        coordinator.enqueue()
        selectionRev++
        advanceUntilIdle()
        assertEquals(0, deletes)
    }
}

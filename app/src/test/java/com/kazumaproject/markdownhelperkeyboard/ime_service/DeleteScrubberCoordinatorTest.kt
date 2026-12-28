package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.view.inputmethod.ExtractedText
import android.view.inputmethod.InputConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeleteScrubberCoordinatorTest {

    private class Harness(
        val scope: CoroutineScope,
        val dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        var connection: InputConnection?,
        var generation: Long = 1L,
        var mutationRevision: Long = 1L,
        var selectionRevision: Long = 1L,
        var input: String = "",
        var tail: String = "",
        var henkan: Boolean = false,
        var selectMode: Boolean = false,
        var password: Boolean = false,
    ) {
        val previewEvents = mutableListOf<DeleteScrubberCoordinator.PreviewState>()
        val deletedHistory = mutableListOf<String>()
        var committedDeleteAppliedCount = 0
        var lastDeletedCharCount = 0
        var lastResolvedMaxCount: Int? = null
        var lastPreeditPreview: Triple<String, String, Int>? = null
        var lastPreeditRestore: Pair<String, String>? = null
        var lastPreeditCommit: Triple<String, String, String>? = null
        var lastGateFinishInput: String? = null
        var gateOpen = false

        val coordinator = DeleteScrubberCoordinator(
            scope = scope,
            readMutex = Mutex(),
            currentConnection = { connection },
            currentGeneration = { generation },
            currentMutationRevision = { mutationRevision },
            currentSelectionRevision = { selectionRevision },
            currentInput = { input },
            currentTail = { tail },
            isHenkanActive = { henkan },
            isSelectModeActive = { selectMode },
            isPassword = { password },
            canBeginPreeditGate = {
                if (gateOpen) false else { gateOpen = true; true }
            },
            onPreeditGateFinish = { finalInput ->
                gateOpen = false
                lastGateFinishInput = finalInput
            },
            onRenderPreeditPreview = { initIn, initTail, kept ->
                lastPreeditPreview = Triple(initIn, initTail, kept)
            },
            onRestorePreedit = { initIn, initTail ->
                lastPreeditRestore = initIn to initTail
            },
            onCommitPreedit = { initIn, initTail, newIn ->
                lastPreeditCommit = Triple(initIn, initTail, newIn)
                input = newIn
            },
            onRecordCommittedDeleteHistory = { deletedHistory.add(it) },
            onCommittedDeleteApplied = { deletedChars ->
                committedDeleteAppliedCount++
                lastDeletedCharCount = deletedChars
            },
            onMaxCountResolved = { lastResolvedMaxCount = it },
            onPreviewChanged = { previewEvents.add(it) },
            readDispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
    }

    private fun extractedOf(
        text: String,
        selStart: Int,
        selEnd: Int = selStart,
        startOffset: Int = 0,
        partialStartOffset: Int = -1,
    ) = ExtractedText().apply {
        this.text = text
        this.selectionStart = selStart
        this.selectionEnd = selEnd
        this.startOffset = startOffset
        this.partialStartOffset = partialStartOffset
    }

    @Test
    fun windowedExtractedTextOffsetsSelectionAndDeletesOnCommit() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val ic = mock(InputConnection::class.java)
            `when`(ic.getExtractedText(any(), anyInt()))
                .thenReturn(extractedOf("See you Friday after work", selStart = 25, startOffset = 1000))
            `when`(ic.setSelection(anyInt(), anyInt())).thenReturn(true)
            `when`(ic.deleteSurroundingText(anyInt(), anyInt())).thenReturn(true)

            val h = Harness(scope, dispatcher, ic)
            assertEquals(0, h.coordinator.startSession())
            advanceUntilIdle()
            assertEquals(25, h.lastResolvedMaxCount)

            h.coordinator.update(4) // "work"
            verify(ic).setSelection(1021, 1025)
            assertEquals("work", h.previewEvents.last().pendingDeletedText)
            assertEquals("See you Friday after ", h.previewEvents.last().remainingPrefix)

            h.coordinator.update(10) // "after work"
            verify(ic).setSelection(1015, 1025)
            // Older echo must still be recognized as expected during rapid scrubbing.
            assertTrue(h.coordinator.isExpectedSelectionEcho(1021, 1025))
            assertTrue(h.coordinator.isExpectedSelectionEcho(1015, 1025))
            assertFalse(h.coordinator.isExpectedSelectionEcho(500, 500))

            h.coordinator.commit(4)
            verify(ic).setSelection(1025, 1025)
            verify(ic).deleteSurroundingText(4, 0)
            assertEquals(listOf("work"), h.deletedHistory)
            assertEquals(1, h.committedDeleteAppliedCount)
            assertEquals(4, h.lastDeletedCharCount)
            assertFalse(h.coordinator.isActive)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun commitFallsBackToEmptyCommitWhenSetSelectionIgnored() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val ic = mock(InputConnection::class.java)
            `when`(ic.getExtractedText(any(), anyInt()))
                .thenReturn(extractedOf("Hello world", selStart = 11, startOffset = 0))
            `when`(ic.setSelection(6, 11)).thenReturn(true)
            `when`(ic.setSelection(11, 11)).thenReturn(false)
            `when`(ic.commitText("", 1)).thenReturn(true)

            val h = Harness(scope, dispatcher, ic)
            h.coordinator.startSession()
            advanceUntilIdle()
            h.coordinator.update(5)
            h.coordinator.commit(5)

            verify(ic, never()).deleteSurroundingText(anyInt(), anyInt())
            verify(ic).commitText("", 1)
            assertEquals(listOf("world"), h.deletedHistory)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun partialWindowExtractedTextFallsBackToGetTextBeforeCursorWithoutSetSelection() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val ic = mock(InputConnection::class.java)
            `when`(ic.getExtractedText(any(), anyInt()))
                .thenReturn(extractedOf("partial", selStart = 7, partialStartOffset = 0))
            `when`(ic.getSelectedText(0)).thenReturn(null)
            `when`(ic.getTextBeforeCursor(anyInt(), anyInt()))
                .thenReturn("あいう😀")
            `when`(ic.deleteSurroundingText(anyInt(), anyInt())).thenReturn(true)

            val h = Harness(scope, dispatcher, ic)
            h.coordinator.startSession()
            advanceUntilIdle()
            // Grapheme count: あ, い, う, 😀 = 4
            assertEquals(4, h.lastResolvedMaxCount)

            h.coordinator.update(1)
            verify(ic, never()).setSelection(anyInt(), anyInt())
            assertEquals("😀", h.previewEvents.last().pendingDeletedText)
            assertEquals("あいう", h.previewEvents.last().remainingPrefix)

            h.coordinator.commit(1)
            // Emoji surrogate pair = 2 UTF-16 chars
            verify(ic).deleteSurroundingText(2, 0)
            assertEquals(listOf("😀"), h.deletedHistory)
            assertEquals(2, h.lastDeletedCharCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun passwordScrubbingNeverPublishesTextOrRecordsDeletedContent() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val ic = mock(InputConnection::class.java)
        `when`(ic.getExtractedText(any(), anyInt())).thenReturn(extractedOf("abcdefghij", 10))
        `when`(ic.deleteSurroundingText(anyInt(), anyInt())).thenReturn(true)
        for (input in listOf("", "abcdefghij")) {
            val h = Harness(this, dispatcher, ic, input = input, password = true)
            h.coordinator.startSession()
            advanceUntilIdle()
            h.coordinator.update(4)
            h.coordinator.commit(4)
            assertTrue(h.previewEvents.all { it == DeleteScrubberCoordinator.PreviewState.Hidden })
            assertTrue(h.deletedHistory.isEmpty())
            if (input.isEmpty()) {
                verify(ic).deleteSurroundingText(4, 0)
            } else {
                assertEquals("abcdef", h.input)
            }
        }
    }

    @Test
    fun cappedPreviewNeverSplitsAnEmojiOrVoicedKana() = runTest {
        for (cluster in listOf("😀", "か\u3099", "あ")) {
            assertCappedDeletion(cluster)
        }
    }

    private fun TestScope.assertCappedDeletion(cluster: String) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val suffix = "あ".repeat(DeleteScrubberCoordinator.MAX_PREVIEW_CHARS - 1)
        val text = cluster + suffix
        val expected = if (cluster.length == 1) text else suffix
        for (hasExtracted in listOf(true, false)) {
            val ic = mock(InputConnection::class.java)
            if (hasExtracted) {
                `when`(ic.getExtractedText(any(), anyInt())).thenReturn(extractedOf(text, text.length))
            } else {
                `when`(ic.getTextBeforeCursor(anyInt(), anyInt())).thenAnswer {
                    text.takeLast(it.getArgument<Int>(0))
                }
            }
            `when`(ic.deleteSurroundingText(anyInt(), anyInt())).thenReturn(true)
            val h = Harness(this, dispatcher, ic)
            h.coordinator.startSession()
            advanceUntilIdle()
            h.coordinator.update(Int.MAX_VALUE)
            assertEquals(expected, h.previewEvents.last().pendingDeletedText)
            h.coordinator.commit(Int.MAX_VALUE)
            verify(ic).deleteSurroundingText(expected.length, 0)
            assertEquals(listOf(expected), h.deletedHistory)
        }
    }

    @Test
    fun preeditChangedByAnotherKeyIsNeverOverwrittenByScrubber() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        for (cancel in listOf(false, true)) {
            val h = Harness(this, dispatcher, mock(InputConnection::class.java), input = "きょう")
            h.coordinator.startSession()
            h.coordinator.update(1)
            h.input = "きょうは"
            if (cancel) h.coordinator.cancel() else h.coordinator.commit(1)
            assertNull(h.lastPreeditRestore)
            assertNull(h.lastPreeditCommit)
            assertEquals("きょうは", h.lastGateFinishInput)
            assertFalse(h.gateOpen)
        }
    }

    @Test
    fun preeditCommitPreservesTailDisjointnessAndZeroCancelsCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val ic = mock(InputConnection::class.java)
            val h = Harness(scope, dispatcher, ic, input = "きょうは", tail = "いい")
            assertEquals(4, h.coordinator.startSession())
            assertTrue(h.gateOpen)

            h.coordinator.update(2)
            assertEquals(Triple("きょうは", "いい", 2), h.lastPreeditPreview)
            assertEquals("いい", h.tail) // tail untouched during preview

            h.coordinator.commit(0)
            assertEquals("きょうは" to "いい", h.lastPreeditRestore)
            assertEquals("きょうは", h.input)
            assertEquals("いい", h.tail)
            assertFalse(h.gateOpen)
            assertNull(h.lastPreeditCommit)

            // Now commit deleting 2 graphemes
            assertEquals(4, h.coordinator.startSession())
            h.coordinator.update(2)
            h.coordinator.commit(2)
            assertEquals(Triple("きょうは", "いい", "きょ"), h.lastPreeditCommit)
            assertEquals("きょ", h.input)
            assertEquals("いい", h.tail)
            assertFalse(h.gateOpen)
            assertEquals("きょ", h.lastGateFinishInput)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun staleGenerationAndHenkanGuardsPreventUnsafeCommits() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val ic = mock(InputConnection::class.java)
            `when`(ic.getExtractedText(any(), anyInt()))
                .thenReturn(extractedOf("abcde", selStart = 5))
            `when`(ic.setSelection(anyInt(), anyInt())).thenReturn(true)

            val h = Harness(scope, dispatcher, ic, henkan = true)
            assertNull(h.coordinator.startSession())

            h.henkan = false
            h.selectMode = true
            assertNull(h.coordinator.startSession())

            h.selectMode = false
            h.tail = "残り"
            assertNull(h.coordinator.startSession())
            h.tail = ""

            h.coordinator.startSession()
            h.generation = 2L // Stale session before IO completes
            advanceUntilIdle()
            assertFalse(h.coordinator.isActive)
            verify(ic, never()).deleteSurroundingText(anyInt(), anyInt())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancelOnCommittedTextCollapsesModifiedSelectionAndRecordsNothing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val ic = mock(InputConnection::class.java)
            `when`(ic.getExtractedText(any(), anyInt()))
                .thenReturn(extractedOf("abcdef", selStart = 6))
            `when`(ic.setSelection(anyInt(), anyInt())).thenReturn(true)

            val h = Harness(scope, dispatcher, ic)
            h.coordinator.startSession()
            advanceUntilIdle()
            h.coordinator.update(3)
            verify(ic).setSelection(3, 6)

            h.coordinator.cancel()
            verify(ic).setSelection(6, 6)
            verify(ic, never()).deleteSurroundingText(anyInt(), anyInt())
            assertTrue(h.deletedHistory.isEmpty())
            assertFalse(h.coordinator.isActive)
            assertTrue(h.coordinator.isExpectedSelectionEcho(6, 6))
        } finally {
            scope.cancel()
        }
    }
}

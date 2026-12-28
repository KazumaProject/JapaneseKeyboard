package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.BreakIterator
import java.util.Locale

/**
 * Coordinates the Android-recommended Hybrid Delete Key Scrubber preview and atomic commit:
 *
 * - Committed text: previews up to [MAX_PREVIEW_CHARS] before the cursor off-main with full windowed
 *   `ExtractedText` (`startOffset >= 0`, `partialStartOffset < 0`, bounds) validation, highlights
 *   the pending range in the host editor via `setSelection` when absolute coordinates are reliable,
 *   and publishes the rich red-strikethrough preview for the IME bar above the keyboard.
 * - Uncommitted preedit: snapshots `(inputString, stringInTail)` without ever mutating
 *   `stringInTail`, shows a styled composing preview + IME bar preview while conversion updates
 *   are suspended, and commits atomically via [commitPreedit] (or [clearFinalPreedit]).
 */
internal class DeleteScrubberCoordinator(
    private val scope: CoroutineScope,
    private val readMutex: Mutex,
    private val currentConnection: () -> InputConnection?,
    private val currentGeneration: () -> Long,
    private val currentMutationRevision: () -> Long,
    private val currentSelectionRevision: () -> Long,
    private val currentInput: () -> String,
    private val currentTail: () -> String,
    private val isHenkanActive: () -> Boolean,
    private val isSelectModeActive: () -> Boolean,
    private val isPassword: () -> Boolean,
    private val canBeginPreeditGate: () -> Boolean,
    private val onPreeditGateFinish: (String) -> Unit,
    private val onRenderPreeditPreview: (initialInput: String, initialTail: String, keptCharCount: Int) -> Unit,
    private val onRestorePreedit: (initialInput: String, initialTail: String) -> Unit,
    private val onCommitPreedit: (initialInput: String, initialTail: String, newInput: String) -> Unit,
    private val onRecordCommittedDeleteHistory: (deletedText: String) -> Unit,
    private val onCommittedDeleteApplied: (deletedCharCount: Int) -> Unit,
    private val onMaxCountResolved: (maxCount: Int) -> Unit,
    private val onPreviewChanged: (PreviewState) -> Unit,
    private val readDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) {
    internal data class PreviewState(
        val visible: Boolean,
        val deleteCount: Int = 0,
        val remainingPrefix: String = "",
        val pendingDeletedText: String = "",
        val isComposing: Boolean = false,
    ) {
        companion object {
            val Hidden = PreviewState(visible = false)
        }
    }

    private sealed class Session {
        abstract val connection: InputConnection
        abstract val generation: Long
        abstract val mutationRevision: Long

        data class Committed(
            override val connection: InputConnection,
            override val generation: Long,
            override val mutationRevision: Long,
            val selectionRevision: Long,
            var snapshotLoaded: Boolean = false,
            var aborted: Boolean = false,
            var beforeText: String = "",
            var graphemeBoundaries: IntArray = IntArray(1) { 0 },
            var anchorAbsoluteEnd: Int? = null,
            var selectionModified: Boolean = false,
            var latestRequestedCount: Int = 0,
            val pendingSelectionEchoes: ArrayDeque<Pair<Int, Int>> = ArrayDeque(),
        ) : Session() {
            val maxDeletableCount: Int
                get() = (graphemeBoundaries.size - 1).coerceAtLeast(0)
        }

        data class Preedit(
            override val connection: InputConnection,
            override val generation: Long,
            override val mutationRevision: Long,
            val initialInput: String,
            val initialTail: String,
            val graphemeBoundaries: IntArray,
            var currentDeleteCount: Int = 0,
        ) : Session() {
            val maxDeletableCount: Int
                get() = (graphemeBoundaries.size - 1).coerceAtLeast(0)
        }
    }

    private data class SnapshotReadResult(
        val aborted: Boolean,
        val beforeText: String,
        val anchorAbsoluteEnd: Int?,
    )

    private fun publishPreview(state: PreviewState) {
        // Keep the ruler and cancel gesture available without exposing editor text.
        onPreviewChanged(if (isPassword()) PreviewState.Hidden else state)
    }

    private var activeSession: Session? = null
    private var snapshotJob: Job? = null
    private var pendingCollapseEcho: Pair<Int, Int>? = null

    val isActive: Boolean
        get() = activeSession != null

    /**
     * Begins a new scrubber session.
     *
     * Returns the initial max deletable count (`0` for committed text until async IO completes,
     * after which [onMaxCountResolved] pushes the real count). Returns `null` if scrubbing cannot
     * start in the current state (e.g., no connection, Henkan, or select mode).
     */
    fun startSession(): Int? {
        cancel()
        val connection = currentConnection() ?: return null
        if (isHenkanActive() || isSelectModeActive()) return null

        val input = currentInput()
        val tail = currentTail()
        val generation = currentGeneration()
        val mutationRevision = currentMutationRevision()

        if (input.isNotEmpty()) {
            if (!canBeginPreeditGate()) return null
            val boundaries = computeGraphemeBoundaries(input)
            val session = Session.Preedit(
                connection = connection,
                generation = generation,
                mutationRevision = mutationRevision,
                initialInput = input,
                initialTail = tail,
                graphemeBoundaries = boundaries,
            )
            activeSession = session
            publishPreview(
                PreviewState(
                    visible = true,
                    deleteCount = 0,
                    remainingPrefix = input,
                    pendingDeletedText = "",
                    isComposing = true,
                ),
            )
            return session.maxDeletableCount
        }

        // Only scrub committed text when there is no unwritten trailing preedit.
        if (tail.isNotEmpty()) return null

        val selectionRevision = currentSelectionRevision()
        val session = Session.Committed(
            connection = connection,
            generation = generation,
            mutationRevision = mutationRevision,
            selectionRevision = selectionRevision,
        )
        activeSession = session
        publishPreview(
            PreviewState(
                visible = true,
                deleteCount = 0,
                remainingPrefix = "",
                pendingDeletedText = "",
                isComposing = false,
            ),
        )
        snapshotJob = scope.launch {
            val result = readMutex.withLock {
                withContext(readDispatcher) {
                    readCommittedSnapshot(connection)
                }
            }
            withContext(mainDispatcher) {
                if (activeSession !== session) return@withContext
                if (currentConnection() !== session.connection ||
                    currentGeneration() != session.generation ||
                    currentMutationRevision() != session.mutationRevision ||
                    currentSelectionRevision() != session.selectionRevision ||
                    currentInput().isNotEmpty() ||
                    currentTail().isNotEmpty() ||
                    isHenkanActive()
                ) {
                    cancel()
                    return@withContext
                }
                if (result.aborted) {
                    session.aborted = true
                    session.snapshotLoaded = true
                    onMaxCountResolved(0)
                    return@withContext
                }
                session.beforeText = result.beforeText
                session.graphemeBoundaries = computeGraphemeBoundaries(session.beforeText)
                session.anchorAbsoluteEnd = result.anchorAbsoluteEnd
                session.snapshotLoaded = true
                onMaxCountResolved(session.maxDeletableCount)
                if (session.latestRequestedCount > 0) {
                    applyCommittedPreview(session, session.latestRequestedCount)
                }
            }
        }
        return 0
    }

    private fun Session.Preedit.isCurrent(): Boolean =
        currentConnection() === connection &&
            currentGeneration() == generation &&
            currentMutationRevision() == mutationRevision &&
            currentInput() == initialInput &&
            currentTail() == initialTail &&
            !isHenkanActive() && !isSelectModeActive()

    fun update(deleteCount: Int) {
        val session = activeSession ?: return
        val count = deleteCount.coerceAtLeast(0)
        when (session) {
            is Session.Preedit -> {
                if (!session.isCurrent()) {
                    cancel()
                    return
                }
                val clamped = count.coerceIn(0, session.maxDeletableCount)
                session.currentDeleteCount = clamped
                val keepIdx = session.graphemeBoundaries[session.maxDeletableCount - clamped]
                val remaining = session.initialInput.substring(0, keepIdx)
                val deleted = session.initialInput.substring(keepIdx)
                onRenderPreeditPreview(session.initialInput, session.initialTail, keepIdx)
                publishPreview(
                    PreviewState(
                        visible = true,
                        deleteCount = clamped,
                        remainingPrefix = remaining,
                        pendingDeletedText = deleted,
                        isComposing = true,
                    ),
                )
            }

            is Session.Committed -> {
                session.latestRequestedCount = count
                if (!session.snapshotLoaded || session.aborted) return
                applyCommittedPreview(session, count)
            }
        }
    }

    fun commit(deleteCount: Int) {
        snapshotJob?.cancel()
        snapshotJob = null
        val session = activeSession ?: return
        activeSession = null
        onPreviewChanged(PreviewState.Hidden)

        when (session) {
            is Session.Preedit -> {
                val clamped = deleteCount.coerceIn(0, session.maxDeletableCount)
                if (!session.isCurrent()) {
                    onPreeditGateFinish(currentInput())
                    return
                }
                if (clamped == 0) {
                    onRestorePreedit(session.initialInput, session.initialTail)
                    onPreeditGateFinish(session.initialInput)
                    return
                }
                val keepIdx = session.graphemeBoundaries[session.maxDeletableCount - clamped]
                val newInput = session.initialInput.substring(0, keepIdx)
                onCommitPreedit(session.initialInput, session.initialTail, newInput)
                onPreeditGateFinish(newInput)
            }

            is Session.Committed -> {
                val validContext = currentConnection() === session.connection &&
                    currentGeneration() == session.generation &&
                    currentMutationRevision() == session.mutationRevision &&
                    currentInput().isEmpty() &&
                    currentTail().isEmpty() &&
                    !isHenkanActive()

                if (!validContext || !session.snapshotLoaded || session.aborted) {
                    restoreSelectionIfNeeded(session)
                    return
                }

                val clamped = deleteCount.coerceIn(0, session.maxDeletableCount)
                if (clamped == 0) {
                    restoreSelectionIfNeeded(session)
                    return
                }

                val keepIdx = session.graphemeBoundaries[session.maxDeletableCount - clamped]
                val charCount = session.beforeText.length - keepIdx
                if (charCount <= 0) {
                    restoreSelectionIfNeeded(session)
                    return
                }
                val deletedText = session.beforeText.substring(keepIdx)
                val connection = session.connection
                val anchorEnd = session.anchorAbsoluteEnd
                connection.beginBatchEdit()
                try {
                    val deleted = if (session.selectionModified && anchorEnd != null) {
                        val collapsed = runCatching {
                            connection.setSelection(anchorEnd, anchorEnd)
                        }.getOrDefault(false)
                        if (collapsed) {
                            connection.deleteSurroundingText(charCount, 0)
                        } else {
                            // Editor ignored setSelection; clear the active selected range directly.
                            connection.commitText("", 1)
                        }
                    } else {
                        connection.deleteSurroundingText(charCount, 0)
                    }
                    if (deleted) {
                        onCommittedDeleteApplied(deletedText.length)
                        if (!isPassword() && deletedText.isNotEmpty()) {
                            onRecordCommittedDeleteHistory(deletedText)
                        }
                    }
                } finally {
                    connection.endBatchEdit()
                }
            }
        }
    }

    fun cancel() {
        snapshotJob?.cancel()
        snapshotJob = null
        val session = activeSession ?: return
        activeSession = null
        onPreviewChanged(PreviewState.Hidden)

        when (session) {
            is Session.Preedit -> {
                if (session.isCurrent()) {
                    onRestorePreedit(session.initialInput, session.initialTail)
                }
                onPreeditGateFinish(currentInput())
            }

            is Session.Committed -> {
                if (currentConnection() === session.connection &&
                    currentGeneration() == session.generation
                ) {
                    restoreSelectionIfNeeded(session)
                }
            }
        }
    }

    /**
     * Returns true when an `onUpdateSelection` callback matches the selection range we just
     * issued as part of an active scrubber preview or collapse restore.
     */
    fun isExpectedSelectionEcho(newSelStart: Int, newSelEnd: Int): Boolean {
        val collapse = pendingCollapseEcho
        if (collapse != null) {
            pendingCollapseEcho = null
            if (newSelStart == collapse.first && newSelEnd == collapse.second) {
                return true
            }
        }
        val session = activeSession as? Session.Committed ?: return false
        val echoes = session.pendingSelectionEchoes
        var matchedIndex = -1
        for (i in echoes.indices) {
            val (s, e) = echoes[i]
            val matchesForward = newSelStart == s && newSelEnd == e
            val matchesReverse = newSelStart == e && newSelEnd == s
            if (matchesForward || matchesReverse) {
                matchedIndex = i
                break
            }
        }
        if (matchedIndex >= 0) {
            repeat(matchedIndex + 1) { echoes.removeFirstOrNull() }
            return true
        }
        return false
    }

    fun clearPendingEcho() {
        pendingCollapseEcho = null
    }

    private fun applyCommittedPreview(session: Session.Committed, requestedCount: Int) {
        val clamped = requestedCount.coerceIn(0, session.maxDeletableCount)
        val keepIdx = session.graphemeBoundaries[session.maxDeletableCount - clamped]
        val remaining = session.beforeText.substring(0, keepIdx)
        val deleted = session.beforeText.substring(keepIdx)

        val anchorEnd = session.anchorAbsoluteEnd
        if (anchorEnd != null && currentConnection() === session.connection) {
            val targetStart = (anchorEnd - deleted.length).coerceAtLeast(0)
            if (clamped > 0 || session.selectionModified) {
                val range = targetStart to anchorEnd
                val echoes = session.pendingSelectionEchoes
                if (echoes.size >= MAX_PENDING_SELECTION_ECHOES) {
                    echoes.removeFirstOrNull()
                }
                echoes.addLast(range)
                val accepted = runCatching {
                    session.connection.setSelection(targetStart, anchorEnd)
                }.getOrDefault(false)
                if (accepted) {
                    session.selectionModified = (clamped > 0)
                }
            }
        }

        publishPreview(
            PreviewState(
                visible = true,
                deleteCount = clamped,
                remainingPrefix = remaining,
                pendingDeletedText = deleted,
                isComposing = false,
            ),
        )
    }

    private fun restoreSelectionIfNeeded(session: Session.Committed) {
        val anchorEnd = session.anchorAbsoluteEnd
        if (session.selectionModified && anchorEnd != null && currentConnection() === session.connection) {
            pendingCollapseEcho = anchorEnd to anchorEnd
            runCatching {
                session.connection.setSelection(anchorEnd, anchorEnd)
            }
        }
    }

    private fun readCommittedSnapshot(connection: InputConnection): SnapshotReadResult {
        val extracted = runCatching {
            connection.getExtractedText(ExtractedTextRequest(), 0)
        }.getOrNull()
        val text = extracted?.text
        if (extracted != null &&
            text != null &&
            extracted.startOffset >= 0 &&
            extracted.partialStartOffset < 0 &&
            extracted.selectionStart in 0..text.length &&
            extracted.selectionEnd in 0..text.length
        ) {
            val selStart = extracted.selectionStart
            val selEnd = extracted.selectionEnd
            if (selStart != selEnd) {
                // Do not clobber an existing user selection.
                return SnapshotReadResult(aborted = true, beforeText = "", anchorAbsoluteEnd = null)
            }
            if (selStart == 0 && extracted.startOffset > 0) {
                // Windowed ExtractedText (e.g., Google Keep long notes) starts mid-document.
                // Fall back to getTextBeforeCursor without absolute setSelection coordinates.
                val before = runCatching {
                    readBeforeCursor(connection)
                }.getOrDefault("")
                return SnapshotReadResult(aborted = false, beforeText = before, anchorAbsoluteEnd = null)
            }
            val startIdx = (selStart - SNAPSHOT_CHARS).coerceAtLeast(0)
            val before = cappedPreview(text.subSequence(startIdx, selStart).toString())
            return SnapshotReadResult(
                aborted = false,
                beforeText = before,
                anchorAbsoluteEnd = extracted.startOffset + selStart,
            )
        }

        val selected = runCatching { connection.getSelectedText(0) }.getOrNull()
        if (!selected.isNullOrEmpty()) {
            return SnapshotReadResult(aborted = true, beforeText = "", anchorAbsoluteEnd = null)
        }

        val before = runCatching {
            readBeforeCursor(connection)
        }.getOrDefault("")
        return SnapshotReadResult(aborted = false, beforeText = before, anchorAbsoluteEnd = null)
    }

    private fun readBeforeCursor(connection: InputConnection): String =
        cappedPreview(connection.getTextBeforeCursor(SNAPSHOT_CHARS, 0)?.toString().orEmpty())

    private fun cappedPreview(text: String): String {
        // Keep context to the left of the cap so a split emoji or combining mark
        // stays with its base character, outside both the preview and the deletion.
        val start = text.length - MAX_PREVIEW_CHARS
        if (start <= 0) return text.dropWhile { it.isLowSurrogate() }
        val iterator = BreakIterator.getCharacterInstance(Locale.getDefault())
        iterator.setText(text)
        return text.substring(iterator.following(start - 1))
    }

    internal companion object {
        const val MAX_PREVIEW_CHARS = 240
        private const val SNAPSHOT_CHARS = MAX_PREVIEW_CHARS * 2
        private const val MAX_PENDING_SELECTION_ECHOES = 16

        fun computeGraphemeBoundaries(text: String): IntArray {
            if (text.isEmpty()) return IntArray(1) { 0 }
            val iterator = BreakIterator.getCharacterInstance(Locale.getDefault())
            iterator.setText(text)
            val list = ArrayList<Int>(text.length + 1)
            var boundary = iterator.first()
            while (boundary != BreakIterator.DONE) {
                list.add(boundary)
                boundary = iterator.next()
            }
            if (list.isEmpty()) {
                return IntArray(2) { if (it == 0) 0 else text.length }
            }
            return list.toIntArray()
        }
    }
}

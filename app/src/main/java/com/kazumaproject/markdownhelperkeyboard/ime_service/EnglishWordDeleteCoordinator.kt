package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.view.inputmethod.InputConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Serializes English QWERTY word-deletion taps so rapid multi-taps read fresh editor text
 * after each deletion without retaining strong [InputConnection] references across sessions.
 */
internal class EnglishWordDeleteCoordinator(
    private val scope: CoroutineScope,
    private val readDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val connection: () -> InputConnection?,
    private val session: () -> Long,
    private val revision: () -> Long,
    private val selectionRevision: () -> Long = { 0L },
    private val canDeleteCommittedWord: () -> Boolean,
    private val readEditorState: suspend (InputConnection) -> EditorSnapshot,
    private val previousGraphemeLength: (String) -> Int = { text -> if (text.isEmpty()) 0 else 1 },
    private val deleteSurrounding: (count: Int, deletedText: String) -> Boolean,
    private val fallbackSingleDelete: (hasSelection: Boolean) -> Unit,
) {
    internal data class EditorSnapshot(
        val hasSelection: Boolean,
        val textBeforeCursor: String,
    )

    private data class Request(
        val editorIdentity: Int,
        val session: Long,
    )

    private val pending = ArrayDeque<Request>()
    private var worker: Job? = null
    private var generation = 0L

    fun enqueue() {
        val editor = connection() ?: return
        if (!canDeleteCommittedWord()) return
        if (pending.size >= MAX_PENDING_REQUESTS) return
        pending.addLast(
            Request(
                editorIdentity = System.identityHashCode(editor),
                session = session(),
            )
        )
        if (worker?.isActive == true) return
        val token = generation
        val initialRevision = revision()
        val initialSelectionRevision = selectionRevision()
        worker = scope.launch {
            try {
                // The caret can move between the tap and the first dispatch to Main.
                if (revision() != initialRevision || selectionRevision() != initialSelectionRevision) {
                    return@launch
                }
                while (pending.isNotEmpty()) {
                    val request = pending.removeFirst()
                    val currentEditor = connection() ?: break
                    if (!isRequestCurrent(request, token, currentEditor)) break
                    val beforeRev = revision()
                    val beforeSelectionRev = selectionRevision()
                    val snapshot = withContext(readDispatcher) {
                        readEditorState(currentEditor)
                    }
                    val postReadEditor = connection() ?: break
                    if (!isRequestCurrent(request, token, postReadEditor)) break
                    if (revision() != beforeRev || selectionRevision() != beforeSelectionRev) break

                    if (snapshot.hasSelection) {
                        fallbackSingleDelete(true)
                        continue
                    }

                    val wordDeleteCount = clampSurrogateBoundary(
                        text = snapshot.textBeforeCursor,
                        deleteCount = QwertyEnglishWordDeletePolicy
                            .computeTrailingWordWithOptionalSingleSpaceLength(
                                snapshot.textBeforeCursor
                            ),
                    )
                    if (wordDeleteCount > 0) {
                        val deletedText = snapshot.textBeforeCursor.takeLast(wordDeleteCount)
                        if (!deleteSurrounding(wordDeleteCount, deletedText)) {
                            fallbackSingleDelete(false)
                        }
                        continue
                    }

                    if (snapshot.textBeforeCursor.isNotEmpty()) {
                        val graphemeCount = clampSurrogateBoundary(
                            text = snapshot.textBeforeCursor,
                            deleteCount = previousGraphemeLength(snapshot.textBeforeCursor),
                        )
                        if (graphemeCount > 0) {
                            val deletedText = snapshot.textBeforeCursor.takeLast(graphemeCount)
                            if (!deleteSurrounding(graphemeCount, deletedText)) {
                                fallbackSingleDelete(false)
                            }
                            continue
                        }
                    }

                    fallbackSingleDelete(false)
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                if (generation == token) {
                    // On a stale read, never replay the rest of this batch at the new caret.
                    pending.clear()
                    worker = null
                }
            }
        }
    }

    private fun clampSurrogateBoundary(text: String, deleteCount: Int): Int {
        var clamped = deleteCount.coerceIn(0, text.length)
        if (clamped == text.length && clamped > 0 && Character.isLowSurrogate(text[0])) {
            clamped -= 1
        }
        return clamped
    }

    internal fun isActiveForTest(): Boolean = worker?.isActive == true

    internal fun pendingCountForTest(): Int = pending.size

    fun cancel() {
        generation += 1L
        pending.clear()
        worker?.cancel()
        worker = null
    }

    private fun isRequestCurrent(
        request: Request,
        token: Long,
        currentEditor: InputConnection,
    ): Boolean {
        return generation == token &&
            request.session == session() &&
            request.editorIdentity == System.identityHashCode(currentEditor) &&
            canDeleteCommittedWord()
    }

    companion object {
        private const val MAX_PENDING_REQUESTS = 32
    }
}

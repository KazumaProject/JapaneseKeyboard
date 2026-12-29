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
    private val canDeleteCommittedWord: () -> Boolean,
    private val readEditorState: suspend (InputConnection) -> EditorSnapshot,
    private val deleteSurrounding: (count: Int, deletedText: String) -> Boolean,
    private val fallbackSingleDelete: () -> Unit,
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
        worker = scope.launch {
            try {
                while (pending.isNotEmpty()) {
                    val request = pending.removeFirst()
                    val currentEditor = connection() ?: break
                    if (!isRequestCurrent(request, token, currentEditor)) break
                    val beforeRev = revision()
                    val snapshot = withContext(readDispatcher) {
                        readEditorState(currentEditor)
                    }
                    val postReadEditor = connection() ?: break
                    if (!isRequestCurrent(request, token, postReadEditor)) break
                    if (revision() != beforeRev) break

                    if (snapshot.hasSelection) {
                        fallbackSingleDelete()
                        continue
                    }

                    var deleteCount =
                        QwertyEnglishWordDeletePolicy.computeTrailingWordWithOptionalSingleSpaceLength(
                            snapshot.textBeforeCursor
                        )
                    if (deleteCount == snapshot.textBeforeCursor.length &&
                        deleteCount > 0 &&
                        Character.isLowSurrogate(snapshot.textBeforeCursor[0])
                    ) {
                        deleteCount -= 1
                    }
                    if (deleteCount > 0) {
                        val deletedText = snapshot.textBeforeCursor.takeLast(deleteCount)
                        if (!deleteSurrounding(deleteCount, deletedText)) {
                            fallbackSingleDelete()
                        }
                    } else {
                        fallbackSingleDelete()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                if (generation == token) {
                    worker = null
                }
            }
        }
    }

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

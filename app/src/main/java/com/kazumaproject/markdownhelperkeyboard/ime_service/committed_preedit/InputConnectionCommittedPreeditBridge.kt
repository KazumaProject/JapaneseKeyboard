package com.kazumaproject.markdownhelperkeyboard.ime_service.committed_preedit

import android.os.Handler
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/**
 * Android [InputConnection] adapter for [CommittedPreeditCoordinator].
 *
 * Queries [connectionProvider] live on every call instead of retaining a strong
 * reference to any session's [InputConnection], and delegates cursor extraction
 * to [resolveAbsoluteCursorFromExtracted] so windowed long-text editors remain safe.
 */
class InputConnectionCommittedPreeditBridge(
    private val connectionProvider: () -> InputConnection?,
) : CommittedPreeditEditorBridge {

    override fun beginBatchEdit(): Boolean = connectionProvider()?.beginBatchEdit() ?: false

    override fun endBatchEdit(): Boolean = connectionProvider()?.endBatchEdit() ?: false

    override fun setComposingRegion(start: Int, end: Int): Boolean =
        connectionProvider()?.setComposingRegion(start, end) ?: false

    override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean =
        connectionProvider()?.commitText(text, newCursorPosition) ?: false

    override fun setSelection(start: Int, end: Int): Boolean =
        connectionProvider()?.setSelection(start, end) ?: false

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
        connectionProvider()?.deleteSurroundingText(beforeLength, afterLength) ?: false

    override fun getTextBeforeCursor(n: Int): CharSequence? =
        connectionProvider()?.getTextBeforeCursor(n, 0)

    override fun getTextAfterCursor(n: Int): CharSequence? =
        connectionProvider()?.getTextAfterCursor(n, 0)

    override fun getExtractedCursorRange(): EditorCursorRange? {
        val extracted = connectionProvider()?.getExtractedText(ExtractedTextRequest(), 0) ?: return null
        val textLength = extracted.text?.length ?: return null
        return resolveAbsoluteCursorFromExtracted(
            textLength = textLength,
            startOffset = extracted.startOffset,
            partialStartOffset = extracted.partialStartOffset,
            selectionStart = extracted.selectionStart,
            selectionEnd = extracted.selectionEnd,
        )
    }
}

/**
 * [Handler]-backed scheduler whose returned [PendingTaskHandle] removes the exact
 * posted [Runnable] on cancellation to prevent dangling callbacks across IME teardown.
 */
class HandlerCommittedPreeditScheduler(
    private val handler: Handler,
) : CommittedPreeditScheduler {

    override fun postDelayed(delayMs: Long, action: () -> Unit): PendingTaskHandle {
        val runnable = Runnable { action() }
        handler.postDelayed(runnable, delayMs)
        return object : PendingTaskHandle {
            override fun cancel() {
                handler.removeCallbacks(runnable)
            }
        }
    }
}

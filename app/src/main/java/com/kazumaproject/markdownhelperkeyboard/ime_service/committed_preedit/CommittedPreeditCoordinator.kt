package com.kazumaproject.markdownhelperkeyboard.ime_service.committed_preedit

/** Absolute UTF-16 cursor range in editor coordinates. */
data class EditorCursorRange(
    val start: Int,
    val end: Int,
)

/** Abstraction over the host editor's InputConnection so state logic stays JVM-testable. */
interface CommittedPreeditEditorBridge {
    fun beginBatchEdit(): Boolean
    fun endBatchEdit(): Boolean
    fun setComposingRegion(start: Int, end: Int): Boolean
    fun commitText(text: CharSequence, newCursorPosition: Int): Boolean
    fun setSelection(start: Int, end: Int): Boolean
    fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean
    fun getTextBeforeCursor(n: Int): CharSequence?
    fun getTextAfterCursor(n: Int): CharSequence?
    fun getExtractedCursorRange(): EditorCursorRange?
}

interface PendingTaskHandle {
    fun cancel()
}

interface CommittedPreeditScheduler {
    fun postDelayed(delayMs: Long, action: () -> Unit): PendingTaskHandle
}

sealed interface PreeditWriteResult {
    data object Applied : PreeditWriteResult
    data object FallbackToNative : PreeditWriteResult
}

sealed interface SelectionEventResult {
    data object IgnoredOwnEcho : SelectionEventResult
    data object IgnoredLatePreSentence : SelectionEventResult
    data class TapInsideOpenRange(val offsetInSentence: Int) : SelectionEventResult
    data class ClosedByExternalSelection(val closedText: String) : SelectionEventResult
    data object PassThrough : SelectionEventResult
}

/**
 * Validates windowed ExtractedText coordinates before converting them to absolute
 * editor offsets. Returns null when startOffset is missing, text is partial, or
 * selection bounds fall outside the returned window.
 */
fun resolveAbsoluteCursorFromExtracted(
    textLength: Int,
    startOffset: Int,
    partialStartOffset: Int,
    selectionStart: Int,
    selectionEnd: Int,
): EditorCursorRange? {
    if (textLength < 0 || startOffset < 0 || partialStartOffset >= 0) return null
    if (selectionStart !in 0..textLength || selectionEnd !in 0..textLength) return null
    val selStart = minOf(selectionStart, selectionEnd)
    val selEnd = maxOf(selectionStart, selectionEnd)
    return EditorCursorRange(
        start = startOffset + selStart,
        end = startOffset + selEnd,
    )
}

/**
 * Coordinates committed-state (underline-free) live editing over an editor connection.
 *
 * Writes preedit updates as ordinary committed text inside batch edits using minimal
 * diffs, tracks expected selection echoes from slow/coalescing editors, validates
 * in-sentence taps against editor text, and falls back to native composing whenever
 * cursor coordinates are unavailable or an external composing region is active.
 */
class CommittedPreeditCoordinator(
    private val clockMs: () -> Long,
    private val scheduler: CommittedPreeditScheduler,
) {
    private data class ExpectedSelection(
        val expectedCursor: Int,
        val editSeq: Int,
        val createdAtMs: Long,
        val isIntermediate: Boolean,
        val isEndIntermediate: Boolean,
        val finalCursor: Int,
        val isOwnSnap: Boolean,
        val isRecovery: Boolean,
    )

    var openStart: Int = -1
        private set
    var writtenText: String = ""
        private set
    var placedCursor: Int = -1
        private set
    var fallbackToNative: Boolean = false
        private set

    val isOpen: Boolean
        get() = openStart >= 0

    val expectedQueueSize: Int
        get() = expected.size

    private var lastSelStart: Int = -1
    private var lastSelEnd: Int = -1
    private var editSeq: Int = 0
    private var acknowledgedEditSeq: Int = 0

    private val expected = ArrayDeque<ExpectedSelection>()
    private val unreported = ArrayDeque<Int>()
    private var lateFrom: Int = -1
    private var lateTo: Int = -1
    private var lastExternalEditMs: Long = 0L
    private var heardSinceExternalEdit: Boolean = false

    private val activeTasks = LinkedHashSet<PendingTaskHandle>()

    fun updateOpenPreedit(
        bridge: CommittedPreeditEditorBridge,
        nextText: String,
        desiredCursorInText: Int = nextText.length,
        allowCommittedMode: Boolean = true,
    ): PreeditWriteResult {
        if (!allowCommittedMode || fallbackToNative) {
            return PreeditWriteResult.FallbackToNative
        }

        if (openStart < 0) {
            if (nextText.isEmpty()) return PreeditWriteResult.Applied
            if (!resolveInitialCursor(bridge)) {
                fallbackToNative = true
                return PreeditWriteResult.FallbackToNative
            }
            val start = minOf(lastSelStart, lastSelEnd)
            if (lastSelStart != lastSelEnd) {
                bridge.commitText("", 1)
                lastSelStart = start
                lastSelEnd = start
            }
            openStart = start
            writtenText = ""
            placedCursor = start
        }

        if (nextText.isEmpty()) {
            val removedStart = openStart
            val removedLength = writtenText.length
            if (removedLength > 0) {
                rewriteRange(
                    bridge = bridge,
                    op = PreeditDiffOp.ReplaceRange(start = 0, end = removedLength, text = ""),
                    previousText = writtenText,
                    nextText = "",
                    desiredCursorInText = 0,
                    stillOpen = false,
                )
                transferPendingToUnreported(removedStart, removedLength)
                if (unreported.lastOrNull() != removedStart) {
                    recordUnreported(removedStart)
                }
            }
            clearOpenStateAndCancelTasks()
            lastSelStart = removedStart
            lastSelEnd = removedStart
            placedCursor = removedStart
            return PreeditWriteResult.Applied
        }

        val safeDesiredCursor = clampToCharacterBoundary(nextText, desiredCursorInText.coerceIn(0, nextText.length))
        val targetCursor = openStart + safeDesiredCursor
        val curCursor = cursorNow()

        if (nextText == writtenText) {
            if (curCursor == targetCursor) {
                return PreeditWriteResult.Applied
            }
            ownSelection(bridge, targetCursor)
            return PreeditWriteResult.Applied
        }

        val op = CommittedPreeditDiff.compute(writtenText, nextText)
        rewriteRange(
            bridge = bridge,
            op = op,
            previousText = writtenText,
            nextText = nextText,
            desiredCursorInText = safeDesiredCursor,
            stillOpen = true,
        )
        writtenText = nextText
        return PreeditWriteResult.Applied
    }

    fun closeAndCommit(
        bridge: CommittedPreeditEditorBridge,
        finalText: String,
        cursorOffsetInFinal: Int = finalText.length,
    ) {
        if (!isOpen) return
        val start = openStart
        val safeCursorOffset = clampToCharacterBoundary(finalText, cursorOffsetInFinal.coerceIn(0, finalText.length))
        val targetCursor = start + safeCursorOffset
        val curCursor = cursorNow()
        val needsRewrite = finalText != writtenText
        val needsCursorMove = curCursor != targetCursor

        if (needsRewrite || needsCursorMove) {
            val op = CommittedPreeditDiff.compute(writtenText, finalText)
            if (op != PreeditDiffOp.NoOp) {
                rewriteRange(
                    bridge = bridge,
                    op = op,
                    previousText = writtenText,
                    nextText = finalText,
                    desiredCursorInText = safeCursorOffset,
                    stillOpen = false,
                )
            } else if (needsCursorMove) {
                bridge.setSelection(targetCursor, targetCursor)
                lastSelStart = targetCursor
                lastSelEnd = targetCursor
                placedCursor = targetCursor
            }
        }

        transferPendingToUnreported(start, maxOf(writtenText.length, finalText.length))
        if ((needsRewrite || needsCursorMove) && unreported.lastOrNull() != targetCursor) {
            recordUnreported(targetCursor)
        }
        clearOpenStateAndCancelTasks()
        lastSelStart = targetCursor
        lastSelEnd = targetCursor
        placedCursor = targetCursor
    }

    /** Closes open tracking while leaving whatever text is already in the editor untouched. */
    fun closeWithoutRewrite(): String {
        val closed = writtenText
        if (isOpen) {
            transferPendingToUnreported(openStart, writtenText.length)
            clearOpenStateAndCancelTasks()
        }
        return closed
    }

    /** Records an edit performed outside an open sentence (e.g. newline, space, backspace). */
    fun noteExternalEditOutsideSentence(resultingCursor: Int?) {
        val target = resultingCursor ?: UNKNOWN_CURSOR
        recordUnreported(target)
        if (target != UNKNOWN_CURSOR) {
            lastSelStart = target
            lastSelEnd = target
        } else {
            lastSelStart = -1
            lastSelEnd = -1
        }
    }

    /** Switches to native composing when the host or reconversion requests an explicit composing region. */
    fun onExternalComposingRegionRequested() {
        clearOpenStateAndCancelTasks()
        fallbackToNative = true
    }

    fun onSelectionUpdated(
        bridge: CommittedPreeditEditorBridge,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ): SelectionEventResult {
        val unchanged = newSelStart == newSelEnd && lastSelStart == newSelStart && lastSelEnd == newSelEnd
        if (isLatePreSentenceReport(newSelStart, newSelEnd)) {
            return SelectionEventResult.IgnoredLatePreSentence
        }

        lastSelStart = newSelStart
        lastSelEnd = newSelEnd

        if (fallbackToNative || candidatesStart >= 0 || candidatesEnd >= 0) {
            expected.clear()
            return SelectionEventResult.PassThrough
        }

        val now = clockMs()
        if (newSelStart == newSelEnd) {
            pruneExpected(now)
            var hit = expected.firstOrNull { it.expectedCursor == newSelStart }

            if (hit != null && hit.editSeq != editSeq) {
                val latestFinal = expected.lastOrNull { !it.isIntermediate && !it.isRecovery }
                if (
                    latestFinal != null &&
                    latestFinal.expectedCursor == newSelStart &&
                    latestFinal.editSeq > hit.editSeq &&
                    placedCursor == newSelStart
                ) {
                    // A coalescing editor can report only the last of several writes at
                    // the same cursor. Retain earlier final positions for ordered, delayed
                    // callbacks, but do not let them block subsequent in-sentence taps.
                    acknowledgedEditSeq = latestFinal.editSeq
                    if (hit.isIntermediate) hit = latestFinal
                }
            }

            if (hit == null && isOpen && newSelStart == openStart + writtenText.length) {
                hit = expected.firstOrNull { it.isIntermediate && it.editSeq == editSeq }
            }

            // An older position can also be a genuine tap. Only bypass the delayed
            // echo when the editor itself has moved there after the final callback.
            if (hit != null && hit.editSeq < acknowledgedEditSeq && acknowledgedEditSeq == editSeq &&
                newSelStart != placedCursor && newSelStart in openStart..(openStart + writtenText.length) &&
                bridge.getExtractedCursorRange() == EditorCursorRange(newSelStart, newSelEnd)
            ) {
                hit = null
            }

            var coalescedHit = hit
            if (coalescedHit != null && !coalescedHit.isIntermediate) {
                var currentHit: ExpectedSelection = coalescedHit
                for (entry in expected) {
                    if (entry.editSeq <= currentHit.editSeq) continue
                    if (entry.expectedCursor == newSelStart && !entry.isIntermediate && entry.isOwnSnap) {
                        currentHit = entry
                    } else {
                        break
                    }
                }
                coalescedHit = currentHit
            }

            if (coalescedHit != null) {
                val matched = coalescedHit
                expected.removeAll { it === matched || it.editSeq < matched.editSeq }
                if (matched.isIntermediate) {
                    if (matched.editSeq == editSeq && matched.finalCursor != newSelStart) {
                        val hasFinal = expected.any { it.editSeq == matched.editSeq && !it.isIntermediate }
                        if (!hasFinal) {
                            expected.addLast(
                                ExpectedSelection(
                                    expectedCursor = matched.finalCursor,
                                    editSeq = matched.editSeq,
                                    createdAtMs = now,
                                    isIntermediate = false,
                                    isEndIntermediate = false,
                                    finalCursor = matched.finalCursor,
                                    isOwnSnap = true,
                                    isRecovery = true,
                                ),
                            )
                            trimExpectedQueue()
                        }
                    }
                    scheduleKeepCursor(bridge, between = newSelStart, target = matched.finalCursor, expectedSeq = matched.editSeq)
                }
                return SelectionEventResult.IgnoredOwnEcho
            }
        }

        if (unchanged && isOpen && newSelStart in openStart..(openStart + writtenText.length)) {
            return SelectionEventResult.IgnoredOwnEcho
        }

        if (newSelStart == newSelEnd && isOpen && newSelStart in openStart..(openStart + writtenText.length)) {
            val hasPendingRewrite = expected.any {
                it.editSeq > acknowledgedEditSeq && !it.isIntermediate && !it.isOwnSnap
            }
            if (hasPendingRewrite) {
                return SelectionEventResult.IgnoredOwnEcho
            }
            if (stillInEditor(bridge, newSelStart)) {
                expected.removeAll { it.isRecovery || it.editSeq <= acknowledgedEditSeq }
                placedCursor = newSelStart
                return SelectionEventResult.TapInsideOpenRange(newSelStart - openStart)
            }
            val closed = closeWithoutRewrite()
            return SelectionEventResult.ClosedByExternalSelection(closed)
        }

        if (isOpen) {
            val closed = closeWithoutRewrite()
            return SelectionEventResult.ClosedByExternalSelection(closed)
        }
        expected.clear()
        return SelectionEventResult.PassThrough
    }

    fun cancelAllPending() {
        val snapshot = activeTasks.toList()
        activeTasks.clear()
        snapshot.forEach { it.cancel() }
    }

    fun resetForNewEditor() {
        cancelAllPending()
        openStart = -1
        writtenText = ""
        placedCursor = -1
        fallbackToNative = false
        lastSelStart = -1
        lastSelEnd = -1
        expected.clear()
        unreported.clear()
        lateFrom = -1
        lateTo = -1
        lastExternalEditMs = 0L
        heardSinceExternalEdit = false
    }

    private fun resolveInitialCursor(bridge: CommittedPreeditEditorBridge): Boolean {
        val extracted = bridge.getExtractedCursorRange()
        if (lastSelStart < 0 && extracted != null) {
            lastSelStart = extracted.start
            lastSelEnd = extracted.end
        }
        if (unreported.isNotEmpty() && clockMs() - lastExternalEditMs < LATE_WINDOW_MS) {
            val knownStart = lastSelStart
            val knownEnd = lastSelEnd
            val lastExpected = unreported.removeLast()
            if (extracted != null) {
                lastSelStart = extracted.start
                lastSelEnd = extracted.end
            } else {
                val useOurs = !heardSinceExternalEdit && lastExpected != UNKNOWN_CURSOR
                lastSelStart = if (useOurs) lastExpected else knownStart
                lastSelEnd = if (useOurs) lastExpected else knownEnd
            }
            if (lastSelStart >= 0) {
                unreported.addLast(lastSelStart)
                trimUnreportedQueue()
            }
            expected.clear()
        } else {
            if (extracted != null) {
                lastSelStart = extracted.start
                lastSelEnd = extracted.end
            }
            unreported.clear()
            lateFrom = -1
            lateTo = -1
        }
        return lastSelStart >= 0 && lastSelEnd >= 0
    }

    private fun rewriteRange(
        bridge: CommittedPreeditEditorBridge,
        op: PreeditDiffOp,
        previousText: String,
        nextText: String,
        desiredCursorInText: Int,
        stillOpen: Boolean,
    ) {
        val start = openStart
        val targetCursor = start + desiredCursorInText
        val previousCursor = cursorNow()
        val now = clockMs()

        val prefixOffset: Int
        val commitEndOffset: Int
        val isFullReplace: Boolean

        bridge.beginBatchEdit()
        try {
            when (op) {
                PreeditDiffOp.NoOp -> {
                    prefixOffset = desiredCursorInText
                    commitEndOffset = desiredCursorInText
                    isFullReplace = false
                }
                is PreeditDiffOp.PureInsert -> {
                    prefixOffset = op.offset
                    commitEndOffset = op.offset + op.text.length
                    isFullReplace = false
                    val insertAt = start + op.offset
                    if (lastSelStart != insertAt || lastSelEnd != insertAt || previousCursor != insertAt) {
                        bridge.setSelection(insertAt, insertAt)
                    }
                    if (op.text.isNotEmpty()) {
                        bridge.commitText(op.text, 1)
                    }
                }
                is PreeditDiffOp.ReplaceRange -> {
                    prefixOffset = op.start
                    commitEndOffset = op.start + op.text.length
                    isFullReplace = previousText.isNotEmpty() &&
                        nextText.isNotEmpty() &&
                        op.start == 0 &&
                        op.end == previousText.length
                    val absStart = start + op.start
                    val absEnd = start + op.end
                    if (bridge.setComposingRegion(absStart, absEnd)) {
                        bridge.commitText(op.text, 1)
                    } else {
                        bridge.setSelection(absEnd, absEnd)
                        bridge.deleteSurroundingText(absEnd - absStart, 0)
                        if (op.text.isNotEmpty()) {
                            bridge.commitText(op.text, 1)
                        }
                    }
                }
            }
            if (start + commitEndOffset != targetCursor && op != PreeditDiffOp.NoOp) {
                bridge.setSelection(targetCursor, targetCursor)
            }
        } finally {
            bridge.endBatchEdit()
        }

        val seq = ++editSeq
        if (stillOpen && previousText.isNotEmpty()) {
            if (isFullReplace) {
                expected.removeAll { it.isIntermediate }
            }
            val prefixCursor = start + prefixOffset
            if (prefixCursor != targetCursor) {
                expected.addLast(
                    ExpectedSelection(
                        expectedCursor = prefixCursor,
                        editSeq = seq,
                        createdAtMs = now,
                        isIntermediate = true,
                        isEndIntermediate = false,
                        finalCursor = targetCursor,
                        isOwnSnap = true,
                        isRecovery = false,
                    ),
                )
            }
            val commitEndCursor = start + commitEndOffset
            if (commitEndCursor != targetCursor && commitEndCursor != prefixCursor) {
                expected.addLast(
                    ExpectedSelection(
                        expectedCursor = commitEndCursor,
                        editSeq = seq,
                        createdAtMs = now,
                        isIntermediate = true,
                        isEndIntermediate = true,
                        finalCursor = targetCursor,
                        isOwnSnap = true,
                        isRecovery = false,
                    ),
                )
            }
        }

        val cursorStays = stillOpen && previousCursor == targetCursor
        if (!cursorStays) {
            expected.addLast(
                ExpectedSelection(
                    expectedCursor = targetCursor,
                    editSeq = seq,
                    createdAtMs = now,
                    isIntermediate = false,
                    isEndIntermediate = false,
                    finalCursor = targetCursor,
                    isOwnSnap = false,
                    isRecovery = false,
                ),
            )
        }
        trimExpectedQueue()
        lastSelStart = targetCursor
        lastSelEnd = targetCursor
        placedCursor = targetCursor
    }

    private fun ownSelection(bridge: CommittedPreeditEditorBridge, targetCursor: Int) {
        val last = expected.lastOrNull()
        val now = clockMs()
        if (last != null && !last.isIntermediate && last.isOwnSnap && last.expectedCursor == targetCursor) {
            expected.removeLast()
            expected.addLast(last.copy(createdAtMs = now))
        } else {
            expected.addLast(
                ExpectedSelection(
                    expectedCursor = targetCursor,
                    editSeq = ++editSeq,
                    createdAtMs = now,
                    isIntermediate = false,
                    isEndIntermediate = false,
                    finalCursor = targetCursor,
                    isOwnSnap = true,
                    isRecovery = false,
                ),
            )
            trimExpectedQueue()
        }
        lastSelStart = targetCursor
        lastSelEnd = targetCursor
        placedCursor = targetCursor
        bridge.setSelection(targetCursor, targetCursor)
    }

    private fun scheduleKeepCursor(
        bridge: CommittedPreeditEditorBridge,
        between: Int,
        target: Int,
        expectedSeq: Int,
    ) {
        if (between == target) return
        val bridgeRef = java.lang.ref.WeakReference(bridge)
        var handleRef: PendingTaskHandle? = null
        var finished = false
        val created = scheduler.postDelayed(KEEP_CURSOR_DELAY_MS) {
            finished = true
            handleRef?.let { activeTasks.remove(it) }
            if (fallbackToNative || !isOpen) return@postDelayed
            if (lastSelStart != between || lastSelEnd != between) return@postDelayed
            if (expectedSeq != editSeq || target !in openStart..(openStart + writtenText.length)) {
                return@postDelayed
            }
            val liveBridge = bridgeRef.get() ?: return@postDelayed
            ownSelection(liveBridge, target)
        }
        handleRef = created
        if (!finished) {
            activeTasks.add(created)
        }
    }

    private fun stillInEditor(bridge: CommittedPreeditEditorBridge, absCursor: Int): Boolean {
        val beforeLen = absCursor - openStart
        val afterLen = openStart + writtenText.length - absCursor
        if (beforeLen < 0 || afterLen < 0) return false
        val before = if (beforeLen > 0) bridge.getTextBeforeCursor(beforeLen) else ""
        val after = if (afterLen > 0) bridge.getTextAfterCursor(afterLen) else ""
        if (before == null || after == null) return false
        return before.toString() + after.toString() == writtenText
    }

    private fun cursorNow(): Int =
        if (hasPendingFinal()) placedCursor
        else if (lastSelStart == lastSelEnd) lastSelStart
        else -1

    private fun hasPendingFinal(): Boolean = expected.any { !it.isIntermediate }

    private fun pruneExpected(now: Long) {
        while (expected.isNotEmpty() && now - expected.first().createdAtMs > EXPECT_TTL_MS) {
            expected.removeFirst()
        }
        expected.removeAll { entry ->
            when {
                entry.isIntermediate -> {
                    val ttl = if (entry.isEndIntermediate) END_BETWEEN_TTL_MS else BETWEEN_TTL_MS
                    now - entry.createdAtMs > ttl
                }
                entry.isRecovery -> now - entry.createdAtMs > RECOVERY_TTL_MS
                else -> false
            }
        }
    }

    private fun isLatePreSentenceReport(selStart: Int, selEnd: Int): Boolean {
        heardSinceExternalEdit = true
        if (unreported.isEmpty()) {
            lateFrom = -1
            lateTo = -1
            return false
        }
        if (clockMs() - lastExternalEditMs > LATE_WINDOW_MS) {
            unreported.clear()
            lateFrom = -1
            lateTo = -1
            return false
        }
        if (selStart == selEnd && selStart in unreported) {
            while (unreported.isNotEmpty() && unreported.removeFirst() != selStart) {
                // Consume superseded intermediate positions in order.
            }
            if (unreported.isEmpty()) {
                lateFrom = -1
                lateTo = -1
            }
            return isOpen
        }
        if (isOpen) {
            val matchesOwn = expected.any { it.expectedCursor == selStart }
            if (selStart == selEnd && !matchesOwn && selStart in lateFrom..lateTo) {
                return true
            }
            unreported.clear()
            lateFrom = -1
            lateTo = -1
        }
        return false
    }

    private fun transferPendingToUnreported(sentenceStart: Int, sentenceLength: Int) {
        for (entry in expected) {
            if (!entry.isIntermediate) recordUnreported(entry.expectedCursor)
        }
        lateFrom = if (lateFrom < 0) sentenceStart else minOf(lateFrom, sentenceStart)
        lateTo = maxOf(lateTo, sentenceStart + sentenceLength)
    }

    private fun recordUnreported(cursor: Int) {
        if (unreported.isEmpty() && lateFrom < 0) {
            lateFrom = if (cursor == UNKNOWN_CURSOR) 0 else cursor
        }
        if (cursor != UNKNOWN_CURSOR) {
            lateFrom = if (lateFrom < 0) cursor else minOf(lateFrom, cursor)
            lateTo = maxOf(lateTo, cursor)
        }
        unreported.addLast(cursor)
        trimUnreportedQueue()
        heardSinceExternalEdit = false
        lastExternalEditMs = clockMs()
    }

    private fun clearOpenStateAndCancelTasks() {
        cancelAllPending()
        openStart = -1
        writtenText = ""
        expected.clear()
    }

    private fun trimExpectedQueue() {
        while (expected.size > MAX_QUEUE_SIZE) expected.removeFirst()
    }

    private fun trimUnreportedQueue() {
        while (unreported.size > MAX_QUEUE_SIZE) unreported.removeFirst()
    }

    private fun clampToCharacterBoundary(text: String, offset: Int): Int {
        if (offset <= 0 || offset >= text.length) return offset
        return if (Character.isLowSurrogate(text[offset]) && Character.isHighSurrogate(text[offset - 1])) {
            offset - 1
        } else {
            offset
        }
    }

    companion object {
        internal const val EXPECT_TTL_MS = 3_000L
        internal const val BETWEEN_TTL_MS = 150L
        internal const val END_BETWEEN_TTL_MS = 150L
        internal const val RECOVERY_TTL_MS = 300L
        internal const val KEEP_CURSOR_DELAY_MS = 150L
        internal const val LATE_WINDOW_MS = 1_500L
        private const val MAX_QUEUE_SIZE = 32
        private const val UNKNOWN_CURSOR = Int.MAX_VALUE
    }
}

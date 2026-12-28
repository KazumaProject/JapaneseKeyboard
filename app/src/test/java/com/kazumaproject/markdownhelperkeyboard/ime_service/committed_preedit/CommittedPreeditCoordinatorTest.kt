package com.kazumaproject.markdownhelperkeyboard.ime_service.committed_preedit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommittedPreeditCoordinatorTest {

    private class FakeScheduler : CommittedPreeditScheduler {
        data class Entry(
            val dueMs: Long,
            val action: () -> Unit,
            var cancelled: Boolean = false,
            var executed: Boolean = false,
        ) : PendingTaskHandle {
            override fun cancel() {
                cancelled = true
            }
        }

        var nowMs: Long = 1_000L
        val entries = ArrayList<Entry>()

        override fun postDelayed(delayMs: Long, action: () -> Unit): PendingTaskHandle {
            val entry = Entry(dueMs = nowMs + delayMs, action = action)
            entries.add(entry)
            return entry
        }

        fun advanceAndDrain(deltaMs: Long) {
            nowMs += deltaMs
            val ready = entries.filter { !it.cancelled && !it.executed && it.dueMs <= nowMs }
            for (entry in ready) {
                entry.executed = true
                entry.action()
            }
        }

        fun activeCount(): Int = entries.count { !it.cancelled && !it.executed }
    }

    private class FakeEditorBridge(
        var supportsComposingRegion: Boolean = true,
    ) : CommittedPreeditEditorBridge {
        val text = StringBuilder()
        val ops = ArrayList<String>()
        val queuedReports = ArrayDeque<Int>()
        var selStart: Int = 0
        var selEnd: Int = 0
        var compStart: Int = -1
        var compEnd: Int = -1
        private var batchDepth: Int = 0
        private var lastTold: Int = 0
        var extractedCursor: EditorCursorRange? = null
        var useDynamicExtracted: Boolean = true

        private fun maybeEmitReport() {
            if (batchDepth == 0 && selStart == selEnd && selStart != lastTold) {
                lastTold = selStart
                queuedReports.addLast(selStart)
            }
        }

        fun drainAllReports(coordinator: CommittedPreeditCoordinator) {
            while (queuedReports.isNotEmpty()) {
                val pos = queuedReports.removeFirst()
                coordinator.onSelectionUpdated(this, pos, pos, -1, -1)
            }
        }

        fun drainOneReport(coordinator: CommittedPreeditCoordinator) {
            if (queuedReports.isNotEmpty()) {
                val pos = queuedReports.removeFirst()
                coordinator.onSelectionUpdated(this, pos, pos, -1, -1)
            }
        }

        override fun beginBatchEdit(): Boolean {
            batchDepth++
            ops.add("beginBatchEdit")
            return true
        }

        override fun endBatchEdit(): Boolean {
            batchDepth--
            ops.add("endBatchEdit")
            maybeEmitReport()
            return true
        }

        override fun setComposingRegion(start: Int, end: Int): Boolean {
            ops.add("setComposingRegion($start,$end)")
            if (!supportsComposingRegion) return false
            compStart = start
            compEnd = end
            return true
        }

        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            val a = if (compStart >= 0) compStart else selStart
            val b = if (compEnd >= 0) compEnd else selEnd
            this.text.replace(a, b, text.toString())
            selStart = a + text.length
            selEnd = selStart
            compStart = -1
            compEnd = -1
            ops.add("commitText(\"$text\",$newCursorPosition)")
            maybeEmitReport()
            return true
        }

        override fun setSelection(start: Int, end: Int): Boolean {
            selStart = start
            selEnd = end
            ops.add("setSelection($start,$end)")
            maybeEmitReport()
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            val delStart = (selStart - beforeLength).coerceAtLeast(0)
            val delEnd = (selEnd + afterLength).coerceAtMost(text.length)
            text.delete(delStart, delEnd)
            selStart = delStart
            selEnd = delStart
            ops.add("deleteSurroundingText($beforeLength,$afterLength)")
            maybeEmitReport()
            return true
        }

        override fun getTextBeforeCursor(n: Int): CharSequence =
            text.substring((selStart - n).coerceAtLeast(0), selStart.coerceIn(0, text.length))

        override fun getTextAfterCursor(n: Int): CharSequence =
            text.substring(selEnd.coerceIn(0, text.length), (selEnd + n).coerceAtMost(text.length))

        override fun getExtractedCursorRange(): EditorCursorRange? =
            if (useDynamicExtracted) EditorCursorRange(selStart, selEnd) else extractedCursor
    }

    @Test
    fun orderedEchoesReturningToEarlierCursorDoNotCloseShorterConversion() {
        val scheduler = FakeScheduler()
        val coordinator = CommittedPreeditCoordinator(clockMs = { scheduler.nowMs }, scheduler = scheduler)
        val bridge = FakeEditorBridge()
        coordinator.updateOpenPreedit(bridge, "きょ")
        coordinator.updateOpenPreedit(bridge, "きょう")
        coordinator.updateOpenPreedit(bridge, "今日")
        assertEquals(listOf(2, 3, 2), bridge.queuedReports.toList())
        bridge.drainAllReports(coordinator)
        assertTrue(coordinator.isOpen)
        assertEquals(2, coordinator.placedCursor)
    }

    @Test
    fun coalescedRewriteReturningToEarlierCursorAcceptsRealTapAfterFinalEcho() {
        val scheduler = FakeScheduler()
        val coordinator = CommittedPreeditCoordinator(clockMs = { scheduler.nowMs }, scheduler = scheduler)
        val bridge = FakeEditorBridge()
        coordinator.updateOpenPreedit(bridge, "きょ")
        coordinator.updateOpenPreedit(bridge, "きょう")
        coordinator.updateOpenPreedit(bridge, "今日")

        // A batching editor reports only the latest final position (2), also used by the first edit.
        assertEquals("今日", bridge.text.toString())
        assertEquals(2, bridge.selStart)
        assertEquals(
            SelectionEventResult.IgnoredOwnEcho,
            coordinator.onSelectionUpdated(bridge, 2, 2, -1, -1),
        )
        scheduler.advanceAndDrain(200)
        bridge.selStart = 1
        bridge.selEnd = 1
        assertEquals(
            SelectionEventResult.TapInsideOpenRange(1),
            coordinator.onSelectionUpdated(bridge, 1, 1, -1, -1),
        )
    }

    @Test
    fun repeatedFinalCursorDistinguishesTapFromLateEchoAtAnEarlierPosition() {
        for (tap in listOf(false, true)) {
            val scheduler = FakeScheduler()
            val coordinator = CommittedPreeditCoordinator(clockMs = { scheduler.nowMs }, scheduler = scheduler)
            val bridge = FakeEditorBridge()
            coordinator.updateOpenPreedit(bridge, "きょう")
            coordinator.updateOpenPreedit(bridge, "今日")
            coordinator.updateOpenPreedit(bridge, "今日は")
            assertEquals(listOf(3, 2, 3), bridge.queuedReports.toList())
            coordinator.onSelectionUpdated(bridge, 3, 3, -1, -1)
            scheduler.advanceAndDrain(200)
            if (tap) bridge.setSelection(2, 2)
            val result = coordinator.onSelectionUpdated(bridge, 2, 2, -1, -1)
            assertEquals(
                if (tap) SelectionEventResult.TapInsideOpenRange(2) else SelectionEventResult.IgnoredOwnEcho,
                result,
            )
        }
    }

    @Test
    fun writesLiveConversionUsingMinimalDiffsWithoutComposingText() {
        val scheduler = FakeScheduler()
        val coordinator = CommittedPreeditCoordinator(clockMs = { scheduler.nowMs }, scheduler = scheduler)
        val bridge = FakeEditorBridge()
        coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)

        val steps = listOf("よ", "よし", "吉田", "吉田製", "吉田清佐", "吉田製作", "吉田製作所")
        for (step in steps) {
            bridge.ops.clear()
            val result = coordinator.updateOpenPreedit(bridge, step)
            assertEquals(PreeditWriteResult.Applied, result)
            bridge.drainAllReports(coordinator)
        }
        assertEquals("吉田製作所", bridge.text.toString())
        assertEquals(0, coordinator.openStart)
        assertEquals(5, bridge.selStart)
    }

    @Test
    fun suppressesIntermediateAndFinalEchoesThenAcceptsRealTap() {
        val scheduler = FakeScheduler()
        val coordinator = CommittedPreeditCoordinator(clockMs = { scheduler.nowMs }, scheduler = scheduler)
        val bridge = FakeEditorBridge()
        coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)

        coordinator.updateOpenPreedit(bridge, "記者の運行予定")
        bridge.drainAllReports(coordinator)
        coordinator.updateOpenPreedit(bridge, "記者の運行予定", desiredCursorInText = 5)
        bridge.drainAllReports(coordinator)
        assertEquals(5, bridge.selStart)

        bridge.ops.clear()
        coordinator.updateOpenPreedit(bridge, "汽車の運行予定", desiredCursorInText = 5)
        assertEquals(
            listOf(
                "beginBatchEdit",
                "setComposingRegion(0,2)",
                "commitText(\"汽車\",1)",
                "setSelection(5,5)",
                "endBatchEdit",
            ),
            bridge.ops,
        )

        assertEquals(
            SelectionEventResult.IgnoredOwnEcho,
            coordinator.onSelectionUpdated(bridge, 2, 2, -1, -1),
        )
        assertEquals(
            SelectionEventResult.IgnoredOwnEcho,
            coordinator.onSelectionUpdated(bridge, 5, 5, -1, -1),
        )

        bridge.selStart = 6
        bridge.selEnd = 6
        assertEquals(
            SelectionEventResult.TapInsideOpenRange(6),
            coordinator.onSelectionUpdated(bridge, 6, 6, -1, -1),
        )
    }

    @Test
    fun restoresCursorAfterReversedEchoAndExpiresRecoveryTtl() {
        val scheduler = FakeScheduler()
        val coordinator = CommittedPreeditCoordinator(clockMs = { scheduler.nowMs }, scheduler = scheduler)
        val bridge = FakeEditorBridge()
        coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)

        coordinator.updateOpenPreedit(bridge, "記者の運行予定")
        bridge.drainAllReports(coordinator)
        coordinator.updateOpenPreedit(bridge, "記者の運行予定", desiredCursorInText = 5)
        bridge.drainAllReports(coordinator)

        coordinator.updateOpenPreedit(bridge, "汽車の運行予定", desiredCursorInText = 5)
        // Reversed order: final (5) first, then intermediate (2).
        assertEquals(
            SelectionEventResult.IgnoredOwnEcho,
            coordinator.onSelectionUpdated(bridge, 5, 5, -1, -1),
        )
        assertEquals(
            SelectionEventResult.IgnoredOwnEcho,
            coordinator.onSelectionUpdated(bridge, 2, 2, -1, -1),
        )
        // Simulate editor leaving cursor at 2 until keepCursorAt fires at 150ms.
        bridge.selStart = 2
        bridge.selEnd = 2
        scheduler.advanceAndDrain(150L)
        assertEquals(5, bridge.selStart)

        // New rewrite where only intermediate arrives; user tap at 6 drops recovery so returning to 5 works.
        coordinator.updateOpenPreedit(bridge, "記者の運行予定", desiredCursorInText = 5)
        assertEquals(
            SelectionEventResult.IgnoredOwnEcho,
            coordinator.onSelectionUpdated(bridge, 2, 2, -1, -1),
        )
        scheduler.nowMs += 50L
        bridge.selStart = 6
        bridge.selEnd = 6
        assertEquals(
            SelectionEventResult.TapInsideOpenRange(6),
            coordinator.onSelectionUpdated(bridge, 6, 6, -1, -1),
        )
        scheduler.advanceAndDrain(300L)
        bridge.selStart = 5
        bridge.selEnd = 5
        assertEquals(
            SelectionEventResult.TapInsideOpenRange(5),
            coordinator.onSelectionUpdated(bridge, 5, 5, -1, -1),
        )

        // Pure TTL expiry without keepCursor rewriting: advance clock past RECOVERY_TTL_MS (300ms).
        coordinator.updateOpenPreedit(bridge, "汽車の運行予定", desiredCursorInText = 5)
        assertEquals(
            SelectionEventResult.IgnoredOwnEcho,
            coordinator.onSelectionUpdated(bridge, 2, 2, -1, -1),
        )
        scheduler.nowMs += 350L
        bridge.selStart = 5
        bridge.selEnd = 5
        assertEquals(
            SelectionEventResult.TapInsideOpenRange(5),
            coordinator.onSelectionUpdated(bridge, 5, 5, -1, -1),
        )
    }

    @Test
    fun handlesSlowEditorAcrossSentenceBoundary() {
        val scheduler = FakeScheduler()
        val coordinator = CommittedPreeditCoordinator(clockMs = { scheduler.nowMs }, scheduler = scheduler)
        val bridge = FakeEditorBridge()
        coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)

        coordinator.updateOpenPreedit(bridge, "き")
        coordinator.updateOpenPreedit(bridge, "きょう")
        coordinator.updateOpenPreedit(bridge, "今日は")
        coordinator.closeAndCommit(bridge, "今日は")
        bridge.commitText("\n", 1)
        coordinator.noteExternalEditOutsideSentence(resultingCursor = 4)

        bridge.drainOneReport(coordinator)
        coordinator.updateOpenPreedit(bridge, "あ")
        bridge.drainOneReport(coordinator)
        coordinator.updateOpenPreedit(bridge, "明日")
        bridge.drainAllReports(coordinator)

        assertEquals("今日は\n明日", bridge.text.toString())
        assertEquals(6, bridge.selStart)
    }

    @Test
    fun handlesMidTapOutsideTapAndAppClearedFieldSafely() {
        val scheduler = FakeScheduler()
        val coordinator = CommittedPreeditCoordinator(clockMs = { scheduler.nowMs }, scheduler = scheduler)
        val bridge = FakeEditorBridge()
        coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)

        coordinator.updateOpenPreedit(bridge, "今日は勝った")
        bridge.drainAllReports(coordinator)

        bridge.selStart = 3
        bridge.selEnd = 3
        assertEquals(
            SelectionEventResult.TapInsideOpenRange(3),
            coordinator.onSelectionUpdated(bridge, 3, 3, -1, -1),
        )
        assertTrue(coordinator.isOpen)

        // Outside tap closes sentence without erasing text.
        bridge.text.append("。")
        bridge.selStart = 7
        bridge.selEnd = 7
        assertEquals(
            SelectionEventResult.ClosedByExternalSelection("今日は勝った"),
            coordinator.onSelectionUpdated(bridge, 7, 7, -1, -1),
        )
        assertFalse(coordinator.isOpen)
        assertEquals("今日は勝った。", bridge.text.toString())

        // App clears field behind IME while sentence is open: must close cleanly instead of accepting tap.
        bridge.text.setLength(0)
        bridge.selStart = 0
        bridge.selEnd = 0
        coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)
        coordinator.updateOpenPreedit(bridge, "下書き")
        bridge.drainAllReports(coordinator)
        bridge.text.replace(0, bridge.text.length, "別物")
        bridge.selStart = 1
        bridge.selEnd = 1
        assertEquals(
            SelectionEventResult.ClosedByExternalSelection("下書き"),
            coordinator.onSelectionUpdated(bridge, 1, 1, -1, -1),
        )
        assertFalse(coordinator.isOpen)
    }

    @Test
    fun validatesWindowedExtractedTextAndFallsBackWhenUnavailable() {
        assertEquals(
            EditorCursorRange(505, 505),
            resolveAbsoluteCursorFromExtracted(
                textLength = 20,
                startOffset = 500,
                partialStartOffset = -1,
                selectionStart = 5,
                selectionEnd = 5,
            ),
        )
        assertEquals(
            null,
            resolveAbsoluteCursorFromExtracted(
                textLength = 20,
                startOffset = -1,
                partialStartOffset = -1,
                selectionStart = 5,
                selectionEnd = 5,
            ),
        )
        assertEquals(
            null,
            resolveAbsoluteCursorFromExtracted(
                textLength = 20,
                startOffset = 500,
                partialStartOffset = 0,
                selectionStart = 5,
                selectionEnd = 5,
            ),
        )
        assertEquals(
            null,
            resolveAbsoluteCursorFromExtracted(
                textLength = 5,
                startOffset = 500,
                partialStartOffset = -1,
                selectionStart = 6,
                selectionEnd = 6,
            ),
        )

        val scheduler = FakeScheduler()
        val coordinator = CommittedPreeditCoordinator(clockMs = { scheduler.nowMs }, scheduler = scheduler)
        val bridge = FakeEditorBridge().apply {
            useDynamicExtracted = false
            extractedCursor = null
        }
        assertEquals(
            PreeditWriteResult.FallbackToNative,
            coordinator.updateOpenPreedit(bridge, "フォールバック"),
        )
        assertTrue(coordinator.fallbackToNative)
    }

    @Test
    fun fallsBackToDeleteSurroundingTextWhenComposingRegionUnsupported() {
        val scheduler = FakeScheduler()
        val coordinator = CommittedPreeditCoordinator(clockMs = { scheduler.nowMs }, scheduler = scheduler)
        val bridge = FakeEditorBridge(supportsComposingRegion = false)
        coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)

        coordinator.updateOpenPreedit(bridge, "かな")
        bridge.drainAllReports(coordinator)
        bridge.ops.clear()
        coordinator.updateOpenPreedit(bridge, "仮名")

        assertEquals("仮名", bridge.text.toString())
        assertTrue(bridge.ops.contains("deleteSurroundingText(2,0)"))
        assertTrue(bridge.ops.contains("commitText(\"仮名\",1)"))
    }

    @Test
    fun cancelsScheduledTasksOnCloseExternalComposingAndReset() {
        val scheduler = FakeScheduler()
        val coordinator = CommittedPreeditCoordinator(clockMs = { scheduler.nowMs }, scheduler = scheduler)
        val bridge = FakeEditorBridge()
        coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)

        coordinator.updateOpenPreedit(bridge, "記者の運行予定")
        bridge.drainAllReports(coordinator)
        coordinator.updateOpenPreedit(bridge, "記者の運行予定", desiredCursorInText = 5)
        bridge.drainAllReports(coordinator)
        coordinator.updateOpenPreedit(bridge, "汽車の運行予定", desiredCursorInText = 5)
        coordinator.onSelectionUpdated(bridge, 2, 2, -1, -1)
        assertEquals(1, scheduler.activeCount())

        coordinator.onExternalComposingRegionRequested()
        assertTrue(coordinator.fallbackToNative)
        assertEquals(0, scheduler.activeCount())

        coordinator.resetForNewEditor()
        assertFalse(coordinator.fallbackToNative)
        assertFalse(coordinator.isOpen)
        assertEquals(0, coordinator.expectedQueueSize)
        assertEquals(0, scheduler.activeCount())
    }

    @Test
    fun pendingRewriteSuppressesIntermediateFastBurstTapWhileOwnSnapAllowsUserTap() {
        val scheduler = FakeScheduler()
        val coordinator = CommittedPreeditCoordinator(clockMs = { scheduler.nowMs }, scheduler = scheduler)
        val bridge = FakeEditorBridge()
        coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)

        // Two rewrites in flight without draining echoes yet.
        coordinator.updateOpenPreedit(bridge, "あ")
        coordinator.updateOpenPreedit(bridge, "あい")
        coordinator.updateOpenPreedit(bridge, "あいう")
        // Position 0 does not match any expected echo, yet must be suppressed while rewrite is pending.
        bridge.selStart = 0
        bridge.selEnd = 0
        assertEquals(
            SelectionEventResult.IgnoredOwnEcho,
            coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1),
        )

        // Flush final rewrite echo.
        bridge.selStart = 3
        bridge.selEnd = 3
        assertEquals(
            SelectionEventResult.IgnoredOwnEcho,
            coordinator.onSelectionUpdated(bridge, 3, 3, -1, -1),
        )

        // Trigger cursor-only snap (same text, different cursor).
        coordinator.updateOpenPreedit(bridge, "あいう", desiredCursorInText = 1)
        // A real user tap at 0 (not matching any intermediate echo) must NOT be suppressed by ownSnap alone.
        bridge.selStart = 0
        bridge.selEnd = 0
        assertEquals(
            SelectionEventResult.TapInsideOpenRange(0),
            coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1),
        )
    }

    @Test
    fun closeAndCommitMovesMidSentenceCursorToEnd() {
        val scheduler = FakeScheduler()
        val coordinator = CommittedPreeditCoordinator(clockMs = { scheduler.nowMs }, scheduler = scheduler)
        val bridge = FakeEditorBridge()
        coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)

        coordinator.updateOpenPreedit(bridge, "今日は晴れ")
        bridge.drainAllReports(coordinator)

        bridge.selStart = 2
        bridge.selEnd = 2
        assertEquals(
            SelectionEventResult.TapInsideOpenRange(2),
            coordinator.onSelectionUpdated(bridge, 2, 2, -1, -1),
        )

        coordinator.closeAndCommit(bridge, "今日は晴れ")
        assertFalse(coordinator.isOpen)
        assertEquals(5, bridge.selStart)
        assertEquals(5, bridge.selEnd)
    }

    @Test
    fun resolveAbsoluteCursorFromExtractedNormalizesReversedSelection() {
        assertEquals(
            EditorCursorRange(13, 17),
            resolveAbsoluteCursorFromExtracted(
                textLength = 20,
                startOffset = 10,
                partialStartOffset = -1,
                selectionStart = 7,
                selectionEnd = 3,
            ),
        )
    }

    @Test
    fun scheduleKeepCursorHandlesSynchronousSchedulerWithoutCrashAndCancelsOnClose() {
        val syncScheduler = object : CommittedPreeditScheduler {
            override fun postDelayed(delayMs: Long, action: () -> Unit): PendingTaskHandle {
                action()
                return object : PendingTaskHandle {
                    override fun cancel() = Unit
                }
            }
        }
        val coordinator = CommittedPreeditCoordinator(clockMs = { 1_000L }, scheduler = syncScheduler)
        val bridge = FakeEditorBridge()
        coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)

        coordinator.updateOpenPreedit(bridge, "記者の運行予定")
        bridge.drainAllReports(coordinator)
        coordinator.updateOpenPreedit(bridge, "記者の運行予定", desiredCursorInText = 5)
        bridge.drainAllReports(coordinator)
        coordinator.updateOpenPreedit(bridge, "汽車の運行予定", desiredCursorInText = 5)

        // Intermediate echo runs keepCursor synchronously — must not throw UninitializedPropertyAccessException.
        bridge.selStart = 2
        bridge.selEnd = 2
        assertEquals(
            SelectionEventResult.IgnoredOwnEcho,
            coordinator.onSelectionUpdated(bridge, 2, 2, -1, -1),
        )
        assertEquals(5, bridge.selStart)
        coordinator.closeAndCommit(bridge, "汽車の運行予定")
        assertFalse(coordinator.isOpen)
    }

    @Test
    fun refreshesStaleCursorFromExtractedRangeAndIgnoresLateEchoAfterClearingToEmpty() {
        val scheduler = FakeScheduler()
        val coordinator = CommittedPreeditCoordinator(clockMs = { scheduler.nowMs }, scheduler = scheduler)
        val bridge = FakeEditorBridge()

        // Stale lastSelStart (e.g., 5 after external clear/delete) must be corrected by live ExtractedText (0).
        coordinator.onSelectionUpdated(bridge, 5, 5, -1, -1)
        bridge.selStart = 0
        bridge.selEnd = 0
        assertEquals(PreeditWriteResult.Applied, coordinator.updateOpenPreedit(bridge, "あ"))
        assertEquals(0, coordinator.openStart)
        assertEquals("あ", bridge.text.toString())

        // Clearing open sentence to empty must record unreported deletion cursor so a delayed echo does not close next sentence.
        assertEquals(PreeditWriteResult.Applied, coordinator.updateOpenPreedit(bridge, "あいう"))
        assertEquals(PreeditWriteResult.Applied, coordinator.updateOpenPreedit(bridge, ""))
        assertFalse(coordinator.isOpen)
        assertEquals("", bridge.text.toString())

        // Open the next sentence before the editor delivers the delayed echo at 0..3.
        assertEquals(PreeditWriteResult.Applied, coordinator.updateOpenPreedit(bridge, "ここ"))
        assertTrue(coordinator.isOpen)
        assertEquals(
            SelectionEventResult.IgnoredLatePreSentence,
            coordinator.onSelectionUpdated(bridge, 3, 3, -1, -1),
        )
        assertTrue(coordinator.isOpen)
        assertEquals("ここ", bridge.text.toString())
    }
}

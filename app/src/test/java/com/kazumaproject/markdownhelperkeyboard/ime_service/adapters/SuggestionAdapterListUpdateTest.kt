package com.kazumaproject.markdownhelperkeyboard.ime_service.adapters

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import androidx.recyclerview.widget.RecyclerView
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.InlineSuggestionToggle
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.QuickActionsState
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SuggestionAdapterListUpdateTest {

    @Test
    fun pendingEmptyDiffDoesNotReplaceResubmittedCustomLayoutPicker() {
        val executor = QueuedExecutor()
        val adapter = SuggestionAdapter(executor)
        val picker = CandidateStripContent.CustomLayoutPicker(
            layouts = listOf(
                CustomKeyboardLayout(name = "Custom", columnCount = 5, rowCount = 4)
            )
        )

        adapter.submitContent(picker)
        executor.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, adapter.itemCount)

        adapter.submitContent(CandidateStripContent.Empty)
        adapter.submitContent(picker)

        assertEquals(
            "both sides of Picker -> Empty -> Picker must be submitted while Empty is pending",
            2,
            executor.pendingTaskCount
        )

        executor.runAll()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, adapter.itemCount)
        assertEquals(SuggestionAdapter.VIEW_TYPE_CUSTOM_LAYOUT_PICKER, adapter.getItemViewType(0))
        adapter.release()
    }

    @Test
    fun firstCandidatesCommitBeforePendingDiffOnEmptyStrip() {
        val executor = QueuedExecutor()
        val adapter = SuggestionAdapter(executor)
        adapter.submitContent(
            CandidateStripContent.CustomLayoutPicker(
                layouts = listOf(CustomKeyboardLayout(name = "Custom", columnCount = 5, rowCount = 4))
            )
        )
        assertEquals(1, executor.pendingTaskCount)

        val candidates = listOf(candidate("a"), candidate("A"))
        adapter.submitContent(
            CandidateStripContent.Candidates(candidates),
            InlineSuggestionStripState(),
            commitInitialCandidates = true,
        )
        assertEquals(2, adapter.itemCount)
        assertEquals(1, executor.pendingTaskCount)

        executor.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, adapter.itemCount)
        assertEquals(candidates, adapter.suggestions)
        adapter.release()
    }

    @Test
    fun settingEqualSuggestionListDoesNotNotifyListUpdated() {
        val adapter = SuggestionAdapter()
        val candidates = listOf(candidate("今日"), candidate("京"))
        val firstUpdate = CountDownLatch(1)
        val updateCount = AtomicInteger(0)
        adapter.onListUpdated = {
            updateCount.incrementAndGet()
            firstUpdate.countDown()
        }

        adapter.submitContent(
            CandidateStripContent.Candidates(
                candidates = candidates
            )
        )
        drainMainUntil(firstUpdate)
        assertTrue("first candidate update should be committed", firstUpdate.await(0, TimeUnit.MILLISECONDS))
        updateCount.set(0)

        adapter.submitContent(
            CandidateStripContent.Candidates(
                candidates = candidates.toList()
            )
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, updateCount.get())
        adapter.release()
    }

    @Test
    fun incognitoQuickActionRequestsStartAnchorWithoutSuggestionListUpdate() {
        val adapter = SuggestionAdapter()
        val shortcuts = listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI)
        adapter.submitContent(
            CandidateStripContent.EmptyState(
                showShortcutEntry = false,
                quickActions = QuickActionsState(
                    incognitoVisible = false,
                    undoEnabled = false,
                    redoEnabled = false,
                    reconvertEnabled = false,
                    undoText = "",
                    redoText = "",
                ),
                clipboardPreview = null,
                shortcutItems = shortcuts,
                showIntegratedShortcuts = true
            )
        )
        drainMainUntil { adapter.itemCount == 2 }

        val startAnchorCount = AtomicInteger(0)
        val listUpdateCount = AtomicInteger(0)
        val firstAnchor = CountDownLatch(1)
        adapter.onStartAnchoredContentCommitted = {
            startAnchorCount.incrementAndGet()
            firstAnchor.countDown()
        }
        adapter.onListUpdated = {
            listUpdateCount.incrementAndGet()
        }

        adapter.setIncognitoIcon(ColorDrawable(Color.BLACK))
        adapter.submitContent(
            CandidateStripContent.EmptyState(
                showShortcutEntry = false,
                quickActions = QuickActionsState(
                    incognitoVisible = true,
                    undoEnabled = false,
                    redoEnabled = false,
                    reconvertEnabled = false,
                    undoText = "",
                    redoText = "",
                ),
                clipboardPreview = null,
                shortcutItems = shortcuts,
                showIntegratedShortcuts = true
            )
        )

        drainMainUntil(firstAnchor)
        assertTrue(
            "incognito leading action should request a start anchor",
            firstAnchor.await(0, TimeUnit.MILLISECONDS)
        )
        assertEquals(1, startAnchorCount.get())
        assertEquals(0, listUpdateCount.get())
        adapter.release()
    }

    @Test
    fun zeroQueryLayoutModeChangesNotifyListUpdatedWithoutClickCandidates() {
        val adapter = SuggestionAdapter()
        val enterZeroQuery = CountDownLatch(1)
        val updateCount = AtomicInteger(0)
        adapter.onListUpdated = {
            updateCount.incrementAndGet()
            enterZeroQuery.countDown()
        }

        adapter.submitContent(
            CandidateStripContent.ZeroQuerySuggestions(
                candidates = listOf(candidate("候補1"), candidate("候補2"))
            )
        )

        drainMainUntil(enterZeroQuery)
        assertTrue(
            "entering zero-query should reconfigure the candidate strip layout",
            enterZeroQuery.await(0, TimeUnit.MILLISECONDS)
        )
        assertEquals(emptyList<Candidate>(), adapter.suggestions)

        val leaveZeroQuery = CountDownLatch(1)
        adapter.onListUpdated = {
            updateCount.incrementAndGet()
            leaveZeroQuery.countDown()
        }
        adapter.submitContent(CandidateStripContent.Empty)

        drainMainUntil(leaveZeroQuery)
        assertTrue(
            "leaving zero-query should reconfigure the candidate strip layout",
            leaveZeroQuery.await(0, TimeUnit.MILLISECONDS)
        )
        assertEquals(2, updateCount.get())
        adapter.release()
    }

    @Test
    fun subsequentCandidateUpdatesCommitSynchronouslyWithoutBackgroundDiff() {
        val executor = QueuedExecutor()
        val adapter = SuggestionAdapter(executor)
        val committedCount = AtomicInteger(0)
        adapter.onListUpdated = { committedCount.incrementAndGet() }

        val first = listOf(candidate("あ"), candidate("亜"), candidate("ぁ"))
        adapter.submitContent(CandidateStripContent.Candidates(first))
        assertEquals(3, adapter.itemCount)
        assertEquals(0, executor.pendingTaskCount)
        assertEquals(1, committedCount.get())

        val second = listOf(candidate("あした"), candidate("明日"))
        adapter.submitContent(CandidateStripContent.Candidates(second))
        assertEquals(2, adapter.itemCount)
        assertEquals(second, adapter.suggestions)
        assertEquals(0, executor.pendingTaskCount)
        assertEquals(2, committedCount.get())

        adapter.submitContent(CandidateStripContent.Empty)
        assertEquals(0, adapter.itemCount)
        assertEquals(emptyList<Candidate>(), adapter.suggestions)

        val third = listOf(candidate("日本語"))
        adapter.submitContent(CandidateStripContent.Candidates(third))
        assertEquals(1, adapter.itemCount)
        assertEquals(0, executor.pendingTaskCount)

        // release() must not silently mutate itemCount while a RecyclerView may still be tearing down
        adapter.release()
        assertEquals(1, adapter.itemCount)
    }

    @Test
    fun quickActionUpdatesPreserveTrailingShortcuts() {
        val executor = QueuedExecutor()
        val adapter = SuggestionAdapter(executor)
        val shortcuts = CandidateStripContent.EmptyState(
            showShortcutEntry = false,
            quickActions = QuickActionsState(
                incognitoVisible = false,
                undoEnabled = false,
                redoEnabled = false,
                reconvertEnabled = false,
                undoText = "",
                redoText = "",
            ),
            clipboardPreview = null,
            shortcutItems = listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI),
            showIntegratedShortcuts = true,
            inlineSuggestionToggle = InlineSuggestionToggle("切替"),
        )
        adapter.submitContent(shortcuts)
        val updates = UpdateObserver()
        adapter.registerAdapterDataObserver(updates)

        val undo = shortcuts.quickActions.copy(undoEnabled = true, undoText = "あ")
        adapter.submitContent(shortcuts.copy(quickActions = undo))
        assertEquals(4, adapter.itemCount)
        adapter.submitContent(shortcuts.copy(quickActions = undo.copy(undoText = "い")))
        adapter.submitContent(shortcuts)
        assertEquals(3, adapter.itemCount)
        assertEquals(listOf("insert 1 1", "change 1 1", "remove 1 1"), updates.events)
        assertEquals(0, executor.pendingTaskCount)
        adapter.release()
    }

    @Test
    fun inlineToggleKeepsCandidateChangesPositionalAndRebindsShiftedCandidates() {
        val executor = QueuedExecutor()
        val adapter = SuggestionAdapter(executor)
        val first = CandidateStripContent.Candidates(
            candidates = listOf(candidate("あ"), candidate("亜"), candidate("ぁ")),
            inlineSuggestionToggle = InlineSuggestionToggle("切替"),
        )
        adapter.submitContent(first)
        val updates = UpdateObserver()
        adapter.registerAdapterDataObserver(updates)

        val next = first.copy(
            candidates = listOf(candidate("あした"), candidate("明日"), candidate("ぁ")),
        )
        adapter.submitContent(next)
        assertEquals(listOf("change 1 2"), updates.events)
        assertEquals(next.candidates, adapter.suggestions)

        updates.events.clear()
        adapter.submitContent(next.copy(inlineSuggestionToggle = null))
        assertEquals(listOf("remove 0 4", "insert 0 3"), updates.events)
        assertEquals(0, executor.pendingTaskCount)
        adapter.release()
    }

    private class UpdateObserver : RecyclerView.AdapterDataObserver() {
        val events = mutableListOf<String>()

        override fun onChanged() {
            events.add("reset")
        }

        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
            events.add("insert $positionStart $itemCount")
        }

        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
            events.add("remove $positionStart $itemCount")
        }

        override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
            events.add("change $positionStart $itemCount")
        }
    }

    private fun drainMainUntil(latch: CountDownLatch) {
        drainMainUntil { latch.count == 0L }
    }

    private fun drainMainUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun candidate(string: String): Candidate {
        return Candidate(
            string = string,
            type = 1.toByte(),
            length = string.length.toUByte(),
            score = 0,
            yomi = string
        )
    }

    private class QueuedExecutor : Executor {
        private val tasks = ArrayDeque<Runnable>()

        val pendingTaskCount: Int
            get() = tasks.size

        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }

        fun runAll() {
            while (tasks.isNotEmpty()) {
                tasks.removeFirst().run()
            }
        }
    }
}

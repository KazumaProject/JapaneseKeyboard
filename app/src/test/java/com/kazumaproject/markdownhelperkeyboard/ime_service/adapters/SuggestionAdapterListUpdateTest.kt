package com.kazumaproject.markdownhelperkeyboard.ime_service.adapters

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kazumaproject.android.flexbox.FlexDirection
import com.kazumaproject.android.flexbox.FlexboxLayoutManager
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.InlineSuggestionToggle
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.QuickActionsState
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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
    fun waitingReplacesStaleCandidatesSynchronouslyAndRestoresFirstCandidateAtIndexZero() {
        val executor = QueuedExecutor()
        val adapter = SuggestionAdapter(executor)
        val parent = FrameLayout(RuntimeEnvironment.getApplication())
        val actions = mutableListOf<Pair<String, Int>>()
        adapter.setOnItemClickListener { item, index -> actions.add(item.string to index) }
        adapter.setOnItemLongClickListener { item, index -> actions.add(item.string to index) }
        adapter.submitContent(CandidateStripContent.Candidates(listOf(candidate("今日"))))
        val holder = adapter.createViewHolder(parent, adapter.getItemViewType(0))
        adapter.onBindViewHolder(holder, 0)

        adapter.submitContent(CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS)))
        assertEquals(1, adapter.itemCount)
        assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, adapter.getItemViewType(0))
        assertTrue(adapter.suggestions.isEmpty())
        holder.itemView.performClick()
        holder.itemView.performLongClick()
        assertTrue(actions.isEmpty())

        adapter.submitContent(CandidateStripContent.AwaitingCandidates())
        assertEquals(0, adapter.itemCount)
        val results = listOf(candidate("今日は晴れ"), candidate("今日はハレ"))
        adapter.submitContent(CandidateStripContent.Candidates(results))
        assertEquals(results, adapter.suggestions)
        assertEquals(2, adapter.itemCount)
        adapter.onBindViewHolder(holder, 0)
        holder.itemView.performClick()
        holder.itemView.performLongClick()
        assertEquals(listOf("今日は晴れ" to 0, "今日は晴れ" to 0), actions)
        assertEquals(0, executor.pendingTaskCount)
        adapter.release()
    }

    private fun RecyclerView.intercept(action: Int): Boolean {
        val event = MotionEvent.obtain(0, 0, action, 30f, 60f, 0)
        return try {
            onInterceptTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    @Test
    fun tapAcrossToolbarAndCandidateTransitionsIsCancelledEvenIfTheSameCandidatesReturn() {
        val adapter = SuggestionAdapter()
        val list = RecyclerView(RuntimeEnvironment.getApplication()).apply {
            layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
            this.adapter = adapter
            layout(0, 0, 618, 120)
        }
        val results = CandidateStripContent.Candidates(listOf(candidate("今日")))
        val toolbar = CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS))
        adapter.submitContent(results)
        assertFalse(list.intercept(MotionEvent.ACTION_DOWN))
        adapter.submitContent(toolbar)
        adapter.submitContent(results)
        assertTrue(list.intercept(MotionEvent.ACTION_UP))

        adapter.submitContent(toolbar)
        assertFalse(list.intercept(MotionEvent.ACTION_DOWN))
        assertFalse(list.intercept(MotionEvent.ACTION_UP))
        assertFalse(list.intercept(MotionEvent.ACTION_DOWN))
        adapter.submitContent(results)
        assertTrue(list.intercept(MotionEvent.ACTION_UP))
        list.adapter = null
        adapter.release()
    }

    @Test
    fun menuPrecedesQuickActionsAndDoesNotReplaceTheExpandedRowToggle() {
        withAttachedStrip { adapter, list ->
            val menuClicks = mutableListOf<View>()
            var entryClicks = 0
            adapter.setOnShortcutMenuClickListener { menuClicks.add(it) }
            adapter.setOnShortcutEntryClickListener { entryClicks++ }
            val items = listOf(ShortcutType.SETTINGS)
            adapter.submitContent(
                CandidateStripContent.EmptyState(
                    showShortcutEntry = false,
                    quickActions = QuickActionsState(false, true, false, false, "あ", ""),
                    clipboardPreview = null,
                    shortcutItems = items,
                    showIntegratedShortcuts = true,
                )
            )
            assertEquals(
                listOf(
                    SuggestionAdapter.SuggestionDisplayItemKind.ShortcutMenuItem,
                    SuggestionAdapter.SuggestionDisplayItemKind.QuickActionsItem,
                    SuggestionAdapter.SuggestionDisplayItemKind.ShortcutItem,
                ),
                adapter.buildDisplayItemKindsForTesting(),
            )
            val menu = list.firstItemAfterFrame()
            menu.performClick()
            assertEquals(listOf(menu), menuClicks)
            adapter.submitContent(CandidateStripContent.ExpandedShortcutEntry(items))
            list.firstItemAfterFrame().performClick()
            assertEquals(1, entryClicks)
            val second = requireNotNull(list.findViewHolderForAdapterPosition(1)).itemView
            second.performClick()
            assertEquals(listOf(menu, second), menuClicks)

            adapter.submitContent(CandidateStripContent.AwaitingCandidates(items))
            second.performClick()
            assertEquals(2, menuClicks.size)
            assertEquals(1, adapter.itemCount)
            assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, adapter.getItemViewType(0))
        }
    }

    @Test
    fun splitStripOpensMenuFromItsOwnViewAndStopsAfterSourceRelease() {
        withAttachedStrip { split, list ->
            val source = SuggestionAdapter()
            val clicks = mutableListOf<View>()
            source.setOnShortcutMenuClickListener { clicks.add(it) }
            source.submitContent(
                CandidateStripContent.EmptyState(
                    showShortcutEntry = false,
                    quickActions = QuickActionsState(false, false, false, false, "", ""),
                    clipboardPreview = null,
                    shortcutItems = emptyList(),
                    showIntegratedShortcuts = true,
                )
            )
            split.mirrorSplitContentFrom(source)
            val menu = list.firstItemAfterFrame()
            menu.performClick()
            assertEquals(listOf(menu), clicks)
            source.release()
            menu.performClick()
            assertEquals(1, clicks.size)
        }
    }

    @Test
    fun visibleShortcutRejectsClicksAfterCandidateSubmissionAndWorksWhenToolbarReturns() {
        withAttachedStrip { adapter, list ->
            val clicks = mutableListOf<ShortcutType>()
            adapter.setOnShortcutItemClickListener { clicks.add(it) }
            val toolbar = CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS))
            adapter.submitStrip(toolbar)
            val shortcut = list.firstItemAfterFrame()
            shortcut.performClick()
            assertEquals(listOf(ShortcutType.SETTINGS), clicks)
            clicks.clear()

            val results = listOf(candidate("今日"))
            adapter.submitStrip(CandidateStripContent.Candidates(results))
            assertEquals(results, adapter.suggestions)
            shortcut.performClick()
            assertTrue(clicks.isEmpty())

            adapter.submitStrip(toolbar)
            assertTrue(adapter.suggestions.isEmpty())
            assertFalse(list.intercept(MotionEvent.ACTION_DOWN))
            val restored = list.firstItemAfterFrame()
            assertFalse(list.intercept(MotionEvent.ACTION_UP))
            restored.performClick()
            assertEquals(listOf(ShortcutType.SETTINGS), clicks)
        }
    }

    @Test
    fun staleCandidateRejectsTapAndLongPressUntilTheNewCandidateIsBound() {
        withAttachedStrip { adapter, list ->
            val actions = mutableListOf<Pair<String, Int>>()
            adapter.setOnItemClickListener { item, index -> actions.add(item.string to index) }
            adapter.setOnItemLongClickListener { item, index -> actions.add(item.string to index) }
            adapter.submitStrip(CandidateStripContent.Candidates(listOf(candidate("今日"))))
            val old = list.firstItemAfterFrame()

            adapter.submitStrip(CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS)))
            assertTrue(adapter.suggestions.isEmpty())
            old.performClick()
            old.performLongClick()
            assertTrue(actions.isEmpty())

            val latest = listOf(candidate("今日は"))
            adapter.submitStrip(CandidateStripContent.Candidates(latest))
            assertEquals(latest, adapter.suggestions)
            old.performClick()
            old.performLongClick()
            assertTrue(actions.isEmpty())

            val current = list.firstItemAfterFrame()
            current.performClick()
            current.performLongClick()
            assertEquals(listOf("今日は" to 0, "今日は" to 0), actions)
        }
    }

    private fun RecyclerView.pressFirst(
        duration: Long = ViewConfiguration.getLongPressTimeout() + 100L,
        duringPress: () -> Unit = {},
    ) {
        val child = requireNotNull(findViewHolderForAdapterPosition(0)).itemView
        val start = SystemClock.uptimeMillis()
        fun dispatch(action: Int) {
            val event = MotionEvent.obtain(
                start, SystemClock.uptimeMillis(), action,
                child.x + child.width / 2f, child.y + child.height / 2f, 0,
            )
            try { dispatchTouchEvent(event) } finally { event.recycle() }
        }
        dispatch(MotionEvent.ACTION_DOWN)
        duringPress()
        shadowOf(Looper.getMainLooper()).idleFor(duration, TimeUnit.MILLISECONDS)
        dispatch(MotionEvent.ACTION_UP)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun manualConversionBeforeLayoutCannotTransferANewPressToTheReplacementCandidate() {
        val gestures = listOf(64L to "今日は", (ViewConfiguration.getLongPressTimeout() + 100L) to "hold 今日は")
        for ((duration, expected) in gestures) {
            withAttachedStrip { adapter, list ->
                val actions = mutableListOf<String>()
                adapter.setOnItemClickListener { item, _ -> actions += item.string }
                adapter.setOnItemLongClickListener { item, _ -> actions += "hold ${item.string}" }
                adapter.submitStrip(CandidateStripContent.Candidates(listOf(candidate("今日"))))
                list.firstItemAfterFrame()

                adapter.submitStrip(CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS)))
                adapter.submitStrip(CandidateStripContent.Candidates(listOf(candidate("今日は"))))
                adapter.updateHighlightPosition(0)
                val visible = list.findViewHolderForAdapterPosition(0) as SuggestionAdapter.SuggestionViewHolder
                assertEquals("今日", visible.text.text.toString().trim())
                list.pressFirst(duration)
                assertTrue(actions.isEmpty())

                list.pressFirst(duration)
                assertEquals(listOf(expected), actions)
            }
        }
    }

    @Test
    fun switchingToInlineSuggestionsRejectsOldLiveCandidates() {
        withAttachedStrip { adapter, list ->
            val results = CandidateStripContent.Candidates(listOf(candidate("今日")))
            val actions = mutableListOf<String>()
            adapter.setOnItemClickListener { item, _ -> actions += item.string }
            adapter.setOnItemLongClickListener { item, _ -> actions += item.string }
            adapter.submitStrip(results)
            val previous = list.firstItemAfterFrame()
            adapter.submitContent(
                results,
                InlineSuggestionStripState(views = listOf(View(list.context)), showInlineSuggestions = true),
            )
            previous.performClick()
            previous.performLongClick()
            assertTrue(actions.isEmpty())
        }
    }

    @Test
    fun matchingLiveRowIsReadOnlyUntilTheSameCandidatesReturn() {
        withAttachedStrip { adapter, list ->
            val toolbar = CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS))
            val results = CandidateStripContent.Candidates(listOf(candidate("今日"), candidate("京")))
            val actions = mutableListOf<String>()
            adapter.setOnItemClickListener { item, _ -> actions += item.string }
            adapter.setOnItemLongClickListener { item, _ -> actions += "hold ${item.string}" }
            adapter.submitStrip(results)
            list.firstItemAfterFrame()

            adapter.submitStrip(toolbar, liveComposingText = "今日")
            assertTrue(adapter.suggestions.isEmpty())
            val visible = list.firstItemAfterFrame()
            assertEquals(2, adapter.itemCount)
            assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, adapter.getItemViewType(0))
            visible.performClick()
            visible.performLongClick()
            assertTrue(actions.isEmpty())

            adapter.submitStrip(results)
            val restored = list.firstItemAfterFrame()
            assertEquals(results.candidates, adapter.suggestions)
            restored.performClick()
            restored.performLongClick()
            assertEquals(listOf("今日", "hold 今日"), actions)
        }
    }

    @Test
    fun liveRowSubmittedBeforeItsFirstFrameExpiresOnTheNextComposingWrite() {
        withAttachedStrip { adapter, list ->
            val toolbar = CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS))
            adapter.submitStrip(toolbar)
            list.firstItemAfterFrame()
            adapter.submitStrip(CandidateStripContent.Candidates(listOf(candidate("今日"))))
            adapter.submitStrip(toolbar, liveComposingText = "今日")
            val visible = list.firstItemAfterFrame()
            val holder = list.getChildViewHolder(visible) as SuggestionAdapter.SuggestionViewHolder
            assertEquals("今日", holder.text.text.toString().trim())
            assertTrue(adapter.suggestions.isEmpty())

            adapter.onComposingTextWritten()
            list.firstItemAfterFrame()
            assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, adapter.getItemViewType(0))
            assertTrue(adapter.suggestions.isEmpty())
        }
    }

    @Test
    fun toolbarReplacesUnmatchedOrMissingLiveTextAndReturnsOnFailureOrModeSwitch() {
        withAttachedStrip { adapter, list ->
            val toolbar = CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS))
            val results = CandidateStripContent.Candidates(listOf(candidate("今日"), candidate("京")))
            fun await(liveText: String?): Int {
                adapter.submitStrip(results)
                list.firstItemAfterFrame()
                adapter.submitStrip(toolbar, liveText)
                list.firstItemAfterFrame()
                assertTrue(adapter.suggestions.isEmpty())
                return adapter.getItemViewType(0)
            }
            assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, await("京"))
            assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, await(null))

            assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, await("今日"))
            adapter.submitStrip(toolbar, liveComposingText = null)
            list.firstItemAfterFrame()
            assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, adapter.getItemViewType(0))

            assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, await("今日"))
            adapter.updateState(TenKeyQWERTYMode.Number, emptyList())
            list.firstItemAfterFrame()
            assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, adapter.getItemViewType(0))
        }
    }

    @Test
    fun rerankingCancelsOnlyPressesWhoseCandidateChanged() {
        for (duration in listOf(25L, ViewConfiguration.getLongPressTimeout() + 100L)) {
            withAttachedStrip { adapter, list ->
                val actions = mutableListOf<String>()
                adapter.setOnItemClickListener { item, _ -> actions += item.string }
                adapter.setOnItemLongClickListener { item, _ -> actions += "hold ${item.string}" }
                fun results(vararg texts: String) = CandidateStripContent.Candidates(texts.map(::candidate))
                adapter.submitStrip(results("今日", "京"))
                list.firstItemAfterFrame()
                list.pressFirst(duration) { adapter.submitStrip(results("京", "今日")) }
                assertTrue(actions.isEmpty())
                list.firstItemAfterFrame()
                list.pressFirst(duration) { adapter.submitStrip(results("京", "教室")) }
                assertEquals(listOf(if (duration == 25L) "京" else "hold 京"), actions)
            }
        }
    }

    @Test
    fun rerankingAfterReleaseCannotTransferAPostedClickToTheReboundCandidate() {
        withAttachedStrip { adapter, list ->
            val actions = mutableListOf<String>()
            adapter.setOnItemClickListener { item, _ -> actions += item.string }
            fun results(vararg texts: String) = CandidateStripContent.Candidates(texts.map(::candidate))
            adapter.submitStrip(results("今日", "京"))
            val child = list.firstItemAfterFrame()
            val start = SystemClock.uptimeMillis()
            fun dispatch(action: Int) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                    child.x + child.width / 2f, child.y + child.height / 2f, 0)
                try { list.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            dispatch(MotionEvent.ACTION_DOWN)
            shadowOf(Looper.getMainLooper()).idleFor(35L, TimeUnit.MILLISECONDS)
            dispatch(MotionEvent.ACTION_UP)

            // A layout pass can rebind the holder before View's posted click runs.
            adapter.submitStrip(results("京", "今日"))
            list.measure(
                View.MeasureSpec.makeMeasureSpec(list.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(list.height, View.MeasureSpec.EXACTLY),
            )
            list.layout(list.left, list.top, list.right, list.bottom)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(actions.toString(), actions.isEmpty())
            list.pressFirst(35L)
            assertEquals(listOf("京"), actions)
        }
    }

    @Test
    fun aReusedCandidateCannotInheritAnEarlierPressOrLongPress() {
        withAttachedStrip { adapter, list ->
            val toolbar = CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS))
            val actions = mutableListOf<String>()
            adapter.setOnItemClickListener { item, _ -> actions += item.string }
            adapter.setOnItemLongClickListener { item, _ -> actions += "hold ${item.string}" }
            fun results(text: String) = CandidateStripContent.Candidates(listOf(candidate(text)))
            adapter.submitStrip(results("今日"))
            list.firstItemAfterFrame()
            list.pressFirst()
            assertEquals(listOf("hold 今日"), actions)
            actions.clear()
            adapter.submitStrip(toolbar, liveComposingText = "今日")
            list.firstItemAfterFrame()
            list.pressFirst { adapter.submitStrip(results("今日")) }
            assertTrue(actions.isEmpty())
            list.pressFirst {
                shadowOf(Looper.getMainLooper()).idleFor(
                    ViewConfiguration.getTapTimeout() + 30L, TimeUnit.MILLISECONDS,
                )
                assertTrue(list.firstItemAfterFrame().isPressed)
                adapter.submitStrip(toolbar)
                adapter.submitStrip(results("今日"))
                assertFalse(list.firstItemAfterFrame().isPressed)
            }
            for (text in listOf("今日", "今日は")) {
                list.pressFirst {
                    adapter.submitStrip(toolbar)
                    adapter.submitStrip(results(text))
                }
            }
            // A different tab can publish synchronously during a queued transition.
            adapter.submitStrip(toolbar)
            adapter.submitStrip(results("京"))
            list.pressFirst { adapter.submitContent(results("教室")) }
            assertTrue(actions.isEmpty())
        }
    }

    @Test
    fun returningToSameCandidatesRestoresTheScrolledStripStartInBothDirections() {
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            withAttachedStrip { adapter, list ->
                list.layoutDirection = direction
                val manager = list.layoutManager as LinearLayoutManager
                adapter.onListUpdated = { manager.scrollToPositionWithOffset(0, 0) }
                val results = CandidateStripContent.Candidates((0..50).map { candidate("候補$it") })
                adapter.submitStrip(results)
                val start = list.firstItemAfterFrame().left
                val toolbar = CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS))
                for (liveText in listOf(null, "候補0")) {
                    list.scrollBy(if (direction == View.LAYOUT_DIRECTION_RTL) -1 else 1, 0)
                    assertTrue(list.firstItemAfterFrame().left != start)
                    adapter.submitStrip(toolbar, liveText)
                    adapter.submitStrip(results)
                    assertEquals(start, list.firstItemAfterFrame().left)

                    manager.scrollToPositionWithOffset(results.candidates.lastIndex, 0)
                    shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS)
                    assertTrue(manager.findFirstVisibleItemPosition() > 0)
                    adapter.submitStrip(toolbar, liveText)
                    adapter.submitStrip(results)
                    list.firstItemAfterFrame()
                    assertEquals(0, manager.findFirstVisibleItemPosition())
                }

                // The user can scroll the read-only row after the wait has already begun.
                adapter.submitStrip(toolbar, liveComposingText = "候補0")
                list.firstItemAfterFrame()
                assertTrue(adapter.suggestions.isEmpty())
                manager.scrollToPositionWithOffset(results.candidates.lastIndex, 0)
                shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS)
                assertTrue(manager.findFirstVisibleItemPosition() > 0)
                adapter.submitStrip(results)
                shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS)
                assertEquals(0, manager.findFirstVisibleItemPosition())
            }
        }
    }

    @Test
    fun onlyTheLastStripInAFrameIsNotifiedAndDrawingAnUnchangedToolbarDoesNoWork() {
        withAttachedStrip { adapter, list ->
            val toolbar = CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS))
            val first = CandidateStripContent.Candidates(listOf(candidate("今日")))
            val last = CandidateStripContent.Candidates(listOf(candidate("今日は")))
            adapter.submitStrip(toolbar)
            val shortcut = list.firstItemAfterFrame()
            val observer = UpdateObserver()
            adapter.registerAdapterDataObserver(observer)
            val updates = observer.events
            adapter.onListUpdated = { updates += "commit" }
            adapter.submitStrip(first)
            adapter.submitStrip(toolbar)
            assertTrue(shortcut === list.firstItemAfterFrame())
            assertTrue(updates.isEmpty())

            adapter.submitStrip(first)
            assertTrue(updates.isEmpty())
            list.firstItemAfterFrame()
            assertEquals(listOf("remove 0 1", "insert 0 1", "commit"), updates)
            updates.clear()

            adapter.submitStrip(toolbar)
            adapter.submitStrip(last)
            assertTrue(updates.isEmpty())
            list.firstItemAfterFrame()
            assertEquals(listOf("change 0 1", "commit"), updates)
            assertEquals(last.candidates, adapter.suggestions)
        }
    }

    @Test
    fun immediateSelectionAndNonTypingContentSupersedePendingFrames() {
        withAttachedStrip { adapter, list ->
            val toolbar = CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS))
            val results = CandidateStripContent.Candidates(listOf(candidate("今日"), candidate("京")))
            adapter.submitStrip(toolbar)
            list.firstItemAfterFrame()
            adapter.submitStrip(results)
            adapter.updateHighlightPosition(1)
            assertEquals(2, adapter.itemCount)
            adapter.updateHighlightPosition(RecyclerView.NO_POSITION)
            adapter.submitStrip(toolbar)
            adapter.submitContent(results)
            list.firstItemAfterFrame()
            assertEquals(2, adapter.itemCount)
            assertEquals(results.candidates, adapter.suggestions)

            adapter.submitStrip(toolbar)
            // All input was deleted while the identical waiting icons were still pending.
            adapter.submitContent(
                CandidateStripContent.EmptyState(
                    showShortcutEntry = false,
                    quickActions = QuickActionsState(false, false, false, false, "", ""),
                    clipboardPreview = null,
                    shortcutItems = toolbar.shortcutItems,
                    showIntegratedShortcuts = true,
                )
            )
            assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, adapter.getItemViewType(0))
            adapter.submitContent(CandidateStripContent.AwaitingCandidates())
            shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS)
            assertEquals(0, adapter.itemCount)
            assertTrue(adapter.suggestions.isEmpty())
        }
    }

    @Test
    fun detachKeepsLatestListAndReleaseDropsThePendingCallback() {
        withAttachedStrip { adapter, list ->
            val toolbar = CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS))
            adapter.submitStrip(toolbar)
            list.firstItemAfterFrame()
            adapter.submitStrip(CandidateStripContent.Candidates(listOf(candidate("今日"), candidate("京"))))
            list.adapter = null
            list.adapter = adapter
            list.firstItemAfterFrame()
            assertEquals(2, adapter.itemCount)
            adapter.submitStrip(toolbar)
            adapter.release()
            shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS)
            assertEquals(2, adapter.itemCount)
        }
    }

    private fun SuggestionAdapter.submitStrip(content: CandidateStripContent, liveComposingText: String? = null) {
        submitContent(
            content, InlineSuggestionStripState(), coalesceToolbarTransitions = true,
            liveComposingText = liveComposingText,
        )
    }

    private fun withAttachedStrip(test: (SuggestionAdapter, RecyclerView) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val adapter = SuggestionAdapter()
            val list = RecyclerView(controller.get()).apply {
                layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
                itemAnimator = null
                this.adapter = adapter
            }
            controller.get().setContentView(list)
            try {
                assertTrue(list.isAttachedToWindow)
                test(adapter, list)
            } finally {
                list.adapter = null
                adapter.release()
            }
        }
    }

    private fun RecyclerView.firstItemAfterFrame(): View {
        shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS)
        return requireNotNull(findViewHolderForAdapterPosition(0)).itemView
    }

    @Test
    fun waitingToolbarKeepsTheAutofillToggleAndYieldsToInlineSuggestions() {
        val adapter = SuggestionAdapter()
        val toggle = InlineSuggestionToggle("切替")
        val content = CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS), toggle)
        val inline = InlineSuggestionStripState(
            views = listOf(View(RuntimeEnvironment.getApplication())),
            showInlineSuggestions = true,
            toggle = toggle,
        )
        adapter.submitContent(content, inline)
        assertTrue(adapter.isInlineSuggestionStripShown())
        assertEquals(
            SuggestionAdapter.SuggestionDisplayItemKind.InlineSuggestionItem,
            adapter.buildDisplayItemKindsForTesting().last(),
        )
        adapter.submitContent(content, inline.copy(showInlineSuggestions = false))
        assertEquals(2, adapter.itemCount)
        assertEquals(SuggestionAdapter.VIEW_TYPE_INLINE_TOGGLE, adapter.getItemViewType(0))
        assertEquals(
            SuggestionAdapter.SuggestionDisplayItemKind.ShortcutItem,
            adapter.buildDisplayItemKindsForTesting().last(),
        )
        assertTrue(adapter.suggestions.isEmpty())
        adapter.release()
    }

    @Test
    fun pendingEmptyDiffDoesNotReplaceResubmittedCustomLayoutPicker() {
        val executor = QueuedExecutor()
        val adapter = SuggestionAdapter(executor)
        val picker = CandidateStripContent.CustomLayoutPicker(
            layouts = listOf(
                CustomKeyboardLayout(name = "Custom", columnCount = 5, rowCount = 4)
            )
        )

        // CustomLayoutPicker, ZeroQuerySuggestions, SelectionActions, and Empty all commit
        // synchronously so transitioning between strip modes never leaves a 0-item blank frame.
        adapter.submitContent(picker)
        assertEquals(0, executor.pendingTaskCount)
        assertEquals(1, adapter.itemCount)
        assertEquals(SuggestionAdapter.VIEW_TYPE_CUSTOM_LAYOUT_PICKER, adapter.getItemViewType(0))

        adapter.submitContent(CandidateStripContent.Empty)
        assertEquals(0, executor.pendingTaskCount)
        assertEquals(0, adapter.itemCount)

        adapter.submitContent(picker)
        assertEquals(0, executor.pendingTaskCount)
        assertEquals(1, adapter.itemCount)
        assertEquals(SuggestionAdapter.VIEW_TYPE_CUSTOM_LAYOUT_PICKER, adapter.getItemViewType(0))

        // Verify AsyncListDiffer race guard still protects rapid A -> B -> A transitions on the
        // async inline-suggestion path.
        val viewA = View(RuntimeEnvironment.getApplication())
        val viewB = View(RuntimeEnvironment.getApplication())
        val inlineA = InlineSuggestionStripState(views = listOf(viewA), showInlineSuggestions = true)
        val inlineB = InlineSuggestionStripState(views = listOf(viewB), showInlineSuggestions = true)
        adapter.submitContent(CandidateStripContent.Empty, inlineA)
        executor.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, adapter.itemCount)

        adapter.submitContent(CandidateStripContent.Empty, inlineB)
        adapter.submitContent(CandidateStripContent.Empty, inlineA)
        assertEquals(2, executor.pendingTaskCount)
        executor.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, adapter.itemCount)
        assertEquals(SuggestionAdapter.VIEW_TYPE_INLINE_SUGGESTION, adapter.getItemViewType(0))
        adapter.release()
    }

    @Test
    fun firstCandidatesCommitBeforePendingDiffOnEmptyStrip() {
        val executor = QueuedExecutor()
        val adapter = SuggestionAdapter(executor)
        val inlineViewA = View(RuntimeEnvironment.getApplication())
        val inlineViewB = View(RuntimeEnvironment.getApplication())
        adapter.submitContent(
            CandidateStripContent.Empty,
            InlineSuggestionStripState(views = listOf(inlineViewA), showInlineSuggestions = true),
        )
        executor.runAll()
        shadowOf(Looper.getMainLooper()).idle()

        adapter.submitContent(
            CandidateStripContent.Empty,
            InlineSuggestionStripState(views = listOf(inlineViewB), showInlineSuggestions = true),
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

    @Test
    fun keepRowWhileTypingRetainsCandidatesAcrossGridFlexboxSplitAndInlineToggle() {
        val toolbar = CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI))
        val results = CandidateStripContent.Candidates(listOf(candidate("テスト"), candidate("てすと")))
        val nextResults = CandidateStripContent.Candidates(listOf(candidate("ﾃｽﾄ"), candidate("テスト")))

        // 1. Multi-row GridLayoutManager & floating FlexboxLayoutManager (coalesceToolbarTransitions = false)
        for (useFlexbox in listOf(false, true)) {
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val adapter = SuggestionAdapter()
                val clicks = mutableListOf<String>()
                adapter.setOnItemClickListener { item, _ -> clicks.add(item.string) }
                adapter.setOnItemLongClickListener { item, _ -> clicks.add("hold ${item.string}") }
                val list = RecyclerView(controller.get()).apply {
                    layoutManager = if (useFlexbox) {
                        FlexboxLayoutManager(context).apply { flexDirection = FlexDirection.COLUMN }
                    } else {
                        GridLayoutManager(context, 2, GridLayoutManager.HORIZONTAL, false)
                    }
                    itemAnimator = null
                    this.adapter = adapter
                }
                controller.get().setContentView(list)
                try {
                    adapter.submitContent(results, InlineSuggestionStripState())
                    list.firstItemAfterFrame()

                    adapter.submitContent(
                        toolbar,
                        InlineSuggestionStripState(),
                        coalesceToolbarTransitions = false,
                        keepRowWhileTyping = true,
                    )
                    assertTrue(adapter.showingRetainedCandidates)
                    assertTrue(adapter.suggestions.isEmpty())
                    assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, adapter.getItemViewType(0))
                    val retained = list.firstItemAfterFrame()
                    assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, adapter.getItemViewType(0))
                    retained.performClick()
                    retained.performLongClick()
                    assertTrue(clicks.isEmpty())

                    // Repeated awaiting submission during rapid toggle stays retained without flashing shortcuts.
                    adapter.submitContent(
                        toolbar,
                        InlineSuggestionStripState(),
                        coalesceToolbarTransitions = false,
                        keepRowWhileTyping = true,
                    )
                    list.firstItemAfterFrame()
                    assertTrue(adapter.showingRetainedCandidates)
                    assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, adapter.getItemViewType(0))

                    // New candidates replace the retained row cleanly and restore interactions.
                    adapter.submitContent(nextResults, InlineSuggestionStripState())
                    val fresh = list.firstItemAfterFrame()
                    assertFalse(adapter.showingRetainedCandidates)
                    assertEquals(nextResults.candidates, adapter.suggestions)
                    fresh.performClick()
                    assertEquals(listOf("ﾃｽﾄ"), clicks)
                } finally {
                    list.adapter = null
                    adapter.release()
                }
            }
        }

        // 2. Split keyboard (two RecyclerViews sharing the same SuggestionAdapter) & InlineSuggestionToggle compatibility
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val adapter = SuggestionAdapter()
            val container = FrameLayout(controller.get())
            val left = RecyclerView(controller.get()).apply {
                layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
                itemAnimator = null
                this.adapter = adapter
            }
            val right = RecyclerView(controller.get()).apply {
                layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
                itemAnimator = null
                this.adapter = adapter
            }
            container.addView(left)
            container.addView(right)
            controller.get().setContentView(container)
            try {
                val toggle = InlineSuggestionToggle("切替")
                val withToggle = results.copy(inlineSuggestionToggle = toggle)
                val awaitingWithToggle = toolbar.copy(inlineSuggestionToggle = toggle)
                adapter.submitContent(withToggle, InlineSuggestionStripState(toggle = toggle))
                left.firstItemAfterFrame()

                adapter.submitContent(
                    awaitingWithToggle,
                    InlineSuggestionStripState(toggle = toggle),
                    coalesceToolbarTransitions = false,
                    keepRowWhileTyping = true,
                )
                left.firstItemAfterFrame()
                assertTrue(adapter.showingRetainedCandidates)
                assertTrue(adapter.suggestions.isEmpty())
                assertEquals(SuggestionAdapter.VIEW_TYPE_INLINE_TOGGLE, adapter.getItemViewType(0))
                assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, adapter.getItemViewType(1))

                // Failure (keepRowWhileTyping = false) clears the retained row cleanly.
                adapter.submitContent(
                    awaitingWithToggle,
                    InlineSuggestionStripState(toggle = toggle),
                    coalesceToolbarTransitions = false,
                    keepRowWhileTyping = false,
                )
                left.firstItemAfterFrame()
                assertFalse(adapter.showingRetainedCandidates)
                assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, adapter.getItemViewType(1))
            } finally {
                left.adapter = null
                right.adapter = null
                adapter.release()
            }
        }
    }

    @Test
    fun retainedRowSurvivesAwaitingShortcutChangesAndSingleSideSplitDetach() {
        val results = CandidateStripContent.Candidates(listOf(candidate("テスト"), candidate("てすと")))
        val toolbarInitial = CandidateStripContent.AwaitingCandidates(
            listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI),
        )
        val toolbarUpdated = CandidateStripContent.AwaitingCandidates(
            listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI, ShortcutType.CLIP_BOARD),
        )

        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val adapter = SuggestionAdapter()
            val container = FrameLayout(controller.get())
            val left = RecyclerView(controller.get()).apply {
                layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
                itemAnimator = null
                this.adapter = adapter
            }
            val right = RecyclerView(controller.get()).apply {
                layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
                itemAnimator = null
                this.adapter = adapter
            }
            container.addView(left)
            container.addView(right)
            controller.get().setContentView(container)
            try {
                val toggle = InlineSuggestionToggle("切替")
                adapter.submitContent(
                    results.copy(inlineSuggestionToggle = toggle),
                    InlineSuggestionStripState(toggle = toggle),
                )
                left.firstItemAfterFrame()

                adapter.submitContent(
                    toolbarInitial.copy(inlineSuggestionToggle = toggle),
                    InlineSuggestionStripState(toggle = toggle),
                    coalesceToolbarTransitions = false,
                    keepRowWhileTyping = true,
                )
                left.firstItemAfterFrame()
                assertTrue(adapter.showingRetainedCandidates)
                assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, adapter.getItemViewType(1))

                // Shortcut items changing while awaiting must NOT flash shortcuts.
                adapter.submitContent(
                    toolbarUpdated.copy(inlineSuggestionToggle = toggle),
                    InlineSuggestionStripState(toggle = toggle),
                    coalesceToolbarTransitions = false,
                    keepRowWhileTyping = true,
                )
                left.firstItemAfterFrame()
                assertTrue(adapter.showingRetainedCandidates)
                assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, adapter.getItemViewType(1))

                // Detaching one split RecyclerView must preserve the retained row on the other visible strip.
                left.adapter = null
                right.firstItemAfterFrame()
                assertTrue(adapter.showingRetainedCandidates)
                assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, adapter.getItemViewType(1))

                // Dropping the inline toggle while retaining yields cleanly instead of showing a stale toggle chip.
                adapter.submitContent(
                    toolbarUpdated,
                    InlineSuggestionStripState(),
                    coalesceToolbarTransitions = false,
                    keepRowWhileTyping = true,
                )
                right.firstItemAfterFrame()
                assertFalse(adapter.showingRetainedCandidates)
                assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, adapter.getItemViewType(0))
                assertEquals(3, adapter.itemCount)

                // Re-enter retained state, then detach the last RecyclerView -> flushes cleanly with zero leaks.
                adapter.submitContent(results, InlineSuggestionStripState())
                right.firstItemAfterFrame()
                adapter.submitContent(
                    toolbarUpdated,
                    InlineSuggestionStripState(),
                    coalesceToolbarTransitions = false,
                    keepRowWhileTyping = true,
                )
                assertTrue(adapter.showingRetainedCandidates)
                right.adapter = null
                assertFalse(adapter.showingRetainedCandidates)
                assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, adapter.getItemViewType(0))
            } finally {
                left.adapter = null
                right.adapter = null
                adapter.release()
            }
        }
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

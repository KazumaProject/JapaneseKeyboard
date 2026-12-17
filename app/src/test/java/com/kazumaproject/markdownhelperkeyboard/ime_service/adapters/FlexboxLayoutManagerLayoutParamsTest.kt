package com.kazumaproject.markdownhelperkeyboard.ime_service.adapters

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.android.flexbox.AlignSelf
import com.kazumaproject.android.flexbox.FlexDirection
import com.kazumaproject.android.flexbox.FlexboxLayoutManager
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.InlineSuggestionToggle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.ArrayDeque
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FlexboxLayoutManagerLayoutParamsTest {

    @Test
    fun generateLayoutParamsConvertsRecyclerViewLayoutParamsPreservingMargins() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = FlexboxLayoutManager(context)
        val source = RecyclerView.LayoutParams(120, 58).apply {
            setMargins(4, 6, 8, 10)
        }

        val converted = manager.generateLayoutParams(source)

        assertTrue(converted is FlexboxLayoutManager.LayoutParams)
        assertEquals(120, converted.width)
        assertEquals(58, converted.height)
        assertEquals(4, converted.leftMargin)
        assertEquals(6, converted.topMargin)
        assertEquals(8, converted.rightMargin)
        assertEquals(10, converted.bottomMargin)
    }

    @Test
    fun generateLayoutParamsConvertsMarginLayoutParamsPreservingMargins() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = FlexboxLayoutManager(context)
        val source = ViewGroup.MarginLayoutParams(90, 44).apply {
            setMargins(1, 2, 3, 4)
        }

        val converted = manager.generateLayoutParams(source)

        assertTrue(converted is FlexboxLayoutManager.LayoutParams)
        assertEquals(90, converted.width)
        assertEquals(44, converted.height)
        assertEquals(1, converted.leftMargin)
        assertEquals(2, converted.topMargin)
        assertEquals(3, converted.rightMargin)
        assertEquals(4, converted.bottomMargin)
    }

    @Test
    fun generateLayoutParamsConvertsPlainViewGroupLayoutParams() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = FlexboxLayoutManager(context)
        val source = ViewGroup.LayoutParams(200, 72)

        val converted = manager.generateLayoutParams(source)

        assertTrue(converted is FlexboxLayoutManager.LayoutParams)
        assertEquals(200, converted.width)
        assertEquals(72, converted.height)
    }

    @Test
    fun generateLayoutParamsCopiesExistingFlexboxLayoutParamsAttributesAndMargins() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = FlexboxLayoutManager(context)
        val source = FlexboxLayoutManager.LayoutParams(140, 64).apply {
            setMargins(5, 7, 9, 11)
            flexGrow = 2.0f
            flexShrink = 0.5f
            alignSelf = AlignSelf.STRETCH
            isWrapBefore = true
        }

        val converted = manager.generateLayoutParams(source) as FlexboxLayoutManager.LayoutParams

        assertEquals(140, converted.width)
        assertEquals(64, converted.height)
        assertEquals(5, converted.leftMargin)
        assertEquals(7, converted.topMargin)
        assertEquals(9, converted.rightMargin)
        assertEquals(11, converted.bottomMargin)
        assertEquals(2.0f, converted.flexGrow, 0.001f)
        assertEquals(0.5f, converted.flexShrink, 0.001f)
        assertEquals(AlignSelf.STRETCH, converted.alignSelf)
        assertTrue(converted.isWrapBefore)
    }

    @Test
    fun switchingFromLinearToFlexboxWhileInlineSuggestionDiffIsPendingDoesNotCrash() {
        val context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        val executor = QueuedExecutor()
        val adapter = SuggestionAdapter(executor)
        val recyclerView = RecyclerView(context).apply {
            itemAnimator = null
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            this.adapter = adapter
        }

        fun layoutRecycler() {
            recyclerView.measure(
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY),
            )
            recyclerView.layout(0, 0, 600, 120)
        }

        val inlineView = View(context).apply {
            layoutParams = ViewGroup.LayoutParams(180, 96)
        }
        val inlineToggle = InlineSuggestionToggle(
            contentDescription = "toggle",
            iconResId = R.drawable.more_horiz_24px,
        )
        adapter.submitContent(
            content = CandidateStripContent.Empty,
            inlineSuggestionState = InlineSuggestionStripState(
                views = listOf(inlineView),
                showInlineSuggestions = true,
                toggle = inlineToggle,
            ),
        )
        executor.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        layoutRecycler()
        assertEquals(2, recyclerView.childCount)
        val initialInlineHolder = recyclerView.findViewHolderForAdapterPosition(1)
        assertNotNull(initialInlineHolder)
        assertEquals(SuggestionAdapter.VIEW_TYPE_INLINE_SUGGESTION, initialInlineHolder!!.itemViewType)

        // Queue a real inline diff. A candidate-only update commits synchronously.
        adapter.submitContent(
            content = CandidateStripContent.Empty,
            inlineSuggestionState = InlineSuggestionStripState(
                views = listOf(View(context)),
                showInlineSuggestions = true,
                toggle = inlineToggle,
            ),
        )
        assertEquals(1, executor.pendingTaskCount)

        // 1) Switch to FlexboxLayoutManager without clearing RecycledViewPool (recycled holders path).
        recyclerView.layoutManager = FlexboxLayoutManager(context).apply {
            flexDirection = FlexDirection.COLUMN
        }
        layoutRecycler()
        assertTrue(recyclerView.childCount > 0)
        for (i in 0 until recyclerView.childCount) {
            assertTrue(recyclerView.getChildAt(i).layoutParams is FlexboxLayoutManager.LayoutParams)
        }
        val recycledInlineHolder = recyclerView.findViewHolderForAdapterPosition(1)
        assertSame(initialInlineHolder, recycledInlineHolder)

        // 2) Switch again and clear RecycledViewPool after replacing layoutManager, matching
        // IMEService.setFloatingSuggestionColumn() (newly created VIEW_TYPE_INLINE_SUGGESTION path).
        recyclerView.layoutManager = FlexboxLayoutManager(context).apply {
            flexDirection = FlexDirection.COLUMN
        }
        recyclerView.recycledViewPool.clear()
        layoutRecycler()
        assertTrue(recyclerView.childCount > 0)
        for (i in 0 until recyclerView.childCount) {
            assertTrue(recyclerView.getChildAt(i).layoutParams is FlexboxLayoutManager.LayoutParams)
        }
        val recreatedInlineHolder = recyclerView.findViewHolderForAdapterPosition(1)
        assertNotNull(recreatedInlineHolder)
        assertEquals(SuggestionAdapter.VIEW_TYPE_INLINE_SUGGESTION, recreatedInlineHolder!!.itemViewType)
        assertNotSame(recycledInlineHolder, recreatedInlineHolder)

        // The pending inline diff must never overwrite these candidates.
        adapter.submitContent(
            content = CandidateStripContent.Candidates(
                candidates = listOf(
                    Candidate(string = "a", type = 1, length = 1u, score = 0),
                    Candidate(string = "A", type = 1, length = 1u, score = 0),
                )
            ),
            inlineSuggestionState = InlineSuggestionStripState(),
        )
        assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, adapter.getItemViewType(1))
        executor.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        layoutRecycler()
        assertEquals(2, adapter.itemCount)
        assertEquals(2, recyclerView.childCount)
        for (i in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(i)
            assertTrue(child.layoutParams is FlexboxLayoutManager.LayoutParams)
            assertEquals(
                SuggestionAdapter.VIEW_TYPE_SUGGESTION,
                recyclerView.getChildViewHolder(child).itemViewType,
            )
        }

        adapter.release()
        shadowOf(Looper.getMainLooper()).idle()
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

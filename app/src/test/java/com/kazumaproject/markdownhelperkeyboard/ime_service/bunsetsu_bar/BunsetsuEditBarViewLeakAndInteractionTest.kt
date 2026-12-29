package com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.view.allViews
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.android.flexbox.FlexboxLayout
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuEditBarConfig
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BunsetsuEditBarViewLeakAndInteractionTest {

    private fun createBar(): BunsetsuEditBarView {
        val baseContext: Context = ApplicationProvider.getApplicationContext()
        val themed = ContextThemeWrapper(baseContext, R.style.Theme_MarkdownKeyboard)
        return BunsetsuEditBarView(themed)
    }

    private fun sampleItems(): List<BunsetsuBandItem> = listOf(
        BunsetsuBandItem("ここでは", "ここでは"),
        BunsetsuBandItem("着物を", "きものを", uncertain = true),
        BunsetsuBandItem("脱ぐ", "ぬぐ"),
    )

    @Test
    fun segmentTapBoundaryTapJoinUndoAndConfirmDispatchProperly() {
        val bar = createBar()
        var tappedSegment = -1
        var joinedRight = -1
        var undoCalled = false
        var confirmCalled = false
        bar.listener = object : BunsetsuEditBarView.Listener {
            override fun onSegmentTapped(segmentIndex: Int) { tappedSegment = segmentIndex }
            override fun onBoundaryTapJoin(rightSegmentIndex: Int) { joinedRight = rightSegmentIndex }
            override fun onBoundaryEditCommitted(outcome: BoundaryEditOutcome) = Unit
            override fun onUndoJoinClicked() { undoCalled = true }
            override fun onConfirmClicked() { confirmCalled = true }
        }
        bar.render(
            items = sampleItems(),
            focusedIndex = 1,
            undoSegmentIndex = 0,
            maxLines = 1,
            highlightUncertain = true,
            undoRemainingMs = 4_000L,
            tapToSplit = false,
        )
        assertTrue(bar.hasPendingUndoTimer())
        assertEquals(View.VISIBLE, bar.findViewById<View>(R.id.bunsetsu_bar_split_button).visibility)

        val seg1 = bar.allViews.first {
            it.isClickable && it.contentDescription?.toString()?.contains("着物を") == true
        }
        assertTrue(seg1.performClick())
        assertEquals(1, tappedSegment)

        val undoBadge = bar.allViews.first { it.contentDescription == bar.context.getString(R.string.bunsetsu_edit_bar_undo_cd) }
        assertTrue(undoBadge.performClick())
        assertTrue(undoCalled)
        assertFalse(bar.hasPendingUndoTimer())

        val confirmBtn = bar.findViewById<ImageButton>(R.id.bunsetsu_bar_confirm_button)
        assertTrue(confirmBtn.performClick())
        assertTrue(confirmCalled)

        val boundary = bar.allViews.first { it.contentDescription?.toString()?.contains("境界を結合") == true || it.contentDescription?.toString()?.contains("Join or drag boundary") == true }
        val now = SystemClock.uptimeMillis()
        boundary.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10f, 10f, 0))
        boundary.dispatchTouchEvent(MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, 10f, 10f, 0))
        assertEquals(1, joinedRight)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tapToSplitUsesReadingBoundariesAndKeepsSelectionAvailableInBothDisplays() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_MarkdownKeyboard)
            val bar = BunsetsuEditBarView(activity)
            activity.setContentView(bar)
            val items = listOf(BunsetsuBandItem("学校", "がっこう"), BunsetsuBandItem("へ", "へ"))
            val splitButton = bar.findViewById<View>(R.id.bunsetsu_bar_split_button)
            val selections = mutableListOf<Int>()
            val edits = mutableListOf<BoundaryEditOutcome>()
            bar.listener = object : BunsetsuEditBarView.Listener {
                override fun onSegmentTapped(segmentIndex: Int) { selections += segmentIndex }
                override fun onBoundaryEditCommitted(outcome: BoundaryEditOutcome) { edits += outcome }
                override fun onBoundaryTapJoin(rightSegmentIndex: Int) = Unit
                override fun onUndoJoinClicked() = Unit
                override fun onConfirmClicked() = Unit
            }
            fun segment(index: Int): View {
                bar.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                bar.layout(0, 0, 1080, bar.measuredHeight)
                val item = items[index]
                val description = bar.context.getString(
                    R.string.bunsetsu_edit_bar_segment_cd, item.displayText, item.reading,
                )
                return bar.allViews.single { it.contentDescription == description }
            }
            fun View.tapAt(x: Float) {
                val start = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(start, start, action, x, height / 2f, 0)
                    try { dispatchTouchEvent(event) } finally { event.recycle() }
                }
                shadowOf(Looper.getMainLooper()).idle()
            }

            bar.render(items, focusedIndex = 0, undoSegmentIndex = -1)
            assertEquals(View.GONE, splitButton.visibility)
            val school = segment(0)
            val label = school.allViews.filterIsInstance<TextView>().single()
            assertEquals("がっこう", label.text.toString())
            for (offset in 1..3) {
                school.tapAt(label.left + label.layout.getPrimaryHorizontal(offset))
                assertEquals(
                    listOf(
                        ResegmentClause.Forced("がっこう".take(offset)),
                        ResegmentClause.Forced("がっこう".drop(offset)),
                        ResegmentClause.Keep("へ", "へ"),
                    ),
                    edits.single().clauses,
                )
                edits.clear()
            }
            assertTrue(selections.isEmpty())
            school.tapAt(1f)
            school.tapAt(school.width - 1f)
            assertTrue(school.performClick())
            segment(1).apply { tapAt(width / 2f) }
            assertEquals(listOf(0, 0, 0, 1), selections)
            assertTrue(edits.isEmpty())

            bar.render(items, 0, -1, showHiragana = false)
            assertEquals(View.GONE, splitButton.visibility)
            val annotated = segment(0)
            val labels = annotated.allViews.filterIsInstance<TextView>().map { it.text.toString() }.toList()
            assertTrue(labels.containsAll(listOf("学校", "がっこう")))
            annotated.tapAt(annotated.width / 2f)
            assertEquals(ResegmentClause.Forced("がっ"), edits.single().clauses.first())

            bar.render(items, 0, -1, showHiragana = false, tapToSplit = false)
            assertEquals(View.VISIBLE, splitButton.visibility)
            segment(0).apply { tapAt(width / 2f) }
            assertEquals(0, selections.last())
            assertEquals(1, edits.size)
        }
    }

    @Test
    fun resizingUnchangedSegmentsUpdatesReadingsAndRuby() {
        val bar = createBar()
        val items = listOf(BunsetsuBandItem("学校", "がっこう"))
        fun assertSize(text: String, sp: Float) {
            val label = bar.allViews.filterIsInstance<TextView>().single { it.text.toString() == text }
            val px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, bar.resources.displayMetrics)
            assertEquals(px, label.textSize, 0.01f)
        }

        bar.render(items, 0, -1, textSizeSp = 12)
        assertSize("がっこう", 12f)
        bar.render(items, 0, -1, textSizeSp = 24)
        assertSize("がっこう", 24f)
        bar.render(items, 0, -1, showHiragana = false)
        assertSize("学校", 14f)
        assertSize("がっこう", 9f)
        bar.render(items, 0, -1, showHiragana = false, textSizeSp = 24)
        assertSize("学校", 21f)
        assertSize("がっこう", 13.5f)
    }

    @Test
    @Config(qualifiers = "night")
    fun themeChangesKeepOnlyReadingsVisibleAndUsePanelColorsForEachSegment() {
        val bar = createBar()
        val items = sampleItems()
        val readingSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, bar.resources.displayMetrics)
        bar.render(items, focusedIndex = items.lastIndex, undoSegmentIndex = -1)
        val light = requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.CUPERTINO_LIGHT)).palette
        val custom = CandidatePanelColors(
            background = Color.WHITE, candidate = Color.BLACK, text = Color.WHITE,
            pressed = Color.DKGRAY, selection = Color.CYAN, selectionText = Color.BLACK, icon = Color.BLACK,
        )
        for (panel in listOf(CandidatePanelColors.resolve(bar.context, skin = light), custom)) {
            bar.applyThemeColors(panel)
            for (id in listOf(R.id.bunsetsu_bar_register_word_button, R.id.bunsetsu_bar_split_button)) {
                val button = bar.findViewById<ImageButton>(id)
                assertEquals(panel.text, button.imageTintList!!.defaultColor)
                assertEquals(panel.candidate, (button.background as GradientDrawable).color!!.defaultColor)
            }
            for ((index, item) in items.withIndex()) {
                val description = bar.context.getString(
                    R.string.bunsetsu_edit_bar_segment_cd, item.displayText, item.reading,
                )
                val segment = bar.allViews.single { it.contentDescription?.toString() == description }
                val label = segment.allViews.filterIsInstance<TextView>().single()
                assertEquals(item.reading, label.text.toString())
                assertEquals(readingSize, label.textSize, 0.01f)
                if (index == items.lastIndex) {
                    assertEquals(panel.selectionText, label.currentTextColor)
                    assertEquals(panel.selection, (segment.background as GradientDrawable).color!!.defaultColor)
                } else {
                    assertEquals(panel.text, label.currentTextColor)
                }
            }
        }
    }

    @Test
    fun dragPopupDismissesAndReleaseClearsTimersListenersAndChildren() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_MarkdownKeyboard)
            val bar = BunsetsuEditBarView(activity)
            var committed: BoundaryEditOutcome? = null
            bar.listener = object : BunsetsuEditBarView.Listener {
                override fun popupAnchor(): View = activity.window.decorView
                override fun onSegmentTapped(segmentIndex: Int) = Unit
                override fun onBoundaryTapJoin(rightSegmentIndex: Int) = Unit
                override fun onBoundaryEditCommitted(outcome: BoundaryEditOutcome) { committed = outcome }
                override fun onUndoJoinClicked() = Unit
                override fun onConfirmClicked() = Unit
            }
            val parent = FrameLayout(activity)
            parent.addView(bar, ViewGroup.LayoutParams(1080, ViewGroup.LayoutParams.WRAP_CONTENT))
            activity.setContentView(parent)
            bar.render(
                items = sampleItems(),
                focusedIndex = 1,
                undoSegmentIndex = 0,
                maxLines = 1,
                highlightUncertain = true,
                undoRemainingMs = 4_000L,
                textSizeSp = 24,
            )
            bar.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            bar.layout(0, 0, 1080, bar.measuredHeight)

            val boundary = bar.allViews.first {
                it.contentDescription?.toString()?.contains("境界を結合") == true ||
                    it.contentDescription?.toString()?.contains("Join or drag boundary") == true
            }
            val now = SystemClock.uptimeMillis()
            // Drag left -> shows popup, then cancel -> must dismiss popup without committing.
            boundary.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 200f, 10f, 0))
            boundary.dispatchTouchEvent(MotionEvent.obtain(now, now + 30, MotionEvent.ACTION_MOVE, 120f, 10f, 0))
            assertTrue(bar.isDragPopupShowing())
            boundary.dispatchTouchEvent(MotionEvent.obtain(now, now + 60, MotionEvent.ACTION_CANCEL, 120f, 10f, 0))
            assertFalse(bar.isDragPopupShowing())
            assertNull(committed)

            // Drag by two enlarged kana. The old fixed step would move three instead.
            val delta = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 24f, bar.resources.displayMetrics) * 2
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
                val x = if (action == MotionEvent.ACTION_DOWN) delta else 0f
                val event = MotionEvent.obtain(now, now + 80, action, x, 10f, 0)
                try { boundary.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            assertEquals(ResegmentClause.Forced("ここ"), committed?.clauses?.first())
            assertFalse(bar.isDragPopupShowing())

            // Visibility GONE cancels undo timer and dismisses popup.
            bar.visibility = View.GONE
            assertFalse(bar.hasPendingUndoTimer())
            assertFalse(bar.isDragPopupShowing())

            // Re-render, detach from parent -> must cancel undo timer and dismiss popup cleanly.
            bar.visibility = View.VISIBLE
            bar.render(
                items = sampleItems(),
                focusedIndex = 1,
                undoSegmentIndex = 0,
                maxLines = 1,
                highlightUncertain = true,
                undoRemainingMs = 4_000L,
            )
            assertTrue(bar.hasPendingUndoTimer())
            parent.removeView(bar)
            assertFalse(bar.hasPendingUndoTimer())
            assertFalse(bar.isDragPopupShowing())

            // Release clears listener, timers, and child views safely.
            bar.release()
            assertNull(bar.listener)
            assertFalse(bar.hasPendingUndoTimer())
            assertFalse(bar.isDragPopupShowing())
            assertEquals(0, bar.findViewById<ViewGroup>(R.id.bunsetsu_bar_band_single).childCount)
            assertFalse(bar.findViewById<View>(R.id.bunsetsu_bar_confirm_button).hasOnClickListeners())
            assertFalse(bar.findViewById<View>(R.id.bunsetsu_bar_register_word_button).hasOnClickListeners())
        }
    }

    @Test
    fun registerWordButtonVisibilityAndDispatchAndRelease() {
        val bar = createBar()
        var registeredIndex = -1
        bar.listener = object : BunsetsuEditBarView.Listener {
            override fun onSegmentTapped(segmentIndex: Int) = Unit
            override fun onBoundaryTapJoin(rightSegmentIndex: Int) = Unit
            override fun onBoundaryEditCommitted(outcome: BoundaryEditOutcome) = Unit
            override fun onUndoJoinClicked() = Unit
            override fun onConfirmClicked() = Unit
            override fun onRegisterWordClicked(segmentIndex: Int) {
                registeredIndex = segmentIndex
            }
        }
        val registerBtn = bar.findViewById<ImageButton>(R.id.bunsetsu_bar_register_word_button)

        // Unfocused -> hidden.
        bar.render(
            items = sampleItems(),
            focusedIndex = -1,
            undoSegmentIndex = -1,
            maxLines = 1,
            highlightUncertain = true,
            undoRemainingMs = 0L,
            allowWordRegister = true,
        )
        assertEquals(View.GONE, registerBtn.visibility)

        // Focused + allowed -> visible and dispatches focused segment index.
        bar.render(
            items = sampleItems(),
            focusedIndex = 1,
            undoSegmentIndex = -1,
            maxLines = 1,
            highlightUncertain = true,
            undoRemainingMs = 0L,
            allowWordRegister = true,
        )
        assertEquals(View.VISIBLE, registerBtn.visibility)
        assertTrue(registerBtn.performClick())
        assertEquals(1, registeredIndex)

        // Focused + disallowed -> hidden.
        bar.render(
            items = sampleItems(),
            focusedIndex = 1,
            undoSegmentIndex = -1,
            maxLines = 1,
            highlightUncertain = true,
            undoRemainingMs = 0L,
            allowWordRegister = false,
        )
        assertEquals(View.GONE, registerBtn.visibility)

        // Focused + blank reading -> hidden.
        bar.render(
            items = listOf(BunsetsuBandItem(" ", "   ")),
            focusedIndex = 0,
            undoSegmentIndex = -1,
            maxLines = 1,
            highlightUncertain = true,
            undoRemainingMs = 0L,
            allowWordRegister = true,
        )
        assertEquals(View.GONE, registerBtn.visibility)

        // Release clears click listener.
        assertTrue(registerBtn.hasOnClickListeners())
        bar.release()
        assertFalse(registerBtn.hasOnClickListeners())
    }

    @Test
    fun imeServiceTeardownAndStopSplitReleaseBunsetsuEditBarViews() {
        val candidates = listOf(
            File("app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
            File("../app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
            File("src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
        )
        val source = candidates.first { it.exists() }.readText()
        assertTrue(source.contains("releaseBunsetsuEditBarViews(main, floating)"))
        assertTrue(source.contains("it.binding.bunsetsuEditBarContainer?.findViewById<BunsetsuEditBarView>(R.id.bunsetsu_edit_bar)?.release()"))
        assertTrue(source.contains("hideBunsetsuEditBarPopupsAndTimers()"))
        assertTrue(source.contains("releaseBunsetsuEditBarViews()"))
        assertTrue(source.contains("val needBunsetsuForEditBar = shouldCollectBunsetsuForEditBar()"))
        assertTrue(source.contains("bunsetsuSeparation = (bunsetsuSeparation == true) || needBunsetsuForEditBar"))
        assertTrue(source.contains("attachCandidateSegments || needBunsetsuForEditBar"))
        assertTrue(source.contains("bunsetsuEditBarLoadedCandidatesReading != focusedSegment.reading"))
        assertTrue(source.contains("override fun onUndoJoinClicked()"))
        assertTrue(source.contains("override fun onRegisterWordClicked("))
        assertTrue(source.contains("openBunsetsuInlineWordRegister("))
        assertTrue(source.contains("canRegisterBunsetsuSegmentWord()"))
        assertTrue(source.contains("allowWordRegister = canRegisterBunsetsuSegmentWord()"))
    }

    @Test
    fun wrappedTwoLineModePairsBoundaryHandlesWithFollowingSegment() {
        val bar = createBar()
        bar.render(
            items = listOf(
                BunsetsuBandItem("ここでは", "ここでは"),
                BunsetsuBandItem("着物を", "きものを", uncertain = true),
                BunsetsuBandItem("脱ぐ", "ぬぐ"),
                BunsetsuBandItem("ことに", "ことに"),
                BunsetsuBandItem("した", "した"),
            ),
            focusedIndex = -1,
            undoSegmentIndex = -1,
            maxLines = 2,
            highlightUncertain = true,
            undoRemainingMs = 0L,
        )
        val wrapBand = bar.findViewById<ViewGroup>(R.id.bunsetsu_bar_band_wrap)
        assertEquals(5, wrapBand.childCount)
        for (i in 1 until wrapBand.childCount) {
            val child = wrapBand.getChildAt(i) as ViewGroup
            assertEquals(2, child.childCount)
        }
        bar.release()
        assertEquals(0, wrapBand.childCount)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun twoRowViewportFitsEnlargedRubyOnFirstMeasureAndAfterResize() {
        val bar = createBar()
        val items = List(5) { BunsetsuBandItem("学校", "がっこう") }
        val band = bar.findViewById<FlexboxLayout>(R.id.bunsetsu_bar_band_wrap)
        val viewport = bar.findViewById<View>(R.id.bunsetsu_bar_wrap_scroll)
        val width = (190 * bar.resources.displayMetrics.density).toInt()
        for (size in listOf(24, 12, 24)) {
            val config = BunsetsuEditBarConfig(maxLines = 2, showHiragana = false, textSizeSp = size)
            bar.render(items, -1, -1, maxLines = 2, showHiragana = false, textSizeSp = size)
            bar.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val lines = band.flexLines
            assertTrue(lines.size > 2)
            assertEquals(lines[0].crossSize + lines[1].crossSize, viewport.measuredHeight)
            val budget = BunsetsuEditBarView.maxHeightPx(bar.context, config)
            val labelHeights = bar.allViews.filterIsInstance<TextView>().map { it.measuredHeight }.toList()
            assertTrue("size=$size, height=${bar.measuredHeight}, budget=$budget, labels=$labelHeights", bar.measuredHeight <= budget)
        }
    }
}

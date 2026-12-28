package com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import androidx.core.view.allViews
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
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
        )
        assertTrue(bar.hasPendingUndoTimer())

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
    fun dragPopupDismissesAndReleaseClearsTimersListenersAndChildren() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_MarkdownKeyboard)
            val bar = BunsetsuEditBarView(activity)
            var committed: BoundaryEditOutcome? = null
            bar.listener = object : BunsetsuEditBarView.Listener {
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
        assertTrue(bar.hasPendingWrapResize())
        bar.release()
        assertFalse(bar.hasPendingWrapResize())
    }
}

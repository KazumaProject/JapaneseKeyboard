package com.kazumaproject.markdownhelperkeyboard.short_cut

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.DragEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import androidx.viewpager2.widget.ViewPager2
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType.*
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
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShortcutMenuViewTest {
    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_MarkdownKeyboard,
    )
    private val main = shadowOf(Looper.getMainLooper())
    private val longStrip = listOf(SETTINGS, COPY, PASTE, EMOJI, TEMPLATE, TEXT_MACRO, DATE_PICKER)
    private lateinit var draft: ShortcutMenuOrder
    private var saved: List<ShortcutType>? = null
    private var action: ShortcutType? = null
    private var closed = false

    private fun menu(
        items: List<ShortcutType> = listOf(SETTINGS, COPY),
        direction: Int = View.LAYOUT_DIRECTION_LTR,
        edit: Boolean = true,
    ): ShortcutMenuView {
        draft = ShortcutMenuOrder(items, false, false, false)
        val panel = ShortcutMenuView(
            context, draft, emptySet(), CandidatePanelColors.resolve(context), context.dpToPx(360),
            onAction = { action = it }, onSave = { saved = it }, onClose = { closed = true },
        )
        panel.layoutDirection = direction
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setContentView(panel, ViewGroup.LayoutParams(context.dpToPx(360), context.dpToPx(300)))
        main.idleFor(32, TimeUnit.MILLISECONDS)
        if (edit) panel.tap(R.string.shortcut_menu_edit)
        return panel
    }

    private fun ShortcutMenuView.tap(resource: Int) {
        val button = descendants.first { it.contentDescription == context.getString(resource) && it.isShown }
        assertTrue(button.performClick())
        main.idleFor(32, TimeUnit.MILLISECONDS)
    }

    private val ShortcutMenuView.scroller get() = descendants.filterIsInstance<HorizontalScrollView>().single()

    private fun ShortcutMenuView.tool(type: ShortcutType) =
        descendants.single { it.isShown && it.contentDescription == type.menuLabel(context) }

    private fun ShortcutMenuView.boundsOf(view: View) = Rect().also {
        view.getDrawingRect(it)
        offsetDescendantRectToMyCoords(view, it)
    }

    private fun ShortcutMenuView.drag(
        type: ShortcutType,
        x: Float,
        y: Float = getChildAt(0).height / 2f,
        cancel: Boolean = false,
        hold: ((Float, Float) -> Unit) -> Unit = {},
    ) {
        val drag = ShortcutMenuView.Drag(type, inStrip = type in draft.visible)
        fun dispatch(action: Int, atX: Float = x, atY: Float = y) {
            val event = ReflectionHelpers.callConstructor(DragEvent::class.java)
            ReflectionHelpers.setField(event, "mAction", action)
            ReflectionHelpers.setField(event, "mLocalState", drag)
            ReflectionHelpers.setField(event, "mX", atX)
            ReflectionHelpers.setField(event, "mY", atY)
            assertTrue(dispatchDragEvent(event))
        }
        dispatch(DragEvent.ACTION_DRAG_STARTED)
        dispatch(DragEvent.ACTION_DRAG_LOCATION)
        hold { newX, newY -> dispatch(DragEvent.ACTION_DRAG_LOCATION, newX, newY) }
        if (!cancel) dispatch(DragEvent.ACTION_DROP)
        dispatch(DragEvent.ACTION_DRAG_ENDED)
        main.idleFor(300, TimeUnit.MILLISECONDS)
    }

    @Test fun holdingDragAtRightEdgeKeepsScrollingWithoutMoreMotionEvents() {
        val panel = menu(longStrip)
        val scroll = panel.scroller
        panel.drag(SETTINGS, scroll.right - 1f) {
            val initial = scroll.scrollX
            main.idleFor(1, TimeUnit.SECONDS)
            assertTrue(scroll.scrollX > initial)
        }
        panel.tap(R.string.shortcut_menu_save)
        assertEquals(longStrip.drop(1) + SETTINGS, saved)
    }

    @Test fun movingFromStoppedStripEdgeToGridEdgeRestartsScrolling() {
        val panel = menu(longStrip)
        val strip = panel.scroller
        val grid = panel.descendants.filterIsInstance<ScrollView>().single()
        panel.drag(SETTINGS, strip.right - 1f, cancel = true) { move ->
            main.idleFor(1, TimeUnit.SECONDS)
            assertFalse(strip.canScrollHorizontally(1))
            assertTrue(grid.canScrollVertically(1))
            move(grid.right - 10f, grid.bottom - 1f)
            main.idleFor(1, TimeUnit.SECONDS)
            assertTrue(grid.scrollY > 0)
        }
        assertEquals(longStrip, draft.visible)
    }

    @Test fun droppingNewToolAtRightmostEdgeAppendsAfterLastShortcut() {
        val panel = menu(longStrip)
        val scroll = panel.scroller
        scroll.scrollTo(scroll.getChildAt(0).width, 0)
        panel.drag(CLIP_BOARD, scroll.right - 1f)
        assertFalse(CLIP_BOARD in draft.grid)
        panel.tap(R.string.shortcut_menu_save)
        assertEquals(longStrip + CLIP_BOARD, saved)
    }

    @Test fun rtlDragUsesTheShortcutUnderThePointer() {
        val panel = menu(longStrip.take(4), View.LAYOUT_DIRECTION_RTL)
        panel.drag(SETTINGS, panel.boundsOf(panel.tool(COPY)).exactCenterX())
        panel.tap(R.string.shortcut_menu_save)
        assertEquals(listOf(COPY, SETTINGS, PASTE, EMOJI), saved)
    }

    @Test fun previewOpensGapBeforeDropAndCancellationRestoresTheNextDrag() {
        val panel = menu()
        val source = panel.tool(SETTINGS)
        val neighbor = panel.tool(COPY)
        val x = panel.boundsOf(neighbor).exactCenterX()
        panel.drag(SETTINGS, x, cancel = true) {
            main.idleFor(300, TimeUnit.MILLISECONDS)
            assertEquals(View.INVISIBLE, source.visibility)
            assertTrue(neighbor.translationX < 0f)
            assertEquals(listOf(SETTINGS, COPY), draft.visible)
        }
        assertEquals(listOf(SETTINGS, COPY), draft.visible)
        assertTrue(panel.tool(SETTINGS).isShown)
        assertEquals(0f, panel.tool(COPY).translationX, 0.01f)
        panel.drag(SETTINGS, x)
        assertEquals(listOf(COPY, SETTINGS), draft.visible)
        assertNull(saved)
        panel.tap(android.R.string.cancel)
        assertTrue(closed)
        assertNull(saved)
    }

    @Test fun gridAcceptsReorderingAndToolsReturnedFromTheToolbar() {
        val panel = menu()
        val first = panel.boundsOf(panel.tool(CLIP_BOARD))
        val x = first.left + first.width() / 4f
        panel.drag(EMOJI, x, first.exactCenterY())
        assertEquals(listOf(EMOJI, CLIP_BOARD), draft.grid.take(2))
        panel.drag(COPY, x, first.exactCenterY())
        assertEquals(listOf(COPY, EMOJI, CLIP_BOARD), draft.grid.take(3))
        assertNull(saved)
        panel.tap(R.string.shortcut_menu_save)
        assertEquals(listOf(SETTINGS), saved)
    }

    @Test fun draggingDownReachesLastGridRowAndCancellingDoesNotUnpin() {
        val panel = menu()
        val scroll = panel.descendants.filterIsInstance<ScrollView>().single()
        val original = draft.grid
        panel.drag(COPY, scroll.right - 10f, scroll.bottom - 1f, cancel = true) {
            // Allow the full grid to pass, including the extra row for the incoming tool.
            main.idleFor(4, TimeUnit.SECONDS)
            assertTrue(scroll.scrollY > 0)
            assertFalse(scroll.canScrollVertically(1))
        }
        assertEquals(original, draft.grid)
        assertEquals(listOf(SETTINGS, COPY), draft.visible)
    }

    @Test fun pageNavigationKeepsThePencilAndDoesNotMoveTools() {
        val panel = menu(edit = false)
        val pager = panel.descendants.filterIsInstance<ViewPager2>().single()
        val original = draft.grid
        val count = requireNotNull(pager.adapter).itemCount
        assertTrue(count > 1)
        pager.setCurrentItem(count - 1, false)
        main.idleFor(50, TimeUnit.MILLISECONDS)
        assertTrue(panel.tool(original.last()).isShown)
        panel.tap(R.string.shortcut_menu_edit)
        assertEquals(original, draft.grid)
        assertTrue(panel.tool(original.first()).isLongClickable)
        assertNull(action)
    }

    @Test fun normalMenuRunsToolsAndNeedsThePencilToStartEditing() {
        val panel = menu(edit = false)
        assertFalse(panel.tool(SETTINGS).isLongClickable)
        val tile = panel.tool(EMOJI)
        assertFalse(tile.isLongClickable)
        tile.performClick()
        assertEquals(EMOJI, action)
        assertNull(saved)
    }

    @Test fun simpleTapsInEditModeDoNotLaunchOrMoveTools() {
        val panel = menu()
        val grid = draft.grid
        panel.tool(SETTINGS).performClick()
        panel.tool(EMOJI).performClick()
        assertNull(action)
        assertEquals(grid, draft.grid)
        panel.tap(R.string.shortcut_menu_save)
        assertEquals(listOf(SETTINGS, COPY), saved)
    }
}

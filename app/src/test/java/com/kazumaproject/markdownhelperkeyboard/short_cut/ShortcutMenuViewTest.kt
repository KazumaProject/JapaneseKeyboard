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
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import org.junit.Assert.assertEquals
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
    private var saved: List<ShortcutType>? = null
    private var action: ShortcutType? = null
    private var closed = false

    private fun menu(items: List<ShortcutType> = listOf(ShortcutType.SETTINGS)) = ShortcutMenuView(
        context,
        ShortcutMenuOrder(items, false, false, false),
        emptySet(), CandidatePanelColors.resolve(context), context.dpToPx(360),
        onAction = { action = it }, onSave = { saved = it }, onClose = { closed = true },
    )

    private fun ShortcutMenuView.tap(resource: Int, vararg args: String) {
        val label = context.getString(resource, *args)
        val view: View = descendants.first { it.contentDescription == label && it.isClickable }
        assertTrue(view.performClick())
    }

    private val longStrip = listOf(
        ShortcutType.SETTINGS, ShortcutType.COPY, ShortcutType.PASTE, ShortcutType.EMOJI,
        ShortcutType.TEMPLATE, ShortcutType.TEXT_MACRO, ShortcutType.DATE_PICKER,
    )

    private fun editingMenu(items: List<ShortcutType>, direction: Int = View.LAYOUT_DIRECTION_LTR) =
        menu(items).apply {
            layoutDirection = direction
            tap(R.string.shortcut_menu_edit)
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            activity.setContentView(this, ViewGroup.LayoutParams(context.dpToPx(360), context.dpToPx(300)))
            shadowOf(Looper.getMainLooper()).idle()
        }

    private val ShortcutMenuView.scroller get() = descendants.filterIsInstance<HorizontalScrollView>().single()

    private fun ShortcutMenuView.dragTo(drag: ShortcutMenuView.Drag, x: Float, hold: () -> Unit = {}) {
        fun dispatch(action: Int) {
            val event = ReflectionHelpers.callConstructor(DragEvent::class.java)
            ReflectionHelpers.setField(event, "mAction", action)
            ReflectionHelpers.setField(event, "mLocalState", drag)
            ReflectionHelpers.setField(event, "mX", x)
            ReflectionHelpers.setField(event, "mY", getChildAt(0).height / 2f)
            assertTrue(dispatchDragEvent(event))
        }
        dispatch(DragEvent.ACTION_DRAG_STARTED)
        dispatch(DragEvent.ACTION_DRAG_LOCATION)
        hold()
        dispatch(DragEvent.ACTION_DROP)
        dispatch(DragEvent.ACTION_DRAG_ENDED)
        tap(R.string.shortcut_menu_save)
    }

    @Test fun holdingDragAtRightEdgeKeepsScrollingWithoutMoreMotionEvents() {
        val panel = editingMenu(longStrip)
        val scroll = panel.scroller
        panel.dragTo(ShortcutMenuView.Drag(longStrip.first(), inStrip = true), scroll.right - 1f) {
            val initial = scroll.scrollX
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
            assertTrue(scroll.scrollX > initial)
        }
        assertEquals(longStrip.drop(1) + longStrip.first(), saved)
    }

    @Test fun droppingNewToolAtRightmostEdgeAppendsAfterLastShortcut() {
        val panel = editingMenu(longStrip)
        val scroll = panel.scroller
        scroll.scrollTo(scroll.getChildAt(0).width, 0)
        panel.dragTo(ShortcutMenuView.Drag(ShortcutType.CLIP_BOARD, inStrip = false), scroll.right - 1f)
        assertEquals(longStrip + ShortcutType.CLIP_BOARD, saved)
    }

    @Test fun rtlDragUsesTheShortcutUnderThePointer() {
        val items = longStrip.take(4)
        val panel = editingMenu(items, View.LAYOUT_DIRECTION_RTL)
        val target = (panel.scroller.getChildAt(0) as ViewGroup).getChildAt(1)
        val bounds = Rect()
        target.getDrawingRect(bounds)
        panel.offsetDescendantRectToMyCoords(target, bounds)
        panel.dragTo(ShortcutMenuView.Drag(items.first(), inStrip = true), bounds.exactCenterX())
        assertEquals(listOf(ShortcutType.COPY, ShortcutType.SETTINGS, ShortcutType.PASTE, ShortcutType.EMOJI), saved)
    }

    @Test fun unregisteredToolCanRunWithoutChangingToolbar() {
        val panel = menu()
        val target = panel.descendants.single { it.contentDescription == ShortcutType.EMOJI.menuLabel(context) }
        target.performClick()
        assertEquals(ShortcutType.EMOJI, action)
        assertNull(saved)
    }

    @Test fun editDoesNotLaunchToolsAndCanBeCancelledOrConfirmed() {
        for (cancel in listOf(true, false)) {
            val panel = menu()
            panel.tap(R.string.shortcut_menu_edit)
            panel.tap(R.string.shortcut_toolbar_add_content_description, ShortcutType.EMOJI.menuLabel(context))
            assertNull(saved)
            assertNull(action)
            if (cancel) {
                panel.tap(android.R.string.cancel)
                assertTrue(closed)
                assertNull(saved)
            } else {
                panel.tap(R.string.shortcut_menu_save)
                assertEquals(listOf(ShortcutType.EMOJI, ShortcutType.SETTINGS), saved)
            }
        }
    }
}

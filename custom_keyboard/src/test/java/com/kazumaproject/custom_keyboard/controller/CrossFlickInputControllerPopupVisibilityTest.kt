package com.kazumaproject.custom_keyboard.controller

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.key_window.KeyWindowLayout
import com.kazumaproject.core.ui.skin.PopupDirection
import com.kazumaproject.core.ui.skin.SkinGuidePopup
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.KeyAction
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrossFlickInputControllerPopupVisibilityTest {
    @Test fun returningFromAnEmptyDirectionRestoresThePreviousPopup() = fixture { button, controller, _ ->
        touch(button, MotionEvent.ACTION_DOWN)
        assertTrue(controller.popup().isAttachedToWindow)
        touch(button, MotionEvent.ACTION_MOVE, 220f)
        touch(button, MotionEvent.ACTION_MOVE)
        assertTrue("Returning to TAP must reattach its popup", controller.popup().isAttachedToWindow)
    }

    @Test fun edgeFlickAndLongPressStayInsideTheOverlayHost() = fixture { button, controller, host ->
        button.layout(0, 0, 100, 60)
        touch(button, MotionEvent.ACTION_DOWN)
        touch(button, MotionEvent.ACTION_MOVE, 50f, -100f)
        val directional = controller.popup()
        assertTrue("Top-edge flick must not be clipped", directional.top >= 0)
        touch(button, MotionEvent.ACTION_UP)
        touch(button, MotionEvent.ACTION_DOWN)
        shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
        val grid = field(controller, "gridPopupView") as View
        assertTrue(grid.isAttachedToWindow)
        assertTrue("Long-press grid must fit at the left edge", grid.left >= 0)
        assertTrue("Long-press grid must fit at the top edge", grid.top >= 0)
        assertTrue(grid.right <= host.width && grid.bottom <= host.height)
    }

    @Test fun rotatedFeverPopupKeepsItsRimInsideTheHost() = fixture { button, controller, host ->
        button.layout(0, 0, 100, 60)
        button.rotation = 30f
        touch(button, MotionEvent.ACTION_DOWN)
        val popup = controller.popup()
        assertEquals(30f, popup.rotation, 0f)
        val bounds = android.graphics.RectF(0f, 0f, popup.width.toFloat(), popup.height.toFloat())
        popup.matrix.mapRect(bounds)
        bounds.offset(popup.left.toFloat(), popup.top.toFloat())
        // Integer layout coordinates may round a transformed edge by less than one pixel.
        assertTrue(bounds.left >= -1f && bounds.top >= -1f)
        assertTrue(bounds.right <= host.width + 1f && bounds.bottom <= host.height + 1f)
    }

    @Test fun repeatedHoldsRebuildVisibleCellsAndRestoreTheKeyLabel() = fixture { button, controller, _ ->
        repeat(3) {
            touch(button, MotionEvent.ACTION_DOWN)
            shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
            val grid = field(controller, "gridPopupView") as android.view.ViewGroup
            assertTrue(grid.isAttachedToWindow)
            val cells = grid.getChildAt(0) as android.view.ViewGroup
            assertTrue((0 until cells.childCount).map(cells::getChildAt).any { cell -> cell.width > 0 && cell.height > 0 })
            touch(button, MotionEvent.ACTION_MOVE, 50f, -100f)
            touch(button, if (it == 1) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP)
            assertFalse(grid.isAttachedToWindow)
            assertEquals("あ", button.text.toString())
        }
    }

    @Test fun natureGuidesFollowSelectionAndCommitOnlyOnRelease() {
        for (skin in listOf(KeyboardSkinId.SUMIRE_BLOOM, KeyboardSkinId.FIREFLY_NIGHT, KeyboardSkinId.RAMUNE_GUMMY)) {
            fixture(skin) { button, controller, _ ->
                val committed = mutableListOf<KeyAction>()
                controller.listener = object : CrossFlickInputController.CrossFlickListener {
                    override fun onPress(action: KeyAction) = Unit
                    override fun onFlick(action: KeyAction, isFlick: Boolean) { committed.add(action) }
                    override fun onFlickLongPress(action: KeyAction) = Unit
                    override fun onFlickUpAfterLongPress(action: KeyAction, isFlick: Boolean) = Unit
                }

                touch(button, MotionEvent.ACTION_DOWN)
                val guide = field(controller, "skinGuide") as SkinGuidePopup
                assertTrue(guide.isShowing)
                assertEquals(PopupDirection.CENTER, selectedCell(guide).skinDirection)
                touch(button, MotionEvent.ACTION_MOVE, 50f, -100f)
                assertEquals(PopupDirection.TOP, selectedCell(guide).skinDirection)
                assertTrue(committed.isEmpty())
                touch(button, MotionEvent.ACTION_UP, 50f, -100f)
                assertFalse(guide.isShowing)
                assertEquals(listOf(KeyAction.Text("う")), committed)

                touch(button, MotionEvent.ACTION_DOWN)
                touch(button, MotionEvent.ACTION_CANCEL)
                assertFalse(guide.isShowing)
                assertEquals(listOf(KeyAction.Text("う")), committed)
            }
        }
    }

    @Test fun natureGuideReplacesNormalLabelsWithLongPressAlternatives() =
        fixture(KeyboardSkinId.SUMIRE_BLOOM) { button, controller, _ ->
            controller.attachText(button,
                mapOf(FlickDirection.TAP to "あ", FlickDirection.UP to "う"),
                mapOf(FlickDirection.TAP to "ぁ", FlickDirection.UP to "ぅ"))
            touch(button, MotionEvent.ACTION_DOWN)
            val guide = field(controller, "skinGuide") as SkinGuidePopup
            fun selectedText() = (selectedCell(guide).getChildAt(0) as TextView).text.toString()
            assertEquals("あ", selectedText())
            shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
            assertTrue(guide.isShowing)
            assertEquals("ぁ", selectedText())
            touch(button, MotionEvent.ACTION_MOVE, 50f, -100f)
            assertEquals("ぅ", selectedText())
            touch(button, MotionEvent.ACTION_UP)
            assertFalse(guide.isShowing)
            // Flicking before the timeout cancels the long press.
            touch(button, MotionEvent.ACTION_DOWN)
            touch(button, MotionEvent.ACTION_MOVE, 50f, -100f)
            assertEquals("う", selectedText())
            shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
            assertEquals("う", selectedText())
            touch(button, MotionEvent.ACTION_UP)
            assertFalse(guide.isShowing)
        }

    private fun selectedCell(guide: SkinGuidePopup): KeyWindowLayout {
        val content = SkinGuidePopup::class.java.getDeclaredField("content")
            .apply { isAccessible = true }.get(guide) as FrameLayout
        return (0 until content.childCount).map { content.getChildAt(it) as KeyWindowLayout }
            .single { it.visibility == View.VISIBLE && it.skinSelected }
    }

    private fun fixture(
        skin: KeyboardSkinId = KeyboardSkinId.FEVER,
        test: (Button, CrossFlickInputController, FrameLayout) -> Unit,
    ) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
        val host = FrameLayout(activity)
        val button = Button(activity).apply { text = "あ" }
        host.addView(button, FrameLayout.LayoutParams(100, 60))
        activity.setContentView(host)
        host.measure(View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, 500, 500)
        button.layout(150, 150, 250, 210)
        val controller = CrossFlickInputController(activity, flickSensitivity = 50)
        controller.setPopupOverlayHostProvider { host }
        controller.applyPopupViewStyleSet(PopupViewStyle(100, 28f, skinId = skin), PopupViewStyle(100, 18f, skinId = skin))
        controller.attachText(button, mapOf(FlickDirection.TAP to "あ", FlickDirection.UP to "う"))
        try { test(button, controller, host) } finally { controller.cancel(); activity.finish() }
    }

    private fun touch(button: Button, action: Int, x: Float = 50f, y: Float = 30f) {
        val event = MotionEvent.obtain(100, 100, action, x, y, 0)
        try { button.dispatchTouchEvent(event) } finally { event.recycle() }
    }
    private fun field(controller: CrossFlickInputController, name: String): Any? = controller.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(controller)
    private fun CrossFlickInputController.popup() = field(this, "currentVisibleDirectionalPopup") as View
}

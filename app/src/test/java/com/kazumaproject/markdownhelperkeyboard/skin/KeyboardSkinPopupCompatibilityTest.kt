package com.kazumaproject.markdownhelperkeyboard.skin

import android.app.Activity
import android.graphics.Point
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.view.View
import android.widget.FrameLayout
import android.widget.PopupWindow
import android.widget.TextView
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.key_window.KeyWindowLayout
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.core.ui.skin.PopupDirection
import com.kazumaproject.core.ui.skin.SkinGuidePopup
import com.kazumaproject.core.ui.skin.SkinPopupPlacement
import com.kazumaproject.core.ui.skin.SkinPopupWindowHost
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 25, 26, 27, 28, 29, 35])
class KeyboardSkinPopupCompatibilityTest {
    private class RecordingPopup(content: View) : PopupWindow(content, 100, 60, false) {
        var shown = false
        var position = Point()
        var updates = 0
        var anchoredCalls = 0
        var regularShowAtLocationCalls = 0
        var suppliedParentToken: IBinder? = null
        var suppliedParentRoot: View? = null

        private fun recordAnchoredPosition(anchor: View, xOffset: Int, yOffset: Int) {
            val screen = IntArray(2)
            val inWindow = IntArray(2)
            anchor.getLocationOnScreen(screen)
            anchor.getLocationInWindow(inWindow)
            val windowOrigin = Point(screen[0] - inWindow[0], screen[1] - inWindow[1])
            position = Point(
                screen[0] + xOffset - windowOrigin.x,
                screen[1] + anchor.height + yOffset - windowOrigin.y,
            )
        }

        override fun isShowing() = shown
        override fun dismiss() { shown = false }
        override fun showAsDropDown(anchor: View, xoff: Int, yoff: Int) {
            anchoredCalls++
            recordAnchoredPosition(anchor, xoff, yoff)
            shown = true
        }
        override fun update(anchor: View, xoff: Int, yoff: Int, width: Int, height: Int) {
            recordAnchoredPosition(anchor, xoff, yoff)
            updates++
        }
        override fun update(x: Int, y: Int, width: Int, height: Int) {
            position = Point(x, y)
            updates++
        }
        override fun showAtLocation(parent: View, gravity: Int, x: Int, y: Int) {
            regularShowAtLocationCalls++
            suppliedParentToken = parent.windowToken
            suppliedParentRoot = parent.rootView
            position = Point(x, y)
            shown = true
        }
    }

    private fun withHost(panel: Boolean = false, block: (Activity, View) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard)
        controller.setup()
        // Model an IME/floating host whose window origin is (40, 200) on screen.
        val applicationWindowRoot = object : View(activity) {
            override fun getLocationOnScreen(out: IntArray) { out[0] = 40; out[1] = 200 }
            override fun getLocationInWindow(out: IntArray) { out[0] = 0; out[1] = 0 }
        }
        val anchor = object : View(activity), SkinPopupWindowHost {
            override var applicationWindowView: View? = if (panel) applicationWindowRoot else null
            private val panelToken = Binder()
            private val applicationToken = Binder()
            override fun getLocationOnScreen(out: IntArray) { out[0] = 140; out[1] = 500 }
            override fun getLocationInWindow(out: IntArray) { out[0] = 100; out[1] = 300 }
            override fun getWindowToken() = if (panel) panelToken else super.getWindowToken()
            override fun getApplicationWindowToken() = if (panel) applicationToken else super.getApplicationWindowToken()
        }
        activity.setContentView(anchor)
        activity.window.decorView.layout(0, 0, 1080, 1920)
        anchor.layout(100, 300, 200, 360)
        try { block(activity, anchor) } finally { controller.pause().stop().destroy() }
    }

    private fun expectedUnionPosition(anchor: View, applicationWindow: Boolean = false): Point {
        val bounds = android.graphics.Rect()
        PopupDirection.entries.forEach {
            bounds.union(com.kazumaproject.core.ui.skin.SkinPopupGeometry.resolve(
                anchor.width, anchor.height, it, true).bounds)
        }
        val screen = IntArray(2)
        val inWindow = IntArray(2)
        anchor.getLocationOnScreen(screen)
        anchor.getLocationInWindow(inWindow)
        return if (applicationWindow) {
            val applicationView = requireNotNull((anchor as SkinPopupWindowHost).applicationWindowView)
            val applicationScreen = IntArray(2)
            val applicationInWindow = IntArray(2)
            applicationView.getLocationOnScreen(applicationScreen)
            applicationView.getLocationInWindow(applicationInWindow)
            val origin = Point(
                applicationScreen[0] - applicationInWindow[0],
                applicationScreen[1] - applicationInWindow[1],
            )
            val x = screen[0] + bounds.left
            val y = screen[1] + bounds.top
            if (Build.VERSION.SDK_INT >= 29) Point(x, y)
            else Point(x - origin.x, y - origin.y)
        } else {
            Point(
                screen[0] + bounds.left - (screen[0] - inWindow[0]),
                screen[1] + bounds.top - (screen[1] - inWindow[1]),
            )
        }
    }

    @Test fun flickKeepsOneAnchoredSurfaceAcrossDirectionsAndKeepsInputDisabled() = withHost(panel = true) { activity, anchor ->
        val bubble = KeyWindowLayout(activity).apply { skinId = KeyboardSkinId.CUPERTINO_LIGHT }
        bubble.addView(TextView(activity), FrameLayout.LayoutParams(-1, -1))
        val popup = RecordingPopup(bubble)
        SkinPopupPlacement.show(popup, bubble, anchor, PopupDirection.TOP, true)
        val initialPosition = expectedUnionPosition(anchor, applicationWindow = true)
        assertEquals(initialPosition, popup.position)
        assertEquals(0, popup.updates)
        assertSame(popup.contentView, bubble.parent)
        SkinPopupPlacement.show(popup, bubble, anchor, PopupDirection.LEFT, true)
        assertEquals(initialPosition, popup.position)
        assertEquals(0, popup.updates)
        anchor.layout(100, 300, 220, 380)
        SkinPopupPlacement.show(popup, bubble, anchor, PopupDirection.RIGHT, true)
        assertEquals(expectedUnionPosition(anchor, applicationWindow = true), popup.position)
        assertEquals(1, popup.updates)
        SkinPopupPlacement.show(popup, bubble, anchor, PopupDirection.BOTTOM, true)
        assertEquals(expectedUnionPosition(anchor, applicationWindow = true), popup.position)
        assertEquals(1, popup.updates)
        assertEquals(0, popup.anchoredCalls)
        assertEquals(1, popup.regularShowAtLocationCalls)
        assertEquals(anchor.applicationWindowToken, popup.suppliedParentToken)
        assertSame(anchor.rootView, popup.suppliedParentRoot)
        assertFalse(popup.isTouchable)
        assertFalse(popup.isClippingEnabled)
        assertTrue(popup.isShowing)
        popup.dismiss()
        bubble.skinId = KeyboardSkinId.DEFAULT
        assertSame(bubble, popup.contentView)
        assertTrue(popup.isTouchable)
        assertTrue(popup.isClippingEnabled)
    }

    @Test fun topLevelFlickKeepsTheExistingAbsolutePopupPath() = withHost { activity, anchor ->
        val bubble = KeyWindowLayout(activity).apply { skinId = KeyboardSkinId.CUPERTINO_DARK }
        bubble.addView(TextView(activity), FrameLayout.LayoutParams(-1, -1))
        val popup = RecordingPopup(bubble)
        SkinPopupPlacement.show(popup, bubble, anchor, PopupDirection.TOP, true)
        assertEquals(1, popup.regularShowAtLocationCalls)
        assertEquals(0, popup.anchoredCalls)
        assertEquals(anchor.windowToken, popup.suppliedParentToken)
        assertSame(anchor.rootView, popup.suppliedParentRoot)
        assertTrue(popup.isShowing)
        popup.dismiss()
    }

    @Test fun overflowGuideCanBeDismissedAndShownAgainOnEverySupportedApi() = withHost { activity, anchor ->
        activity.window.decorView.layout(0, 0, 50, 50)
        val guide = SkinGuidePopup(activity)
        val skin = requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.CUPERTINO_DARK))
        val labels = mapOf(PopupDirection.CENTER to "か", PopupDirection.TOP to "く")
        repeat(2) {
            guide.show(anchor, skin, labels)
            assertTrue(guide.isShowing)
            val field = guide.javaClass.getDeclaredField("overflowWindow").apply { isAccessible = true }
            val popup = field.get(guide) as PopupWindow
            assertFalse(popup.isTouchable)
            assertFalse(popup.isClippingEnabled)
            guide.select(PopupDirection.TOP)
            guide.dismiss()
            assertFalse(guide.isShowing)
        }
    }

    @Test fun skinPopupPlacementScalesFlickAndGuideBoundsAndResizesOnScaleChange() = withHost { activity, anchor ->
        for (skinId in listOf(KeyboardSkinId.FEVER, KeyboardSkinId.CUPERTINO_LIGHT, KeyboardSkinId.CUPERTINO_CLASSIC)) {
            val bubble = KeyWindowLayout(activity).apply { this.skinId = skinId }
            bubble.addView(TextView(activity), FrameLayout.LayoutParams(-1, -1))
            val popup = RecordingPopup(bubble)

            SkinPopupPlacement.show(popup, bubble, anchor, PopupDirection.TOP, flick = true, sizeScalePercent = 100)
            val baseUnionWidth = popup.width
            val baseUnionHeight = popup.height
            val baseBubbleWidth = bubble.layoutParams.width
            val baseBubbleHeight = bubble.layoutParams.height

            SkinPopupPlacement.show(popup, bubble, anchor, PopupDirection.TOP, flick = true, sizeScalePercent = 150)
            assertEquals("$skinId scaled flick union width", (baseUnionWidth * 1.5f).toInt(), popup.width, 2)
            assertEquals("$skinId scaled flick union height", (baseUnionHeight * 1.5f).toInt(), popup.height, 2)
            assertEquals("$skinId scaled flick bubble width", (baseBubbleWidth * 1.5f).toInt(), bubble.layoutParams.width, 2)
            assertEquals("$skinId scaled flick bubble height", (baseBubbleHeight * 1.5f).toInt(), bubble.layoutParams.height, 2)
            assertEquals(1, popup.updates)

            // Non-flick (guide bubble) path also scales cleanly
            popup.dismiss()
            SkinPopupPlacement.show(popup, bubble, anchor, PopupDirection.CENTER, flick = false, sizeScalePercent = 150)
            assertEquals((anchor.width * 1.5f).toInt(), popup.width)
            assertEquals((anchor.height * 1.5f).toInt(), popup.height)

            popup.dismiss()
            bubble.skinId = KeyboardSkinId.DEFAULT
            assertSame(bubble, popup.contentView)
            assertTrue(popup.isTouchable)
            assertTrue(popup.isClippingEnabled)
        }
    }

    private fun assertEquals(message: String, expected: Int, actual: Int, delta: Int) {
        assertTrue("$message: expected=$expected actual=$actual (delta=$delta)", kotlin.math.abs(expected - actual) <= delta)
    }
}

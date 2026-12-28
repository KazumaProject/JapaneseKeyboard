package com.kazumaproject.tenkey

import android.app.Activity
import android.graphics.Color
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.PopupWindow
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.key_window.KeyWindowLayout
import com.kazumaproject.core.ui.skin.SkinGuidePopup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 35], application = android.app.Application::class)
class TenKeyPopupOverlayHostTest {

    @Test
    fun overlayHostShowsWithinBoundsAndFallsBackWhenOutOfBoundsOrDisallowed() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        val anchor = View(activity)
        root.addView(anchor, FrameLayout.LayoutParams(200, 120))
        activity.setContentView(root)

        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, 1080, 800)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 1080, 800)
        anchor.layout(440, 400, 640, 520)

        val bubble = KeyWindowLayout(activity)
        val popupWindow = PopupWindow(bubble, 200, 180, false)
        val overlayHost = TenKeyPopupOverlayHost()

        // Fits inside window bounds -> renders in overlay
        assertTrue(
            overlayHost.tryShow(
                anchor = anchor,
                popupWindow = popupWindow,
                bubble = bubble,
                width = 200,
                height = 180,
                xOffset = 0,
                yOffset = -256,
                allowOverlay = true,
            )
        )
        assertTrue(overlayHost.isShowing(bubble))
        assertEquals(1, overlayHost.activeCount)
        assertEquals(200, bubble.width)
        assertEquals(180, bubble.height)

        // Updating position reuses the same overlay entry without duplicating
        assertTrue(
            overlayHost.tryShow(
                anchor = anchor,
                popupWindow = popupWindow,
                bubble = bubble,
                width = 300,
                height = 120,
                xOffset = 140,
                yOffset = -120,
                allowOverlay = true,
            )
        )
        assertEquals(1, overlayHost.activeCount)
        assertEquals(300, bubble.width)

        // Out of vertical bounds -> dismisses overlay cleanly so PopupWindow fallback can attach
        assertFalse(
            overlayHost.tryShow(
                anchor = anchor,
                popupWindow = popupWindow,
                bubble = bubble,
                width = 200,
                height = 600,
                xOffset = 0,
                yOffset = -700,
                allowOverlay = true,
            )
        )
        assertFalse(overlayHost.isShowing(bubble))
        assertEquals(0, overlayHost.activeCount)

        // Disallowed (e.g., skin or long press) -> does not use overlay
        assertFalse(
            overlayHost.tryShow(
                anchor = anchor,
                popupWindow = popupWindow,
                bubble = bubble,
                width = 200,
                height = 180,
                xOffset = 0,
                yOffset = -256,
                allowOverlay = false,
            )
        )
        assertEquals(0, overlayHost.activeCount)
    }

    @Test
    fun tenKeyDisablesPopupWindowAnimationsAndCleansUpOverlayOnUpHideAndDetach() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val themedContext = ContextThemeWrapper(
            activity,
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
        )
        val container = FrameLayout(themedContext)
        val tenKey = TenKey(themedContext, Robolectric.buildAttributeSet().build())
        container.addView(
            tenKey,
            FrameLayout.LayoutParams(1080, 600).apply { topMargin = 200 }
        )
        activity.setContentView(container)

        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, 1080, 1000)
        container.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
        )
        container.layout(0, 0, 1080, 1000)

        tenKey.applyKeyboardTheme(
            themeMode = "default",
            currentNightMode = 0,
            isDynamicColorEnabled = false,
            customBgColor = Color.WHITE,
            customKeyColor = Color.LTGRAY,
            customSpecialKeyColor = Color.GRAY,
            customKeyTextColor = Color.BLACK,
            customSpecialKeyTextColor = Color.BLACK,
            liquidGlassEnable = false,
            customBorderEnable = false,
            customBorderColor = Color.BLACK,
            liquidGlassKeyAlphaEnable = 255,
            borderWidth = 0,
            skinId = KeyboardSkinId.DEFAULT,
        )

        // The guides are visual only, even when they fall back to separate windows.
        for (fieldName in listOf(
            "popupWindowActive",
            "popupWindowLeft",
            "popupWindowTop",
            "popupWindowRight",
            "popupWindowBottom",
            "popupWindowCenter",
        )) {
            val field = TenKey::class.java.getDeclaredField(fieldName).apply { isAccessible = true }
            val popup = field.get(tenKey) as PopupWindow
            assertFalse("$fieldName must pass touches to the keyboard", popup.isTouchable)
            assertEquals("$fieldName animationStyle", 0, popup.animationStyle)
            assertNull("$fieldName enterTransition", popup.enterTransition)
            assertNull("$fieldName exitTransition", popup.exitTransition)
        }

        val overlayHostField = TenKey::class.java.getDeclaredField("flickPopupOverlayHost").apply {
            isAccessible = true
        }
        val overlayHost = overlayHostField.get(tenKey) as TenKeyPopupOverlayHost

        val keyNa = tenKey.findViewById<View>(R.id.key_5)
        val keyLoc = IntArray(2).also(keyNa::getLocationOnScreen)
        val tenKeyLoc = IntArray(2).also(tenKey::getLocationOnScreen)
        val cx = keyLoc[0] - tenKeyLoc[0] + keyNa.width / 2f
        val cy = keyLoc[1] - tenKeyLoc[1] + keyNa.height / 2f
        val downTime = SystemClock.uptimeMillis()

        // Flick up -> shown in overlay
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, cx, cy, 0)
        val moveUp = MotionEvent.obtain(downTime, downTime + 20, MotionEvent.ACTION_MOVE, cx, cy - 160f, 0)
        val up = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_UP, cx, cy - 160f, 0)
        tenKey.onTouch(tenKey, down)
        tenKey.onTouch(tenKey, moveUp)
        assertEquals(1, overlayHost.activeCount)

        // Finger up -> immediately dismissed from overlay
        tenKey.onTouch(tenKey, up)
        assertEquals(0, overlayHost.activeCount)
        down.recycle()
        moveUp.recycle()
        up.recycle()

        // Visibility change while flicking -> no leaked overlay
        val down2 = MotionEvent.obtain(downTime + 100, downTime + 100, MotionEvent.ACTION_DOWN, cx, cy, 0)
        val move2 = MotionEvent.obtain(downTime + 100, downTime + 120, MotionEvent.ACTION_MOVE, cx, cy - 160f, 0)
        tenKey.onTouch(tenKey, down2)
        tenKey.onTouch(tenKey, move2)
        assertEquals(1, overlayHost.activeCount)

        tenKey.visibility = View.GONE
        assertEquals(0, overlayHost.activeCount)
        down2.recycle()
        move2.recycle()

        // Ancestor container hidden while flicking -> no stuck overlay or rootView retention
        tenKey.visibility = View.VISIBLE
        val downAncestor = MotionEvent.obtain(downTime + 150, downTime + 150, MotionEvent.ACTION_DOWN, cx, cy, 0)
        val moveAncestor = MotionEvent.obtain(downTime + 150, downTime + 170, MotionEvent.ACTION_MOVE, cx, cy - 160f, 0)
        tenKey.onTouch(tenKey, downAncestor)
        tenKey.onTouch(tenKey, moveAncestor)
        assertEquals(1, overlayHost.activeCount)

        container.visibility = View.GONE
        assertEquals(0, overlayHost.activeCount)
        container.visibility = View.VISIBLE
        downAncestor.recycle()
        moveAncestor.recycle()

        // Detach while flicking -> no leaked overlay
        tenKey.visibility = View.VISIBLE
        val down3 = MotionEvent.obtain(downTime + 200, downTime + 200, MotionEvent.ACTION_DOWN, cx, cy, 0)
        val move3 = MotionEvent.obtain(downTime + 200, downTime + 220, MotionEvent.ACTION_MOVE, cx, cy - 160f, 0)
        tenKey.onTouch(tenKey, down3)
        tenKey.onTouch(tenKey, move3)
        assertEquals(1, overlayHost.activeCount)

        (tenKey.parent as ViewGroup).removeView(tenKey)
        assertEquals(0, overlayHost.activeCount)
        down3.recycle()
        move3.recycle()
    }

    @Test
    fun tenKeyScalesSkinFlickAndGuidePopupsAndCleansUpOnDetach() {
        for (skin in listOf(
            KeyboardSkinId.FEVER,
            KeyboardSkinId.CUPERTINO_LIGHT,
            KeyboardSkinId.CUPERTINO_DARK,
            KeyboardSkinId.CUPERTINO_CLASSIC,
        )) {
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val themedContext = ContextThemeWrapper(
                activity,
                com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
            )
            val container = FrameLayout(themedContext)
            val tenKey = TenKey(themedContext, Robolectric.buildAttributeSet().build())
            container.addView(
                tenKey,
                FrameLayout.LayoutParams(1080, 600).apply { topMargin = 400 }
            )
            activity.setContentView(container)
            val decor = activity.window.decorView
            decor.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
            )
            decor.layout(0, 0, 1080, 1200)
            container.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
            )
            container.layout(0, 0, 1080, 1200)

            tenKey.applyKeyboardTheme(
                themeMode = "custom",
                currentNightMode = 0,
                isDynamicColorEnabled = false,
                customBgColor = Color.BLACK,
                customKeyColor = Color.DKGRAY,
                customSpecialKeyColor = Color.GRAY,
                customKeyTextColor = Color.WHITE,
                customSpecialKeyTextColor = Color.WHITE,
                liquidGlassEnable = false,
                customBorderEnable = false,
                customBorderColor = Color.BLACK,
                liquidGlassKeyAlphaEnable = 255,
                borderWidth = 0,
                skinId = skin,
            )

            val keyNa = tenKey.findViewById<View>(R.id.key_5)
            val keyLoc = IntArray(2).also(keyNa::getLocationOnScreen)
            val tenKeyLoc = IntArray(2).also(tenKey::getLocationOnScreen)
            val cx = keyLoc[0] - tenKeyLoc[0] + keyNa.width / 2f
            val cy = keyLoc[1] - tenKeyLoc[1] + keyNa.height / 2f

            val activePopupField = TenKey::class.java.getDeclaredField("popupWindowActive").apply { isAccessible = true }
            val activePopup = activePopupField.get(tenKey) as PopupWindow

            fun measureFlickPopup(scalePercent: Int): Pair<Int, Int> {
                tenKey.applyPopupViewStyle(PopupViewStyle(scalePercent, 28f, skinId = skin))
                val t = SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cx, cy, 0)
                val move = MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_MOVE, cx, cy - 160f, 0)
                val cancel = MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_CANCEL, cx, cy - 160f, 0)
                tenKey.onTouch(tenKey, down)
                tenKey.onTouch(tenKey, move)
                val size = activePopup.width to activePopup.height
                tenKey.onTouch(tenKey, cancel)
                down.recycle()
                move.recycle()
                cancel.recycle()
                return size
            }

            val (baseW, baseH) = measureFlickPopup(100)
            val (largeW, largeH) = measureFlickPopup(150)
            assertTrue("${skin.name} flick 150% width: base=$baseW large=$largeW", kotlin.math.abs((baseW * 1.5f).toInt() - largeW) <= 3)
            assertTrue("${skin.name} flick 150% height: base=$baseH large=$largeH", kotlin.math.abs((baseH * 1.5f).toInt() - largeH) <= 3)

            // Long-press skin guide also scales by popupViewStyle.sizeScalePercent.
            tenKey.applyPopupViewStyle(PopupViewStyle(150, 28f, skinId = skin))
            val showSkinGuide = TenKey::class.java.getDeclaredMethod("showSkinGuide", View::class.java)
                .apply { isAccessible = true }
            assertTrue(showSkinGuide.invoke(tenKey, keyNa) as Boolean)
            val guideField = TenKey::class.java.getDeclaredField("skinGuide").apply { isAccessible = true }
            val guide = guideField.get(tenKey) as SkinGuidePopup
            assertTrue(guide.isShowing)
            val guideContent = SkinGuidePopup::class.java.getDeclaredField("content")
                .apply { isAccessible = true }.get(guide) as FrameLayout
            assertEquals((keyNa.width * 1.5f).toInt() * 3, guideContent.width, 3)
            assertEquals((keyNa.height * 1.5f).toInt() * 3, guideContent.height, 3)
            if (skin == KeyboardSkinId.FEVER) {
                val centerCell = (0 until guideContent.childCount)
                    .map { guideContent.getChildAt(it) as KeyWindowLayout }
                    .single { it.skinDirection == com.kazumaproject.core.ui.skin.PopupDirection.CENTER }
                val label = centerCell.getChildAt(0) as android.widget.TextView
                assertEquals(28f, label.textSize / label.resources.displayMetrics.density, 0.2f)
            }

            // Detaching TenKey cleans up guide & popups without leaks.
            (tenKey.parent as ViewGroup).removeView(tenKey)
            assertFalse("${skin.name} guide must dismiss on detach", guide.isShowing)
            assertFalse("${skin.name} flick popup must dismiss on detach", activePopup.isShowing)
        }
    }

    private fun assertEquals(expected: Int, actual: Int, delta: Int) {
        assertTrue("expected=$expected actual=$actual (delta=$delta)", kotlin.math.abs(expected - actual) <= delta)
    }
}

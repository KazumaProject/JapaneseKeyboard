package com.kazumaproject.qwerty_keyboard.ui

import android.app.Activity
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.PopupWindow
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.data.popup.QwertyPopupViewStyleSet
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.qwerty_keyboard.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 35], application = android.app.Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class QwertyPopupTimingAndLeakTest {

    private fun createAttachedKeyboard(topMarginPx: Int, skinId: KeyboardSkinId = KeyboardSkinId.DEFAULT): QWERTYKeyboardView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val themedContext = ContextThemeWrapper(
            activity,
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
        )
        val root = FrameLayout(themedContext)
        val keyboard = QWERTYKeyboardView(themedContext)
        root.addView(
            keyboard,
            FrameLayout.LayoutParams(1080, 560).apply { topMargin = topMarginPx }
        )
        activity.setContentView(root)
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(560 + topMarginPx, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, 1080, 560 + topMarginPx)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(560 + topMarginPx, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 1080, 560 + topMarginPx)
        keyboard.applyKeyboardTheme(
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
            skinId = skinId,
        )
        return keyboard
    }

    @Suppress("UNCHECKED_CAST")
    private fun overlayMap(keyboard: QWERTYKeyboardView): Map<Int, Any> {
        val f = QWERTYKeyboardView::class.java.getDeclaredField("keyPreviewOverlays").apply { isAccessible = true }
        return f.get(keyboard) as Map<Int, Any>
    }

    @Suppress("UNCHECKED_CAST")
    private fun popupMap(keyboard: QWERTYKeyboardView): Map<Int, PopupWindow> {
        val f = QWERTYKeyboardView::class.java.getDeclaredField("keyPreviewPopups").apply { isAccessible = true }
        return f.get(keyboard) as Map<Int, PopupWindow>
    }

    @Suppress("UNCHECKED_CAST")
    private fun deferredOverlayMap(keyboard: QWERTYKeyboardView): Map<Any, Runnable> {
        val f = QWERTYKeyboardView::class.java.getDeclaredField("deferredOverlayDismissals").apply { isAccessible = true }
        return f.get(keyboard) as Map<Any, Runnable>
    }

    @Suppress("UNCHECKED_CAST")
    private fun deferredPopupMap(keyboard: QWERTYKeyboardView): Map<PopupWindow, Runnable> {
        val f = QWERTYKeyboardView::class.java.getDeclaredField("deferredPopupDismissals").apply { isAccessible = true }
        return f.get(keyboard) as Map<PopupWindow, Runnable>
    }

    @Test
    fun defaultPreviewClampsEdgeKeysIntoOverlayAndDismissesImmediately() {
        val keyboard = createAttachedKeyboard(topMarginPx = 300)
        // Left-edge key 'a' has rawLeft < 0 without clamping, but fits vertically
        val keyA = keyboard.findViewById<View>(R.id.key_a)
        val cx = keyA.left + keyA.width / 2f
        val cy = keyA.top + keyA.height / 2f
        val t = SystemClock.uptimeMillis()

        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cx, cy, 0)
        val up = MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, cx, cy, 0)
        keyboard.dispatchTouchEvent(down)

        assertEquals(1, overlayMap(keyboard).size)
        assertTrue(popupMap(keyboard).isEmpty())

        keyboard.dispatchTouchEvent(up)
        assertTrue(overlayMap(keyboard).isEmpty())
        assertTrue(deferredOverlayMap(keyboard).isEmpty())
        down.recycle()
        up.recycle()
    }

    @Test
    fun topRowFallbackPopupWindowDisablesOsAnimationsAndCleansUpOnDetach() {
        // Small topMargin forces top-row 'q' preview above host top (relTop < 0) -> PopupWindow fallback
        val keyboard = createAttachedKeyboard(topMarginPx = 20)
        val keyQ = keyboard.findViewById<View>(R.id.key_q)
        val cx = keyQ.left + keyQ.width / 2f
        val cy = keyQ.top + keyQ.height / 2f
        val t = SystemClock.uptimeMillis()

        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cx, cy, 0)
        keyboard.dispatchTouchEvent(down)

        val popups = popupMap(keyboard)
        assertEquals(1, popups.size)
        val popup = popups.values.first()
        assertEquals(0, popup.animationStyle)
        assertNull(popup.enterTransition)
        assertNull(popup.exitTransition)

        // Detach cleans up popup without leaks
        (keyboard.parent as ViewGroup).removeView(keyboard)
        assertTrue(popupMap(keyboard).isEmpty())
        assertTrue(overlayMap(keyboard).isEmpty())
        assertTrue(deferredPopupMap(keyboard).isEmpty())
        assertTrue(deferredOverlayMap(keyboard).isEmpty())
        down.recycle()
    }

    @Test
    fun fontChangeRemovesActiveAndDeferredPreviewsFromWindow() {
        for (skin in listOf(KeyboardSkinId.DEFAULT, KeyboardSkinId.CUPERTINO_LIGHT)) {
            val keyboard = createAttachedKeyboard(topMarginPx = 300, skinId = skin)
            val key = keyboard.findViewById<View>(R.id.key_g)
            val time = SystemClock.uptimeMillis()
            fun dispatch(action: Int) {
                val event = MotionEvent.obtain(time, time, action,
                    key.left + key.width / 2f, key.top + key.height / 2f, 0)
                keyboard.dispatchTouchEvent(event)
                event.recycle()
            }
            dispatch(MotionEvent.ACTION_DOWN)
            val overlay = overlayMap(keyboard).values.single()
            val view = overlay.javaClass.getDeclaredField("view").apply { isAccessible = true }.get(overlay) as View
            assertTrue(view.isAttachedToWindow)
            if (skin == KeyboardSkinId.CUPERTINO_LIGHT) {
                dispatch(MotionEvent.ACTION_UP)
                assertTrue(deferredOverlayMap(keyboard).containsKey(overlay))
            }

            keyboard.setKeyboardFont(KeyboardFontSnapshot())
            assertTrue(overlayMap(keyboard).isEmpty())
            assertTrue(deferredOverlayMap(keyboard).isEmpty())
            assertNull(view.parent)
            if (skin == KeyboardSkinId.DEFAULT) dispatch(MotionEvent.ACTION_CANCEL)
        }
    }

    @Test
    fun cupertinoSkinPreservesIosReleaseDelayAndCleansUpOnHide() {
        val keyboard = createAttachedKeyboard(topMarginPx = 300, skinId = KeyboardSkinId.CUPERTINO_LIGHT)
        val keyG = keyboard.findViewById<View>(R.id.key_g)
        val cx = keyG.left + keyG.width / 2f
        val cy = keyG.top + keyG.height / 2f
        val t = SystemClock.uptimeMillis()

        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cx, cy, 0)
        val up = MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, cx, cy, 0)
        keyboard.dispatchTouchEvent(down)
        assertEquals(1, overlayMap(keyboard).size + popupMap(keyboard).size)

        // Cupertino skin preserves the 34ms iOS release hold
        keyboard.dispatchTouchEvent(up)
        assertEquals(1, deferredOverlayMap(keyboard).size + deferredPopupMap(keyboard).size)

        // After 34ms, deferred dismissal runs
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40))
        assertTrue(deferredOverlayMap(keyboard).isEmpty())
        assertTrue(deferredPopupMap(keyboard).isEmpty())

        // Hiding the view cancels any pending deferred dismissal immediately
        val down2 = MotionEvent.obtain(t + 100, t + 100, MotionEvent.ACTION_DOWN, cx, cy, 0)
        val up2 = MotionEvent.obtain(t + 100, t + 140, MotionEvent.ACTION_UP, cx, cy, 0)
        keyboard.dispatchTouchEvent(down2)
        keyboard.dispatchTouchEvent(up2)
        assertEquals(1, deferredOverlayMap(keyboard).size + deferredPopupMap(keyboard).size)

        keyboard.visibility = View.GONE
        assertTrue(deferredOverlayMap(keyboard).isEmpty())
        assertTrue(deferredPopupMap(keyboard).isEmpty())
        down.recycle()
        up.recycle()
        down2.recycle()
        up2.recycle()
    }

    @Test
    fun keyPreviewScalesAcrossDefaultFeverIssenAndCupertinoSkinsWithoutLeaks() {
        for (skin in listOf(
            KeyboardSkinId.DEFAULT,
            KeyboardSkinId.FEVER,
            KeyboardSkinId.ISSEN,
            KeyboardSkinId.CUPERTINO_LIGHT,
            KeyboardSkinId.CUPERTINO_DARK,
            KeyboardSkinId.CUPERTINO_CLASSIC,
        )) {
            val keyboard = createAttachedKeyboard(topMarginPx = 600, skinId = skin)
            val keyG = keyboard.findViewById<View>(R.id.key_g)
            val cx = keyG.left + keyG.width / 2f
            val cy = keyG.top + keyG.height / 2f

            fun measurePreview(scalePercent: Int): Pair<Int, Int> {
                keyboard.applyPopupViewStyleSet(
                    QwertyPopupViewStyleSet(
                        keyPreview = PopupViewStyle(scalePercent, 28f, skinId = skin),
                        variation = PopupViewStyle(scalePercent, 28f, skinId = skin),
                    )
                )
                val t = SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cx, cy, 0)
                val cancel = MotionEvent.obtain(t, t + 10, MotionEvent.ACTION_CANCEL, cx, cy, 0)
                keyboard.dispatchTouchEvent(down)
                val size = overlayMap(keyboard).values.firstOrNull()?.let { overlay ->
                    val view = overlay.javaClass.getDeclaredField("view").apply { isAccessible = true }.get(overlay) as View
                    view.width to view.height
                } ?: popupMap(keyboard).values.first().let { popup -> popup.width to popup.height }
                keyboard.dispatchTouchEvent(cancel)
                down.recycle()
                cancel.recycle()
                return size
            }

            val (baseW, baseH) = measurePreview(100)
            val (largeW, largeH) = measurePreview(150)
            val (smallW, smallH) = measurePreview(50)
            assertTrue("${skin.name} 150% width: base=$baseW large=$largeW", kotlin.math.abs((baseW * 1.5f).toInt() - largeW) <= 2)
            assertTrue("${skin.name} 150% height: base=$baseH large=$largeH", kotlin.math.abs((baseH * 1.5f).toInt() - largeH) <= 2)
            assertTrue("${skin.name} 50% width: base=$baseW small=$smallW", kotlin.math.abs((baseW * 0.5f).toInt() - smallW) <= 2)
            assertTrue("${skin.name} 50% height: base=$baseH small=$smallH", kotlin.math.abs((baseH * 0.5f).toInt() - smallH) <= 2)

            (keyboard.parent as ViewGroup).removeView(keyboard)
            assertTrue(overlayMap(keyboard).isEmpty())
            assertTrue(popupMap(keyboard).isEmpty())
            assertTrue(deferredOverlayMap(keyboard).isEmpty())
            assertTrue(deferredPopupMap(keyboard).isEmpty())
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xxhdpi")
    fun cupertinoEdgeKeyPreviewClampsTopPaddingAt50PercentAndStaysWithinScreen() {
        for (skin in listOf(
            KeyboardSkinId.CUPERTINO_LIGHT,
            KeyboardSkinId.CUPERTINO_DARK,
            KeyboardSkinId.CUPERTINO_CLASSIC,
        )) {
            val keyboard = createAttachedKeyboard(topMarginPx = 600, skinId = skin)
            keyboard.applyPopupViewStyleSet(
                QwertyPopupViewStyleSet(
                    keyPreview = PopupViewStyle(50, 28f, skinId = skin),
                    variation = PopupViewStyle(150, 28f, skinId = skin),
                )
            )
            for (keyId in listOf(R.id.key_q, R.id.key_p)) {
                val key = keyboard.findViewById<View>(keyId)
                val cx = key.left + key.width / 2f
                val cy = key.top + key.height / 2f
                val t = SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cx, cy, 0)
                val cancel = MotionEvent.obtain(t, t + 10, MotionEvent.ACTION_CANCEL, cx, cy, 0)
                keyboard.dispatchTouchEvent(down)
                val content = overlayMap(keyboard).values.firstOrNull()?.let { overlay ->
                    overlay.javaClass.getDeclaredField("view").apply { isAccessible = true }.get(overlay) as View
                } ?: popupMap(keyboard).values.first().contentView
                assertTrue("${skin.name} $keyId topPadding non-negative", content.paddingTop >= 0)
                val capRatio = if (skin == KeyboardSkinId.CUPERTINO_CLASSIC) 0.68f else 0.50f
                val height = if (content.height > 0) content.height else popupMap(keyboard).values.first().height
                assertTrue("${skin.name} $keyId topPadding fits inside cap", content.paddingTop <= (height * capRatio).toInt())
                if (skin == KeyboardSkinId.CUPERTINO_CLASSIC && overlayMap(keyboard).isNotEmpty()) {
                    val keyCenterX = key.left + key.width / 2
                    val previewCenterX = content.left + content.width / 2
                    assertTrue(
                        "CLASSIC 50% $keyId should stay centered over key (keyCenter=$keyCenterX, previewCenter=$previewCenterX)",
                        kotlin.math.abs(keyCenterX - previewCenterX) <= 4
                    )
                }
                keyboard.dispatchTouchEvent(cancel)
                down.recycle()
                cancel.recycle()
            }
            (keyboard.parent as ViewGroup).removeView(keyboard)
            assertTrue(overlayMap(keyboard).isEmpty())
            assertTrue(popupMap(keyboard).isEmpty())
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun smallCupertinoPreviewsFitWideLettersAndRestoreTheFontWhenReused() {
        for ((skin, id) in listOf(
            KeyboardSkinId.CUPERTINO_LIGHT to R.id.key_m,
            KeyboardSkinId.CUPERTINO_DARK to R.id.key_m,
            KeyboardSkinId.CUPERTINO_CLASSIC to R.id.key_w,
        )) {
            val keyboard = createAttachedKeyboard(600, skin)
            try {
                val key = keyboard.findViewById<View>(id)
                var normalTextSize = 0f
                for (scale in listOf(100, 50, 100)) {
                    val style = PopupViewStyle(scale, 28f, skinId = skin)
                    keyboard.applyPopupViewStyleSet(QwertyPopupViewStyleSet(style, style))
                    val now = SystemClock.uptimeMillis()
                    val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN,
                        key.left + key.width / 2f, key.top + key.height / 2f, 0)
                    keyboard.dispatchTouchEvent(down)
                    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                    val overlay = overlayMap(keyboard).values.firstOrNull()
                    val text = (overlay?.let {
                        it.javaClass.getDeclaredField("view").apply { isAccessible = true }.get(it)
                    } ?: popupMap(keyboard).values.first().contentView) as android.widget.TextView
                    val ink = android.graphics.Rect()
                    text.paint.getTextBounds(text.text.toString(), 0, text.length(), ink)
                    val start = text.layout.getLineLeft(0) + text.compoundPaddingLeft
                    assertTrue("$skin $scale% left", start + ink.left >= 0)
                    assertTrue("$skin $scale% right", start + ink.right <= text.width)
                    if (normalTextSize == 0f) normalTextSize = text.textSize
                    if (scale == 100) assertEquals(normalTextSize, text.textSize, 0.01f)
                    down.action = MotionEvent.ACTION_CANCEL
                    keyboard.dispatchTouchEvent(down)
                    down.recycle()
                    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
                }
            } finally {
                (keyboard.parent as ViewGroup).removeView(keyboard)
            }
        }
    }

    @Test
    fun variationPopupScalesAcrossAllSkinsAndCleansUpWithoutLeaks() {
        val showVariation = QWERTYKeyboardView::class.java
            .getDeclaredMethod("showVariationPopup", View::class.java, List::class.java)
            .apply { isAccessible = true }
        val variationPopupField = QWERTYKeyboardView::class.java
            .getDeclaredField("variationPopup")
            .apply { isAccessible = true }
        val variationPopupViewField = QWERTYKeyboardView::class.java
            .getDeclaredField("variationPopupView")
            .apply { isAccessible = true }

        for (skin in listOf(
            KeyboardSkinId.DEFAULT,
            KeyboardSkinId.FEVER,
            KeyboardSkinId.ISSEN,
            KeyboardSkinId.CUPERTINO_LIGHT,
            KeyboardSkinId.CUPERTINO_DARK,
            KeyboardSkinId.CUPERTINO_CLASSIC,
        )) {
            val keyboard = createAttachedKeyboard(topMarginPx = 600, skinId = skin)
            val keyA = keyboard.findViewById<View>(R.id.key_a)

            fun measureVariation(scalePercent: Int): Pair<Int, Int> {
                keyboard.applyPopupViewStyleSet(
                    QwertyPopupViewStyleSet(
                        keyPreview = PopupViewStyle(scalePercent, 28f, skinId = skin),
                        variation = PopupViewStyle(scalePercent, 28f, skinId = skin),
                    )
                )
                showVariation.invoke(keyboard, keyA, listOf('à', 'á', 'â'))
                val popup = variationPopupField.get(keyboard) as PopupWindow
                return popup.width to popup.height
            }

            val (baseW, baseH) = measureVariation(100)
            val (largeW, largeH) = measureVariation(150)
            val (smallW, smallH) = measureVariation(50)
            assertEquals("${skin.name} variation 150% width", (baseW * 1.5f).toInt(), largeW)
            assertEquals("${skin.name} variation 150% height", (baseH * 1.5f).toInt(), largeH)
            assertEquals("${skin.name} variation 50% width", (baseW * 0.5f).toInt(), smallW)
            assertEquals("${skin.name} variation 50% height", (baseH * 0.5f).toInt(), smallH)

            (keyboard.parent as ViewGroup).removeView(keyboard)
            assertNull("${skin.name} variationPopup must be cleared on detach", variationPopupField.get(keyboard))
            assertNull("${skin.name} variationPopupView must be cleared on detach", variationPopupViewField.get(keyboard))
        }
    }
}

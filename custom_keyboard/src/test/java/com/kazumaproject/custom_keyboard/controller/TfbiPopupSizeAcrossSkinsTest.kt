package com.kazumaproject.custom_keyboard.controller

import android.app.Activity
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.data.popup.TfbiPopupPresentationMode
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.view.TfbiFlickDirection
import com.kazumaproject.custom_keyboard.view.TfbiGuidePopupView
import com.kazumaproject.custom_keyboard.view.TfbiInputController
import com.kazumaproject.custom_keyboard.view.compactFlickGuideSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TfbiPopupSizeAcrossSkinsTest {

    @Test
    fun tfbiGuidePopupMaintainsIdenticalScaledDimensionsAcrossAllSkins() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val context = ContextThemeWrapper(
            activity,
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
        )
        val root = FrameLayout(context)
        val key = Button(context).apply { text = "か" }
        root.addView(key, FrameLayout.LayoutParams(170, 135))
        activity.setContentView(root)
        activity.window.decorView.layout(0, 0, 898, 2000)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(898, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 898, 2000)
        key.layout(364, 1300, 534, 1435)

        try {
            val scale = 152
            val expected = compactFlickGuideSize(170, 135, context.resources.displayMetrics.density, scale)
            for (skin in KeyboardSkinId.entries) {
                val controller = TfbiInputController(context, flickSensitivity = 40f)
                controller.setPopupPresentationMode(TfbiPopupPresentationMode.GUIDE_ABOVE_KEY)
                controller.setPopupWindowAnchorProvider { root }
                controller.applyPopupViewStyle(PopupViewStyle(scale, 20f, skinId = skin))
                controller.attach(
                    key,
                    provider = { first, second ->
                        when {
                            first == TfbiFlickDirection.TAP && second == TfbiFlickDirection.TAP -> "か"
                            first == TfbiFlickDirection.UP -> "く"
                            else -> ""
                        }
                    },
                )
                key.sendTouch(MotionEvent.ACTION_DOWN, 85f, 67f)
                val host = TfbiInputController::class.java.getDeclaredMethod("getGuidePopupHost")
                    .apply { isAccessible = true }.invoke(controller)
                val guideView = host.javaClass.getDeclaredField("guideView")
                    .apply { isAccessible = true }.get(host) as TfbiGuidePopupView
                assertTrue("${skin.name} guide should attach", guideView.isAttachedToWindow)
                assertEquals("${skin.name} guide width", expected.width, guideView.width)
                assertEquals("${skin.name} guide height", expected.height, guideView.height)

                key.sendTouch(MotionEvent.ACTION_CANCEL, 85f, 67f)
                assertFalse("${skin.name} guide should detach", guideView.isAttachedToWindow)
                controller.cancel()
            }
        } finally {
            activity.finish()
        }
    }

    @Test
    fun centerGuidePopupMaintainsIdenticalScaledDimensionsAcrossAllSkins() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val context = ContextThemeWrapper(
            activity,
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
        )
        val root = FrameLayout(context)
        val key = Button(context).apply { text = "か" }
        root.addView(key, FrameLayout.LayoutParams(170, 135))
        activity.setContentView(root)
        activity.window.decorView.layout(0, 0, 898, 2000)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(898, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 898, 2000)
        key.layout(364, 1300, 534, 1435)

        try {
            val scale = 145
            val expected = compactFlickGuideSize(170, 135, context.resources.displayMetrics.density, scale)
            for (skin in listOf(
                KeyboardSkinId.DEFAULT,
                KeyboardSkinId.FEVER,
                KeyboardSkinId.ISSEN,
                KeyboardSkinId.HIKIAME,
                KeyboardSkinId.CUPERTINO_LIGHT,
                KeyboardSkinId.CUPERTINO_DARK,
                KeyboardSkinId.CUPERTINO_CLASSIC,
            )) {
                val controller = CenterGuideFlickInputController(context, flickSensitivity = 40f)
                controller.setPopupWindowAnchorProvider { root }
                controller.applyPopupViewStyle(PopupViewStyle(scale, 20f, skinId = skin))
                controller.attach(
                    key,
                    mapOf(FlickDirection.TAP to "か", FlickDirection.UP to "く"),
                )
                key.sendTouch(MotionEvent.ACTION_DOWN, 85f, 67f)
                val host = CenterGuideFlickInputController::class.java.getDeclaredField("popupHost")
                    .apply { isAccessible = true }.get(controller)
                val guideView = host.javaClass.getDeclaredField("guideView")
                    .apply { isAccessible = true }.get(host) as TfbiGuidePopupView
                assertTrue("${skin.name} center guide should attach", guideView.isAttachedToWindow)
                assertEquals("${skin.name} center guide width", expected.width, guideView.width)
                assertEquals("${skin.name} center guide height", expected.height, guideView.height)

                key.sendTouch(MotionEvent.ACTION_CANCEL, 85f, 67f)
                assertFalse("${skin.name} center guide should detach", guideView.isAttachedToWindow)
                controller.cancel()
            }
        } finally {
            activity.finish()
        }
    }

    private fun View.sendTouch(action: Int, x: Float, y: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now + 1, action, x, y, 0)
        try {
            dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }
}

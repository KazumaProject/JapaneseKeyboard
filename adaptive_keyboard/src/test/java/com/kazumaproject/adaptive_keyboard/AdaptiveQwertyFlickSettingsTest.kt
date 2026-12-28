package com.kazumaproject.adaptive_keyboard

import android.app.Activity
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView
import com.kazumaproject.core.domain.flick.FlickGestureMath
import com.kazumaproject.core.domain.flick.FlickGestureProfile
import com.kazumaproject.core.domain.flick.FlickSurfaceSettings
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.core.domain.flick.MutableRuntimeGestureSettingsSource
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdaptiveQwertyFlickSettingsTest {

    @Test
    fun adaptiveQwertyUsesQwertyFlickSettingsIndependentlyFromTenkey() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val container = FrameLayout(activity)
        activity.setContentView(container)

        val view = AdaptiveQwertyView(activity)
        val profile = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.QWERTY).first()
        view.applyState(profile, AdaptiveSettings.defaultFor(AdaptiveLayoutKind.QWERTY))
        view.setDeleteLeftFlickEnabled(true)
        var leftFlickCount = 0
        view.setOnDeleteLeftFlickListener { leftFlickCount++ }

        val source = MutableRuntimeGestureSettingsSource()
        view.bindRuntimeGestureSettings(source)

        container.addView(view, FrameLayout.LayoutParams(400, 240))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 400, 240)

        val deleteKey = profile.keyById(AdaptivePresets.KEY_ID_DELETE)!!
        val startX = deleteKey.x * 400f
        val startY = deleteKey.y * 240f
        val slop = ViewConfiguration.get(activity).scaledTouchSlop.coerceAtLeast(1)
        val sensitiveThreshold = FlickGestureMath.qwertyThresholdPx(1, slop)
        val stableThreshold = FlickGestureMath.qwertyThresholdPx(200, slop)
        val testDist = (sensitiveThreshold + stableThreshold) / 2f

        // Shared TenKey sensitivity = 200 (dull), QWERTY sensitivity = 1 (sensitive) -> MUST fire!
        source.update(
            flickSensitivity = 200,
            qwertyFlickSettings = FlickSurfaceSettings(
                sensitivity = 1,
                thresholdShape = FlickThresholdShape.Elliptical,
                profile = FlickGestureProfile(leftScalePercent = 80),
            ),
        )
        swipeLeft(view, startX, startY, testDist)
        assertEquals(1, leftFlickCount)

        // Shared TenKey sensitivity = 1 (sensitive), QWERTY sensitivity = 200 (dull) -> MUST NOT fire!
        source.update(
            flickSensitivity = 1,
            qwertyFlickSettings = FlickSurfaceSettings(
                sensitivity = 200,
                thresholdShape = FlickThresholdShape.Radial,
                profile = FlickGestureProfile(leftScalePercent = 120),
            ),
        )
        swipeLeft(view, startX, startY, testDist)
        assertEquals(1, leftFlickCount)

        container.removeView(view)
    }

    private fun swipeLeft(view: View, x0: Float, y0: Float, dist: Float) {
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x0, y0, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        val move = MotionEvent.obtain(t, t + 20L, MotionEvent.ACTION_MOVE, x0 - dist, y0, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        val up = MotionEvent.obtain(t, t + 40L, MotionEvent.ACTION_UP, x0 - dist, y0, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        try {
            view.onTouchEvent(down)
            view.onTouchEvent(move)
            view.onTouchEvent(up)
        } finally {
            down.recycle()
            move.recycle()
            up.recycle()
        }
    }
}

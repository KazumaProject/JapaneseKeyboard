package com.kazumaproject.custom_keyboard.controller

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.flick.FlickDirection as CoreFlickDirection
import com.kazumaproject.core.domain.flick.FlickGestureProfile
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.core.domain.flick.GestureSessionConfig
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FlickGestureProfileControllerTest {

    @Test
    fun textFlickDirectionHonorsCustomHysteresisAndDirectionLock() {
        val profile = FlickGestureProfile(
            returnHysteresisPercent = 60,
            directionLockDegrees = 10,
        )
        val config = GestureSessionConfig(
            settingsRevision = 1L,
            flickSensitivity = 100,
            flickThresholdPx = 100f,
            longPressTimeoutMillis = 300L,
            flickThresholdShape = FlickThresholdShape.Elliptical,
            flickGestureProfile = profile,
        )

        val entered = resolveTextFlickDirection(110f, 0f, config, CoreFlickDirection.Tap, touchSlopPx = 0) { it }
        assertEquals(CoreFlickDirection.Right, entered)

        val retained = resolveTextFlickDirection(65f, 0f, config, entered, touchSlopPx = 0) { it }
        assertEquals(CoreFlickDirection.Right, retained)

        val dropped = resolveTextFlickDirection(50f, 0f, config, entered, touchSlopPx = 0) { it }
        assertEquals(CoreFlickDirection.Tap, dropped)

        val locked = resolveTextFlickDirection(66f, 76f, config, entered, touchSlopPx = 0) { it }
        assertEquals(CoreFlickDirection.Right, locked)
    }

    @Test
    fun textFlickDirectionSupportsDiamondShape() {
        val config = GestureSessionConfig(
            settingsRevision = 1L,
            flickSensitivity = 100,
            flickThresholdPx = 100f,
            longPressTimeoutMillis = 300L,
            flickThresholdShape = FlickThresholdShape.Diamond,
            flickGestureProfile = FlickGestureProfile.DEFAULT,
        )
        assertEquals(
            CoreFlickDirection.Tap,
            resolveTextFlickDirection(45f, 45f, config, CoreFlickDirection.Tap, touchSlopPx = 0) { it },
        )
        assertEquals(
            CoreFlickDirection.Bottom,
            resolveTextFlickDirection(45f, 60f, config, CoreFlickDirection.Tap, touchSlopPx = 0) { it },
        )
    }

    @Test
    fun flickKeyboardViewAcceptsProfileWithoutBreakingContext() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val view = com.kazumaproject.custom_keyboard.view.FlickKeyboardView(context)
        val profile = FlickGestureProfile(
            downScalePercent = 75,
            tiltAngleDegrees = -10,
            returnHysteresisPercent = 70,
            fastFlickAssistEnabled = true,
        )
        view.setFlickThresholdShape(FlickThresholdShape.Elliptical)
        view.setFlickGestureProfile(profile)
    }
}

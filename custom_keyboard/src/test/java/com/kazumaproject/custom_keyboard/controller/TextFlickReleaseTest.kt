package com.kazumaproject.custom_keyboard.controller

import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.widget.Button
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.core.domain.flick.GestureSessionConfig
import com.kazumaproject.core.domain.flick.GestureSessionConfigSource
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.KeyAction
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TextFlickReleaseTest {
    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext(),
        com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar
    )
    private val letters = mapOf(
        FlickDirection.TAP to "さ",
        FlickDirection.UP_LEFT_FAR to "し",
        FlickDirection.UP to "す",
        FlickDirection.UP_RIGHT_FAR to "せ"
    )
    private var config = GestureSessionConfig(
        settingsRevision = 1L, flickSensitivity = 100, flickThresholdPx = 73.5f,
        longPressTimeoutMillis = 300L, showFlickPopup = false, showLongPressPopup = false
    )
    private val source = GestureSessionConfigSource { config }
    private val commits = mutableListOf<Pair<String, Boolean>>()
    private val previews = mutableListOf<String?>()
    private var cancellations = 0

    private fun crossKey() = Button(context).also { key ->
        val controller = CrossFlickInputController(context, source)
        controller.listener = object : CrossFlickInputController.CrossFlickListener {
            override fun onCanceled() { cancellations++ }
            override fun onPress(action: KeyAction) = Unit
            override fun onFlickLongPress(action: KeyAction) = Unit
            override fun onFlickUpAfterLongPress(action: KeyAction, isFlick: Boolean) = Unit
            override fun onFlick(action: KeyAction, isFlick: Boolean) {
                commits += (action as KeyAction.Text).text to isFlick
            }
            override fun onTextSelectionChanged(text: String?, isFlick: Boolean) {
                previews += text
            }
        }
        controller.attachText(key, letters, mapOf(FlickDirection.TAP to "ざ"))
    }

    private fun guideKey() = Button(context).also { key ->
        val controller = CenterGuideFlickInputController(context, source)
        controller.listener = object : CenterGuideFlickInputController.Listener {
            override fun onCanceled() { cancellations++ }
            override fun onPress(character: String) = Unit
            override fun onCommit(character: String, isFlick: Boolean) {
                commits += character to isFlick
            }
            override fun onSelectionChanged(character: String?, isFlick: Boolean) {
                previews += character
            }
        }
        controller.attach(key, letters)
    }

    private fun bothKeys(test: Button.() -> Unit) {
        for (key in listOf(crossKey(), guideKey())) {
            cancellations = 0
            commits.clear()
            previews.clear()
            key.layout(0, 0, 200, 130)
            key.test()
        }
    }

    private fun Button.touch(action: Int, left: Float = 0f, up: Float = 0f) {
        val event = MotionEvent.obtain(1L, 2L, action, 100f - left, 65f - up, 0)
        try {
            dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    @Test fun releaseUsesTheSameThresholdWithOrWithoutTheLastMove() = bothKeys {
        for (lastMove in listOf(null, 52f, 73f, 74f)) {
            touch(MotionEvent.ACTION_DOWN)
            lastMove?.let { touch(MotionEvent.ACTION_MOVE, it) }
            touch(MotionEvent.ACTION_UP, 74f)
        }
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_UP, 73f)
        assertEquals(List(4) { "し" to true } + ("さ" to false), commits)
    }

    @Test fun smallRetreatDoesNotRevertThePreviewOrCommit() = bothKeys {
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_MOVE, 76f)
        touch(MotionEvent.ACTION_MOVE, 72f)
        touch(MotionEvent.ACTION_UP, 76f)
        assertEquals(listOf("し"), previews)
        assertEquals(listOf("し" to true), commits)
    }

    @Test fun retreatOnlyRetainsTheSameDirectionAndResetsOnANewPress() = bothKeys {
        for (end in listOf(72f, -72f)) {
            touch(MotionEvent.ACTION_DOWN)
            touch(MotionEvent.ACTION_MOVE, 76f)
            touch(MotionEvent.ACTION_UP, end)
            touch(MotionEvent.ACTION_DOWN)
            touch(MotionEvent.ACTION_UP, 72f)
        }
        assertEquals(listOf("し" to true, "さ" to false, "さ" to false, "さ" to false), commits)
    }

    @Test fun releaseCanReturnToCenterOrChangeDirectionAndCancelNeverCommits() = bothKeys {
        for (end in listOf(0f, -100f)) {
            for (includeMove in listOf(false, true)) {
                touch(MotionEvent.ACTION_DOWN)
                touch(MotionEvent.ACTION_MOVE, 118f)
                if (includeMove) touch(MotionEvent.ACTION_MOVE, end)
                touch(MotionEvent.ACTION_UP, end)
            }
        }
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_MOVE, 118f)
        touch(MotionEvent.ACTION_CANCEL, 118f)
        assertEquals(listOf("さ" to false, "さ" to false, "せ" to true, "せ" to true), commits)
    }

    @Test fun unmappedReleaseCancelsThePreviewAndAllowsTheNextTap() = bothKeys {
        for (moveFirst in listOf(false, true)) {
            touch(MotionEvent.ACTION_DOWN)
            if (moveFirst) touch(MotionEvent.ACTION_MOVE, 100f)
            touch(MotionEvent.ACTION_UP, up = -100f)
        }
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_UP)
        assertEquals(listOf("さ" to false), commits)
        assertEquals(2, cancellations)
    }

    @Test fun releaseUsesTheShapeAtPressTime() = bothKeys {
        config = config.copy(flickThresholdShape = FlickThresholdShape.Rectangular)
        touch(MotionEvent.ACTION_DOWN)
        config = config.copy(flickThresholdShape = FlickThresholdShape.Radial)
        touch(MotionEvent.ACTION_UP, 60f, 55f)
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_UP, 60f, 55f)
        assertEquals(listOf("さ" to false, "し" to true), commits)
    }

    @Test fun rotatedKeyUsesLocalDisplacementAtRelease() {
        val key = crossKey().apply { rotation = 90f }
        key.touch(MotionEvent.ACTION_DOWN)
        key.touch(MotionEvent.ACTION_UP, up = 100f)
        assertEquals(listOf("し" to true), commits)
    }

    @Test fun longPressKeepsItsOwnSelection() {
        val key = crossKey()
        key.touch(MotionEvent.ACTION_DOWN)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
        key.touch(MotionEvent.ACTION_UP, 120f)
        assertEquals(listOf("ざ" to false), commits)
    }
}

package com.kazumaproject.custom_keyboard.controller

import android.app.Activity
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.widget.Button
import android.widget.FrameLayout
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.domain.flick.GestureSessionConfig
import com.kazumaproject.core.domain.flick.GestureSessionConfigSource
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.custom_keyboard.view.TfbiFlickDirection
import com.kazumaproject.custom_keyboard.view.TfbiFlickPopupView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FlickLongPressInputControllerPopupModeTest {

    @Test
    fun switchesToLongPressPanelOnlyAfterHoldAndBackToFlickWhenDirectionChanges() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val context = ContextThemeWrapper(
            activity,
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar
        )
        val root = FrameLayout(context)
        activity.setContentView(root)
        activity.window.decorView.layout(0, 0, 1080, 2400)
        root.measure(exactly(1080), exactly(2400))
        root.layout(0, 0, 1080, 2400)
        val button = Button(context)
        root.addView(button, FrameLayout.LayoutParams(180, 150))
        button.layout(300, 1500, 480, 1650)

        val controller = FlickLongPressInputController(
            context,
            GestureSessionConfigSource {
                GestureSessionConfig(
                    settingsRevision = 1L,
                    flickSensitivity = 100,
                    flickThresholdPx = 20f,
                    longPressTimeoutMillis = 300L
                )
            }
        )
        controller.applyPopupViewStyle(PopupViewStyle(100, 20f, skinId = KeyboardSkinId.CUPERTINO_CLASSIC))
        controller.attach(
            button,
            normalMap = mapOf(TfbiFlickDirection.TAP to ".", TfbiFlickDirection.RIGHT to "う"),
            longPressMap = mapOf(TfbiFlickDirection.TAP to "hold")
        )

        button.dispatch(MotionEvent.ACTION_DOWN, 40f, 40f)
        assertEquals(TfbiFlickPopupView.PresentationMode.FLICK, presentationMode(controller))

        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
        assertEquals(TfbiFlickPopupView.PresentationMode.LONG_PRESS, presentationMode(controller))

        button.dispatch(MotionEvent.ACTION_MOVE, 140f, 40f)
        assertEquals(TfbiFlickPopupView.PresentationMode.FLICK, presentationMode(controller))

        button.dispatch(MotionEvent.ACTION_UP, 140f, 40f)
        controller.cancel()
        activity.finish()
    }

    @Test
    fun cancelClearsAttachedViewListenerAnchorProviderAndPopup() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val context = ContextThemeWrapper(
            activity,
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar
        )
        val root = FrameLayout(context)
        activity.setContentView(root)
        activity.window.decorView.layout(0, 0, 1080, 2400)
        root.measure(exactly(1080), exactly(2400))
        root.layout(0, 0, 1080, 2400)
        val button = Button(context)
        root.addView(button, FrameLayout.LayoutParams(180, 150))
        button.layout(300, 1500, 480, 1650)

        val commits = mutableListOf<String>()
        val controller = FlickLongPressInputController(
            context,
            GestureSessionConfigSource {
                GestureSessionConfig(
                    settingsRevision = 1L,
                    flickSensitivity = 100,
                    flickThresholdPx = 20f,
                    longPressTimeoutMillis = 300L
                )
            }
        ).apply {
            setPopupWindowAnchorProvider { root }
            listener = object : FlickLongPressInputController.Listener {
                override fun onPress(character: String) = Unit
                override fun onCommit(character: String, isFlick: Boolean) {
                    commits += character
                }
            }
            attach(
                button,
                normalMap = mapOf(TfbiFlickDirection.TAP to "a", TfbiFlickDirection.LEFT to "ax"),
                longPressMap = mapOf(TfbiFlickDirection.TAP to "A", TfbiFlickDirection.LEFT to "Ax"),
            )
        }

        // Start a touch + long-press popup, then cancel mid-gesture.
        button.dispatch(MotionEvent.ACTION_DOWN, 40f, 40f)
        controller.cancel()
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        button.dispatch(MotionEvent.ACTION_UP, 40f, 40f)

        assertEquals(emptyList<String>(), commits)
        assertNull(controller.listener)
        assertNull(fieldValue(controller, "attachedView"))
        assertNull(fieldValue(controller, "popupWindowAnchorProvider"))
        assertNull(fieldValue(controller, "popupWindow"))
        assertNull(fieldValue(controller, "popupView"))
        activity.finish()
    }

    @Test
    fun ignoresStrayMoveAndUpAfterActionCancelAndDetachesOldViewOnReattach() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val context = ContextThemeWrapper(
            activity,
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar
        )
        val root = FrameLayout(context)
        activity.setContentView(root)
        activity.window.decorView.layout(0, 0, 1080, 2400)
        root.measure(exactly(1080), exactly(2400))
        root.layout(0, 0, 1080, 2400)
        val firstButton = Button(context)
        val secondButton = Button(context)
        root.addView(firstButton, FrameLayout.LayoutParams(180, 150))
        root.addView(secondButton, FrameLayout.LayoutParams(180, 150))
        firstButton.layout(100, 1500, 280, 1650)
        secondButton.layout(300, 1500, 480, 1650)

        val commits = mutableListOf<String>()
        val controller = FlickLongPressInputController(
            context,
            GestureSessionConfigSource {
                GestureSessionConfig(
                    settingsRevision = 1L,
                    flickSensitivity = 100,
                    flickThresholdPx = 20f,
                    longPressTimeoutMillis = 300L
                )
            }
        ).apply {
            listener = object : FlickLongPressInputController.Listener {
                override fun onPress(character: String) = Unit
                override fun onCommit(character: String, isFlick: Boolean) {
                    commits += character
                }
            }
            attach(
                firstButton,
                normalMap = mapOf(TfbiFlickDirection.TAP to "a", TfbiFlickDirection.LEFT to "ax"),
                longPressMap = mapOf(TfbiFlickDirection.TAP to "A", TfbiFlickDirection.LEFT to "Ax"),
            )
        }

        // ACTION_CANCEL followed by stray MOVE + delay + UP must not commit or reschedule long-press.
        firstButton.dispatch(MotionEvent.ACTION_DOWN, 90f, 75f)
        firstButton.dispatch(MotionEvent.ACTION_CANCEL, 90f, 75f)
        firstButton.dispatch(MotionEvent.ACTION_MOVE, 10f, 75f)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        firstButton.dispatch(MotionEvent.ACTION_UP, 10f, 75f)
        assertEquals(emptyList<String>(), commits)

        // Re-attaching to a second view cancels pending callbacks and removes the touch listener on the first view.
        firstButton.dispatch(MotionEvent.ACTION_DOWN, 90f, 75f)
        controller.attach(
            secondButton,
            normalMap = mapOf(TfbiFlickDirection.TAP to "b", TfbiFlickDirection.LEFT to "bx"),
            longPressMap = mapOf(TfbiFlickDirection.TAP to "B", TfbiFlickDirection.LEFT to "Bx"),
        )
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        firstButton.dispatch(MotionEvent.ACTION_UP, 90f, 75f)
        assertEquals(emptyList<String>(), commits)

        secondButton.dispatch(MotionEvent.ACTION_DOWN, 90f, 75f)
        secondButton.dispatch(MotionEvent.ACTION_MOVE, 10f, 75f)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
        secondButton.dispatch(MotionEvent.ACTION_UP, 10f, 75f)
        assertEquals(listOf("Bx"), commits)

        controller.cancel()
        activity.finish()
    }

    private fun fieldValue(controller: FlickLongPressInputController, name: String): Any? =
        FlickLongPressInputController::class.java.getDeclaredField(name)
            .apply { isAccessible = true }
            .get(controller)

    private fun presentationMode(controller: FlickLongPressInputController): TfbiFlickPopupView.PresentationMode {
        val popup = FlickLongPressInputController::class.java.getDeclaredField("popupView")
            .apply { isAccessible = true }
            .get(controller) as TfbiFlickPopupView
        return TfbiFlickPopupView::class.java.getDeclaredField("presentationMode")
            .apply { isAccessible = true }
            .get(popup) as TfbiFlickPopupView.PresentationMode
    }

    private fun exactly(size: Int) = android.view.View.MeasureSpec.makeMeasureSpec(size, android.view.View.MeasureSpec.EXACTLY)

    private fun android.view.View.dispatch(action: Int, x: Float, y: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now + 1, action, x, y, 0)
        dispatchTouchEvent(event)
        event.recycle()
    }
}

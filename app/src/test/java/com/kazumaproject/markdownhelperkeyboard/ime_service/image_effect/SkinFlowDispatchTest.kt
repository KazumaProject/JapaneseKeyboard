package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.preference.PreferenceManager
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard.SplitKeyboardBody
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h700dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkinFlowDispatchTest {
    private val owner = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = owner.get()
    private val split = SplitKeyboardBody(activity, 240, 180)
    private val origin = IntArray(2)
    private val popup get() = shadowOf(activity.application).latestPopupWindow

    @After fun tearDown() = owner.close()

    private fun attach(skin: KeyboardSkinId, clickable: Boolean = true) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
        prefs.edit().putString(KeyboardSkinId.PREFERENCE_KEY, skin.preferenceValue).apply()
        SkinFlowSettings(skin, outside = false).save(prefs)
        val body = InkTouchDispatchFrameLayout(activity)
        body.addView(View(activity).apply {
            id = R.id.floating_keyboard_background_container
            isClickable = clickable
        })
        split.addView(body)
        activity.setContentView(FrameLayout(activity).apply {
            addView(split, FrameLayout.LayoutParams(120, 80).apply { leftMargin = 20; topMargin = 40 })
        })
        shadowOf(Looper.getMainLooper()).idle()
        split.getLocationOnScreen(origin)
    }

    private fun send(action: Int, vararg positions: Pair<Float, Float>): Boolean {
        val properties = Array(positions.size) { i -> MotionEvent.PointerProperties().apply { id = i } }
        val coords = Array(positions.size) { i ->
            MotionEvent.PointerCoords().apply {
                x = origin[0] + positions[i].first
                y = origin[1] + positions[i].second
            }
        }
        val event = MotionEvent.obtain(
            0L, 0L, action, positions.size, properties, coords, 0, 0, 1f, 1f, 0, 0, 0, 0
        )
        event.offsetLocation(-origin[0].toFloat(), -origin[1].toFloat())
        return try { split.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    @Test fun unhandledDownDoesNotLeaveAnEffectWindowWaitingForUp() {
        attach(KeyboardSkinId.INDIGO_INK, clickable = false)
        assertFalse(send(MotionEvent.ACTION_DOWN, 60f to 40f))
        send(MotionEvent.ACTION_UP, 60f to 40f)
        assertFalse(popup?.isShowing == true)
    }

    @Test fun insideOnlyInkRemainsWithinTheResizedPanelAndExpires() {
        attach(KeyboardSkinId.INDIGO_INK)
        assertTrue(send(MotionEvent.ACTION_DOWN, 114f to 72f))
        assertTrue(send(MotionEvent.ACTION_UP, 114f to 72f))
        val window = requireNotNull(popup)
        val bounds = drawnBounds()
        assertFalse(bounds.isEmpty)
        assertTrue(bounds.toString(), Rect(0, 0, split.width, split.height).contains(bounds))
        val layer = window.contentView as SkinFlowView
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(layer.lifetimeMs + 200))
        assertFalse(window.isShowing)
    }

    @Test fun secondFingerReboundAppearsAtItsScaledScreenPosition() {
        attach(KeyboardSkinId.RAMUNE_GUMMY)
        val first = 12f to 12f
        val second = 90f to 54f
        val secondIndex = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        assertTrue(send(MotionEvent.ACTION_DOWN, first))
        assertTrue(send(MotionEvent.ACTION_POINTER_DOWN or secondIndex, first, second))
        assertTrue(send(MotionEvent.ACTION_POINTER_UP or secondIndex, first, second))
        // Only the released finger produces bubbles.
        val bounds = drawnBounds()
        assertFalse(bounds.isEmpty)
        assertTrue(bounds.toString(), Rect(60, 22, 120, 80).contains(bounds))
        send(MotionEvent.ACTION_UP, first)
    }

    private fun drawnBounds(): Rect {
        val layer = requireNotNull(popup).contentView as SkinFlowView
        layer.layout(0, 0, 400, 700)
        val offset = IntArray(2).also(layer::getLocationOnScreen)
        val image = Bitmap.createBitmap(400, 700, Bitmap.Config.ARGB_8888)
        ShadowSystemClock.advanceBy(Duration.ofMillis(120))
        layer.draw(Canvas(image))
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        val bounds = Rect()
        for (y in 0 until image.height) for (x in 0 until image.width) {
            if (pixels[y * image.width + x] ushr 24 != 0) bounds.union(x, y, x + 1, y + 1)
        }
        bounds.offset(offset[0] - origin[0], offset[1] - origin[1])
        return bounds
    }
}

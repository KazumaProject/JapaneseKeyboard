package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.preference.PreferenceManager
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard.SplitKeyboardBody
import com.kazumaproject.tenkey.R as TenKeyR
import org.junit.After
import org.junit.Assert.assertEquals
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
class KeyGestureDispatchTest {
    private val owner = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = owner.get()
    private val host = InkTouchDispatchFrameLayout(activity)
    private val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
    private val board = Rect(16, 48, 336, 208)
    private val actions = mutableListOf<Int>()
    private val first = 60f to 92f
    private val second = 288f to 92f
    private var downTime = 0L

    @After fun tearDown() = owner.close()

    private fun attach(id: KeyboardSkinId, floating: Boolean = false, deleteOnRight: Boolean = false) {
        prefs.edit().putString(KeyboardSkinId.PREFERENCE_KEY, id.preferenceValue).apply()
        SkinFlowSettings(id).save(prefs)
        val skin = requireNotNull(KeyboardSkinRegistry.find(id))
        fun boardParams() = FrameLayout.LayoutParams(board.width(), board.height()).apply {
            leftMargin = board.left
            topMargin = board.top
        }
        // The IME backdrop includes the candidate row; only the effect container is key-sized.
        host.addView(View(activity).apply {
            this.id = if (floating) R.id.floating_keyboard_background_container else R.id.keyboard_background_container
        }, 352, 224)
        host.addView(View(activity).apply {
            this.id = if (floating) R.id.floating_keyboard_touch_effect_container else R.id.keyboard_touch_effect_container
        }, boardParams())
        host.addView(View(activity).apply {
            this.id = R.id.suggestionView_parent
            isClickable = true
        }, 352, board.top)
        val keys = object : FrameLayout(activity) {
            // Keep real skin backgrounds for hit testing, but render only the gesture layer.
            override fun dispatchDraw(canvas: Canvas) = Unit
            override fun onTouchEvent(event: MotionEvent): Boolean {
                actions += event.actionMasked
                return true
            }
        }
        for (left in listOf(12, 240)) {
            keys.addView(View(activity).apply {
                if (deleteOnRight && left == 240) this.id = TenKeyR.id.key_delete
                background = skin.keyDrawable(resources)
            },
                FrameLayout.LayoutParams(64, 56).apply { leftMargin = left; topMargin = 16 })
        }
        host.addView(keys, boardParams())
        activity.setContentView(host, FrameLayout.LayoutParams(352, 224))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun send(action: Int, point: Pair<Float, Float>, other: Pair<Float, Float>? = null) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val points = listOfNotNull(point, other)
        val ids = Array(points.size) { i -> MotionEvent.PointerProperties().apply { id = if (i == 0) 7 else 3 } }
        val coords = Array(points.size) { i ->
            MotionEvent.PointerCoords().apply { x = points[i].first; y = points[i].second }
        }
        val event = MotionEvent.obtain(downTime, now, action, points.size, ids, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        try { assertTrue(host.dispatchTouchEvent(event)) } finally { event.recycle() }
    }

    private fun drawnBounds(afterMs: Long = 64): Rect {
        ShadowSystemClock.advanceBy(Duration.ofMillis(afterMs))
        val image = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
        host.draw(Canvas(image))
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        val bounds = Rect()
        for (y in 0 until image.height) for (x in 0 until image.width) {
            if (pixels[y * image.width + x] ushr 24 != 0) bounds.union(x, y, x + 1, y + 1)
        }
        return bounds
    }

    @Test fun candyFollowsTheFingerAndCancelClearsItWithoutConsumingInput() {
        attach(KeyboardSkinId.HIKIAME, floating = true)
        send(MotionEvent.ACTION_DOWN, first)
        val start = drawnBounds()
        assertTrue(start.contains(60, 92))
        send(MotionEvent.ACTION_MOVE, 190f to 92f)
        val stretched = drawnBounds()
        assertTrue(stretched.toString(), stretched.right > 175 && stretched.left <= 60)
        send(MotionEvent.ACTION_CANCEL, 190f to 92f)
        assertTrue(drawnBounds().isEmpty)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL), actions)
    }

    @Test fun releasingOnePointerLeavesOnlyTheHeldKeyAfterTheSplashExpires() {
        attach(KeyboardSkinId.HIKIAME)
        send(MotionEvent.ACTION_DOWN, first)
        val index = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(MotionEvent.ACTION_POINTER_DOWN or index, first, second)
        val both = drawnBounds()
        assertTrue(both.contains(60, 92) && both.contains(288, 92))
        send(MotionEvent.ACTION_POINTER_UP or index, first, second)
        val held = drawnBounds(900)
        assertTrue(held.toString(), held.contains(60, 92) && held.right < board.centerX())
        send(MotionEvent.ACTION_UP, first)
        assertFalse(drawnBounds().isEmpty)
        assertTrue(drawnBounds(1300).isEmpty)
    }

    @Test fun upwardCutStaysOffTheCandidateRowAndStopsOnDetach() {
        attach(KeyboardSkinId.ISSEN)
        send(MotionEvent.ACTION_DOWN, 60f to 22f)
        send(MotionEvent.ACTION_UP, 60f to 22f)
        assertTrue(drawnBounds().isEmpty)
        send(MotionEvent.ACTION_DOWN, first)
        send(MotionEvent.ACTION_UP, 60f to 4f)
        val cut = drawnBounds()
        assertFalse(cut.isEmpty)
        assertTrue(cut.toString(), board.contains(cut))
        assertFalse(shadowOf(activity.application).latestPopupWindow?.isShowing == true)
        activity.setContentView(View(activity))
        assertTrue(drawnBounds().isEmpty)
    }

    @Test fun deletionKeepsTheSameSourceWhenThePreviousStrokeAgesOut() {
        attach(KeyboardSkinId.ISSEN, deleteOnRight = true)
        send(MotionEvent.ACTION_DOWN, first)
        send(MotionEvent.ACTION_UP, first)
        assertTrue(drawnBounds(1200).isEmpty)
        send(MotionEvent.ACTION_DOWN, second)
        send(MotionEvent.ACTION_UP, second)
        val start = drawnBounds(24)
        val middle = drawnBounds(96)
        assertTrue(start.toString(), !start.isEmpty && start.centerX() < board.centerX())
        assertTrue(middle.toString(), !middle.isEmpty && middle.centerX() < board.centerX())
    }

    @Test fun candidateAndKeyRoutingAgreeWithVisualsWhenWindowOriginChanges() {
        attach(KeyboardSkinId.ISSEN)
        val origin = IntArray(2)
        host.getLocationOnScreen(origin)
        val candidates = mutableListOf<Int>()
        host.findViewById<View>(R.id.suggestionView_parent).setOnTouchListener { _, event ->
            candidates += event.actionMasked
            true
        }
        host.fallbackTouchTargetProvider = { host.getChildAt(host.childCount - 1) }
        host.fallbackTouchExclusion = { _, y -> y < origin[1] + board.top }

        fun tap(y: Float, staleOffset: Float) {
            val now = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(now, now, action, origin[0] + first.first, origin[1] + y, 0)
                event.offsetLocation(-origin[0].toFloat(), staleOffset - origin[1])
                try { assertTrue(host.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
        }

        tap(22f, 70f)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), candidates)
        assertTrue(actions.isEmpty())
        assertTrue(drawnBounds().isEmpty)
        tap(first.second, -70f)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), actions)
        assertFalse(drawnBounds().isEmpty)
    }

    @Test fun issenKeepsThePressedFaceWithSlashesOff() = checkKeyFeedback(KeyboardSkinId.ISSEN)

    @Test fun hikiameKeepsThePressedFaceAndReboundWithRibbonsOff() = checkKeyFeedback(KeyboardSkinId.HIKIAME)

    private fun checkKeyFeedback(id: KeyboardSkinId) {
        attach(id)
        val key = (host.getChildAt(host.childCount - 1) as FrameLayout).getChildAt(0)
        fun drawKey() = Bitmap.createBitmap(key.width, key.height, Bitmap.Config.ARGB_8888).also {
            key.draw(Canvas(it))
        }
        val idle = drawKey()
        for (enabled in listOf(false, true)) {
            SkinFlowSettings(id, showMotifs = enabled).save(prefs)
            send(MotionEvent.ACTION_DOWN, first)
            key.isPressed = true
            assertFalse(idle.sameAs(drawKey()))
            send(MotionEvent.ACTION_MOVE, 120f to 92f)
            send(MotionEvent.ACTION_UP, 120f to 92f)
            key.isPressed = false
            assertEquals(enabled, !drawnBounds(90).isEmpty)
            assertEquals(id == KeyboardSkinId.HIKIAME, !idle.sameAs(drawKey()))
            assertTrue(drawnBounds(1300).isEmpty)
            assertTrue(idle.sameAs(drawKey()))
        }
    }

    @Test fun switchingEffectsOffRemovesAnActiveCutOnTheNextPress() {
        attach(KeyboardSkinId.ISSEN)
        send(MotionEvent.ACTION_DOWN, first)
        send(MotionEvent.ACTION_UP, first)
        assertFalse(drawnBounds().isEmpty)
        SkinFlowSettings(KeyboardSkinId.ISSEN, showMotifs = false).save(prefs)
        send(MotionEvent.ACTION_DOWN, second)
        send(MotionEvent.ACTION_UP, second)
        assertTrue(drawnBounds().isEmpty)
        assertEquals(4, actions.size)
    }

    @Test fun keyGestureThemesAndCandyReboundWorkWithSystemAnimatorsDisabled() {
        val setter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
        setter.isAccessible = true
        val previous = ValueAnimator.getDurationScale()
        setter.invoke(null, 0f)
        try {
            assertFalse(ValueAnimator.areAnimatorsEnabled())
            checkKeyFeedback(KeyboardSkinId.ISSEN)
            host.removeAllViews()
            actions.clear()
            checkKeyFeedback(KeyboardSkinId.HIKIAME)
        } finally {
            setter.invoke(null, previous)
        }
    }

    @Test fun scaledChildPanelMapsKeyGesturesToActualScaledBounds() {
        prefs.edit().putString(KeyboardSkinId.PREFERENCE_KEY, KeyboardSkinId.ISSEN.preferenceValue).apply()
        SkinFlowSettings(KeyboardSkinId.ISSEN).save(prefs)
        val skin = requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.ISSEN))
        val scaledBody = SplitKeyboardBody(activity, 320, 160)
        val inner = object : FrameLayout(activity) {
            override fun dispatchDraw(canvas: Canvas) = Unit
            override fun onTouchEvent(event: MotionEvent): Boolean = true
        }
        // Key sits at the far right of the unscaled 320px layout -> scales to [120..152] in 160px panel.
        inner.addView(View(activity).apply {
            background = skin.keyDrawable(resources)
        }, FrameLayout.LayoutParams(64, 56).apply { leftMargin = 240; topMargin = 20 })
        scaledBody.addView(inner)
        host.addView(View(activity).apply {
            id = R.id.floating_keyboard_touch_effect_container
        }, FrameLayout.LayoutParams(160, 80))
        host.addView(scaledBody, FrameLayout.LayoutParams(160, 80))
        activity.setContentView(host, FrameLayout.LayoutParams(160, 80))
        shadowOf(Looper.getMainLooper()).idle()

        // Tap inside the scaled right-hand key (~136, 24).
        send(MotionEvent.ACTION_DOWN, 136f to 24f)
        send(MotionEvent.ACTION_UP, 136f to 24f)
        val bounds = drawnBounds(48)
        assertFalse("Scaled child key must still trigger gesture effect", bounds.isEmpty)
        assertTrue("Effect should appear on right side of scaled panel: $bounds", bounds.centerX() > 80)
    }
}

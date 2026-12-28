package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.preference.PreferenceManager
import com.kazumaproject.core.R as CoreR
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.core.ui.skin.SkinPopupWindowHost
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard.SplitKeyboardBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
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
        (split.parent as? ViewGroup)?.removeView(split)
        split.removeAllViews()
        val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
        prefs.edit().putString(KeyboardSkinId.PREFERENCE_KEY, skin.preferenceValue).apply()
        SkinFlowSettings(skin, outside = !skin.isInk).save(prefs)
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

    private fun inkBoundsAfterBatchedTurn(delayMs: Long): Rect {
        attach(KeyboardSkinId.INDIGO_INK)
        assertTrue(send(MotionEvent.ACTION_DOWN, 16f to 40f))
        val start = SystemClock.uptimeMillis()
        ShadowSystemClock.advanceBy(Duration.ofMillis(delayMs))
        // Only the historical coordinate reaches the far side of the scaled panel.
        val y = origin[1] + 40f
        val move = MotionEvent.obtain(start, start + 8L, MotionEvent.ACTION_MOVE, origin[0] + 94f, y, 0)
        try {
            move.addBatch(start + 16L, origin[0] + 16f, y, 1f, 1f, 0)
            move.offsetLocation(-origin[0].toFloat(), -origin[1].toFloat())
            assertTrue(split.dispatchTouchEvent(move))
        } finally {
            move.recycle()
        }
        assertTrue(send(MotionEvent.ACTION_UP, 16f to 40f))
        return drawnBounds()
    }

    @Test fun inkFollowsTheTurnWithinABatchedMove() {
        val bounds = inkBoundsAfterBatchedTurn(16L)
        assertTrue(bounds.toString(), bounds.contains(94, 40))
    }

    @Test fun inkSkipsStaleHistoryAfterADispatchDelay() {
        val bounds = inkBoundsAfterBatchedTurn(200L)
        assertTrue(bounds.toString(), bounds.contains(16, 40))
        assertFalse(bounds.toString(), bounds.contains(94, 40))
    }

    @Test fun hiddenMotifsLeavePressFeedbackAndGummyReboundWithoutAnEffectWindow() {
        attach(KeyboardSkinId.RAMUNE_GUMMY)
        // Drive frames manually after layout so the rebound does not finish in a single idle().
        ShadowChoreographer.setPaused(true)
        val main = shadowOf(Looper.getMainLooper())
        val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
        val key = split.findViewById<View>(R.id.floating_keyboard_background_container)
        fun render() = Bitmap.createBitmap(key.width, key.height, Bitmap.Config.ARGB_8888).also {
            key.draw(Canvas(it))
        }
        for (id in listOf(KeyboardSkinId.RAMUNE_GUMMY, KeyboardSkinId.SUMIRE_BLOOM, KeyboardSkinId.FIREFLY_NIGHT)) {
            prefs.edit().putString(KeyboardSkinId.PREFERENCE_KEY, id.preferenceValue).apply()
            SkinFlowSettings(id, showMotifs = false).save(prefs)
            key.background = requireNotNull(KeyboardSkinRegistry.find(id)).keyDrawable(activity.resources)
            val idle = render()
            assertTrue(send(MotionEvent.ACTION_DOWN, 60f to 40f))
            // The test panel is a ViewGroup that defers its child's pressed state.
            main.idleFor(Duration.ofMillis(ViewConfiguration.getTapTimeout().toLong()))
            assertTrue(id.name, key.isPressed)
            assertFalse(popup?.isShowing == true)
            assertFalse(id.name, idle.sameAs(render()))
            assertTrue(send(MotionEvent.ACTION_UP, 60f to 40f))
            repeat(10) { main.idleFor(Duration.ofMillis(16)) }
            assertFalse(popup?.isShowing == true)
            assertFalse(key.isPressed)
            if (id == KeyboardSkinId.RAMUNE_GUMMY) {
                assertFalse("Gummy rebound", idle.sameAs(render()))
                repeat(40) { main.idleFor(Duration.ofMillis(16)) }
            }
            assertTrue(id.name, idle.sameAs(render()))
        }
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

    @Test fun allFlowThemesAndKeySpringsAnimateWithSystemAnimatorsDisabled() {
        val setter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
        setter.isAccessible = true
        val previous = ValueAnimator.getDurationScale()
        setter.invoke(null, 0f)
        try {
            assertFalse(ValueAnimator.areAnimatorsEnabled())
            for (skin in listOf(
                KeyboardSkinId.SUMIRE_BLOOM,
                KeyboardSkinId.FIREFLY_NIGHT,
                KeyboardSkinId.RAMUNE_GUMMY,
                KeyboardSkinId.INDIGO_INK,
                KeyboardSkinId.NIGHT_SAKURA,
                KeyboardSkinId.JADE_INK,
                KeyboardSkinId.INK_CUSTOM,
            )) {
                attach(skin)
                assertTrue(skin.name, send(MotionEvent.ACTION_DOWN, 60f to 40f))
                assertTrue(skin.name, send(MotionEvent.ACTION_UP, 60f to 40f))
                val window = requireNotNull(popup) { "Popup must open for $skin with animators disabled" }
                assertTrue(skin.name, window.isShowing)
                val bounds = drawnBounds()
                assertFalse("Effect pixels must draw for $skin with animators disabled", bounds.isEmpty)
            }
        } finally {
            setter.invoke(null, previous)
        }
    }

    @Test fun subWindowHostUsesSubPanelAndApplicationWindowToken() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
        prefs.edit().putString(KeyboardSkinId.PREFERENCE_KEY, KeyboardSkinId.SUMIRE_BLOOM.preferenceValue).apply()
        SkinFlowSettings(KeyboardSkinId.SUMIRE_BLOOM).save(prefs)

        val appToken = Binder()
        val subWindowToken = Binder()
        val imeWindowView = object : View(activity) {
            override fun getWindowToken(): IBinder = appToken
            override fun getApplicationWindowToken(): IBinder = appToken
        }
        val body = InkTouchDispatchFrameLayout(activity)
        body.addView(View(activity).apply {
            id = R.id.floating_keyboard_background_container
            isClickable = true
        }, FrameLayout.LayoutParams(160, 120))

        val hostPanel = object : FrameLayout(activity), SkinPopupWindowHost {
            override var applicationWindowView: View? = imeWindowView
        }
        hostPanel.addView(body, FrameLayout.LayoutParams(160, 120))
        activity.setContentView(FrameLayout(activity).apply {
            addView(imeWindowView, FrameLayout.LayoutParams(1, 1))
            addView(hostPanel, FrameLayout.LayoutParams(160, 120).apply { leftMargin = 20; topMargin = 40 })
        })
        shadowOf(Looper.getMainLooper()).idle()

        // Simulate TYPE_APPLICATION_PANEL sub-window where windowToken != applicationWindowToken.
        val attachInfo = ReflectionHelpers.getField<Any>(body, "mAttachInfo")
        val originalWindowToken = ReflectionHelpers.getField<IBinder?>(attachInfo, "mWindowToken")
        val originalPanelParentToken = ReflectionHelpers.getField<IBinder?>(attachInfo, "mPanelParentWindowToken")
        ReflectionHelpers.setField(attachInfo, "mWindowToken", subWindowToken)
        ReflectionHelpers.setField(attachInfo, "mPanelParentWindowToken", appToken)

        val pos = IntArray(2).also(body::getLocationOnScreen)
        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, pos[0] + 60f, pos[1] + 50f, 0)
        down.offsetLocation(-pos[0].toFloat(), -pos[1].toFloat())
        val up = MotionEvent.obtain(0L, 16L, MotionEvent.ACTION_UP, pos[0] + 60f, pos[1] + 50f, 0)
        up.offsetLocation(-pos[0].toFloat(), -pos[1].toFloat())
        try {
            assertEquals(subWindowToken, body.windowToken)
            assertEquals(appToken, body.applicationWindowToken)
            assertTrue(body.dispatchTouchEvent(down))
            assertTrue(body.dispatchTouchEvent(up))
            val window = requireNotNull(popup)
            assertTrue(window.isShowing)
            assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL, window.windowLayoutType)
            assertTrue(window.isLaidOutInScreen)
            val lp = window.contentView.rootView.layoutParams as WindowManager.LayoutParams
            assertEquals("Popup must attach to IME application token, not panel sub-window token", appToken, lp.token)
            assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL, lp.type)
        } finally {
            down.recycle()
            up.recycle()
            ReflectionHelpers.setField(attachInfo, "mWindowToken", originalWindowToken)
            ReflectionHelpers.setField(attachInfo, "mPanelParentWindowToken", originalPanelParentToken)
        }
    }

    @Test fun externalPopupDismissalRecoversAndDefaultSkinClearsFeedbackTag() {
        attach(KeyboardSkinId.SUMIRE_BLOOM)
        assertTrue(send(MotionEvent.ACTION_DOWN, 60f to 40f))
        assertTrue(send(MotionEvent.ACTION_UP, 60f to 40f))
        val firstPopup = requireNotNull(popup)
        assertTrue(firstPopup.isShowing)
        assertNotNull(split.rootView.getTag(CoreR.id.skin_key_feedback))

        // Simulate framework dismissing the overlay window externally.
        firstPopup.dismiss()
        assertFalse(firstPopup.isShowing)
        assertTrue(send(MotionEvent.ACTION_DOWN, 60f to 40f))
        assertTrue(send(MotionEvent.ACTION_UP, 60f to 40f))
        val recoveredPopup = requireNotNull(popup)
        assertTrue(recoveredPopup.isShowing)
        assertFalse(drawnBounds().isEmpty)

        // Switching to a non-flow skin clears the feedback tag and dismisses the overlay.
        val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
        prefs.edit().putString(KeyboardSkinId.PREFERENCE_KEY, KeyboardSkinId.DEFAULT.preferenceValue).apply()
        assertTrue(send(MotionEvent.ACTION_DOWN, 60f to 40f))
        assertTrue(send(MotionEvent.ACTION_UP, 60f to 40f))
        assertFalse(recoveredPopup.isShowing)
        assertNull(split.rootView.getTag(CoreR.id.skin_key_feedback))
    }

    @Test fun skinInkSurfaceDetachClearsPendingSamples() {
        val surface = SkinInkSurface(
            context = activity,
            settings = SkinFlowSettings(KeyboardSkinId.INDIGO_INK),
            lifetimeMs = 1600L,
            onEmpty = {},
            onFailure = {},
        )
        val container = FrameLayout(activity)
        container.addView(surface, FrameLayout.LayoutParams(200, 200))
        activity.setContentView(container)
        shadowOf(Looper.getMainLooper()).idle()
        surface.add(40f, 40f, Rect(0, 0, 200, 200), true, 0, false, 100L)
        container.removeView(surface)
        shadowOf(Looper.getMainLooper()).idle()
        val pendingField = SkinInkSurface::class.java.getDeclaredField("pending").apply { isAccessible = true }
        val pending = pendingField.get(surface) as ArrayDeque<*>
        assertTrue(pending.isEmpty())
    }

    @Test fun subWindowHostWithoutPopupHostAncestorFallsBackToApplicationTokenWrapper() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
        prefs.edit().putString(KeyboardSkinId.PREFERENCE_KEY, KeyboardSkinId.FIREFLY_NIGHT.preferenceValue).apply()
        SkinFlowSettings(KeyboardSkinId.FIREFLY_NIGHT).save(prefs)

        val appToken = Binder()
        val subWindowToken = Binder()
        val body = InkTouchDispatchFrameLayout(activity)
        body.addView(View(activity).apply {
            id = R.id.floating_keyboard_background_container
            isClickable = true
        }, FrameLayout.LayoutParams(160, 120))
        activity.setContentView(FrameLayout(activity).apply {
            addView(body, FrameLayout.LayoutParams(160, 120).apply { leftMargin = 20; topMargin = 40 })
        })
        shadowOf(Looper.getMainLooper()).idle()

        val attachInfo = ReflectionHelpers.getField<Any>(body, "mAttachInfo")
        val originalWindowToken = ReflectionHelpers.getField<IBinder?>(attachInfo, "mWindowToken")
        val originalPanelParentToken = ReflectionHelpers.getField<IBinder?>(attachInfo, "mPanelParentWindowToken")
        ReflectionHelpers.setField(attachInfo, "mWindowToken", subWindowToken)
        ReflectionHelpers.setField(attachInfo, "mPanelParentWindowToken", appToken)

        val pos = IntArray(2).also(body::getLocationOnScreen)
        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, pos[0] + 60f, pos[1] + 50f, 0)
        down.offsetLocation(-pos[0].toFloat(), -pos[1].toFloat())
        val up = MotionEvent.obtain(0L, 16L, MotionEvent.ACTION_UP, pos[0] + 60f, pos[1] + 50f, 0)
        up.offsetLocation(-pos[0].toFloat(), -pos[1].toFloat())
        try {
            assertTrue(body.dispatchTouchEvent(down))
            assertTrue(body.dispatchTouchEvent(up))
            val window = requireNotNull(popup)
            assertTrue(window.isShowing)
            val lp = window.contentView.rootView.layoutParams as WindowManager.LayoutParams
            assertEquals(appToken, lp.token)
            assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL, lp.type)
        } finally {
            down.recycle()
            up.recycle()
            ReflectionHelpers.setField(attachInfo, "mWindowToken", originalWindowToken)
            ReflectionHelpers.setField(attachInfo, "mPanelParentWindowToken", originalPanelParentToken)
        }
    }

    @Test
    @Config(sdk = [28], qualifiers = "w400dp-h700dp-mdpi")
    fun flowThemesStillRenderOnApi28WithSystemAnimatorsDisabled() {
        val setter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
        setter.isAccessible = true
        val previous = ValueAnimator.getDurationScale()
        setter.invoke(null, 0f)
        try {
            assertFalse(ValueAnimator.areAnimatorsEnabled())
            attach(KeyboardSkinId.SUMIRE_BLOOM)
            assertTrue(send(MotionEvent.ACTION_DOWN, 60f to 40f))
            assertTrue(send(MotionEvent.ACTION_UP, 60f to 40f))
            assertTrue(requireNotNull(popup).isShowing)
            assertFalse(drawnBounds().isEmpty)
        } finally {
            setter.invoke(null, previous)
        }
    }

    @Test fun switchingAcrossFlowGestureAndDefaultSkinsLeavesNoLingeringOverlayOrTag() {
        attach(KeyboardSkinId.SUMIRE_BLOOM)
        val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
        assertTrue(send(MotionEvent.ACTION_DOWN, 60f to 40f))
        assertTrue(send(MotionEvent.ACTION_UP, 60f to 40f))
        val bloomPopup = requireNotNull(popup)
        assertTrue(bloomPopup.isShowing)

        prefs.edit().putString(KeyboardSkinId.PREFERENCE_KEY, KeyboardSkinId.ISSEN.preferenceValue).apply()
        SkinFlowSettings(KeyboardSkinId.ISSEN).save(prefs)
        assertTrue(send(MotionEvent.ACTION_DOWN, 60f to 40f))
        assertTrue(send(MotionEvent.ACTION_UP, 60f to 40f))
        assertFalse("Switching from flow to gesture skin must dismiss popup", bloomPopup.isShowing)
        assertNotNull(split.rootView.getTag(CoreR.id.skin_key_feedback))

        prefs.edit().putString(KeyboardSkinId.PREFERENCE_KEY, KeyboardSkinId.INDIGO_INK.preferenceValue).apply()
        SkinFlowSettings(KeyboardSkinId.INDIGO_INK, outside = false).save(prefs)
        assertTrue(send(MotionEvent.ACTION_DOWN, 60f to 40f))
        assertTrue(send(MotionEvent.ACTION_UP, 60f to 40f))
        val inkPopup = requireNotNull(popup)
        assertTrue(inkPopup.isShowing)

        prefs.edit().putString(KeyboardSkinId.PREFERENCE_KEY, KeyboardSkinId.DEFAULT.preferenceValue).apply()
        assertTrue(send(MotionEvent.ACTION_DOWN, 60f to 40f))
        assertTrue(send(MotionEvent.ACTION_UP, 60f to 40f))
        assertFalse(inkPopup.isShowing)
        assertNull(split.rootView.getTag(CoreR.id.skin_key_feedback))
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

package com.kazumaproject.adaptive_keyboard

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.kazumaproject.adaptive_keyboard.geometry.AdaptiveHitTest
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.CapsuleVoronoiField
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfileCodec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVisualStyle
import com.kazumaproject.adaptive_keyboard.view.AdaptiveLayoutEditorView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdaptiveLayoutEditorTest {
    private val kind = AdaptiveLayoutKind.QWERTY
    private val settings = AdaptiveSettings.defaultFor(kind)
    private val original = AdaptivePresets.builtInProfiles(kind).first()
    private val width = 600
    private val height = 320

    private fun View.touch(action: Int, key: AdaptiveKeySpec) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, key.x * width, key.y * height, 0)
        try {
            dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun dragAndReload(destination: AdaptiveKeySpec): AdaptiveProfile {
        val editor = AdaptiveLayoutEditorView(RuntimeEnvironment.getApplication())
        editor.layout(0, 0, width, height)
        editor.bind(original, settings)
        var saved = ""
        editor.onProfileChanged = { saved = AdaptiveProfileCodec.encodeProfiles(listOf(it)) }
        editor.touch(MotionEvent.ACTION_DOWN, original.keyById("a")!!)
        editor.touch(MotionEvent.ACTION_MOVE, destination)
        editor.touch(MotionEvent.ACTION_UP, destination)
        return AdaptiveProfileCodec.decodeProfiles(saved).single()
    }

    @Test
    fun swappedLabelsMatchTouchTargetsAfterReload() {
        val k = original.keyById("k")!!
        val swapped = dragAndReload(k)
        assertEquals(k.x, swapped.keyById("a")!!.x, 0.0001f)
        for (style in AdaptiveVisualStyle.entries) {
            val strength = settings.copy(visualStyle = style).effectiveVisualMorphStrength()
            val displayed = CapsuleVoronoiField.prepare(swapped.keys, width, height, kind, strength)
            for (key in displayed.filter { it.spec.id == "a" || it.spec.id == "k" }) {
                val hit = AdaptiveHitTest.resolve(key.cx, key.cy, swapped.keys, width, height, kind)
                assertEquals("Label at ${key.cx}, ${key.cy} in $style", key.spec.id, hit?.key?.id)
            }
        }
    }

    @Test
    fun firstKeystrokePreservesTheSavedPositionAfterSwapOrDrag() {
        val k = original.keyById("k")!!
        for (destination in listOf(k, k.copy(y = k.y + 0.12f))) {
            val moved = dragAndReload(destination)
            val a = moved.keyById("a")!!
            val keyboard = AdaptiveQwertyView(RuntimeEnvironment.getApplication())
            keyboard.layout(0, 0, width, height)
            keyboard.applyState(moved, listOf(moved), settings)
            keyboard.romajiMode = false
            var saved: AdaptiveProfile? = null
            keyboard.onProfileUpdated = { saved = it }
            keyboard.touch(MotionEvent.ACTION_DOWN, a)
            keyboard.touch(MotionEvent.ACTION_UP, a)
            keyboard.flushPendingProfileUpdate()
            val after = checkNotNull(saved).keyById("a")!!
            assertEquals(a.x, after.x, 0.0001f)
            assertEquals(a.y, after.y, 0.0001f)
        }
    }
}

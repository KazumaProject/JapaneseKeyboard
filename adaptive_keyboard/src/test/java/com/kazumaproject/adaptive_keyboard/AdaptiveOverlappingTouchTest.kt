package com.kazumaproject.adaptive_keyboard

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveTenKeyView
import com.kazumaproject.core.domain.key.Key
import com.kazumaproject.core.domain.listener.FlickListener
import com.kazumaproject.core.domain.listener.QWERTYKeyListener
import com.kazumaproject.core.domain.qwerty.QWERTYKey
import com.kazumaproject.core.domain.state.GestureType
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdaptiveOverlappingTouchTest {
    private val now = SystemClock.uptimeMillis()
    private val qwertyProfile = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.QWERTY).first()
    private val released = mutableListOf<QWERTYKey>()
    private val text = StringBuilder()

    private fun View.touch(action: Int, vararg pointers: Pair<Int, AdaptiveKeySpec>, index: Int = 0) {
        val event = MotionEvent.obtain(
            now, SystemClock.uptimeMillis(), action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            pointers.size,
            pointers.map { (pointer, _) ->
                MotionEvent.PointerProperties().apply {
                    id = pointer
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }.toTypedArray(),
            pointers.map { (_, key) ->
                MotionEvent.PointerCoords().apply {
                    x = width * key.x
                    y = height * key.y
                }
            }.toTypedArray(),
            0, 0, 1f, 1f, 0, 0, 0, 0,
        )
        try {
            dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun qwerty() = AdaptiveQwertyView(RuntimeEnvironment.getApplication()).apply {
        layout(0, 0, 600, 320)
        learningSuspended = true
        setOnQWERTYKeyListener(object : QWERTYKeyListener {
            override fun onPressedQWERTYKey(qwertyKey: QWERTYKey) = Unit
            override fun onLongPressQWERTYKey(qwertyKey: QWERTYKey) = Unit
            override fun onFlickUPQWERTYKey(qwertyKey: QWERTYKey, tap: Char?, variations: List<Char>?) = Unit
            override fun onFlickDownQWERTYKey(qwertyKey: QWERTYKey, character: Char) = Unit
            override fun onReleasedQWERTYKey(qwertyKey: QWERTYKey, tap: Char?, variations: List<Char>?) {
                released += qwertyKey
                if (tap != null) text.append(tap)
            }
        })
    }

    @Test
    fun overlappingQwertyLettersAreEmittedOnceInPressOrder() {
        val k = 4 to qwertyProfile.keyById("k")!!
        val a = 8 to qwertyProfile.keyById("a")!!
        with(qwerty()) {
            touch(MotionEvent.ACTION_DOWN, k)
            touch(MotionEvent.ACTION_POINTER_DOWN, k, a, index = 1)
            touch(MotionEvent.ACTION_POINTER_UP, k, a)
            touch(MotionEvent.ACTION_UP, a)
        }
        assertEquals("ka", text.toString())
    }

    @Test
    fun overlappingShiftAndLetterConsumeShiftOnceEvenIfLetterIsReleasedFirst() {
        val shift = 4 to qwertyProfile.keyById(AdaptivePresets.KEY_ID_SHIFT)!!
        val a = 8 to qwertyProfile.keyById("a")!!
        with(qwerty()) {
            touch(MotionEvent.ACTION_DOWN, shift)
            touch(MotionEvent.ACTION_POINTER_DOWN, shift, a, index = 1)
            touch(MotionEvent.ACTION_POINTER_UP, shift, a, index = 1)
            touch(MotionEvent.ACTION_UP, shift)
            touch(MotionEvent.ACTION_DOWN, a)
            touch(MotionEvent.ACTION_UP, a)
        }
        assertEquals("Aa", text.toString())
    }

    @Test
    fun overlappingFlickAndTapUseTheirOwnPointerCoordinates() {
        val profile = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY).first()
        val ka = profile.keyById("ka")!!
        val start = 7 to ka
        val flick = 7 to ka.copy(x = ka.x - 0.14f)
        val a = 2 to profile.keyById("a")!!
        with(AdaptiveTenKeyView(RuntimeEnvironment.getApplication())) {
            layout(0, 0, 600, 320)
            learningSuspended = true
            setOnFlickListener(object : FlickListener {
                override fun onFlick(gestureType: GestureType, key: Key, char: Char?) {
                    if (char != null) text.append(char)
                }
            })
            touch(MotionEvent.ACTION_DOWN, start)
            touch(MotionEvent.ACTION_POINTER_DOWN, a, flick)
            touch(MotionEvent.ACTION_POINTER_UP, a, flick, index = 1)
            touch(MotionEvent.ACTION_UP, a)
        }
        assertEquals("きあ", text.toString())
    }

    @Test
    fun cancellationOnlyDropsTheFingerStillBeingTracked() {
        val k = 4 to qwertyProfile.keyById("k")!!
        val a = 8 to qwertyProfile.keyById("a")!!
        with(qwerty()) {
            touch(MotionEvent.ACTION_DOWN, k)
            touch(MotionEvent.ACTION_POINTER_DOWN, k, a, index = 1)
            touch(MotionEvent.ACTION_CANCEL, k, a)
            touch(MotionEvent.ACTION_DOWN, k)
            touch(MotionEvent.ACTION_UP, k)
        }
        assertEquals("kk", text.toString())
    }

    @Test
    fun keyboardSwitchKeepsExclusiveControlOfTheGesture() {
        val globe = 4 to qwertyProfile.keyById(AdaptivePresets.KEY_ID_GLOBE)!!
        val a = 8 to qwertyProfile.keyById("a")!!
        with(qwerty()) {
            touch(MotionEvent.ACTION_DOWN, globe)
            touch(MotionEvent.ACTION_POINTER_DOWN, globe, a, index = 1)
            touch(MotionEvent.ACTION_POINTER_UP, globe, a)
            touch(MotionEvent.ACTION_UP, a)
        }
        assertEquals(listOf(QWERTYKey.QWERTYKeySwitchDefaultLayout), released)
    }
}

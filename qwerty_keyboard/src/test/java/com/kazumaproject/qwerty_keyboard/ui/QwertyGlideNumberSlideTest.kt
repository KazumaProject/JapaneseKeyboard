package com.kazumaproject.qwerty_keyboard.ui

import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import com.kazumaproject.core.domain.listener.QWERTYKeyListener
import com.kazumaproject.core.domain.qwerty.QWERTYKey
import com.kazumaproject.core.domain.state.GestureType
import com.kazumaproject.qwerty_keyboard.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class QwertyGlideNumberSlideTest {

    @Test
    fun numberLayoutSlideFrom1To2Commits2EvenWhenGlideEnabled() {
        val releasedTaps = mutableListOf<Char?>()
        val keyboard = createKeyboard(
            glideEnabled = true,
            onReleased = { _, tap -> releasedTaps += tap },
        )
        keyboard.setNumberView()

        val key1 = keyboard.findViewById<View>(R.id.key_q)
        val key2 = keyboard.findViewById<View>(R.id.key_w)
        val p1x = key1.left + key1.width / 2f
        val p1y = key1.top + key1.height / 2f
        val p2x = key2.left + key2.width / 2f
        val p2y = key2.top + key2.height / 2f

        val downTime = SystemClock.uptimeMillis()
        dispatchTouch(keyboard, downTime, downTime, MotionEvent.ACTION_DOWN, p1x, p1y)
        dispatchTouch(keyboard, downTime, downTime + 20L, MotionEvent.ACTION_MOVE, p2x, p2y)
        dispatchTouch(keyboard, downTime, downTime + 40L, MotionEvent.ACTION_UP, p2x, p2y)

        assertEquals(listOf('2'), releasedTaps)
    }

    @Test
    fun letterLayoutSlideDoesNotRetargetToNeighborKeyWhenGlideEnabled() {
        val releasedTaps = mutableListOf<Char?>()
        val keyboard = createKeyboard(
            glideEnabled = true,
            onReleased = { _, tap -> releasedTaps += tap },
        )

        val keyQ = keyboard.findViewById<View>(R.id.key_q)
        val keyW = keyboard.findViewById<View>(R.id.key_w)
        val p1x = keyQ.left + keyQ.width / 2f
        val p1y = keyQ.top + keyQ.height / 2f
        val p2x = keyW.left + keyW.width / 2f
        val p2y = keyW.top + keyW.height / 2f

        val downTime = SystemClock.uptimeMillis()
        dispatchTouch(keyboard, downTime, downTime, MotionEvent.ACTION_DOWN, p1x, p1y)
        dispatchTouch(keyboard, downTime, downTime + 10L, MotionEvent.ACTION_MOVE, p2x, p2y)
        dispatchTouch(keyboard, downTime, downTime + 20L, MotionEvent.ACTION_UP, p2x, p2y)

        assertTrue("Expected no destination letter commit on slide when glide is enabled, got $releasedTaps", releasedTaps.isEmpty())
    }

    private fun createKeyboard(
        glideEnabled: Boolean,
        onReleased: (QWERTYKey, Char?) -> Unit,
    ): QWERTYKeyboardView {
        return QWERTYKeyboardView(
            ContextThemeWrapper(
                RuntimeEnvironment.getApplication(),
                com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
            )
        ).apply {
            setSpecialKeyVisibility(true, true, true)
            setPopUpViewState(false)
            setIndependentMultiTouchEnabled(false)
            setRomajiMode(false)
            setFlickUpDetectionEnabled(false)
            setFlickDownDetectionEnabled(false)
            setQwertyGlideInputMode(glideEnabled)
            setOnQWERTYKeyListener(object : QWERTYKeyListener {
                override fun onPressedQWERTYKey(qwertyKey: QWERTYKey) = Unit
                override fun onReleasedQWERTYKey(qwertyKey: QWERTYKey, tap: Char?, variations: List<Char>?) {
                    onReleased(qwertyKey, tap)
                }
                override fun onCursorFlickQWERTYKey(qwertyKey: QWERTYKey, gestureType: GestureType) = Unit
                override fun onLongPressQWERTYKey(qwertyKey: QWERTYKey) = Unit
                override fun onFlickUPQWERTYKey(qwertyKey: QWERTYKey, tap: Char?, variations: List<Char>?) = Unit
                override fun onFlickDownQWERTYKey(qwertyKey: QWERTYKey, character: Char) = Unit
            })
            measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, 1080, 500)
        }
    }

    private fun dispatchTouch(
        view: View,
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
    ) {
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = 1f
            size = 1f
        })
        val ev = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            1,
            props,
            coords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0,
        )
        try {
            view.onTouchEvent(ev)
        } finally {
            ev.recycle()
        }
    }
}

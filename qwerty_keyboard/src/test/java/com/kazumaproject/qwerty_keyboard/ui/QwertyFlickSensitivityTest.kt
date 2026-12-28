package com.kazumaproject.qwerty_keyboard.ui

import android.os.Looper
import android.os.SystemClock
import android.util.SparseArray
import android.view.ContextThemeWrapper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.kazumaproject.core.domain.flick.FlickGestureMath
import com.kazumaproject.core.domain.flick.FlickGestureProfile
import com.kazumaproject.core.domain.flick.FlickThresholdShape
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
class QwertyFlickSensitivityTest {

    @Test
    fun diamondAndPerDirectionScaleControlQwertyFlickDetection() {
        val fixture = Fixture()
        val slop = ViewConfiguration.get(fixture.keyboard.context).scaledTouchSlop.coerceAtLeast(1)
        val baseThreshold = FlickGestureMath.qwertyThresholdPx(100, slop)
        fixture.keyboard.setFlickSensitivityValue(100)
        fixture.keyboard.setFlickThresholdShape(FlickThresholdShape.Diamond)
        fixture.keyboard.setFlickGestureProfile(
            FlickGestureProfile(upScalePercent = 140, downScalePercent = 60),
        )

        val start = fixture.center(R.id.key_a)
        // Down scale 60%: move 0.75 * base downward -> fires down flick
        fixture.sendGesture(start.first, start.second, 0f, baseThreshold * 0.75f, durationMs = 200L)
        assertEquals(listOf(QWERTYKey.QWERTYKeyA to 'A'), fixture.downFlicks)

        // Up scale 140%: move 1.0 * base upward -> must NOT fire up flick
        fixture.downFlicks.clear()
        fixture.sendGesture(start.first, start.second, 0f, -baseThreshold * 1.0f, durationMs = 200L)
        assertTrue(fixture.upFlicks.isEmpty())

        // Up scale 140%: move 1.55 * base upward -> fires up flick
        fixture.sendGesture(start.first, start.second, 0f, -baseThreshold * 1.55f, durationMs = 200L)
        assertEquals(1, fixture.upFlicks.size)
    }

    @Test
    fun tiltAngleRotatesQwertyFlickSector() {
        val fixture = Fixture()
        val slop = ViewConfiguration.get(fixture.keyboard.context).scaledTouchSlop.coerceAtLeast(1)
        val baseThreshold = FlickGestureMath.qwertyThresholdPx(100, slop)
        // Tilt -20 deg: moving up-left near diagonal (dx=-0.75, dy=-0.75) rotates clockwise toward TOP
        fixture.keyboard.setFlickGestureProfile(FlickGestureProfile(tiltAngleDegrees = -20))
        val start = fixture.center(R.id.key_a)
        fixture.sendGesture(start.first, start.second, -baseThreshold * 0.8f, -baseThreshold * 0.8f, durationMs = 200L)
        assertEquals(1, fixture.upFlicks.size)
    }

    @Test
    fun fastFlickAssistRetainsPeakDirectionOnRelease() {
        val fixture = Fixture(independent = true)
        val slop = ViewConfiguration.get(fixture.keyboard.context).scaledTouchSlop.coerceAtLeast(1)
        val baseThreshold = FlickGestureMath.qwertyThresholdPx(100, slop)
        fixture.keyboard.setFlickGestureProfile(
            FlickGestureProfile(
                returnHysteresisPercent = 70,
                fastFlickAssistEnabled = true,
            ),
        )
        val start = fixture.center(R.id.key_a)
        val downTime = SystemClock.uptimeMillis()
        fixture.dispatch(downTime, downTime, MotionEvent.ACTION_DOWN, start.first, start.second)
        fixture.dispatch(downTime, downTime + 16L, MotionEvent.ACTION_MOVE, start.first, start.second - baseThreshold * 1.15f)
        // Fast rebound back close to center before lifting
        fixture.dispatch(downTime, downTime + 32L, MotionEvent.ACTION_UP, start.first, start.second - baseThreshold * 0.1f)
        assertEquals(1, fixture.upFlicks.size)
    }

    @Test
    fun pointerGestureTrackersAreClearedAfterUpCancelAndDetach() {
        val fixture = Fixture()
        val start = fixture.center(R.id.key_a)
        val downTime = SystemClock.uptimeMillis()
        fixture.dispatch(downTime, downTime, MotionEvent.ACTION_DOWN, start.first, start.second)
        assertEquals(1, fixture.trackerCount())

        fixture.dispatch(downTime, downTime + 40L, MotionEvent.ACTION_UP, start.first, start.second)
        assertEquals(0, fixture.trackerCount())

        fixture.dispatch(downTime + 100L, downTime + 100L, MotionEvent.ACTION_DOWN, start.first, start.second)
        assertEquals(1, fixture.trackerCount())
        fixture.dispatch(downTime + 100L, downTime + 120L, MotionEvent.ACTION_CANCEL, start.first, start.second)
        assertEquals(0, fixture.trackerCount())

        // Detach path also clears active trackers
        fixture.dispatch(downTime + 200L, downTime + 200L, MotionEvent.ACTION_DOWN, start.first, start.second)
        assertEquals(1, fixture.trackerCount())
        val detachMethod = View::class.java.getDeclaredMethod("onDetachedFromWindow")
        detachMethod.isAccessible = true
        detachMethod.invoke(fixture.keyboard)
        assertEquals(0, fixture.trackerCount())
    }

    private class Fixture(independent: Boolean = false) {
        val upFlicks = mutableListOf<QWERTYKey>()
        val downFlicks = mutableListOf<Pair<QWERTYKey, Char>>()
        val keyboard = QWERTYKeyboardView(
            ContextThemeWrapper(
                RuntimeEnvironment.getApplication(),
                com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
            ),
        ).apply {
            setPopUpViewState(false)
            setIndependentMultiTouchEnabled(independent)
            setFlickUpDetectionEnabled(true)
            setFlickDownDetectionEnabled(true)
            setQwertyGlideInputMode(false)
            setLongPressTimeout(300)
            setOnQWERTYKeyListener(object : QWERTYKeyListener {
                override fun onPressedQWERTYKey(qwertyKey: QWERTYKey) = Unit
                override fun onReleasedQWERTYKey(qwertyKey: QWERTYKey, tap: Char?, variations: List<Char>?) = Unit
                override fun onCursorFlickQWERTYKey(qwertyKey: QWERTYKey, gestureType: GestureType) = Unit
                override fun onLongPressQWERTYKey(qwertyKey: QWERTYKey) = Unit
                override fun onFlickUPQWERTYKey(qwertyKey: QWERTYKey, tap: Char?, variations: List<Char>?) {
                    upFlicks += qwertyKey
                }
                override fun onFlickDownQWERTYKey(qwertyKey: QWERTYKey, character: Char) {
                    downFlicks += qwertyKey to character
                }
            })
            measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, 1080, 500)
        }

        fun center(id: Int): Pair<Float, Float> {
            val view = keyboard.findViewById<View>(id)
            return (view.left + view.width / 2f) to (view.top + view.height / 2f)
        }

        fun dispatch(downTime: Long, eventTime: Long, action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(
                downTime, eventTime, action, x, y, 0,
            ).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            try {
                keyboard.onTouchEvent(event)
            } finally {
                event.recycle()
            }
        }

        fun sendGesture(x0: Float, y0: Float, dx: Float, dy: Float, durationMs: Long) {
            val t0 = SystemClock.uptimeMillis()
            dispatch(t0, t0, MotionEvent.ACTION_DOWN, x0, y0)
            dispatch(t0, t0 + durationMs / 2, MotionEvent.ACTION_MOVE, x0 + dx, y0 + dy)
            dispatch(t0, t0 + durationMs, MotionEvent.ACTION_UP, x0 + dx, y0 + dy)
            Looper.getMainLooper().let { /* keep paused looper clean */ }
        }

        fun trackerCount(): Int {
            val field = QWERTYKeyboardView::class.java.getDeclaredField("pointerGestureTrackers")
            field.isAccessible = true
            return (field.get(keyboard) as SparseArray<*>).size()
        }
    }
}

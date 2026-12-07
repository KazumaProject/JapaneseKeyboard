package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 手のひら（キーボードより下の帯で始まったポインター）を取り除き、指だけを渡すことを確かめる。
 * 座標は Pixel 5a の実測に合わせる: IME のウィンドウの上端 y=1446、帯は y>=2232、「あ」は (383, 1743)。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PalmBandTouchFilterTest {

    private data class Delivered(val action: Int, val ids: List<Int>, val actionId: Int, val rawX: Float, val rawY: Float, val downTime: Long)

    private val windowTop = 1446f
    private val bandTop = 2232f
    private val palm = 1053f to 2324f
    private val keyA = 383f to 1743f
    private val keyKa = 540f to 1743f

    private val delivered = mutableListOf<Delivered>()
    private val filter = PalmBandTouchFilter(
        isInPalmBand = { _, rawY -> rawY >= bandTop },
        deliver = { event ->
            val index = event.actionIndex
            delivered += Delivered(
                action = event.actionMasked,
                ids = (0 until event.pointerCount).map(event::getPointerId),
                actionId = event.getPointerId(index),
                rawX = event.getRawX(index),
                rawY = event.getRawY(index),
                downTime = event.downTime,
            )
            true
        },
    )

    /** 画面座標で作り、ウィンドウ内の座標にずらしたイベント（実機で IME のウィンドウが受け取る形）。 */
    private fun event(action: Int, time: Long, actionIndex: Int, vararg pointers: Pair<Int, Pair<Float, Float>>): MotionEvent {
        val props = Array(pointers.size) { i -> MotionEvent.PointerProperties().apply { id = pointers[i].first; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(pointers.size) { i -> MotionEvent.PointerCoords().apply { x = pointers[i].second.first; y = pointers[i].second.second; pressure = 1f; size = 1f } }
        val full = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
            action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        } else action
        return MotionEvent.obtain(0L, time, full, pointers.size, props, coords, 0, 0, 1f, 1f, 0, 0, 0x1002, 0).apply {
            offsetLocation(0f, -windowTop)
        }
    }

    private fun send(event: MotionEvent): Boolean = try { filter.onTouchEvent(event) } finally { event.recycle() }

    @Test
    fun palmFirstThenFingerTapDeliversFreshDownAndUp() {
        assertTrue(send(event(MotionEvent.ACTION_DOWN, 0, 0, 0 to palm)))
        assertTrue(delivered.isEmpty())
        send(event(MotionEvent.ACTION_POINTER_DOWN, 5, 1, 0 to palm, 1 to keyA))
        send(event(MotionEvent.ACTION_POINTER_UP, 60, 1, 0 to palm, 1 to keyA))
        send(event(MotionEvent.ACTION_UP, 180, 0, 0 to palm))

        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), delivered.map { it.action })
        assertTrue(delivered.all { it.ids == listOf(1) && it.actionId == 1 })
        // 画面座標が保たれている（FlickKeyboardView は getRawX/getRawY で当たるキーを探す）
        assertEquals(keyA.first, delivered[0].rawX, 0.5f)
        assertEquals(keyA.second, delivered[0].rawY, 0.5f)
        // 指の押し始めを新しい押し始めとして渡す
        assertEquals(5L, delivered[0].downTime)
    }

    @Test
    fun palmFirstFingerFlickKeepsOnlyFingerInMoves() {
        send(event(MotionEvent.ACTION_DOWN, 0, 0, 0 to palm))
        send(event(MotionEvent.ACTION_POINTER_DOWN, 5, 1, 0 to palm, 1 to keyA))
        send(event(MotionEvent.ACTION_MOVE, 30, 0, 0 to palm, 1 to (484f to 1625f)))
        send(event(MotionEvent.ACTION_POINTER_UP, 60, 1, 0 to palm, 1 to (484f to 1625f)))
        send(event(MotionEvent.ACTION_UP, 180, 0, 0 to palm))

        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP), delivered.map { it.action })
        assertTrue(delivered.all { it.ids == listOf(1) })
        assertEquals(1625f, delivered[1].rawY, 0.5f)
    }

    @Test
    fun palmLiftsBeforeFinger() {
        send(event(MotionEvent.ACTION_DOWN, 0, 0, 0 to palm))
        send(event(MotionEvent.ACTION_POINTER_DOWN, 5, 1, 0 to palm, 1 to keyA))
        send(event(MotionEvent.ACTION_POINTER_UP, 40, 0, 0 to palm, 1 to keyA))
        send(event(MotionEvent.ACTION_UP, 70, 0, 1 to keyA))

        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), delivered.map { it.action })
        assertTrue(delivered.all { it.ids == listOf(1) })
    }

    @Test
    fun fingerFirstPassesThroughUnchanged() {
        send(event(MotionEvent.ACTION_DOWN, 0, 0, 0 to keyA))
        send(event(MotionEvent.ACTION_POINTER_DOWN, 5, 1, 0 to keyA, 1 to palm))
        send(event(MotionEvent.ACTION_POINTER_UP, 40, 0, 0 to keyA, 1 to palm))
        send(event(MotionEvent.ACTION_UP, 180, 0, 1 to palm))

        assertEquals(
            listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP),
            delivered.map { it.action }
        )
        assertEquals(listOf(0, 1), delivered[1].ids)
        assertEquals(keyA.second, delivered[0].rawY, 0.5f)
    }

    @Test
    fun twoFingersAfterPalmRolloverIsKept() {
        send(event(MotionEvent.ACTION_DOWN, 0, 0, 0 to palm))
        send(event(MotionEvent.ACTION_POINTER_DOWN, 5, 1, 0 to palm, 1 to keyA))
        send(event(MotionEvent.ACTION_POINTER_DOWN, 50, 2, 0 to palm, 1 to keyA, 2 to keyKa))
        send(event(MotionEvent.ACTION_POINTER_UP, 70, 1, 0 to palm, 1 to keyA, 2 to keyKa))
        send(event(MotionEvent.ACTION_POINTER_UP, 90, 1, 0 to palm, 2 to keyKa))
        send(event(MotionEvent.ACTION_UP, 180, 0, 0 to palm))

        assertEquals(
            listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP),
            delivered.map { it.action }
        )
        assertEquals(listOf(1, 2), delivered[1].ids)
        assertEquals(2, delivered[1].actionId)
        assertEquals(1, delivered[2].actionId)
        assertEquals(listOf(2), delivered[3].ids)
    }

    @Test
    fun palmOnlyDeliversNothing() {
        send(event(MotionEvent.ACTION_DOWN, 0, 0, 0 to palm))
        send(event(MotionEvent.ACTION_MOVE, 30, 0, 0 to (1050f to 2330f)))
        send(event(MotionEvent.ACTION_UP, 180, 0, 0 to (1050f to 2330f)))
        assertTrue(delivered.isEmpty())
    }

    @Test
    fun nextGestureAfterPalmStartsFresh() {
        send(event(MotionEvent.ACTION_DOWN, 0, 0, 0 to palm))
        send(event(MotionEvent.ACTION_UP, 100, 0, 0 to palm))
        send(event(MotionEvent.ACTION_DOWN, 200, 0, 0 to keyA))
        send(event(MotionEvent.ACTION_UP, 260, 0, 0 to keyA))
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), delivered.map { it.action })
    }
}

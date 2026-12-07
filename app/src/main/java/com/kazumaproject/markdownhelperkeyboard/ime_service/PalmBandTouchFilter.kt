package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.view.MotionEvent

/**
 * キーボードより下の帯（下の余白とナビゲーションバーの分）で始まったポインターを、手のひらとして取り除く。
 *
 * IME のウィンドウでは、その帯にタッチを処理するビューがない。帯で 1 本目が始まると、Android の
 * ViewGroup はそのジェスチャーの続き（あとから押した指も含む）を子に配らないため、指の入力が失われる。
 * このフィルターは、1 本目が帯で始まったジェスチャーに限って、帯のポインターを取り除き、
 * 残りの指だけで作り直したイベント（最初の指は ACTION_DOWN から）を [deliver] に渡す。
 *
 * 1 本目が帯の外で始まったジェスチャーは、そのまま [deliver] に渡す（従来の挙動を変えない）。
 *
 * @param isInPalmBand 画面座標 (rawX, rawY) が帯の中か。
 * @param deliver 作り直した（またはそのままの）イベントを渡す先。戻り値は消費したか。
 */
class PalmBandTouchFilter(
    private val isInPalmBand: (rawX: Float, rawY: Float) -> Boolean,
    private val deliver: (MotionEvent) -> Boolean,
    private val trace: ((String) -> Unit)? = null,
) {
    private enum class Mode { IDLE, PASS_THROUGH, PALM }

    private var mode = Mode.IDLE
    private val palmIds = mutableSetOf<Int>()

    /** 帯の外の指のうち、作り直したイベントで渡しているもの（押した順）。 */
    private val deliveredIds = mutableListOf<Int>()
    private var deliveredDownTime = 0L

    fun onTouchEvent(event: MotionEvent): Boolean {
        val masked = event.actionMasked
        if (masked == MotionEvent.ACTION_DOWN) {
            reset()
            val inBand = isInPalmBand(rawX(event, 0), rawY(event, 0))
            mode = if (inBand) Mode.PALM else Mode.PASS_THROUGH
            if (inBand) {
                palmIds += event.getPointerId(0)
                trace?.invoke("palm-start pid=${event.getPointerId(0)} x=${rawX(event, 0).toInt()} y=${rawY(event, 0).toInt()}")
                return true
            }
        }
        if (mode != Mode.PALM) {
            val handled = deliver(event)
            if (masked == MotionEvent.ACTION_UP || masked == MotionEvent.ACTION_CANCEL) reset()
            return handled
        }
        return onPalmGesture(event)
    }

    private fun onPalmGesture(event: MotionEvent): Boolean {
        val index = event.actionIndex
        val id = event.getPointerId(index)
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (isInPalmBand(rawX(event, index), rawY(event, index))) {
                    palmIds += id
                    trace?.invoke("palm-add pid=$id")
                    return true
                }
                deliveredIds += id
                if (deliveredIds.size == 1) {
                    deliveredDownTime = event.eventTime
                    trace?.invoke("palm-finger-down pid=$id as=DOWN")
                    return send(event, MotionEvent.ACTION_DOWN, actionId = id)
                }
                return send(event, MotionEvent.ACTION_POINTER_DOWN, actionId = id)
            }

            MotionEvent.ACTION_MOVE -> {
                if (deliveredIds.isEmpty()) return true
                return send(event, MotionEvent.ACTION_MOVE, actionId = null)
            }

            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val last = event.actionMasked == MotionEvent.ACTION_UP
                val result = if (id in palmIds) {
                    palmIds -= id
                    true
                } else if (id in deliveredIds) {
                    val action = if (deliveredIds.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP
                    val handled = send(event, action, actionId = id)
                    deliveredIds -= id
                    handled
                } else {
                    true
                }
                if (last) reset()
                return result
            }

            MotionEvent.ACTION_CANCEL -> {
                val handled = if (deliveredIds.isNotEmpty()) send(event, MotionEvent.ACTION_CANCEL, actionId = null) else true
                reset()
                return handled
            }
        }
        return true
    }

    /** [deliveredIds] の指だけで作ったイベントを渡す。[actionId] は POINTER_DOWN/UP の対象の指。 */
    private fun send(source: MotionEvent, action: Int, actionId: Int?): Boolean {
        val ids = deliveredIds.filter { source.findPointerIndex(it) >= 0 }
        if (ids.isEmpty()) return true
        // getPointerCoords はウィンドウ内の座標。画面座標で作ってから offsetLocation でウィンドウ内へ戻すと、
        // getX はウィンドウ内、getRawX（FlickKeyboardView が使う）は画面座標になり、元のイベントと揃う。
        val offsetX = source.rawX - source.x
        val offsetY = source.rawY - source.y
        val properties = Array(ids.size) { MotionEvent.PointerProperties() }
        val coords = Array(ids.size) { MotionEvent.PointerCoords() }
        ids.forEachIndexed { i, pid ->
            val sourceIndex = source.findPointerIndex(pid)
            source.getPointerProperties(sourceIndex, properties[i])
            source.getPointerCoords(sourceIndex, coords[i])
            coords[i].x += offsetX
            coords[i].y += offsetY
        }
        val actionIndex = actionId?.let { ids.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        val fullAction = when (action) {
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP ->
                action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            else -> action
        }
        val rebuilt = MotionEvent.obtain(
            deliveredDownTime,
            source.eventTime,
            fullAction,
            ids.size,
            properties,
            coords,
            source.metaState,
            source.buttonState,
            source.xPrecision,
            source.yPrecision,
            source.deviceId,
            source.edgeFlags,
            source.source,
            source.flags,
        )
        rebuilt.offsetLocation(-offsetX, -offsetY)
        return try {
            deliver(rebuilt)
        } finally {
            rebuilt.recycle()
        }
    }

    private fun reset() {
        mode = Mode.IDLE
        palmIds.clear()
        deliveredIds.clear()
        deliveredDownTime = 0L
    }

    private fun rawX(event: MotionEvent, index: Int): Float =
        if (android.os.Build.VERSION.SDK_INT >= 29) event.getRawX(index) else event.getX(index) + event.rawX - event.x

    private fun rawY(event: MotionEvent, index: Int): Float =
        if (android.os.Build.VERSION.SDK_INT >= 29) event.getRawY(index) else event.getY(index) + event.rawY - event.y
}

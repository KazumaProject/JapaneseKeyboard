package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.graphics.Canvas
import android.graphics.RectF
import kotlin.math.hypot

internal enum class KeyGestureKind { INPUT, CONTROL, DELETE, COMMIT }

/** A bounded visual trace, in local keyboard pixels. No key labels or editor data. */
internal class KeyGesture(
    val key: RectF,
    val kind: KeyGestureKind,
    val flavor: Int,
    private val originX: Float,
    private val originY: Float,
    private val started: Long,
) {
    var pointerId = -1
    var time = started
        private set
    var x = originX
        private set
    var y = originY
        private set
    val dx get() = x - originX
    val dy get() = y - originY
    var duration = 0L
        private set
    var speed = 0f
        private set
    var bend = 0f
        private set
    private var trailX = x
    private var trailY = y

    fun move(px: Float, py: Float, now: Long, density: Float, end: Boolean) {
        val dt = (now - started - duration).coerceAtLeast(0L)
        val weight = dt / (74f + dt)
        trailX += (x - trailX) * weight
        trailY += (y - trailY) * weight
        x = px
        y = py
        duration = (now - started).coerceAtLeast(0L)
        val length = hypot(dx, dy)
        speed = length / (density * duration.coerceAtLeast(32L))
        bend = (dx * (trailY - originY) - dy * (trailX - originX)) / length.coerceAtLeast(1f)
        if (end) time = now
    }
}

internal interface KeyGestureRenderer {
    fun draw(canvas: Canvas, board: RectF, now: Long, fingers: List<KeyGesture>, hits: List<KeyGesture>)
}

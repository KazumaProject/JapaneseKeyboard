package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * Lightweight real-time audio level meter driven by [android.speech.RecognitionListener.onRmsChanged].
 * Zero allocations in [onDraw]; throttles invalidation to ~30fps to avoid UI thread churn.
 */
class VoiceVolumeMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var barCount: Int = 7
        set(value) {
            val clamped = value.coerceIn(3, 15)
            if (field != clamped) {
                field = clamped
                weights = buildWeights(clamped)
                invalidate()
            }
        }

    private var level: Float = 0f
    private var phase: SystemVoiceInputPhase = SystemVoiceInputPhase.IDLE
    private var phaseTick: Float = 0f
    private var lastInvalidateMs: Long = 0L
    private var activeColor: Int = 0xFFC62828.toInt()
    private var pausedColor: Int = 0xFF0061A4.toInt()
    private var idleColor: Int = 0xFF839096.toInt()
    private var weights: FloatArray = buildWeights(barCount)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    fun setColors(active: Int, paused: Int, idle: Int) {
        activeColor = active
        pausedColor = paused
        idleColor = idle
        invalidate()
    }

    fun update(nextPhase: SystemVoiceInputPhase, normalizedLevel: Float) {
        val clamped = normalizedLevel.coerceIn(0f, 1f)
        val phaseChanged = phase != nextPhase
        phase = nextPhase
        level = clamped
        phaseTick += if (nextPhase == SystemVoiceInputPhase.LISTENING) 0.55f else 0.2f
        val now = SystemClock.uptimeMillis()
        if (phaseChanged || now - lastInvalidateMs >= FRAME_INTERVAL_MS) {
            lastInvalidateMs = now
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val count = barCount
        if (count <= 0) return
        val availW = (width - paddingLeft - paddingRight).toFloat()
        val availH = (height - paddingTop - paddingBottom).toFloat()
        if (availW <= 0f || availH <= 0f) return

        val gap = (availW / (count * 2.2f)).coerceAtLeast(2f)
        val barWidth = ((availW - gap * (count - 1)) / count).coerceAtLeast(2f)
        val radius = barWidth / 2f
        val minBarH = max(barWidth, availH * 0.18f)
        val centerY = paddingTop + availH / 2f

        paint.color = when (phase) {
            SystemVoiceInputPhase.LISTENING -> activeColor
            SystemVoiceInputPhase.SEGMENT_PAUSED -> pausedColor
            else -> idleColor
        }
        paint.alpha = when (phase) {
            SystemVoiceInputPhase.LISTENING -> 240
            SystemVoiceInputPhase.SEGMENT_PAUSED -> 175
            else -> 130
        }

        val effectiveLevel = when (phase) {
            SystemVoiceInputPhase.LISTENING -> level.coerceAtLeast(0.12f)
            SystemVoiceInputPhase.PREPARING -> 0.16f
            SystemVoiceInputPhase.SEGMENT_PAUSED -> 0.08f
            else -> 0.04f
        }

        var x = paddingLeft.toFloat()
        for (i in 0 until count) {
            val wave = if (phase == SystemVoiceInputPhase.LISTENING) {
                0.62f + 0.38f * sin((phaseTick + i * 0.85f).toDouble()).toFloat()
            } else {
                0.75f
            }
            val ratio = (effectiveLevel * weights[i] * wave).coerceIn(0f, 1f)
            val barH = minBarH + (availH - minBarH) * ratio
            val top = centerY - barH / 2f
            rect.set(x, top, x + barWidth, top + barH)
            canvas.drawRoundRect(rect, radius, radius, paint)
            x += barWidth + gap
        }
    }

    private fun buildWeights(count: Int): FloatArray = FloatArray(count) { i ->
        val norm = if (count <= 1) 0.5f else i.toFloat() / (count - 1).toFloat()
        (0.45f + 0.55f * sin(norm * PI).toFloat()).coerceIn(0.4f, 1f)
    }

    companion object {
        private const val FRAME_INTERVAL_MS = 33L
    }
}

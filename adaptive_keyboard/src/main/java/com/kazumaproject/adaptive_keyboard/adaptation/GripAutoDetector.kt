package com.kazumaproject.adaptive_keyboard.adaptation

import com.kazumaproject.adaptive_keyboard.model.AdaptiveGripTag
import kotlin.math.abs

/**
 * Estimates the user's current grip posture (Right / Left / Two Hands) from recent touch centroids,
 * flick skew signs, and optional device roll tilt, using hysteresis to prevent oscillation.
 */
class GripAutoDetector(
    private val requiredStreak: Int = 3,
    private val windowSize: Int = 6,
) {
    private data class GripSignal(val normX: Float, val flickTiltDeg: Float?, val rollDeg: Float?)

    private val signals = ArrayDeque<GripSignal>(windowSize)
    private var candidateGrip: AdaptiveGripTag? = null
    private var candidateStreak: Int = 0
    private var manualPinned: Boolean = false

    fun pinManualGrip() {
        manualPinned = true
        candidateGrip = null
        candidateStreak = 0
    }

    fun clearManualPin() {
        manualPinned = false
    }

    fun isManuallyPinned(): Boolean = manualPinned

    fun reset() {
        signals.clear()
        candidateGrip = null
        candidateStreak = 0
        manualPinned = false
    }

    /**
     * Records a stroke and returns a suggested [AdaptiveGripTag] only when hysteresis confirms
     * a genuine posture switch different from [currentGrip].
     */
    fun recordAndDetect(
        currentGrip: AdaptiveGripTag,
        normX: Float,
        flickTiltDeg: Float? = null,
        rollDeg: Float? = null,
    ): AdaptiveGripTag? {
        if (manualPinned) return null
        if (signals.size >= windowSize) signals.removeFirst()
        signals.addLast(GripSignal(normX, flickTiltDeg, rollDeg))
        if (signals.size < 3) return null

        val inferred = inferGrip() ?: return null
        if (inferred == currentGrip) {
            candidateGrip = null
            candidateStreak = 0
            return null
        }

        if (candidateGrip == inferred) {
            candidateStreak++
        } else {
            candidateGrip = inferred
            candidateStreak = 1
        }

        return if (candidateStreak >= requiredStreak) {
            candidateGrip = null
            candidateStreak = 0
            inferred
        } else {
            null
        }
    }

    private fun inferGrip(): AdaptiveGripTag? {
        val tilts = signals.mapNotNull { it.flickTiltDeg }
        val rolls = signals.mapNotNull { it.rollDeg }
        val xs = signals.map { it.normX }
        val minX = xs.minOrNull() ?: 0.5f
        val maxX = xs.maxOrNull() ?: 0.5f
        val span = maxX - minX

        var rightScore = 0f
        var leftScore = 0f
        var twoHandsScore = 0f

        if (tilts.isNotEmpty()) {
            val avgTilt = tilts.average().toFloat()
            when {
                avgTilt >= 7f -> rightScore += 1.5f
                avgTilt <= -7f -> leftScore += 1.5f
                abs(avgTilt) <= 3.5f -> twoHandsScore += 1.0f
            }
        }
        if (rolls.isNotEmpty()) {
            val avgRoll = rolls.average().toFloat()
            when {
                avgRoll >= 8f -> rightScore += 1.2f
                avgRoll <= -8f -> leftScore += 1.2f
                abs(avgRoll) <= 4f -> twoHandsScore += 0.8f
            }
        }
        // Wide rapid alternation across left & right edges indicates two-hand typing.
        if (span >= 0.52f && tilts.none { abs(it) >= 10f }) {
            twoHandsScore += 1.2f
        } else {
            val meanX = xs.average().toFloat()
            if (meanX >= 0.58f) rightScore += 0.7f
            if (meanX <= 0.42f) leftScore += 0.7f
        }

        val best = maxOf(rightScore, leftScore, twoHandsScore)
        if (best < 1.3f) return null
        return when (best) {
            rightScore -> AdaptiveGripTag.RIGHT
            leftScore -> AdaptiveGripTag.LEFT
            else -> AdaptiveGripTag.TWO_HANDS
        }
    }
}

package com.kazumaproject.adaptive_keyboard.geometry

import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickVectors
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.core.domain.spatial.SpatialInputSource
import com.kazumaproject.core.domain.spatial.SpatialKeyTouch
import com.kazumaproject.core.domain.spatial.SpatialTouchEstimator
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

data class FlickClassification(
    val direction: AdaptiveFlickDirection,
    val distancePx: Float,
    val thresholdPx: Float,
    val bestCosine: Float,
)

/**
 * Classifies 12-key gestures using each key's calibrated non-orthogonal 4-way flick vectors
 * and per-direction activation thresholds, and emits [SpatialKeyTouch] priors aligned with
 * the adapted geometry.
 */
object SkewedFlickClassifier {

    private const val THRESHOLD_RATIO = 0.42f
    private const val MIN_THRESHOLD_WIDTH_RATIO = 0.038f
    private const val MAX_THRESHOLD_WIDTH_RATIO = 0.115f
    private const val MIN_DIRECTION_COSINE = 0.35f

    fun classify(
        key: AdaptiveKeySpec,
        deltaX: Float,
        deltaY: Float,
        keyboardWidthPx: Float,
        availableDirections: List<AdaptiveFlickDirection>,
        skewEnabled: Boolean = true,
        minTouchSlopPx: Float = 12f,
    ): FlickClassification {
        val safeWidth = keyboardWidthPx.coerceAtLeast(100f)
        val dist = hypot(deltaX, deltaY)
        val vectors = if (skewEnabled && key.flickVectors != null) {
            key.flickVectors
        } else {
            AdaptiveFlickVectors.defaultForAngle(0f, key.flickScale)
        }

        val minTh = (safeWidth * MIN_THRESHOLD_WIDTH_RATIO).coerceAtLeast(minTouchSlopPx)
        val maxTh = (safeWidth * MAX_THRESHOLD_WIDTH_RATIO).coerceAtLeast(minTh + 4f)

        if (availableDirections.isEmpty() || dist < 3f) {
            return FlickClassification(
                direction = AdaptiveFlickDirection.TAP,
                distancePx = dist,
                thresholdPx = (safeWidth * AdaptiveFlickVectors.DEFAULT_FLICK_LEN_NORM * THRESHOLD_RATIO).coerceIn(minTh, maxTh),
                bestCosine = 0f,
            )
        }

        val ux = deltaX / dist
        val uy = deltaY / dist
        var bestDir = AdaptiveFlickDirection.TAP
        var bestCos = -2f
        var bestProtoLenPx = safeWidth * AdaptiveFlickVectors.DEFAULT_FLICK_LEN_NORM

        for (dir in availableDirections) {
            val v = vectors.forDirection(dir) ?: continue
            val vx = v.dx * safeWidth
            val vy = v.dy * safeWidth
            val vLen = hypot(vx, vy).coerceAtLeast(1f)
            val cosVal = (ux * vx + uy * vy) / vLen
            if (cosVal > bestCos) {
                bestCos = cosVal
                bestDir = dir
                bestProtoLenPx = vLen
            }
        }

        val thresholdPx = (bestProtoLenPx * THRESHOLD_RATIO).coerceIn(minTh, maxTh)
        return if (dist >= thresholdPx && bestCos >= MIN_DIRECTION_COSINE) {
            FlickClassification(
                direction = bestDir,
                distancePx = dist,
                thresholdPx = thresholdPx,
                bestCosine = bestCos,
            )
        } else {
            FlickClassification(
                direction = AdaptiveFlickDirection.TAP,
                distancePx = dist,
                thresholdPx = thresholdPx,
                bestCosine = bestCos,
            )
        }
    }

    /**
     * Un-rotates the gesture into the key's calibrated canonical frame so existing
     * [SpatialTouchEstimator.estimateFlick12Key] receives accurate angular uncertainty
     * plus adjacent Voronoi boundary ambiguity.
     */
    fun buildSpatialTouch(
        key: AdaptiveKeySpec,
        chars: TenKeyFlickChars,
        deltaX: Float,
        deltaY: Float,
        classification: FlickClassification,
        committedChar: Char,
        hitResult: AdaptiveHitResult?,
        keyboardWidthPx: Float,
        skewEnabled: Boolean,
        runnerUpChar: Char? = null,
    ): SpatialKeyTouch {
        val unrotateRad = if (skewEnabled) -Math.toRadians(key.angleDeg.toDouble()) else 0.0
        val c = cos(unrotateRad).toFloat()
        val s = sin(unrotateRad).toFloat()
        val canonDx = deltaX * c - deltaY * s
        val canonDy = deltaX * s + deltaY * c

        val boundaryBand = (keyboardWidthPx * 0.045f).coerceAtLeast(12f)
        val adjWeight = if (hitResult != null && runnerUpChar != null && hitResult.nearestMarginPx < boundaryBand) {
            ((1f - hitResult.nearestMarginPx / boundaryBand) * 0.65f).coerceIn(0f, 0.65f)
        } else {
            0f
        }

        return SpatialTouchEstimator.estimateFlick12Key(
            deltaX = canonDx,
            deltaY = canonDy,
            thresholdPx = classification.thresholdPx,
            tapChar = chars.tap,
            leftChar = chars.left,
            topChar = chars.top,
            rightChar = chars.right,
            bottomChar = chars.bottom,
            committedChar = committedChar,
            adjacentKeyChar = if (adjWeight > 0.05f) runnerUpChar else null,
            adjacentBoundaryWeight = adjWeight,
        )
    }

    /**
     * Computes average angular skew (degrees) of a key's 4-way flick vectors relative to cardinal axes.
     */
    fun averageTiltDegrees(vectors: AdaptiveFlickVectors): Float {
        val pairs = listOf(
            vectors.left to Math.PI,
            vectors.top to -Math.PI / 2.0,
            vectors.right to 0.0,
            vectors.bottom to Math.PI / 2.0,
        )
        var sumDeg = 0.0
        for ((v, ref) in pairs) {
            var diff = atan2(v.dy.toDouble(), v.dx.toDouble()) - ref
            while (diff > Math.PI) diff -= Math.PI * 2.0
            while (diff < -Math.PI) diff += Math.PI * 2.0
            sumDeg += Math.toDegrees(diff)
        }
        return (sumDeg / pairs.size).toFloat().coerceIn(-35f, 35f)
    }
}

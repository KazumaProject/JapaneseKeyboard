package com.kazumaproject.core.domain.flick

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

enum class FlickThresholdShape(val preferenceValue: String) {
    Radial("radial"),
    Elliptical("elliptical"),
    Rectangular("rectangular"),
    Diamond("diamond");

    companion object {
        fun fromPreferenceValue(value: String?): FlickThresholdShape {
            return entries.firstOrNull { it.preferenceValue == value } ?: Radial
        }
    }
}

/**
 * Shared distance and direction calculations for cardinal keyboard flick gestures.
 *
 * The persisted sensitivity is an abstract 1..200 user setting, not a pixel count.
 * A value of 100 maps to [normalMultiplier], while the two ends map to
 * [sensitiveMultiplier] and [stableMultiplier].
 */
object FlickGestureMath {

    fun displaySensitivityFromStored(storedSensitivity: Int): Int {
        val clamped = storedSensitivity.coerceIn(
            RuntimeGestureSettings.MIN_FLICK_SENSITIVITY,
            RuntimeGestureSettings.MAX_FLICK_SENSITIVITY,
        )
        return (RuntimeGestureSettings.MAX_FLICK_SENSITIVITY +
            RuntimeGestureSettings.MIN_FLICK_SENSITIVITY) - clamped
    }

    fun storedSensitivityFromDisplay(displaySensitivity: Int): Int {
        val clamped = displaySensitivity.coerceIn(
            RuntimeGestureSettings.MIN_FLICK_SENSITIVITY,
            RuntimeGestureSettings.MAX_FLICK_SENSITIVITY,
        )
        return (RuntimeGestureSettings.MAX_FLICK_SENSITIVITY +
            RuntimeGestureSettings.MIN_FLICK_SENSITIVITY) - clamped
    }

    fun tenKeyThresholdPx(sensitivity: Int, scaledTouchSlopPx: Int): Float =
        thresholdPxForSensitivity(
            sensitivity, scaledTouchSlopPx,
            sensitiveMultiplier = 1.5f,
            normalMultiplier = 2.5f,
            stableMultiplier = 4.25f,
        )

    fun qwertyThresholdPx(sensitivity: Int, scaledTouchSlopPx: Int): Float =
        thresholdPxForSensitivity(
            sensitivity, scaledTouchSlopPx,
            sensitiveMultiplier = 1.5f,
            normalMultiplier = 2f,
            stableMultiplier = 2.5f,
        )

    fun thresholdPxForSensitivity(
        sensitivity: Int,
        scaledTouchSlopPx: Int,
        sensitiveMultiplier: Float,
        normalMultiplier: Float,
        stableMultiplier: Float
    ): Float {
        require(scaledTouchSlopPx > 0) { "scaledTouchSlopPx must be positive" }
        require(sensitiveMultiplier > 0f) { "sensitiveMultiplier must be positive" }
        require(normalMultiplier >= sensitiveMultiplier) {
            "normalMultiplier must be at least sensitiveMultiplier"
        }
        require(stableMultiplier >= normalMultiplier) {
            "stableMultiplier must be at least normalMultiplier"
        }

        val normalized = sensitivity.coerceIn(1, 200)
        val multiplier = if (normalized <= 100) {
            lerp(
                start = sensitiveMultiplier,
                end = normalMultiplier,
                fraction = (normalized - 1) / 99f
            )
        } else {
            lerp(
                start = normalMultiplier,
                end = stableMultiplier,
                fraction = (normalized - 100) / 100f
            )
        }
        return scaledTouchSlopPx * multiplier
    }

    fun evaluateShapeRatio(
        deltaX: Float,
        deltaY: Float,
        thresholdPx: Float,
        thresholdShape: FlickThresholdShape = FlickThresholdShape.Radial,
        profile: FlickGestureProfile = FlickGestureProfile.DEFAULT,
    ): Float {
        val safeThreshold = thresholdPx.coerceAtLeast(1f)
        val safeProfile = profile.normalized()
        val (rx, ry) = FlickGestureTracker.rotateByNegativeTilt(
            deltaX = deltaX,
            deltaY = deltaY,
            tiltAngleDegrees = safeProfile.tiltAngleDegrees,
        )
        val tx = (safeThreshold * if (rx >= 0f) {
            safeProfile.rightScalePercent / 100f
        } else {
            safeProfile.leftScalePercent / 100f
        }).coerceAtLeast(1f)
        val ty = (safeThreshold * if (ry >= 0f) {
            safeProfile.downScalePercent / 100f
        } else {
            safeProfile.upScalePercent / 100f
        }).coerceAtLeast(1f)

        return when (thresholdShape) {
            FlickThresholdShape.Radial -> {
                val radius = (safeThreshold * safeProfile.averageScaleMultiplier()).coerceAtLeast(1f)
                hypot(rx, ry) / radius
            }

            FlickThresholdShape.Elliptical ->
                hypot(rx / tx, ry / ty)

            FlickThresholdShape.Rectangular ->
                max(abs(rx) / tx, abs(ry) / ty)

            FlickThresholdShape.Diamond ->
                (abs(rx) / tx) + (abs(ry) / ty)
        }
    }

    fun sectorDirection(
        deltaX: Float,
        deltaY: Float,
        profile: FlickGestureProfile = FlickGestureProfile.DEFAULT,
    ): FlickDirection {
        val safeProfile = profile.normalized()
        if (safeProfile.tiltAngleDegrees == 0 && safeProfile.horizontalSectorDegrees == 90) {
            return if (abs(deltaX) > abs(deltaY)) {
                if (deltaX < 0f) FlickDirection.Left else FlickDirection.Right
            } else {
                if (deltaY < 0f) FlickDirection.Top else FlickDirection.Bottom
            }
        }
        val (rx, ry) = FlickGestureTracker.rotateByNegativeTilt(
            deltaX = deltaX,
            deltaY = deltaY,
            tiltAngleDegrees = safeProfile.tiltAngleDegrees,
        )
        val angleDeg = Math.toDegrees(atan2(ry.toDouble(), rx.toDouble()))
        val halfHoriz = safeProfile.horizontalSectorDegrees / 2.0
        val absA = abs(angleDeg)
        return when {
            absA <= halfHoriz -> FlickDirection.Right
            absA >= 180.0 - halfHoriz -> FlickDirection.Left
            angleDeg < 0.0 -> FlickDirection.Top
            else -> FlickDirection.Bottom
        }
    }

    fun isThresholdCrossed(
        deltaX: Float,
        deltaY: Float,
        thresholdPx: Float,
        thresholdShape: FlickThresholdShape = FlickThresholdShape.Radial
    ): Boolean {
        val safeThreshold = thresholdPx.coerceAtLeast(1f)
        return when (thresholdShape) {
            FlickThresholdShape.Radial ->
                deltaX * deltaX + deltaY * deltaY >= safeThreshold * safeThreshold

            FlickThresholdShape.Rectangular ->
                abs(deltaX) >= safeThreshold || abs(deltaY) >= safeThreshold

            FlickThresholdShape.Elliptical,
            FlickThresholdShape.Diamond ->
                evaluateShapeRatio(deltaX, deltaY, safeThreshold, thresholdShape) >= 1f
        }
    }

    fun isThresholdCrossed(
        deltaX: Float,
        deltaY: Float,
        thresholdPx: Float,
        thresholdShape: FlickThresholdShape,
        profile: FlickGestureProfile,
    ): Boolean {
        if (profile.isDefault &&
            (thresholdShape == FlickThresholdShape.Radial || thresholdShape == FlickThresholdShape.Rectangular)
        ) {
            return isThresholdCrossed(deltaX, deltaY, thresholdPx, thresholdShape)
        }
        return evaluateShapeRatio(deltaX, deltaY, thresholdPx, thresholdShape, profile) >= 1f
    }

    fun cardinalDirection(
        deltaX: Float,
        deltaY: Float,
        thresholdPx: Float,
        thresholdShape: FlickThresholdShape = FlickThresholdShape.Radial
    ): FlickDirection {
        if (!isThresholdCrossed(deltaX, deltaY, thresholdPx, thresholdShape)) {
            return FlickDirection.Tap
        }

        return if (abs(deltaX) > abs(deltaY)) {
            if (deltaX < 0f) FlickDirection.Left else FlickDirection.Right
        } else {
            if (deltaY < 0f) FlickDirection.Top else FlickDirection.Bottom
        }
    }

    fun cardinalDirection(
        deltaX: Float,
        deltaY: Float,
        thresholdPx: Float,
        thresholdShape: FlickThresholdShape,
        profile: FlickGestureProfile,
    ): FlickDirection {
        if (profile.isDefault &&
            (thresholdShape == FlickThresholdShape.Radial || thresholdShape == FlickThresholdShape.Rectangular)
        ) {
            return cardinalDirection(deltaX, deltaY, thresholdPx, thresholdShape)
        }
        if (!isThresholdCrossed(deltaX, deltaY, thresholdPx, thresholdShape, profile)) {
            return FlickDirection.Tap
        }
        return sectorDirection(deltaX, deltaY, profile)
    }

    private fun lerp(start: Float, end: Float, fraction: Float): Float {
        return start + (end - start) * fraction.coerceIn(0f, 1f)
    }
}

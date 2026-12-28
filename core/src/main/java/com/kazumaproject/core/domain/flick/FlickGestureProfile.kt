package com.kazumaproject.core.domain.flick

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Advanced per-gesture recognition parameters layered on top of the persisted 1..200 sensitivity
 * and [FlickThresholdShape]. Default values preserve legacy recognition behavior identically.
 */
data class FlickGestureProfile(
    val upScalePercent: Int = DEFAULT_SCALE_PERCENT,
    val downScalePercent: Int = DEFAULT_SCALE_PERCENT,
    val leftScalePercent: Int = DEFAULT_SCALE_PERCENT,
    val rightScalePercent: Int = DEFAULT_SCALE_PERCENT,
    val tiltAngleDegrees: Int = DEFAULT_TILT_DEGREES,
    val horizontalSectorDegrees: Int = DEFAULT_HORIZONTAL_SECTOR_DEGREES,
    val returnHysteresisPercent: Int = DEFAULT_HYSTERESIS_PERCENT,
    val directionLockDegrees: Int = DEFAULT_DIRECTION_LOCK_DEGREES,
    val fastFlickAssistEnabled: Boolean = false,
) {
    fun normalized(): FlickGestureProfile = copy(
        upScalePercent = upScalePercent.coerceIn(MIN_SCALE_PERCENT, MAX_SCALE_PERCENT),
        downScalePercent = downScalePercent.coerceIn(MIN_SCALE_PERCENT, MAX_SCALE_PERCENT),
        leftScalePercent = leftScalePercent.coerceIn(MIN_SCALE_PERCENT, MAX_SCALE_PERCENT),
        rightScalePercent = rightScalePercent.coerceIn(MIN_SCALE_PERCENT, MAX_SCALE_PERCENT),
        tiltAngleDegrees = tiltAngleDegrees.coerceIn(MIN_TILT_DEGREES, MAX_TILT_DEGREES),
        horizontalSectorDegrees = horizontalSectorDegrees.coerceIn(
            MIN_HORIZONTAL_SECTOR_DEGREES,
            MAX_HORIZONTAL_SECTOR_DEGREES,
        ),
        returnHysteresisPercent = returnHysteresisPercent.coerceIn(
            MIN_HYSTERESIS_PERCENT,
            MAX_HYSTERESIS_PERCENT,
        ),
        directionLockDegrees = directionLockDegrees.coerceIn(
            MIN_DIRECTION_LOCK_DEGREES,
            MAX_DIRECTION_LOCK_DEGREES,
        ),
    )

    val isDefault: Boolean
        get() = upScalePercent == DEFAULT_SCALE_PERCENT &&
            downScalePercent == DEFAULT_SCALE_PERCENT &&
            leftScalePercent == DEFAULT_SCALE_PERCENT &&
            rightScalePercent == DEFAULT_SCALE_PERCENT &&
            tiltAngleDegrees == DEFAULT_TILT_DEGREES &&
            horizontalSectorDegrees == DEFAULT_HORIZONTAL_SECTOR_DEGREES &&
            returnHysteresisPercent == DEFAULT_HYSTERESIS_PERCENT &&
            directionLockDegrees == DEFAULT_DIRECTION_LOCK_DEGREES &&
            !fastFlickAssistEnabled

    val hasUniformDirectionScales: Boolean
        get() = upScalePercent == downScalePercent &&
            upScalePercent == leftScalePercent &&
            upScalePercent == rightScalePercent

    fun averageScaleMultiplier(): Float =
        ((upScalePercent + downScalePercent + leftScalePercent + rightScalePercent) / 4f) / 100f

    fun scaleMultiplier(direction: FlickDirection): Float = when (direction) {
        FlickDirection.Top -> upScalePercent / 100f
        FlickDirection.Bottom -> downScalePercent / 100f
        FlickDirection.Left -> leftScalePercent / 100f
        FlickDirection.Right -> rightScalePercent / 100f
        FlickDirection.Tap -> averageScaleMultiplier()
    }

    companion object {
        const val DEFAULT_SCALE_PERCENT = 100
        const val MIN_SCALE_PERCENT = 50
        const val MAX_SCALE_PERCENT = 160

        const val DEFAULT_TILT_DEGREES = 0
        const val MIN_TILT_DEGREES = -20
        const val MAX_TILT_DEGREES = 20

        const val DEFAULT_HORIZONTAL_SECTOR_DEGREES = 90
        const val MIN_HORIZONTAL_SECTOR_DEGREES = 70
        const val MAX_HORIZONTAL_SECTOR_DEGREES = 110

        const val DEFAULT_HYSTERESIS_PERCENT = 100
        const val MIN_HYSTERESIS_PERCENT = 50
        const val MAX_HYSTERESIS_PERCENT = 100

        const val DEFAULT_DIRECTION_LOCK_DEGREES = 0
        const val MIN_DIRECTION_LOCK_DEGREES = 0
        const val MAX_DIRECTION_LOCK_DEGREES = 15

        val DEFAULT = FlickGestureProfile()
    }
}

/**
 * Combined flick sensitivity settings for an independent keyboard surface group (e.g., QWERTY).
 */
data class FlickSurfaceSettings(
    val sensitivity: Int = RuntimeGestureSettings.DEFAULT_FLICK_SENSITIVITY,
    val thresholdShape: FlickThresholdShape = FlickThresholdShape.Radial,
    val profile: FlickGestureProfile = FlickGestureProfile.DEFAULT,
) {
    fun normalized(): FlickSurfaceSettings = copy(
        sensitivity = sensitivity.coerceIn(
            RuntimeGestureSettings.MIN_FLICK_SENSITIVITY,
            RuntimeGestureSettings.MAX_FLICK_SENSITIVITY,
        ),
        profile = profile.normalized(),
    )

    companion object {
        val DEFAULT = FlickSurfaceSettings()
    }
}

/**
 * Brand-free presets combining persisted sensitivity, threshold shape, and [FlickGestureProfile].
 */
enum class FlickSensitivityPreset(
    val id: String,
    val sensitivity: Int,
    val shape: FlickThresholdShape,
    val profile: FlickGestureProfile,
) {
    BALANCED_LIGHT(
        id = "balanced_light",
        sensitivity = 55,
        shape = FlickThresholdShape.Elliptical,
        profile = FlickGestureProfile(
            downScalePercent = 90,
            returnHysteresisPercent = 75,
            directionLockDegrees = 6,
            fastFlickAssistEnabled = true,
        ),
    ),
    SMOOTH_STANDARD(
        id = "smooth_standard",
        sensitivity = 80,
        shape = FlickThresholdShape.Radial,
        profile = FlickGestureProfile(
            returnHysteresisPercent = 80,
            directionLockDegrees = 4,
        ),
    ),
    CLASSIC_DEFAULT(
        id = "classic_default",
        sensitivity = 100,
        shape = FlickThresholdShape.Radial,
        profile = FlickGestureProfile.DEFAULT,
    ),
    ULTRA_LIGHT_FAST(
        id = "ultra_light_fast",
        sensitivity = 20,
        shape = FlickThresholdShape.Elliptical,
        profile = FlickGestureProfile(
            upScalePercent = 90,
            downScalePercent = 85,
            leftScalePercent = 90,
            rightScalePercent = 90,
            returnHysteresisPercent = 70,
            directionLockDegrees = 8,
            fastFlickAssistEnabled = true,
        ),
    ),
    STABLE_ANTI_MISCLICK(
        id = "stable_anti_misclick",
        sensitivity = 145,
        shape = FlickThresholdShape.Diamond,
        profile = FlickGestureProfile(
            returnHysteresisPercent = 85,
            directionLockDegrees = 10,
        ),
    ),
    RIGHT_THUMB(
        id = "right_thumb",
        sensitivity = 65,
        shape = FlickThresholdShape.Elliptical,
        profile = FlickGestureProfile(
            upScalePercent = 105,
            downScalePercent = 75,
            leftScalePercent = 110,
            rightScalePercent = 95,
            tiltAngleDegrees = -10,
            horizontalSectorDegrees = 96,
            returnHysteresisPercent = 75,
            directionLockDegrees = 8,
            fastFlickAssistEnabled = true,
        ),
    ),
    LEFT_THUMB(
        id = "left_thumb",
        sensitivity = 65,
        shape = FlickThresholdShape.Elliptical,
        profile = FlickGestureProfile(
            upScalePercent = 105,
            downScalePercent = 75,
            leftScalePercent = 95,
            rightScalePercent = 110,
            tiltAngleDegrees = 10,
            horizontalSectorDegrees = 96,
            returnHysteresisPercent = 75,
            directionLockDegrees = 8,
            fastFlickAssistEnabled = true,
        ),
    );

    companion object {
        fun matching(
            sensitivity: Int,
            shape: FlickThresholdShape,
            profile: FlickGestureProfile,
        ): FlickSensitivityPreset? {
            val normalizedProfile = profile.normalized()
            return entries.firstOrNull { preset ->
                preset.sensitivity == sensitivity &&
                    preset.shape == shape &&
                    preset.profile == normalizedProfile
            }
        }
    }
}

data class FlickMotionEvaluation(
    val direction: FlickDirection,
    val normalizedRatio: Float,
    val distancePx: Float,
    val angleDegrees: Float,
    val crossed: Boolean,
    val fastAssistTriggered: Boolean = false,
    val hysteresisRetained: Boolean = false,
    val peakSpeedDpPerSec: Float = 0f,
    val peakDistancePx: Float = 0f,
)

/**
 * Tracks a single pointer gesture to apply hysteresis, direction lock, and fast-flick release
 * assistance consistently across keyboard surfaces and preview views.
 */
class FlickGestureTracker {
    var lockedDirection: FlickDirection = FlickDirection.Tap
        private set
    var peakDistancePx: Float = 0f
        private set
    var peakDirection: FlickDirection = FlickDirection.Tap
        private set
    var peakSpeedDpPerSec: Float = 0f
        private set

    private var lastX: Float = 0f
    private var lastY: Float = 0f
    private var lastTimeMillis: Long = 0L
    private var hasLastSample: Boolean = false

    fun reset(downX: Float = 0f, downY: Float = 0f, downTimeMillis: Long = 0L) {
        lockedDirection = FlickDirection.Tap
        peakDistancePx = 0f
        peakDirection = FlickDirection.Tap
        peakSpeedDpPerSec = 0f
        lastX = downX
        lastY = downY
        lastTimeMillis = downTimeMillis
        hasLastSample = true
    }

    fun update(
        deltaX: Float,
        deltaY: Float,
        eventTimeMillis: Long,
        baseThresholdPx: Float,
        thresholdShape: FlickThresholdShape,
        profile: FlickGestureProfile,
        densityPxPerDp: Float,
    ): FlickMotionEvaluation {
        val safeDensity = densityPxPerDp.takeIf { it > 0f } ?: 1f
        val safeProfile = profile.normalized()

        if (hasLastSample && eventTimeMillis > lastTimeMillis) {
            val dtSec = (eventTimeMillis - lastTimeMillis) / 1000f
            if (dtSec >= MIN_SAMPLE_DT_SECONDS) {
                val stepDistDp = hypot(deltaX - lastX, deltaY - lastY) / safeDensity
                val speed = (stepDistDp / dtSec).coerceAtMost(MAX_SPEED_DP_PER_SEC)
                if (speed > peakSpeedDpPerSec) {
                    peakSpeedDpPerSec = speed
                }
                lastX = deltaX
                lastY = deltaY
                lastTimeMillis = eventTimeMillis
            }
        } else if (!hasLastSample) {
            lastX = deltaX
            lastY = deltaY
            lastTimeMillis = eventTimeMillis
            hasLastSample = true
        }

        val fastAssistTriggered = safeProfile.fastFlickAssistEnabled &&
            peakSpeedDpPerSec >= FAST_FLICK_SPEED_THRESHOLD_DP_PER_SEC
        val effectiveBaseThreshold = if (fastAssistTriggered) {
            (baseThresholdPx * FAST_FLICK_THRESHOLD_MULTIPLIER).coerceAtLeast(1f)
        } else {
            baseThresholdPx.coerceAtLeast(1f)
        }

        val distancePx = hypot(deltaX, deltaY)
        val (rx, ry) = rotateByNegativeTilt(deltaX, deltaY, safeProfile.tiltAngleDegrees)
        val ratio = FlickGestureMath.evaluateShapeRatio(
            deltaX = deltaX,
            deltaY = deltaY,
            thresholdPx = effectiveBaseThreshold,
            thresholdShape = thresholdShape,
            profile = safeProfile,
        )
        val angleDeg = Math.toDegrees(atan2(ry.toDouble(), rx.toDouble())).toFloat()
        val rawSector = FlickGestureMath.sectorDirection(deltaX, deltaY, safeProfile)
        val crossed = ratio >= 1f

        if (distancePx > peakDistancePx) {
            peakDistancePx = distancePx
            if (crossed) {
                peakDirection = rawSector
            }
        } else if (crossed && peakDirection == FlickDirection.Tap) {
            peakDirection = rawSector
        }

        var hysteresisRetained = false
        val previous = lockedDirection
        lockedDirection = if (previous == FlickDirection.Tap) {
            if (crossed) rawSector else FlickDirection.Tap
        } else {
            val hysteresisRatio = safeProfile.returnHysteresisPercent / 100f
            if (ratio < hysteresisRatio) {
                FlickDirection.Tap
            } else if (!crossed) {
                hysteresisRetained = true
                previous
            } else if (rawSector != previous) {
                if (safeProfile.directionLockDegrees > 0) {
                    val marginDeg = sectorBoundaryMarginDegrees(
                        angleDegrees = angleDeg,
                        horizontalSectorDegrees = safeProfile.horizontalSectorDegrees,
                    )
                    if (marginDeg >= safeProfile.directionLockDegrees.toFloat()) {
                        rawSector
                    } else {
                        hysteresisRetained = true
                        previous
                    }
                } else {
                    rawSector
                }
            } else {
                previous
            }
        }

        return FlickMotionEvaluation(
            direction = lockedDirection,
            normalizedRatio = ratio,
            distancePx = distancePx,
            angleDegrees = angleDeg,
            crossed = crossed,
            fastAssistTriggered = fastAssistTriggered,
            hysteresisRetained = hysteresisRetained,
            peakSpeedDpPerSec = peakSpeedDpPerSec,
            peakDistancePx = peakDistancePx,
        )
    }

    fun resolveRelease(
        deltaX: Float,
        deltaY: Float,
        eventTimeMillis: Long,
        baseThresholdPx: Float,
        thresholdShape: FlickThresholdShape,
        profile: FlickGestureProfile,
        densityPxPerDp: Float,
    ): FlickMotionEvaluation {
        val evaluated = update(
            deltaX = deltaX,
            deltaY = deltaY,
            eventTimeMillis = eventTimeMillis,
            baseThresholdPx = baseThresholdPx,
            thresholdShape = thresholdShape,
            profile = profile,
            densityPxPerDp = densityPxPerDp,
        )
        val safeProfile = profile.normalized()
        if (
            safeProfile.fastFlickAssistEnabled &&
            peakSpeedDpPerSec >= FAST_FLICK_SPEED_THRESHOLD_DP_PER_SEC &&
            peakDirection != FlickDirection.Tap &&
            evaluated.direction == FlickDirection.Tap
        ) {
            lockedDirection = peakDirection
            return evaluated.copy(
                direction = peakDirection,
                crossed = true,
                fastAssistTriggered = true,
                hysteresisRetained = true,
            )
        }
        return evaluated
    }

    companion object {
        const val FAST_FLICK_SPEED_THRESHOLD_DP_PER_SEC = 220f
        const val FAST_FLICK_THRESHOLD_MULTIPLIER = 0.8f
        private const val MIN_SAMPLE_DT_SECONDS = 0.004f
        private const val MAX_SPEED_DP_PER_SEC = 5_000f

        fun rotateByNegativeTilt(
            deltaX: Float,
            deltaY: Float,
            tiltAngleDegrees: Int,
        ): Pair<Float, Float> {
            if (tiltAngleDegrees == 0) return deltaX to deltaY
            val rad = Math.toRadians(-tiltAngleDegrees.toDouble())
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            return (deltaX * cosA - deltaY * sinA) to (deltaX * sinA + deltaY * cosA)
        }

        fun sectorBoundaryMarginDegrees(
            angleDegrees: Float,
            horizontalSectorDegrees: Int,
        ): Float {
            val halfHoriz = horizontalSectorDegrees / 2f
            val absA = abs(angleDegrees)
            return minOf(
                abs(absA - halfHoriz),
                abs(absA - (180f - halfHoriz)),
            )
        }
    }
}

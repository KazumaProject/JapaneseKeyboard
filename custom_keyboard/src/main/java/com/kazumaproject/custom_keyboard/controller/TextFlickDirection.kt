package com.kazumaproject.custom_keyboard.controller

import com.kazumaproject.core.domain.flick.FlickDirection
import com.kazumaproject.core.domain.flick.FlickGestureMath
import com.kazumaproject.core.domain.flick.FlickGestureTracker
import com.kazumaproject.core.domain.flick.GestureSessionConfig
import kotlin.math.atan2

/**
 * Use the configured threshold to enter a direction. Once selected, allow a retreat of
 * one touch slop (or the configured return hysteresis ratio) in that same direction, keeping the
 * return distance at least half the entry distance.
 * Both the preview and the release use the same rule and the settings captured at DOWN.
 */
internal inline fun <D> resolveTextFlickDirection(
    deltaX: Float,
    deltaY: Float,
    config: GestureSessionConfig,
    previous: D,
    touchSlopPx: Int,
    map: (FlickDirection) -> D
): D {
    val threshold = config.flickThresholdPx
    val shape = config.flickThresholdShape
    val profile = config.flickGestureProfile.normalized()
    val direction = FlickGestureMath.cardinalDirection(deltaX, deltaY, threshold, shape, profile)
    val tap = map(FlickDirection.Tap)
    if (direction != FlickDirection.Tap) {
        val mapped = map(direction)
        if (
            previous != tap &&
            mapped != previous &&
            profile.directionLockDegrees > 0
        ) {
            val (rx, ry) = FlickGestureTracker.rotateByNegativeTilt(
                deltaX,
                deltaY,
                profile.tiltAngleDegrees,
            )
            val angleDeg = Math.toDegrees(atan2(ry.toDouble(), rx.toDouble())).toFloat()
            val marginDeg = FlickGestureTracker.sectorBoundaryMarginDegrees(
                angleDeg,
                profile.horizontalSectorDegrees,
            )
            if (marginDeg < profile.directionLockDegrees.toFloat()) {
                return previous
            }
        }
        return mapped
    }

    if (previous == tap) return tap
    val useCustomHysteresis = profile.returnHysteresisPercent < 100
    if (!useCustomHysteresis && touchSlopPx == 0) return tap

    val returnThreshold = if (useCustomHysteresis) {
        (threshold * (profile.returnHysteresisPercent / 100f)).coerceAtLeast(1f)
    } else {
        (threshold - touchSlopPx).coerceAtLeast(threshold / 2f)
    }
    val retained = FlickGestureMath.cardinalDirection(deltaX, deltaY, returnThreshold, shape, profile)
    return if (map(retained) == previous) previous else tap
}

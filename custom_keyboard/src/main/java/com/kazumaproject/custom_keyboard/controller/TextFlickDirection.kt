package com.kazumaproject.custom_keyboard.controller

import com.kazumaproject.core.domain.flick.FlickDirection
import com.kazumaproject.core.domain.flick.FlickGestureMath
import com.kazumaproject.core.domain.flick.GestureSessionConfig

/**
 * Use the configured threshold to enter a direction. Once selected, allow a retreat of
 * one touch slop in that same direction, keeping the return distance at least half the entry distance.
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
    val direction = FlickGestureMath.cardinalDirection(deltaX, deltaY, threshold, shape)
    if (direction != FlickDirection.Tap || touchSlopPx == 0) return map(direction)

    val tap = map(FlickDirection.Tap)
    if (previous == tap) return tap

    val returnThreshold = (threshold - touchSlopPx).coerceAtLeast(threshold / 2f)
    val retained = FlickGestureMath.cardinalDirection(deltaX, deltaY, returnThreshold, shape)
    return if (map(retained) == previous) previous else tap
}

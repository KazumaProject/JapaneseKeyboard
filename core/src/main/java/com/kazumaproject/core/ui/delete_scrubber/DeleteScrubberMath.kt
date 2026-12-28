package com.kazumaproject.core.ui.delete_scrubber

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Edge of the scrubber track where the delete key is anchored. */
enum class DeleteScrubberAnchorSide {
    RIGHT,
    LEFT,
}

/**
 * Pure geometry and stepping math for the delete-key long-press scrubber.
 */
object DeleteScrubberMath {

    const val DEFAULT_STEP_DP = 16f
    const val EDGE_AUTO_SCROLL_FRACTION = 0.12f
    const val MIN_EDGE_THRESHOLD_DP = 28f
    const val AUTO_SCROLL_INTERVAL_MS = 95L

    fun resolveAnchorSide(deleteCenterX: Float, hostWidth: Float): DeleteScrubberAnchorSide {
        return if (hostWidth > 0f && deleteCenterX < hostWidth * 0.5f) {
            DeleteScrubberAnchorSide.LEFT
        } else {
            DeleteScrubberAnchorSide.RIGHT
        }
    }

    /**
     * Converts the pointer X coordinate into a clamped non-negative deletion count.
     *
     * For [DeleteScrubberAnchorSide.RIGHT], dragging left increases the deletion count
     * and dragging back right shrinks it toward 0 (cancel).
     * For [DeleteScrubberAnchorSide.LEFT], dragging right increases the deletion count
     * and dragging back left shrinks it toward 0.
     */
    fun computeTargetCount(
        pointerX: Float,
        anchorX: Float,
        anchorSide: DeleteScrubberAnchorSide,
        stepPx: Float,
        maxCount: Int,
    ): Int {
        if (maxCount <= 0 || stepPx <= 0f) return 0
        val dragPx = when (anchorSide) {
            DeleteScrubberAnchorSide.RIGHT -> anchorX - pointerX
            DeleteScrubberAnchorSide.LEFT -> pointerX - anchorX
        }
        if (dragPx <= 0f) return 0
        val rawSteps = floor(dragPx / stepPx).toInt()
        return rawSteps.coerceIn(0, maxCount)
    }

    fun isInAutoScrollEdge(
        pointerX: Float,
        trackLeft: Float,
        trackRight: Float,
        anchorSide: DeleteScrubberAnchorSide,
        edgeThresholdPx: Float,
    ): Boolean {
        val width = trackRight - trackLeft
        if (width <= 0f || edgeThresholdPx <= 0f) return false
        val threshold = min(edgeThresholdPx, width * 0.35f)
        return when (anchorSide) {
            DeleteScrubberAnchorSide.RIGHT -> pointerX <= trackLeft + threshold
            DeleteScrubberAnchorSide.LEFT -> pointerX >= trackRight - threshold
        }
    }

    fun computeThumbLeft(
        pointerX: Float,
        trackLeft: Float,
        trackRight: Float,
        thumbWidth: Float,
    ): Float {
        val clampedWidth = min(thumbWidth, max(0f, trackRight - trackLeft))
        val maxLeft = trackRight - clampedWidth
        val desired = pointerX - clampedWidth * 0.5f
        return desired.coerceIn(trackLeft, max(trackLeft, maxLeft))
    }

    fun computeExpandedTrackLeft(
        anchorSide: DeleteScrubberAnchorSide,
        fullLeft: Float,
        fullRight: Float,
        deleteLeft: Float,
        deleteRight: Float,
        expandProgress: Float,
    ): Float {
        val p = expandProgress.coerceIn(0f, 1f)
        return when (anchorSide) {
            DeleteScrubberAnchorSide.RIGHT -> deleteLeft + (fullLeft - deleteLeft) * p
            DeleteScrubberAnchorSide.LEFT -> fullLeft
        }
    }

    fun computeExpandedTrackRight(
        anchorSide: DeleteScrubberAnchorSide,
        fullLeft: Float,
        fullRight: Float,
        deleteLeft: Float,
        deleteRight: Float,
        expandProgress: Float,
    ): Float {
        val p = expandProgress.coerceIn(0f, 1f)
        return when (anchorSide) {
            DeleteScrubberAnchorSide.RIGHT -> fullRight
            DeleteScrubberAnchorSide.LEFT -> deleteRight + (fullRight - deleteRight) * p
        }
    }

    fun resolveStepPx(
        availableTravelPx: Float,
        requestedStepPx: Float,
        defaultStepPx: Float,
    ): Float {
        if (requestedStepPx > 0f) return requestedStepPx
        return if (availableTravelPx > 0f) {
            // Keep comfortable drag feel across narrow and wide layouts (floating vs tablet).
            defaultStepPx.coerceIn(availableTravelPx / 28f, availableTravelPx / 8f).coerceAtLeast(10f)
        } else {
            max(10f, defaultStepPx)
        }
    }
}

package com.kazumaproject.core.ui.delete_scrubber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeleteScrubberMathTest {

    @Test
    fun resolveAnchorSideFollowsDeleteKeyHalf() {
        assertEquals(DeleteScrubberAnchorSide.RIGHT, DeleteScrubberMath.resolveAnchorSide(900f, 1080f))
        assertEquals(DeleteScrubberAnchorSide.RIGHT, DeleteScrubberMath.resolveAnchorSide(540f, 1080f))
        assertEquals(DeleteScrubberAnchorSide.LEFT, DeleteScrubberMath.resolveAnchorSide(200f, 1080f))
    }

    @Test
    fun computeTargetCountRightAnchorIsReversibleAndClamped() {
        assertEquals(0, DeleteScrubberMath.computeTargetCount(960f, 950f, DeleteScrubberAnchorSide.RIGHT, 20f, 10))
        assertEquals(0, DeleteScrubberMath.computeTargetCount(940f, 950f, DeleteScrubberAnchorSide.RIGHT, 20f, 10))
        assertEquals(1, DeleteScrubberMath.computeTargetCount(930f, 950f, DeleteScrubberAnchorSide.RIGHT, 20f, 10))
        assertEquals(5, DeleteScrubberMath.computeTargetCount(850f, 950f, DeleteScrubberAnchorSide.RIGHT, 20f, 10))
        assertEquals(10, DeleteScrubberMath.computeTargetCount(200f, 950f, DeleteScrubberAnchorSide.RIGHT, 20f, 10))
        // Dragging back right reduces back to 2 and 0.
        assertEquals(2, DeleteScrubberMath.computeTargetCount(910f, 950f, DeleteScrubberAnchorSide.RIGHT, 20f, 10))
        assertEquals(0, DeleteScrubberMath.computeTargetCount(950f, 950f, DeleteScrubberAnchorSide.RIGHT, 20f, 10))
    }

    @Test
    fun computeTargetCountLeftAnchorMirrorsDirection() {
        assertEquals(0, DeleteScrubberMath.computeTargetCount(50f, 100f, DeleteScrubberAnchorSide.LEFT, 25f, 8))
        assertEquals(3, DeleteScrubberMath.computeTargetCount(175f, 100f, DeleteScrubberAnchorSide.LEFT, 25f, 8))
        assertEquals(8, DeleteScrubberMath.computeTargetCount(500f, 100f, DeleteScrubberAnchorSide.LEFT, 25f, 8))
    }

    @Test
    fun isInAutoScrollEdgeRespectsAnchorAndClampsThreshold() {
        assertTrue(DeleteScrubberMath.isInAutoScrollEdge(40f, 0f, 1000f, DeleteScrubberAnchorSide.RIGHT, 80f))
        assertFalse(DeleteScrubberMath.isInAutoScrollEdge(120f, 0f, 1000f, DeleteScrubberAnchorSide.RIGHT, 80f))
        assertTrue(DeleteScrubberMath.isInAutoScrollEdge(960f, 0f, 1000f, DeleteScrubberAnchorSide.LEFT, 80f))
        assertFalse(DeleteScrubberMath.isInAutoScrollEdge(850f, 0f, 1000f, DeleteScrubberAnchorSide.LEFT, 80f))
        // Very wide threshold is clamped to 35% of track width.
        assertFalse(DeleteScrubberMath.isInAutoScrollEdge(400f, 0f, 1000f, DeleteScrubberAnchorSide.RIGHT, 900f))
    }

    @Test
    fun computeThumbLeftStaysWithinTrackBounds() {
        assertEquals(0f, DeleteScrubberMath.computeThumbLeft(-50f, 0f, 500f, 60f), 0.01f)
        assertEquals(440f, DeleteScrubberMath.computeThumbLeft(600f, 0f, 500f, 60f), 0.01f)
        assertEquals(220f, DeleteScrubberMath.computeThumbLeft(250f, 0f, 500f, 60f), 0.01f)
    }

    @Test
    fun expandTrackBoundsInterpolateFromAnchor() {
        assertEquals(400f, DeleteScrubberMath.computeExpandedTrackLeft(DeleteScrubberAnchorSide.RIGHT, 0f, 500f, 400f, 500f, 0f), 0.01f)
        assertEquals(200f, DeleteScrubberMath.computeExpandedTrackLeft(DeleteScrubberAnchorSide.RIGHT, 0f, 500f, 400f, 500f, 0.5f), 0.01f)
        assertEquals(0f, DeleteScrubberMath.computeExpandedTrackLeft(DeleteScrubberAnchorSide.RIGHT, 0f, 500f, 400f, 500f, 1f), 0.01f)
        assertEquals(500f, DeleteScrubberMath.computeExpandedTrackRight(DeleteScrubberAnchorSide.RIGHT, 0f, 500f, 400f, 500f, 0.5f), 0.01f)

        assertEquals(100f, DeleteScrubberMath.computeExpandedTrackRight(DeleteScrubberAnchorSide.LEFT, 0f, 500f, 0f, 100f, 0f), 0.01f)
        assertEquals(300f, DeleteScrubberMath.computeExpandedTrackRight(DeleteScrubberAnchorSide.LEFT, 0f, 500f, 0f, 100f, 0.5f), 0.01f)
        assertEquals(500f, DeleteScrubberMath.computeExpandedTrackRight(DeleteScrubberAnchorSide.LEFT, 0f, 500f, 0f, 100f, 1f), 0.01f)
    }
}

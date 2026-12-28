package com.kazumaproject.core.domain.flick

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlickGestureProfileTest {

    @Test
    fun defaultProfileMatchesLegacyRadialAndRectangularMath() {
        val cases = listOf(
            0f to 0f,
            40f to 0f,
            -60f to 10f,
            30f to -45f,
            80f to 80f,
            100f to 20f,
            0f to 100f,
        )
        for (shape in listOf(FlickThresholdShape.Radial, FlickThresholdShape.Rectangular)) {
            for ((dx, dy) in cases) {
                assertEquals(
                    FlickGestureMath.isThresholdCrossed(dx, dy, 100f, shape),
                    FlickGestureMath.isThresholdCrossed(dx, dy, 100f, shape, FlickGestureProfile.DEFAULT),
                )
                assertEquals(
                    FlickGestureMath.cardinalDirection(dx, dy, 50f, shape),
                    FlickGestureMath.cardinalDirection(dx, dy, 50f, shape, FlickGestureProfile.DEFAULT),
                )
            }
        }
    }

    @Test
    fun displayAndStoredSensitivityRoundTripWithInvertedPolarity() {
        assertEquals(200, FlickGestureMath.displaySensitivityFromStored(1))
        assertEquals(1, FlickGestureMath.displaySensitivityFromStored(200))
        assertEquals(101, FlickGestureMath.displaySensitivityFromStored(100))
        for (stored in listOf(1, 20, 55, 100, 145, 200)) {
            val display = FlickGestureMath.displaySensitivityFromStored(stored)
            assertEquals(stored, FlickGestureMath.storedSensitivityFromDisplay(display))
        }
    }

    @Test
    fun ellipticalShapeAppliesPerDirectionScales() {
        val profile = FlickGestureProfile(downScalePercent = 70, upScalePercent = 130)
        assertTrue(
            FlickGestureMath.isThresholdCrossed(
                0f, 75f, 100f, FlickThresholdShape.Elliptical, profile
            )
        )
        assertFalse(
            FlickGestureMath.isThresholdCrossed(
                0f, -120f, 100f, FlickThresholdShape.Elliptical, profile
            )
        )
        assertTrue(
            FlickGestureMath.isThresholdCrossed(
                0f, -135f, 100f, FlickThresholdShape.Elliptical, profile
            )
        )
    }

    @Test
    fun diamondShapeRequiresStricterDiagonalDistance() {
        assertTrue(
            FlickGestureMath.isThresholdCrossed(75f, 75f, 100f, FlickThresholdShape.Radial)
        )
        assertFalse(
            FlickGestureMath.isThresholdCrossed(45f, 45f, 100f, FlickThresholdShape.Diamond)
        )
        assertTrue(
            FlickGestureMath.isThresholdCrossed(50f, 50f, 100f, FlickThresholdShape.Diamond)
        )
        assertFalse(
            FlickGestureMath.isThresholdCrossed(49f, 49f, 100f, FlickThresholdShape.Diamond)
        )
    }

    @Test
    fun tiltAndHorizontalSectorRotateAndWidenDirectionBounds() {
        val wideHorizontal = FlickGestureProfile(horizontalSectorDegrees = 110)
        // 50 degrees down-right is Bottom at 90°, but Right at 110° (halfHoriz = 55°)
        assertEquals(
            FlickDirection.Right,
            FlickGestureMath.sectorDirection(64f, 76f, wideHorizontal),
        )

        val tilted = FlickGestureProfile(tiltAngleDegrees = -20)
        // Moving slightly up-right is rotated by +20° into Right axis
        assertEquals(
            FlickDirection.Right,
            FlickGestureMath.sectorDirection(85f, -31f, tilted),
        )
    }

    @Test
    fun trackerHonorsHysteresisDirectionLockAndFastFlickAssist() {
        val profile = FlickGestureProfile(
            returnHysteresisPercent = 70,
            directionLockDegrees = 10,
            fastFlickAssistEnabled = true,
        )
        val tracker = FlickGestureTracker()
        tracker.reset(0f, 0f, 0L)

        // Cross right slowly (55dp / 1s = 55 dp/s, below fast-flick threshold)
        val enter = tracker.update(110f, 0f, 1000L, 100f, FlickThresholdShape.Radial, profile, 2f)
        assertEquals(FlickDirection.Right, enter.direction)

        // Pull back to 75px (>= 70% hysteresis): retained!
        val hold = tracker.update(75f, 0f, 1500L, 100f, FlickThresholdShape.Radial, profile, 2f)
        assertEquals(FlickDirection.Right, hold.direction)
        assertTrue(hold.hysteresisRetained)

        // Near diagonal (49° down-right, only 4° past 45° < 10° lock): stays Right!
        val locked = tracker.update(66f, 76f, 2000L, 100f, FlickThresholdShape.Radial, profile, 2f)
        assertEquals(FlickDirection.Right, locked.direction)

        // Pull back below 70%: reverts to Tap on slow gesture
        val back = tracker.update(60f, 0f, 2500L, 100f, FlickThresholdShape.Radial, profile, 2f)
        assertEquals(FlickDirection.Tap, back.direction)

        // Fast flick rebound keeps peak direction on release
        val fast = FlickGestureTracker()
        fast.reset(0f, 0f, 0L)
        fast.update(100f, 0f, 20L, 100f, FlickThresholdShape.Radial, profile, 2f)
        val release = fast.resolveRelease(20f, 0f, 40L, 100f, FlickThresholdShape.Radial, profile, 2f)
        assertEquals(FlickDirection.Right, release.direction)
        assertTrue(release.fastAssistTriggered)
    }

    @Test
    fun presetsMatchByNormalizedValues() {
        for (preset in FlickSensitivityPreset.entries) {
            assertEquals(
                preset,
                FlickSensitivityPreset.matching(preset.sensitivity, preset.shape, preset.profile),
            )
            if (!preset.profile.hasUniformDirectionScales) {
                assertTrue(
                    "Asymmetric preset ${preset.id} must use a directional shape, not Radial",
                    preset.shape != FlickThresholdShape.Radial,
                )
            }
            if (preset.shape == FlickThresholdShape.Radial) {
                assertTrue(
                    "Radial preset ${preset.id} must use uniform direction scales",
                    preset.profile.hasUniformDirectionScales,
                )
            }
            assertNotNull(preset.id)
        }
        assertEquals(
            FlickSensitivityPreset.CLASSIC_DEFAULT,
            FlickSensitivityPreset.matching(100, FlickThresholdShape.Radial, FlickGestureProfile.DEFAULT),
        )
    }

    @Test
    fun flickSurfaceSettingsNormalizesAndStaysIsolatedInRuntimeGestureSettings() {
        val rawQwerty = FlickSurfaceSettings(
            sensitivity = 999,
            thresholdShape = FlickThresholdShape.Diamond,
            profile = FlickGestureProfile(
                upScalePercent = 10,
                downScalePercent = 75,
                tiltAngleDegrees = 45,
                fastFlickAssistEnabled = true,
            ),
        )
        val source = MutableRuntimeGestureSettingsSource()
        val initial = source.snapshot()
        assertEquals(FlickSurfaceSettings.DEFAULT, initial.qwertyFlickSettings)

        val updated = source.update(
            flickSensitivity = 40,
            qwertyFlickSettings = rawQwerty,
        )
        assertEquals(40, updated.flickSensitivity)
        assertEquals(FlickThresholdShape.Radial, updated.flickThresholdShape)
        assertEquals(FlickGestureProfile.DEFAULT, updated.flickGestureProfile)
        assertEquals(200, updated.qwertyFlickSettings.sensitivity)
        assertEquals(FlickThresholdShape.Diamond, updated.qwertyFlickSettings.thresholdShape)
        assertEquals(FlickGestureProfile.MIN_SCALE_PERCENT, updated.qwertyFlickSettings.profile.upScalePercent)
        assertEquals(75, updated.qwertyFlickSettings.profile.downScalePercent)
        assertEquals(FlickGestureProfile.MAX_TILT_DEGREES, updated.qwertyFlickSettings.profile.tiltAngleDegrees)
        assertTrue(updated.qwertyFlickSettings.profile.fastFlickAssistEnabled)
        assertTrue(updated.revision > initial.revision)

        // Updating QWERTY again with identical normalized values must not bump revision
        val unchanged = source.update(qwertyFlickSettings = updated.qwertyFlickSettings)
        assertEquals(updated.revision, unchanged.revision)
    }
}

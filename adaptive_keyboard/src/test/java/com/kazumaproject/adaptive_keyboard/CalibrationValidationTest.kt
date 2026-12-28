package com.kazumaproject.adaptive_keyboard

import com.kazumaproject.adaptive_keyboard.adaptation.CalibrationMode
import com.kazumaproject.adaptive_keyboard.adaptation.CalibrationSample
import com.kazumaproject.adaptive_keyboard.adaptation.CalibrationValidation
import com.kazumaproject.adaptive_keyboard.adaptation.NaturalTextCalibrator
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickVectors
import com.kazumaproject.adaptive_keyboard.model.AdaptiveGripTag
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVisualStyle
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationValidationTest {
    private class Guide(
        val kind: AdaptiveLayoutKind,
        mode: CalibrationMode = CalibrationMode.QUICK,
        split: Boolean = false,
    ) {
        val base = AdaptivePresets.createPresetProfile(kind, AdaptiveGripTag.STANDARD, "base", "Base")
        val settings = AdaptiveSettings.defaultFor(kind)
        private val keys = if (split) AdaptivePresets.tenkeyLayout(base.keys, false) else base.keys
        private val steps = NaturalTextCalibrator.buildSteps(kind, mode, keys)
        val promptCount = steps.takeWhile { it.promptSentence != null }.size
        val samples = steps.map { step ->
            val key = keys.single { it.id == step.keyId }
            val vector = key.flickVectors?.forDirection(step.direction)
            CalibrationSample(key.id, step.direction, key.x, key.y, vector?.dx ?: 0f, vector?.dy ?: 0f)
        }

        fun profile(points: List<CalibrationSample>) =
            NaturalTextCalibrator.buildProfileFromSamples(kind, points, "candidate", "Candidate")

        fun accepts(
            candidate: AdaptiveProfile,
            previous: AdaptiveProfile = base,
            points: List<CalibrationSample> = samples,
            prompt: Int = promptCount,
            options: AdaptiveSettings = settings,
        ) = CalibrationValidation.accepts(previous, candidate, points, prompt, options, 1000, 800, 12f)
    }

    @Test
    fun bothGuidesAcceptTheirOwnKeyCentersAndFlickAxes() {
        for (mode in CalibrationMode.entries) {
            for (guide in listOf(
                Guide(AdaptiveLayoutKind.TENKEY, mode),
                Guide(AdaptiveLayoutKind.TENKEY, mode, split = true),
                Guide(AdaptiveLayoutKind.QWERTY, mode),
            )) {
                assertTrue("${guide.kind} $mode", guide.accepts(guide.profile(guide.samples)))
            }
        }
    }

    @Test
    fun coincidentCentersAreRejectedEvenWithoutAnyChangeInRecordedHits() {
        val guide = Guide(AdaptiveLayoutKind.QWERTY)
        val q = requireNotNull(guide.base.keyById("q"))
        val overlap = guide.base.copy(keys = guide.base.keys.map { if (it.id == "w") it.copy(x = q.x) else it })
        assertFalse(guide.accepts(overlap, previous = overlap))
    }

    @Test
    fun displayedCenterMustSelectItsOwnKeyEvenIfActualCentersAreDistinct() {
        val guide = Guide(AdaptiveLayoutKind.QWERTY)
        val shifted = guide.base.copy(keys = guide.base.keys.map {
            if (it.id == "f" || it.id == "g") it.copy(x = it.x + 0.055f) else it
        })
        // The shifted f/g boundary crosses the unadjusted g label, but not the Soft label.
        val soft = guide.settings.copy(visualStyle = AdaptiveVisualStyle.SOFT)
        val stealth = guide.settings.copy(visualStyle = AdaptiveVisualStyle.STEALTH)
        assertTrue(guide.accepts(shifted, previous = shifted, options = soft))
        assertFalse(guide.accepts(shifted, previous = shifted, options = stealth))
    }

    @Test
    fun splitSymbolTapCannotBecomeANumberTap() {
        val guide = Guide(AdaptiveLayoutKind.TENKEY)
        val shifted = guide.base.copy(keys = guide.base.keys.map {
            if (it.id == AdaptivePresets.KEY_ID_SYM) it.copy(x = it.x + 0.06f) else it
        })
        assertTrue(guide.accepts(shifted))
        assertFalse(Guide(AdaptiveLayoutKind.TENKEY, split = true).accepts(shifted))
    }

    @Test
    fun fixingGDoesNotExcuseLosingAPreviouslyCorrectF() {
        val guide = Guide(AdaptiveLayoutKind.QWERTY)
        fun shiftG(offset: Float) = guide.base.copy(keys = guide.base.keys.map {
            if (it.id == "g") it.copy(x = it.x + offset) else it
        })
        val points = guide.samples.map {
            when (it.keyId) {
                "f" -> it.copy(normX = it.normX + 0.045f)
                "g" -> it.copy(normX = it.normX - 0.045f)
                else -> it
            }
        }
        val previous = shiftG(0.02f)
        assertTrue(guide.accepts(guide.base, previous, points))
        assertFalse(guide.accepts(shiftG(-0.02f), previous, points))
    }

    @Test
    fun previouslyCorrectFlickMustKeepItsDirectionWhenSkewIsEnabled() {
        val guide = Guide(AdaptiveLayoutKind.TENKEY, CalibrationMode.PRECISE)
        val points = guide.samples.map {
            if (it.keyId == "a" && it.direction == AdaptiveFlickDirection.RIGHT) {
                it.copy(flickNormDx = 0.07f, flickNormDy = -0.06f)
            } else it
        }
        val tilted = guide.base.copy(keys = guide.base.keys.map {
            if (it.id == "a") it.copy(flickVectors = AdaptiveFlickVectors.defaultForAngle(25f)) else it
        })
        assertTrue(guide.accepts(tilted, points = points, options = guide.settings.copy(skewFlickEnabled = false)))
        assertFalse(guide.accepts(tilted, points = points))
    }

    @Test
    fun promptCannotMaskAnIncorrectHitWithTheGuideOnlyProfile() {
        val guide = Guide(AdaptiveLayoutKind.QWERTY, CalibrationMode.PRECISE)
        // Place one prompt i near the i/o boundary and the guided i on its opposite edge.
        val firstI = guide.samples.indexOfFirst { it.keyId == "i" }
        val points = guide.samples.mapIndexed { index, sample ->
            when {
                index == firstI -> sample.copy(normX = sample.normX + 0.04f)
                index >= guide.promptCount && sample.keyId == "i" -> sample.copy(normX = sample.normX - 0.04f)
                else -> sample
            }
        }
        val candidate = guide.profile(points)
        val options = guide.settings.copy(nextCharBoostEnabled = false)
        assertTrue(guide.accepts(candidate, points = points, prompt = 0, options = options))
        assertFalse(guide.accepts(candidate, points = points, options = options))
    }
}

package com.kazumaproject.adaptive_keyboard

import com.kazumaproject.adaptive_keyboard.adaptation.CalibrationMode
import com.kazumaproject.adaptive_keyboard.adaptation.CalibrationSample
import com.kazumaproject.adaptive_keyboard.adaptation.CorrectionSupervisedUpdater
import com.kazumaproject.adaptive_keyboard.adaptation.GripAutoDetector
import com.kazumaproject.adaptive_keyboard.adaptation.HabitObservation
import com.kazumaproject.adaptive_keyboard.adaptation.NaturalTextCalibrator
import com.kazumaproject.adaptive_keyboard.adaptation.OnlineHabitAdapter
import com.kazumaproject.adaptive_keyboard.adaptation.PendingAdaptiveStroke
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.SkewedFlickClassifier
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickVectors
import com.kazumaproject.adaptive_keyboard.model.AdaptiveGripTag
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfileCodec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVector2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SkewedFlickAndAdaptationTest {

    @Test
    fun skewedFlickClassifierAdaptsAnglesAndDirectionalLengths() {
        val baseKey = AdaptivePresets.createTenkeyBase().first { it.id == "sa" }
        // Skew clockwise by +25° and make TOP shorter (0.08) than RIGHT (0.16)
        val skewedVecs = AdaptiveFlickVectors.defaultForAngle(25f).copy(
            top = AdaptiveVector2(0.034f, -0.072f),   // ~0.08 length, tilted +25°
            right = AdaptiveVector2(0.145f, 0.068f),  // ~0.16 length, tilted +25°
        )
        val skewedKey = baseKey.copy(angleDeg = 25f, flickVectors = skewedVecs)
        val dirs = listOf(
            AdaptiveFlickDirection.LEFT,
            AdaptiveFlickDirection.TOP,
            AdaptiveFlickDirection.RIGHT,
            AdaptiveFlickDirection.BOTTOM,
        )

        // A 50° clockwise-from-top swipe (x=28, y=-24) would be RIGHT orthogonally,
        // but under +25° skewed axes it is closer to TOP (+25° vs +115°).
        val skewedRes = SkewedFlickClassifier.classify(
            key = skewedKey,
            deltaX = 28f,
            deltaY = -24f,
            keyboardWidthPx = 400f,
            availableDirections = dirs,
            skewEnabled = true,
        )
        val orthoRes = SkewedFlickClassifier.classify(
            key = skewedKey,
            deltaX = 28f,
            deltaY = -24f,
            keyboardWidthPx = 400f,
            availableDirections = dirs,
            skewEnabled = false,
        )
        assertEquals(AdaptiveFlickDirection.TOP, skewedRes.direction)
        assertEquals(AdaptiveFlickDirection.RIGHT, orthoRes.direction)
        assertTrue(skewedRes.thresholdPx < 25f) // shorter TOP vector yields lower threshold
    }

    @Test
    fun correctionSupervisedUpdaterShiftsIntendedKeyAndClearsBuffer() {
        val profile = AdaptivePresets.createPresetProfile(
            kind = AdaptiveLayoutKind.TENKEY,
            gripTag = AdaptiveGripTag.STANDARD,
            id = "sup_test",
            name = "Test",
        )
        val settings = AdaptiveSettings.defaultFor(AdaptiveLayoutKind.TENKEY).copy(
            autoAdaptEnabled = true,
            correctionSupervisedEnabled = true,
            learnRatePercent = 6,
        )
        val updater = CorrectionSupervisedUpdater()
        val naKey = profile.keyById("na")!! // x=0.50, y=0.38
        val haKey = profile.keyById("ha")!! // x=0.70, y=0.38

        // User aimed for "おはよう", touched near the boundary of na/ha (0.58, 0.38) so it landed as 'な'
        updater.recordStroke(PendingAdaptiveStroke("a", 'お', 0.30f, 0.135f, AdaptiveFlickDirection.BOTTOM, 0f, 0.11f, false))
        updater.recordStroke(PendingAdaptiveStroke("na", 'な', 0.58f, 0.38f, AdaptiveFlickDirection.TAP, 0f, 0f, false))
        updater.recordStroke(PendingAdaptiveStroke("ya", 'よ', 0.50f, 0.625f, AdaptiveFlickDirection.BOTTOM, 0f, 0.11f, false))
        updater.recordStroke(PendingAdaptiveStroke("a", 'う', 0.30f, 0.135f, AdaptiveFlickDirection.TOP, 0f, -0.11f, false))

        val outcome = updater.onReadingCommitted(
            profile = profile,
            settings = settings,
            rawReading = "おなよう",
            intendedReading = "おはよう",
        )

        // Pending buffer must be cleared on commit for privacy
        assertEquals(0, updater.pendingSize())
        assertEquals(1, outcome.appliedCorrectionCount)
        assertEquals(1, outcome.updatedProfile.habitSummary.correctionSupervisedUpdates)

        // 'ha' key center should shift leftward toward the user's actual touch point (0.58 < 0.70)
        val updatedHa = outcome.updatedProfile.keyById("ha")!!
        assertTrue("Expected ha.x (${updatedHa.x}) < original (${haKey.x})", updatedHa.x < haKey.x)
        assertNotNull(naKey)
    }

    @Test
    fun backspaceGuardDropsDeletedStrokeAndPreventsMislearning() {
        val profile = AdaptivePresets.createPresetProfile(
            kind = AdaptiveLayoutKind.TENKEY,
            gripTag = AdaptiveGripTag.STANDARD,
            id = "bs_test",
            name = "Test",
        )
        val settings = AdaptiveSettings.defaultFor(AdaptiveLayoutKind.TENKEY).copy(
            backspaceGuardEnabled = true,
            autoAdaptEnabled = true,
        )
        val updater = CorrectionSupervisedUpdater()
        updater.recordStroke(PendingAdaptiveStroke("sa", 'さ', 0.62f, 0.22f, AdaptiveFlickDirection.TAP, 0f, 0f, false))
        assertEquals(1, updater.pendingSize())

        val afterBs = updater.onBackspace(profile, settings)
        assertEquals(0, updater.pendingSize())
        assertEquals(1, afterBs.habitSummary.backspaceRollbacks)
        assertEquals(profile.keyById("sa")!!.x, afterBs.keyById("sa")!!.x, 1e-6f)
    }

    @Test
    fun lockedProfileAndDisplacementClampsPreventRunawayDrift() {
        var profile = AdaptivePresets.createPresetProfile(
            kind = AdaptiveLayoutKind.QWERTY,
            gripTag = AdaptiveGripTag.STANDARD,
            id = "clamp_test",
            name = "Test",
        )
        val settings = AdaptiveSettings.defaultFor(AdaptiveLayoutKind.QWERTY).copy(
            autoAdaptEnabled = true,
            learnRatePercent = 12,
        )
        val baseF = profile.keyById("f")!!
        // Hammer 50 extreme far-right taps on 'f'
        repeat(50) {
            profile = OnlineHabitAdapter.applyObservation(
                profile = profile,
                settings = settings,
                observation = HabitObservation(keyId = "f", normX = 0.99f, normY = 0.99f),
            )
        }
        val driftedF = profile.keyById("f")!!
        assertTrue("Displacement must stay clamped", abs(driftedF.x - baseF.baseX) <= 0.061f)
        assertTrue("Size must stay clamped", driftedF.sizeWeight in 0.75f..1.38f)

        // Locked profile must not change at all
        val locked = profile.copy(locked = true)
        val afterLocked = OnlineHabitAdapter.applyObservation(
            profile = locked,
            settings = settings,
            observation = HabitObservation(keyId = "f", normX = 0.1f, normY = 0.1f),
        )
        assertEquals(locked, afterLocked)
    }

    @Test
    fun naturalTextCalibratorGeneratesValidProfilesForTenkeyAndQwerty() {
        val tenkeySteps = NaturalTextCalibrator.buildSteps(AdaptiveLayoutKind.TENKEY, CalibrationMode.PRECISE)
        assertTrue(tenkeySteps.size >= 15)
        assertNotNull(tenkeySteps.first().promptSentence)

        val tenkeySamples = tenkeySteps.map { step ->
            val base = AdaptivePresets.createTenkeyBase().first { it.id == step.keyId }
            CalibrationSample(
                keyId = step.keyId,
                direction = step.direction,
                normX = (base.baseX + 0.02f).coerceIn(0.06f, 0.94f),
                normY = (base.baseY - 0.015f).coerceIn(0.08f, 0.92f),
                flickNormDx = if (step.direction == AdaptiveFlickDirection.RIGHT) 0.11f else if (step.direction == AdaptiveFlickDirection.LEFT) -0.11f else 0.02f,
                flickNormDy = if (step.direction == AdaptiveFlickDirection.TOP) -0.11f else if (step.direction == AdaptiveFlickDirection.BOTTOM) 0.11f else 0f,
            )
        }
        val tenkeyProfile = NaturalTextCalibrator.buildProfileFromSamples(
            kind = AdaptiveLayoutKind.TENKEY,
            samples = tenkeySamples,
            profileId = "cal_tk",
            profileName = "Calibrated 12Key",
        )
        assertEquals(20, tenkeyProfile.keys.size)
        assertEquals(tenkeySamples.size, tenkeyProfile.habitSummary.totalSamples)

        val qwertySteps = NaturalTextCalibrator.buildSteps(AdaptiveLayoutKind.QWERTY, CalibrationMode.QUICK)
        assertEquals(AdaptivePresets.createQwertyBase().size, qwertySteps.size)
        val qwertySamples = qwertySteps.map { step ->
            val base = AdaptivePresets.createQwertyBase().first { it.id == step.keyId }
            CalibrationSample(step.keyId, AdaptiveFlickDirection.TAP, base.baseX, base.baseY + 0.01f)
        }
        val qwertyProfile = NaturalTextCalibrator.buildProfileFromSamples(
            kind = AdaptiveLayoutKind.QWERTY,
            samples = qwertySamples,
            profileId = "cal_qw",
            profileName = "Calibrated QWERTY",
        )
        assertEquals(35, qwertyProfile.keys.size)
    }

    @Test
    fun everyCalibrationModeMeasuresAllVisibleKeysIncludingSideKeys() {
        for (kind in AdaptiveLayoutKind.entries) {
            val base = AdaptivePresets.createBaseKeys(kind)
            val splitOptions = if (kind == AdaptiveLayoutKind.TENKEY) listOf(false, true) else listOf(false)
            for (split in splitOptions) {
                val keys = if (split) AdaptivePresets.tenkeyLayout(base, useThreeStateKeyboard = false) else base
                val expected = base.mapTo(mutableSetOf()) { it.id }
                if (split) expected += AdaptivePresets.KEY_ID_NUMBER
                for (mode in CalibrationMode.entries) {
                    val steps = NaturalTextCalibrator.buildSteps(kind, mode, keys)
                    val prompt = steps.takeWhile { it.promptSentence != null }
                    if (mode == CalibrationMode.QUICK) {
                        assertTrue(prompt.isEmpty())
                        assertEquals(keys.size, steps.size)
                    } else {
                        val text = requireNotNull(prompt.first().promptSentence)
                        assertEquals(text.indices.toList(), prompt.map { it.sentenceCharIndex }.distinct())
                    }
                    val taps = steps.drop(prompt.size).filter { it.direction == AdaptiveFlickDirection.TAP }
                    assertEquals("$kind $mode", expected, taps.map { it.keyId }.toSet())
                    assertEquals(keys.size, taps.size)
                    val samples = steps.mapIndexed { i, step ->
                        assertEquals(i, step.index)
                        assertEquals(steps.size, step.total)
                        val key = keys.single { it.id == step.keyId }
                        CalibrationSample(key.id, step.direction, key.baseX + 0.01f, key.baseY)
                    }
                    val profile = NaturalTextCalibrator.buildProfileFromSamples(kind, samples, "test", "Test")
                    assertEquals(base.map { it.id }, profile.keys.map { it.id })
                    assertTrue(profile.keys.all { it.sampleCount > 0 })
                    // A uniform translation is neither a spread nor a tilt. This includes
                    // the two controls that share the number/symbol anchor.
                    for (key in profile.keys) {
                        val original = base.single { it.id == key.id }
                        assertEquals(key.id, original.sizeWeight, key.sizeWeight, 0.0001f)
                        assertEquals(key.id, original.angleDeg, key.angleDeg, 0.0001f)
                    }
                    if (split) {
                        val symbol = requireNotNull(profile.keyById(AdaptivePresets.KEY_ID_SYM))
                        assertEquals(2, symbol.sampleCount)
                        assertEquals(symbol.baseX + 0.01f, symbol.x, 0.0001f)
                    }
                }
            }
        }
    }

    @Test
    fun preciseTenkeyIncludesAvailableFlicks() {
        val steps = NaturalTextCalibrator.buildSteps(AdaptiveLayoutKind.TENKEY, CalibrationMode.PRECISE)
        val smallYo = steps.filter { it.promptSentence?.get(it.sentenceCharIndex) == 'ょ' }
        assertEquals(listOf("ya", AdaptivePresets.KEY_ID_DAKUTEN), smallYo.map { it.keyId })
        assertEquals(listOf(AdaptiveFlickDirection.BOTTOM, AdaptiveFlickDirection.TAP), smallYo.map { it.direction })
        for ((keyId, chars) in AdaptivePresets.TENKEY_KANA_MAP) {
            assertEquals(
                listOf(AdaptiveFlickDirection.TAP) + chars.availableDirections(),
                steps.filter { it.promptSentence == null && it.keyId == keyId }.map { it.direction },
            )
        }
    }

    @Test
    fun gripAutoDetectorUsesHysteresisAndRespectsManualPin() {
        val detector = GripAutoDetector(requiredStreak = 3)
        // First two right-skewed strokes should not trigger switch
        assertNull(detector.recordAndDetect(AdaptiveGripTag.LEFT, 0.65f, flickTiltDeg = 12f, rollDeg = 12f))
        assertNull(detector.recordAndDetect(AdaptiveGripTag.LEFT, 0.68f, flickTiltDeg = 13f, rollDeg = 13f))
        assertNull(detector.recordAndDetect(AdaptiveGripTag.LEFT, 0.66f, flickTiltDeg = 11f, rollDeg = 11f))
        assertNull(detector.recordAndDetect(AdaptiveGripTag.LEFT, 0.67f, flickTiltDeg = 12f, rollDeg = 12f))
        // Third consecutive confirmation after window ready triggers switch to RIGHT
        assertEquals(
            AdaptiveGripTag.RIGHT,
            detector.recordAndDetect(AdaptiveGripTag.LEFT, 0.69f, flickTiltDeg = 14f, rollDeg = 14f),
        )

        detector.pinManualGrip()
        repeat(6) {
            assertNull(detector.recordAndDetect(AdaptiveGripTag.RIGHT, 0.30f, flickTiltDeg = -14f, rollDeg = -14f))
        }
    }

    @Test
    fun profileCodecRoundTripAndDefensiveReconciliation() {
        val original = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY).first()
        val encoded = AdaptiveProfileCodec.encodeProfiles(listOf(original))
        val decoded = AdaptiveProfileCodec.decodeProfiles(encoded)
        assertEquals(1, decoded.size)
        assertEquals(original.id, decoded.first().id)
        assertEquals(20, decoded.first().keys.size)

        // Malformed JSON should safely return empty list without throwing
        assertTrue(AdaptiveProfileCodec.decodeProfiles("{broken_json").isEmpty())
    }

    @Test
    fun qwertyRomajiCommitLearnsFromBufferedAsciiStrokes() {
        val profile = AdaptivePresets.createPresetProfile(
            kind = AdaptiveLayoutKind.QWERTY,
            gripTag = AdaptiveGripTag.STANDARD,
            id = "test_qwerty_romaji_learn",
            name = "Test",
        )
        val settings = AdaptiveSettings.defaultFor(AdaptiveLayoutKind.QWERTY).copy(
            autoAdaptEnabled = true,
            learnRatePercent = 6,
        )
        val updater = CorrectionSupervisedUpdater()
        val aKey = profile.keyById("a")!!
        val iKey = profile.keyById("i")!!
        updater.recordStroke(
            PendingAdaptiveStroke(
                keyId = "a",
                committedChar = 'a',
                normX = aKey.x + 0.02f,
                normY = aKey.y,
                flickDirection = null,
                flickNormDx = 0f,
                flickNormDy = 0f,
                guardPrevented = false,
            ),
        )
        updater.recordStroke(
            PendingAdaptiveStroke(
                keyId = "i",
                committedChar = 'i',
                normX = iKey.x - 0.02f,
                normY = iKey.y,
                flickDirection = null,
                flickNormDx = 0f,
                flickNormDy = 0f,
                guardPrevented = false,
            ),
        )
        // Raw reading is Japanese kana ("あい") while strokes are Latin keys ('a', 'i')
        val outcome = updater.onReadingCommitted(
            profile = profile,
            settings = settings,
            rawReading = "あい",
            intendedReading = "あい",
        )
        assertEquals(2, outcome.appliedOnlineCount)
        assertEquals(2, outcome.updatedProfile.habitSummary.totalSamples)
        assertTrue("Key 'a' x should adapt rightward", outcome.updatedProfile.keyById("a")!!.x > aKey.x)
        assertTrue("Key 'i' x should adapt leftward", outcome.updatedProfile.keyById("i")!!.x < iKey.x)
        assertEquals(0, updater.pendingSize())
    }

    @Test
    fun qwertyRomajiCommitWithPunctuationAndDirectFlushDoNotDoubleLearn() {
        val profile = AdaptivePresets.createPresetProfile(
            kind = AdaptiveLayoutKind.QWERTY,
            gripTag = AdaptiveGripTag.STANDARD,
            id = "test_qwerty_punc_direct",
            name = "Test",
        )
        val settings = AdaptiveSettings.defaultFor(AdaptiveLayoutKind.QWERTY).copy(
            autoAdaptEnabled = true,
            learnRatePercent = 6,
        )
        val updater = CorrectionSupervisedUpdater()
        val aKey = profile.keyById("a")!!
        val toutenKey = profile.keyById(AdaptivePresets.KEY_ID_TOUTEN)!!

        // Romaji commit containing Japanese punctuation ('、') must still learn all strokes
        updater.recordStroke(PendingAdaptiveStroke("a", 'a', aKey.x + 0.015f, aKey.y, null, 0f, 0f, false))
        updater.recordStroke(PendingAdaptiveStroke(AdaptivePresets.KEY_ID_TOUTEN, '、', toutenKey.x, toutenKey.y, null, 0f, 0f, false))
        val romajiOutcome = updater.onReadingCommitted(profile, settings, rawReading = "あ、", intendedReading = "あ、")
        assertEquals(2, romajiOutcome.appliedOnlineCount)
        assertEquals(0, updater.pendingSize())

        // Direct flush must not push into pending buffer or double-learn if commit fires afterward
        val directStroke = PendingAdaptiveStroke("a", 'a', aKey.x + 0.02f, aKey.y, null, 0f, 0f, false)
        val afterDirect = updater.flushDirectStroke(profile, settings, directStroke)
        assertEquals(1, afterDirect.habitSummary.totalSamples)
        assertEquals(0, updater.pendingSize())
        val afterCommit = updater.onReadingCommitted(afterDirect, settings, rawReading = "a", intendedReading = "a")
        assertEquals(0, afterCommit.appliedOnlineCount)
        assertEquals(1, afterCommit.updatedProfile.habitSummary.totalSamples)
    }

    @Test
    fun codecAndOnlineAdapterResistMalformedNullFieldsOversizedJsonAndNaN() {
        // Gson partial JSON missing keys/habitSummary/id/name must reconcile cleanly without NPE
        val partial = AdaptiveProfileCodec.decodeProfiles("""{"layoutKind":"TENKEY"}""")
        assertEquals(1, partial.size)
        assertEquals(20, partial.first().keys.size)
        assertTrue(partial.first().id.isNotBlank())

        // Missing layoutKind is rejected safely
        assertTrue(AdaptiveProfileCodec.decodeProfiles("""{"id":"bad"}""").isEmpty())

        // Oversized JSON payload is rejected safely
        val huge = "[" + " ".repeat(AdaptiveProfileCodec.MAX_JSON_LENGTH + 16) + "]"
        assertTrue(AdaptiveProfileCodec.decodeProfiles(huge).isEmpty())

        // Non-finite NaN / Infinity observations must leave profile untouched (never wiping learned state)
        val base = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY).first()
        val settings = AdaptiveSettings.defaultFor(AdaptiveLayoutKind.TENKEY).copy(autoAdaptEnabled = true, learnRatePercent = 6)
        val afterNaN = OnlineHabitAdapter.applyObservation(
            profile = base,
            settings = settings,
            observation = HabitObservation("a", Float.NaN, 0.5f, AdaptiveFlickDirection.RIGHT, Float.POSITIVE_INFINITY, 0f),
        )
        assertEquals(base, afterNaN)
        assertEquals(base.habitSummary, base.habitSummary.recordHeatmapHit(Float.NaN, Float.NEGATIVE_INFINITY))
    }
}

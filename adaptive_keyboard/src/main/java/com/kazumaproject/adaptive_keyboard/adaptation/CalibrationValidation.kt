package com.kazumaproject.adaptive_keyboard.adaptation

import com.kazumaproject.adaptive_keyboard.geometry.AdaptiveHitTest
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.CapsuleVoronoiField
import com.kazumaproject.adaptive_keyboard.geometry.PreparedKeyGeometry
import com.kazumaproject.adaptive_keyboard.geometry.SkewedFlickClassifier
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings

/** Settings only. Check the fitted layout before replacing the active one. */
object CalibrationValidation {
    fun accepts(
        previous: AdaptiveProfile,
        candidate: AdaptiveProfile,
        samples: List<CalibrationSample>,
        promptCount: Int,
        settings: AdaptiveSettings,
        width: Int,
        height: Int,
        touchSlopPx: Float,
    ): Boolean {
        val kind = candidate.layoutKind
        if (width <= 0 || height <= 0 || kind != previous.layoutKind || promptCount !in samples.indices) return false
        val split = kind == AdaptiveLayoutKind.TENKEY && samples.any { it.keyId == AdaptivePresets.KEY_ID_NUMBER }
        fun prepare(profile: AdaptiveProfile, morph: Float = 1f): List<PreparedKeyGeometry> {
            val keys = if (split) AdaptivePresets.tenkeyLayout(profile.keys, false) else profile.keys
            return CapsuleVoronoiField.prepare(keys, width, height, kind, morph)
        }

        val proposed = prepare(candidate)
        val visible = prepare(candidate, settings.effectiveVisualMorphStrength())
        // Soft/Stealth labels can be in different places from their touch centers.
        for (key in visible + proposed) {
            val hit = AdaptiveHitTest.resolvePrepared(
                key.cx, key.cy, proposed, width, kind, settings.functionKeyGuardEnabled,
            )
            if (hit?.key?.id != key.spec.id || hit.nearestMarginPx <= 0f) return false
        }

        val current = prepare(previous)
        // In Precise, hold out the entire sentence. Only the separate all-key pass
        // contributes to this independent fit. The final fit uses both passes.
        val guideOnly = if (promptCount > 0) {
            prepare(NaturalTextCalibrator.buildProfileFromSamples(
                kind, samples.drop(promptCount), candidate.id, candidate.name,
            ))
        } else null
        var lastChar: Char? = null
        for ((index, sample) in samples.withIndex()) {
            val boost = NextCharWeightBooster.computeBoostPx(
                kind, settings.nextCharBoostEnabled, romajiMode = true, lastTypedChar = lastChar,
                hasComposingText = lastChar != null, keyboardWidthPx = width,
            )
            fun matches(field: List<PreparedKeyGeometry>): Boolean {
                val hit = AdaptiveHitTest.resolvePrepared(
                    sample.normX * width, sample.normY * height, field, width, kind,
                    settings.functionKeyGuardEnabled, boost,
                ) ?: return false
                if (hit.key.id != sample.keyId) return false
                if (kind != AdaptiveLayoutKind.TENKEY) return true
                val chars = AdaptivePresets.TENKEY_KANA_MAP[hit.key.id] ?: return true
                return SkewedFlickClassifier.classify(
                    hit.key, sample.flickNormDx * width, sample.flickNormDy * width, width.toFloat(),
                    chars.availableDirections(), settings.skewFlickEnabled, touchSlopPx,
                ).direction == sample.direction
            }

            // A gain on another key cannot cancel a newly missed touch.
            if (matches(current)) {
                if (!matches(proposed)) return false
                if (index < promptCount && guideOnly != null && !matches(guideOnly)) return false
            }
            lastChar = when {
                index + 1 >= promptCount -> null
                kind == AdaptiveLayoutKind.QWERTY -> sample.keyId.singleOrNull()
                else -> AdaptivePresets.TENKEY_KANA_MAP[sample.keyId]?.charFor(sample.direction)
            }
        }
        return true
    }
}

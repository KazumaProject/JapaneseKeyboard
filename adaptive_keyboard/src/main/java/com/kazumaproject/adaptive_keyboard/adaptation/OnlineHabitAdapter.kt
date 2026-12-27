package com.kazumaproject.adaptive_keyboard.adaptation

import com.kazumaproject.adaptive_keyboard.geometry.SkewedFlickClassifier
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickVectors
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVector2
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

data class HabitObservation(
    val keyId: String,
    val normX: Float,
    val normY: Float,
    val flickDirection: AdaptiveFlickDirection? = null,
    val flickNormDx: Float = 0f,
    val flickNormDy: Float = 0f,
    val guardPrevented: Boolean = false,
)

/**
 * Online bounded EMA updater for key centers, variance-based size weights, and skewed flick vectors.
 * Enforces strict displacement/size clamps and weak prior pull toward the base layout so adaptation
 * never collapses or drifts out of bounds.
 */
object OnlineHabitAdapter {

    private const val PRIOR_PULL_FACTOR = 0.06f
    private const val TENKEY_MAX_SHIFT = 0.095f
    private const val QWERTY_MAX_SHIFT = 0.060f

    fun applyObservation(
        profile: AdaptiveProfile,
        settings: AdaptiveSettings,
        observation: HabitObservation,
        learningMultiplier: Float = 1.0f,
        isCorrectionSupervised: Boolean = false,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): AdaptiveProfile {
        if (profile.locked) return profile
        if (!observation.normX.isFinite() || !observation.normY.isFinite()) return profile
        val safeMultiplier = if (learningMultiplier.isFinite()) learningMultiplier else 1.0f
        val baseLr = settings.effectiveLearnRate()
        if (baseLr <= 0f || (!settings.autoAdaptEnabled && !isCorrectionSupervised)) {
            return if (observation.guardPrevented) {
                profile.copy(
                    habitSummary = profile.habitSummary.copy(
                        guardPreventedCount = profile.habitSummary.guardPreventedCount + 1,
                    ),
                )
            } else {
                profile
            }
        }

        val lr = (baseLr * safeMultiplier).coerceIn(0.005f, 0.22f)
        val maxShift = if (profile.layoutKind == AdaptiveLayoutKind.TENKEY) TENKEY_MAX_SHIFT else QWERTY_MAX_SHIFT

        var updated = false
        val newKeys = profile.keys.map { key ->
            if (key.id != observation.keyId) return@map key
            updated = true
            updateSingleKey(
                key = key,
                obs = observation,
                lr = lr,
                maxShift = maxShift,
                skewFlickEnabled = settings.skewFlickEnabled && profile.layoutKind == AdaptiveLayoutKind.TENKEY,
            )
        }
        if (!updated) return profile

        val avgTilt = computeAverageTilt(newKeys, profile.layoutKind)
        val prevSummary = profile.habitSummary
        val nextSummary = prevSummary
            .recordHeatmapHit(observation.normX, observation.normY)
            .copy(
                totalSamples = prevSummary.totalSamples + 1,
                correctionSupervisedUpdates = prevSummary.correctionSupervisedUpdates + if (isCorrectionSupervised) 1 else 0,
                guardPreventedCount = prevSummary.guardPreventedCount + if (observation.guardPrevented) 1 else 0,
                avgFlickTiltDeg = avgTilt,
            )

        return profile.copy(
            keys = newKeys,
            habitSummary = nextSummary,
            updatedAtEpochMs = nowEpochMs,
        ).sanitized()
    }

    private fun updateSingleKey(
        key: AdaptiveKeySpec,
        obs: HabitObservation,
        lr: Float,
        maxShift: Float,
        skewFlickEnabled: Boolean,
    ): AdaptiveKeySpec {
        val rawNextX = key.x + (obs.normX - key.x) * lr + (key.baseX - key.x) * (lr * PRIOR_PULL_FACTOR)
        val rawNextY = key.y + (obs.normY - key.y) * lr + (key.baseY - key.y) * (lr * PRIOR_PULL_FACTOR)

        val nextX = rawNextX.coerceIn(
            (key.baseX - maxShift).coerceAtLeast(0.04f),
            (key.baseX + maxShift).coerceAtMost(0.96f),
        )
        val nextY = rawNextY.coerceIn(
            (key.baseY - maxShift).coerceAtLeast(0.06f),
            (key.baseY + maxShift).coerceAtMost(0.94f),
        )

        val dx = obs.normX - key.x
        val dy = obs.normY - key.y
        val errSq = dx * dx + dy * dy
        val nextVar = key.varianceNormSq * (1f - lr) + errSq * lr

        // Expand slightly when hits scatter around the border; gently relax back when centered.
        val spreadTarget = (0.96f + (kotlin.math.sqrt(nextVar.toDouble()).toFloat() * 4.2f)).coerceIn(0.82f, 1.36f)
        val nextSize = (key.sizeWeight + (spreadTarget - key.sizeWeight) * (lr * 0.65f))
            .coerceIn(0.75f, 1.38f)

        var nextVecs = key.flickVectors
        var nextAngle = key.angleDeg
        val dir = obs.flickDirection
        if (skewFlickEnabled && dir != null && dir != AdaptiveFlickDirection.TAP && nextVecs != null &&
            obs.flickNormDx.isFinite() && obs.flickNormDy.isFinite()
        ) {
            val fLen = hypot(obs.flickNormDx, obs.flickNormDy)
            if (fLen >= 0.035f) {
                val clampedLen = fLen.coerceIn(0.065f, 0.21f)
                val fAng = atan2(obs.flickNormDy.toDouble(), obs.flickNormDx.toDouble())
                val targetDx = (cos(fAng) * clampedLen).toFloat()
                val targetDy = (sin(fAng) * clampedLen).toFloat()
                val cur = nextVecs.forDirection(dir)
                if (cur != null) {
                    val vecLr = (lr * 1.6f).coerceAtMost(0.28f)
                    val updatedVec = AdaptiveVector2(
                        dx = cur.dx + (targetDx - cur.dx) * vecLr,
                        dy = cur.dy + (targetDy - cur.dy) * vecLr,
                    )
                    nextVecs = nextVecs.withDirection(dir, updatedVec).sanitized()
                    val targetAngle = SkewedFlickClassifier.averageTiltDegrees(nextVecs)
                    nextAngle = (key.angleDeg + (targetAngle - key.angleDeg) * (lr * 0.8f)).coerceIn(-30f, 30f)
                }
            }
        }

        return key.copy(
            x = nextX,
            y = nextY,
            sizeWeight = nextSize,
            angleDeg = nextAngle,
            flickVectors = nextVecs,
            sampleCount = key.sampleCount + 1,
            varianceNormSq = nextVar,
        )
    }

    private fun computeAverageTilt(keys: List<AdaptiveKeySpec>, kind: AdaptiveLayoutKind): Float {
        if (kind == AdaptiveLayoutKind.TENKEY) {
            val vecKeys = keys.mapNotNull { it.flickVectors }
            if (vecKeys.isEmpty()) return 0f
            return vecKeys.map { SkewedFlickClassifier.averageTiltDegrees(it) }.average().toFloat()
        }
        val charKeys = keys.filter { it.angleDeg != 0f }
        if (charKeys.isEmpty()) return 0f
        return charKeys.map { it.angleDeg }.average().toFloat()
    }
}

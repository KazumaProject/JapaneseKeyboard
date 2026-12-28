package com.kazumaproject.adaptive_keyboard.geometry

import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeyRole
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind

data class AdaptiveHitResult(
    val key: AdaptiveKeySpec,
    val nearestMarginPx: Float,
    val runnerUpKey: AdaptiveKeySpec?,
    val guardPrevented: Boolean,
)

/**
 * Resolves touch coordinates against the full adapted Voronoi distance field,
 * layering:
 * 1. Function-key asymmetric inner guard (protects character keys against accidental delete/enter).
 * 2. Optional invisible next-character prediction boost (micro-expands likely next keys).
 */
object AdaptiveHitTest {

    private const val TENKEY_GUARD_WIDTH_RATIO = 0.032f
    private const val QWERTY_GUARD_WIDTH_RATIO = 0.018f

    fun resolve(
        px: Float,
        py: Float,
        keys: List<AdaptiveKeySpec>,
        widthPx: Int,
        heightPx: Int,
        layoutKind: AdaptiveLayoutKind,
        functionKeyGuardEnabled: Boolean = true,
        dynamicBoostPx: Map<String, Float> = emptyMap(),
    ): AdaptiveHitResult? {
        if (keys.isEmpty() || widthPx <= 0 || heightPx <= 0) return null
        val prepared = CapsuleVoronoiField.prepare(
            keys = keys,
            widthPx = widthPx,
            heightPx = heightPx,
            layoutKind = layoutKind,
            // Hit-testing ALWAYS uses the fully adapted geometry (even in STEALTH visual mode).
            visualMorphStrength = 1.0f,
        )
        return resolvePrepared(
            px = px,
            py = py,
            prepared = prepared,
            widthPx = widthPx,
            layoutKind = layoutKind,
            functionKeyGuardEnabled = functionKeyGuardEnabled,
            dynamicBoostPx = dynamicBoostPx,
        )
    }

    fun resolvePrepared(
        px: Float,
        py: Float,
        prepared: List<PreparedKeyGeometry>,
        widthPx: Int,
        layoutKind: AdaptiveLayoutKind,
        functionKeyGuardEnabled: Boolean = true,
        dynamicBoostPx: Map<String, Float> = emptyMap(),
    ): AdaptiveHitResult? {
        if (prepared.isEmpty()) return null
        val guardPenaltyPx = if (functionKeyGuardEnabled) {
            widthPx * if (layoutKind == AdaptiveLayoutKind.TENKEY) TENKEY_GUARD_WIDTH_RATIO else QWERTY_GUARD_WIDTH_RATIO
        } else {
            0f
        }

        val tmp = FloatArray(3)
        var rawBestIdx = 0
        var rawBestF = Float.MAX_VALUE

        var bestIdx = 0
        var bestF = Float.MAX_VALUE
        var secondIdx = -1
        var secondF = Float.MAX_VALUE

        var frameIdx = -1
        var frameDistance = Float.NEGATIVE_INFINITY
        for (i in prepared.indices) {
            val g = prepared[i]
            if (g.frame != null) {
                val distance = g.frame.distance(px, py, 0f)
                if (distance > frameDistance) {
                    frameIdx = i
                    frameDistance = distance
                }
                continue
            }
            CapsuleVoronoiField.evalDistAndGrad(g, px, py, tmp)
            val baseF = tmp[0]
            if (baseF < rawBestF) {
                rawBestF = baseF
                rawBestIdx = i
            }

            val guard = if (g.spec.role != AdaptiveKeyRole.CHAR) guardPenaltyPx else 0f
            val boost = dynamicBoostPx[g.spec.id] ?: 0f
            val adjustedF = baseF + guard - boost

            if (adjustedF < bestF) {
                secondF = bestF
                secondIdx = bestIdx
                bestF = adjustedF
                bestIdx = i
            } else if (adjustedF < secondF) {
                secondF = adjustedF
                secondIdx = i
            }
        }

        // Measure the closest fixed key against its boundary, while still
        // applying the same guard and prediction adjustments as for free keys.
        if (frameIdx >= 0) {
            val key = prepared[frameIdx].spec
            val guard = if (key.role != AdaptiveKeyRole.CHAR) guardPenaltyPx else 0f
            val score = rawBestF - frameDistance + guard - (dynamicBoostPx[key.id] ?: 0f)
            if (frameDistance >= 0f || rawBestF == Float.MAX_VALUE) rawBestIdx = frameIdx
            if (score < bestF || rawBestF == Float.MAX_VALUE) {
                secondIdx = bestIdx
                secondF = bestF
                bestIdx = frameIdx
                bestF = score
            } else if (score < secondF) {
                secondIdx = frameIdx
                secondF = score
            }
        }
        val winner = prepared[bestIdx].spec
        val runnerUp = if (secondIdx >= 0) prepared[secondIdx].spec else null
        val marginPx = if (secondIdx >= 0) (secondF - bestF).coerceAtLeast(0f) else Float.MAX_VALUE
        val rawWinner = prepared[rawBestIdx].spec
        val guardPrevented = functionKeyGuardEnabled &&
            rawWinner.role != AdaptiveKeyRole.CHAR &&
            winner.role == AdaptiveKeyRole.CHAR

        return AdaptiveHitResult(
            key = winner,
            nearestMarginPx = marginPx,
            runnerUpKey = runnerUp,
            guardPrevented = guardPrevented,
        )
    }
}

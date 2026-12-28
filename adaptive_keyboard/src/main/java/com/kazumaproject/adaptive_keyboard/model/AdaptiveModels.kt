package com.kazumaproject.adaptive_keyboard.model

import kotlin.math.cos
import kotlin.math.sin

enum class AdaptiveLayoutKind {
    TENKEY,
    QWERTY,
}

enum class AdaptiveSurfaceKey {
    PORTRAIT,
    LANDSCAPE,
    FLOATING,
}

enum class AdaptiveVisualStyle(val prefValue: String) {
    ORGANIC_FULL("organic_full"),
    SOFT("soft"),
    STEALTH("stealth");

    companion object {
        fun fromPrefValue(value: String?, fallback: AdaptiveVisualStyle): AdaptiveVisualStyle =
            entries.firstOrNull { it.prefValue == value } ?: fallback
    }
}

enum class AdaptiveGripTag {
    STANDARD,
    RIGHT,
    LEFT,
    TWO_HANDS,
    CUSTOM,
}

enum class AdaptiveFlickDirection {
    TAP,
    LEFT,
    TOP,
    RIGHT,
    BOTTOM,
}

enum class AdaptiveKeyRole {
    CHAR,
    SPECIAL,
    ACTION,
}

/**
 * Normalized 2D vector expressed as fractions of the keyboard width.
 */
data class AdaptiveVector2(
    val dx: Float,
    val dy: Float,
) {
    fun sanitized(defaultDx: Float, defaultDy: Float): AdaptiveVector2 {
        val sx = if (dx.isFinite()) dx.coerceIn(-0.45f, 0.45f) else defaultDx
        val sy = if (dy.isFinite()) dy.coerceIn(-0.45f, 0.45f) else defaultDy
        return AdaptiveVector2(sx, sy)
    }
}

/**
 * Per-key non-orthogonal 4-way flick vectors (normalized to keyboard width).
 */
data class AdaptiveFlickVectors(
    val left: AdaptiveVector2,
    val top: AdaptiveVector2,
    val right: AdaptiveVector2,
    val bottom: AdaptiveVector2,
) {
    fun forDirection(direction: AdaptiveFlickDirection): AdaptiveVector2? = when (direction) {
        AdaptiveFlickDirection.LEFT -> left
        AdaptiveFlickDirection.TOP -> top
        AdaptiveFlickDirection.RIGHT -> right
        AdaptiveFlickDirection.BOTTOM -> bottom
        AdaptiveFlickDirection.TAP -> null
    }

    fun withDirection(direction: AdaptiveFlickDirection, vec: AdaptiveVector2): AdaptiveFlickVectors = when (direction) {
        AdaptiveFlickDirection.LEFT -> copy(left = vec)
        AdaptiveFlickDirection.TOP -> copy(top = vec)
        AdaptiveFlickDirection.RIGHT -> copy(right = vec)
        AdaptiveFlickDirection.BOTTOM -> copy(bottom = vec)
        AdaptiveFlickDirection.TAP -> this
    }

    fun rotatedBy(deltaDeg: Float): AdaptiveFlickVectors {
        val rad = Math.toRadians(deltaDeg.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        fun rot(v: AdaptiveVector2) = AdaptiveVector2(v.dx * c - v.dy * s, v.dx * s + v.dy * c)
        return AdaptiveFlickVectors(rot(left), rot(top), rot(right), rot(bottom))
    }

    fun scaledBy(factor: Float): AdaptiveFlickVectors {
        val safe = factor.coerceIn(0.4f, 2.0f)
        fun sc(v: AdaptiveVector2) = AdaptiveVector2(v.dx * safe, v.dy * safe)
        return AdaptiveFlickVectors(sc(left), sc(top), sc(right), sc(bottom))
    }

    fun sanitized(): AdaptiveFlickVectors {
        val def = defaultForAngle(0f)
        return AdaptiveFlickVectors(
            left = left.sanitized(def.left.dx, def.left.dy),
            top = top.sanitized(def.top.dx, def.top.dy),
            right = right.sanitized(def.right.dx, def.right.dy),
            bottom = bottom.sanitized(def.bottom.dx, def.bottom.dy),
        )
    }

    companion object {
        const val DEFAULT_FLICK_LEN_NORM = 0.115f

        fun defaultForAngle(angleDeg: Float, scale: Float = 1.0f): AdaptiveFlickVectors {
            val rad = Math.toRadians(angleDeg.toDouble())
            val c = cos(rad).toFloat()
            val s = sin(rad).toFloat()
            val len = DEFAULT_FLICK_LEN_NORM * scale.coerceIn(0.55f, 1.65f)
            fun rot(x: Float, y: Float) = AdaptiveVector2(x * c - y * s, x * s + y * c)
            return AdaptiveFlickVectors(
                left = rot(-len, 0f),
                top = rot(0f, -len),
                right = rot(len, 0f),
                bottom = rot(0f, len),
            )
        }
    }
}

/** Distances from a manually placed anchor to its cell edges, before the gutter. */
data class ManualKeyFrame(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    fun isValid(): Boolean =
        left > 0f && right > 0f && top > 0f && bottom > 0f && left + right < 1f && top + bottom < 1f
}

data class AdaptiveKeySpec(
    val id: String,
    val label: String,
    val role: AdaptiveKeyRole,
    val baseX: Float,
    val baseY: Float,
    val x: Float = baseX,
    val y: Float = baseY,
    val sizeWeight: Float = 1.0f,
    val angleDeg: Float = 0f,
    val halfSegX: Float = 0f,
    val halfSegY: Float = 0f,
    val flickScale: Float = 1.0f,
    val flickVectors: AdaptiveFlickVectors? = null,
    val sampleCount: Int = 0,
    val varianceNormSq: Float = 0f,
    val manualFrame: ManualKeyFrame? = null,
) {
    fun sanitized(): AdaptiveKeySpec {
        val bx = baseX.finiteOr(0.5f).coerceIn(0.03f, 0.97f)
        val by = baseY.finiteOr(0.5f).coerceIn(0.05f, 0.95f)
        return copy(
            baseX = bx,
            baseY = by,
            x = x.finiteOr(bx).coerceIn(0.03f, 0.97f),
            y = y.finiteOr(by).coerceIn(0.05f, 0.95f),
            sizeWeight = sizeWeight.finiteOr(1.0f).coerceIn(MIN_SIZE_WEIGHT, MAX_SIZE_WEIGHT),
            angleDeg = angleDeg.finiteOr(0f).coerceIn(-MAX_ANGLE_DEG, MAX_ANGLE_DEG),
            halfSegX = halfSegX.finiteOr(0f).coerceIn(0f, 0.30f),
            halfSegY = halfSegY.finiteOr(0f).coerceIn(0f, 0.30f),
            flickScale = flickScale.finiteOr(1.0f).coerceIn(0.60f, 1.50f),
            flickVectors = flickVectors?.sanitized(),
            sampleCount = sampleCount.coerceAtLeast(0),
            manualFrame = manualFrame?.takeIf { it.isValid() },
            varianceNormSq = varianceNormSq.finiteOr(0f).coerceIn(0f, 0.1f),
        )
    }

    companion object {
        const val MIN_SIZE_WEIGHT = 0.65f
        const val MAX_SIZE_WEIGHT = 1.45f
        const val MAX_ANGLE_DEG = 35f
    }
}

/**
 * Privacy-safe aggregate habit metrics (never stores typed characters or words).
 */
data class AdaptiveHabitSummary(
    val totalSamples: Int = 0,
    val correctionSupervisedUpdates: Int = 0,
    val backspaceRollbacks: Int = 0,
    val guardPreventedCount: Int = 0,
    val avgFlickTiltDeg: Float = 0f,
    val heatmapBins: List<Int> = List(HEATMAP_COLS * HEATMAP_ROWS) { 0 },
) {
    fun sanitized(): AdaptiveHabitSummary {
        val bins = if (heatmapBins.size == HEATMAP_COLS * HEATMAP_ROWS) {
            heatmapBins.map { it.coerceAtLeast(0) }
        } else {
            List(HEATMAP_COLS * HEATMAP_ROWS) { i -> heatmapBins.getOrElse(i) { 0 }.coerceAtLeast(0) }
        }
        return copy(
            totalSamples = totalSamples.coerceAtLeast(0),
            correctionSupervisedUpdates = correctionSupervisedUpdates.coerceAtLeast(0),
            backspaceRollbacks = backspaceRollbacks.coerceAtLeast(0),
            guardPreventedCount = guardPreventedCount.coerceAtLeast(0),
            avgFlickTiltDeg = avgFlickTiltDeg.finiteOr(0f).coerceIn(-45f, 45f),
            heatmapBins = bins,
        )
    }

    fun recordHeatmapHit(normX: Float, normY: Float): AdaptiveHabitSummary {
        if (!normX.isFinite() || !normY.isFinite()) return this
        val col = (normX.coerceIn(0f, 0.9999f) * HEATMAP_COLS).toInt()
        val row = (normY.coerceIn(0f, 0.9999f) * HEATMAP_ROWS).toInt()
        val idx = row * HEATMAP_COLS + col
        val next = heatmapBins.toMutableList()
        while (next.size < HEATMAP_COLS * HEATMAP_ROWS) next.add(0)
        next[idx] = (next[idx] + 1).coerceAtMost(99_999)
        return copy(heatmapBins = next)
    }

    companion object {
        const val HEATMAP_COLS = 16
        const val HEATMAP_ROWS = 10
    }
}

data class AdaptiveProfile(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val id: String,
    val name: String,
    val layoutKind: AdaptiveLayoutKind,
    val gripTag: AdaptiveGripTag = AdaptiveGripTag.CUSTOM,
    val builtIn: Boolean = false,
    val locked: Boolean = false,
    val keys: List<AdaptiveKeySpec>,
    val habitSummary: AdaptiveHabitSummary = AdaptiveHabitSummary(),
    val updatedAtEpochMs: Long = 0L,
) {
    fun keyById(keyId: String): AdaptiveKeySpec? = keys.firstOrNull { it.id == keyId }

    fun sanitized(): AdaptiveProfile = copy(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = id.ifBlank { "custom_profile" },
        name = name.ifBlank { "Custom" },
        keys = keys.map { it.sanitized() },
        habitSummary = habitSummary.sanitized(),
    )

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

data class AdaptiveSettings(
    val visualStyle: AdaptiveVisualStyle = AdaptiveVisualStyle.ORGANIC_FULL,
    val morphStrengthPercent: Int = 100,
    val gutterDp: Float = 4.5f,
    val cornerRadiusDp: Float = 11f,
    val rotateLabels: Boolean = true,
    val separateBySurface: Boolean = true,
    val autoAdaptEnabled: Boolean = false,
    val learnRatePercent: Int = 4,
    val correctionSupervisedEnabled: Boolean = false,
    val backspaceGuardEnabled: Boolean = false,
    val skewFlickEnabled: Boolean = true,
    val nextCharBoostEnabled: Boolean = false,
    val functionKeyGuardEnabled: Boolean = true,
    val gripAutoDetectEnabled: Boolean = false,
    val showFlickGuide: Boolean = false,
    val qwertyDefaultRomaji: Boolean = true,
) {
    fun effectiveLearnRate(): Float = (learnRatePercent.coerceIn(0, 12) / 100f)

    fun effectiveVisualMorphStrength(): Float = when (visualStyle) {
        AdaptiveVisualStyle.STEALTH -> 0f
        AdaptiveVisualStyle.SOFT -> (morphStrengthPercent.coerceIn(0, 100) / 100f) * 0.45f
        AdaptiveVisualStyle.ORGANIC_FULL -> morphStrengthPercent.coerceIn(0, 100) / 100f
    }

    fun sanitized(): AdaptiveSettings = copy(
        morphStrengthPercent = morphStrengthPercent.coerceIn(0, 100),
        gutterDp = gutterDp.finiteOr(4.5f).coerceIn(1.5f, 9.0f),
        cornerRadiusDp = cornerRadiusDp.finiteOr(11f).coerceIn(2f, 20f),
        learnRatePercent = learnRatePercent.coerceIn(0, 12),
    )

    companion object {
        fun defaultFor(kind: AdaptiveLayoutKind): AdaptiveSettings = when (kind) {
            AdaptiveLayoutKind.TENKEY -> AdaptiveSettings(
                visualStyle = AdaptiveVisualStyle.ORGANIC_FULL,
                nextCharBoostEnabled = false,
            )
            AdaptiveLayoutKind.QWERTY -> AdaptiveSettings(
                visualStyle = AdaptiveVisualStyle.SOFT,
                nextCharBoostEnabled = true,
                gutterDp = 3.5f,
                cornerRadiusDp = 9f,
            )
        }
    }
}

private fun Float.finiteOr(default: Float): Float = if (isFinite()) this else default

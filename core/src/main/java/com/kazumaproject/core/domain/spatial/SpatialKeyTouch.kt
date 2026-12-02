package com.kazumaproject.core.domain.spatial

import kotlin.math.exp
import kotlin.math.sqrt

enum class SpatialInputSource {
    FLICK_12KEY,
    QWERTY,
}

data class SpatialCharProb(
    val char: Char,
    val prob: Float,
)

/**
 * Lightweight, privacy-safe spatial observation for a single committed keystroke.
 * Held only in RAM for the active composing string and discarded on commit/reset.
 */
data class SpatialKeyTouch(
    val source: SpatialInputSource,
    val committedChar: Char,
    val committedProb: Float,
    val alternatives: List<SpatialCharProb>,
    val isCleanCenter: Boolean,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * Pure geometry-to-probability estimator for 12-key Flick and QWERTY keyboards.
 * Computes normalized top-k character probabilities from physical touch vectors/coordinates.
 */
object SpatialTouchEstimator {

    private const val FLICK_PROTOTYPE_DIST = 1.18f
    private const val FLICK_SIGMA = 0.42f
    private const val QWERTY_SIGMA_WIDTH_RATIO = 0.55f
    private const val QWERTY_MAX_RADIUS_WIDTH_RATIO = 1.65f
    private const val CLEAN_CENTER_PROB_THRESHOLD = 0.88f
    private const val MIN_ALTERNATIVE_PROB = 0.08f

    /**
     * Estimates spatial probabilities over the 5 cardinal outcomes of a 12-key flick gesture
     * (plus optional adjacent-key boundary candidates when the initial touchdown was near a key border).
     */
    fun estimateFlick12Key(
        deltaX: Float,
        deltaY: Float,
        thresholdPx: Float,
        tapChar: Char?,
        leftChar: Char?,
        topChar: Char?,
        rightChar: Char?,
        bottomChar: Char?,
        committedChar: Char,
        adjacentKeyChar: Char? = null,
        adjacentBoundaryWeight: Float = 0f,
        extraAdjacentCandidates: List<Pair<Char, Float>> = emptyList(),
        timestampMs: Long = System.currentTimeMillis(),
    ): SpatialKeyTouch {
        val safeTh = thresholdPx.coerceAtLeast(1f)
        val ux = (deltaX / safeTh).coerceIn(-2.5f, 2.5f)
        val uy = (deltaY / safeTh).coerceIn(-2.5f, 2.5f)
        val twoSigmaSq = 2.0 * FLICK_SIGMA * FLICK_SIGMA

        val scores = LinkedHashMap<Char, Double>(8)
        fun addPrototype(ch: Char?, px: Float, py: Float) {
            if (ch == null) return
            val dx = (ux - px).toDouble()
            val dy = (uy - py).toDouble()
            val w = exp(-(dx * dx + dy * dy) / twoSigmaSq)
            val prev = scores[ch]
            if (prev == null || w > prev) {
                scores[ch] = w
            }
        }

        addPrototype(tapChar, 0f, 0f)
        addPrototype(leftChar, -FLICK_PROTOTYPE_DIST, 0f)
        addPrototype(topChar, 0f, -FLICK_PROTOTYPE_DIST)
        addPrototype(rightChar, FLICK_PROTOTYPE_DIST, 0f)
        addPrototype(bottomChar, 0f, FLICK_PROTOTYPE_DIST)

        if (committedChar !in scores) {
            scores[committedChar] = 1.0
        }

        val committedWeight = scores[committedChar] ?: 1.0
        fun addAdjacent(ch: Char?, weight: Float) {
            if (ch == null || ch == committedChar || weight <= 0.05f) return
            val adjWeight = committedWeight * weight.coerceIn(0f, 0.85f).toDouble()
            val prev = scores[ch]
            if (prev == null || adjWeight > prev) {
                scores[ch] = adjWeight
            }
        }

        addAdjacent(adjacentKeyChar, adjacentBoundaryWeight)
        for ((adjCh, adjW) in extraAdjacentCandidates) {
            addAdjacent(adjCh, adjW)
        }

        val total = scores.values.sum().coerceAtLeast(1e-9)
        val committedProb = ((scores[committedChar] ?: total) / total).toFloat().coerceIn(0f, 1f)
        val alternatives = scores.entries
            .asSequence()
            .filter { it.key != committedChar }
            .map { SpatialCharProb(it.key, (it.value / total).toFloat()) }
            .filter { it.prob >= MIN_ALTERNATIVE_PROB }
            .sortedByDescending { it.prob }
            .take(3)
            .toList()

        return SpatialKeyTouch(
            source = SpatialInputSource.FLICK_12KEY,
            committedChar = committedChar,
            committedProb = committedProb,
            alternatives = alternatives,
            isCleanCenter = committedProb >= CLEAN_CENTER_PROB_THRESHOLD && alternatives.isEmpty(),
            timestampMs = timestampMs,
        )
    }

    /**
     * Estimates 2D Gaussian spatial probabilities over nearby QWERTY keys from touch `(touchX, touchY)`.
     * [keyCenters] contains `(lowercaseChar, centerX, centerY)` in the same coordinate space as [touchX]/[touchY].
     */
    fun estimateQwerty2D(
        touchX: Float,
        touchY: Float,
        keyCenters: List<Triple<Char, Float, Float>>,
        avgKeyWidth: Float,
        committedChar: Char,
        timestampMs: Long = System.currentTimeMillis(),
    ): SpatialKeyTouch {
        val committedLower = committedChar.lowercaseChar()
        val safeWidth = avgKeyWidth.coerceAtLeast(16f)
        val sigma = safeWidth * QWERTY_SIGMA_WIDTH_RATIO
        val twoSigmaSq = 2.0 * sigma * sigma
        val maxRadius = safeWidth * QWERTY_MAX_RADIUS_WIDTH_RATIO

        val scores = LinkedHashMap<Char, Double>(6)
        for ((rawCh, cx, cy) in keyCenters) {
            val ch = rawCh.lowercaseChar()
            val dx = (touchX - cx).toDouble()
            val dy = (touchY - cy).toDouble()
            val dist = sqrt(dx * dx + dy * dy)
            if (ch != committedLower && dist > maxRadius) continue
            val w = exp(-(dx * dx + dy * dy) / twoSigmaSq)
            val prev = scores[ch]
            if (prev == null || w > prev) {
                scores[ch] = w
            }
        }

        if (committedLower !in scores) {
            scores[committedLower] = 1.0
        }

        // Keep committed + top 3 closest keys before normalizing so far keys don't dilute probabilities
        val topEntries = scores.entries
            .sortedByDescending { if (it.key == committedLower) it.value + 1e-6 else it.value }
            .take(4)
        val total = topEntries.sumOf { it.value }.coerceAtLeast(1e-9)
        val committedProb = ((scores[committedLower] ?: total) / total).toFloat().coerceIn(0f, 1f)

        val alternatives = topEntries
            .asSequence()
            .filter { it.key != committedLower }
            .map { SpatialCharProb(it.key, (it.value / total).toFloat()) }
            .filter { it.prob >= MIN_ALTERNATIVE_PROB }
            .sortedByDescending { it.prob }
            .take(2)
            .toList()

        return SpatialKeyTouch(
            source = SpatialInputSource.QWERTY,
            committedChar = committedLower,
            committedProb = committedProb,
            alternatives = alternatives,
            isCleanCenter = committedProb >= CLEAN_CENTER_PROB_THRESHOLD && alternatives.isEmpty(),
            timestampMs = timestampMs,
        )
    }
}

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
        var ux = (deltaX / safeTh).coerceIn(-2.5f, 2.5f)
        var uy = (deltaY / safeTh).coerceIn(-2.5f, 2.5f)
        val mag = sqrt((ux * ux + uy * uy).toDouble()).toFloat()
        // For directional sub-threshold shallow flicks (0.24 <= |u| < 1.0) that fell short of
        // TenKey's flick threshold and committed as TAP, pull the flick prototype slightly closer
        // so shallow flicks (e.g. ~20-35px) reliably surface strong spatial alternatives without
        // disturbing dead-center taps (|u| < 0.24).
        val isShallowDirectionalTap = committedChar == tapChar && mag >= 0.24f && mag < 1.0f
        val protoDist = if (isShallowDirectionalTap) 0.96f else FLICK_PROTOTYPE_DIST
        // Project long flicks onto the prototype radius so angular ambiguity near the 45-degree
        // sector boundary (e.g. 54 deg) is preserved regardless of swipe length, while clean
        // cardinal flicks (0/90/180/270 deg) remain ~99.9% confident with zero alternatives.
        if (mag > protoDist) {
            val scale = protoDist / mag
            ux *= scale
            uy *= scale
        }
        val sigma = if (isShallowDirectionalTap) 0.46f else FLICK_SIGMA
        val twoSigmaSq = 2.0 * sigma * sigma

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
        addPrototype(leftChar, -protoDist, 0f)
        addPrototype(topChar, 0f, -protoDist)
        addPrototype(rightChar, protoDist, 0f)
        addPrototype(bottomChar, 0f, protoDist)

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

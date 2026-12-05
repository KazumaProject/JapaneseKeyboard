package com.kazumaproject.markdownhelperkeyboard.learning.database

import kotlin.math.ln
import kotlin.math.pow

object LearningScorePolicy {
    const val MIN_EFFECTIVE_COST = 800
    const val MIN_BASE_COST = 2500
    const val MAX_BASE_COST = 7500
    const val DEFAULT_BASE_COST = 4500

    private const val WORD_HALF_LIFE_DAYS = 30.0
    private const val PHRASE_HALF_LIFE_DAYS = 14.0
    private const val MILLIS_PER_DAY = 86_400_000.0
    private const val RECENT_WINDOW_MS = 86_400_000L

    private const val EXPLICIT_BASE_BONUS = 900.0
    private const val IMPLICIT_BASE_BONUS = 250.0
    private const val FREQ_WEIGHT = 550.0
    private const val EXPLICIT_WEIGHT = 650.0
    private const val MAX_WORD_BONUS = 3400
    private const val MAX_PHRASE_BONUS = 2600
    private const val RECENT_24H_MAX_BONUS = 150
    private const val PENALTY_PER_REJECTION = 900
    private const val PREDICTION_EXTRA_CHAR_PENALTY = 180

    fun initialBaseScore(candidateScore: Int): Int =
        candidateScore.coerceIn(MIN_BASE_COST, MAX_BASE_COST)

    fun initial(candidateScore: Int, candidateIndex: Int): Int {
        val base = initialBaseScore(candidateScore)
        val explicit = if (candidateIndex > 0) 1 else 0
        val temp = LearnEntity(
            input = "",
            out = "",
            score = base,
            usageCount = 1,
            lastUsedAt = 1L,
            isPhrase = false,
            baseScore = base,
            explicitCount = explicit,
        )
        return effectiveCost(temp, nowMs = 1L)
    }

    fun phraseBaseScore(fragmentBaseScores: List<Int>): Int =
        fragmentBaseScores.takeIf { it.isNotEmpty() }
            ?.map { it.coerceIn(MIN_BASE_COST, MAX_BASE_COST).toLong() }
            ?.average()
            ?.toInt()
            ?.coerceIn(MIN_BASE_COST, MAX_BASE_COST)
            ?: DEFAULT_BASE_COST

    fun phrase(fragmentScores: List<Int>): Int {
        val base = phraseBaseScore(fragmentScores)
        val temp = LearnEntity(
            input = "",
            out = "",
            score = base,
            usageCount = 1,
            lastUsedAt = 1L,
            isPhrase = true,
            baseScore = base,
            explicitCount = 1,
        )
        return effectiveCost(temp, nowMs = 1L)
    }

    fun reinforce(existingScore: Int, incomingScore: Int): Int =
        minOf(existingScore, incomingScore).coerceAtLeast(MIN_EFFECTIVE_COST)

    fun isStrongLearned(entity: LearnEntity): Boolean =
        entity.isManualScore || entity.explicitCount >= 1 || entity.usageCount >= 2

    fun effectiveCost(entity: LearnEntity, nowMs: Long = System.currentTimeMillis()): Int {
        if (entity.isManualScore) return entity.score.coerceAtLeast(0)

        val base = (if (entity.baseScore > 0) entity.baseScore else DEFAULT_BASE_COST)
            .coerceIn(MIN_BASE_COST, MAX_BASE_COST)
        val elapsedMs = if (entity.lastUsedAt > 0L) (nowMs - entity.lastUsedAt).coerceAtLeast(0L) else 0L
        val elapsedDays = elapsedMs / MILLIS_PER_DAY
        val halfLife = if (entity.isPhrase) PHRASE_HALF_LIFE_DAYS else WORD_HALF_LIFE_DAYS
        val decay = 0.5.pow(elapsedDays / halfLife)

        val usage = entity.usageCount.coerceAtLeast(1)
        val explicit = entity.explicitCount.coerceAtLeast(0)
        val baseBonus = if (explicit > 0) EXPLICIT_BASE_BONUS else IMPLICIT_BASE_BONUS
        val rawBonus = baseBonus +
            FREQ_WEIGHT * ln(1.0 + usage) +
            EXPLICIT_WEIGHT * ln(1.0 + explicit)

        val maxBonus = if (entity.isPhrase) MAX_PHRASE_BONUS else MAX_WORD_BONUS
        val decayedBonus = (rawBonus * decay).toInt().coerceIn(0, maxBonus)

        val recencyBonus = if (entity.lastUsedAt > 0L && elapsedMs < RECENT_WINDOW_MS && entity.penaltyCount == 0) {
            ((1.0 - elapsedMs / MILLIS_PER_DAY) * RECENT_24H_MAX_BONUS).toInt()
        } else {
            0
        }

        val netBonus = (decayedBonus + recencyBonus - PENALTY_PER_REJECTION * entity.penaltyCount.coerceAtLeast(0))
            .coerceAtLeast(0)

        return (base - netBonus).coerceAtLeast(MIN_EFFECTIVE_COST)
    }

    fun predictionRankCost(
        entity: LearnEntity,
        prefixLength: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        val extraChars = (entity.input.length - prefixLength).coerceAtLeast(0)
        return effectiveCost(entity, nowMs) + extraChars * PREDICTION_EXTRA_CHAR_PENALTY
    }
}

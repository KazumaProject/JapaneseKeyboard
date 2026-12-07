package com.kazumaproject.markdownhelperkeyboard.learning.database

import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import kotlin.math.ln
import kotlin.math.pow

object LearningScorePolicy {
    const val MIN_EFFECTIVE_COST = 800
    const val MIN_BASE_COST = 2500
    const val MAX_BASE_COST = 7500
    const val DEFAULT_BASE_COST = 4500

    private const val MILLIS_PER_DAY = 86_400_000.0
    private const val RECENT_WINDOW_MS = 86_400_000L
    private const val PREDICTION_EXTRA_CHAR_PENALTY = 180

    private data class Profile(
        val minEffectiveCost: Int,
        val wordHalfLifeDays: Double,
        val phraseHalfLifeDays: Double,
        val wordEventHalfLife: Double,
        val phraseEventHalfLife: Double,
        val explicitBaseBonus: Double,
        val implicitBaseBonus: Double,
        val freqWeight: Double,
        val explicitWeight: Double,
        val maxWordBonus: Int,
        val maxPhraseBonus: Int,
        val recent24hMaxBonus: Int,
        val recent24hMinUsage: Int,
        val penaltyPerRejection: Int,
    )

    private val HIGH_PROFILE = Profile(
        minEffectiveCost = MIN_EFFECTIVE_COST,
        wordHalfLifeDays = 30.0,
        phraseHalfLifeDays = 14.0,
        wordEventHalfLife = 0.0,
        phraseEventHalfLife = 0.0,
        explicitBaseBonus = 900.0,
        implicitBaseBonus = 250.0,
        freqWeight = 550.0,
        explicitWeight = 650.0,
        maxWordBonus = 3400,
        maxPhraseBonus = 2600,
        recent24hMaxBonus = 150,
        recent24hMinUsage = 1,
        penaltyPerRejection = 900,
    )

    private val MEDIUM_PROFILE = Profile(
        minEffectiveCost = 1400,
        wordHalfLifeDays = 14.0,
        phraseHalfLifeDays = 7.0,
        wordEventHalfLife = 400.0,
        phraseEventHalfLife = 150.0,
        explicitBaseBonus = 450.0,
        implicitBaseBonus = 120.0,
        freqWeight = 400.0,
        explicitWeight = 400.0,
        maxWordBonus = 2100,
        maxPhraseBonus = 1500,
        recent24hMaxBonus = 80,
        recent24hMinUsage = 2,
        penaltyPerRejection = 1100,
    )

    private val LOW_PROFILE = Profile(
        minEffectiveCost = 2000,
        wordHalfLifeDays = 7.0,
        phraseHalfLifeDays = 3.0,
        wordEventHalfLife = 150.0,
        phraseEventHalfLife = 60.0,
        explicitBaseBonus = 180.0,
        implicitBaseBonus = 50.0,
        freqWeight = 240.0,
        explicitWeight = 220.0,
        maxWordBonus = 1050,
        maxPhraseBonus = 650,
        recent24hMaxBonus = 0,
        recent24hMinUsage = Int.MAX_VALUE,
        penaltyPerRejection = 1300,
    )

    private fun profileFor(strength: LearningStrength): Profile =
        when (strength) {
            LearningStrength.HIGH -> HIGH_PROFILE
            LearningStrength.MEDIUM -> MEDIUM_PROFILE
            LearningStrength.LOW, LearningStrength.OFF -> LOW_PROFILE
        }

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

    /**
     * Whether [entity] qualifies for strong-learned tagging (`CandidateSource.LEARNED_DICTIONARY`),
     * which enables exact-match lane pinning and protection policies under the given [strength].
     *
     * Manual user-edited scores remain strong under every active strength level.
     */
    fun isStrongLearned(
        entity: LearnEntity,
        strength: LearningStrength = LearningStrength.HIGH,
    ): Boolean {
        if (strength == LearningStrength.OFF) return false
        if (entity.isManualScore) return true
        return when (strength) {
            LearningStrength.HIGH -> entity.explicitCount >= 1 || entity.usageCount >= 2
            LearningStrength.MEDIUM ->
                entity.penaltyCount == 0 && entity.usageCount >= 3 && entity.explicitCount >= 2
            LearningStrength.LOW -> false
            LearningStrength.OFF -> false
        }
    }

    fun effectiveCost(
        entity: LearnEntity,
        nowMs: Long = System.currentTimeMillis(),
        strength: LearningStrength = LearningStrength.HIGH,
        currentEventSeq: Long = 0L,
    ): Int {
        if (entity.isManualScore) return entity.score.coerceAtLeast(0)

        val profile = profileFor(strength)
        val base = (if (entity.baseScore > 0) entity.baseScore else DEFAULT_BASE_COST)
            .coerceIn(MIN_BASE_COST, MAX_BASE_COST)
        val elapsedMs = if (entity.lastUsedAt > 0L) (nowMs - entity.lastUsedAt).coerceAtLeast(0L) else 0L
        val elapsedDays = elapsedMs / MILLIS_PER_DAY
        val halfLife = if (entity.isPhrase) profile.phraseHalfLifeDays else profile.wordHalfLifeDays
        val timeDecay = 0.5.pow(elapsedDays / halfLife)

        val eventHalfLife = if (entity.isPhrase) profile.phraseEventHalfLife else profile.wordEventHalfLife
        val eventDecay = if (
            eventHalfLife > 0.0 &&
            currentEventSeq > 0L &&
            entity.lastUsedEventSeq > 0L
        ) {
            val elapsedEvents = (currentEventSeq - entity.lastUsedEventSeq).coerceAtLeast(0L)
            0.5.pow(elapsedEvents / eventHalfLife)
        } else {
            1.0
        }
        val decay = minOf(timeDecay, eventDecay)

        val usage = entity.usageCount.coerceAtLeast(1)
        val explicit = entity.explicitCount.coerceAtLeast(0)
        val baseBonus = if (explicit > 0) profile.explicitBaseBonus else profile.implicitBaseBonus
        val rawBonus = baseBonus +
            profile.freqWeight * ln(1.0 + usage) +
            profile.explicitWeight * ln(1.0 + explicit)

        val maxBonus = if (entity.isPhrase) profile.maxPhraseBonus else profile.maxWordBonus
        val decayedBonus = (rawBonus * decay).toInt().coerceIn(0, maxBonus)

        val recencyBonus = if (
            profile.recent24hMaxBonus > 0 &&
            usage >= profile.recent24hMinUsage &&
            entity.lastUsedAt > 0L &&
            elapsedMs < RECENT_WINDOW_MS &&
            entity.penaltyCount == 0
        ) {
            ((1.0 - elapsedMs / MILLIS_PER_DAY) * profile.recent24hMaxBonus).toInt()
        } else {
            0
        }

        val netBonus = (
            decayedBonus + recencyBonus -
                profile.penaltyPerRejection * entity.penaltyCount.coerceAtLeast(0)
            ).coerceAtLeast(0)

        return (base - netBonus).coerceAtLeast(profile.minEffectiveCost)
    }

    fun predictionRankCost(
        entity: LearnEntity,
        prefixLength: Int,
        nowMs: Long = System.currentTimeMillis(),
        strength: LearningStrength = LearningStrength.HIGH,
        currentEventSeq: Long = 0L,
    ): Int {
        val extraChars = (entity.input.length - prefixLength).coerceAtLeast(0)
        return effectiveCost(entity, nowMs, strength, currentEventSeq) + extraChars * PREDICTION_EXTRA_CHAR_PENALTY
    }
}

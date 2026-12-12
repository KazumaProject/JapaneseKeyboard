package com.kazumaproject.markdownhelperkeyboard.repository

import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnBigramDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnBigramEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ln
import kotlin.math.pow

@Singleton
class LearnBigramRepository @Inject constructor(
    private val learnBigramDao: LearnBigramDao,
) {
    data class Transition(
        val prevOut: String,
        val nextInput: String,
        val nextOut: String,
    )

    @Volatile
    private var prevOutCache: Map<String, List<LearnBigramEntity>> = emptyMap()
    private val cacheMutex = Mutex()
    private val writesSincePrune = AtomicInteger(0)

    suspend fun recordBigrams(
        transitions: List<Transition>,
        nowMs: Long = System.currentTimeMillis(),
        allowSpecialTokens: Boolean = false,
    ) {
        val eligible = transitions.mapNotNull { t ->
            val prev = normalizeToken(t.prevOut, MAX_PREV_LENGTH, allowSpecialTokens) ?: return@mapNotNull null
            val next = normalizeToken(t.nextOut, MAX_NEXT_LENGTH, allowSpecialTokens) ?: return@mapNotNull null
            val nextInput = t.nextInput.trim().take(MAX_NEXT_LENGTH)
            LearnBigramEntity(
                prevOut = prev,
                nextInput = nextInput,
                nextOut = next,
                usageCount = 1,
                lastUsedAt = nowMs,
            )
        }.distinctBy { Triple(it.prevOut, it.nextInput, it.nextOut) }

        if (eligible.isEmpty()) return
        learnBigramDao.upsertBigrams(eligible)
        invalidateKeys(eligible.map { it.prevOut })
        if (writesSincePrune.incrementAndGet() >= PRUNE_CHECK_INTERVAL_WRITES) {
            writesSincePrune.set(0)
            pruneIfOverLimit()
        }
    }

    suspend fun lookupZeroQueryNext(
        prevOut: String,
        limit: Int = DEFAULT_ZERO_QUERY_LIMIT,
        nowMs: Long = System.currentTimeMillis(),
        strength: LearningStrength = LearningStrength.HIGH,
    ): List<LearnBigramEntity> {
        if (!strength.isEnabled) return emptyList()
        val key = normalizeToken(prevOut, MAX_PREV_LENGTH) ?: return emptyList()
        if (limit <= 0) return emptyList()
        val entries = getByPrevOutCached(key)
        if (entries.isEmpty()) return emptyList()

        return entries
            .asSequence()
            .filter { entry -> isEligibleForZeroQuery(entry, nowMs, strength) }
            .sortedByDescending { entry -> zeroQueryWeight(entry, nowMs, strength) }
            .distinctBy { it.nextOut }
            .take(limit)
            .toList()
    }

    /**
     * Zero-thread-hop lookup for context bonuses when [prevOut] is already present in [prevOutCache].
     * Returns `null` on cache miss so callers can fall back to [lookupContextBonuses] on `Dispatchers.IO`.
     */
    fun lookupContextBonusesIfCached(
        prevOut: String,
        nextInput: String,
        nowMs: Long = System.currentTimeMillis(),
        strength: LearningStrength = LearningStrength.HIGH,
    ): Map<String, Int>? {
        if (!strength.isEnabled) return emptyMap()
        val key = normalizeToken(prevOut, MAX_PREV_LENGTH) ?: return emptyMap()
        if (nextInput.isEmpty()) return emptyMap()
        val entries = prevOutCache[key] ?: return null
        return computeContextBonuses(entries, nextInput, nowMs, strength)
    }

    suspend fun lookupContextBonuses(
        prevOut: String,
        nextInput: String,
        nowMs: Long = System.currentTimeMillis(),
        strength: LearningStrength = LearningStrength.HIGH,
    ): Map<String, Int> {
        if (!strength.isEnabled) return emptyMap()
        val key = normalizeToken(prevOut, MAX_PREV_LENGTH) ?: return emptyMap()
        if (nextInput.isEmpty()) return emptyMap()
        val entries = getByPrevOutCached(key)
        return computeContextBonuses(entries, nextInput, nowMs, strength)
    }

    private fun computeContextBonuses(
        entries: List<LearnBigramEntity>,
        nextInput: String,
        nowMs: Long,
        strength: LearningStrength,
    ): Map<String, Int> {
        if (entries.isEmpty()) return emptyMap()

        val bonuses = HashMap<String, Int>()
        for (entry in entries) {
            if (entry.nextInput != nextInput) continue
            val bonus = contextBonus(entry, nowMs, strength)
            if (bonus <= 0) continue
            val current = bonuses[entry.nextOut] ?: 0
            if (bonus > current) {
                bonuses[entry.nextOut] = bonus
            }
        }
        return bonuses
    }

    suspend fun deleteByPrevAndNextOut(prevOut: String, nextOut: String): Int {
        val key = normalizeToken(prevOut, MAX_PREV_LENGTH) ?: return 0
        val deleted = learnBigramDao.deleteByPrevAndNextOut(key, nextOut)
        if (deleted > 0) invalidateKeys(listOf(key))
        return deleted
    }

    suspend fun deleteByNextInputAndNextOut(nextInput: String, nextOut: String): Int {
        if (nextInput.isEmpty() || nextOut.isEmpty()) return 0
        val deleted = learnBigramDao.deleteByNextInputAndNextOut(nextInput, nextOut)
        if (deleted > 0) clearCache()
        return deleted
    }

    suspend fun deleteAll() {
        learnBigramDao.deleteAll()
        clearCache()
    }

    suspend fun pruneIfOverLimit(
        maxEntries: Int = MAX_BIGRAM_ENTRIES,
        targetEntries: Int = PRUNE_TARGET_ENTRIES,
    ): Int {
        val total = learnBigramDao.countAll()
        if (total <= maxEntries) return 0
        val excess = (total - targetEntries).coerceAtLeast(0)
        if (excess <= 0) return 0
        val removed = learnBigramDao.deleteOldestLowUsage(excess)
        if (removed > 0) clearCache()
        return removed
    }

    private suspend fun getByPrevOutCached(prevOut: String): List<LearnBigramEntity> {
        prevOutCache[prevOut]?.let { return it }
        return cacheMutex.withLock {
            prevOutCache[prevOut] ?: learnBigramDao.findByPrevOut(prevOut, CACHE_FETCH_LIMIT).also { list ->
                val updated = if (prevOutCache.size >= MAX_CACHED_KEYS) {
                    HashMap<String, List<LearnBigramEntity>>()
                } else {
                    HashMap(prevOutCache)
                }
                updated[prevOut] = list
                prevOutCache = updated
            }
        }
    }

    private suspend fun invalidateKeys(keys: Iterable<String>) {
        cacheMutex.withLock {
            if (prevOutCache.isEmpty()) return
            val updated = HashMap(prevOutCache)
            var changed = false
            for (k in keys) {
                if (updated.remove(k) != null) changed = true
            }
            if (changed) prevOutCache = updated
        }
    }

    private suspend fun clearCache() {
        cacheMutex.withLock {
            prevOutCache = emptyMap()
        }
    }

    companion object {
        const val MAX_PREV_LENGTH = 16
        const val MAX_NEXT_LENGTH = 24
        const val MAX_BIGRAM_ENTRIES = 6_000
        const val PRUNE_TARGET_ENTRIES = 5_000
        const val PRUNE_CHECK_INTERVAL_WRITES = 50
        const val DEFAULT_ZERO_QUERY_LIMIT = 6
        const val MAX_CONTEXT_BONUS = 900
        const val MEDIUM_MAX_CONTEXT_BONUS = 550
        const val LOW_MAX_CONTEXT_BONUS = 280
        const val ONE_SHOT_ZERO_QUERY_TTL_MS = 7L * 24L * 60L * 60L * 1000L
        private const val HALF_LIFE_DAYS = 21.0
        private const val MEDIUM_HALF_LIFE_DAYS = 14.0
        private const val LOW_HALF_LIFE_DAYS = 7.0
        private const val MILLIS_PER_DAY = 86_400_000.0
        private const val CACHE_FETCH_LIMIT = 32
        private const val MAX_CACHED_KEYS = 256

        fun normalizeToken(raw: String, maxLength: Int, allowSpecialTokens: Boolean = true): String? {
            val token = raw.trim()
            if (token.isEmpty()) return null
            val normalized = if (token.codePoints().anyMatch(Character::isLetterOrDigit)) {
                token.trimEnd('。', '、', '.', ',', '！', '？', '!', '?')
            } else {
                if (!allowSpecialTokens) return null
                token
            }
            return normalized.takeIf { it.length <= maxLength }
        }

        fun isEligibleForZeroQuery(
            entry: LearnBigramEntity,
            nowMs: Long,
            strength: LearningStrength = LearningStrength.HIGH,
        ): Boolean = when (strength) {
            LearningStrength.HIGH -> entry.usageCount >= 2 ||
                (entry.lastUsedAt > 0L && (nowMs - entry.lastUsedAt) in 0L..ONE_SHOT_ZERO_QUERY_TTL_MS)
            LearningStrength.MEDIUM -> entry.usageCount >= 2
            LearningStrength.LOW -> entry.usageCount >= 3
            LearningStrength.OFF -> false
        }

        private fun halfLifeDaysFor(strength: LearningStrength): Double = when (strength) {
            LearningStrength.HIGH -> HALF_LIFE_DAYS
            LearningStrength.MEDIUM -> MEDIUM_HALF_LIFE_DAYS
            LearningStrength.LOW, LearningStrength.OFF -> LOW_HALF_LIFE_DAYS
        }

        fun zeroQueryWeight(
            entry: LearnBigramEntity,
            nowMs: Long,
            strength: LearningStrength = LearningStrength.HIGH,
        ): Double {
            if (!strength.isEnabled) return 0.0
            val elapsedDays = if (entry.lastUsedAt > 0L) {
                (nowMs - entry.lastUsedAt).coerceAtLeast(0L) / MILLIS_PER_DAY
            } else {
                0.0
            }
            val decay = 0.5.pow(elapsedDays / halfLifeDaysFor(strength))
            return entry.usageCount.coerceAtLeast(1) * decay
        }

        fun contextBonus(
            entry: LearnBigramEntity,
            nowMs: Long,
            strength: LearningStrength = LearningStrength.HIGH,
        ): Int {
            if (!strength.isEnabled) return 0
            val elapsedDays = if (entry.lastUsedAt > 0L) {
                (nowMs - entry.lastUsedAt).coerceAtLeast(0L) / MILLIS_PER_DAY
            } else {
                0.0
            }
            val decay = 0.5.pow(elapsedDays / halfLifeDaysFor(strength))
            val raw = 350.0 + 250.0 * ln(1.0 + entry.usageCount.coerceAtLeast(1))
            val (scale, maxBonus) = when (strength) {
                LearningStrength.HIGH -> 1.0 to MAX_CONTEXT_BONUS
                LearningStrength.MEDIUM -> 0.6 to MEDIUM_MAX_CONTEXT_BONUS
                LearningStrength.LOW -> 0.3 to LOW_MAX_CONTEXT_BONUS
                LearningStrength.OFF -> 0.0 to 0
            }
            return (raw * scale * decay).toInt().coerceIn(0, maxBonus)
        }
    }
}

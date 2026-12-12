package com.kazumaproject.markdownhelperkeyboard.repository

import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnBigramDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnBigramEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnBigramRepositoryTest {

    private val dayMs = 86_400_000L

    @Test
    fun recordsNormalizesFiltersStaleOneShotsAndDeletesAllCleanly() = runBlocking {
        val now = 100L * dayMs
        val dao = InMemoryLearnBigramDao()
        val repository = LearnBigramRepository(dao)

        repository.recordBigrams(
            transitions = listOf(
                LearnBigramRepository.Transition("お疲れ様です。", "よろしく", "よろしくお願いします。"),
                LearnBigramRepository.Transition("お疲れ様です", "ほんじつ", "本日"),
                LearnBigramRepository.Transition("   ", "あ", "あ"),
                LearnBigramRepository.Transition("！", "あ", "あ"),
            ),
            nowMs = now - 10L * dayMs,
        )
        // Reinforce first transition so usageCount == 2 (survives beyond 7-day one-shot window).
        repository.recordBigrams(
            transitions = listOf(
                LearnBigramRepository.Transition("お疲れ様です", "よろしく", "よろしくお願いします"),
            ),
            nowMs = now - 9L * dayMs,
        )

        val zq = repository.lookupZeroQueryNext("お疲れ様です", limit = 6, nowMs = now)
        assertEquals(listOf("よろしくお願いします"), zq.map { it.nextOut })

        val bonuses = repository.lookupContextBonuses("お疲れ様です", "よろしく", nowMs = now)
        assertTrue((bonuses["よろしくお願いします"] ?: 0) > 0)

        // Cached fast-path returns the exact same map without hitting the DAO.
        val cachedBonuses = repository.lookupContextBonusesIfCached("お疲れ様です", "よろしく", nowMs = now)
        assertEquals(bonuses, cachedBonuses)
        assertEquals(null, repository.lookupContextBonusesIfCached("未キャッシュの語", "よろしく", nowMs = now))

        repository.deleteAll()
        assertEquals(null, repository.lookupContextBonusesIfCached("お疲れ様です", "よろしく", nowMs = now))
        assertTrue(repository.lookupZeroQueryNext("お疲れ様です", limit = 6, nowMs = now).isEmpty())
    }

    @Test
    fun pruneEvictsOldestLowUsageBigramsWhenOverLimit() = runBlocking {
        val now = 100L * dayMs
        val dao = InMemoryLearnBigramDao()
        val repository = LearnBigramRepository(dao)

        repository.recordBigrams(
            listOf(
                LearnBigramRepository.Transition("p1", "a", "oldLow"),
                LearnBigramRepository.Transition("p2", "b", "midLow"),
                LearnBigramRepository.Transition("p3", "c", "frequent"),
            ),
            nowMs = now - 5L * dayMs,
        )
        repository.recordBigrams(
            listOf(LearnBigramRepository.Transition("p3", "c", "frequent")),
            nowMs = now,
        )

        val removed = repository.pruneIfOverLimit(maxEntries = 2, targetEntries = 1)
        assertEquals(2, removed)
        assertEquals(1, dao.countAll())
        assertEquals(
            listOf("frequent"),
            repository.lookupZeroQueryNext("p3", limit = 6, nowMs = now).map { it.nextOut },
        )
    }

    @Test
    fun contextOptInPreservesSpecialTokensInBothDirections() = runBlocking {
        val repository = LearnBigramRepository(InMemoryLearnBigramDao())
        for (token in listOf("★", "😀", "(^^)", "！")) {
            val transitions = listOf(
                LearnBigramRepository.Transition("今日", "よみ", token),
                LearnBigramRepository.Transition(token, "です", "です"),
            )
            repository.recordBigrams(transitions)
            assertTrue(repository.lookupZeroQueryNext(token).isEmpty())
            repository.recordBigrams(transitions, allowSpecialTokens = true)
            assertEquals("です", repository.lookupZeroQueryNext(token).single().nextOut)
            assertTrue(repository.lookupZeroQueryNext("今日").any { it.nextOut == token })
        }
    }

    private class InMemoryLearnBigramDao : LearnBigramDao {
        private val rows = mutableListOf<LearnBigramEntity>()
        private var nextId = 1

        override suspend fun insert(entry: LearnBigramEntity) {
            if (rows.none { it.prevOut == entry.prevOut && it.nextInput == entry.nextInput && it.nextOut == entry.nextOut }) {
                rows.add(entry.copy(id = entry.id ?: nextId++))
            }
        }

        override suspend fun update(entry: LearnBigramEntity) {
            val idx = rows.indexOfFirst { it.id == entry.id }
            if (idx != -1) rows[idx] = entry
        }

        override suspend fun findExact(prevOut: String, nextInput: String, nextOut: String): LearnBigramEntity? =
            rows.firstOrNull { it.prevOut == prevOut && it.nextInput == nextInput && it.nextOut == nextOut }

        override suspend fun findByPrevOut(prevOut: String, limit: Int): List<LearnBigramEntity> =
            rows.filter { it.prevOut == prevOut }.sortedByDescending { it.lastUsedAt }.take(limit)

        override suspend fun findByPrevOutAndNextInput(
            prevOut: String,
            nextInput: String,
            limit: Int,
        ): List<LearnBigramEntity> = rows
            .filter { it.prevOut == prevOut && it.nextInput == nextInput }
            .sortedWith(compareByDescending<LearnBigramEntity> { it.usageCount }.thenByDescending { it.lastUsedAt })
            .take(limit)

        override suspend fun countAll(): Int = rows.size

        override suspend fun deleteByPrevAndNextOut(prevOut: String, nextOut: String): Int {
            val before = rows.size
            rows.removeAll { it.prevOut == prevOut && it.nextOut == nextOut }
            return before - rows.size
        }

        override suspend fun deleteByNextInputAndNextOut(nextInput: String, nextOut: String): Int {
            val before = rows.size
            rows.removeAll { it.nextInput == nextInput && it.nextOut == nextOut }
            return before - rows.size
        }

        override suspend fun deleteAll() {
            rows.clear()
        }

        override suspend fun deleteOldestLowUsage(limit: Int): Int {
            val victims = rows.sortedWith(
                compareBy<LearnBigramEntity> { it.usageCount }
                    .thenBy { it.lastUsedAt }
                    .thenBy { it.id ?: Int.MAX_VALUE }
            ).take(limit).toSet()
            rows.removeAll(victims)
            return victims.size
        }
    }
}

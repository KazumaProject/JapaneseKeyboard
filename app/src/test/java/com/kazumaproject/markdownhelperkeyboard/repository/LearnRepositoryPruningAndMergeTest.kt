package com.kazumaproject.markdownhelperkeyboard.repository

import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEventSeqMeta
import com.kazumaproject.markdownhelperkeyboard.learning.model.LearnResult
import com.kazumaproject.markdownhelperkeyboard.learning.session.LastLearnedCommitGuard
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnRepositoryPruningAndMergeTest {

    private val dayMs = 86_400_000L

    @Test
    fun pruneProtectsManualScoresAndEvictsStaleAndLowUsageEntriesFirst() = runBlocking {
        val now = 100L * dayMs
        val dao = InMemoryLearnDao(
            mutableListOf(
                LearnEntity(id = 1, input = "a1", out = "Pinned", score = 100, usageCount = 1, lastUsedAt = 1L, isManualScore = true),
                LearnEntity(id = 2, input = "a2", out = "Rejected", usageCount = 1, penaltyCount = 2, lastUsedAt = now),
                LearnEntity(id = 3, input = "a3", out = "StalePhrase", usageCount = 1, isPhrase = true, lastUsedAt = now - 40L * dayMs),
                LearnEntity(id = 4, input = "a4", out = "OldWord", usageCount = 1, explicitCount = 0, lastUsedAt = now - 20L * dayMs),
                LearnEntity(id = 5, input = "a5", out = "FrequentWord", usageCount = 10, explicitCount = 5, lastUsedAt = now),
            )
        )
        val repository = LearnRepository(dao)

        val removed = repository.pruneIfOverLimit(maxEntries = 3, targetEntries = 2, nowMs = now)
        assertEquals(3, removed)
        val remaining = repository.allSuspend().map { it.out }.toSet()
        assertEquals(setOf("Pinned", "FrequentWord"), remaining)
    }

    @Test
    fun rollbackDeletesNewEntryAndPenalizesExistingWithoutTouchingPinnedEntry() = runBlocking {
        val now = 50L * dayMs
        val dao = InMemoryLearnDao(
            mutableListOf(
                LearnEntity(id = 1, input = "こうせい", out = "構成", usageCount = 1, explicitCount = 1, lastUsedAt = now),
                LearnEntity(id = 2, input = "こう", out = "構", usageCount = 3, explicitCount = 2, lastUsedAt = now),
                LearnEntity(id = 3, input = "すみれ", out = "スミレ", score = 900, usageCount = 2, lastUsedAt = now, isManualScore = true),
            )
        )
        val repository = LearnRepository(dao)

        repository.rollbackMislearnedCommit(
            plan = LastLearnedCommitGuard.RollbackPlan(
                toDelete = listOf("こうせい" to "構成"),
                toPenalize = listOf("こう" to "構", "すみれ" to "スミレ"),
            ),
            nowMs = now,
        )

        assertTrue(repository.findLearnDataByInputAndOutput("こうせい", "構成") == null)
        val penalized = repository.findLearnDataByInputAndOutput("こう", "構")!!
        assertEquals(2, penalized.usageCount)
        assertEquals(1, penalized.penaltyCount)

        val pinned = repository.findLearnDataByInputAndOutput("すみれ", "スミレ")!!
        assertEquals(900, pinned.score)
        assertEquals(0, pinned.penaltyCount)
    }

    @Test
    fun mergeImportedEntriesCombinesLegacyBackupWithoutLosingHigherUsageOrManualPin() = runBlocking {
        val now = 100L * dayMs
        val dao = InMemoryLearnDao(
            mutableListOf(
                LearnEntity(
                    id = 1,
                    input = "すみれ",
                    out = "スミレ",
                    score = 1111,
                    usageCount = 2,
                    explicitCount = 1,
                    lastUsedAt = 10L * dayMs,
                    isManualScore = true,
                )
            )
        )
        val repository = LearnRepository(dao)

        repository.mergeImportedEntries(
            listOf(
                LearnEntity(
                    input = "すみれ",
                    out = "スミレ",
                    score = 3000,
                    usageCount = 5,
                    explicitCount = 3,
                    lastUsedAt = now,
                    baseScore = 0, // legacy JSON missing baseScore
                ),
                LearnEntity(
                    input = "あたらしい",
                    out = "新しい",
                    score = 3200,
                    usageCount = 1,
                    lastUsedAt = now,
                    baseScore = 0,
                ),
            )
        )

        val merged = repository.findLearnDataByInputAndOutput("すみれ", "スミレ")!!
        assertTrue(merged.isManualScore)
        assertEquals(1111, merged.score)
        assertEquals(5, merged.usageCount)
        assertEquals(now, merged.lastUsedAt)

        val inserted = repository.findLearnDataByInputAndOutput("あたらしい", "新しい")!!
        assertEquals(3200, inserted.baseScore)
        assertFalse(inserted.isManualScore)
    }

    private class InMemoryLearnDao(
        private val rows: MutableList<LearnEntity>,
    ) : LearnDao {
        private var nextId = (rows.maxOfOrNull { it.id ?: 0 } ?: 0) + 1

        override suspend fun editEntry(
            id: Int,
            input: String,
            output: String,
            score: Int,
            isManualScore: Boolean,
        ): Int {
            val idx = rows.indexOfFirst { it.id == id }
            if (idx == -1) return 0
            rows[idx] = rows[idx].copy(input = input, out = output, score = score, isManualScore = isManualScore)
            return 1
        }

        override suspend fun deleteById(id: Int) {
            rows.removeAll { it.id == id }
        }

        override suspend fun insertStrict(entry: LearnEntity) {
            rows.add(entry.copy(id = entry.id ?: nextId++))
        }

        override suspend fun insert(learnData: LearnEntity) {
            if (rows.none { it.input == learnData.input && it.out == learnData.out }) {
                rows.add(learnData.copy(id = learnData.id ?: nextId++))
            }
        }

        override suspend fun findByInput(input: String): List<LearnResult> =
            rows.filter { it.input == input }.map { LearnResult(it.out, it.score) }

        override suspend fun findByInputAndOutput(input: String, output: String): LearnEntity? =
            rows.firstOrNull { it.input == input && it.out == output }

        override suspend fun existsDuplicateForUpdate(input: String, output: String, excludeId: Int): Boolean =
            rows.any { it.input == input && it.out == output && it.id != excludeId }

        override fun all(): Flow<List<LearnEntity>> = flowOf(rows.toList())

        override suspend fun getAllSuspend(): List<LearnEntity> = rows.toList()

        override suspend fun countAll(): Int = rows.size

        private var persistedEventSeq: Long? = null

        override suspend fun maxLastUsedEventSeq(): Long = rows.maxOfOrNull { it.lastUsedEventSeq } ?: 0L

        override suspend fun getPersistedEventSeq(): Long? = persistedEventSeq

        override suspend fun upsertPersistedEventSeq(meta: LearnEventSeqMeta) {
            persistedEventSeq = meta.lastEventSeq
        }

        override suspend fun shiftLastUsedEventSeq(delta: Long): Int {
            var count = 0
            for (i in rows.indices) {
                if (rows[i].lastUsedEventSeq > 0L) {
                    rows[i] = rows[i].copy(lastUsedEventSeq = rows[i].lastUsedEventSeq + delta)
                    count++
                }
            }
            return count
        }

        override suspend fun insertAll(learnDataList: List<LearnEntity>) {
            learnDataList.forEach { insert(it) }
        }

        override suspend fun predictiveSearchByInput(
            prefix: String,
            prefixUpperBound: String,
            limit: Int,
        ): List<LearnEntity> = rows
            .filter { it.input >= prefix && it.input < prefixUpperBound }
            .take(limit)

        override suspend fun predictiveSearchByInputForStrength(
            prefix: String,
            prefixUpperBound: String,
            strengthLevel: Int,
            allowOneShotPhrase: Int,
            allowMediumShortExplicit: Int,
        ): List<LearnEntity> = rows.filter { it.input >= prefix && it.input < prefixUpperBound }

        override suspend fun findCommonPrefixes(searchTerm: String): List<LearnEntity> =
            rows.filter { searchTerm.startsWith(it.input) }

        override suspend fun findByInputPrefix(
            prefix: String,
            prefixUpperBound: String,
        ): List<LearnEntity> = rows.filter { it.input >= prefix && it.input < prefixUpperBound }

        override suspend fun updateLearnedData(learnData: LearnEntity) {
            val idx = rows.indexOfFirst { it.id == learnData.id }
            if (idx != -1) rows[idx] = learnData
        }

        override suspend fun deleteRejectedEntries(): Int {
            val before = rows.size
            rows.removeAll { !it.isManualScore && it.penaltyCount >= 2 && it.usageCount <= it.penaltyCount }
            return before - rows.size
        }

        override suspend fun deleteStaleOneShotPhrases(cutoffMs: Long): Int {
            val before = rows.size
            rows.removeAll { !it.isManualScore && it.isPhrase && it.usageCount <= 1 && it.lastUsedAt < cutoffMs }
            return before - rows.size
        }

        override suspend fun deleteOldestLowUsageEntries(limit: Int): Int {
            val victims = rows.filter { !it.isManualScore }
                .sortedWith(
                    compareBy<LearnEntity> { it.usageCount }
                        .thenBy { it.explicitCount }
                        .thenBy { it.lastUsedAt }
                        .thenBy { it.id ?: Int.MAX_VALUE }
                )
                .take(limit)
                .toSet()
            rows.removeAll(victims)
            return victims.size
        }

        override suspend fun delete(learnData: LearnEntity) {
            rows.removeAll { it.id == learnData.id }
        }

        override suspend fun deleteAll() {
            rows.clear()
        }

        override suspend fun deleteByInput(input: String): Int {
            val before = rows.size
            rows.removeAll { it.input == input }
            return before - rows.size
        }

        override suspend fun deleteByInputAndOutput(input: String, output: String): Int {
            val before = rows.size
            rows.removeAll { it.input == input && it.out == output }
            return before - rows.size
        }
    }
}

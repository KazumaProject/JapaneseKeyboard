package com.kazumaproject.markdownhelperkeyboard.repository

import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEventSeqMeta
import com.kazumaproject.markdownhelperkeyboard.learning.model.LearnResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnRepositoryBucketIndexTest {

    @Test
    fun commonPrefixSearchReturnsLongestFirstAndInvalidatesOnlyAffectedBucket() = runBlocking {
        val dao = FakeLearnDao(
            mutableListOf(
                LearnEntity(input = "あ", out = "亜", score = 2000, id = 1),
                LearnEntity(input = "あり", out = "有り", score = 1800, id = 2),
                LearnEntity(input = "ありがとう", out = "ありがとう", score = 1500, id = 3),
                LearnEntity(input = "かみ", out = "神", score = 1600, id = 4),
            )
        )
        val repository = LearnRepository(dao)

        val prefixes = repository.findCommonPrefixes("ありがとうございます")
        assertEquals(listOf("ありがとう", "有り", "亜"), prefixes.map { it.out })
        assertEquals(listOf("神"), repository.findExactMatchesForConversion("かみ").map { it.out })
        assertEquals(1, dao.prefixLoadCounts['あ'])
        assertEquals(1, dao.prefixLoadCounts['か'])

        // Updating an entry starting with 'あ' must only invalidate the 'あ' bucket.
        repository.insertLearnedData(LearnEntity(input = "あさ", out = "朝", score = 1900, id = 5))

        assertEquals(listOf("神"), repository.findExactMatchesForConversion("かみ").map { it.out })
        assertEquals(1, dao.prefixLoadCounts['か'])

        assertEquals(listOf("朝"), repository.findExactMatchesForConversion("あさ").map { it.out })
        assertEquals(2, dao.prefixLoadCounts['あ'])
    }

    @Test
    fun deleteMatchingEntriesRemovesExistingSegmentPairsOnly() = runBlocking {
        val dao = FakeLearnDao(
            mutableListOf(
                LearnEntity(input = "きょう", out = "今日", score = 1200, id = 1),
                LearnEntity(input = "てんき", out = "天気", score = 1300, id = 2),
            )
        )
        val repository = LearnRepository(dao)

        val deleted = repository.deleteMatchingEntries(
            listOf(
                "きょう" to "今日",
                "は" to "は",
                "てんき" to "天気",
            )
        )

        assertEquals(listOf("きょう" to "今日", "てんき" to "天気"), deleted)
        assertTrue(repository.findExactMatchesForConversion("きょう").isEmpty())
        assertTrue(repository.findExactMatchesForConversion("てんき").isEmpty())
    }

    private class FakeLearnDao(
        private val rows: MutableList<LearnEntity>,
    ) : LearnDao {
        val prefixLoadCounts = HashMap<Char, Int>()

        override suspend fun editEntry(
            id: Int,
            input: String,
            output: String,
            score: Int,
            isManualScore: Boolean,
        ): Int {
            val idx = rows.indexOfFirst { it.id == id }
            if (idx == -1) return 0
            rows[idx] = rows[idx].copy(
                input = input,
                out = output,
                score = score,
                isManualScore = isManualScore,
            )
            return 1
        }

        override suspend fun deleteById(id: Int) {
            rows.removeAll { it.id == id }
        }

        override suspend fun insertStrict(entry: LearnEntity) {
            rows.add(entry)
        }

        override suspend fun insert(learnData: LearnEntity) {
            if (rows.none { it.input == learnData.input && it.out == learnData.out }) {
                rows.add(learnData)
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
            rows.filter { searchTerm.startsWith(it.input) }.sortedByDescending { it.input.length }

        override suspend fun findByInputPrefix(
            prefix: String,
            prefixUpperBound: String,
        ): List<LearnEntity> {
            prefix.firstOrNull()?.let { ch ->
                prefixLoadCounts[ch] = (prefixLoadCounts[ch] ?: 0) + 1
            }
            return rows
                .filter { it.input >= prefix && it.input < prefixUpperBound }
                .sortedByDescending { it.input.length }
        }

        override suspend fun updateLearnedData(learnData: LearnEntity) {
            val idx = rows.indexOfFirst { it.id == learnData.id }
            if (idx != -1) rows[idx] = learnData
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

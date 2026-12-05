package com.kazumaproject.markdownhelperkeyboard.repository

import android.database.sqlite.SQLiteConstraintException
import com.kazumaproject.markdownhelperkeyboard.learning.LearningEligibilityPolicy
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.learning.model.LearnResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LearnRepository @Inject constructor(
    private val learnDao: LearnDao
) {

    private class ConversionBucket(
        val byLength: Map<Int, Map<String, List<LearnEntity>>>,
        val lengthsDescending: IntArray,
    )

    suspend fun editEntry(id: Int, input: String, output: String, score: Int) {
        check(learnDao.editEntry(id, input, output, score) == 1)
        invalidateConversionSnapshot()
    }

    suspend fun deleteById(id: Int) {
        learnDao.deleteById(id)
        invalidateConversionSnapshot()
    }

    suspend fun insertStrict(entry: LearnEntity) {
        learnDao.insertStrict(entry)
        invalidateConversionBucketsForInputs(listOf(entry.input))
    }
    @Volatile
    private var conversionSnapshot: Map<Char, ConversionBucket> = emptyMap()
    @Volatile
    var conversionRevision: Long = 0
        private set
    private val conversionSnapshotMutex = Mutex()

    suspend fun insertLearnedData(learnData: LearnEntity) {
        learnDao.insert(learnData)
        invalidateConversionBucketsForInputs(listOf(learnData.input))
    }

    suspend fun insertAll(learnDataList: List<LearnEntity>) {
        learnDao.insertAll(learnDataList)
        invalidateConversionSnapshot()
    }

    suspend fun findLearnDataByInput(input: String): List<LearnResult>? =
        learnDao.findByInput(input)?.sortedBy { it.score }

    suspend fun findLearnDataByInputAndOutput(input: String, output: String): LearnEntity? =
        learnDao.findByInputAndOutput(input, output)

    suspend fun existsDuplicateForUpdate(input: String, output: String, excludeId: Int): Boolean =
        learnDao.existsDuplicateForUpdate(input, output, excludeId)

    suspend fun upsertLearnedData(
        learnData: LearnEntity,
        allowJapaneseWithSymbolsAndNumbers: Boolean = true,
    ) = upsertLearnedDataBatch(
        learnDataList = listOf(learnData),
        allowJapaneseWithSymbolsAndNumbers = allowJapaneseWithSymbolsAndNumbers,
    )

    suspend fun upsertLearnedDataBatch(
        learnDataList: List<LearnEntity>,
        allowJapaneseWithSymbolsAndNumbers: Boolean,
    ) {
        val eligibleEntries = learnDataList.filter { entry ->
            LearningEligibilityPolicy.isEligible(
                input = entry.input,
                output = entry.out,
                allowJapaneseWithSymbolsAndNumbers = allowJapaneseWithSymbolsAndNumbers,
            )
        }
        if (eligibleEntries.isEmpty()) return
        learnDao.upsertLearningEntries(eligibleEntries)
        invalidateConversionBucketsForInputs(eligibleEntries.map { it.input })
    }

    /**
     * Calls the DAO to perform a predictive search for entries starting with the given prefix.
     *
     * @param prefix The prefix to search for.
     * @param limit The maximum number of results.
     * @return A list of matching LearnEntity objects.
     */
    suspend fun predictiveSearchByInput(prefix: String, limit: Int): List<LearnEntity> =
        learnDao.predictiveSearchByInput(prefix, prefix.upperBound(), limit)

    /**
     * Calls the DAO to find entries that are a common prefix of the given search term.
     *
     * @param searchTerm The term to search with.
     * @return A list of matching LearnEntity objects.
     */
    suspend fun findCommonPrefixes(searchTerm: String): List<LearnEntity> {
        val firstCharacter = searchTerm.firstOrNull() ?: return emptyList()
        val bucket = getConversionBucket(firstCharacter)
        val termLength = searchTerm.length
        var result: MutableList<LearnEntity>? = null
        for (len in bucket.lengthsDescending) {
            if (len > termLength) continue
            val matches = bucket.byLength[len]?.get(searchTerm.substring(0, len)) ?: continue
            val target = result ?: ArrayList<LearnEntity>(matches.size).also { result = it }
            target.addAll(matches)
        }
        return result ?: emptyList()
    }

    suspend fun findExactMatchesForConversion(input: String): List<LearnEntity> {
        val firstCharacter = input.firstOrNull() ?: return emptyList()
        val bucket = getConversionBucket(firstCharacter)
        return bucket.byLength[input.length]?.get(input).orEmpty()
    }

    fun all(): Flow<List<LearnEntity>> = learnDao.all()

    suspend fun allSuspend(): List<LearnEntity> = learnDao.getAllSuspend()

    suspend fun delete(learnData: LearnEntity) {
        learnDao.delete(learnData)
        invalidateConversionBucketsForInputs(listOf(learnData.input))
    }

    suspend fun deleteAll() {
        learnDao.deleteAll()
        invalidateConversionSnapshot()
    }

    suspend fun deleteByInput(input: String): Int {
        return learnDao.deleteByInput(input)
            .also { invalidateConversionBucketsForInputs(listOf(input)) }
    }

    suspend fun deleteByInputAndOutput(input: String, output: String): Int {
        return learnDao.deleteByInputAndOutput(input, output)
            .also { invalidateConversionBucketsForInputs(listOf(input)) }
    }

    suspend fun deleteMatchingEntries(pairs: List<Pair<String, String>>): List<Pair<String, String>> {
        if (pairs.isEmpty()) return emptyList()
        val deleted = mutableListOf<Pair<String, String>>()
        for ((input, output) in pairs.distinct()) {
            if (input.isEmpty() || output.isEmpty()) continue
            if (learnDao.deleteByInputAndOutput(input, output) > 0) {
                deleted += input to output
            }
        }
        if (deleted.isNotEmpty()) {
            invalidateConversionBucketsForInputs(deleted.map { it.first })
        }
        return deleted
    }

    suspend fun update(learnData: LearnEntity) {
        learnDao.updateLearnedData(learnData)
        invalidateConversionSnapshot()
    }

    suspend fun updateSafely(learnData: LearnEntity): LearnUpdateResult {
        return try {
            val id = learnData.id ?: return LearnUpdateResult.Error
            if (existsDuplicateForUpdate(learnData.input, learnData.out, id)) {
                return LearnUpdateResult.Duplicate
            }
            update(learnData)
            LearnUpdateResult.Updated
        } catch (e: CancellationException) {
            throw e
        } catch (_: SQLiteConstraintException) {
            LearnUpdateResult.Duplicate
        } catch (_: Exception) {
            LearnUpdateResult.Error
        }
    }

    private suspend fun getConversionBucket(firstCharacter: Char): ConversionBucket {
        conversionSnapshot[firstCharacter]?.let { return it }
        return conversionSnapshotMutex.withLock {
            conversionSnapshot[firstCharacter] ?: buildConversionBucket(
                learnDao.findByInputPrefix(
                    firstCharacter.toString(),
                    firstCharacter.toString().upperBound(),
                )
            ).also { bucket ->
                conversionSnapshot = conversionSnapshot + (firstCharacter to bucket)
            }
        }
    }

    private fun buildConversionBucket(words: List<LearnEntity>): ConversionBucket {
        if (words.isEmpty()) {
            return ConversionBucket(byLength = emptyMap(), lengthsDescending = IntArray(0))
        }
        val byLength = HashMap<Int, HashMap<String, MutableList<LearnEntity>>>()
        for (word in words) {
            val lenMap = byLength.getOrPut(word.input.length) { HashMap() }
            lenMap.getOrPut(word.input) { ArrayList(2) }.add(word)
        }
        val lengthsDescending = byLength.keys.sortedDescending().toIntArray()
        return ConversionBucket(byLength = byLength, lengthsDescending = lengthsDescending)
    }

    private suspend fun invalidateConversionBucketsForInputs(inputs: Iterable<String>) {
        val affectedChars = inputs.mapNotNullTo(HashSet()) { it.firstOrNull() }
        if (affectedChars.isEmpty()) {
            conversionRevision++
            return
        }
        conversionSnapshotMutex.withLock {
            if (conversionSnapshot.isNotEmpty()) {
                val updated = HashMap(conversionSnapshot)
                for (ch in affectedChars) {
                    updated.remove(ch)
                }
                conversionSnapshot = updated
            }
            conversionRevision++
        }
    }

    private fun invalidateConversionSnapshot() {
        conversionSnapshot = emptyMap()
        conversionRevision++
    }
}

private fun String.upperBound(): String = this + '\uFFFF'

enum class LearnUpdateResult {
    Updated,
    Duplicate,
    Error,
}

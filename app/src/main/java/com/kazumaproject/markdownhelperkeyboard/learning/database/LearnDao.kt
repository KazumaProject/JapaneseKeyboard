package com.kazumaproject.markdownhelperkeyboard.learning.database

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.kazumaproject.markdownhelperkeyboard.learning.model.LearnResult
import kotlinx.coroutines.flow.Flow

@Dao
interface LearnDao {
    @Query(
        """
        UPDATE learn_table
        SET input = :input, out = :output, score = :score, isManualScore = :isManualScore
        WHERE id = :id
        """
    )
    suspend fun editEntry(
        id: Int,
        input: String,
        output: String,
        score: Int,
        isManualScore: Boolean = true,
    ): Int

    @Query("DELETE FROM learn_table WHERE id = :id")
    suspend fun deleteById(id: Int)

    // Interactive addition must report duplicates, never silently ignore them.
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertStrict(entry: LearnEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(learnData: LearnEntity)

    @Query("SELECT out, score FROM learn_table WHERE input = :input")
    suspend fun findByInput(input: String): List<LearnResult>?

    @Query("SELECT * FROM learn_table WHERE input = :input AND out = :output LIMIT 1")
    suspend fun findByInputAndOutput(input: String, output: String): LearnEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM learn_table WHERE input = :input AND out = :output AND id != :excludeId)")
    suspend fun existsDuplicateForUpdate(input: String, output: String, excludeId: Int): Boolean

    @Query("SELECT * FROM learn_table ORDER BY score ASC")
    fun all(): Flow<List<LearnEntity>>

    @Query("SELECT * FROM learn_table ORDER BY score ASC")
    suspend fun getAllSuspend(): List<LearnEntity>

    @Query("SELECT COUNT(*) FROM learn_table")
    suspend fun countAll(): Int

    @Query("SELECT COALESCE(MAX(lastUsedEventSeq), 0) FROM learn_table")
    suspend fun maxLastUsedEventSeq(): Long

    @Query("SELECT lastEventSeq FROM learn_event_seq_meta WHERE id = 1")
    suspend fun getPersistedEventSeq(): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPersistedEventSeq(meta: LearnEventSeqMeta)

    suspend fun persistEventSeq(seq: Long) {
        upsertPersistedEventSeq(
            LearnEventSeqMeta(
                id = LearnEventSeqMeta.SINGLETON_ID,
                lastEventSeq = seq.coerceAtLeast(0L),
            ),
        )
    }

    @Query("UPDATE learn_table SET lastUsedEventSeq = lastUsedEventSeq + :delta WHERE lastUsedEventSeq > 0")
    suspend fun shiftLastUsedEventSeq(delta: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(learnDataList: List<LearnEntity>)

    /**
     * Predictive Search: Finds entries where the 'input' column starts with a given prefix.
     * Results are ranked further in memory with [LearningScorePolicy.predictionRankCost].
     */
    @Query(
        """
        SELECT * FROM learn_table
        WHERE input >= :prefix AND input < :prefixUpperBound
        ORDER BY CASE WHEN input = :prefix THEN 0 ELSE 1 END,
                 score ASC,
                 lastUsedAt DESC,
                 LENGTH(input) ASC,
                 id DESC
        LIMIT :limit
        """
    )
    suspend fun predictiveSearchByInput(
        prefix: String,
        prefixUpperBound: String,
        limit: Int,
    ): List<LearnEntity>

    /**
     * Strength-aware predictive search that returns all strength-eligible rows for the prefix so
     * [LearnRepository] can rank every candidate under the active [LearningStrength], time decay,
     * and event decay before applying the display limit (avoiding truncation by stale stored scores).
     *
     * `strengthLevel`: 0 = HIGH, 1 = MEDIUM, 2 = LOW.
     */
    @Query(
        """
        SELECT * FROM learn_table
        WHERE input >= :prefix AND input < :prefixUpperBound
          AND (
            CASE :strengthLevel
                WHEN 0 THEN
                    input = :prefix
                    OR isPhrase = 0
                    OR usageCount > 1
                    OR :allowOneShotPhrase = 1
                WHEN 1 THEN
                    isManualScore = 1
                    OR (input = :prefix AND penaltyCount = 0 AND usageCount >= 3 AND explicitCount >= 2)
                    OR (input != :prefix AND (
                        (isPhrase = 1 AND usageCount >= 2)
                        OR (isPhrase = 0 AND (usageCount >= 2 OR (explicitCount >= 1 AND :allowMediumShortExplicit = 1)))
                    ))
                WHEN 2 THEN
                    isManualScore = 1
                    OR (input != :prefix AND isPhrase = 0 AND usageCount >= 3)
                ELSE 0
            END
          )
        """
    )
    suspend fun predictiveSearchByInputForStrength(
        prefix: String,
        prefixUpperBound: String,
        strengthLevel: Int,
        allowOneShotPhrase: Int,
        allowMediumShortExplicit: Int,
    ): List<LearnEntity>

    @Query("SELECT * FROM learn_table WHERE :searchTerm LIKE input || '%' ORDER BY LENGTH(input) DESC")
    suspend fun findCommonPrefixes(searchTerm: String): List<LearnEntity>

    @Query(
        """
        SELECT * FROM learn_table
        WHERE input >= :prefix AND input < :prefixUpperBound
        ORDER BY LENGTH(input) DESC
        """
    )
    suspend fun findByInputPrefix(
        prefix: String,
        prefixUpperBound: String,
    ): List<LearnEntity>

    @Update
    suspend fun updateLearnedData(learnData: LearnEntity)

    @Transaction
    suspend fun upsertLearningEntries(learnDataList: List<LearnEntity>) {
        upsertLearningEntriesWithResult(learnDataList)
    }

    /**
     * Upserts entries atomically and returns the keys `(input, out)` that were newly inserted.
     */
    @Transaction
    suspend fun upsertLearningEntriesWithResult(
        learnDataList: List<LearnEntity>,
    ): Set<Pair<String, String>> {
        val insertedKeys = LinkedHashSet<Pair<String, String>>()
        learnDataList.forEach { incoming ->
            val existing = findByInputAndOutput(incoming.input, incoming.out)
            val nowMs = incoming.lastUsedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
            if (existing == null) {
                val normalizedBase = LearningScorePolicy.initialBaseScore(incoming.baseScore)
                val prepared = incoming.copy(
                    baseScore = normalizedBase,
                    lastUsedAt = nowMs,
                )
                val initialScore = if (prepared.isManualScore) {
                    prepared.score.coerceAtLeast(0)
                } else {
                    LearningScorePolicy.effectiveCost(prepared, nowMs)
                }
                insert(prepared.copy(score = initialScore))
                insertedKeys.add(incoming.input to incoming.out)
            } else {
                val nextUsage = (
                    existing.usageCount.toLong() +
                        incoming.usageCount.coerceAtLeast(1).toLong()
                    ).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val nextExplicit = (
                    existing.explicitCount.toLong() +
                        incoming.explicitCount.coerceAtLeast(0).toLong()
                    ).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val nextPenalty = (existing.penaltyCount - 1).coerceAtLeast(0)
                val nextLastUsedAt = maxOf(existing.lastUsedAt, nowMs)
                val nextLastUsedEventSeq = maxOf(existing.lastUsedEventSeq, incoming.lastUsedEventSeq)
                val nextBase = if (existing.baseScore > 0) {
                    existing.baseScore
                } else {
                    LearningScorePolicy.initialBaseScore(incoming.baseScore)
                }
                val merged = existing.copy(
                    leftId = incoming.leftId ?: existing.leftId,
                    rightId = incoming.rightId ?: existing.rightId,
                    usageCount = nextUsage,
                    explicitCount = nextExplicit,
                    penaltyCount = nextPenalty,
                    lastUsedAt = nextLastUsedAt,
                    lastUsedEventSeq = nextLastUsedEventSeq,
                    isPhrase = existing.isPhrase || incoming.isPhrase,
                    baseScore = nextBase,
                )
                val nextScore = if (merged.isManualScore) {
                    existing.score
                } else {
                    LearningScorePolicy.effectiveCost(merged, nextLastUsedAt)
                }
                updateLearnedData(merged.copy(score = nextScore))
            }
        }
        val maxEventSeq = learnDataList.maxOfOrNull { it.lastUsedEventSeq } ?: 0L
        if (maxEventSeq > 0L) {
            val currentPersisted = getPersistedEventSeq() ?: 0L
            if (maxEventSeq > currentPersisted) {
                persistEventSeq(maxEventSeq)
            }
        }
        return insertedKeys
    }

    @Transaction
    suspend fun mergeImportedEntriesWithLocalShift(
        learnDataList: List<LearnEntity>,
        localShiftDelta: Long = 0L,
        targetEventSeq: Long = 0L,
    ) {
        if (localShiftDelta > 0L) {
            shiftLastUsedEventSeq(localShiftDelta)
            val currentPersisted = getPersistedEventSeq() ?: 0L
            if (currentPersisted > 0L) {
                persistEventSeq(currentPersisted + localShiftDelta)
            }
        }
        mergeImportedEntries(learnDataList)
        if (targetEventSeq > 0L) {
            val currentPersisted = getPersistedEventSeq() ?: 0L
            if (targetEventSeq > currentPersisted) {
                persistEventSeq(targetEventSeq)
            }
        }
    }

    @Transaction
    suspend fun mergeImportedEntries(learnDataList: List<LearnEntity>) {
        learnDataList.forEach { raw ->
            val normalizedBase = if (raw.baseScore > 0) {
                raw.baseScore.coerceIn(LearningScorePolicy.MIN_BASE_COST, LearningScorePolicy.MAX_BASE_COST)
            } else {
                raw.score.coerceIn(LearningScorePolicy.MIN_BASE_COST, LearningScorePolicy.MAX_BASE_COST)
            }
            val incoming = raw.copy(
                id = null,
                usageCount = raw.usageCount.coerceAtLeast(1),
                explicitCount = raw.explicitCount.coerceAtLeast(0),
                penaltyCount = raw.penaltyCount.coerceAtLeast(0),
                baseScore = normalizedBase,
            )
            val existing = findByInputAndOutput(incoming.input, incoming.out)
            if (existing == null) {
                insert(incoming)
            } else {
                val mergedManual = existing.isManualScore || incoming.isManualScore
                val mergedLastUsed = maxOf(existing.lastUsedAt, incoming.lastUsedAt)
                val incomingHasNewerUsage =
                    incoming.lastUsedAt > existing.lastUsedAt ||
                        incoming.usageCount > existing.usageCount ||
                        incoming.explicitCount > existing.explicitCount
                val mergedLastUsedEventSeq = when {
                    existing.lastUsedEventSeq <= 0L -> incoming.lastUsedEventSeq
                    incoming.lastUsedEventSeq <= 0L -> existing.lastUsedEventSeq
                    incomingHasNewerUsage -> maxOf(existing.lastUsedEventSeq, incoming.lastUsedEventSeq)
                    else -> existing.lastUsedEventSeq
                }
                val mergedUsage = maxOf(existing.usageCount, incoming.usageCount)
                val mergedExplicit = maxOf(existing.explicitCount, incoming.explicitCount)
                val mergedBase = minOf(
                    if (existing.baseScore > 0) existing.baseScore else LearningScorePolicy.DEFAULT_BASE_COST,
                    incoming.baseScore,
                )
                val merged = existing.copy(
                    leftId = existing.leftId ?: incoming.leftId,
                    rightId = existing.rightId ?: incoming.rightId,
                    usageCount = mergedUsage,
                    explicitCount = mergedExplicit,
                    penaltyCount = minOf(existing.penaltyCount, incoming.penaltyCount),
                    lastUsedAt = mergedLastUsed,
                    lastUsedEventSeq = mergedLastUsedEventSeq,
                    isPhrase = existing.isPhrase || incoming.isPhrase,
                    baseScore = mergedBase,
                    isManualScore = mergedManual,
                )
                val mergedScore = when {
                    existing.isManualScore -> existing.score
                    incoming.isManualScore -> incoming.score
                    else -> LearningScorePolicy.effectiveCost(
                        merged,
                        nowMs = mergedLastUsed.takeIf { it > 0L } ?: System.currentTimeMillis(),
                    )
                }
                updateLearnedData(merged.copy(score = mergedScore))
            }
        }
        val maxEventSeq = learnDataList.maxOfOrNull { it.lastUsedEventSeq } ?: 0L
        if (maxEventSeq > 0L) {
            val currentPersisted = getPersistedEventSeq() ?: 0L
            if (maxEventSeq > currentPersisted) {
                persistEventSeq(maxEventSeq)
            }
        }
    }

    @Transaction
    suspend fun applyNegativeFeedback(
        input: String,
        output: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val existing = findByInputAndOutput(input, output) ?: return false
        if (existing.isManualScore) return false
        val updated = existing.copy(
            usageCount = (existing.usageCount - 1).coerceAtLeast(1),
            explicitCount = (existing.explicitCount - 1).coerceAtLeast(0),
            penaltyCount = (existing.penaltyCount + 1).coerceAtMost(5),
        )
        updateLearnedData(
            updated.copy(
                score = LearningScorePolicy.effectiveCost(updated, nowMs),
            )
        )
        return true
    }

    @Query(
        """
        DELETE FROM learn_table
        WHERE isManualScore = 0
          AND penaltyCount >= 2
          AND usageCount <= penaltyCount
        """
    )
    suspend fun deleteRejectedEntries(): Int

    @Query(
        """
        DELETE FROM learn_table
        WHERE isManualScore = 0
          AND isPhrase = 1
          AND usageCount <= 1
          AND lastUsedAt < :cutoffMs
        """
    )
    suspend fun deleteStaleOneShotPhrases(cutoffMs: Long): Int

    @Query(
        """
        DELETE FROM learn_table
        WHERE id IN (
            SELECT id FROM learn_table
            WHERE isManualScore = 0
            ORDER BY usageCount ASC, explicitCount ASC, lastUsedEventSeq ASC, lastUsedAt ASC, id ASC
            LIMIT :limit
        )
        """
    )
    suspend fun deleteOldestLowUsageEntries(limit: Int): Int

    @Delete
    suspend fun delete(learnData: LearnEntity)

    @Query("DELETE FROM learn_table")
    suspend fun deleteAll()

    @Transaction
    suspend fun deleteAllWithEventSeqReset() {
        deleteAll()
        persistEventSeq(0L)
    }

    @Query("DELETE FROM learn_table WHERE input = :input")
    suspend fun deleteByInput(input: String): Int

    @Query("DELETE FROM learn_table WHERE input = :input AND out = :output")
    suspend fun deleteByInputAndOutput(input: String, output: String): Int
}

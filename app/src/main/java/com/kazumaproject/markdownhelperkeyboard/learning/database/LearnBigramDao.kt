package com.kazumaproject.markdownhelperkeyboard.learning.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update

@Dao
interface LearnBigramDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entry: LearnBigramEntity)

    @Update
    suspend fun update(entry: LearnBigramEntity)

    @Query(
        """
        SELECT * FROM learn_bigram_table
        WHERE prevOut = :prevOut AND nextInput = :nextInput AND nextOut = :nextOut
        LIMIT 1
        """
    )
    suspend fun findExact(prevOut: String, nextInput: String, nextOut: String): LearnBigramEntity?

    @Query(
        """
        SELECT * FROM learn_bigram_table
        WHERE prevOut = :prevOut
        ORDER BY lastUsedAt DESC
        LIMIT :limit
        """
    )
    suspend fun findByPrevOut(prevOut: String, limit: Int = 32): List<LearnBigramEntity>

    @Query(
        """
        SELECT * FROM learn_bigram_table
        WHERE prevOut = :prevOut AND nextInput = :nextInput
        ORDER BY usageCount DESC, lastUsedAt DESC
        LIMIT :limit
        """
    )
    suspend fun findByPrevOutAndNextInput(
        prevOut: String,
        nextInput: String,
        limit: Int = 16,
    ): List<LearnBigramEntity>

    @Query("SELECT COUNT(*) FROM learn_bigram_table")
    suspend fun countAll(): Int

    @Query("DELETE FROM learn_bigram_table WHERE prevOut = :prevOut AND nextOut = :nextOut")
    suspend fun deleteByPrevAndNextOut(prevOut: String, nextOut: String): Int

    @Query("DELETE FROM learn_bigram_table WHERE nextInput = :nextInput AND nextOut = :nextOut")
    suspend fun deleteByNextInputAndNextOut(nextInput: String, nextOut: String): Int

    @Query("DELETE FROM learn_bigram_table")
    suspend fun deleteAll()

    @Query(
        """
        DELETE FROM learn_bigram_table
        WHERE id IN (
            SELECT id FROM learn_bigram_table
            ORDER BY usageCount ASC, lastUsedAt ASC, id ASC
            LIMIT :limit
        )
        """
    )
    suspend fun deleteOldestLowUsage(limit: Int): Int

    @Transaction
    suspend fun upsertBigrams(entries: List<LearnBigramEntity>) {
        entries.forEach { incoming ->
            val existing = findExact(incoming.prevOut, incoming.nextInput, incoming.nextOut)
            val nowMs = incoming.lastUsedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
            if (existing == null) {
                insert(incoming.copy(lastUsedAt = nowMs))
            } else {
                val nextUsage = (
                    existing.usageCount.toLong() + incoming.usageCount.coerceAtLeast(1).toLong()
                    ).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                update(
                    existing.copy(
                        usageCount = nextUsage,
                        lastUsedAt = maxOf(existing.lastUsedAt, nowMs),
                    )
                )
            }
        }
    }
}

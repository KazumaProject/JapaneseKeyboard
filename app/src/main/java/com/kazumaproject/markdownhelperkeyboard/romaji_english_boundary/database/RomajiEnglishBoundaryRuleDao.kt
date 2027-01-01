package com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface RomajiEnglishBoundaryRuleDao {
    @Query("SELECT * FROM romaji_english_boundary_rule ORDER BY updatedAtMs DESC, word ASC")
    fun getAllFlow(): Flow<List<RomajiEnglishBoundaryRule>>

    @Query("SELECT * FROM romaji_english_boundary_rule ORDER BY updatedAtMs DESC, word ASC")
    suspend fun getAll(): List<RomajiEnglishBoundaryRule>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: RomajiEnglishBoundaryRule): Long

    @Query("DELETE FROM romaji_english_boundary_rule WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM romaji_english_boundary_rule WHERE word = :word")
    suspend fun deleteByWord(word: String)

    @Query("DELETE FROM romaji_english_boundary_rule")
    suspend fun deleteAll()
}

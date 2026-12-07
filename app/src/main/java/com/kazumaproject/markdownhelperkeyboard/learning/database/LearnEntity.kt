package com.kazumaproject.markdownhelperkeyboard.learning.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "learn_table",
    indices = [
        Index(value = ["input"], unique = false),
        Index(
            value = ["input", "out"],
            unique = true
        )]
)
data class LearnEntity(
    val input: String,
    val out: String,
    val score: Int = 3000,
    val leftId: Short? = null,
    val rightId: Short? = null,
    val usageCount: Int = 1,
    val lastUsedAt: Long = 0L,
    val isPhrase: Boolean = false,
    val baseScore: Int = 4500,
    val explicitCount: Int = 0,
    val penaltyCount: Int = 0,
    val isManualScore: Boolean = false,
    val lastUsedEventSeq: Long = 0L,
    @PrimaryKey(autoGenerate = true)
    val id: Int? = null
)

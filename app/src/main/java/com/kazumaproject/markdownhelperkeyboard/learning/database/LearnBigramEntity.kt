package com.kazumaproject.markdownhelperkeyboard.learning.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "learn_bigram_table",
    indices = [
        Index(value = ["prevOut", "nextInput", "nextOut"], unique = true),
        Index(value = ["prevOut", "lastUsedAt"]),
        Index(value = ["prevOut", "nextInput"]),
    ]
)
data class LearnBigramEntity(
    val prevOut: String,
    val nextInput: String,
    val nextOut: String,
    val usageCount: Int = 1,
    val lastUsedAt: Long = 0L,
    @PrimaryKey(autoGenerate = true)
    val id: Int? = null,
)

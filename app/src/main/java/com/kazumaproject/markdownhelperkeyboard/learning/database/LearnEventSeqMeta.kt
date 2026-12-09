package com.kazumaproject.markdownhelperkeyboard.learning.database

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Stores the monotonic learning-commit sequence counter independently of deletable [LearnEntity]
 * rows so deleting the newest learned entry never rewinds LRU event decay after restart.
 */
@Entity(tableName = "learn_event_seq_meta")
data class LearnEventSeqMeta(
    @PrimaryKey
    val id: Int = SINGLETON_ID,
    val lastEventSeq: Long = 0L,
) {
    companion object {
        const val SINGLETON_ID = 1
    }
}

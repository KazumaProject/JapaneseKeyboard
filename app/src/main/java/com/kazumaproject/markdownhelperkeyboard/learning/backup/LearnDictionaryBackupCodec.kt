package com.kazumaproject.markdownhelperkeyboard.learning.backup

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity

data class LearnDictionaryBackupPayload(
    val entries: List<LearnEntity>,
    val lastEventSeq: Long = 0L,
)

private data class LearnDictionaryBackupEnvelope(
    val formatVersion: Int = LearnDictionaryBackupCodec.FORMAT_VERSION,
    val lastEventSeq: Long = 0L,
    val entries: List<LearnEntity> = emptyList(),
)

/**
 * Serializes and deserializes learning dictionary backups while preserving the monotonic
 * event-sequence counter independently of whether the latest word row was deleted before export.
 *
 * Supports both the current envelope JSON format (`{ formatVersion, lastEventSeq, entries }`) and
 * legacy JSON arrays (`[LearnEntity, ...]`).
 */
object LearnDictionaryBackupCodec {
    const val FORMAT_VERSION = 2
    private val entryListType = object : TypeToken<List<LearnEntity>>() {}.type

    fun encode(
        entries: List<LearnEntity>,
        lastEventSeq: Long,
        gson: Gson = Gson(),
    ): String {
        val effectiveSeq = maxOf(
            lastEventSeq.coerceAtLeast(0L),
            entries.maxOfOrNull { it.lastUsedEventSeq }?.coerceAtLeast(0L) ?: 0L,
        )
        return gson.toJson(
            LearnDictionaryBackupEnvelope(
                formatVersion = FORMAT_VERSION,
                lastEventSeq = effectiveSeq,
                entries = entries,
            ),
        )
    }

    fun decode(
        jsonString: String,
        gson: Gson = Gson(),
    ): LearnDictionaryBackupPayload {
        val trimmed = jsonString.trim()
        if (trimmed.isEmpty()) {
            return LearnDictionaryBackupPayload(emptyList(), 0L)
        }
        val root = JsonParser.parseString(trimmed)
        if (root.isJsonArray) {
            val legacyEntries: List<LearnEntity> = gson.fromJson(root, entryListType) ?: emptyList()
            val normalizedEntries = normalizeImportedEntries(legacyEntries)
            val inferredSeq = normalizedEntries.maxOfOrNull { it.lastUsedEventSeq } ?: 0L
            return LearnDictionaryBackupPayload(
                entries = normalizedEntries,
                lastEventSeq = inferredSeq,
            )
        }
        if (root.isJsonObject) {
            val envelope = gson.fromJson(root, LearnDictionaryBackupEnvelope::class.java)
            val normalizedEntries = normalizeImportedEntries(envelope?.entries.orEmpty())
            val effectiveSeq = maxOf(
                (envelope?.lastEventSeq ?: 0L).coerceAtLeast(0L),
                normalizedEntries.maxOfOrNull { it.lastUsedEventSeq } ?: 0L,
            )
            return LearnDictionaryBackupPayload(
                entries = normalizedEntries,
                lastEventSeq = effectiveSeq,
            )
        }
        throw IllegalArgumentException("Unsupported learning dictionary backup JSON format")
    }

    fun normalizeImportedEntries(entries: List<LearnEntity>): List<LearnEntity> =
        entries.map {
            it.copy(
                id = null,
                usageCount = it.usageCount.coerceAtLeast(1),
                explicitCount = it.explicitCount.coerceAtLeast(0),
                penaltyCount = it.penaltyCount.coerceAtLeast(0),
                baseScore = if (it.baseScore > 0) it.baseScore else it.score.coerceIn(2500, 7500),
                lastUsedEventSeq = it.lastUsedEventSeq.coerceAtLeast(0L),
            )
        }
}

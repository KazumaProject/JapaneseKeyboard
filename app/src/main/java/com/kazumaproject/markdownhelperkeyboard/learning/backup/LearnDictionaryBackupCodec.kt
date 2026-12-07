package com.kazumaproject.markdownhelperkeyboard.learning.backup

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity

data class LearnDictionaryBackupPayload(
    val entries: List<LearnEntity>,
    val lastEventSeq: Long = 0L,
)

/**
 * Serializes and deserializes learning dictionary backups while preserving the monotonic
 * event-sequence counter independently of whether the latest word row was deleted before export.
 *
 * Envelope keys (`formatVersion`, `lastEventSeq`, `entries`) are read/written explicitly via
 * [JsonObject] and each element is bound directly to [LearnEntity::class.java], avoiding R8
 * obfuscation or generic-type erasure issues on release builds.
 *
 * Supports both the current envelope JSON format (`{ formatVersion, lastEventSeq, entries }`) and
 * legacy JSON arrays (`[LearnEntity, ...]`).
 */
object LearnDictionaryBackupCodec {
    const val FORMAT_VERSION = 2
    private const val KEY_FORMAT_VERSION = "formatVersion"
    private const val KEY_LAST_EVENT_SEQ = "lastEventSeq"
    private const val KEY_ENTRIES = "entries"

    fun encode(
        entries: List<LearnEntity>,
        lastEventSeq: Long,
        gson: Gson = Gson(),
    ): String {
        val effectiveSeq = maxOf(
            lastEventSeq.coerceAtLeast(0L),
            entries.maxOfOrNull { it.lastUsedEventSeq }?.coerceAtLeast(0L) ?: 0L,
        )
        val entriesArray = JsonArray(entries.size)
        for (entry in entries) {
            entriesArray.add(gson.toJsonTree(entry, LearnEntity::class.java))
        }
        val root = JsonObject().apply {
            addProperty(KEY_FORMAT_VERSION, FORMAT_VERSION)
            addProperty(KEY_LAST_EVENT_SEQ, effectiveSeq)
            add(KEY_ENTRIES, entriesArray)
        }
        return gson.toJson(root)
    }

    fun decode(
        jsonString: String,
        gson: Gson = Gson(),
    ): LearnDictionaryBackupPayload {
        val trimmed = jsonString.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("Learning dictionary backup JSON is empty")
        }
        val root = JsonParser.parseString(trimmed)
        if (root.isJsonArray) {
            val legacyEntries = parseEntriesArray(root.asJsonArray, gson)
            val normalizedEntries = normalizeImportedEntries(legacyEntries)
            val inferredSeq = normalizedEntries.maxOfOrNull { it.lastUsedEventSeq } ?: 0L
            return LearnDictionaryBackupPayload(
                entries = normalizedEntries,
                lastEventSeq = inferredSeq,
            )
        }
        if (root.isJsonObject) {
            val obj = root.asJsonObject
            val versionElement = obj.get(KEY_FORMAT_VERSION)
                ?: throw IllegalArgumentException(
                    "Missing '$KEY_FORMAT_VERSION' in learning dictionary backup",
                )
            val formatVersion = parseStrictInt(versionElement, KEY_FORMAT_VERSION)
            if (formatVersion != FORMAT_VERSION) {
                throw IllegalArgumentException(
                    "Unsupported learning dictionary backup $KEY_FORMAT_VERSION: $formatVersion",
                )
            }
            val entriesElement = obj.get(KEY_ENTRIES)
                ?: throw IllegalArgumentException(
                    "Missing '$KEY_ENTRIES' in learning dictionary backup",
                )
            if (!entriesElement.isJsonArray) {
                throw IllegalArgumentException("'$KEY_ENTRIES' must be a JSON array")
            }
            val declaredSeq = obj.get(KEY_LAST_EVENT_SEQ)?.let { seqElement ->
                val parsed = parseStrictLong(seqElement, KEY_LAST_EVENT_SEQ)
                if (parsed < 0L) {
                    throw IllegalArgumentException("'$KEY_LAST_EVENT_SEQ' must be non-negative: $parsed")
                }
                parsed
            } ?: 0L
            val parsedEntries = parseEntriesArray(entriesElement.asJsonArray, gson)
            val normalizedEntries = normalizeImportedEntries(parsedEntries)
            val effectiveSeq = maxOf(
                declaredSeq,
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

    private fun parseEntriesArray(array: JsonArray, gson: Gson): List<LearnEntity> {
        val result = ArrayList<LearnEntity>(array.size())
        for (element in array) {
            if (!element.isJsonObject) {
                throw IllegalArgumentException("Learning dictionary entry must be a JSON object")
            }
            val obj = element.asJsonObject
            val inputElement = obj.get("input")
            val outElement = obj.get("out")
            if (
                inputElement == null || !inputElement.isJsonPrimitive || !inputElement.asJsonPrimitive.isString ||
                outElement == null || !outElement.isJsonPrimitive || !outElement.asJsonPrimitive.isString
            ) {
                throw IllegalArgumentException(
                    "Learning dictionary entry must contain string 'input' and 'out' fields",
                )
            }
            result.add(gson.fromJson(obj, LearnEntity::class.java))
        }
        return result
    }

    private fun parseStrictInt(element: JsonElement, fieldName: String): Int {
        val value = parseStrictLong(element, fieldName)
        if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) {
            throw IllegalArgumentException("'$fieldName' is out of Int range: $value")
        }
        return value.toInt()
    }

    private fun parseStrictLong(element: JsonElement, fieldName: String): Long {
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) {
            throw IllegalArgumentException("'$fieldName' must be a JSON number")
        }
        return try {
            element.asBigDecimal.longValueExact()
        } catch (e: ArithmeticException) {
            throw IllegalArgumentException("'$fieldName' must be an integer", e)
        } catch (e: NumberFormatException) {
            throw IllegalArgumentException("'$fieldName' must be a valid integer", e)
        }
    }
}

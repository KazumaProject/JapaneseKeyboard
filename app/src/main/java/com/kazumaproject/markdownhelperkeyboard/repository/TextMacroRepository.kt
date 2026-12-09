package com.kazumaproject.markdownhelperkeyboard.repository

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.kazumaproject.markdownhelperkeyboard.text_macro.TextMacroValidator
import com.kazumaproject.markdownhelperkeyboard.text_macro.database.TextMacro
import com.kazumaproject.markdownhelperkeyboard.text_macro.database.TextMacroDao
import com.kazumaproject.markdownhelperkeyboard.text_macro.database.TextMacroImportCounts
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

data class TextMacroBackupEntry(
    val name: String,
    val reading: String?,
    val body: String,
    val enabled: Boolean,
)

data class TextMacroBackup(
    val version: Int = VERSION,
    val macros: List<TextMacroBackupEntry>,
) {
    companion object {
        const val VERSION = 1
    }
}

data class TextMacroImportPlan(
    val entries: List<TextMacroBackupEntry>,
    val added: Int,
    val overwritten: Int,
)

class DuplicateTextMacroNameException(
    val macroName: String,
) : IllegalArgumentException("A macro with this name already exists")

@Singleton
class TextMacroRepository @Inject constructor(
    private val dao: TextMacroDao,
) {
    @Volatile
    private var enabledByReadingSnapshot: Map<String, List<TextMacro>>? = null
    private val snapshotRevision = AtomicLong(0L)
    private val snapshotStateLock = Any()
    private val snapshotMutex = Mutex()

    fun observeAll(): Flow<List<TextMacro>> = dao.observeAll()

    fun search(query: String): Flow<List<TextMacro>> = dao.search(escapeLike(query.trim()))

    suspend fun getById(id: Long): TextMacro? = dao.getById(id)

    suspend fun getAllEnabled(): List<TextMacro> = dao.getAllEnabled()

    fun getEnabledByReadingIfCached(reading: String, limit: Int = 8): List<TextMacro>? {
        if (limit <= 0) return emptyList()
        val snapshot = enabledByReadingSnapshot ?: return null
        return snapshot[reading]?.take(limit).orEmpty()
    }

    suspend fun warmEnabledByReadingSnapshot() {
        getEnabledByReadingSnapshot()
    }

    suspend fun getEnabledByReading(reading: String, limit: Int = 8): List<TextMacro> {
        if (limit <= 0) return emptyList()
        return getEnabledByReadingSnapshot()[reading]?.take(limit).orEmpty()
    }

    suspend fun getEnabledSelectionMacros(limit: Int = 8): List<TextMacro> =
        dao.getEnabledSelectionMacros(limit)

    suspend fun save(macro: TextMacro): Long {
        val normalized = normalizeAndValidate(macro)
        val sameName = dao.getByName(normalized.name)
        if (sameName != null && sameName.id != normalized.id) {
            throw DuplicateTextMacroNameException(normalized.name)
        }
        val id = if (normalized.id == 0L) {
            dao.insert(normalized)
        } else {
            dao.update(normalized)
            normalized.id
        }
        invalidateSnapshot()
        return id
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) {
        dao.setEnabled(id, enabled)
        invalidateSnapshot()
    }

    suspend fun deleteById(id: Long) {
        dao.deleteById(id)
        invalidateSnapshot()
    }

    suspend fun deleteAll() {
        dao.deleteAll()
        invalidateSnapshot()
    }

    suspend fun exportJson(): String {
        val backup = TextMacroBackup(
            macros = dao.getAll().map {
                TextMacroBackupEntry(
                    name = it.name,
                    reading = it.reading,
                    body = it.body,
                    enabled = it.enabled,
                )
            },
        )
        return Gson().toJson(backup)
    }

    suspend fun prepareImport(json: String): TextMacroImportPlan {
        val root = JsonParser.parseString(json)
        require(root.isJsonObject) { "Backup root must be an object" }
        val rootObject = root.asJsonObject
        require(rootObject.keySet() == setOf("version", "macros")) {
            "Backup must contain only version and macros"
        }
        val version = rootObject.get("version")
        require(
            version != null && version.isJsonPrimitive &&
                version.asJsonPrimitive.isNumber &&
                version.asInt == TextMacroBackup.VERSION
        ) {
            "Unsupported text macro backup version"
        }
        val macrosJson = rootObject.get("macros")
        require(macrosJson != null && macrosJson.isJsonArray) { "macros must be an array" }

        val entries = macrosJson.asJsonArray.mapIndexed { index, element ->
            require(element.isJsonObject) { "macros[$index] must be an object" }
            val item = element.asJsonObject
            require(item.keySet() == setOf("name", "reading", "body", "enabled")) {
                "macros[$index] has missing or unknown fields"
            }
            val name = item.requiredString("name", index)
            val reading = item.get("reading").let {
                when {
                    it == null || it.isJsonNull -> null
                    it.isJsonPrimitive && it.asJsonPrimitive.isString -> it.asString
                    else -> throw IllegalArgumentException("macros[$index].reading must be a string or null")
                }
            }
            val body = item.requiredString("body", index)
            val enabledElement = item.get("enabled")
            require(
                enabledElement != null && enabledElement.isJsonPrimitive &&
                    enabledElement.asJsonPrimitive.isBoolean
            ) { "macros[$index].enabled must be a boolean" }
            TextMacroValidator.validateDefinition(name, reading, body)
            TextMacroBackupEntry(name, reading?.takeIf(String::isNotBlank), body, enabledElement.asBoolean)
        }
        require(entries.map { it.name.lowercase(Locale.ROOT) }.distinct().size == entries.size) {
            "Backup contains duplicate macro names"
        }

        val existingNames = dao.getAll().map { it.name.lowercase(Locale.ROOT) }.toSet()
        val overwritten = entries.count { it.name.lowercase(Locale.ROOT) in existingNames }
        return TextMacroImportPlan(
            entries = entries,
            added = entries.size - overwritten,
            overwritten = overwritten,
        )
    }

    suspend fun applyImport(plan: TextMacroImportPlan): TextMacroImportCounts =
        dao.applyByName(plan.entries.map {
            TextMacro(
                name = it.name,
                reading = it.reading,
                body = it.body,
                enabled = it.enabled,
            )
        }).also { invalidateSnapshot() }

    private suspend fun getEnabledByReadingSnapshot(): Map<String, List<TextMacro>> {
        enabledByReadingSnapshot?.let { return it }
        snapshotMutex.withLock {
            enabledByReadingSnapshot?.let { return it }
            while (true) {
                val revisionBeforeRead = snapshotRevision.get()
                val loaded = HashMap<String, MutableList<TextMacro>>()
                for (macro in dao.getAllEnabled()) {
                    val reading = macro.reading ?: continue
                    loaded.getOrPut(reading) { ArrayList(2) }.add(macro)
                }
                val committed = synchronized(snapshotStateLock) {
                    if (snapshotRevision.get() == revisionBeforeRead) {
                        enabledByReadingSnapshot = loaded
                        true
                    } else {
                        false
                    }
                }
                if (committed) return loaded
            }
        }
    }

    private fun invalidateSnapshot() {
        synchronized(snapshotStateLock) {
            snapshotRevision.incrementAndGet()
            enabledByReadingSnapshot = null
        }
    }

    private fun normalizeAndValidate(macro: TextMacro): TextMacro {
        val name = macro.name.trim()
        val reading = macro.reading?.trim()?.takeIf(String::isNotEmpty)
        TextMacroValidator.validateDefinition(name, reading, macro.body)
        return macro.copy(name = name, reading = reading)
    }

    private fun escapeLike(query: String): String = query
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")
}

private fun com.google.gson.JsonObject.requiredString(name: String, index: Int): String {
    val value = get(name)
    require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString) {
        "macros[$index].$name must be a string"
    }
    return value.asString
}

package com.kazumaproject.markdownhelperkeyboard.setting_activity.release_notes

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.VisibleForTesting
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kazumaproject.markdownhelperkeyboard.R
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

enum class ReleaseNoteType {
    FEATURE,
    PERFORMANCE,
    IMPROVEMENT,
    FIX;

    companion object {
        fun fromRaw(raw: String?): ReleaseNoteType = when (raw?.trim()?.lowercase()) {
            "feature" -> FEATURE
            "performance" -> PERFORMANCE
            "improvement" -> IMPROVEMENT
            "fix" -> FIX
            else -> IMPROVEMENT
        }
    }
}

data class ReleaseNoteItem(
    val type: ReleaseNoteType,
    val text: String,
    val settingKey: String? = null,
)

data class ReleaseNoteEntry(
    val versionName: String,
    val versionCode: Int,
    val date: String,
    val headline: String,
    val summary: String,
    val items: List<ReleaseNoteItem>,
)

object ReleaseNotesRepository {

    const val MAX_DISPLAY_VERSIONS = 3

    private data class CachedEntries(
        val localeTag: String,
        val entries: List<ReleaseNoteEntry>,
    )

    @Volatile
    private var cache: CachedEntries? = null

    private fun localeKey(context: Context): String {
        val config: Configuration = context.resources.configuration
        return config.locales.toLanguageTags()
    }

    fun peekCached(context: Context): List<ReleaseNoteEntry>? {
        val key = localeKey(context)
        return cache?.takeIf { it.localeTag == key }?.entries
    }

    fun hasUnreadCached(context: Context, lastSeenVersionCode: Int): Boolean? {
        val entries = peekCached(context) ?: return null
        val latestEntry = entries.firstOrNull() ?: return false
        return latestEntry.versionCode > lastSeenVersionCode
    }

    fun load(context: Context): List<ReleaseNoteEntry> {
        val key = localeKey(context)
        cache?.takeIf { it.localeTag == key }?.let { return it.entries }
        val loaded = runCatching {
            context.resources.openRawResource(R.raw.release_notes).use { input ->
                InputStreamReader(input, StandardCharsets.UTF_8).use { reader ->
                    parse(reader.readText())
                }
            }
        }.getOrDefault(emptyList())
        cache = CachedEntries(localeTag = key, entries = loaded)
        return loaded
    }

    fun latest(context: Context): ReleaseNoteEntry? = load(context).firstOrNull()

    fun hasUnread(context: Context, lastSeenVersionCode: Int): Boolean {
        val latestEntry = latest(context) ?: return false
        return latestEntry.versionCode > lastSeenVersionCode
    }

    @VisibleForTesting
    fun clearCache() {
        cache = null
    }

    fun parse(json: String, maxVersions: Int = MAX_DISPLAY_VERSIONS): List<ReleaseNoteEntry> {
        if (json.isBlank() || maxVersions <= 0) return emptyList()
        val rootElement = runCatching { JsonParser.parseString(json) }.getOrNull() ?: return emptyList()
        if (!rootElement.isJsonArray) return emptyList()

        return rootElement.asJsonArray.mapNotNull { element ->
            parseEntry(element)
        }
            .sortedByDescending { it.versionCode }
            .distinctBy { it.versionCode }
            .take(maxVersions)
    }

    private fun parseEntry(element: JsonElement?): ReleaseNoteEntry? {
        if (element == null || !element.isJsonObject) return null
        val obj = element.asJsonObject
        val versionName = obj.optString("versionName")?.trim().orEmpty()
        val versionCode = obj.optPositiveInt("versionCode") ?: return null
        if (versionName.isEmpty()) return null

        val date = obj.optString("date")?.trim().orEmpty()
        val headline = obj.optString("headline")?.trim().orEmpty()
        val summary = obj.optString("summary")?.trim().orEmpty()
        val itemsElement = obj.get("items")
        val items = if (itemsElement != null && itemsElement.isJsonArray) {
            itemsElement.asJsonArray.mapNotNull { itemEl -> parseItem(itemEl) }
        } else {
            emptyList()
        }

        return ReleaseNoteEntry(
            versionName = versionName,
            versionCode = versionCode,
            date = date,
            headline = headline.ifEmpty { "v$versionName" },
            summary = summary.ifEmpty { items.firstOrNull()?.text.orEmpty() },
            items = items,
        )
    }

    private fun parseItem(element: JsonElement?): ReleaseNoteItem? {
        if (element == null || !element.isJsonObject) return null
        val itemObj = element.asJsonObject
        val text = itemObj.optString("text")?.trim().orEmpty()
        if (text.isEmpty()) return null
        val type = ReleaseNoteType.fromRaw(itemObj.optString("type"))
        val settingKey = itemObj.optString("settingKey")?.trim()?.takeIf { it.isNotEmpty() }
        return ReleaseNoteItem(type = type, text = text, settingKey = settingKey)
    }

    private fun JsonObject.optString(key: String): String? {
        val el = get(key) ?: return null
        if (!el.isJsonPrimitive) return null
        val primitive = el.asJsonPrimitive
        return if (primitive.isString) primitive.asString else null
    }

    private fun JsonObject.optPositiveInt(key: String): Int? {
        val el = get(key) ?: return null
        if (!el.isJsonPrimitive) return null
        val primitive = el.asJsonPrimitive
        if (!primitive.isNumber) return null
        val num = runCatching { primitive.asDouble }.getOrNull() ?: return null
        if (num % 1.0 != 0.0 || num <= 0.0 || num > Int.MAX_VALUE.toDouble()) return null
        return num.toInt()
    }
}

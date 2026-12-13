package com.kazumaproject.markdownhelperkeyboard.setting_activity.release_notes

import android.content.Context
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

    fun load(context: Context): List<ReleaseNoteEntry> = runCatching {
        context.resources.openRawResource(R.raw.release_notes).use { input ->
            InputStreamReader(input, StandardCharsets.UTF_8).use { reader ->
                parse(reader.readText())
            }
        }
    }.getOrDefault(emptyList())

    fun latest(context: Context): ReleaseNoteEntry? = load(context).firstOrNull()

    fun hasUnread(context: Context, lastSeenVersionCode: Int): Boolean {
        val latestEntry = latest(context) ?: return false
        return latestEntry.versionCode > lastSeenVersionCode
    }

    fun parse(json: String, maxVersions: Int = MAX_DISPLAY_VERSIONS): List<ReleaseNoteEntry> {
        if (json.isBlank() || maxVersions <= 0) return emptyList()
        return runCatching {
            val root = JsonParser.parseString(json).asJsonArray
            root.mapNotNull { element ->
                val obj = element.asJsonObject
                val versionName = obj.get("versionName")?.asString?.trim().orEmpty()
                val versionCode = obj.get("versionCode")?.asInt ?: 0
                if (versionName.isEmpty() || versionCode <= 0) return@mapNotNull null

                val date = obj.get("date")?.asString?.trim().orEmpty()
                val headline = obj.get("headline")?.asString?.trim().orEmpty()
                val summary = obj.get("summary")?.asString?.trim().orEmpty()
                val items = obj.getAsJsonArray("items")?.mapNotNull { itemEl ->
                    val itemObj = itemEl.asJsonObject
                    val text = itemObj.get("text")?.asString?.trim().orEmpty()
                    if (text.isEmpty()) return@mapNotNull null
                    val type = ReleaseNoteType.fromRaw(itemObj.get("type")?.asString)
                    val settingKey = itemObj.get("settingKey")?.takeIf { !it.isJsonNull }?.asString?.trim()
                        ?.takeIf { it.isNotEmpty() }
                    ReleaseNoteItem(type = type, text = text, settingKey = settingKey)
                }.orEmpty()

                ReleaseNoteEntry(
                    versionName = versionName,
                    versionCode = versionCode,
                    date = date,
                    headline = headline.ifEmpty { "v$versionName" },
                    summary = summary.ifEmpty { items.firstOrNull()?.text.orEmpty() },
                    items = items,
                )
            }.sortedByDescending { it.versionCode }
                .take(maxVersions)
        }.getOrDefault(emptyList())
    }
}

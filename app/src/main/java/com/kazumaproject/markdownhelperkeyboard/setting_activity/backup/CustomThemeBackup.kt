package com.kazumaproject.markdownhelperkeyboard.setting_activity.backup

import android.content.SharedPreferences
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import java.io.InputStream

internal class CustomThemeBackup(
    preferenceDefaults: List<Pair<String, Any>>,
    integerRanges: Map<String, IntRange>,
    stringValues: Map<String, Set<String>>,
    private val optionalKeys: Set<String> = emptySet(),
    private val extensionGroups: List<Map<String, Any>> = emptyList(),
) {
    private val baseFields = preferenceDefaults.toMap()
    private val integerRanges = integerRanges
    private val stringValues = stringValues
    private val gson = GsonBuilder()
        .setStrictness(Strictness.STRICT)
        .serializeNulls()
        .setPrettyPrinting()
        .create()

    // Each extension is optional as a whole. Importing an older file must leave
    // locally saved effects for themes missing from that file intact.
    private fun includedFields(savedKeys: Set<String>): Map<String, Any> = buildMap {
        putAll(baseFields)
        for (group in extensionGroups) {
            if (group.keys.any(savedKeys::contains)) putAll(group)
        }
    }

    fun export(preferences: SharedPreferences): String {
        val stored = preferences.all
        val theme = JsonObject()
        includedFields(stored.keys).forEach { (key, defaultValue) ->
            val value = stored[key]
            if (value == null && key in optionalKeys) return@forEach
            when (defaultValue) {
                is Boolean -> theme.addProperty(key, value as? Boolean)
                is Int -> {
                    val number = value as? Int
                    val range = integerRanges[key]
                    theme.addProperty(key, if (range == null) number else number?.coerceIn(range))
                }
                is String -> theme.addProperty(
                    key,
                    (value as? String)?.takeIf { it in stringValues.getValue(key) }
                )
            }
        }
        return gson.toJson(JsonObject().apply {
            addProperty("format", FORMAT)
            addProperty("version", VERSION)
            add("preferences", theme)
        })
    }

    fun restore(input: InputStream, preferences: SharedPreferences) {
        val buffer = ByteArray(MAX_JSON_BYTES + 1)
        var size = 0
        while (size < buffer.size) {
            val count = input.read(buffer, size, buffer.size - size)
            if (count == -1) break
            size += count
        }
        require(size <= MAX_JSON_BYTES) { "Theme backup exceeds $MAX_JSON_BYTES bytes" }
        val json = buffer.decodeToString(endIndex = size)
        val backup = requireNotNull(gson.fromJson(json, JsonObject::class.java))
        require(backup["format"] == JsonPrimitive(FORMAT))
        val version = backup["version"] as? JsonPrimitive
        require(version?.isNumber == true && version.asString.toIntOrNull() == VERSION)
        val theme = requireNotNull(backup["preferences"] as? JsonObject)
        val keys = theme.keySet()
        val included = includedFields(keys)
        require(keys.all { it in included })
        require(included.keys.all { it in keys || it in optionalKeys })

        // Validate all values before writing. Null restores the preference's normal fallback.
        val values = included.mapValues { (key, defaultValue) ->
            val value = theme[key]
            if (value == null || value.isJsonNull) return@mapValues null
            require(value is JsonPrimitive)
            when (defaultValue) {
                is Boolean -> {
                    require(value.isBoolean)
                    value.asBoolean
                }
                is Int -> {
                    require(value.isNumber)
                    val number = requireNotNull(value.asString.toIntOrNull())
                    require(integerRanges[key]?.contains(number) != false)
                    number
                }
                is String -> {
                    require(value.isString && value.asString in stringValues.getValue(key))
                    value.asString
                }
                else -> error("Unsupported theme preference type for $key")
            }
        }
        val editor = preferences.edit()
        values.forEach { (key, value) ->
            when (value) {
                null -> editor.remove(key)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is String -> editor.putString(key, value)
            }
        }
        editor.apply()
    }

    private companion object {
        const val FORMAT = "japanese-keyboard-custom-theme"
        const val VERSION = 1
        const val MAX_JSON_BYTES = 64 * 1024
    }
}

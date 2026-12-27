package com.kazumaproject.adaptive_keyboard.model

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets

/**
 * Versioned JSON codec for adaptive keyboard profiles with defensive validation.
 */
object AdaptiveProfileCodec {
    private val gson = Gson()
    private val profileListType = object : TypeToken<List<AdaptiveProfile>>() {}.type

    fun encodeProfile(profile: AdaptiveProfile): String = gson.toJson(profile.sanitized())

    fun decodeProfile(json: String): AdaptiveProfile? = runCatching {
        val parsed = gson.fromJson(json, AdaptiveProfile::class.java) ?: return null
        reconcileWithBase(parsed)
    }.getOrNull()

    fun encodeProfiles(profiles: List<AdaptiveProfile>): String =
        gson.toJson(profiles.map { it.sanitized() })

    fun decodeProfiles(json: String): List<AdaptiveProfile> {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) return emptyList()
        return runCatching {
            val element = JsonParser.parseString(trimmed)
            when {
                element.isJsonArray -> {
                    val raw: List<AdaptiveProfile> = gson.fromJson(element, profileListType) ?: emptyList()
                    raw.mapNotNull { runCatching { reconcileWithBase(it) }.getOrNull() }
                }
                element.isJsonObject -> {
                    decodeProfile(trimmed)?.let(::listOf) ?: emptyList()
                }
                else -> emptyList()
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Ensures every required base key exists and all geometry values are finite and clamped.
     */
    private fun reconcileWithBase(raw: AdaptiveProfile): AdaptiveProfile {
        val kind = raw.layoutKind
        val baseKeys = AdaptivePresets.createBaseKeys(kind)
        val byId = raw.keys.associateBy { it.id }
        val mergedKeys = baseKeys.map { base ->
            val saved = byId[base.id]
            if (saved == null) {
                base
            } else {
                saved.copy(
                    label = base.label,
                    role = base.role,
                    baseX = base.baseX,
                    baseY = base.baseY,
                    halfSegX = base.halfSegX,
                    halfSegY = base.halfSegY,
                    flickVectors = saved.flickVectors ?: base.flickVectors,
                ).sanitized()
            }
        }
        return raw.copy(
            schemaVersion = AdaptiveProfile.CURRENT_SCHEMA_VERSION,
            keys = mergedKeys,
            habitSummary = raw.habitSummary.sanitized(),
        ).sanitized()
    }
}

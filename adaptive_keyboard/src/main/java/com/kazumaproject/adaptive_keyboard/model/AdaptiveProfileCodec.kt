package com.kazumaproject.adaptive_keyboard.model

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets

/**
 * Versioned JSON codec for adaptive keyboard profiles with defensive validation.
 */
object AdaptiveProfileCodec {
    const val MAX_JSON_LENGTH = 256_000
    const val MAX_DECODED_PROFILES = 16

    private val gson = Gson()
    private val profileListType = object : TypeToken<List<AdaptiveProfile>>() {}.type

    fun encodeProfile(profile: AdaptiveProfile): String = gson.toJson(profile.sanitized())

    fun decodeProfile(json: String): AdaptiveProfile? = runCatching {
        if (json.length > MAX_JSON_LENGTH) return null
        val parsed = gson.fromJson(json, AdaptiveProfile::class.java) ?: return null
        reconcileWithBase(parsed)
    }.getOrNull()

    fun encodeProfiles(profiles: List<AdaptiveProfile>): String =
        gson.toJson(profiles.map { it.sanitized() })

    fun decodeProfiles(json: String): List<AdaptiveProfile> {
        val trimmed = json.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_JSON_LENGTH) return emptyList()
        return runCatching {
            val element = JsonParser.parseString(trimmed)
            when {
                element.isJsonArray -> {
                    val raw: List<AdaptiveProfile?> = gson.fromJson(element, profileListType) ?: emptyList()
                    raw.asSequence()
                        .filterNotNull()
                        .mapNotNull { runCatching { reconcileWithBase(it) }.getOrNull() }
                        .take(MAX_DECODED_PROFILES)
                        .toList()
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
     * Guards against null fields that Gson can inject into non-null Kotlin properties via reflection.
     */
    @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
    private fun reconcileWithBase(raw: AdaptiveProfile): AdaptiveProfile {
        val kind: AdaptiveLayoutKind = raw.layoutKind
            ?: throw IllegalArgumentException("Missing layoutKind")
        val baseKeys = AdaptivePresets.createBaseKeys(kind)
        val rawKeys: List<AdaptiveKeySpec> = raw.keys ?: emptyList()
        val byId = rawKeys.mapNotNull { spec ->
            if (spec == null || spec.id == null) null else spec.id to spec
        }.toMap()
        val mergedKeys = baseKeys.map { base ->
            val saved = byId[base.id]
            if (saved == null) {
                base
            } else {
                val safeFlickVecs = sanitizeReflectiveFlickVectors(saved.flickVectors, base.flickVectors)
                saved.copy(
                    id = base.id,
                    label = base.label,
                    role = base.role,
                    // A drag or swap sets a new reference position. Missing coordinates
                    // deserialize as zero, so only accept valid normalized anchors.
                    baseX = saved.baseX.takeIf { it in 0.03f..0.97f } ?: base.baseX,
                    baseY = saved.baseY.takeIf { it in 0.05f..0.95f } ?: base.baseY,
                    halfSegX = base.halfSegX,
                    halfSegY = base.halfSegY,
                    flickVectors = safeFlickVecs,
                ).sanitized()
            }
        }
        val rawSummary: AdaptiveHabitSummary = raw.habitSummary ?: AdaptiveHabitSummary()
        val safeSummary = rawSummary.copy(
            heatmapBins = rawSummary.heatmapBins ?: List(AdaptiveHabitSummary.HEATMAP_COLS * AdaptiveHabitSummary.HEATMAP_ROWS) { 0 },
        ).sanitized()
        val safeId = (raw.id ?: "").ifBlank { "custom_profile" }
        val safeName = (raw.name ?: "").ifBlank { "Custom" }
        val safeGrip = raw.gripTag ?: AdaptiveGripTag.CUSTOM
        return raw.copy(
            schemaVersion = AdaptiveProfile.CURRENT_SCHEMA_VERSION,
            id = safeId,
            name = safeName,
            layoutKind = kind,
            gripTag = safeGrip,
            keys = mergedKeys,
            habitSummary = safeSummary,
        ).sanitized()
    }

    @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
    private fun sanitizeReflectiveFlickVectors(
        saved: AdaptiveFlickVectors?,
        fallback: AdaptiveFlickVectors?,
    ): AdaptiveFlickVectors? {
        if (saved == null) return fallback
        val def = fallback ?: AdaptiveFlickVectors.defaultForAngle(0f)
        return AdaptiveFlickVectors(
            left = saved.left ?: def.left,
            top = saved.top ?: def.top,
            right = saved.right ?: def.right,
            bottom = saved.bottom ?: def.bottom,
        ).sanitized()
    }
}

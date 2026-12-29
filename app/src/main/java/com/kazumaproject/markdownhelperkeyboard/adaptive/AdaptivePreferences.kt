package com.kazumaproject.markdownhelperkeyboard.adaptive

import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceDataStore
import androidx.preference.PreferenceManager
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveGripTag
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfileCodec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSurfaceKey
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVisualStyle
import java.util.Locale
import java.util.UUID

/**
 * Per-layout persistence layer for Fit (12-Key) and Fit (QWERTY) settings and profiles.
 * Stores only compact geometric statistics (no typed text or dictionary history).
 */
class AdaptivePreferences(context: Context) {

    private val appContext = context.applicationContext
    private val contextLocaleLang: String? =
        context.resources.configuration.locales.takeIf { !it.isEmpty }?.get(0)?.language
    private val prefs = PreferenceManager.getDefaultSharedPreferences(appContext)
    // Keep a view's edits in its original namespace even if another screen switches methods.
    val isFitSumire: Boolean = prefs.getString(KEY_INPUT_METHOD, null) == "sumire"

    private val isJapanese: Boolean
        get() {
            val appLocales = runCatching { AppCompatDelegate.getApplicationLocales() }.getOrNull()
            if (appLocales != null && !appLocales.isEmpty) {
                return appLocales[0]?.language == "ja"
            }
            if (!contextLocaleLang.isNullOrBlank()) {
                return contextLocaleLang == "ja"
            }
            val resLang = appContext.resources.configuration.locales
                .takeIf { !it.isEmpty }?.get(0)?.language
            return (resLang ?: Locale.getDefault().language) == "ja"
        }

    private fun prefix(kind: AdaptiveLayoutKind): String = when (kind) {
        AdaptiveLayoutKind.TENKEY -> if (isFitSumire) "fit_sumire" else "fit_tenkey"
        AdaptiveLayoutKind.QWERTY -> "fit_qwerty"
    }

    fun swapOnDropEnabled(kind: AdaptiveLayoutKind): Boolean =
        prefs.getBoolean("${prefix(kind)}_swap_on_drop", true)

    fun setSwapOnDropEnabled(kind: AdaptiveLayoutKind, enabled: Boolean) {
        prefs.edit().putBoolean("${prefix(kind)}_swap_on_drop", enabled).apply()
    }

    /** Keep the XML keys stable for search and navigation while scoping persisted Fit controls. */
    internal fun tenkeyStorageKey(key: String): String =
        if (key == KEY_INPUT_METHOD) key else key.replaceFirst("fit_tenkey", prefix(AdaptiveLayoutKind.TENKEY))

    internal fun tenkeyPreferenceStore(): PreferenceDataStore = object : PreferenceDataStore() {
        override fun getString(key: String, defValue: String?): String? =
            prefs.getString(tenkeyStorageKey(key), defValue)

        override fun putString(key: String, value: String?) =
            prefs.edit().putString(tenkeyStorageKey(key), value).apply()

        override fun getBoolean(key: String, defValue: Boolean): Boolean =
            prefs.getBoolean(tenkeyStorageKey(key), defValue)

        override fun putBoolean(key: String, value: Boolean) =
            prefs.edit().putBoolean(tenkeyStorageKey(key), value).apply()

        override fun getInt(key: String, defValue: Int): Int =
            prefs.getInt(tenkeyStorageKey(key), defValue)

        override fun putInt(key: String, value: Int) =
            prefs.edit().putInt(tenkeyStorageKey(key), value).apply()
    }

    fun settings(kind: AdaptiveLayoutKind): AdaptiveSettings {
        val p = prefix(kind)
        val def = AdaptiveSettings.defaultFor(kind)
        return AdaptiveSettings(
            visualStyle = AdaptiveVisualStyle.fromPrefValue(
                prefs.getString("${p}_visual_style", def.visualStyle.prefValue),
                def.visualStyle,
            ),
            morphStrengthPercent = prefs.getInt("${p}_morph_strength", def.morphStrengthPercent),
            gutterDp = prefs.getInt("${p}_gutter_tenth_dp", (def.gutterDp * 10f).toInt()) / 10f,
            cornerRadiusDp = prefs.getInt("${p}_corner_radius_dp", def.cornerRadiusDp.toInt()).toFloat(),
            rotateLabels = prefs.getBoolean("${p}_rotate_labels", def.rotateLabels),
            separateBySurface = prefs.getBoolean("${p}_separate_by_surface", def.separateBySurface),
            skewFlickEnabled = prefs.getBoolean("${p}_skew_flick", def.skewFlickEnabled),
            nextCharBoostEnabled = prefs.getBoolean("${p}_next_char_boost", def.nextCharBoostEnabled),
            functionKeyGuardEnabled = prefs.getBoolean("${p}_function_key_guard", def.functionKeyGuardEnabled),
            showFlickGuide = prefs.getBoolean("${p}_show_flick_guide", def.showFlickGuide),
            qwertyDefaultRomaji = prefs.getBoolean("${p}_qwerty_default_romaji", def.qwertyDefaultRomaji),
        ).sanitized()
    }

    fun saveSettings(kind: AdaptiveLayoutKind, value: AdaptiveSettings) {
        val p = prefix(kind)
        val s = value.sanitized()
        prefs.edit()
            .putString("${p}_visual_style", s.visualStyle.prefValue)
            .putInt("${p}_morph_strength", s.morphStrengthPercent)
            .putInt("${p}_gutter_tenth_dp", (s.gutterDp * 10f).toInt())
            .putInt("${p}_corner_radius_dp", s.cornerRadiusDp.toInt())
            .putBoolean("${p}_rotate_labels", s.rotateLabels)
            .putBoolean("${p}_separate_by_surface", s.separateBySurface)
            .putBoolean("${p}_skew_flick", s.skewFlickEnabled)
            .putBoolean("${p}_next_char_boost", s.nextCharBoostEnabled)
            .putBoolean("${p}_function_key_guard", s.functionKeyGuardEnabled)
            .putBoolean("${p}_show_flick_guide", s.showFlickGuide)
            .putBoolean("${p}_qwerty_default_romaji", s.qwertyDefaultRomaji)
            .apply()
    }

    fun allProfiles(kind: AdaptiveLayoutKind): List<AdaptiveProfile> {
        val builtIns = AdaptivePresets.builtInProfiles(kind, isJapanese)
        val expectedIds = builtIns.first().keys.map { it.id }.toSet()
        val stored = storedOverrides(kind).filter { p ->
            p.layoutKind == kind && p.keys.map { it.id }.toSet() == expectedIds
        }
        val storedById = stored.associateBy { it.id }

        val mergedBuiltIns = builtIns.map { base ->
            // Refresh built-in display name from current locale while preserving learned geometry/stats.
            storedById[base.id]?.copy(
                name = base.name,
                builtIn = true,
                layoutKind = kind,
            )?.sanitized() ?: base
        }
        val builtInIds = builtIns.map { it.id }.toSet()
        val customs = stored.filter { it.id !in builtInIds && it.layoutKind == kind }
        return mergedBuiltIns + customs
    }

    fun activeProfile(kind: AdaptiveLayoutKind, surface: AdaptiveSurfaceKey): AdaptiveProfile {
        val all = allProfiles(kind)
        val settings = settings(kind)
        val resolvedSurface = if (settings.separateBySurface) surface else AdaptiveSurfaceKey.PORTRAIT
        val id = prefs.getString(activeKey(kind, resolvedSurface), null)
        return all.firstOrNull { it.id == id } ?: all.first()
    }

    fun setActiveProfileId(kind: AdaptiveLayoutKind, surface: AdaptiveSurfaceKey, profileId: String) {
        val resolvedSurface = if (settings(kind).separateBySurface) surface else AdaptiveSurfaceKey.PORTRAIT
        prefs.edit().putString(activeKey(kind, resolvedSurface), profileId).apply()
    }

    fun calibrationProfileId(kind: AdaptiveLayoutKind, surface: AdaptiveSurfaceKey): String {
        val legacy = "custom_calibrated_${kind.name.lowercase()}"
        if (!settings(kind).separateBySurface) return legacy

        // Older versions used one calibration ID. Reuse it for its current owner
        // without replacing a layout still selected on another surface.
        val active = prefs.getString(activeKey(kind, surface), null)
        val protectedIds = AdaptiveSurfaceKey.entries.filter { it != surface }
            .mapNotNull { prefs.getString(activeKey(kind, it), null) }
        val scoped = "${legacy}_${surface.name.lowercase()}"
        if (active == scoped && scoped !in protectedIds) return scoped
        if (legacy !in protectedIds && (active == legacy || surface == AdaptiveSurfaceKey.PORTRAIT)) {
            return legacy
        }
        var id = scoped
        var index = 2
        while (id in protectedIds) id = "${scoped}_${index++}"
        return id
    }

    fun canSaveCalibration(kind: AdaptiveLayoutKind, profileId: String): Boolean {
        val builtInIds = AdaptivePresets.builtInProfiles(kind, isJapanese).map { it.id }.toSet()
        return storedOverrides(kind).count { it.id !in builtInIds && it.id != profileId } < MAX_CUSTOM_PROFILES
    }

    fun saveProfile(profile: AdaptiveProfile) {
        val sanitized = profile.sanitized()
        val kind = sanitized.layoutKind
        val builtInIds = AdaptivePresets.builtInProfiles(kind, isJapanese).map { it.id }.toSet()
        val existing = storedOverrides(kind).filterNot { it.id == sanitized.id } + sanitized
        val builtInOverrides = existing.filter { it.id in builtInIds }
        val customOverrides = existing
            .filter { it.id !in builtInIds }
            .sortedByDescending { it.updatedAtEpochMs }
            .take(MAX_CUSTOM_PROFILES)
        prefs.edit().putString(profilesKey(kind), AdaptiveProfileCodec.encodeProfiles(builtInOverrides + customOverrides)).apply()
    }

    fun createCustomProfile(
        kind: AdaptiveLayoutKind,
        name: String,
        source: AdaptiveProfile? = null,
        gripTag: AdaptiveGripTag = source?.gripTag ?: AdaptiveGripTag.CUSTOM,
    ): AdaptiveProfile {
        val base = source ?: AdaptivePresets.builtInProfiles(kind, isJapanese).first()
        val created = base.copy(
            id = "custom_${UUID.randomUUID().toString().take(8)}",
            name = name.ifBlank { if (isJapanese) "マイ配置" else "My Layout" },
            layoutKind = kind,
            gripTag = gripTag,
            builtIn = false,
            updatedAtEpochMs = System.currentTimeMillis(),
        ).sanitized()
        saveProfile(created)
        return created
    }

    fun deleteProfile(kind: AdaptiveLayoutKind, profileId: String): Boolean {
        val target = allProfiles(kind).firstOrNull { it.id == profileId } ?: return false
        if (target.builtIn) return false
        val next = storedOverrides(kind).filterNot { it.id == profileId }
        prefs.edit().putString(profilesKey(kind), AdaptiveProfileCodec.encodeProfiles(next)).apply()
        return true
    }

    fun resetProfile(kind: AdaptiveLayoutKind, profileId: String): AdaptiveProfile {
        val builtIn = AdaptivePresets.builtInProfiles(kind, isJapanese).firstOrNull { it.id == profileId }
        if (builtIn != null) {
            val next = storedOverrides(kind).filterNot { it.id == profileId }
            prefs.edit().putString(profilesKey(kind), AdaptiveProfileCodec.encodeProfiles(next)).apply()
            return builtIn
        }
        val existing = allProfiles(kind).firstOrNull { it.id == profileId }
        val reset = AdaptivePresets.createPresetProfile(
            kind = kind,
            gripTag = existing?.gripTag ?: AdaptiveGripTag.STANDARD,
            id = profileId,
            name = existing?.name ?: if (isJapanese) "マイ配置" else "My Layout",
            builtIn = false,
        )
        saveProfile(reset)
        return reset
    }

    fun resetAllLearningData(kind: AdaptiveLayoutKind) {
        prefs.edit()
            .remove(profilesKey(kind))
            .remove(activeKey(kind, AdaptiveSurfaceKey.PORTRAIT))
            .remove(activeKey(kind, AdaptiveSurfaceKey.LANDSCAPE))
            .remove(activeKey(kind, AdaptiveSurfaceKey.FLOATING))
            .apply()
    }

    fun exportProfilesJson(kind: AdaptiveLayoutKind): String =
        AdaptiveProfileCodec.encodeProfiles(allProfiles(kind))

    fun importProfilesJson(kind: AdaptiveLayoutKind, json: String): Int {
        val builtInIds = AdaptivePresets.builtInProfiles(kind, isJapanese).map { it.id }.toSet()
        val decoded = AdaptiveProfileCodec.decodeProfiles(json)
            .filter { it.layoutKind == kind }
            .distinctBy { it.id }
        if (decoded.isEmpty()) return 0

        // Export includes the built-ins. Restore them in their own slots so that a
        // full backup still has room for all custom layouts and keeps active IDs.
        val now = System.currentTimeMillis()
        val imported = decoded.map {
            it.copy(builtIn = it.id in builtInIds, updatedAtEpochMs = now)
        }
        val merged = (imported + storedOverrides(kind)).distinctBy { it.id }
        // A restore must not evict unrelated local layouts, including the active one.
        if (merged.count { it.id !in builtInIds } > MAX_CUSTOM_PROFILES) {
            return IMPORT_CAPACITY_EXCEEDED
        }
        val jsonToSave = AdaptiveProfileCodec.encodeProfiles(merged)
        if (jsonToSave.length > AdaptiveProfileCodec.MAX_JSON_LENGTH) return 0
        prefs.edit().putString(profilesKey(kind), jsonToSave).apply()
        return imported.size
    }

    private fun storedOverrides(kind: AdaptiveLayoutKind): List<AdaptiveProfile> {
        val json = prefs.getString(profilesKey(kind), null) ?: return emptyList()
        return AdaptiveProfileCodec.decodeProfiles(json).filter { it.layoutKind == kind }
    }

    private fun profilesKey(kind: AdaptiveLayoutKind): String = "${prefix(kind)}_profiles_v1"

    private fun activeKey(kind: AdaptiveLayoutKind, surface: AdaptiveSurfaceKey): String =
        "${prefix(kind)}_active_${surface.name.lowercase()}"

    companion object {
        const val KEY_INPUT_METHOD = "fit_tenkey_input_method"
        const val MAX_CUSTOM_PROFILES = 12
        const val IMPORT_CAPACITY_EXCEEDED = -1

        fun currentOrientationSurface(context: Context): AdaptiveSurfaceKey =
            if (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                AdaptiveSurfaceKey.LANDSCAPE
            } else {
                AdaptiveSurfaceKey.PORTRAIT
            }
    }
}

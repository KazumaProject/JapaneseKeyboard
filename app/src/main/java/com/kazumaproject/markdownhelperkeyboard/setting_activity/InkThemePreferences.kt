package com.kazumaproject.markdownhelperkeyboard.setting_activity

import android.content.SharedPreferences
import androidx.core.content.edit
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.InkPalette
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.SkinFlowSettings

/** Keep each old skin ID and its flow keys intact. Only Custom needs new color storage. */
internal object InkThemePreferences {
    const val LAST_PRESET = "ink_last_preset"
    private const val BACKGROUND = "ink_custom_background"
    private const val KEY = "ink_custom_key"
    private const val SPECIAL = "ink_custom_special"
    private const val TEXT = "ink_custom_text"
    private const val OPACITY = "ink_custom_key_opacity"

    // Theme-only backups have an allowlist. Older exports omitted the whole ink section.
    private val presets get() = KeyboardSkinId.entries.filter { it.isInk }
    val backupFields: Map<String, Any> get() = buildMap {
        put(LAST_PRESET, KeyboardSkinId.INDIGO_INK.preferenceValue)
        put(SkinFlowSettings.INK_PRESET, KeyboardSkinId.INDIGO_INK.preferenceValue)
        listOf(BACKGROUND, KEY, SPECIAL, TEXT).forEach { put(it, 0) }
        put(OPACITY, 100)
        for (id in presets) {
            val prefix = SkinFlowSettings.prefix(id)
            put(prefix + "inside", true)
            put(prefix + "outside", true)
            put(prefix + "motion", 0)
            put(prefix + "strength", 1)
            put(prefix + "ink_color", 0)
        }
    }
    val backupRanges get() = buildMap {
        put(OPACITY, 0..100)
        for (id in presets) {
            put(SkinFlowSettings.prefix(id) + "motion", 0..2)
            put(SkinFlowSettings.prefix(id) + "strength", 0..2)
        }
    }
    val backupValues get() = mapOf(
        LAST_PRESET to presets.map { it.preferenceValue }.toSet(),
        SkinFlowSettings.INK_PRESET to presets.filterNot { it == KeyboardSkinId.INK_CUSTOM }
            .map { it.preferenceValue }.toSet(),
    )

    fun preset(prefs: SharedPreferences, selected: KeyboardSkinId): KeyboardSkinId {
        if (selected.isInk) return selected
        return KeyboardSkinId.fromPreference(prefs.getString(LAST_PRESET, null))
            .takeIf { it.isInk } ?: KeyboardSkinId.INDIGO_INK
    }

    fun readPalette(prefs: SharedPreferences): InkPalette {
        val default = InkPalette.fromPreset()
        return InkPalette(
            prefs.getInt(BACKGROUND, default.background),
            prefs.getInt(KEY, default.key),
            prefs.getInt(SPECIAL, default.specialKey),
            prefs.getInt(TEXT, default.text),
            prefs.getInt(OPACITY, default.keyOpacity).coerceIn(0, 100),
        )
    }

    fun restorePalette(prefs: SharedPreferences, startup: Boolean = false) {
        // Avoid initializing every registered skin during an unrelated keyboard startup.
        if (!startup || prefs.contains(BACKGROUND)) KeyboardSkinRegistry.setCustomInk(readPalette(prefs))
    }

    fun apply(prefs: SharedPreferences, settings: SkinFlowSettings, palette: InkPalette) {
        require(settings.id.isInk)
        prefs.edit {
            if (settings.id == KeyboardSkinId.INK_CUSTOM) {
                putInt(BACKGROUND, palette.background)
                putInt(KEY, palette.key)
                putInt(SPECIAL, palette.specialKey)
                putInt(TEXT, palette.text)
                putInt(OPACITY, palette.keyOpacity)
                KeyboardSkinRegistry.setCustomInk(palette)
            }
            settings.writeTo(this)
            putString(KeyboardSkinId.PREFERENCE_KEY, settings.id.preferenceValue)
        }
    }
}

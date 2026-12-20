package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.content.SharedPreferences
import androidx.core.content.edit
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.SkinKeyFeedback

internal data class SkinFlowSettings(
    val id: KeyboardSkinId,
    override val inside: Boolean = true,
    val outside: Boolean = !id.isKeyGesture,
    val motion: Int = defaultMotion(id),
    override val strength: Int = 1,
    val inkColor: Int? = null,
    // A custom keyboard keeps the multi-colour ink of the preset it was made from.
    val inkPreset: KeyboardSkinId = if (id == KeyboardSkinId.INK_CUSTOM) KeyboardSkinId.INDIGO_INK else id,
    val showMotifs: Boolean = true,
) : SkinKeyFeedback {
    val enabled get() = if (id.isInk) inside || outside else (id.hasFlow || id.isKeyGesture) && showMotifs

    fun save(prefs: SharedPreferences) = prefs.edit { writeTo(this) }

    fun writeTo(editor: SharedPreferences.Editor) {
        val key = prefix(id)
        with(editor) {
            if (id == KeyboardSkinId.INK_CUSTOM) putString(INK_PRESET, inkPreset.preferenceValue)
            putInt(key + "strength", strength)
            if (id.isKeyGesture) {
                // Keep the original gesture switch key for existing preferences and theme backups.
                putBoolean(key + "inside", showMotifs)
                return
            }
            if (id.isInk) {
                putBoolean(key + "inside", inside)
                putBoolean(key + "outside", outside)
            } else if (id.hasFlow) {
                putBoolean(key + "show_motifs", showMotifs)
                remove(key + "inside")
                remove(key + "outside")
            }
            putInt(key + "motion", motion)
            if (inkColor == null) remove(key + "ink_color") else putInt(key + "ink_color", inkColor)
        }
    }

    companion object {
        const val INK_PRESET = "skin_flow_ink_custom_preset"

        fun prefix(id: KeyboardSkinId) = "skin_flow_${id.preferenceValue}_"

        private fun defaultMotion(id: KeyboardSkinId) = when (id) {
            KeyboardSkinId.NIGHT_SAKURA -> 1
            KeyboardSkinId.JADE_INK -> 2
            else -> 0
        }

        fun read(prefs: SharedPreferences, id: KeyboardSkinId): SkinFlowSettings {
            val key = prefix(id)
            val colorKey = key + "ink_color"
            // Old motif settings only decide whether effects were completely off.
            val showMotifs = when {
                id.isKeyGesture -> prefs.getBoolean(key + "inside", true)
                id.isInk || !id.hasFlow -> true
                prefs.contains(key + "show_motifs") -> prefs.getBoolean(key + "show_motifs", true)
                else -> prefs.getBoolean(key + "inside", true) || prefs.getBoolean(key + "outside", true)
            }
            return SkinFlowSettings(
                id,
                !id.isInk || prefs.getBoolean(key + "inside", true),
                !id.isKeyGesture && (!id.isInk || prefs.getBoolean(key + "outside", true)),
                prefs.getInt(key + "motion", defaultMotion(id)).coerceIn(0, 2),
                prefs.getInt(key + "strength", 1).coerceIn(0, 2),
                if (prefs.contains(colorKey)) prefs.getInt(colorKey, 0) else null,
                if (id == KeyboardSkinId.INK_CUSTOM) {
                    KeyboardSkinId.fromPreference(prefs.getString(INK_PRESET, null))
                        .takeIf { it.isInk && it != KeyboardSkinId.INK_CUSTOM } ?: KeyboardSkinId.INDIGO_INK
                } else id,
                showMotifs = showMotifs,
            )
        }
    }
}

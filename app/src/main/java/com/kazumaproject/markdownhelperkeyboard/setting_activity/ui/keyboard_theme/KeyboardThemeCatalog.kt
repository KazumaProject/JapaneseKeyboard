package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_theme

import androidx.annotation.StringRes
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.markdownhelperkeyboard.R

/** Add a registered skin and its localized presentation here to extend the picker. */
data class KeyboardThemeOption(
    val id: KeyboardSkinId,
    @StringRes val titleRes: Int,
    @StringRes val descriptionRes: Int,
)

object KeyboardThemeCatalog {
    val options = listOf(
        KeyboardThemeOption(KeyboardSkinId.DEFAULT, R.string.keyboard_skin_default,
            R.string.keyboard_skin_default_description),
        KeyboardThemeOption(KeyboardSkinId.CUPERTINO_LIGHT, R.string.keyboard_skin_cupertino_light,
            R.string.keyboard_skin_light_description),
        KeyboardThemeOption(KeyboardSkinId.CUPERTINO_DARK, R.string.keyboard_skin_cupertino_dark,
            R.string.keyboard_skin_dark_description),
        KeyboardThemeOption(KeyboardSkinId.CUPERTINO_CLASSIC, R.string.keyboard_skin_cupertino_classic,
            R.string.keyboard_skin_classic_description),
        KeyboardThemeOption(KeyboardSkinId.FEVER, R.string.keyboard_skin_fever,
            R.string.keyboard_skin_fever_description),
        KeyboardThemeOption(KeyboardSkinId.SUMIRE_BLOOM, R.string.keyboard_skin_sumire_bloom,
            R.string.keyboard_skin_sumire_bloom_description),
        KeyboardThemeOption(KeyboardSkinId.FIREFLY_NIGHT, R.string.keyboard_skin_firefly_night,
            R.string.keyboard_skin_firefly_night_description),
        KeyboardThemeOption(KeyboardSkinId.RAMUNE_GUMMY, R.string.keyboard_skin_ramune_gummy,
            R.string.keyboard_skin_ramune_gummy_description),
        KeyboardThemeOption(KeyboardSkinId.INDIGO_INK, R.string.keyboard_skin_ink,
            R.string.keyboard_skin_ink_description),
        KeyboardThemeOption(KeyboardSkinId.ISSEN, R.string.keyboard_skin_issen,
            R.string.keyboard_skin_issen_description),
        KeyboardThemeOption(KeyboardSkinId.HIKIAME, R.string.keyboard_skin_hikiame,
            R.string.keyboard_skin_hikiame_description),
    )

    /** The stored skin IDs double as presets, including for installs predating the Ink card. */
    fun find(id: KeyboardSkinId): KeyboardThemeOption =
        options.first { it.id == id || (it.id.isInk && id.isInk) }
}

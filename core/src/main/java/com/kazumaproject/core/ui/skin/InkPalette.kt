package com.kazumaproject.core.ui.skin

import com.kazumaproject.core.domain.skin.KeyboardSkinId

/** Editable colors shared by the ink settings preview and the active keyboard. */
data class InkPalette(
    val background: Int,
    val key: Int,
    val specialKey: Int,
    val text: Int,
    val keyOpacity: Int,
) {
    internal fun toSkinPalette() = SkinPalette(
        background = background,
        key = key,
        specialKey = specialKey,
        spaceKey = specialKey,
        text = text,
        pressed = specialKey,
        // Reverse the key and label colors for the selected cell of a standard popup.
        selection = text,
        selectionText = key,
        keyAlpha = (keyOpacity.coerceIn(0, 100) * 255 + 50) / 100,
    )

    companion object {
        fun fromPreset(id: KeyboardSkinId = KeyboardSkinId.INDIGO_INK): InkPalette {
            val preset = id.takeIf { it.isInk && it != KeyboardSkinId.INK_CUSTOM }
                ?: KeyboardSkinId.INDIGO_INK
            val palette = requireNotNull(KeyboardSkinRegistry.find(preset)).palette
            return InkPalette(palette.background, palette.key, palette.specialKey, palette.text, 100)
        }
    }
}

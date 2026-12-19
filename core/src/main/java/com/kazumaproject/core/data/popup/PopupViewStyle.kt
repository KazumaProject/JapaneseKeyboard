package com.kazumaproject.core.data.popup

import com.kazumaproject.core.domain.skin.KeyboardSkinId

data class PopupViewStyle @JvmOverloads constructor(
    val sizeScalePercent: Int,
    val textSizeSp: Float,
    val backgroundColor: Int? = null,
    val textColor: Int? = null,
    val skinId: KeyboardSkinId = KeyboardSkinId.DEFAULT,
    val selectionColor: Int? = null,
    val selectionTextColor: Int? = null
) {
    fun clamped() = copy(
        sizeScalePercent = sizeScalePercent.coerceIn(50, 200),
        textSizeSp = textSizeSp.coerceIn(8f, 48f),
        skinId = skinId.popupSkinId
    )
}

data class QwertyPopupViewStyleSet(
    val keyPreview: PopupViewStyle,
    val variation: PopupViewStyle
)

data class FlickPopupViewStyleSet(
    val directional: PopupViewStyle,
    val cross: PopupViewStyle,
    val standard: PopupViewStyle,
    val tfbi: PopupViewStyle
)

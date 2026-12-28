package com.kazumaproject.adaptive_keyboard.render

import android.content.Context
import android.graphics.drawable.Drawable
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.core.R
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TwoStateNumberReturnTarget
import com.kazumaproject.core.ui.input_mode_witch.TenKeySpecialKeyLabelScales

/** Current key presentation supplied by the same preferences as TenKey and QWERTY. */
data class AdaptiveKeyAppearance(
    val inputMode: InputMode = InputMode.ModeJapanese,
    val useThreeStateKeyboard: Boolean = true,
    val showImeSwitchIcon: Boolean = true,
    val numberReturnTarget: TwoStateNumberReturnTarget = TwoStateNumberReturnTarget.Japanese,
    val tenKeyScales: TenKeySpecialKeyLabelScales = TenKeySpecialKeyLabelScales(),
    val numberSymbolKeyGapDp: Int = 4,
    val keyTextSizeSp: Float? = null,
    val showFlickGuide: Boolean = false,
    val guideTextSizeSp: Float? = null,
    val smallKeyTextSizeSp: Float? = null,
    val specialKeyTextSizeSp: Float = 12f,
    val specialIconSizeDp: Float = 18f,
    val editorEnterDrawable: Drawable? = null,
    val tenKeyWidthPercent: Int = 100,
    val tenKeyHeightPercent: Int = 100,
    val qwertyHorizontalGapDp: Float = 2f,
    val qwertyVerticalMarginDp: Float = 5f,
    val qwertySideMarginDp: Float = 4f,
) {
    /** The two-state number and symbol buttons share a single editable profile anchor. */
    internal fun previewKeys(profile: AdaptiveProfile): List<AdaptiveKeySpec> =
        if (profile.layoutKind == AdaptiveLayoutKind.TENKEY) {
            AdaptivePresets.tenkeyLayout(profile.keys, useThreeStateKeyboard)
        } else profile.keys

    fun previewLabel(context: Context, kind: AdaptiveLayoutKind, key: AdaptiveKeySpec): String =
        when {
            key.id == AdaptivePresets.KEY_ID_DAKUTEN && showImeSwitchIcon -> "🌐"
            kind == AdaptiveLayoutKind.TENKEY && key.id == AdaptivePresets.KEY_ID_MODE && !useThreeStateKeyboard -> "あa"
            kind == AdaptiveLayoutKind.TENKEY && key.id == AdaptivePresets.KEY_ID_SYM -> "§"
            kind != AdaptiveLayoutKind.QWERTY -> key.label
            key.id == AdaptivePresets.KEY_ID_MODE -> "あa"
            key.id == AdaptivePresets.KEY_ID_ENTER -> context.getString(R.string.return_japanese)
            key.id == AdaptivePresets.KEY_ID_SYM -> context.getString(R.string.string_123)
            else -> key.label
        }
}

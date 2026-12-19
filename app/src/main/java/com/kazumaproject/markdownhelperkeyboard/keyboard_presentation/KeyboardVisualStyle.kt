package com.kazumaproject.markdownhelperkeyboard.keyboard_presentation

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.view.View
import com.google.android.material.color.DynamicColors
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.tenkey.TenKey
import com.kazumaproject.gojuon_keyboard.GojuonKeyboardView
import com.kazumaproject.qwerty_keyboard.ui.QWERTYKeyboardView
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView

/** Keep the standard popup geometry. Explicit popup colours take precedence over the key palette. */
internal fun KeyboardSkinId.standardPopupStyle(scale: Int, size: Float): PopupViewStyle? {
    if (popupSkinId == this) return null
    if (AppPreference.key_popup_use_custom_color) {
        return PopupViewStyle(scale, size, AppPreference.key_popup_background_color, AppPreference.key_popup_text_color)
    }
    val palette = KeyboardSkinRegistry.find(this)?.palette ?: return null
    return PopupViewStyle(scale, size, palette.key, palette.text,
        selectionColor = palette.selection, selectionTextColor = palette.selectionText)
}

/** The same immutable theme parameters are used for IME surfaces and settings previews. */
internal data class KeyboardVisualStyle(
    val skin: KeyboardSkinId,
    val mode: String,
    val night: Int,
    val dynamic: Boolean,
    val background: Int,
    val key: Int,
    val special: Int,
    val text: Int,
    val specialText: Int,
    val glass: Boolean,
    val border: Boolean,
    val borderColor: Int,
    val keyAlpha: Int,
    val borderWidth: Int,
    val qwertyGuideText: Int? = null,
    val standardPopupStyle: PopupViewStyle? = null,
    val skinKeyAlpha: Int = 255,
) {
    fun apply(view: View) {
        // The illustrated background spans the keyboard and candidate strip in the parent.
        val keyAreaBackground = if (KeyboardSkinRegistry.find(skin)?.drawsKeyboardBackdrop == true) {
            Color.TRANSPARENT
        } else background
        when (view) {
            is TenKey -> view.applyKeyboardTheme(
                skinId = skin, themeMode = mode, currentNightMode = night,
                isDynamicColorEnabled = dynamic, customBgColor = keyAreaBackground,
                customKeyColor = key, customSpecialKeyColor = special,
                customKeyTextColor = text, customSpecialKeyTextColor = specialText,
                liquidGlassEnable = glass, customBorderEnable = border,
                customBorderColor = borderColor, liquidGlassKeyAlphaEnable = keyAlpha,
                borderWidth = borderWidth
            )
            is GojuonKeyboardView -> view.applyKeyboardTheme(
                skinId = skin, themeMode = mode, currentNightMode = night,
                isDynamicColorEnabled = dynamic, customBgColor = keyAreaBackground,
                customKeyColor = key, customSpecialKeyColor = special,
                customKeyTextColor = text, customSpecialKeyTextColor = specialText,
                liquidGlassEnable = glass, customBorderEnable = border,
                customBorderColor = borderColor, liquidGlassKeyAlphaEnable = keyAlpha,
                borderWidth = borderWidth
            ).also { view.setPopupColors(standardPopupStyle) }
            is QWERTYKeyboardView -> {
                view.applyKeyboardTheme(
                    skinId = skin, themeMode = mode, currentNightMode = night,
                    isDynamicColorEnabled = dynamic, customBgColor = keyAreaBackground,
                    customKeyColor = key, customSpecialKeyColor = special,
                    customKeyTextColor = text, customSpecialKeyTextColor = specialText,
                    liquidGlassEnable = glass, customBorderEnable = border,
                    customBorderColor = borderColor, liquidGlassKeyAlphaEnable = keyAlpha,
                    borderWidth = borderWidth
                )
                view.setGuideTextColor(qwertyGuideText)
            }
            is FlickKeyboardView -> view.applyKeyboardTheme(
                skinId = skin, themeMode = mode, currentNightMode = night,
                isDynamicColorEnabled = dynamic, customBgColor = background,
                customKeyColor = key, customSpecialKeyColor = special,
                customKeyTextColor = text, customSpecialKeyTextColor = specialText,
                liquidGlassEnable = glass, customBorderEnable = border,
                customBorderColor = borderColor,
                // Flick caches its render configuration. Include opacity even when only the
                // skin drawable paints it. Other layouts apply the glass alpha directly.
                liquidGlassKeyAlphaEnable = if (skin == KeyboardSkinId.INK_CUSTOM) skinKeyAlpha else keyAlpha,
                borderWidth = borderWidth
            )
        }
    }

    companion object {
        fun read(context: Context, skin: KeyboardSkinId = AppPreference.keyboardSkin): KeyboardVisualStyle {
            val palette = KeyboardSkinRegistry.find(skin)?.palette
            val mode = if (palette != null) "custom" else AppPreference.theme_mode
            val qwertyGuideText = when {
                palette != null -> palette.text
                mode == "custom" -> AppPreference.getCustomThemeQwertySymbolKeymapTextColor(
                    AppPreference.custom_theme_key_text_color
                )
                else -> null
            }
            return KeyboardVisualStyle(
                skin, mode,
                context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK,
                DynamicColors.isDynamicColorAvailable(),
                palette?.background ?: AppPreference.custom_theme_bg_color, palette?.key ?: AppPreference.custom_theme_key_color,
                palette?.specialKey ?: AppPreference.custom_theme_special_key_color, palette?.text ?: AppPreference.custom_theme_key_text_color,
                palette?.specialText ?: AppPreference.custom_theme_special_key_text_color, palette == null && AppPreference.liquid_glass_preference,
                palette == null && AppPreference.custom_theme_border_enable == true,
                AppPreference.custom_theme_border_color ?: Color.BLACK,
                if (palette != null) 255 else AppPreference.liquid_glass_key_alpha, AppPreference.custom_theme_border_width,
                qwertyGuideText, skin.standardPopupStyle(100, 28f), palette?.keyAlpha ?: 255,
            )
        }
    }
}

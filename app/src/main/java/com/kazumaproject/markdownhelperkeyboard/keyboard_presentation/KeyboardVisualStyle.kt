package com.kazumaproject.markdownhelperkeyboard.keyboard_presentation

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.annotation.DrawableRes
import androidx.core.graphics.ColorUtils
import com.google.android.material.R as MaterialR
import com.google.android.material.color.DynamicColors
import com.kazumaproject.adaptive_keyboard.geometry.FieldRenderPalette
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.render.AdaptiveRenderTheme
import com.kazumaproject.adaptive_keyboard.render.AdaptiveSkinBridge
import com.kazumaproject.adaptive_keyboard.view.BaseAdaptiveKeyboardView
import com.kazumaproject.core.R as CoreR
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.domain.extensions.getThemeColorOrFallback
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.tenkey.TenKey
import com.kazumaproject.gojuon_keyboard.GojuonKeyboardView
import com.kazumaproject.qwerty_keyboard.ui.QWERTYKeyboardView
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView

private fun customPopupColors(scale: Int, size: Float): PopupViewStyle? =
    if (AppPreference.key_popup_use_custom_color) {
        PopupViewStyle(scale, size, AppPreference.key_popup_background_color, AppPreference.key_popup_text_color)
    } else null

/** Keep the standard popup geometry. Explicit popup colours take precedence over the key palette. */
internal fun KeyboardSkinId.standardPopupStyle(scale: Int, size: Float): PopupViewStyle? {
    if (popupSkinId == this) return null
    customPopupColors(scale, size)?.let { return it }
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
            is BaseAdaptiveKeyboardView -> {
                // The IME and preview share the container's backdrop, including glass and illustrations.
                val theme = adaptiveTheme(view.context, view.layoutKind)
                view.applyTheme(theme.copy(fieldPalette = theme.fieldPalette.copy(backgroundArgb = Color.TRANSPARENT)))
            }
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

    fun adaptiveTheme(context: Context, kind: AdaptiveLayoutKind): AdaptiveRenderTheme {
        val theme = if (KeyboardSkinRegistry.find(skin) != null) {
            AdaptiveSkinBridge.resolve(context, skin, kind)
        } else {
            adaptiveKeyTheme(context, kind)
        }
        val popup = if (skin == KeyboardSkinId.DEFAULT) customPopupColors(100, 28f) else standardPopupStyle
        if (popup == null) return theme
        // TenKey displays the active selection, QWERTY displays the key preview.
        val active = kind == AdaptiveLayoutKind.TENKEY
        return theme.copy(
            popupBgColor = popup.selectionColor?.takeIf { active } ?: popup.backgroundColor ?: theme.popupBgColor,
            popupTextColor = popup.selectionTextColor?.takeIf { active } ?: popup.textColor ?: theme.popupTextColor,
        )
    }

    private fun adaptiveKeyTheme(context: Context, kind: AdaptiveLayoutKind): AdaptiveRenderTheme {
        val custom = mode == "custom"
        val dark = night == Configuration.UI_MODE_NIGHT_YES
        val tenKey = kind == AdaptiveLayoutKind.TENKEY
        val normal = if (custom) customKeyColors(key) else context.keyColors(
            if (dark) CoreR.drawable.ten_keys_center_bg_material else CoreR.drawable.ten_keys_center_bg_material_light
        )
        val side = if (custom) customKeyColors(special) else context.keyColors(
            if (dark) CoreR.drawable.ten_keys_side_bg_material else CoreR.drawable.ten_keys_side_bg_material_light
        )
        val normalText = if (custom) text else context.getColor(CoreR.color.keyboard_icon_color)
        val sideText = if (custom) specialText else normalText
        val backgroundColor = when {
            custom -> background
            dynamic -> context.getThemeColorOrFallback(
                MaterialR.attr.colorSurfaceContainer, context.getColor(CoreR.color.keyboard_bg)
            )
            else -> context.getColor(CoreR.color.keyboard_bg)
        }
        val accent = context.getThemeColorOrFallback(androidx.appcompat.R.attr.colorPrimary, sideText)
        val popupBackground = when {
            custom && tenKey -> scaleBrightness(special, 1.2f)
            custom || dynamic -> side.idle
            else -> context.getColor(CoreR.color.popup_bg_active)
        }
        val popupStroke = context.getColor(CoreR.color.popup_bg_stroke)
        return AdaptiveRenderTheme(
            fieldPalette = FieldRenderPalette(
                backgroundArgb = backgroundColor,
                keyArgb = withKeyAlpha(normal.idle),
                specialKeyArgb = withKeyAlpha(side.idle),
                actionKeyArgb = withKeyAlpha(side.idle),
                spaceKeyArgb = withKeyAlpha(if (tenKey) side.idle else normal.idle),
                pressedKeyArgb = withKeyAlpha(normal.pressed),
                pressedSpecialKeyArgb = withKeyAlpha(side.pressed),
                selectedKeyArgb = accent,
                borderArgb = if (custom && border) withKeyAlpha(borderColor) else context.getColor(CoreR.color.keyboard_boarder_color),
                borderWidthPx = when {
                    !custom -> null
                    border -> borderWidth.toFloat()
                    else -> 0f
                },
            ),
            textColor = normalText,
            subTextColor = if (tenKey) normalText else qwertyGuideText ?: normalText,
            specialTextColor = sideText,
            actionTextColor = sideText,
            spaceTextColor = if (tenKey) sideText else normalText,
            selectedTextColor = context.getThemeColorOrFallback(MaterialR.attr.colorOnPrimary, Color.WHITE),
            accentColor = accent,
            popupBgColor = popupBackground,
            popupTextColor = if (tenKey && !dynamic && !custom) Color.WHITE else sideText,
            popupBorderColor = when {
                !dynamic || custom -> popupStroke
                !tenKey -> Color.TRANSPARENT
                dark -> normal.idle
                else -> context.getThemeColorOrFallback(MaterialR.attr.colorOutline, popupStroke)
            },
            dotGridColor = ColorUtils.setAlphaComponent(normalText, 64),
            useModeLabelColors = custom,
            modeIdleLabelColor = sideText.takeIf { custom },
        )
    }

    private data class KeyColors(val idle: Int, val pressed: Int)

    /** Read the same enabled and pressed selector states as TenKey and QWERTY. */
    private fun Context.keyColors(@DrawableRes selector: Int): KeyColors {
        val drawable = getDrawable(selector)?.mutate()
        fun color(vararg state: Int): Int {
            drawable?.state = state
            return (drawable?.current as? GradientDrawable)?.color?.defaultColor
                ?: getColor(CoreR.color.keyboard_key_bg)
        }
        return KeyColors(
            color(android.R.attr.state_enabled),
            color(android.R.attr.state_enabled, android.R.attr.state_pressed),
        )
    }

    private fun withKeyAlpha(color: Int): Int = if (!glass) color else
        ColorUtils.setAlphaComponent(color, (Color.alpha(color) * keyAlpha.coerceIn(0, 255) + 127) / 255)

    // Bordered keys use a solid fill for both states. The raised custom keys darken on press.
    private fun customKeyColors(color: Int) = KeyColors(color, if (border) color else scaleBrightness(color, 0.95f))

    private fun scaleBrightness(color: Int, factor: Float) = Color.argb(
        Color.alpha(color),
        (Color.red(color) * factor).toInt().coerceAtMost(255),
        (Color.green(color) * factor).toInt().coerceAtMost(255),
        (Color.blue(color) * factor).toInt().coerceAtMost(255),
    )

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

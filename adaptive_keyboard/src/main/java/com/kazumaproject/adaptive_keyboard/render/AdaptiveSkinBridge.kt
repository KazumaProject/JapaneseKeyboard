package com.kazumaproject.adaptive_keyboard.render

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import androidx.core.graphics.ColorUtils
import com.kazumaproject.adaptive_keyboard.geometry.FieldRenderPalette
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry

data class AdaptiveRenderTheme(
    val fieldPalette: FieldRenderPalette,
    val textColor: Int,
    val subTextColor: Int,
    val specialTextColor: Int,
    val actionTextColor: Int,
    val selectedTextColor: Int,
    val accentColor: Int,
    val popupBgColor: Int,
    val popupBorderColor: Int,
    val dotGridColor: Int,
    val typeface: Typeface = Typeface.DEFAULT_BOLD,
    val iconFont: KeyboardFontSnapshot = KeyboardFontApplicator.processSnapshot,
    val useModeLabelColors: Boolean = false,
)

/**
 * Maps the host IME's active skin, custom color overrides, dark/light mode, and custom font
 * into a unified [AdaptiveRenderTheme].
 */
object AdaptiveSkinBridge {

    fun resolve(
        context: Context,
        skinId: KeyboardSkinId = KeyboardSkinId.DEFAULT,
        customColorsEnabled: Boolean = false,
        customBackgroundColor: Int? = null,
        customKeyColor: Int? = null,
        customSpecialKeyColor: Int? = null,
        customTextColor: Int? = null,
        fontSnapshot: KeyboardFontSnapshot? = null,
    ): AdaptiveRenderTheme {
        val isNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val typeface = fontSnapshot?.typeface ?: Typeface.DEFAULT_BOLD

        val skin = KeyboardSkinRegistry.find(skinId)
        if (skin != null && !customColorsEnabled) {
            val p = skin.palette
            val keyCol = applyAlpha(p.key, p.keyAlpha)
            val specialCol = applyAlpha(p.specialKey, p.keyAlpha)
            val border = blendColor(p.background, p.text, 0.16f)
            return AdaptiveRenderTheme(
                fieldPalette = FieldRenderPalette(
                    backgroundArgb = p.background,
                    keyArgb = keyCol,
                    specialKeyArgb = specialCol,
                    actionKeyArgb = p.actionKey,
                    pressedKeyArgb = p.pressed,
                    selectedKeyArgb = p.selection,
                    borderArgb = border,
                ),
                textColor = p.text,
                subTextColor = ColorUtils.setAlphaComponent(p.text, 165),
                specialTextColor = p.specialText,
                actionTextColor = p.actionText,
                selectedTextColor = p.selectionText,
                accentColor = p.selection,
                popupBgColor = p.key,
                popupBorderColor = p.selection,
                dotGridColor = ColorUtils.setAlphaComponent(p.text, 64),
                typeface = typeface,
                iconFont = fontSnapshot ?: KeyboardFontApplicator.processSnapshot,
                useModeLabelColors = true,
            )
        }

        val bg = if (customColorsEnabled && customBackgroundColor != null) customBackgroundColor
        else if (isNight) 0xFF181B1F.toInt() else 0xFFE0E5EC.toInt()

        val key = if (customColorsEnabled && customKeyColor != null) customKeyColor
        else if (isNight) 0xFF2D3136.toInt() else 0xFFF7F8FB.toInt()

        val special = if (customColorsEnabled && customSpecialKeyColor != null) customSpecialKeyColor
        else if (isNight) 0xFF23272C.toInt() else 0xFFD7DFEA.toInt()

        val text = if (customColorsEnabled && customTextColor != null) customTextColor
        else if (isNight) 0xFFE4E8EE.toInt() else 0xFF243743.toInt()

        val accent = if (isNight) 0xFF60A5FA.toInt() else 0xFF2563EB.toInt()
        val action = if (isNight) 0xFF3E6F9E.toInt() else 0xFFC9E7FD.toInt()
        val actionText = if (isNight) Color.WHITE else 0xFF14344D.toInt()
        val pressed = blendColor(key, accent, 0.28f)
        val border = blendColor(bg, text, 0.18f)

        return AdaptiveRenderTheme(
            fieldPalette = FieldRenderPalette(
                backgroundArgb = bg,
                keyArgb = key,
                specialKeyArgb = special,
                actionKeyArgb = action,
                pressedKeyArgb = pressed,
                selectedKeyArgb = accent,
                borderArgb = border,
            ),
            textColor = text,
            subTextColor = ColorUtils.setAlphaComponent(text, 160),
            specialTextColor = text,
            actionTextColor = actionText,
            selectedTextColor = Color.WHITE,
            accentColor = accent,
            popupBgColor = key,
            popupBorderColor = accent,
            dotGridColor = ColorUtils.setAlphaComponent(text, 66),
            typeface = typeface,
            iconFont = fontSnapshot ?: KeyboardFontApplicator.processSnapshot,
            useModeLabelColors = customColorsEnabled,
        )
    }

    private fun applyAlpha(color: Int, alpha: Int): Int {
        val a = alpha.coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (a shl 24)
    }

    private fun blendColor(from: Int, to: Int, ratio: Float): Int =
        ColorUtils.blendARGB(from, to, ratio.coerceIn(0f, 1f))
}

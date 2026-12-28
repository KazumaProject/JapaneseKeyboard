package com.kazumaproject.symbol_keyboard

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils

data class ClipboardUiColors(
    @param:ColorInt val headerBackground: Int,
    @param:ColorInt val headerDivider: Int,
    @param:ColorInt val cardBackground: Int,
    @param:ColorInt val cardBorder: Int,
    @param:ColorInt val pinnedCardBackground: Int,
    @param:ColorInt val pinnedCardBorder: Int,
    @param:ColorInt val selectedCardBackground: Int,
    @param:ColorInt val selectedCardBorder: Int,
    @param:ColorInt val textPrimary: Int,
    @param:ColorInt val textSecondary: Int,
    @param:ColorInt val iconPrimary: Int,
    @param:ColorInt val iconMuted: Int,
    @param:ColorInt val accent: Int,
    @param:ColorInt val onAccent: Int,
    @param:ColorInt val accentSoft: Int,
    @param:ColorInt val accentSoftInk: Int,
    @param:ColorInt val chipBackground: Int,
    @param:ColorInt val chipText: Int,
    @param:ColorInt val keySurface: Int,
    @param:ColorInt val popoverBackground: Int,
    @param:ColorInt val popoverBorder: Int,
    @param:ColorInt val dangerBackground: Int,
    @param:ColorInt val dangerText: Int,
    @param:ColorInt val switchTrackOff: Int,
    @param:ColorInt val switchThumbOff: Int,
    @param:ColorInt val rippleColor: Int,
) {
    companion object {
        private const val LIGHT_MIN_CARD_ALPHA = 140
        private const val GLASS_POPOVER_ALPHA = 235

        fun resolve(
            context: Context,
            isCustomTheme: Boolean,
            @ColorInt backgroundColor: Int,
            @ColorInt iconColor: Int,
            @ColorInt selectedIconColor: Int,
            @ColorInt keyBackgroundColor: Int,
            liquidGlassEnable: Boolean,
            keyAlpha: Int = 255,
        ): ClipboardUiColors {
            val isNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

            if (liquidGlassEnable) {
                return resolveGlass(
                    iconColor = iconColor,
                    selectedIconColor = selectedIconColor,
                    keyBackgroundColor = keyBackgroundColor,
                    keyAlpha = keyAlpha,
                    backgroundColor = backgroundColor,
                )
            }

            if (isCustomTheme) {
                return resolveCustom(
                    backgroundColor = backgroundColor,
                    iconColor = iconColor,
                    selectedIconColor = selectedIconColor,
                    keyBackgroundColor = keyBackgroundColor,
                )
            }

            return if (isNight) defaultDark() else defaultLight()
        }

        fun defaultLight(): ClipboardUiColors = ClipboardUiColors(
            headerBackground = Color.parseColor("#D7DEE7"),
            headerDivider = ColorUtils.setAlphaComponent(Color.parseColor("#1C1C1C"), 26),
            cardBackground = Color.parseColor("#FFFFFF"),
            cardBorder = ColorUtils.setAlphaComponent(Color.parseColor("#1C1C1C"), 20),
            pinnedCardBackground = Color.parseColor("#EDF6FF"),
            pinnedCardBorder = Color.parseColor("#9CCDEE"),
            selectedCardBackground = Color.parseColor("#C9E7FD"),
            selectedCardBorder = Color.parseColor("#0061A4"),
            textPrimary = Color.parseColor("#1C1C1C"),
            textSecondary = Color.parseColor("#5A6770"),
            iconPrimary = Color.parseColor("#1C1C1C"),
            iconMuted = Color.parseColor("#5A6770"),
            accent = Color.parseColor("#0061A4"),
            onAccent = Color.WHITE,
            accentSoft = Color.parseColor("#C9E7FD"),
            accentSoftInk = Color.parseColor("#003259"),
            chipBackground = Color.parseColor("#EEF2F6"),
            chipText = Color.parseColor("#475460"),
            keySurface = Color.parseColor("#F0F0F3"),
            popoverBackground = Color.parseColor("#FFFFFF"),
            popoverBorder = ColorUtils.setAlphaComponent(Color.parseColor("#1C1C1C"), 31),
            dangerBackground = Color.parseColor("#FFDAD6"),
            dangerText = Color.parseColor("#BA1A1A"),
            switchTrackOff = ColorUtils.setAlphaComponent(Color.parseColor("#5A6770"), 96),
            switchThumbOff = Color.WHITE,
            rippleColor = ColorUtils.setAlphaComponent(Color.parseColor("#1C1C1C"), 28),
        )

        fun defaultDark(): ClipboardUiColors = ClipboardUiColors(
            headerBackground = Color.parseColor("#16191D"),
            headerDivider = ColorUtils.setAlphaComponent(Color.WHITE, 26),
            cardBackground = Color.parseColor("#282C33"),
            cardBorder = ColorUtils.setAlphaComponent(Color.WHITE, 18),
            pinnedCardBackground = Color.parseColor("#1E2C3A"),
            pinnedCardBorder = Color.parseColor("#385A7C"),
            selectedCardBackground = Color.parseColor("#00497B"),
            selectedCardBorder = Color.parseColor("#8CCAFF"),
            textPrimary = Color.parseColor("#E6E8EB"),
            textSecondary = Color.parseColor("#9BA6B2"),
            iconPrimary = Color.parseColor("#E6E8EB"),
            iconMuted = Color.parseColor("#9BA6B2"),
            accent = Color.parseColor("#8CCAFF"),
            onAccent = Color.parseColor("#003259"),
            accentSoft = Color.parseColor("#00497B"),
            accentSoftInk = Color.parseColor("#CCE5FF"),
            chipBackground = Color.parseColor("#353B45"),
            chipText = Color.parseColor("#C7D0DA"),
            keySurface = Color.parseColor("#2D3134"),
            popoverBackground = Color.parseColor("#2E343D"),
            popoverBorder = ColorUtils.setAlphaComponent(Color.WHITE, 36),
            dangerBackground = Color.parseColor("#690005"),
            dangerText = Color.parseColor("#FFB4AB"),
            switchTrackOff = ColorUtils.setAlphaComponent(Color.parseColor("#9BA6B2"), 108),
            switchThumbOff = Color.WHITE,
            rippleColor = ColorUtils.setAlphaComponent(Color.WHITE, 32),
        )

        private fun resolveCustom(
            @ColorInt backgroundColor: Int,
            @ColorInt iconColor: Int,
            @ColorInt selectedIconColor: Int,
            @ColorInt keyBackgroundColor: Int,
        ): ClipboardUiColors {
            val bgLuminance = ColorUtils.calculateLuminance(backgroundColor)
            val isLight = bgLuminance > 0.5
            val opaqueBg = ColorUtils.setAlphaComponent(backgroundColor, 255)
            val opaqueKey = ColorUtils.setAlphaComponent(keyBackgroundColor, 255)
            val accent = ColorUtils.setAlphaComponent(selectedIconColor, 255)
            val onAccent = if (ColorUtils.calculateLuminance(accent) > 0.5) Color.parseColor("#111111") else Color.WHITE
            val primaryInk = ColorUtils.setAlphaComponent(iconColor, 255)
            val secondaryInk = ColorUtils.blendARGB(primaryInk, opaqueBg, 0.35f)
            val headerBg = ColorUtils.blendARGB(opaqueBg, if (isLight) Color.BLACK else Color.WHITE, 0.05f)
            val cardBg = if (Color.alpha(keyBackgroundColor) < 255 || keyBackgroundColor == opaqueBg) {
                ColorUtils.blendARGB(opaqueBg, if (isLight) Color.WHITE else Color.parseColor("#2C323B"), 0.55f)
            } else {
                opaqueKey
            }
            val accentSoft = ColorUtils.blendARGB(cardBg, accent, if (isLight) 0.18f else 0.28f)
            val accentSoftInk = if (ColorUtils.calculateLuminance(accentSoft) > 0.45) {
                if (ColorUtils.calculateLuminance(primaryInk) < 0.3) primaryInk else Color.parseColor("#111111")
            } else {
                if (ColorUtils.calculateLuminance(primaryInk) > 0.55) primaryInk else Color.WHITE
            }
            val pinnedBg = ColorUtils.blendARGB(cardBg, accent, if (isLight) 0.10f else 0.18f)
            val pinnedBorder = ColorUtils.blendARGB(accent, cardBg, 0.35f)
            val chipBg = ColorUtils.blendARGB(cardBg, primaryInk, if (isLight) 0.08f else 0.14f)
            val keySurface = ColorUtils.blendARGB(opaqueBg, primaryInk, if (isLight) 0.07f else 0.12f)
            val dangerBg = if (isLight) Color.parseColor("#FFDAD6") else Color.parseColor("#690005")
            val dangerText = if (isLight) Color.parseColor("#BA1A1A") else Color.parseColor("#FFB4AB")
            val borderBase = if (isLight) Color.BLACK else Color.WHITE
            return ClipboardUiColors(
                headerBackground = headerBg,
                headerDivider = ColorUtils.setAlphaComponent(borderBase, 26),
                cardBackground = cardBg,
                cardBorder = ColorUtils.setAlphaComponent(borderBase, 24),
                pinnedCardBackground = pinnedBg,
                pinnedCardBorder = pinnedBorder,
                selectedCardBackground = accentSoft,
                selectedCardBorder = accent,
                textPrimary = primaryInk,
                textSecondary = secondaryInk,
                iconPrimary = primaryInk,
                iconMuted = secondaryInk,
                accent = accent,
                onAccent = onAccent,
                accentSoft = accentSoft,
                accentSoftInk = accentSoftInk,
                chipBackground = chipBg,
                chipText = secondaryInk,
                keySurface = keySurface,
                popoverBackground = cardBg,
                popoverBorder = ColorUtils.setAlphaComponent(borderBase, 38),
                dangerBackground = dangerBg,
                dangerText = dangerText,
                switchTrackOff = ColorUtils.setAlphaComponent(secondaryInk, 108),
                switchThumbOff = Color.WHITE,
                rippleColor = ColorUtils.setAlphaComponent(primaryInk, 32),
            )
        }

        private fun resolveGlass(
            @ColorInt iconColor: Int,
            @ColorInt selectedIconColor: Int,
            @ColorInt keyBackgroundColor: Int,
            keyAlpha: Int,
            @ColorInt backgroundColor: Int,
        ): ClipboardUiColors {
            val cardAlpha = keyAlpha.coerceIn(LIGHT_MIN_CARD_ALPHA, 255)
            val opaqueKey = ColorUtils.setAlphaComponent(keyBackgroundColor, 255)
            val opaqueBg = ColorUtils.setAlphaComponent(backgroundColor, 255)
            val accent = ColorUtils.setAlphaComponent(selectedIconColor, 255)
            val onAccent = if (ColorUtils.calculateLuminance(accent) > 0.5) Color.parseColor("#111111") else Color.WHITE
            val primaryInk = ColorUtils.setAlphaComponent(iconColor, 255)
            val secondaryInk = ColorUtils.setAlphaComponent(primaryInk, 210)
            val isLightGlass = ColorUtils.calculateLuminance(opaqueKey) > 0.5
            val cardBg = ColorUtils.setAlphaComponent(opaqueKey, cardAlpha)
            val pinnedBg = ColorUtils.setAlphaComponent(
                ColorUtils.blendARGB(opaqueKey, accent, if (isLightGlass) 0.14f else 0.24f),
                cardAlpha.coerceAtLeast(165),
            )
            val accentSoft = ColorUtils.setAlphaComponent(
                ColorUtils.blendARGB(opaqueKey, accent, if (isLightGlass) 0.24f else 0.36f),
                215,
            )
            val accentSoftInk = if (ColorUtils.calculateLuminance(accentSoft) > 0.45) {
                Color.parseColor("#0B2545")
            } else {
                Color.WHITE
            }
            val borderColor = ColorUtils.setAlphaComponent(primaryInk, 76)
            val headerBg = ColorUtils.setAlphaComponent(opaqueBg, 40)
            val popoverBg = ColorUtils.setAlphaComponent(opaqueKey, GLASS_POPOVER_ALPHA)
            val keySurface = ColorUtils.setAlphaComponent(opaqueKey, (cardAlpha * 0.88f).toInt().coerceIn(96, 220))
            val chipBg = ColorUtils.setAlphaComponent(primaryInk, 34)
            val dangerBg = if (isLightGlass) {
                ColorUtils.setAlphaComponent(Color.parseColor("#FFDAD6"), 225)
            } else {
                ColorUtils.setAlphaComponent(Color.parseColor("#690005"), 220)
            }
            val dangerText = if (isLightGlass) Color.parseColor("#BA1A1A") else Color.parseColor("#FFDAD6")
            return ClipboardUiColors(
                headerBackground = headerBg,
                headerDivider = ColorUtils.setAlphaComponent(primaryInk, 56),
                cardBackground = cardBg,
                cardBorder = borderColor,
                pinnedCardBackground = pinnedBg,
                pinnedCardBorder = ColorUtils.setAlphaComponent(accent, 175),
                selectedCardBackground = accentSoft,
                selectedCardBorder = accent,
                textPrimary = primaryInk,
                textSecondary = secondaryInk,
                iconPrimary = primaryInk,
                iconMuted = secondaryInk,
                accent = accent,
                onAccent = onAccent,
                accentSoft = accentSoft,
                accentSoftInk = accentSoftInk,
                chipBackground = chipBg,
                chipText = primaryInk,
                keySurface = keySurface,
                popoverBackground = popoverBg,
                popoverBorder = borderColor,
                dangerBackground = dangerBg,
                dangerText = dangerText,
                switchTrackOff = ColorUtils.setAlphaComponent(primaryInk, 96),
                switchThumbOff = Color.WHITE,
                rippleColor = ColorUtils.setAlphaComponent(primaryInk, 44),
            )
        }
    }
}

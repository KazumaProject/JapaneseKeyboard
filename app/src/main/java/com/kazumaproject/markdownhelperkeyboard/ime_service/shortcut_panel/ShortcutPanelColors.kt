package com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors

/**
 * Resolved color palette for [ShortcutIntegratedPanelView], visually aligned with
 * Gboard-style Clipboard (`ClipboardUiColors`) while respecting every keyboard skin,
 * Cupertino Classic, custom theme, Dynamic Color, and Liquid Glass.
 */
data class ShortcutPanelColors(
    @param:ColorInt val panelBackground: Int,
    @param:ColorInt val headerBackground: Int,
    @param:ColorInt val dividerColor: Int,
    @param:ColorInt val cardBackground: Int,
    @param:ColorInt val cardBorder: Int,
    @param:ColorInt val pinnedCardBackground: Int,
    @param:ColorInt val pinnedCardBorder: Int,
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
    @param:ColorInt val bottomBarBackground: Int,
    @param:ColorInt val bottomKeySurface: Int,
    @param:ColorInt val popoverBackground: Int,
    @param:ColorInt val popoverBorder: Int,
    @param:ColorInt val sundayText: Int,
    @param:ColorInt val saturdayText: Int,
    @param:ColorInt val rippleColor: Int,
    val isDark: Boolean,
) {
    companion object {
        private const val GLASS_MIN_CARD_ALPHA = 150
        private const val GLASS_POPOVER_ALPHA = 238

        internal fun resolve(
            context: Context,
            panelColors: CandidatePanelColors,
            hasExplicitTheme: Boolean,
            liquidGlassEnabled: Boolean = false,
            keyAlpha: Int = 255,
        ): ShortcutPanelColors {
            if (liquidGlassEnabled) {
                return resolveGlass(panelColors, keyAlpha)
            }
            if (!hasExplicitTheme) {
                val isNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
                return if (isNight) defaultDark() else defaultLight()
            }
            return resolveThemed(panelColors)
        }

        fun defaultLight(): ShortcutPanelColors = ShortcutPanelColors(
            panelBackground = Color.parseColor("#ECEFF4"),
            headerBackground = Color.parseColor("#E3E8EF"),
            dividerColor = ColorUtils.setAlphaComponent(Color.parseColor("#1C1C1C"), 26),
            cardBackground = Color.parseColor("#FFFFFF"),
            cardBorder = ColorUtils.setAlphaComponent(Color.parseColor("#1C1C1C"), 22),
            pinnedCardBackground = Color.parseColor("#EDF6FF"),
            pinnedCardBorder = Color.parseColor("#9CCDEE"),
            textPrimary = Color.parseColor("#1C1C1C"),
            textSecondary = Color.parseColor("#5A6770"),
            iconPrimary = Color.parseColor("#1C1C1C"),
            iconMuted = Color.parseColor("#5A6770"),
            accent = Color.parseColor("#0061A4"),
            onAccent = Color.WHITE,
            accentSoft = Color.parseColor("#C9E7FD"),
            accentSoftInk = Color.parseColor("#003259"),
            chipBackground = Color.parseColor("#DFE5EC"),
            chipText = Color.parseColor("#3F4C58"),
            bottomBarBackground = Color.parseColor("#E3E8EF"),
            bottomKeySurface = Color.parseColor("#F5F7FA"),
            popoverBackground = Color.parseColor("#FFFFFF"),
            popoverBorder = ColorUtils.setAlphaComponent(Color.parseColor("#1C1C1C"), 32),
            sundayText = Color.parseColor("#C62828"),
            saturdayText = Color.parseColor("#1565C0"),
            rippleColor = ColorUtils.setAlphaComponent(Color.parseColor("#1C1C1C"), 28),
            isDark = false,
        )

        fun defaultDark(): ShortcutPanelColors = ShortcutPanelColors(
            panelBackground = Color.parseColor("#1B1F24"),
            headerBackground = Color.parseColor("#16191D"),
            dividerColor = ColorUtils.setAlphaComponent(Color.WHITE, 26),
            cardBackground = Color.parseColor("#282C33"),
            cardBorder = ColorUtils.setAlphaComponent(Color.WHITE, 20),
            pinnedCardBackground = Color.parseColor("#1E2C3A"),
            pinnedCardBorder = Color.parseColor("#385A7C"),
            textPrimary = Color.parseColor("#E6E8EB"),
            textSecondary = Color.parseColor("#9BA6B2"),
            iconPrimary = Color.parseColor("#E6E8EB"),
            iconMuted = Color.parseColor("#9BA6B2"),
            accent = Color.parseColor("#8CCAFF"),
            onAccent = Color.parseColor("#003259"),
            accentSoft = Color.parseColor("#00497B"),
            accentSoftInk = Color.parseColor("#CCE5FF"),
            chipBackground = Color.parseColor("#313741"),
            chipText = Color.parseColor("#C7D0DA"),
            bottomBarBackground = Color.parseColor("#16191D"),
            bottomKeySurface = Color.parseColor("#2D3134"),
            popoverBackground = Color.parseColor("#2E343D"),
            popoverBorder = ColorUtils.setAlphaComponent(Color.WHITE, 36),
            sundayText = Color.parseColor("#FF8A80"),
            saturdayText = Color.parseColor("#82B1FF"),
            rippleColor = ColorUtils.setAlphaComponent(Color.WHITE, 32),
            isDark = true,
        )

        private fun resolveThemed(panelColors: CandidatePanelColors): ShortcutPanelColors {
            val opaqueBg = ColorUtils.setAlphaComponent(panelColors.background, 255)
            val isLight = ColorUtils.calculateLuminance(opaqueBg) > 0.5
            val opaqueCandidate = if (Color.alpha(panelColors.candidate) < 255) {
                null
            } else {
                panelColors.candidate
            }
            val cardBg = when {
                panelColors.cupertinoClassic -> ColorUtils.blendARGB(opaqueBg, Color.WHITE, 0.65f)
                opaqueCandidate != null && opaqueCandidate != opaqueBg -> opaqueCandidate
                else -> ColorUtils.blendARGB(opaqueBg, if (isLight) Color.WHITE else Color.parseColor("#2C323B"), 0.55f)
            }
            val headerBg = ColorUtils.blendARGB(opaqueBg, if (isLight) Color.BLACK else Color.WHITE, 0.045f)
            val accent = ColorUtils.setAlphaComponent(panelColors.selection, 255)
            val onAccent = if (ColorUtils.calculateLuminance(accent) > 0.5) Color.parseColor("#111111") else Color.WHITE
            val textPrimary = ColorUtils.setAlphaComponent(panelColors.text, 255)
            val textSecondary = ColorUtils.blendARGB(textPrimary, opaqueBg, 0.35f)
            val accentSoft = ColorUtils.blendARGB(cardBg, accent, if (isLight) 0.20f else 0.30f)
            val accentSoftInk = if (ColorUtils.calculateLuminance(accentSoft) > 0.45) {
                if (ColorUtils.calculateLuminance(textPrimary) < 0.35) textPrimary else Color.parseColor("#111111")
            } else {
                if (ColorUtils.calculateLuminance(textPrimary) > 0.55) textPrimary else Color.WHITE
            }
            val pinnedBg = ColorUtils.blendARGB(cardBg, accent, if (isLight) 0.10f else 0.18f)
            val pinnedBorder = ColorUtils.blendARGB(accent, cardBg, 0.32f)
            val chipBg = ColorUtils.blendARGB(cardBg, textPrimary, if (isLight) 0.08f else 0.14f)
            val keySurface = ColorUtils.blendARGB(opaqueBg, textPrimary, if (isLight) 0.07f else 0.12f)
            val borderBase = if (isLight) Color.BLACK else Color.WHITE
            val sunday = if (isLight) Color.parseColor("#C62828") else Color.parseColor("#FF8A80")
            val saturday = if (isLight) Color.parseColor("#1565C0") else Color.parseColor("#82B1FF")

            return ShortcutPanelColors(
                panelBackground = opaqueBg,
                headerBackground = headerBg,
                dividerColor = ColorUtils.setAlphaComponent(borderBase, 26),
                cardBackground = cardBg,
                cardBorder = ColorUtils.setAlphaComponent(borderBase, 24),
                pinnedCardBackground = pinnedBg,
                pinnedCardBorder = pinnedBorder,
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                iconPrimary = textPrimary,
                iconMuted = textSecondary,
                accent = accent,
                onAccent = onAccent,
                accentSoft = accentSoft,
                accentSoftInk = accentSoftInk,
                chipBackground = chipBg,
                chipText = textSecondary,
                bottomBarBackground = headerBg,
                bottomKeySurface = keySurface,
                popoverBackground = cardBg,
                popoverBorder = ColorUtils.setAlphaComponent(borderBase, 38),
                sundayText = sunday,
                saturdayText = saturday,
                rippleColor = ColorUtils.setAlphaComponent(textPrimary, 32),
                isDark = !isLight,
            )
        }

        private fun resolveGlass(
            panelColors: CandidatePanelColors,
            keyAlpha: Int,
        ): ShortcutPanelColors {
            val cardAlpha = keyAlpha.coerceIn(GLASS_MIN_CARD_ALPHA, 255)
            val opaqueBg = ColorUtils.setAlphaComponent(panelColors.background, 255)
            val opaqueCard = if (Color.alpha(panelColors.candidate) < 255) {
                opaqueBg
            } else {
                ColorUtils.setAlphaComponent(panelColors.candidate, 255)
            }
            val isLightGlass = ColorUtils.calculateLuminance(opaqueCard) > 0.5
            val accent = ColorUtils.setAlphaComponent(panelColors.selection, 255)
            val onAccent = if (ColorUtils.calculateLuminance(accent) > 0.5) Color.parseColor("#111111") else Color.WHITE
            val textPrimary = ColorUtils.setAlphaComponent(panelColors.text, 255)
            val textSecondary = ColorUtils.setAlphaComponent(textPrimary, 210)
            val cardBg = ColorUtils.setAlphaComponent(opaqueCard, cardAlpha)
            val pinnedBg = ColorUtils.setAlphaComponent(
                ColorUtils.blendARGB(opaqueCard, accent, if (isLightGlass) 0.14f else 0.24f),
                cardAlpha.coerceAtLeast(170),
            )
            val accentSoft = ColorUtils.setAlphaComponent(
                ColorUtils.blendARGB(opaqueCard, accent, if (isLightGlass) 0.24f else 0.36f),
                215,
            )
            val accentSoftInk = if (ColorUtils.calculateLuminance(accentSoft) > 0.45) {
                Color.parseColor("#0B2545")
            } else {
                Color.WHITE
            }
            val borderColor = ColorUtils.setAlphaComponent(textPrimary, 72)
            return ShortcutPanelColors(
                panelBackground = ColorUtils.setAlphaComponent(opaqueBg, 40),
                headerBackground = ColorUtils.setAlphaComponent(opaqueBg, 64),
                dividerColor = ColorUtils.setAlphaComponent(textPrimary, 54),
                cardBackground = cardBg,
                cardBorder = borderColor,
                pinnedCardBackground = pinnedBg,
                pinnedCardBorder = ColorUtils.setAlphaComponent(accent, 175),
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                iconPrimary = textPrimary,
                iconMuted = textSecondary,
                accent = accent,
                onAccent = onAccent,
                accentSoft = accentSoft,
                accentSoftInk = accentSoftInk,
                chipBackground = ColorUtils.setAlphaComponent(textPrimary, 36),
                chipText = textPrimary,
                bottomBarBackground = ColorUtils.setAlphaComponent(opaqueBg, 72),
                bottomKeySurface = ColorUtils.setAlphaComponent(opaqueCard, (cardAlpha * 0.9f).toInt().coerceIn(104, 224)),
                popoverBackground = ColorUtils.setAlphaComponent(opaqueCard, GLASS_POPOVER_ALPHA),
                popoverBorder = borderColor,
                sundayText = if (isLightGlass) Color.parseColor("#C62828") else Color.parseColor("#FF8A80"),
                saturdayText = if (isLightGlass) Color.parseColor("#1565C0") else Color.parseColor("#82B1FF"),
                rippleColor = ColorUtils.setAlphaComponent(textPrimary, 44),
                isDark = !isLightGlass,
            )
        }
    }
}

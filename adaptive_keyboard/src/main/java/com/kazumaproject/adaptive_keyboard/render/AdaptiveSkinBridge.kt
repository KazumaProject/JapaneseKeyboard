package com.kazumaproject.adaptive_keyboard.render

import android.content.Context
import android.graphics.Typeface
import androidx.core.graphics.ColorUtils
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.FieldRenderPalette
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeyRole
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.core.R
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.core.ui.skin.KeyboardSkin
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.core.ui.skin.SkinKeyRole
import com.kazumaproject.core.ui.skin.SkinPalette
import com.kazumaproject.core.ui.skin.spaceConvertKeyStyle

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
    val spaceTextColor: Int = specialTextColor,
    val popupTextColor: Int = textColor,
    val modeIdleLabelColor: Int? = null,
    val skin: KeyboardSkin? = null,
) {
    fun labelColor(spec: AdaptiveKeySpec): Int = when {
        spec.id == AdaptivePresets.KEY_ID_SPACE -> spaceTextColor
        spec.role == AdaptiveKeyRole.ACTION -> actionTextColor
        spec.role == AdaptiveKeyRole.SPECIAL -> specialTextColor
        else -> textColor
    }
}

/** The app supplies its keyboard style. Standalone views start with the shared core resources. */
object AdaptiveSkinBridge {
    fun resolve(
        context: Context,
        skinId: KeyboardSkinId = KeyboardSkinId.DEFAULT,
        kind: AdaptiveLayoutKind = AdaptiveLayoutKind.TENKEY,
    ): AdaptiveRenderTheme {
        val skin = KeyboardSkinRegistry.find(skinId)
        val p = skin?.palette ?: SkinPalette(
            background = context.getColor(R.color.keyboard_bg),
            key = context.getColor(R.color.keyboard_key_bg),
            text = context.getColor(R.color.keyboard_icon_color),
            specialKey = context.getColor(R.color.mode_key_bg),
            pressed = context.getColor(R.color.enter_key_press),
            selection = context.getColor(R.color.popup_bg_active),
            selectionText = context.getColor(R.color.keyboard_icon_color),
        )
        val space = if (kind == AdaptiveLayoutKind.TENKEY) skin?.spaceConvertKeyStyle() else null
        val spaceColor = if (space?.role == SkinKeyRole.MODIFIER) p.specialKey else p.spaceKey
        val action = skin?.hasActionKey == true
        val font = KeyboardFontApplicator.processSnapshot
        fun surface(color: Int) = ColorUtils.setAlphaComponent(color, p.keyAlpha.coerceIn(0, 255))
        return AdaptiveRenderTheme(
            fieldPalette = FieldRenderPalette(
                backgroundArgb = p.background,
                keyArgb = surface(p.key),
                specialKeyArgb = surface(p.specialKey),
                spaceKeyArgb = surface(spaceColor),
                actionKeyArgb = surface(if (action) p.actionKey else p.specialKey),
                pressedKeyArgb = p.pressed,
                selectedKeyArgb = p.selection,
                borderArgb = ColorUtils.blendARGB(p.background, p.text, 0.16f),
            ),
            textColor = p.text,
            subTextColor = p.text,
            specialTextColor = p.specialText,
            spaceTextColor = space?.textColor ?: p.spaceText,
            actionTextColor = if (action) p.actionText else p.specialText,
            selectedTextColor = p.selectionText,
            accentColor = p.selection,
            popupBgColor = p.key,
            popupBorderColor = p.selection,
            dotGridColor = ColorUtils.setAlphaComponent(p.text, 64),
            typeface = font.typeface ?: Typeface.DEFAULT_BOLD,
            iconFont = font,
            useModeLabelColors = skin != null,
            skin = skin,
        )
    }
}

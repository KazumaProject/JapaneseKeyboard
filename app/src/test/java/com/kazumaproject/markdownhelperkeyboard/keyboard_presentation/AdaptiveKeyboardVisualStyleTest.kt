package com.kazumaproject.markdownhelperkeyboard.keyboard_presentation

import android.app.Application
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.view.BaseAdaptiveKeyboardView
import com.kazumaproject.core.domain.listener.KeyTouchCancelReason
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.qwerty_keyboard.R as QwertyR
import com.kazumaproject.qwerty_keyboard.ui.QWERTYKeyboardView
import com.kazumaproject.tenkey.R as TenKeyR
import com.kazumaproject.tenkey.TenKey
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AdaptiveKeyboardVisualStyleTest {
    private val base = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        PreferenceManager.getDefaultSharedPreferences(base).edit().clear().commit()
        AppPreference.init(base)
        AppPreference.theme_mode = "default"
        AppPreference.keyboardSkin = KeyboardSkinId.DEFAULT
    }

    @Test @Config(qualifiers = "night")
    fun darkKeysMatchTheStandardKeyboards() = checkStandardKeys()

    @Test @Config(qualifiers = "notnight")
    fun lightKeysMatchTheStandardKeyboards() = checkStandardKeys()

    private fun checkStandardKeys() {
        val context = KeyboardPresentationContext.create(base)
        val style = KeyboardVisualStyle.read(context)
        for (kind in AdaptiveLayoutKind.entries) {
            val tenKey = kind == AdaptiveLayoutKind.TENKEY
            val original: View = if (tenKey) TenKey(context, Robolectric.buildAttributeSet().build())
                else QWERTYKeyboardView(context)
            style.apply(original)
            val fit = object : BaseAdaptiveKeyboardView(context, layoutKind = kind) {
                val appliedTheme get() = renderTheme
                override fun resolveKeyLabel(key: AdaptiveKeySpec) = key.id
                override fun cancelActiveTouch(reason: KeyTouchCancelReason) = Unit
            }
            style.apply(fit)
            val palette = fit.appliedTheme.fieldPalette
            val normal = original.findViewById<TextView>(if (tenKey) TenKeyR.id.key_1 else QwertyR.id.key_a)
            val side = original.findViewById<View>(if (tenKey) TenKeyR.id.key_delete else QwertyR.id.key_delete)
            val space = original.findViewById<View>(if (tenKey) TenKeyR.id.key_space else QwertyR.id.key_space)
            val enter = original.findViewById<View>(if (tenKey) TenKeyR.id.key_enter else QwertyR.id.key_return)
            assertEquals(Color.TRANSPARENT, palette.backgroundArgb)
            assertEquals(normal.currentTextColor, fit.appliedTheme.textColor)
            assertEquals(normal.fill(), palette.keyArgb)
            assertEquals(side.fill(), palette.specialKeyArgb)
            assertEquals(space.fill(), palette.spaceKeyArgb)
            assertEquals(enter.fill(), palette.actionKeyArgb)
            assertEquals(normal.fill(pressed = true), palette.pressedKeyArgb)
            assertEquals(side.fill(pressed = true), palette.pressedSpecialKeyArgb)
        }
    }

    private fun View.fill(pressed: Boolean = false): Int {
        isEnabled = true
        isPressed = pressed
        return requireNotNull((background.current as GradientDrawable).color).defaultColor
    }

    @Test fun customKeysUseSeparateTextAndSpaceColorsAndGlassOpacity() {
        AppPreference.theme_mode = "custom"
        AppPreference.custom_theme_bg_color = Color.BLACK
        AppPreference.custom_theme_key_color = Color.RED
        AppPreference.custom_theme_special_key_color = Color.BLUE
        AppPreference.custom_theme_key_text_color = Color.WHITE
        AppPreference.custom_theme_qwerty_symbol_keymap_text_color = Color.GREEN
        AppPreference.custom_theme_special_key_text_color = Color.YELLOW
        AppPreference.custom_theme_border_color = Color.CYAN
        AppPreference.custom_theme_border_enable = true
        AppPreference.custom_theme_border_width = 3
        AppPreference.liquid_glass_preference = true
        AppPreference.liquid_glass_key_alpha = 123
        val context = KeyboardPresentationContext.create(base)
        val style = KeyboardVisualStyle.read(context)
        for (kind in AdaptiveLayoutKind.entries) {
            val theme = style.adaptiveTheme(context, kind)
            val palette = theme.fieldPalette
            val tenKey = kind == AdaptiveLayoutKind.TENKEY
            assertEquals(Color.BLACK, palette.backgroundArgb)
            assertEquals(ColorUtils.setAlphaComponent(Color.RED, 123), palette.keyArgb)
            assertEquals(ColorUtils.setAlphaComponent(Color.BLUE, 123), palette.specialKeyArgb)
            assertEquals(palette.specialKeyArgb, palette.actionKeyArgb)
            assertEquals(if (tenKey) palette.specialKeyArgb else palette.keyArgb, palette.spaceKeyArgb)
            assertEquals(ColorUtils.setAlphaComponent(Color.CYAN, 123), palette.borderArgb)
            assertEquals(3f, palette.borderWidthPx)
            assertEquals(Color.WHITE, theme.textColor)
            assertEquals(if (tenKey) Color.WHITE else Color.GREEN, theme.subTextColor)
            assertEquals(Color.YELLOW, theme.popupTextColor)
            assertEquals(Color.YELLOW, theme.specialTextColor)
            assertEquals(Color.YELLOW, theme.modeIdleLabelColor)
            assertEquals(Color.YELLOW, theme.actionTextColor)
            assertEquals(if (tenKey) Color.YELLOW else Color.WHITE, theme.spaceTextColor)
        }
    }

    @Test fun explicitPopupColorsOverrideTheKeyThemeWithoutChangingKeyLabels() {
        AppPreference.theme_mode = "custom"
        AppPreference.custom_theme_key_text_color = Color.WHITE
        AppPreference.key_popup_use_custom_color = true
        AppPreference.key_popup_background_color = Color.RED
        AppPreference.key_popup_text_color = Color.GREEN
        val context = KeyboardPresentationContext.create(base)
        val style = KeyboardVisualStyle.read(context)
        for (kind in AdaptiveLayoutKind.entries) {
            val theme = style.adaptiveTheme(context, kind)
            assertEquals(Color.RED, theme.popupBgColor)
            assertEquals(Color.GREEN, theme.popupTextColor)
            assertEquals(Color.WHITE, theme.textColor)
        }
    }

    @Test fun previewedSkinOverridesCustomColorsAndPreservesSpaceAndActionRoles() {
        AppPreference.theme_mode = "custom"
        for (id in listOf(KeyboardSkinId.CUPERTINO_CLASSIC, KeyboardSkinId.SUMIRE_BLOOM)) {
            val context = KeyboardPresentationContext.create(base, id)
            val style = KeyboardVisualStyle.read(context, id)
            val skin = requireNotNull(KeyboardSkinRegistry.find(id))
            val colors = skin.palette
            for (kind in AdaptiveLayoutKind.entries) {
                val theme = style.adaptiveTheme(context, kind)
                val tenKeyClassic = kind == AdaptiveLayoutKind.TENKEY && id == KeyboardSkinId.CUPERTINO_CLASSIC
                assertEquals(colors.background, theme.fieldPalette.backgroundArgb)
                assertEquals(colors.text, theme.textColor)
                assertEquals(colors.specialText, theme.specialTextColor)
                assertEquals(if (tenKeyClassic) colors.specialText else colors.spaceText, theme.spaceTextColor)
                assertEquals(if (skin.hasActionKey) colors.actionText else colors.specialText, theme.actionTextColor)
            }
        }
    }
}

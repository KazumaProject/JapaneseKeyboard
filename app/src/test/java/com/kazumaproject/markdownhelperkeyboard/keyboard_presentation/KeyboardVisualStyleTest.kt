package com.kazumaproject.markdownhelperkeyboard.keyboard_presentation

import android.app.Application
import android.content.Context
import android.view.LayoutInflater
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.ImePreferencesSnapshot
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.morse_keyboard.MorseKeyboardView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class KeyboardVisualStyleTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)

    @Before fun setUp() {
        prefs.edit().clear().commit()
        AppPreference.init(context)
        AppPreference.custom_theme_bg_color = 0xff123456.toInt()
        AppPreference.custom_theme_key_color = 0xff345678.toInt()
        AppPreference.custom_theme_special_key_color = 0xff56789a.toInt()
        AppPreference.custom_theme_key_text_color = 0xff789abc.toInt()
        AppPreference.custom_theme_special_key_text_color = 0xff9abcde.toInt()
        AppPreference.liquid_glass_preference = true
        AppPreference.liquid_glass_key_alpha = 123
        AppPreference.custom_theme_border_enable = true
    }

    @Test fun eachSkinPreservesTheExistingImeAppearancePolicy() {
        for (mode in listOf("default", "custom")) for (skin in KeyboardSkinId.entries) {
            AppPreference.theme_mode = mode
            AppPreference.keyboardSkin = skin
            checkStyle(skin)
        }
    }

    @Test fun previewingAnotherSkinUsesItsPaletteWithoutChangingPreferences() {
        AppPreference.theme_mode = "default"
        AppPreference.keyboardSkin = KeyboardSkinId.DEFAULT
        val saved = prefs.all.toMap()
        for (skin in KeyboardSkinId.entries) checkStyle(skin)
        assertEquals(saved, prefs.all)
    }

    @Test fun customThemeQwertyGuideColorOverridesNormalKeyTextOnlyWhenSet() {
        AppPreference.theme_mode = "custom"
        AppPreference.keyboardSkin = KeyboardSkinId.DEFAULT
        assertEquals(
            AppPreference.custom_theme_key_text_color,
            KeyboardVisualStyle.read(context, KeyboardSkinId.DEFAULT).qwertyGuideText
        )

        AppPreference.custom_theme_qwerty_symbol_keymap_text_color = 0xff00e5ff.toInt()
        assertEquals(
            0xff00e5ff.toInt(),
            KeyboardVisualStyle.read(context, KeyboardSkinId.DEFAULT).qwertyGuideText
        )
        checkStyle(KeyboardSkinId.DEFAULT)
        checkStyle(KeyboardSkinId.CUPERTINO_DARK)

        AppPreference.clearCustomThemeQwertySymbolKeymapTextColor()
        assertEquals(
            AppPreference.custom_theme_key_text_color,
            KeyboardVisualStyle.read(context, KeyboardSkinId.DEFAULT).qwertyGuideText
        )
        AppPreference.custom_theme_key_text_color = 0xffabcdef.toInt()
        assertEquals(
            0xffabcdef.toInt(),
            KeyboardVisualStyle.read(context, KeyboardSkinId.DEFAULT).qwertyGuideText
        )
    }

    @Test fun illustratedSkinsShareOneBackdropWithCandidates() {
        val themed = KeyboardPresentationContext.create(context, KeyboardSkinId.FIREFLY_NIGHT)
        val binding = MainLayoutBinding.inflate(LayoutInflater.from(themed))
        val morse = MorseKeyboardView(themed)
        for (id in listOf(KeyboardSkinId.SUMIRE_BLOOM, KeyboardSkinId.FIREFLY_NIGHT, KeyboardSkinId.RAMUNE_GUMMY)) {
            KeyboardContainerPresentation(themed, id).apply(binding)
            assertNotNull(binding.root.background)
            assertNull(binding.suggestionViewParent.background)
            val style = KeyboardVisualStyle.read(themed, id)
            morse.setAppearance(id, style.background, style.key, style.text, style.special)
            assertNull(morse.background)
        }
        KeyboardContainerPresentation(themed, KeyboardSkinId.CUPERTINO_LIGHT).apply(binding)
        assertNotNull(binding.suggestionViewParent.background)
    }

    @Test fun glassOpacityAppliesToTheBackgroundWithoutFadingTheKeysOrLayeringCandidateBackgrounds() {
        AppPreference.theme_mode = "custom"
        AppPreference.keyboard_corner_round_preference = true
        val themed = KeyboardPresentationContext.create(context, KeyboardSkinId.DEFAULT)
        val binding = MainLayoutBinding.inflate(LayoutInflater.from(themed))

        for (alpha in listOf(0, 128, 255)) {
            AppPreference.liquid_glass_blur_radius = alpha
            KeyboardContainerPresentation(themed, KeyboardSkinId.DEFAULT).apply(binding)
            assertEquals(alpha, binding.root.background.alpha)
            assertEquals(0, binding.suggestionViewParent.background.alpha)
            assertEquals(0, binding.candidateTabLayout.background.alpha)
            assertEquals(1f, binding.root.alpha, 0f)
        }

        AppPreference.liquid_glass_preference = false
        AppPreference.liquid_glass_blur_radius = 0
        KeyboardContainerPresentation(themed, KeyboardSkinId.DEFAULT).apply(binding)
        assertEquals(255, binding.root.background.alpha)
        assertEquals(255, binding.suggestionViewParent.background.alpha)
    }

    private fun checkStyle(skin: KeyboardSkinId) {
        // The established IME snapshot is the reference, including its skin overrides.
        val expected = ImePreferencesSnapshot.from(AppPreference).copy(keyboardSkin = skin)
            .withKeyboardSkinAppearance().appearance
        val actual = KeyboardVisualStyle.read(context, skin)
        assertEquals("$skin theme mode", expected.keyboardThemeMode, actual.mode)
        assertEquals("$skin background", expected.customThemeBgColor, actual.background)
        assertEquals("$skin character keys", expected.customThemeKeyColor, actual.key)
        assertEquals("$skin special keys", expected.customThemeSpecialKeyColor, actual.special)
        assertEquals("$skin text", expected.customThemeKeyTextColor, actual.text)
        assertEquals("$skin special text", expected.customThemeSpecialKeyTextColor, actual.specialText)
        assertEquals(
            "$skin qwerty guide text",
            if (expected.keyboardThemeMode == "custom") expected.customThemeQwertySymbolKeymapTextColor else null,
            actual.qwertyGuideText
        )
        assertEquals("$skin glass", expected.liquidGlassThemePreference, actual.glass)
        assertEquals("$skin alpha", expected.liquidGlassKeyBlurRadiousPreference, actual.keyAlpha)
        assertEquals("$skin borders", expected.customKeyBorderEnablePreference ?: false, actual.border)
    }
}

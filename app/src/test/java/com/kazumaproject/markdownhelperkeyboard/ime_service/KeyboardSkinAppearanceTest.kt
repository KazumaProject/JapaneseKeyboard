package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.data.popup.FlickPopupViewStyleSet
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.data.popup.QwertyPopupViewStyleSet
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyboardSkinAppearanceTest {
    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @Test fun illustratedSkinsTintStandardPopupsAndRespectManualColorsAndSizes() {
        val service = IMEService().apply { appPreference = AppPreference }
        fun select(skin: KeyboardSkinId) {
            IMEService::class.java.getDeclaredField("keyboardSkinId").apply {
                isAccessible = true
                set(service, skin)
            }
        }
        fun read(name: String) = IMEService::class.java.getDeclaredMethod(name)
            .apply { isAccessible = true }.invoke(service)
        fun styles(): List<PopupViewStyle> {
            val flick = read("currentFlickPopupViewStyleSet") as FlickPopupViewStyleSet
            val qwerty = read("currentQwertyPopupViewStyleSet") as QwertyPopupViewStyleSet
            val custom = read("currentCustomQwertyPopupViewStyleSet") as QwertyPopupViewStyleSet
            assertEquals(137, flick.cross.sizeScalePercent)
            assertEquals(23f, flick.cross.textSizeSp, 0f)
            return listOf(read("currentTenKeyPopupViewStyle") as PopupViewStyle,
                flick.directional, flick.cross, flick.standard, flick.tfbi,
                qwerty.keyPreview, qwerty.variation, custom.keyPreview, custom.variation)
        }
        AppPreference.flick_cross_popup_size_scale_percent = 137
        AppPreference.flick_cross_popup_text_size_sp = 23f
        AppPreference.key_popup_background_color = 0xff123456.toInt()
        AppPreference.key_popup_text_color = 0xfffedcba.toInt()
        for (id in KeyboardSkinId.entries.filter { it.hasFlow || it.isKeyGesture }) {
            select(id)
            val palette = requireNotNull(KeyboardSkinRegistry.find(id)).palette
            AppPreference.key_popup_use_custom_color = false
            styles().forEach {
                assertEquals(KeyboardSkinId.DEFAULT, it.skinId)
                assertEquals(palette.key, it.backgroundColor)
                assertEquals(palette.text, it.textColor)
                assertEquals(palette.selection, it.selectionColor)
                assertEquals(palette.selectionText, it.selectionTextColor)
            }
            AppPreference.key_popup_use_custom_color = true
            styles().forEach {
                assertEquals(KeyboardSkinId.DEFAULT, it.skinId)
                assertEquals(AppPreference.key_popup_background_color, it.backgroundColor)
                assertEquals(AppPreference.key_popup_text_color, it.textColor)
                assertNull(it.selectionColor)
                assertNull(it.selectionTextColor)
            }
        }
        select(KeyboardSkinId.DEFAULT)
        AppPreference.key_popup_use_custom_color = false
        styles().forEach { assertNull(it.backgroundColor); assertNull(it.textColor) }
        select(KeyboardSkinId.CUPERTINO_LIGHT)
        val legacy = (read("currentFlickPopupViewStyleSet") as FlickPopupViewStyleSet).cross
        assertEquals(KeyboardSkinId.CUPERTINO_LIGHT, legacy.skinId)
        assertEquals(137, legacy.sizeScalePercent)
        assertNull(legacy.selectionColor)
    }

    @Test fun allKeyboardSkinsPreserveConfiguredPopupSizeScales() {
        val service = IMEService().apply { appPreference = AppPreference }
        fun select(skin: KeyboardSkinId) {
            IMEService::class.java.getDeclaredField("keyboardSkinId").apply {
                isAccessible = true
                set(service, skin)
            }
        }
        fun read(name: String) = IMEService::class.java.getDeclaredMethod(name)
            .apply { isAccessible = true }.invoke(service)

        data class ScaleCase(
            val tenkey: Int,
            val qwertyPreview: Int,
            val qwertyVar: Int,
            val dir: Int,
            val cross: Int,
            val std: Int,
            val tfbi: Int,
        )
        for (case in listOf(
            ScaleCase(145, 130, 125, 140, 135, 120, 152),
            ScaleCase(72, 65, 80, 75, 68, 85, 60),
        )) {
            AppPreference.tenkey_popup_size_scale_percent = case.tenkey
            AppPreference.qwerty_key_preview_popup_size_scale_percent = case.qwertyPreview
            AppPreference.qwerty_variation_popup_size_scale_percent = case.qwertyVar
            AppPreference.flick_directional_popup_size_scale_percent = case.dir
            AppPreference.flick_cross_popup_size_scale_percent = case.cross
            AppPreference.flick_standard_popup_size_scale_percent = case.std
            AppPreference.flick_tfbi_popup_size_scale_percent = case.tfbi

            for (skin in KeyboardSkinId.entries) {
                select(skin)
                val tenkey = read("currentTenKeyPopupViewStyle") as PopupViewStyle
                val qwerty = read("currentQwertyPopupViewStyleSet") as QwertyPopupViewStyleSet
                val flick = read("currentFlickPopupViewStyleSet") as FlickPopupViewStyleSet
                assertEquals("${skin.name} tenkey", case.tenkey, tenkey.sizeScalePercent)
                assertEquals("${skin.name} qwerty preview", case.qwertyPreview, qwerty.keyPreview.sizeScalePercent)
                assertEquals("${skin.name} qwerty variation", case.qwertyVar, qwerty.variation.sizeScalePercent)
                assertEquals("${skin.name} flick directional", case.dir, flick.directional.sizeScalePercent)
                assertEquals("${skin.name} flick cross", case.cross, flick.cross.sizeScalePercent)
                assertEquals("${skin.name} flick standard", case.std, flick.standard.sizeScalePercent)
                assertEquals("${skin.name} flick tfbi", case.tfbi, flick.tfbi.sizeScalePercent)
            }
        }
    }

    @Test fun generatedCopyFitsDexArgumentWordLimit() {
        for (type in listOf(ImePreferencesSnapshot::class.java, ImeKeyboardAppearance::class.java)) {
            val copyDefault = type.declaredMethods.single { it.name == "copy\$default" }
            val words = copyDefault.parameterTypes.fold(0) { words, type ->
                words + if (type == java.lang.Long.TYPE || type == java.lang.Double.TYPE) 2 else 1
            }
            assertTrue("${type.simpleName} copy requires $words argument words (DEX maximum 255)", words <= 255)
        }
    }

    @Test fun defaultReturnsOriginalSnapshot() {
        val saved = ImePreferencesSnapshot.from(AppPreference)
        assertSame(saved, saved.withKeyboardSkinAppearance())
    }

    @Test fun skinsOverrideOnlyAppearanceAndDefaultRestoresCustomSettings() {
        AppPreference.theme_mode = "custom"
        AppPreference.custom_theme_key_color = 0xff765432.toInt()
        val baseline = ImePreferencesSnapshot.from(AppPreference)
        val appearanceFields = setOf("keyboardThemeMode", "customThemeBgColor", "customThemeKeyColor",
            "customThemeQwertySymbolKeymapTextColor", "customThemeSpecialKeyColor", "customThemeKeyTextColor", "customThemeSpecialKeyTextColor",
            "customThemeCandidateTextColor", "customThemeCandidateItemBgColor",
            "customThemeCandidateItemPressedBgColor", "customThemeCandidateEmptyPopupBgColor",
            "customThemeCandidateEmptyPopupTextColor", "customThemeShortcutIconColor",
            "liquidGlassThemePreference", "liquidGlassKeyBlurRadiousPreference",
            "keyboardTouchEffectTypePreference", "customKeyBorderEnablePreference")
        for (id in listOf(KeyboardSkinId.CUPERTINO_LIGHT, KeyboardSkinId.CUPERTINO_DARK,
                KeyboardSkinId.CUPERTINO_CLASSIC, KeyboardSkinId.FEVER)) {
            AppPreference.keyboardSkin = id
            val saved = ImePreferencesSnapshot.from(AppPreference)
            val effective = saved.withKeyboardSkinAppearance()
            assertEquals("custom", effective.keyboardThemeMode)
            assertFalse(effective.liquidGlassThemePreference)
            assertFalse(effective.customKeyBorderEnablePreference)
            val palette = com.kazumaproject.core.ui.skin.KeyboardSkinRegistry.find(id)!!.palette
            assertEquals(palette.text, effective.appearance.customThemeQwertySymbolKeymapTextColor)
            assertEquals(palette.specialKey, effective.customThemeSpecialKeyColor)
            assertEquals(palette.specialText, effective.customThemeSpecialKeyTextColor)
            if (id == KeyboardSkinId.CUPERTINO_CLASSIC) {
                assertEquals(palette.text, effective.customThemeShortcutIconColor)
            }
            ImePreferencesSnapshot::class.java.declaredFields.filter {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.name !in appearanceFields && it.name != "appearance"
            }.forEach { field ->
                field.isAccessible = true
                assertEquals("Input/layout field ${field.name} changed", field.get(saved), field.get(effective))
            }
            ImeKeyboardAppearance::class.java.declaredFields.filter {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.name !in appearanceFields
            }.forEach { field ->
                field.isAccessible = true
                assertEquals("Appearance field ${field.name} changed", field.get(saved.appearance), field.get(effective.appearance))
            }
            assertEquals(0xff765432.toInt(), AppPreference.custom_theme_key_color)
        }
        AppPreference.keyboardSkin = KeyboardSkinId.DEFAULT
        assertEquals(baseline, ImePreferencesSnapshot.from(AppPreference).withKeyboardSkinAppearance())
    }

    @Test fun floatingQwertyRefreshesPopupStyleSetWhenThemeOrScaleChanges() {
        val context = android.view.ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
        )
        val service = org.robolectric.Robolectric.buildService(IMEService::class.java).get().apply {
            appPreference = AppPreference
        }
        val qwertyView = com.kazumaproject.qwerty_keyboard.ui.QWERTYKeyboardView(context)
        val mainBinding = com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding.inflate(
            android.view.LayoutInflater.from(context)
        )
        val skinField = IMEService::class.java.getDeclaredField("keyboardSkinId").apply { isAccessible = true }
        val configuredField = IMEService::class.java.getDeclaredField("isFloatingQwertyConfigured").apply { isAccessible = true }
        val ensureMethod = IMEService::class.java.getDeclaredMethod(
            "ensureFloatingQwertyConfigured",
            com.kazumaproject.qwerty_keyboard.ui.QWERTYKeyboardView::class.java,
            com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding::class.java,
        ).apply { isAccessible = true }
        val previewStyleField = com.kazumaproject.qwerty_keyboard.ui.QWERTYKeyboardView::class.java
            .getDeclaredField("keyPreviewPopupStyle").apply { isAccessible = true }
        val variationStyleField = com.kazumaproject.qwerty_keyboard.ui.QWERTYKeyboardView::class.java
            .getDeclaredField("variationPopupStyle").apply { isAccessible = true }

        // Simulate already-configured floating QWERTY switching skin and popup scales.
        configuredField.setBoolean(service, true)
        AppPreference.qwerty_key_preview_popup_size_scale_percent = 148
        AppPreference.qwerty_variation_popup_size_scale_percent = 132
        skinField.set(service, KeyboardSkinId.FEVER)
        ensureMethod.invoke(service, qwertyView, mainBinding)
        assertEquals(148, (previewStyleField.get(qwertyView) as PopupViewStyle).sizeScalePercent)
        assertEquals(132, (variationStyleField.get(qwertyView) as PopupViewStyle).sizeScalePercent)
        assertEquals(KeyboardSkinId.FEVER, (previewStyleField.get(qwertyView) as PopupViewStyle).skinId)

        // Switching to ISSEN keeps the configured popup scales while updating skin styling.
        skinField.set(service, KeyboardSkinId.ISSEN)
        ensureMethod.invoke(service, qwertyView, mainBinding)
        assertEquals(148, (previewStyleField.get(qwertyView) as PopupViewStyle).sizeScalePercent)
        assertEquals(132, (variationStyleField.get(qwertyView) as PopupViewStyle).sizeScalePercent)
        assertEquals(KeyboardSkinId.DEFAULT, (previewStyleField.get(qwertyView) as PopupViewStyle).skinId)

        // Updating scale without changing theme also refreshes floating QWERTY popup style.
        AppPreference.qwerty_key_preview_popup_size_scale_percent = 74
        AppPreference.qwerty_variation_popup_size_scale_percent = 82
        ensureMethod.invoke(service, qwertyView, mainBinding)
        assertEquals(74, (previewStyleField.get(qwertyView) as PopupViewStyle).sizeScalePercent)
        assertEquals(82, (variationStyleField.get(qwertyView) as PopupViewStyle).sizeScalePercent)
    }
}

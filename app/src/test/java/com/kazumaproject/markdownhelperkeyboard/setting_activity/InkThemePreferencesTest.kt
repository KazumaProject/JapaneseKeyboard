package com.kazumaproject.markdownhelperkeyboard.setting_activity

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.domain.skin.KeyboardSkinId.*
import com.kazumaproject.core.ui.skin.InkPalette
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.SkinFlowSettings
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardVisualStyle
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_theme.KeyboardThemeCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class InkThemePreferencesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var prefs: SharedPreferences

    @Before fun setUp() {
        prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().clear().apply()
        AppPreference.init(context)
    }

    @Test fun oldIdsOpenOneCardWithTheirOwnEffectSettingsAndSurviveSwitchingAway() {
        val presets = listOf(INDIGO_INK, NIGHT_SAKURA, JADE_INK)
        presets.forEachIndexed { i, id ->
            assertEquals(i, SkinFlowSettings.read(prefs, id).motion)
            val key = "skin_flow_${id.preferenceValue}_"
            prefs.edit().putBoolean(key + "inside", i != 1).putBoolean(key + "outside", i != 0)
                .putInt(key + "motion", (i + 2) % 3).putInt(key + "strength", i)
                .putInt(key + "ink_color", 0xffdd305f.toInt() + i).apply()
        }
        val original = prefs.all.filterKeys { it.startsWith("skin_flow_") }
        presets.forEachIndexed { i, id ->
            prefs.edit().putString(KeyboardSkinId.PREFERENCE_KEY, id.preferenceValue).apply()
            AppPreference.init(context)
            val selected = InkThemePreferences.preset(prefs, AppPreference.keyboardSkin)
            assertEquals(id, selected)
            assertEquals(KeyboardThemeCatalog.find(INDIGO_INK), KeyboardThemeCatalog.find(selected))
            assertEquals(SkinFlowSettings(id, i != 1, i != 0, (i + 2) % 3, i, 0xffdd305f.toInt() + i),
                SkinFlowSettings.read(prefs, selected))
            AppPreference.keyboardSkin = SUMIRE_BLOOM
            assertEquals(id, InkThemePreferences.preset(prefs, AppPreference.keyboardSkin))
        }
        assertEquals(original, prefs.all.filterKeys { it.startsWith("skin_flow_") })
    }

    @Test fun editsPreserveSourceAndRefreshOpacityOnReapplyAndRestart() {
        val original = SkinFlowSettings(NIGHT_SAKURA, outside = false, strength = 2)
        original.save(prefs)
        val custom = original.copy(id = INK_CUSTOM)
        val palette = InkPalette.fromPreset(NIGHT_SAKURA).copy(key = 0xff315468.toInt(), keyOpacity = 50)
        InkThemePreferences.apply(prefs, custom, palette)
        val style = KeyboardVisualStyle.read(context)
        assertEquals(128, style.skinKeyAlpha)
        assertEquals(palette.key, style.standardPopupStyle?.backgroundColor)
        assertEquals(palette.text, style.standardPopupStyle?.textColor)
        val changed = palette.copy(keyOpacity = 0)
        InkThemePreferences.apply(prefs, custom, changed)
        assertNotEquals(style, KeyboardVisualStyle.read(context))
        KeyboardSkinRegistry.setCustomInk(InkPalette.fromPreset())
        AppPreference.init(context)
        assertEquals(INK_CUSTOM, AppPreference.keyboardSkin)
        assertEquals(0, KeyboardVisualStyle.read(context).skinKeyAlpha)
        assertEquals(changed, InkThemePreferences.readPalette(prefs))
        assertEquals(custom, SkinFlowSettings.read(prefs, INK_CUSTOM))
        assertEquals(original, SkinFlowSettings.read(prefs, NIGHT_SAKURA))
    }

    @Test fun themeBackupRestoresPaletteAndEffectsAndLegacyFilesLeaveThemIntact() {
        AppPreference.keyboardSkin = JADE_INK
        val legacy = AppPreference.exportCustomThemeToJson()
        val source = SkinFlowSettings(JADE_INK, inside = false, inkColor = 0xffdd305f.toInt())
        source.save(prefs)
        val palette = InkPalette.fromPreset(JADE_INK).copy(keyOpacity = 35)
        val custom = source.copy(id = INK_CUSTOM, motion = 1)
        InkThemePreferences.apply(prefs, custom, palette)
        val saved = AppPreference.exportCustomThemeToJson()
        prefs.edit().clear().apply()
        KeyboardSkinRegistry.setCustomInk(InkPalette.fromPreset())
        AppPreference.importCustomThemeFromJson(saved.byteInputStream())
        assertEquals(INK_CUSTOM, AppPreference.keyboardSkin)
        assertEquals(palette, InkThemePreferences.readPalette(prefs))
        assertEquals(palette.key, KeyboardVisualStyle.read(context).key)
        assertEquals(custom, SkinFlowSettings.read(prefs, INK_CUSTOM))
        AppPreference.importCustomThemeFromJson(legacy.byteInputStream())
        assertEquals(JADE_INK, AppPreference.keyboardSkin)
        assertEquals(source, SkinFlowSettings.read(prefs, JADE_INK))
        assertEquals(palette, InkThemePreferences.readPalette(prefs))
    }
}

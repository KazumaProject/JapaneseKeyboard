package com.kazumaproject.markdownhelperkeyboard.adaptive

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.widget.CompoundButton
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.os.bundleOf
import androidx.core.view.allViews
import androidx.fragment.app.FragmentActivity
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfileCodec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSurfaceKey
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVisualStyle
import com.kazumaproject.adaptive_keyboard.view.AdaptiveLayoutEditorView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveTenKeyView
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.custom_keyboard.data.KeyboardInputMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateCorrectionPolicy
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.QwertyEnglishDirectInputPolicy
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_layout_edit.KeyboardLayoutEditTarget
import com.kazumaproject.markdownhelperkeyboard.ime_service.resolveKeyboardDisplay
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.isTenKeyFamily
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardKeyPresentation
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdaptiveKeyboardIntegrationTest {

    private fun withFreshPreferences(test: (Context) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().clear().commit()
        AppPreference.init(context)
        try {
            test(context)
        } finally {
            prefs.edit().clear().commit()
        }
    }

    @Test
    @Config(qualifiers = "notnight")
    fun habitReportHeaderUsesTheKeyboardTextColorOnADarkCustomBackground() = withFreshPreferences {
        AppPreference.theme_mode = "custom"
        AppPreference.custom_theme_bg_color = Color.BLACK
        AppPreference.custom_theme_key_color = Color.DKGRAY
        AppPreference.custom_theme_key_text_color = Color.WHITE
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_MarkdownKeyboard)
            for (kind in AdaptiveLayoutKind.entries) {
                val fragment = FitHabitReportFragment().apply {
                    ReflectionHelpers.setField(this, "injected", true)
                    arguments = bundleOf(BaseFitPreferenceFragment.ARG_LAYOUT_KIND to kind.name)
                }
                activity.supportFragmentManager.beginTransaction().replace(android.R.id.content, fragment).commitNow()
                val root = fragment.requireView()
                val background = (root.background as ColorDrawable).color
                assertEquals(Color.BLACK, background)
                val profile = AdaptivePreferences(activity).activeProfile(kind, AdaptiveSurfaceKey.PORTRAIT)
                val header = root.allViews.filterIsInstance<TextView>()
                    .single { it.text == activity.getString(R.string.fit_report_header, profile.name) }
                assertEquals(
                    "contrast = ${ColorUtils.calculateContrast(header.currentTextColor, background)}",
                    Color.WHITE,
                    header.currentTextColor,
                )
            }
        }
    }

    @Test
    fun editorSwapSwitchDefaultsOnAndPersistsSeparatelyForEachLayout() = withFreshPreferences {
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_MarkdownKeyboard)
            fun openEditor(kind: AdaptiveLayoutKind, expected: Boolean): CompoundButton {
                val fragment = FitLayoutEditorFragment().apply {
                    ReflectionHelpers.setField(this, "injected", true)
                    arguments = bundleOf(BaseFitPreferenceFragment.ARG_LAYOUT_KIND to kind.name)
                }
                activity.supportFragmentManager.beginTransaction().replace(android.R.id.content, fragment).commitNow()
                val views = fragment.requireView().allViews
                val toggle = views.filterIsInstance<CompoundButton>().single()
                val editor = views.filterIsInstance<AdaptiveLayoutEditorView>().single()
                assertEquals(expected, toggle.isChecked)
                assertEquals(expected, editor.swapOnDropEnabled)
                return toggle
            }

            openEditor(AdaptiveLayoutKind.TENKEY, expected = true).performClick()
            openEditor(AdaptiveLayoutKind.QWERTY, expected = true)
            openEditor(AdaptiveLayoutKind.TENKEY, expected = false).performClick()
            openEditor(AdaptiveLayoutKind.TENKEY, expected = true)
        }
    }

    @Test
    fun fitTenkeySwitchesCenterGuideAndSmallKeySizesWithInputMode() = withFreshPreferences { context ->
        fun save(mode: KeyboardInputMode, center: Float, guide: Float, small: Float?) {
            AppPreference.setModeKeySize("tenkey", mode, false, center)
            AppPreference.setModeKeySize("tenkey", mode, true, guide)
            AppPreference.setTenkeySmallKeySize(mode, small)
        }
        save(KeyboardInputMode.HIRAGANA, 25f, 9f, 17f)
        save(KeyboardInputMode.ENGLISH, 19f, 11f, 21f)
        save(KeyboardInputMode.SYMBOLS, 23f, 13f, null)
        AppPreference.tenkey_keymap_guide_layout = true
        AppPreference.tenkey_keymap_guide_english = false
        AppPreference.tenkey_keymap_guide_number = true
        val view = AdaptiveTenKeyView(context)
        KeyboardKeyPresentation.adaptiveTenkey(view)

        fun verify(mode: InputMode, center: Float, guide: Float, small: Float, guidesEnabled: Boolean) {
            view.inputMode = mode
            val appearance = view.keyAppearance
            assertEquals(mode, appearance.inputMode)
            assertEquals(center, requireNotNull(appearance.keyTextSizeSp), 0f)
            assertEquals(guide, requireNotNull(appearance.guideTextSizeSp), 0f)
            assertEquals(small, requireNotNull(appearance.smallKeyTextSizeSp), 0f)
            assertEquals(guidesEnabled, appearance.showFlickGuide)
        }
        verify(InputMode.ModeJapanese, 25f, 9f, 17f, true)
        verify(InputMode.ModeEnglish, 19f, 11f, 21f, false)
        // Without its own size override, the bracket key follows the number key size.
        verify(InputMode.ModeNumber, 23f, 13f, 23f, true)
        verify(InputMode.ModeJapanese, 25f, 9f, 17f, true)
    }

    @Test
    fun fitTenkeyReappliesStateAndSideKeyPreferencesToTheSameView() = withFreshPreferences { context ->
        val view = AdaptiveTenKeyView(context)
        AppPreference.tenkey_use_three_state_keyboard_preference = false
        AppPreference.tenkey_number_symbol_key_gap_preference = 7
        AppPreference.tenkey_symbol_switch_key_scale_percent = 135
        AppPreference.tenkey_show_language_button_preference = false
        KeyboardKeyPresentation.adaptiveTenkey(view)
        assertFalse(view.keyAppearance.useThreeStateKeyboard)
        assertEquals(7, view.keyAppearance.numberSymbolKeyGapDp)
        assertEquals(135, view.keyAppearance.tenKeyScales.symbolKeyPercent)
        assertEquals("123", view.resolveKeyLabelForTesting(AdaptivePresets.KEY_ID_NUMBER))
        assertEquals("小ﾞﾟ", view.resolveKeyLabelForTesting(AdaptivePresets.KEY_ID_DAKUTEN))

        AppPreference.tenkey_use_three_state_keyboard_preference = true
        AppPreference.tenkey_show_language_button_preference = true
        KeyboardKeyPresentation.adaptiveTenkey(view)
        assertTrue(view.keyAppearance.useThreeStateKeyboard)
        assertNull(view.resolveKeyLabelForTesting(AdaptivePresets.KEY_ID_NUMBER))
        assertEquals("🌐", view.resolveKeyLabelForTesting(AdaptivePresets.KEY_ID_DAKUTEN))
    }

    @Test
    fun fitQwertyUsesQwertyLetterGuideSpecialAndIconSizesInBothModes() = withFreshPreferences { context ->
        AppPreference.qwerty_key_text_size = 22f
        AppPreference.qwerty_symbol_keymap_text_size = 10f
        AppPreference.qwerty_special_key_text_size = 15f
        AppPreference.qwerty_special_key_icon_size = 26f
        val view = AdaptiveQwertyView(context)
        for (romaji in listOf(true, false)) {
            view.romajiMode = romaji
            KeyboardKeyPresentation.adaptiveQwerty(view)
            val appearance = view.keyAppearance
            assertEquals(if (romaji) InputMode.ModeJapanese else InputMode.ModeEnglish, appearance.inputMode)
            assertEquals(22f, requireNotNull(appearance.keyTextSizeSp), 0f)
            assertEquals(10f, requireNotNull(appearance.guideTextSizeSp), 0f)
            assertEquals(15f, appearance.specialKeyTextSizeSp, 0f)
            assertEquals(26f, appearance.specialIconSizeDp, 0f)
        }
    }

    @Test
    fun keyboardTypesAndPoliciesWireTenkeyAndQwertySeparately() {
        assertTrue(KeyboardType.ADAPTIVE_TENKEY.isTenKeyFamily)
        assertFalse(KeyboardType.ADAPTIVE_QWERTY.isTenKeyFamily)

        assertEquals(
            KeyboardLayoutEditTarget.AdaptiveTenKey,
            KeyboardLayoutEditTarget.from(TenKeyQWERTYMode.AdaptiveTenKey),
        )
        assertEquals(
            KeyboardLayoutEditTarget.AdaptiveQwerty,
            KeyboardLayoutEditTarget.from(TenKeyQWERTYMode.AdaptiveQwerty),
        )

        val tenkeyOrder = listOf(KeyboardType.TENKEY, KeyboardType.ADAPTIVE_TENKEY, KeyboardType.ADAPTIVE_QWERTY)
        val res1 = resolveKeyboardDisplay(KeyboardType.ADAPTIVE_TENKEY, tenkeyOrder)
        assertEquals(KeyboardType.ADAPTIVE_TENKEY, res1.resolvedKeyboard)
        val res2 = resolveKeyboardDisplay(KeyboardType.ADAPTIVE_QWERTY, tenkeyOrder)
        assertEquals(KeyboardType.ADAPTIVE_QWERTY, res2.resolvedKeyboard)

        val tkCorr = CandidateCorrectionPolicy.resolve(
            queryMode = CandidateQueryMode.PREDICTION,
            keyboardMode = TenKeyQWERTYMode.AdaptiveTenKey,
            omissionEnabled = true,
            japaneseFlickEnabled = true,
            englishQwertyEnabled = true,
            qwertyRomajiMode = false,
        )
        assertTrue(tkCorr.japaneseFlickEnabled)
        assertFalse(tkCorr.englishQwertyEnabled)

        val qwEnCorr = CandidateCorrectionPolicy.resolve(
            queryMode = CandidateQueryMode.PREDICTION,
            keyboardMode = TenKeyQWERTYMode.AdaptiveQwerty,
            omissionEnabled = true,
            japaneseFlickEnabled = true,
            englishQwertyEnabled = true,
            qwertyRomajiMode = false,
        )
        assertFalse(qwEnCorr.japaneseFlickEnabled)
        assertTrue(qwEnCorr.englishQwertyEnabled)

        assertTrue(
            QwertyEnglishDirectInputPolicy.shouldForceDirectCommit(
                preferenceEnabled = true,
                qwertyMode = TenKeyQWERTYMode.AdaptiveQwerty,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = false,
            ),
        )
        assertFalse(
            QwertyEnglishDirectInputPolicy.shouldForceDirectCommit(
                preferenceEnabled = true,
                qwertyMode = TenKeyQWERTYMode.AdaptiveQwerty,
                inputMode = InputMode.ModeEnglish,
                currentQwertyRomajiModeForSession = true,
            ),
        )
    }

    @Test
    fun exportImportRetainsEditedPresetsAndAllCustomProfilesAtCapacity() {
        val prefs = AdaptivePreferences(ApplicationProvider.getApplicationContext())
        val kind = AdaptiveLayoutKind.QWERTY
        prefs.resetAllLearningData(kind)
        val edited = prefs.allProfiles(kind).first().copy(locked = true)
        prefs.saveProfile(edited)
        repeat(AdaptivePreferences.MAX_CUSTOM_PROFILES) { prefs.createCustomProfile(kind, "Custom $it") }
        val expected = prefs.allProfiles(kind).associate { it.id to it.locked }
        val json = prefs.exportProfilesJson(kind)

        prefs.resetAllLearningData(kind)
        val count = prefs.importProfilesJson(kind, json)

        assertEquals(expected.size, count)
        assertEquals(expected, prefs.allProfiles(kind).associate { it.id to it.locked })
    }

    @Test
    fun importAtCapacityUpdatesMatchingIdsAndRejectsOverflowWithoutChangingLocalLayouts() {
        val prefs = AdaptivePreferences(ApplicationProvider.getApplicationContext())
        val kind = AdaptiveLayoutKind.QWERTY
        prefs.resetAllLearningData(kind)
        val local = List(AdaptivePreferences.MAX_CUSTOM_PROFILES) { prefs.createCustomProfile(kind, "Custom $it") }
        val active = local.first()
        prefs.setActiveProfileId(kind, AdaptiveSurfaceKey.PORTRAIT, active.id)
        val update = active.copy(locked = true)
        val overflow = AdaptiveProfileCodec.encodeProfiles(listOf(update, active.copy(id = "new_layout")))
        val before = prefs.allProfiles(kind)

        assertEquals(AdaptivePreferences.IMPORT_CAPACITY_EXCEEDED, prefs.importProfilesJson(kind, overflow))
        assertEquals(before, prefs.allProfiles(kind))
        assertEquals(active.id, prefs.activeProfile(kind, AdaptiveSurfaceKey.PORTRAIT).id)
        assertEquals(1, prefs.importProfilesJson(kind, AdaptiveProfileCodec.encodeProfile(update)))
        assertTrue(prefs.activeProfile(kind, AdaptiveSurfaceKey.PORTRAIT).locked)
        assertEquals(before.map { it.id }.toSet(), prefs.allProfiles(kind).map { it.id }.toSet())
    }

    @Test
    fun legacyAutoLearningPreferencesDoNotEnableLayoutChanges() = withFreshPreferences { context ->
        val storage = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        val prefs = AdaptivePreferences(context)
        for (kind in AdaptiveLayoutKind.entries) {
            val prefix = "fit_" + kind.name.lowercase()
            storage.edit()
                .putBoolean("${prefix}_auto_adapt", true)
                .putBoolean("${prefix}_correction_supervised", true)
                .putBoolean("${prefix}_grip_auto_detect", true)
                .apply()
            val settings = prefs.settings(kind)
            assertFalse(settings.autoAdaptEnabled)
            assertFalse(settings.correctionSupervisedEnabled)
            assertFalse(settings.gripAutoDetectEnabled)
        }
    }

    @Test
    fun adaptivePreferencesIsolateTenkeyAndQwertySettingsAndSurfaces() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = AdaptivePreferences(ctx)
        prefs.resetAllLearningData(AdaptiveLayoutKind.TENKEY)
        prefs.resetAllLearningData(AdaptiveLayoutKind.QWERTY)

        // Independent settings between Fit (12-Key) and Fit (QWERTY)
        val tkSettings = prefs.settings(AdaptiveLayoutKind.TENKEY).copy(
            visualStyle = AdaptiveVisualStyle.ORGANIC_FULL,
            cornerRadiusDp = 6f,
        )
        val qwSettings = prefs.settings(AdaptiveLayoutKind.QWERTY).copy(
            visualStyle = AdaptiveVisualStyle.STEALTH,
            cornerRadiusDp = 2f,
            qwertyDefaultRomaji = false,
        )
        prefs.saveSettings(AdaptiveLayoutKind.TENKEY, tkSettings)
        prefs.saveSettings(AdaptiveLayoutKind.QWERTY, qwSettings)

        assertEquals(AdaptiveVisualStyle.ORGANIC_FULL, prefs.settings(AdaptiveLayoutKind.TENKEY).visualStyle)
        assertEquals(6, prefs.settings(AdaptiveLayoutKind.TENKEY).cornerRadiusDp.toInt())
        assertEquals(AdaptiveVisualStyle.STEALTH, prefs.settings(AdaptiveLayoutKind.QWERTY).visualStyle)
        assertEquals(2, prefs.settings(AdaptiveLayoutKind.QWERTY).cornerRadiusDp.toInt())
        assertFalse(prefs.settings(AdaptiveLayoutKind.QWERTY).qwertyDefaultRomaji)

        // Separate active profile per surface (portrait vs landscape vs floating)
        val tkProfiles = prefs.allProfiles(AdaptiveLayoutKind.TENKEY)
        assertTrue(tkProfiles.size >= 4)
        prefs.setActiveProfileId(AdaptiveLayoutKind.TENKEY, AdaptiveSurfaceKey.PORTRAIT, tkProfiles[0].id)
        prefs.setActiveProfileId(AdaptiveLayoutKind.TENKEY, AdaptiveSurfaceKey.LANDSCAPE, tkProfiles[2].id)
        assertEquals(tkProfiles[0].id, prefs.activeProfile(AdaptiveLayoutKind.TENKEY, AdaptiveSurfaceKey.PORTRAIT).id)
        assertEquals(tkProfiles[2].id, prefs.activeProfile(AdaptiveLayoutKind.TENKEY, AdaptiveSurfaceKey.LANDSCAPE).id)
        assertNotEquals(
            prefs.activeProfile(AdaptiveLayoutKind.TENKEY, AdaptiveSurfaceKey.PORTRAIT).id,
            prefs.activeProfile(AdaptiveLayoutKind.TENKEY, AdaptiveSurfaceKey.LANDSCAPE).id,
        )

        // Export & import JSON round-trip
        val json = prefs.exportProfilesJson(AdaptiveLayoutKind.TENKEY)
        val importedCount = prefs.importProfilesJson(AdaptiveLayoutKind.TENKEY, json)
        assertTrue(importedCount >= 4)

        // Learned geometry must survive while stale legacy-key-set profiles are safely filtered
        val learned = tkProfiles[0].copy(
            habitSummary = tkProfiles[0].habitSummary.copy(totalSamples = 42),
        )
        prefs.saveProfile(learned)
        val reloaded = prefs.allProfiles(AdaptiveLayoutKind.TENKEY).first { it.id == learned.id }
        assertEquals(42, reloaded.habitSummary.totalSamples)

        // Repeated custom profile imports must stay bounded by MAX_CUSTOM_PROFILES
        repeat(AdaptivePreferences.MAX_CUSTOM_PROFILES + 4) { idx ->
            prefs.createCustomProfile(AdaptiveLayoutKind.TENKEY, "Custom $idx")
        }
        val customCount = prefs.allProfiles(AdaptiveLayoutKind.TENKEY).count { !it.builtIn }
        assertTrue("Custom profile count ($customCount) must stay <= ${AdaptivePreferences.MAX_CUSTOM_PROFILES}", customCount <= AdaptivePreferences.MAX_CUSTOM_PROFILES)

        // Corrupt JSON import must return 0 safely
        assertEquals(0, prefs.importProfilesJson(AdaptiveLayoutKind.TENKEY, "{not valid json"))
    }
}

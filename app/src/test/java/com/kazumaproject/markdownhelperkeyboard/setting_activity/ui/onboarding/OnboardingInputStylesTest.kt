package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.onboarding

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.keyboard_size.KeyboardSurfaceSizePreferences
import com.kazumaproject.markdownhelperkeyboard.setting_activity.keyboard_size.KeyboardSurfaceSizeTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OnboardingInputStylesTest {
    private lateinit var prefs: SharedPreferences
    private lateinit var store: DictionaryOverrideStore
    private lateinit var applier: UsabilityOnboardingApplier

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().clear().commit()
        context.getSharedPreferences("dictionary_override_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        AppPreference.init(context)
        store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        applier = UsabilityOnboardingApplier(AppPreference, prefs, store)
        AppPreference.keyboard_order = listOf(KeyboardType.QWERTY, KeyboardType.CUSTOM)
        store.setOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_PLACE, true)
        store.setOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_STATION, false)
    }

    @Test
    fun fitPresetsStartWithTheChosenLayoutWithoutCreatingCalibrationProfiles() {
        checkTrial(OnboardingPresetId.FIT_TENKEY, KeyboardType.ADAPTIVE_TENKEY) {
            assertFalse(prefs.contains("fit_tenkey_profiles_v1"))
        }
        checkTrial(OnboardingPresetId.FIT_QWERTY, KeyboardType.ADAPTIVE_QWERTY) {
            assertFalse(prefs.contains("fit_qwerty_profiles_v1"))
        }
    }

    @Test
    fun fitOnlyChangesKeyboardOrderUnlessHeightIsExplicitlyEdited() {
        val sizes = KeyboardSurfaceSizePreferences(prefs)
        val fit = KeyboardSurfaceSizeTarget.ADAPTIVE_QWERTY
        val other = KeyboardSurfaceSizeTarget.ADAPTIVE_TENKEY
        val original = sizes.read(fit, landscape = false).copy(heightDp = 202)
        sizes.save(fit, landscape = false, value = original)
        val otherSize = sizes.read(other, landscape = false)
        val current = applier.readCurrentDraft(isTablet = false, isNightMode = false, isRerankerSupported = false)
        val style = UsabilityOnboardingDraft.preset(OnboardingPresetId.FIT_QWERTY, current = current)
        assertEquals(listOf(KeyboardType.ADAPTIVE_QWERTY) + current.keyboards, style.keyboards)
        assertEquals(setOf(OnboardingOption.KEYBOARDS), style.optionsToApply)

        val snapshot = applier.captureSnapshot()
        val tall = style.editing(OnboardingOption.HEIGHT).copy(heightPreset = OnboardingHeightPreset.TALL)
        applier.applyDraft(tall, isTablet = false, isRerankerSupported = false, markCompleted = false)
        assertEquals(tall.heightPreset.heightDp, sizes.read(fit, landscape = false).heightDp)
        assertEquals(otherSize, sizes.read(other, landscape = false))
        applier.restoreSnapshot(snapshot)
        assertEquals(original, sizes.read(fit, landscape = false))
    }

    @Test
    fun romajiStartsWithTheNumberRowVisible() {
        AppPreference.qwerty_show_number_buttons = false
        checkTrial(OnboardingPresetId.ROMAJI_NUMBER, KeyboardType.ROMAJI) {
            assertEquals(true, AppPreference.qwerty_show_number_buttons)
        }
    }

    @Test
    fun cursorKeysUseRegularKanaWithMultiTap() {
        AppPreference.sumire_keyboard_style = "circle"
        AppPreference.flick_input_only_preference = true
        checkTrial(OnboardingPresetId.CURSOR_KANA, KeyboardType.SUMIRE) {
            assertEquals("switch-mode-effective", AppPreference.sumire_input_method)
            assertEquals("default", AppPreference.sumire_keyboard_style)
            assertEquals(false, AppPreference.flick_input_only_preference)
        }
    }

    @Test
    fun emojiFlickEnablesOppositeWidthSpaceOnLeftFlick() {
        AppPreference.emoji_candidate_enable_preference = false
        AppPreference.emoticon_candidate_enable_preference = false
        AppPreference.tenkey_space_flick_preference = false
        checkTrial(OnboardingPresetId.EMOJI_FLICK, KeyboardType.TENKEY) {
            assertEquals(true, AppPreference.flick_input_only_preference)
            assertTrue(AppPreference.emoji_candidate_enable_preference)
            assertTrue(AppPreference.emoticon_candidate_enable_preference)
            assertEquals(true, AppPreference.space_hankaku_preference)
            assertTrue(AppPreference.tenkey_space_flick_preference)
        }
    }

    @Test
    fun readingFlickTurnsOffBothHigherPriorityConversionModes() {
        AppPreference.live_conversion_preference = true
        AppPreference.bunsetsu_separation_preference = true
        checkTrial(OnboardingPresetId.READING_FLICK, KeyboardType.TENKEY) {
            assertEquals(true, AppPreference.flick_input_only_preference)
            assertTrue(AppPreference.conversion_keep_composing_text_preference)
            assertEquals(false, AppPreference.live_conversion_preference)
            assertFalse(AppPreference.bunsetsu_separation_preference)
        }
    }

    @Test
    fun azooKeyUsesSeparateModeKeysAndIntegratedToolbarWithImmediateLiveConversion() {
        AppPreference.sumire_keyboard_style = "circle"
        AppPreference.shortcut_toolbar_visibility_preference = false
        AppPreference.shortcut_toolbar_integrated_in_suggestion_preference = false
        AppPreference.candidate_column_preference = "2"
        AppPreference.live_conversion_start_length_preference = 3
        checkTrial(OnboardingPresetId.AZOOKEY, KeyboardType.SUMIRE) {
            assertEquals("flick", AppPreference.sumire_input_method)
            assertEquals("default", AppPreference.sumire_keyboard_style)
            assertTrue(AppPreference.shortcut_toolbar_visibility_preference)
            assertTrue(AppPreference.shortcut_toolbar_integrated_in_suggestion_preference)
            assertEquals(true, AppPreference.live_conversion_preference)
            assertEquals(1, AppPreference.live_conversion_start_length_preference)
            assertEquals("1", AppPreference.candidate_column_preference)
        }
    }

    @Test
    fun stylesKeepAddedKeyboardsAndIndependentPreferencesWhenSwitching() {
        AppPreference.keyboard_order = listOf(KeyboardType.MORSE, KeyboardType.CUSTOM, KeyboardType.TENKEY)
        AppPreference.vibration_preference = false
        AppPreference.qwerty_glide_input_preference = false
        AppPreference.qwerty_romaji_glide_input_preference = true
        val current = applier.readCurrentDraft(isTablet = false, isNightMode = false, isRerankerSupported = false)
        OnboardingPresetId.inputStyles.forEach { id ->
            val style = UsabilityOnboardingDraft.preset(id, current = current)
            assertEquals(id, style.normalized(false, false).selectedPreset)
            assertTrue(style.keyboards.containsAll(current.keyboards))
            assertEquals(style.keyboards.distinct(), style.keyboards)
            applier.applyDraft(style, isTablet = false, isRerankerSupported = false, markCompleted = true)
            assertEquals(false, AppPreference.vibration_preference)
            assertFalse(AppPreference.qwerty_glide_input_preference)
            assertTrue(AppPreference.qwerty_romaji_glide_input_preference)
            assertEquals(0, AppPreference.save_last_used_keyboard_position_preference)
        }
    }

    @Test
    fun changingSkinBeforeTrialStillSelectsTheInputStyleKeyboard() {
        AppPreference.save_last_used_keyboard_enable_preference = true
        AppPreference.save_last_used_keyboard_position_preference = 0
        val current = applier.readCurrentDraft(isTablet = false, isNightMode = false, isRerankerSupported = false)
        val edited = UsabilityOnboardingDraft.preset(OnboardingPresetId.ROMAJI_NUMBER, current = current)
            .editing(OnboardingOption.SKIN)
            .copy(skinId = OnboardingSkinChoice.SIMPLE_LIGHT.skinId)
            .normalized(isTablet = false, isNightMode = false)
        assertEquals(OnboardingPresetId.CUSTOM, edited.selectedPreset)
        val restored = UsabilityOnboardingDraft.fromBundle(edited.toBundle(), isTablet = false, isNightMode = false)
        applier.applyDraft(restored, isTablet = false, isRerankerSupported = false, markCompleted = false)

        val selected = AppPreference.keyboard_order[AppPreference.save_last_used_keyboard_position_preference]
        assertEquals(restored.primaryKeyboardType(), selected)
    }

    private fun checkTrial(
        id: OnboardingPresetId,
        keyboard: KeyboardType,
        checkSettings: () -> Unit,
    ) {
        assertTrue(id in OnboardingPresetId.selectable)
        val original = UsabilityOnboardingDraft.preset(id)
        val draft = UsabilityOnboardingDraft.fromBundle(original.toBundle(), isTablet = false, isNightMode = false)
        assertEquals(original, draft)
        assertEquals(id, draft.normalized(isTablet = false, isNightMode = false).selectedPreset)
        assertEquals(keyboard, draft.primaryKeyboardType())
        assertTrue(draft.packsToApply.isEmpty())
        assertFalse(OnboardingOption.HEIGHT in draft.optionsToApply)

        val sizes = KeyboardSurfaceSizePreferences(prefs)
        val target = KeyboardSurfaceSizeTarget.valueOf(keyboard.name)
        val size = sizes.read(target, landscape = false).copy(heightDp = 257)
        sizes.save(target, landscape = false, value = size)
        val before = prefs.all.toMap()
        val snapshot = applier.captureSnapshot()
        applier.applyDraft(draft, isTablet = false, isRerankerSupported = true, markCompleted = false)

        assertEquals(keyboard, AppPreference.keyboard_order.first())
        checkSettings()
        assertEquals(size, sizes.read(target, landscape = false))
        assertTrue(store.isOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_PLACE))
        assertFalse(store.isOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_STATION))
        assertFalse(AppPreference.usability_onboarding_completed_preference)

        applier.restoreSnapshot(snapshot)
        assertEquals(before, prefs.all)
    }
}

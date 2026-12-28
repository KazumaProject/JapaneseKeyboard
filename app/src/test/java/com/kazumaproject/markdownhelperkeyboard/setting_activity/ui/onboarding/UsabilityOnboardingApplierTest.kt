package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.onboarding

import android.content.Context
import android.os.Bundle
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.ClassifiedDictionaries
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UsabilityOnboardingApplierTest {

    private lateinit var context: Context
    private lateinit var store: DictionaryOverrideStore
    private lateinit var applier: UsabilityOnboardingApplier

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        context.getSharedPreferences("dictionary_override_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        AppPreference.init(context)
        store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        applier = UsabilityOnboardingApplier(
            appPreference = AppPreference,
            sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context),
            dictionaryOverrideStore = store,
        )
    }

    @Test
    fun toolbarMultifunctionPresetAppliesExpectedPreferences() {
        val draft = UsabilityOnboardingDraft.preset(
            id = OnboardingPresetId.TOOLBAR_MULTIFUNCTION,
            isTablet = false,
            isNightMode = false,
        )
        applier.applyDraft(
            draft = draft,
            isTablet = false,
            isRerankerSupported = true,
            markCompleted = true,
        )

        assertEquals(listOf(KeyboardType.TENKEY, KeyboardType.QWERTY), AppPreference.keyboard_order)
        assertEquals(true, AppPreference.tenkey_qwerty_switch_number_layout)
        assertEquals(false, AppPreference.flick_input_only_preference)
        assertEquals(600, AppPreference.time_same_pronounce_typing_preference)
        assertTrue(AppPreference.conversion_key_swipe_cursor_move_preference)
        assertTrue(AppPreference.delete_key_left_flick_preference)
        assertEquals(false, AppPreference.live_conversion_preference)
        assertTrue(AppPreference.zero_query_suggestion_preference)
        assertEquals("1", AppPreference.candidate_column_preference)
        assertFalse(AppPreference.candidate_tab_preference)
        assertTrue(AppPreference.shortcut_toolbar_visibility_preference)
        assertTrue(AppPreference.shortcut_toolbar_integrated_in_suggestion_preference)
        assertEquals(true, AppPreference.vibration_preference)
        assertEquals(false, AppPreference.key_sound_preference)
        assertEquals(KeyboardSkinId.DEFAULT, AppPreference.keyboardSkin)
        assertTrue(AppPreference.usability_onboarding_completed_preference)

        OnboardingDictionaryPack.PLACES.categories.forEach {
            assertTrue("Expected PLACES category $it enabled", store.isOptionalBundledEnabled(it))
        }
        OnboardingDictionaryPack.PEOPLE.categories.forEach {
            assertTrue("Expected PEOPLE category $it enabled", store.isOptionalBundledEnabled(it))
        }
        OnboardingDictionaryPack.ENTAME.categories.forEach {
            assertFalse("Expected ENTAME category $it disabled", store.isOptionalBundledEnabled(it))
        }
    }

    @Test
    fun simpleFlickPresetAppliesCleanFlickAndRespectsNightMode() {
        val lightDraft = UsabilityOnboardingDraft.preset(
            id = OnboardingPresetId.SIMPLE_FLICK,
            isTablet = false,
            isNightMode = false,
        )
        applier.applyDraft(lightDraft, isTablet = false, isRerankerSupported = true, markCompleted = true)

        assertEquals(true, AppPreference.tenkey_qwerty_switch_number_layout)
        assertEquals(true, AppPreference.flick_input_only_preference)
        assertFalse(AppPreference.shortcut_toolbar_visibility_preference)
        assertFalse(AppPreference.shortcut_toolbar_integrated_in_suggestion_preference)
        assertEquals(false, AppPreference.vibration_preference)
        assertEquals(false, AppPreference.key_sound_preference)
        assertTrue(AppPreference.conversion_key_swipe_cursor_move_preference)
        assertEquals(KeyboardSkinId.CUPERTINO_LIGHT, AppPreference.keyboardSkin)

        val darkDraft = UsabilityOnboardingDraft.preset(
            id = OnboardingPresetId.SIMPLE_FLICK,
            isTablet = false,
            isNightMode = true,
        )
        applier.applyDraft(darkDraft, isTablet = false, isRerankerSupported = true, markCompleted = false)
        assertEquals(KeyboardSkinId.CUPERTINO_DARK, AppPreference.keyboardSkin)
    }

    @Test
    fun liveFastPresetAppliesLiveConversionTwoColumnsAndSumireBloom() {
        val draft = UsabilityOnboardingDraft.preset(
            id = OnboardingPresetId.LIVE_FAST,
            isTablet = false,
            isNightMode = false,
        )
        applier.applyDraft(draft, isTablet = false, isRerankerSupported = true, markCompleted = true)

        assertEquals(true, AppPreference.live_conversion_preference)
        assertEquals(2, AppPreference.live_conversion_start_length_preference)
        assertEquals(true, AppPreference.live_conversion_candidate_yomi_preference)
        assertEquals("2", AppPreference.candidate_column_preference)
        assertEquals(true, AppPreference.flick_input_only_preference)
        assertEquals(OnboardingFlickSensitivity.LIGHT.preferenceValue, AppPreference.flick_sensitivity_preference)
        assertEquals(KeyboardSkinId.SUMIRE_BLOOM, AppPreference.keyboardSkin)
        OnboardingDictionaryPack.NET_TRENDS.categories.forEach {
            assertTrue(store.isOptionalBundledEnabled(it))
        }
    }

    @Test
    fun untouchedCustomDictionariesHeightAndKeyboardsArePreservedForExistingUsers() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val sizePrefs = KeyboardSurfaceSizePreferences(prefs)
        val customSize = sizePrefs.read(KeyboardSurfaceSizeTarget.TENKEY, landscape = false)
            .copy(heightDp = 242, widthPercent = 94)
        sizePrefs.save(KeyboardSurfaceSizeTarget.TENKEY, landscape = false, value = customSize)

        AppPreference.keyboard_order = listOf(KeyboardType.TENKEY, KeyboardType.CUSTOM)
        store.setOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_FACILITY_HERITAGE_CASTLE, true)
        store.setOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_PLACE, true)
        store.setOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_STATION, false)

        val current = applier.readCurrentDraft(
            isTablet = false,
            isNightMode = false,
            isRerankerSupported = true,
        )
        assertTrue(current.packsToApply.isEmpty())
        assertTrue(current.optionsToApply.isEmpty())

        val edited = current.editing(OnboardingOption.LIVE_CONVERSION)
            .editing(OnboardingOption.LIVE_START_LENGTH)
            .copy(liveConversion = true, liveStartLength = 3)
        applier.applyDraft(edited, isTablet = false, isRerankerSupported = true, markCompleted = true)

        assertEquals(true, AppPreference.live_conversion_preference)
        assertEquals(3, AppPreference.live_conversion_start_length_preference)
        assertEquals(listOf(KeyboardType.TENKEY, KeyboardType.CUSTOM), AppPreference.keyboard_order)
        assertEquals(242, sizePrefs.read(KeyboardSurfaceSizeTarget.TENKEY, landscape = false).heightDp)
        assertEquals(94, sizePrefs.read(KeyboardSurfaceSizeTarget.TENKEY, landscape = false).widthPercent)
        assertTrue(store.isOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_FACILITY_HERITAGE_CASTLE))
        assertTrue(store.isOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_PLACE))
        assertFalse(store.isOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_STATION))
    }

    @Test
    fun editingOnlyTheFlickShapePreservesTheExactStudioSensitivity() {
        AppPreference.flick_sensitivity_preference = 55
        val initial = applier.readCurrentDraft(false, false, true)
        val draft = UsabilityOnboardingDraft.fromBundle(initial.toBundle(), false, false)
        assertEquals(55, draft.effectiveFlickSensitivity())

        val edited = draft.editing(OnboardingOption.FLICK_SENSITIVITY)
            .editing(OnboardingOption.FLICK_CUSTOMIZATION)
            .copy(
                flickSensitivityValue = draft.effectiveFlickSensitivity(),
                flickThresholdShape = FlickThresholdShape.Diamond,
            )
        applier.applyDraft(edited, isTablet = false, isRerankerSupported = true, markCompleted = true)
        assertEquals(55, AppPreference.flick_sensitivity_preference)
        assertEquals(FlickThresholdShape.Diamond.preferenceValue, AppPreference.flick_threshold_shape_preference)
    }

    @Test
    fun savingAnExistingDraftPreservesIndependentSettingsAndRawValues() {
        AppPreference.keyboard_order = listOf(KeyboardType.SUMIRE, KeyboardType.QWERTY)
        AppPreference.tenkey_keymap_guide_layout = false
        AppPreference.sumire_keymap_guide_japanese = true
        AppPreference.flick_sensitivity_preference = 150
        AppPreference.live_conversion_start_length_preference = 9
        AppPreference.time_same_pronounce_typing_preference = 75
        AppPreference.qwerty_glide_input_preference = true
        AppPreference.qwerty_romaji_glide_input_preference = false
        AppPreference.emoji_candidate_enable_preference = true
        AppPreference.emoticon_candidate_enable_preference = false
        AppPreference.omission_search_preference = true
        AppPreference.enable_typo_correction_japanese_flick_keyboard_preference = false
        AppPreference.enable_joint_ime_reranker_preference = false

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val draft = applier.readCurrentDraft(false, false, true)
        val before = prefs.all.toMap()
        val restored = UsabilityOnboardingDraft.fromBundle(draft.toBundle(), false, false)
        applier.applyDraft(restored, isTablet = false, isRerankerSupported = true, markCompleted = false)
        assertEquals(before, prefs.all)

        val edited = restored.editing(OnboardingOption.FLICK_SENSITIVITY)
            .editing(OnboardingOption.QWERTY_GLIDE)
            .copy(flickSensitivity = OnboardingFlickSensitivity.LIGHT, qwertyGlide = false)
        applier.applyDraft(edited, isTablet = false, isRerankerSupported = true, markCompleted = true)
        assertEquals(70, AppPreference.flick_sensitivity_preference)
        assertFalse(AppPreference.qwerty_glide_input_preference)
        assertFalse(AppPreference.qwerty_romaji_glide_input_preference)
        assertFalse(AppPreference.emoticon_candidate_enable_preference)
        assertFalse(AppPreference.enable_joint_ime_reranker_preference)
        assertTrue(AppPreference.sumire_keymap_guide_japanese)
        assertEquals(9, AppPreference.live_conversion_start_length_preference)
    }

    @Test
    fun changingOnePackPreservesPartialSelectionsInOtherPacksAcrossTrialAndSave() {
        val place = DictionaryCategory.CLASSIFIED_PLACE
        val station = DictionaryCategory.CLASSIFIED_STATION
        val anime = DictionaryCategory.CLASSIFIED_WORK_ANIME
        store.setOptionalBundledEnabled(place, true)
        store.setOptionalBundledEnabled(station, false)
        store.setOptionalBundledEnabled(anime, false)

        val draft = applier.readCurrentDraft(false, false, true).togglePack(OnboardingDictionaryPack.ENTAME)
        val restored = UsabilityOnboardingDraft.fromBundle(draft.toBundle(), false, false)
        assertEquals(setOf(OnboardingDictionaryPack.ENTAME), restored.packsToApply)
        applier.applyDraft(restored, isTablet = false, isRerankerSupported = true, markCompleted = false)
        assertTrue(store.isOptionalBundledEnabled(place))
        assertFalse(store.isOptionalBundledEnabled(station))
        assertTrue(store.isOptionalBundledEnabled(anime))

        val edited = restored.togglePack(OnboardingDictionaryPack.ENTAME)
        applier.applyDraft(edited, isTablet = false, isRerankerSupported = true, markCompleted = true)
        assertTrue(store.isOptionalBundledEnabled(place))
        assertFalse(store.isOptionalBundledEnabled(station))
        assertFalse(store.isOptionalBundledEnabled(anime))
    }

    @Test
    fun snapshotCaptureAndRestoreRevertsBothPreferencesAndDictionaries() {
        AppPreference.live_conversion_preference = false
        AppPreference.candidate_column_preference = "1"
        AppPreference.keyboardSkin = KeyboardSkinId.DEFAULT
        store.setOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_WORK_ANIME, false)

        val snapshot = applier.captureSnapshot()

        val livePreset = UsabilityOnboardingDraft.preset(OnboardingPresetId.LIVE_FAST)
            .copy(
                selectedDictionaryPacks = setOf(OnboardingDictionaryPack.ENTAME),
            )
        applier.applyDraft(livePreset, isTablet = false, isRerankerSupported = true, markCompleted = false)
        assertEquals(true, AppPreference.live_conversion_preference)
        assertEquals("2", AppPreference.candidate_column_preference)
        assertTrue(store.isOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_WORK_ANIME))
        assertFalse(AppPreference.usability_onboarding_completed_preference)

        applier.restoreSnapshot(snapshot)

        assertEquals(false, AppPreference.live_conversion_preference)
        assertEquals("1", AppPreference.candidate_column_preference)
        assertEquals(KeyboardSkinId.DEFAULT, AppPreference.keyboardSkin)
        assertFalse(store.isOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_WORK_ANIME))
    }

    @Test
    fun smartCorrectionMasterSwitchRespectsRerankerSupport() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        AppPreference.enable_joint_ime_reranker_preference = true
        AppPreference.joint_ime_reranker_style_preference = "formal"

        val offDraft = UsabilityOnboardingDraft.preset(OnboardingPresetId.STANDARD)
            .copy(smartCorrection = false, rerankerStyle = "kana")
        applier.applyDraft(offDraft, isTablet = false, isRerankerSupported = false, markCompleted = false)

        assertFalse(prefs.getBoolean("enable_smart_japanese_correction_preference", true))
        assertFalse(AppPreference.enable_typo_correction_japanese_flick_keyboard_preference)
        assertEquals(false, AppPreference.omission_search_preference)
        // Lite edition (isRerankerSupported = false) leaves reranker keys untouched.
        assertTrue(AppPreference.enable_joint_ime_reranker_preference)
        assertEquals("formal", AppPreference.joint_ime_reranker_style_preference)

        applier.applyDraft(offDraft, isTablet = false, isRerankerSupported = true, markCompleted = false)
        assertFalse(AppPreference.enable_joint_ime_reranker_preference)
        assertEquals("kana", AppPreference.joint_ime_reranker_style_preference)
    }

    @Test
    fun bundleRoundTripPreservesDraftAndClampsBounds() {
        val original = UsabilityOnboardingDraft.preset(OnboardingPresetId.LIVE_FAST)
            .copy(
                keyboards = listOf(KeyboardType.SUMIRE, KeyboardType.ROMAJI),
                toggleTimeMs = 450,
                liveStartLength = 4,
                candidateColumns = 3,
                selectedDictionaryPacks = setOf(
                    OnboardingDictionaryPack.TECH_BUSINESS,
                    OnboardingDictionaryPack.MEDICAL_KAMPO,
                ),
                sumireInputMethod = "switch-mode-effective",
                rerankerStyle = "formal",
                skinId = KeyboardSkinId.INDIGO_INK,
            )

        val restored = UsabilityOnboardingDraft.fromBundle(
            bundle = original.toBundle(),
            isTablet = false,
            isNightMode = false,
        )
        assertEquals(original, restored)

        val corrupted = Bundle().apply {
            putInt("draft.toggleTimeMs", 99999)
            putInt("draft.liveStartLen", -5)
            putInt("draft.candidateColumns", 99)
        }
        val clamped = UsabilityOnboardingDraft.fromBundle(corrupted, isTablet = false, isNightMode = false)
        assertEquals(UsabilityOnboardingDraft.MAX_TOGGLE_MS, clamped.toggleTimeMs)
        assertEquals(UsabilityOnboardingDraft.MIN_LIVE_START_LEN, clamped.liveStartLength)
        assertEquals(3, clamped.candidateColumns)
    }

    @Test
    fun dictionaryPacksAreDisjointAndAllCategoriesAreRegisteredClassifiedDictionaries() {
        val seen = mutableSetOf<DictionaryCategory>()
        OnboardingDictionaryPack.entries.forEach { pack ->
            assertTrue("Pack ${pack.name} must not be empty", pack.categories.isNotEmpty())
            pack.categories.forEach { category ->
                assertTrue(
                    "Category $category must exist in ClassifiedDictionaries",
                    category in ClassifiedDictionaries.categories,
                )
                assertTrue(
                    "Category $category duplicated across onboarding packs",
                    seen.add(category),
                )
            }
        }
    }

    @Test
    fun onboardingStringsContainNoThirdPartyProperNouns() {
        val forbidden = listOf(
            "gboard",
            "iphone",
            "ios",
            "apple",
            "google",
            "android",
            "cupertino",
            "クパチーノ",
            "simeji",
            "atok",
            "mozc",
            "macos",
            "windows",
        )
        val files = listOf(
            resolveProjectFile("app/src/main/res/values/onboarding_strings.xml", "src/main/res/values/onboarding_strings.xml"),
            resolveProjectFile("app/src/main/res/values-ja/onboarding_strings.xml", "src/main/res/values-ja/onboarding_strings.xml"),
        )
        files.forEach { file ->
            val content = file.readText().lowercase()
            forbidden.forEach { term ->
                assertFalse(
                    "${file.name} must not contain third-party proper noun '$term'",
                    content.contains(term),
                )
            }
        }
    }

    @Test
    fun englishAndJapaneseOnboardingStringKeysMatchExactly() {
        val enFile = resolveProjectFile("app/src/main/res/values/onboarding_strings.xml", "src/main/res/values/onboarding_strings.xml")
        val jaFile = resolveProjectFile("app/src/main/res/values-ja/onboarding_strings.xml", "src/main/res/values-ja/onboarding_strings.xml")
        val regex = Regex("""<string\s+name="([^"]+)"""")
        val enKeys = regex.findAll(enFile.readText()).map { it.groupValues[1] }.toSet()
        val jaKeys = regex.findAll(jaFile.readText()).map { it.groupValues[1] }.toSet()
        assertEquals("EN and JA onboarding_strings.xml keys must match 1-to-1", enKeys, jaKeys)
        assertTrue("Expected non-empty onboarding string resources", enKeys.size >= 100)
    }

    @Test
    fun conversionCursorResizeRangeDefaultsOffAcrossPresetsPersistsRoundTripsAndRollsBack() {
        OnboardingPresetId.selectable.forEach { presetId ->
            assertFalse(
                "Preset $presetId must preserve default OFF for conversionCursorResizeRange",
                UsabilityOnboardingDraft.preset(presetId).conversionCursorResizeRange,
            )
        }
        assertFalse(AppPreference.conversion_cursor_resize_range_preference)

        val snapshot = applier.captureSnapshot()
        val draft = applier.readCurrentDraft(isTablet = false, isNightMode = false, isRerankerSupported = true)
            .editing(OnboardingOption.CONVERSION_CURSOR_RESIZE_RANGE)
            .copy(conversionCursorResizeRange = true)
            .normalized(isTablet = false, isNightMode = false, isRerankerSupported = true)
        assertEquals(OnboardingPresetId.CUSTOM, draft.selectedPreset)

        val restored = UsabilityOnboardingDraft.fromBundle(draft.toBundle(), isTablet = false, isNightMode = false)
        assertTrue(restored.conversionCursorResizeRange)

        applier.applyDraft(restored, isTablet = false, isRerankerSupported = true, markCompleted = false)
        assertTrue(AppPreference.conversion_cursor_resize_range_preference)

        val reread = applier.readCurrentDraft(isTablet = false, isNightMode = false, isRerankerSupported = true)
        assertTrue(reread.conversionCursorResizeRange)

        applier.restoreSnapshot(snapshot)
        assertFalse(AppPreference.conversion_cursor_resize_range_preference)
    }

    @Test
    fun presetMatchingIgnoresDormantSubSettings() {
        val simpleFlick = UsabilityOnboardingDraft.preset(
            id = OnboardingPresetId.SIMPLE_FLICK,
            isTablet = false,
            isNightMode = false,
        )
        // Changing dormant settings (toggleTimeMs while flickOnly=true, liveStartLength while liveConversion=false,
        // toolbarIntegrated while shortcutToolbar=false, rerankerStyle when unsupported) must still match preset.
        val modifiedDormant = simpleFlick.copy(
            toggleTimeMs = 950,
            liveStartLength = 4,
            liveShowYomi = true,
            toolbarIntegrated = true,
            rerankerStyle = "formal",
        ).normalized(isTablet = false, isNightMode = false, isRerankerSupported = false)
        assertEquals(OnboardingPresetId.SIMPLE_FLICK, modifiedDormant.selectedPreset)

        // Changing an active setting must switch to CUSTOM.
        val modifiedActive = simpleFlick.copy(candidateColumns = 2)
            .normalized(isTablet = false, isNightMode = false, isRerankerSupported = false)
        assertEquals(OnboardingPresetId.CUSTOM, modifiedActive.selectedPreset)
    }

    @Test
    fun tabletTenkeyEnglishQwertyMatchesImeResolverSemantics() {
        AppPreference.tablet_tenkey_qwerty_switch_english_layout = false
        AppPreference.tenkey_qwerty_switch_number_layout = true

        val tabletDraft = applier.readCurrentDraft(
            isTablet = true,
            isNightMode = false,
            isRerankerSupported = true,
        )
        assertFalse(
            "Tablet should follow tablet_tenkey_qwerty_switch_english_layout",
            tabletDraft.tenkeyEnglishQwerty,
        )

        val phoneDraft = applier.readCurrentDraft(
            isTablet = false,
            isNightMode = false,
            isRerankerSupported = true,
        )
        assertTrue(
            "Phone should follow tenkey_qwerty_switch_number_layout",
            phoneDraft.tenkeyEnglishQwerty,
        )
    }

    @Test
    fun snappedToggleTimeRoundsToNearestFiftyMsWithinBounds() {
        val base = UsabilityOnboardingDraft.preset(OnboardingPresetId.STANDARD)
        assertEquals(500, base.copy(toggleTimeMs = 490).snappedToggleTimeMs())
        assertEquals(450, base.copy(toggleTimeMs = 460).snappedToggleTimeMs())
        assertEquals(UsabilityOnboardingDraft.MIN_TOGGLE_MS, base.copy(toggleTimeMs = 100).snappedToggleTimeMs())
        assertEquals(UsabilityOnboardingDraft.MAX_TOGGLE_MS, base.copy(toggleTimeMs = 1500).snappedToggleTimeMs())
    }

    @Test
    fun bunsetsuEditBarOptionAppliesAndRestoresViaSnapshotAndDefaultsOff() {
        assertFalse(AppPreference.bunsetsu_edit_bar_preference)
        val snapshot = applier.captureSnapshot()

        val initialDraft = applier.readCurrentDraft(
            isTablet = false,
            isNightMode = false,
            isRerankerSupported = true,
        )
        assertFalse(initialDraft.bunsetsuEditBar)

        val edited = initialDraft.editing(OnboardingOption.BUNSETSU_EDIT_BAR).copy(bunsetsuEditBar = true)
        val restoredDraft = UsabilityOnboardingDraft.fromBundle(edited.toBundle(), isTablet = false, isNightMode = false)
        assertTrue(restoredDraft.bunsetsuEditBar)

        applier.applyDraft(restoredDraft, isTablet = false, isRerankerSupported = true, markCompleted = false)
        assertTrue(AppPreference.bunsetsu_edit_bar_preference)

        applier.restoreSnapshot(snapshot)
        assertFalse(AppPreference.bunsetsu_edit_bar_preference)
    }

    @Test
    fun committedPreeditInputOptionAppliesAndRestoresViaSnapshotAndDefaultsOff() {
        assertFalse(AppPreference.committed_preedit_input_preference)
        val snapshot = applier.captureSnapshot()

        val initialDraft = applier.readCurrentDraft(
            isTablet = false,
            isNightMode = false,
            isRerankerSupported = true,
        )
        assertFalse(initialDraft.committedPreeditInput)

        val edited = initialDraft
            .editing(OnboardingOption.COMMITTED_PREEDIT_INPUT)
            .copy(committedPreeditInput = true)
        val restoredDraft = UsabilityOnboardingDraft.fromBundle(
            edited.toBundle(),
            isTablet = false,
            isNightMode = false,
        )
        assertTrue(restoredDraft.committedPreeditInput)

        applier.applyDraft(restoredDraft, isTablet = false, isRerankerSupported = true, markCompleted = false)
        assertTrue(AppPreference.committed_preedit_input_preference)

        applier.restoreSnapshot(snapshot)
        assertFalse(AppPreference.committed_preedit_input_preference)
    }

    private fun resolveProjectFile(vararg candidates: String): File =
        candidates.asSequence().map(::File).firstOrNull(File::exists)
            ?: error("Could not locate any of ${candidates.toList()}")
}

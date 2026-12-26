package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.onboarding

import android.content.SharedPreferences
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.ime_service.TenkeyEnglishQwertySwitchResolver
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.keyboard_size.KeyboardSurfaceSizePreferences
import com.kazumaproject.markdownhelperkeyboard.setting_activity.keyboard_size.KeyboardSurfaceSizeTarget

internal data class OnboardingSnapshot(
    val preferencesJson: String,
    val managedDictionaryStates: Map<DictionaryCategory, Boolean>,
)

internal class UsabilityOnboardingApplier(
    private val appPreference: AppPreference,
    private val sharedPreferences: SharedPreferences,
    private val dictionaryOverrideStore: DictionaryOverrideStore,
) {
    private val surfaceSizePreferences = KeyboardSurfaceSizePreferences(sharedPreferences)

    fun captureSnapshot(): OnboardingSnapshot {
        val dictStates = OnboardingDictionaryPack.allManagedCategories.associateWith { category ->
            dictionaryOverrideStore.isOptionalBundledEnabled(category)
        }
        return OnboardingSnapshot(
            preferencesJson = appPreference.exportAllToJson(),
            managedDictionaryStates = dictStates,
        )
    }

    fun restoreSnapshot(snapshot: OnboardingSnapshot) {
        appPreference.importAllFromJson(snapshot.preferencesJson, replaceAll = true)
        snapshot.managedDictionaryStates.forEach { (category, enabled) ->
            dictionaryOverrideStore.setOptionalBundledEnabled(category, enabled)
        }
    }

    fun readCurrentDraft(
        isTablet: Boolean,
        isNightMode: Boolean,
        isRerankerSupported: Boolean,
    ): UsabilityOnboardingDraft {
        val currentKeyboards = appPreference.keyboard_order.ifEmpty {
            listOf(if (isTablet) KeyboardType.GOJUON else KeyboardType.TENKEY, KeyboardType.QWERTY)
        }
        val tenkeyEnglishQwerty = TenkeyEnglishQwertySwitchResolver.shouldSwitchEnglishToQwerty(
            isTablet = isTablet,
            tabletTenkeyQwertySwitchEnglish = appPreference.tablet_tenkey_qwerty_switch_english_layout,
            tenkeyQwertySwitchEnglish = appPreference.tenkey_qwerty_switch_number_layout == true,
        )
        val flickOn = appPreference.enable_typo_correction_japanese_flick_keyboard_preference
        val omissionOn = appPreference.omission_search_preference != false
        val rerankOn = isRerankerSupported && appPreference.enable_joint_ime_reranker_preference
        val smartCorrection = flickOn || omissionOn || rerankOn

        val selectedPacks = OnboardingDictionaryPack.entries.filter { pack ->
            pack.categories.all { dictionaryOverrideStore.isOptionalBundledEnabled(it) }
        }.toSet()

        val primaryHeightTarget = when (currentKeyboards.firstOrNull()) {
            KeyboardType.QWERTY -> KeyboardSurfaceSizeTarget.QWERTY
            KeyboardType.ROMAJI -> KeyboardSurfaceSizeTarget.ROMAJI
            KeyboardType.SUMIRE -> KeyboardSurfaceSizeTarget.SUMIRE
            KeyboardType.GOJUON -> KeyboardSurfaceSizeTarget.GOJUON
            else -> KeyboardSurfaceSizeTarget.TENKEY
        }
        val currentHeightDp = surfaceSizePreferences.read(primaryHeightTarget, landscape = false).heightDp

        return UsabilityOnboardingDraft(
            selectedPreset = OnboardingPresetId.CUSTOM,
            keyboards = currentKeyboards,
            tenkeyEnglishQwerty = tenkeyEnglishQwerty,
            flickOnly = appPreference.flick_input_only_preference == true,
            toggleTimeMs = (appPreference.time_same_pronounce_typing_preference ?: 700)
                .coerceIn(UsabilityOnboardingDraft.MIN_TOGGLE_MS, UsabilityOnboardingDraft.MAX_TOGGLE_MS),
            flickSensitivity = OnboardingFlickSensitivity.fromPreferenceValue(
                appPreference.flick_sensitivity_preference ?: 100,
            ),
            keymapGuide = appPreference.tenkey_keymap_guide_layout == true,
            sumireInputMethod = appPreference.sumire_input_method,
            qwertyGlide = appPreference.qwerty_romaji_glide_input_preference ||
                appPreference.qwerty_glide_input_preference,
            qwertyNumberRow = appPreference.qwerty_show_number_buttons == true,
            spaceSwipeCursor = appPreference.conversion_key_swipe_cursor_move_preference,
            deleteLeftFlick = appPreference.delete_key_left_flick_preference,
            liveConversion = appPreference.live_conversion_preference == true,
            liveStartLength = (appPreference.live_conversion_start_length_preference ?: 1)
                .coerceIn(UsabilityOnboardingDraft.MIN_LIVE_START_LEN, UsabilityOnboardingDraft.MAX_LIVE_START_LEN),
            liveShowYomi = appPreference.live_conversion_candidate_yomi_preference == true,
            zeroQuery = appPreference.zero_query_suggestion_preference,
            smartCorrection = smartCorrection,
            rerankerStyle = appPreference.joint_ime_reranker_style_preference,
            candidateColumns = appPreference.candidate_column_preference.toIntOrNull()?.coerceIn(1, 3) ?: 1,
            candidateTabs = appPreference.candidate_tab_preference,
            shortcutToolbar = appPreference.shortcut_toolbar_visibility_preference,
            toolbarIntegrated = appPreference.shortcut_toolbar_integrated_in_suggestion_preference,
            selectedDictionaryPacks = selectedPacks,
            dictionaryPacksTouched = false,
            candidateEmojiEmoticon = appPreference.emoji_candidate_enable_preference ||
                appPreference.emoticon_candidate_enable_preference,
            vibration = appPreference.vibration_preference != false,
            keySound = appPreference.key_sound_preference == true,
            heightPreset = OnboardingHeightPreset.fromHeightDp(currentHeightDp),
            heightTouched = false,
            skinId = appPreference.keyboardSkin,
        ).normalized(
            isTablet = isTablet,
            isNightMode = isNightMode,
            isRerankerSupported = isRerankerSupported,
        )
    }

    fun applyDraft(
        draft: UsabilityOnboardingDraft,
        isTablet: Boolean,
        isRerankerSupported: Boolean,
        markCompleted: Boolean,
    ) {
        val safeOrder = draft.keyboards.distinct().ifEmpty {
            listOf(if (isTablet) KeyboardType.GOJUON else KeyboardType.TENKEY, KeyboardType.QWERTY)
        }
        val previous = appPreference.keyboard_order.getOrNull(
            appPreference.save_last_used_keyboard_position_preference,
        )
        appPreference.save_last_used_keyboard_position_preference = safeOrder.indexOf(previous).coerceAtLeast(0)
        appPreference.keyboard_order = safeOrder

        appPreference.tenkey_qwerty_switch_number_layout = draft.tenkeyEnglishQwerty
        if (isTablet) {
            appPreference.tablet_tenkey_qwerty_switch_english_layout = draft.tenkeyEnglishQwerty
        }

        appPreference.flick_input_only_preference = draft.flickOnly
        appPreference.time_same_pronounce_typing_preference = draft.toggleTimeMs.coerceIn(
            UsabilityOnboardingDraft.MIN_TOGGLE_MS,
            UsabilityOnboardingDraft.MAX_TOGGLE_MS,
        )
        appPreference.flick_sensitivity_preference = draft.flickSensitivity.preferenceValue
        appPreference.tenkey_keymap_guide_layout = draft.keymapGuide
        if (KeyboardType.SUMIRE in safeOrder) {
            appPreference.sumire_keymap_guide_japanese = draft.keymapGuide
            appPreference.sumire_input_method = draft.sumireInputMethod
        }

        appPreference.qwerty_romaji_glide_input_preference = draft.qwertyGlide
        appPreference.qwerty_glide_input_preference = draft.qwertyGlide
        appPreference.qwerty_show_number_buttons = draft.qwertyNumberRow
        appPreference.conversion_key_swipe_cursor_move_preference = draft.spaceSwipeCursor
        appPreference.delete_key_left_flick_preference = draft.deleteLeftFlick

        appPreference.live_conversion_preference = draft.liveConversion
        appPreference.live_conversion_start_length_preference = draft.liveStartLength.coerceIn(
            UsabilityOnboardingDraft.MIN_LIVE_START_LEN,
            UsabilityOnboardingDraft.MAX_LIVE_START_LEN,
        )
        appPreference.live_conversion_candidate_yomi_preference = draft.liveShowYomi
        appPreference.zero_query_suggestion_preference = draft.zeroQuery

        sharedPreferences.edit()
            .putBoolean("enable_smart_japanese_correction_preference", draft.smartCorrection)
            .apply()
        appPreference.enable_typo_correction_japanese_flick_keyboard_preference = draft.smartCorrection
        appPreference.omission_search_preference = draft.smartCorrection
        if (isRerankerSupported) {
            appPreference.enable_joint_ime_reranker_preference = draft.smartCorrection
            appPreference.joint_ime_reranker_style_preference = draft.rerankerStyle
        }

        appPreference.candidate_column_preference = draft.candidateColumns.coerceIn(1, 3).toString()
        appPreference.candidate_tab_preference = draft.candidateTabs
        appPreference.shortcut_toolbar_visibility_preference = draft.shortcutToolbar
        appPreference.shortcut_toolbar_integrated_in_suggestion_preference =
            draft.shortcutToolbar && draft.toolbarIntegrated

        appPreference.emoji_candidate_enable_preference = draft.candidateEmojiEmoticon
        appPreference.emoticon_candidate_enable_preference = draft.candidateEmojiEmoticon

        appPreference.vibration_preference = draft.vibration
        appPreference.key_sound_preference = draft.keySound

        if (draft.heightTouched) {
            val heightDp = draft.heightPreset.heightDp
            listOf(
                KeyboardSurfaceSizeTarget.TENKEY,
                KeyboardSurfaceSizeTarget.QWERTY,
                KeyboardSurfaceSizeTarget.ROMAJI,
                KeyboardSurfaceSizeTarget.SUMIRE,
                KeyboardSurfaceSizeTarget.GOJUON,
            ).forEach { target ->
                val current = surfaceSizePreferences.read(target, landscape = false)
                surfaceSizePreferences.save(
                    target = target,
                    landscape = false,
                    value = current.copy(heightDp = heightDp),
                )
            }
        }

        appPreference.keyboardSkin = draft.skinId

        if (draft.dictionaryPacksTouched) {
            val enabledCategories = draft.selectedDictionaryPacks.flatMap { it.categories }.toSet()
            OnboardingDictionaryPack.allManagedCategories.forEach { category ->
                dictionaryOverrideStore.setOptionalBundledEnabled(
                    category = category,
                    enabled = category in enabledCategories,
                )
            }
        }

        if (markCompleted) {
            appPreference.usability_onboarding_completed_preference = true
        }
    }
}

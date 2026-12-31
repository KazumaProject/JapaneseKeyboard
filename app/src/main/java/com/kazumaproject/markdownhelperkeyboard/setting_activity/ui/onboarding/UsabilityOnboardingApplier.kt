package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.onboarding

import android.content.SharedPreferences
import android.os.Bundle
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.ime_service.TenkeyEnglishQwertySwitchResolver
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.keyboard_size.IndependentKeyboardSizePreferences
import com.kazumaproject.markdownhelperkeyboard.setting_activity.keyboard_size.IndependentKeyboardSizeTarget
import com.kazumaproject.markdownhelperkeyboard.setting_activity.keyboard_size.KeyboardSurfaceSizePreferences
import com.kazumaproject.markdownhelperkeyboard.setting_activity.keyboard_size.KeyboardSurfaceSizeTarget

internal class OnboardingSnapshot(val state: Bundle)

private val trialKeys = AppPreference.onboardingTrialKeys + listOf(
    IndependentKeyboardSizeTarget.GOJUON,
    IndependentKeyboardSizeTarget.SUMIRE,
    IndependentKeyboardSizeTarget.ROMAJI,
    IndependentKeyboardSizeTarget.ADAPTIVE_TENKEY,
    IndependentKeyboardSizeTarget.ADAPTIVE_QWERTY,
).map { IndependentKeyboardSizePreferences.heightKey(it, landscape = false) }

internal class UsabilityOnboardingApplier(
    private val appPreference: AppPreference,
    private val sharedPreferences: SharedPreferences,
    private val dictionaryOverrideStore: DictionaryOverrideStore,
) {
    private val surfaceSizePreferences = KeyboardSurfaceSizePreferences(sharedPreferences)

    fun captureSnapshot(): OnboardingSnapshot {
        val values = sharedPreferences.all
        val state = Bundle()
        for (key in trialKeys) {
            when (val value = values[key]) {
                is Boolean -> state.putBoolean(key, value)
                is Int -> state.putInt(key, value)
                is String -> state.putString(key, value)
                // A missing preference must revert to its default, even when a trial created it.
                null -> state.putString(key, null)
            }
        }
        for (category in OnboardingDictionaryPack.allManagedCategories) {
            state.putBoolean(category.name, dictionaryOverrideStore.isOptionalBundledEnabled(category))
        }
        return OnboardingSnapshot(state)
    }

    fun restoreSnapshot(snapshot: OnboardingSnapshot) {
        val state = snapshot.state
        val editor = sharedPreferences.edit()
        for (key in trialKeys) {
            if (!state.containsKey(key)) continue
            @Suppress("DEPRECATION") // Read the original primitive type, including explicit null.
            when (val value = state.get(key)) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is String -> editor.putString(key, value)
                null -> editor.remove(key)
            }
        }
        editor.apply()
        for (category in OnboardingDictionaryPack.allManagedCategories) {
            if (state.containsKey(category.name)) {
                dictionaryOverrideStore.setOptionalBundledEnabled(category, state.getBoolean(category.name))
            }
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
        val qwertyRoOn = isRerankerSupported && appPreference.enable_typo_correction_qwerty_romaji_keyboard_preference
        val omissionOn = appPreference.omission_search_preference != false
        val rerankOn = isRerankerSupported && appPreference.enable_joint_ime_reranker_preference
        val smartCorrection = flickOn || qwertyRoOn || omissionOn || rerankOn

        val selectedPacks = OnboardingDictionaryPack.entries.filter { pack ->
            pack.categories.all { dictionaryOverrideStore.isOptionalBundledEnabled(it) }
        }.toSet()

        val primaryHeightTarget = when (currentKeyboards.firstOrNull()) {
            KeyboardType.ADAPTIVE_TENKEY -> KeyboardSurfaceSizeTarget.ADAPTIVE_TENKEY
            KeyboardType.ADAPTIVE_QWERTY -> KeyboardSurfaceSizeTarget.ADAPTIVE_QWERTY
            KeyboardType.QWERTY -> KeyboardSurfaceSizeTarget.QWERTY
            KeyboardType.ROMAJI -> KeyboardSurfaceSizeTarget.ROMAJI
            KeyboardType.SUMIRE -> KeyboardSurfaceSizeTarget.SUMIRE
            KeyboardType.GOJUON -> KeyboardSurfaceSizeTarget.GOJUON
            else -> KeyboardSurfaceSizeTarget.TENKEY
        }
        val currentHeightDp = surfaceSizePreferences.read(primaryHeightTarget, landscape = false).heightDp

        val sensitivity = (appPreference.flick_sensitivity_preference ?: 100).coerceIn(1, 200)
        return UsabilityOnboardingDraft(
            selectedPreset = OnboardingPresetId.CUSTOM,
            keyboards = currentKeyboards,
            tenkeyEnglishQwerty = tenkeyEnglishQwerty,
            flickOnly = appPreference.flick_input_only_preference == true,
            toggleTimeMs = (appPreference.time_same_pronounce_typing_preference ?: 700)
                .coerceIn(UsabilityOnboardingDraft.MIN_TOGGLE_MS, UsabilityOnboardingDraft.MAX_TOGGLE_MS),
            flickSensitivity = OnboardingFlickSensitivity.fromPreferenceValue(sensitivity),
            flickSensitivityValue = sensitivity,
            flickThresholdShape = com.kazumaproject.core.domain.flick.FlickThresholdShape.fromPreferenceValue(
                appPreference.flick_threshold_shape_preference,
            ),
            flickGestureProfile = appPreference.flickGestureProfile,
            qwertyFlickSettings = appPreference.qwertyFlickSettings,
            keymapGuide = appPreference.tenkey_keymap_guide_layout == true,
            sumireInputMethod = appPreference.sumire_input_method,
            sumireStyle = appPreference.sumire_keyboard_style,
            sumireEnglishQwerty = appPreference.sumire_english_qwerty_preference,
            halfWidthSpace = appPreference.space_hankaku_preference == true,
            tenkeySpaceFlick = appPreference.tenkey_space_flick_preference,
            keepReading = appPreference.conversion_keep_composing_text_preference,
            bunsetsu = appPreference.bunsetsu_separation_preference,
            bunsetsuEditBar = appPreference.bunsetsu_edit_bar_preference,
            committedPreeditInput = appPreference.committed_preedit_input_preference,
            qwertyGlide = appPreference.qwerty_romaji_glide_input_preference ||
                appPreference.qwerty_glide_input_preference,
            qwertyNumberRow = appPreference.qwerty_show_number_buttons == true,
            spaceSwipeCursor = appPreference.conversion_key_swipe_cursor_move_preference,
            deleteLeftFlick = appPreference.delete_key_left_flick_preference,
            liveConversion = appPreference.live_conversion_preference == true,
            liveStartLength = (appPreference.live_conversion_start_length_preference ?: 1)
                .coerceIn(UsabilityOnboardingDraft.MIN_LIVE_START_LEN, UsabilityOnboardingDraft.MAX_LIVE_START_LEN),
            liveShowYomi = appPreference.live_conversion_candidate_yomi_preference == true,
            conversionCursorResizeRange = appPreference.conversion_cursor_resize_range_preference,
            zeroQuery = appPreference.zero_query_suggestion_preference,
            smartCorrection = smartCorrection,
            rerankerStyle = appPreference.joint_ime_reranker_style_preference,
            candidateColumns = appPreference.candidate_column_preference.toIntOrNull()?.coerceIn(1, 3) ?: 1,
            candidateTabs = appPreference.candidate_tab_preference,
            shortcutToolbar = appPreference.shortcut_toolbar_visibility_preference,
            toolbarIntegrated = appPreference.shortcut_toolbar_integrated_in_suggestion_preference,
            selectedDictionaryPacks = selectedPacks,
            packsToApply = emptySet(),
            candidateEmojiEmoticon = appPreference.emoji_candidate_enable_preference ||
                appPreference.emoticon_candidate_enable_preference,
            vibration = appPreference.vibration_preference != false,
            keySound = appPreference.key_sound_preference == true,
            heightPreset = OnboardingHeightPreset.fromHeightDp(currentHeightDp),
            optionsToApply = emptySet(),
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
        for (option in draft.optionsToApply) {
            when (option) {
                OnboardingOption.KEYBOARDS -> {
                    val previous = appPreference.keyboard_order.getOrNull(
                        appPreference.save_last_used_keyboard_position_preference,
                    )
                    appPreference.save_last_used_keyboard_position_preference =
                        if (draft.startWithFirstKeyboard) 0
                        else safeOrder.indexOf(previous).coerceAtLeast(0)
                    appPreference.keyboard_order = safeOrder
                }
                OnboardingOption.TENKEY_ENGLISH_QWERTY -> {
                    if (isTablet) {
                        appPreference.tablet_tenkey_qwerty_switch_english_layout = draft.tenkeyEnglishQwerty
                    } else {
                        appPreference.tenkey_qwerty_switch_number_layout = draft.tenkeyEnglishQwerty
                    }
                }
                OnboardingOption.FLICK_ONLY -> appPreference.flick_input_only_preference = draft.flickOnly
                OnboardingOption.TOGGLE_TIME -> {
                    appPreference.time_same_pronounce_typing_preference = draft.toggleTimeMs.coerceIn(
                        UsabilityOnboardingDraft.MIN_TOGGLE_MS, UsabilityOnboardingDraft.MAX_TOGGLE_MS,
                    )
                }
                OnboardingOption.FLICK_SENSITIVITY ->
                    appPreference.flick_sensitivity_preference = draft.effectiveFlickSensitivity()
                OnboardingOption.FLICK_CUSTOMIZATION -> {
                    appPreference.flick_threshold_shape_preference = draft.flickThresholdShape.preferenceValue
                    appPreference.flickGestureProfile = draft.flickGestureProfile
                }
                OnboardingOption.KEYMAP_GUIDE -> {
                    appPreference.tenkey_keymap_guide_layout = draft.keymapGuide
                    if (KeyboardType.SUMIRE in safeOrder) {
                        appPreference.sumire_keymap_guide_japanese = draft.keymapGuide
                    }
                }
                OnboardingOption.SUMIRE_INPUT_METHOD -> if (KeyboardType.SUMIRE in safeOrder) {
                    appPreference.sumire_input_method = draft.sumireInputMethod
                }
                OnboardingOption.SUMIRE_STYLE -> if (KeyboardType.SUMIRE in safeOrder) {
                    appPreference.sumire_keyboard_style = draft.sumireStyle
                }
                OnboardingOption.SUMIRE_ENGLISH_QWERTY -> if (KeyboardType.SUMIRE in safeOrder) {
                    appPreference.sumire_english_qwerty_preference = draft.sumireEnglishQwerty
                }
                OnboardingOption.SPACE_HALF_WIDTH -> appPreference.space_hankaku_preference = draft.halfWidthSpace
                OnboardingOption.TENKEY_SPACE_FLICK -> appPreference.tenkey_space_flick_preference = draft.tenkeySpaceFlick
                OnboardingOption.KEEP_READING -> appPreference.conversion_keep_composing_text_preference = draft.keepReading
                OnboardingOption.BUNSETSU -> appPreference.bunsetsu_separation_preference = draft.bunsetsu
                OnboardingOption.BUNSETSU_EDIT_BAR -> appPreference.bunsetsu_edit_bar_preference = draft.bunsetsuEditBar
                OnboardingOption.COMMITTED_PREEDIT_INPUT -> appPreference.committed_preedit_input_preference = draft.committedPreeditInput
                OnboardingOption.QWERTY_GLIDE -> {
                    appPreference.qwerty_romaji_glide_input_preference = draft.qwertyGlide
                    appPreference.qwerty_glide_input_preference = draft.qwertyGlide
                }
                OnboardingOption.QWERTY_NUMBER_ROW -> appPreference.qwerty_show_number_buttons = draft.qwertyNumberRow
                OnboardingOption.QWERTY_FLICK_SENSITIVITY ->
                    appPreference.qwertyFlickSettings = draft.qwertyFlickSettings
                OnboardingOption.SPACE_SWIPE_CURSOR ->
                    appPreference.conversion_key_swipe_cursor_move_preference = draft.spaceSwipeCursor
                OnboardingOption.DELETE_LEFT_FLICK -> appPreference.delete_key_left_flick_preference = draft.deleteLeftFlick
                OnboardingOption.LIVE_CONVERSION -> appPreference.live_conversion_preference = draft.liveConversion
                OnboardingOption.LIVE_START_LENGTH -> {
                    appPreference.live_conversion_start_length_preference = draft.liveStartLength.coerceIn(
                        UsabilityOnboardingDraft.MIN_LIVE_START_LEN, UsabilityOnboardingDraft.MAX_LIVE_START_LEN,
                    )
                }
                OnboardingOption.LIVE_SHOW_YOMI -> appPreference.live_conversion_candidate_yomi_preference = draft.liveShowYomi
                OnboardingOption.CONVERSION_CURSOR_RESIZE_RANGE ->
                    appPreference.conversion_cursor_resize_range_preference = draft.conversionCursorResizeRange
                OnboardingOption.ZERO_QUERY -> appPreference.zero_query_suggestion_preference = draft.zeroQuery
                OnboardingOption.SMART_CORRECTION -> {
                    sharedPreferences.edit()
                        .putBoolean("enable_smart_japanese_correction_preference", draft.smartCorrection)
                        .apply()
                    appPreference.enable_typo_correction_japanese_flick_keyboard_preference = draft.smartCorrection
                    appPreference.omission_search_preference = draft.smartCorrection
                    if (isRerankerSupported) {
                        appPreference.enable_typo_correction_qwerty_romaji_keyboard_preference = draft.smartCorrection
                        appPreference.enable_joint_ime_reranker_preference = draft.smartCorrection
                    }
                }
                OnboardingOption.RERANKER_STYLE -> if (isRerankerSupported) {
                    appPreference.joint_ime_reranker_style_preference = draft.rerankerStyle
                }
                OnboardingOption.CANDIDATE_COLUMNS ->
                    appPreference.candidate_column_preference = draft.candidateColumns.coerceIn(1, 3).toString()
                OnboardingOption.CANDIDATE_TABS -> appPreference.candidate_tab_preference = draft.candidateTabs
                OnboardingOption.SHORTCUT_TOOLBAR -> appPreference.shortcut_toolbar_visibility_preference = draft.shortcutToolbar
                OnboardingOption.TOOLBAR_INTEGRATED ->
                    appPreference.shortcut_toolbar_integrated_in_suggestion_preference = draft.toolbarIntegrated
                OnboardingOption.EMOJI_EMOTICON -> {
                    appPreference.emoji_candidate_enable_preference = draft.candidateEmojiEmoticon
                    appPreference.emoticon_candidate_enable_preference = draft.candidateEmojiEmoticon
                }
                OnboardingOption.VIBRATION -> appPreference.vibration_preference = draft.vibration
                OnboardingOption.KEY_SOUND -> appPreference.key_sound_preference = draft.keySound
                OnboardingOption.HEIGHT -> applyHeight(draft.heightPreset.heightDp, safeOrder)
                OnboardingOption.SKIN -> appPreference.keyboardSkin = draft.skinId
            }
        }

        for (pack in draft.packsToApply) {
            val enabled = pack in draft.selectedDictionaryPacks
            for (category in pack.categories) {
                dictionaryOverrideStore.setOptionalBundledEnabled(category, enabled)
            }
        }

        if (markCompleted) {
            appPreference.usability_onboarding_completed_preference = true
        }
    }

    private fun applyHeight(heightDp: Int, keyboards: List<KeyboardType>) {
        buildList {
            add(KeyboardSurfaceSizeTarget.TENKEY)
            add(KeyboardSurfaceSizeTarget.QWERTY)
            add(KeyboardSurfaceSizeTarget.ROMAJI)
            add(KeyboardSurfaceSizeTarget.SUMIRE)
            add(KeyboardSurfaceSizeTarget.GOJUON)
            if (KeyboardType.ADAPTIVE_TENKEY in keyboards) add(KeyboardSurfaceSizeTarget.ADAPTIVE_TENKEY)
            if (KeyboardType.ADAPTIVE_QWERTY in keyboards) add(KeyboardSurfaceSizeTarget.ADAPTIVE_QWERTY)
        }.forEach { target ->
            val current = surfaceSizePreferences.read(target, landscape = false)
            surfaceSizePreferences.save(target, landscape = false, value = current.copy(heightDp = heightDp))
        }
    }
}

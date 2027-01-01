package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import androidx.annotation.ArrayRes
import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig
import com.kazumaproject.core.R as CoreR

enum class SettingCategory {
    FREQUENT,
    KEYBOARD_DISPLAY,
    INPUT_METHOD,
    MORSE,
    VOICE_INPUT,
    CANDIDATE_CONVERSION,
    CONVERSION_ENGINE,
    DICTIONARY,
    TEXT_MACRO,
    NAZUNA,
    AI_CONVERSION,
    CLIPBOARD_SHORTCUT,
    OPERATION_FEEDBACK,
    MANAGEMENT,
    BACKUP,
    APP_INFO,
    ADVANCED,
}

sealed class SettingDestinationType {
    data class NavDestination(
        @IdRes val destinationId: Int,
        val highlightPreferenceKey: String? = null,
    ) : SettingDestinationType()

    data class ManagementDestination(
        @IdRes val destinationId: Int,
        val highlightPreferenceKey: String? = null,
    ) : SettingDestinationType()

    data class SwitchPreference(
        val preferenceKey: String,
        val defaultValue: Boolean,
        @IdRes val destinationId: Int,
        val highlightPreferenceKey: String? = preferenceKey,
    ) : SettingDestinationType()

    data class ListPreference(
        val preferenceKey: String,
        @ArrayRes val entriesResId: Int,
        @ArrayRes val entryValuesResId: Int,
        val defaultValue: String,
        @IdRes val destinationId: Int,
        val highlightPreferenceKey: String? = preferenceKey,
    ) : SettingDestinationType()

    data class SeekBarPreference(
        val preferenceKey: String,
        val min: Int,
        val max: Int,
        val increment: Int,
        val defaultValue: Int,
        @IdRes val destinationId: Int,
        val highlightPreferenceKey: String? = preferenceKey,
    ) : SettingDestinationType()

    data class EditTextPreference(
        val preferenceKey: String,
        val defaultValue: String,
        val obscureValue: Boolean,
        @IdRes val destinationId: Int,
        val highlightPreferenceKey: String? = preferenceKey,
    ) : SettingDestinationType()

    data class IntPreferenceDialog(
        val preferenceKey: String,
        val min: Int,
        val max: Int,
        val step: Int,
        val defaultValue: Int,
        val unit: String,
        @IdRes val destinationId: Int,
        val highlightPreferenceKey: String? = preferenceKey,
    ) : SettingDestinationType()
}

data class LegacySettingTarget(
    val tabKey: String,
    @androidx.annotation.XmlRes val xmlRes: Int?,
    @IdRes val destinationId: Int,
    val preferenceKey: String,
    val relatedPreferenceKeys: List<String> = emptyList(),
    val filterResultMode: Boolean = true,
)

data class SettingDestination(
    val key: String,
    val title: String,
    val summary: String,
    val category: SettingCategory,
    val keywords: List<String>,
    val destination: SettingDestinationType,
    @DrawableRes val iconRes: Int,
    val legacyTarget: LegacySettingTarget? = null,
    val searchScope: SettingSearchScope = SettingSearchScope.NEW_HOME,
    val location: String? = null,
)

object SettingDestinations {

    private val managementDestinationKeys = setOf(
        "setting_management_learn_dictionary",
        "setting_management_user_dictionary",
        "setting_management_user_template",
        "setting_management_text_macro",
        "setting_management_custom_keyboard",
        "user_dictionary_preference",
        "user_template_preference",
        "text_macro_candidate_preference",
        "custom_romaji_preference",
        "shortcut_toolbar_item_preference",
        "candidate_tab_order_preference",
        "date_candidate_settings_preference",
        "candidate_indicator_style_settings",
        "candidate_order_override_preference",
        "ng_word_preference",
        "romaji_english_boundary_rules_preference",
        "physical_keyboard_boundary_rules_preference",
        "physical_keyboard_shortcut_setting_preference",
        "sumire_special_key_editor_preference",
        "flick_sensitivity_studio_preference",
        "qwerty_flick_sensitivity_studio_preference",
        "sumire_free_flick_settings",
        "sumire_popup_map_editor_preference",
        "morse_maps",
        "morse_key_layout",
        "gemma_prompt_template_management_preference",
        "system_user_dictionary_builder_preference",
        "external_dictionary_settings_preference",
        "dictionary_browser_preference",
        "n_gram_rule_preference",
        "clipboard_history_preference_fragment",
        "delete_key_flick_left_targets_preference",
        "cursor_move_after_commit_target_pairs_preference",
        "preference_open_source",
    )

    private val plainPreferenceInlineEditExceptionKeys = setOf(
        "long_press_timeout_preference",
    )

    val inlineEditExceptionKeysForTesting: Set<String>
        get() = plainPreferenceInlineEditExceptionKeys

    fun frequent(context: Context): List<SettingDestination> = defaultFrequent(context)

    private val defaultFrequentKeys = listOf(
        "keyboard_screen_preference",
        "key_sound_preference",
    )

    fun defaultFrequent(context: Context): List<SettingDestination> =
        defaultFrequent(frequentCandidates(context))

    fun defaultFrequent(candidates: List<SettingDestination>): List<SettingDestination> {
        val candidatesByKey = candidates.associateBy { it.key }
        return defaultFrequentKeys.mapNotNull { candidatesByKey[it] }
    }

    internal fun isFeverSelected(context: Context): Boolean =
        com.kazumaproject.core.domain.skin.KeyboardSkinId.fromPreference(
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).getString(
                com.kazumaproject.core.domain.skin.KeyboardSkinId.PREFERENCE_KEY, null
            )
        ) == com.kazumaproject.core.domain.skin.KeyboardSkinId.FEVER

    fun frequentCandidates(context: Context): List<SettingDestination> {
        val manualDestinations = buildList {
        add(
            destination(
                key = "keyboard_screen_preference",
                title = context.getString(R.string.keyboard_size_setting_fragment_title),
                summary = context.getString(R.string.keyboard_screen_preference_summary),
                category = SettingCategory.FREQUENT,
                keywords = listOf("size", "height", "width", "keyboard"),
                destinationId = R.id.keyboardSettingFragment,
                iconRes = CoreR.drawable.keyboard_24px,
            )
        )
        add(
            destination(
                key = "keyboard_screen_landscape_preference",
                title = context.getString(R.string.keyboard_size_landscape_setting_fragment_title),
                summary = context.getString(R.string.keyboard_screen_landscape_preference_summary),
                category = SettingCategory.FREQUENT,
                keywords = listOf("landscape", "size", "height", "width", "keyboard"),
                destinationId = R.id.keyboardSizeLandscapeFragment,
                iconRes = CoreR.drawable.keyboard_24px,
            )
        )
        if (isFeverSelected(context)) add(destination(
            key = "fever_settings",
            title = context.getString(R.string.fever_settings_title),
            summary = context.getString(R.string.fever_settings_summary),
            category = SettingCategory.KEYBOARD_DISPLAY,
            keywords = listOf("fever", "pachinko", "combo", "jackpot", "パチンコ", "コンボ", "演出", "抽選", "反応語", "フィーバー"),
            destinationId = R.id.feverSettingsFragment,
            iconRes = CoreR.drawable.table_lamp_24px,
        ))
        add(
            destination(
                key = "setting_route_keyboard_theme",
                title = context.getString(R.string.keyboardthemefragment),
                summary = context.getString(R.string.setting_route_keyboard_theme_summary),
                category = SettingCategory.FREQUENT,
                keywords = listOf("theme", "color", "dark", "light"),
                destinationId = R.id.keyboardThemeFragment,
                iconRes = CoreR.drawable.table_lamp_24px,
            )
        )
        add(
            destination(
                key = "theme_custom_candidate_empty_popup_bg_color",
                title = context.getString(R.string.theme_custom_candidate_empty_popup_bg_color),
                summary = context.getString(R.string.theme_custom_candidate_empty_popup_bg_summary),
                category = SettingCategory.KEYBOARD_DISPLAY,
                keywords = listOf(
                    "theme",
                    "custom",
                    "candidate",
                    "empty",
                    "popup",
                    "background",
                    "color",
                    "undo",
                    "redo",
                    "reconvert",
                    "paste",
                ),
                destinationId = R.id.keyboardThemeFragment,
                iconRes = CoreR.drawable.outline_border_color_24,
                highlightPreferenceKey = "theme_custom_candidate_empty_popup_bg_color",
            )
        )
        add(
            destination(
                key = "theme_custom_candidate_empty_popup_text_color",
                title = context.getString(R.string.theme_custom_candidate_empty_popup_text_color),
                summary = context.getString(R.string.theme_custom_candidate_empty_popup_text_summary),
                category = SettingCategory.KEYBOARD_DISPLAY,
                keywords = listOf(
                    "theme",
                    "custom",
                    "candidate",
                    "empty",
                    "popup",
                    "text",
                    "icon",
                    "color",
                    "undo",
                    "redo",
                    "reconvert",
                    "paste",
                ),
                destinationId = R.id.keyboardThemeFragment,
                iconRes = CoreR.drawable.outline_border_color_24,
                highlightPreferenceKey = "theme_custom_candidate_empty_popup_text_color",
            )
        )
        add(
            destination(
                key = "key_popup_use_custom_color_preference",
                title = context.getString(R.string.key_popup_use_custom_color_title),
                summary = context.getString(R.string.key_popup_use_custom_color_summary_off),
                category = SettingCategory.KEYBOARD_DISPLAY,
                keywords = listOf(
                    "popup",
                    "PopupView",
                    "tap",
                    "flick",
                    "color",
                    "theme",
                    "タップ",
                    "フリック",
                    "色",
                ),
                destinationId = R.id.keyboardThemeFragment,
                iconRes = CoreR.drawable.outline_border_color_24,
                highlightPreferenceKey = "key_popup_use_custom_color_preference",
            )
        )
        add(
            destination(
                key = "key_popup_background_color_preference",
                title = context.getString(R.string.key_popup_background_color_title),
                summary = context.getString(R.string.key_popup_use_custom_color_summary_on),
                category = SettingCategory.KEYBOARD_DISPLAY,
                keywords = listOf(
                    "popup",
                    "PopupView",
                    "tap",
                    "flick",
                    "background",
                    "color",
                    "タップ",
                    "フリック",
                    "背景色",
                ),
                destinationId = R.id.keyboardThemeFragment,
                iconRes = CoreR.drawable.outline_border_color_24,
                highlightPreferenceKey = "key_popup_background_color_preference",
            )
        )
        add(
            destination(
                key = "key_popup_text_color_preference",
                title = context.getString(R.string.key_popup_text_color_title),
                summary = context.getString(R.string.key_popup_use_custom_color_summary_on),
                category = SettingCategory.KEYBOARD_DISPLAY,
                keywords = listOf(
                    "popup",
                    "PopupView",
                    "tap",
                    "flick",
                    "text",
                    "color",
                    "タップ",
                    "フリック",
                    "文字色",
                ),
                destinationId = R.id.keyboardThemeFragment,
                iconRes = CoreR.drawable.outline_border_color_24,
                highlightPreferenceKey = "key_popup_text_color_preference",
            )
        )
        add(
            destination(
                key = "candidate_view_height_setting_fragment_preference",
                title = context.getString(R.string.candidate_height_portrait_preference_title),
                summary = context.getString(R.string.candidate_height_preference_sumary),
                category = SettingCategory.FREQUENT,
                keywords = listOf("candidate", "height", "suggestion", "portrait"),
                destinationId = R.id.candidateViewHeightSettingFragment,
                iconRes = CoreR.drawable.keyboard_tab_24px,
            )
        )
        add(
            destination(
                key = "candidate_view_height_landscape_setting_fragment_preference",
                title = context.getString(R.string.candidate_height_landscape_preference_title),
                summary = context.getString(R.string.candidate_height_preference_sumary),
                category = SettingCategory.FREQUENT,
                keywords = listOf("candidate", "height", "suggestion", "landscape"),
                destinationId = R.id.candidateHeightLandscapeSettingFragment,
                iconRes = CoreR.drawable.keyboard_tab_24px,
            )
        )
        add(
            destination(
                key = "setting_route_input_method",
                title = context.getString(R.string.setting_category_input_method_title),
                summary = context.getString(R.string.setting_category_input_method_summary),
                category = SettingCategory.FREQUENT,
                keywords = listOf("sumire", "kana", "qwerty", "input"),
                destinationId = R.id.inputMethodPreferenceFragment,
                iconRes = CoreR.drawable.input_24px,
            )
        )
        add(
            destination(
                key = "setting_route_dictionary",
                title = context.getString(R.string.category_dictionary),
                summary = context.getString(R.string.setting_category_dictionary_summary),
                category = SettingCategory.FREQUENT,
                keywords = listOf("dictionary", "learn", "user", "ng"),
                destinationId = R.id.dictionaryPreferenceFragment,
                iconRes = CoreR.drawable.dictionary_24px,
            )
        )
        add(
            destination(
                key = "clipboard_history_preference_fragment",
                title = context.getString(R.string.clipboard_history_fragment_title),
                summary = context.getString(R.string.clipboard_history_fragment_summary),
                category = SettingCategory.FREQUENT,
                keywords = listOf("clipboard", "history", "paste"),
                destinationId = R.id.clipboardHistoryFragment,
                iconRes = CoreR.drawable.content_paste_24px,
            )
        )
        add(
            destination(
                key = "setting_route_clipboard_shortcut",
                title = context.getString(R.string.setting_category_clipboard_shortcut_title),
                summary = context.getString(R.string.setting_category_clipboard_shortcut_summary),
                category = SettingCategory.FREQUENT,
                keywords = listOf("clipboard", "shortcut", "symbol", "toolbar"),
                destinationId = R.id.clipboardShortcutPreferenceFragment,
                iconRes = CoreR.drawable.content_paste_24px,
            )
        )
        add(
            destination(
                key = "setting_route_ai_conversion",
                title = context.getString(R.string.setting_category_ai_conversion_title),
                summary = context.getString(R.string.setting_category_ai_conversion_summary),
                category = SettingCategory.FREQUENT,
                keywords = listOf("ai", "zenz", "gemma"),
                destinationId = R.id.aiConversionPreferenceFragment,
                iconRes = CoreR.drawable.lightbulb_24dp,
            )
        )
        if (CandidateRerankerProvider.isSupported) {
            add(
                destination(
                    key = "setting_route_nazuna_preferences",
                    title = context.getString(R.string.setting_category_nazuna_title),
                    summary = context.getString(R.string.setting_category_nazuna_summary),
                    category = SettingCategory.NAZUNA,
                    keywords = listOf("nazuna", "なずな", "ナズナ", "rerank", "リランカー", "文脈", "表記スタイル"),
                    destinationId = R.id.nazunaPreferenceFragment,
                    iconRes = CoreR.drawable.lightbulb_24dp,
                )
            )
        }
        if (AppVariantConfig.hasZenz) {
            add(
                destination(
                    key = "setting_route_zenz_preferences",
                    title = "zenz",
                    summary = context.getString(R.string.setting_route_zenz_summary),
                    category = SettingCategory.FREQUENT,
                    keywords = listOf("zenz", "ai", "conversion", "neural"),
                    destinationId = R.id.zenzPreferenceFragment,
                    iconRes = CoreR.drawable.lightbulb_24dp,
                )
            )
        }
        if (AppVariantConfig.hasGemma) {
            add(
                destination(
                    key = "setting_route_gemma_preferences",
                    title = context.getString(R.string.category_gemma_translation_title),
                    summary = context.getString(R.string.setting_route_gemma_summary),
                    category = SettingCategory.FREQUENT,
                    keywords = listOf("gemma", "ai", "gguf", "litert", "qwen", "llama", "conversion", "translation"),
                    destinationId = R.id.gemmaPreferenceFragment,
                    iconRes = CoreR.drawable.lightbulb_24dp,
                )
            )
        }
        add(
            destination(
                key = "setting_route_custom_keyboard_preferences",
                title = context.getString(R.string.category_custom_keyboard_title),
                summary = context.getString(R.string.setting_route_custom_keyboard_summary),
                category = SettingCategory.FREQUENT,
                keywords = listOf("custom", "layout", "keyboard"),
                destinationId = R.id.customKeyboardPreferenceFragment,
                iconRes = CoreR.drawable.ic_custom_icon,
            )
        )
        add(
            destination(
                key = "keyboard_selection_preference",
                title = context.getString(R.string.keyboard_selection_fragment_title),
                summary = context.getString(R.string.keyboard_selection_fragment_summary),
                category = SettingCategory.FREQUENT,
                keywords = listOf("keyboard", "order", "input method"),
                destinationId = R.id.keyboardSelectionFragment,
                iconRes = CoreR.drawable.input_24px,
            )
        )
        add(
            destination(
                key = "setting_route_operation_feedback",
                title = context.getString(R.string.setting_category_operation_feedback_title),
                summary = context.getString(R.string.setting_category_operation_feedback_summary),
                category = SettingCategory.FREQUENT,
                keywords = listOf("long press", "cursor", "delete", "vibration", "sound"),
                destinationId = R.id.operationFeedbackPreferenceFragment,
                iconRes = CoreR.drawable.baseline_settings_24,
            )
        )
        add(
            destination(
                key = "setting_route_advanced",
                title = context.getString(R.string.setting_category_advanced_title),
                summary = context.getString(R.string.setting_category_advanced_summary),
                category = SettingCategory.FREQUENT,
                keywords = listOf("advanced", "detail", "romaji", "legacy"),
                destinationId = R.id.advancedPreferenceFragment,
                iconRes = CoreR.drawable.more_vert_24px,
            )
        )
        }
        val xmlDestinations = SettingSearchIndex.destinationsForKeys(
            context = context,
            keys = (manualDestinations.map { it.key } + frequentCandidatePreferenceKeys).distinct(),
        )
        val officialIds = setOf(R.id.legacyCommonSectionFragment, R.id.keyboardThemeFragment, R.id.conversionEnginePreferenceFragment, R.id.candidateDisplayPreferenceFragment)
        val officialByKey = xmlDestinations.filter { destinationId(it.destination) in officialIds }.associateBy { it.key }
        val resolvedManual = manualDestinations.map { old ->
            officialByKey[old.key]?.copy(category = old.category, iconRes = old.iconRes, keywords = old.keywords + officialByKey.getValue(old.key).keywords) ?: old
        }
        return (resolvedManual + xmlDestinations).distinctBy { it.key }.map { item ->
            // This independent boolean has no dependent editor or custom persistence handler.
            if (item.key == "key_sound_preference") item.copy(
                title = context.getString(R.string.settings_key_sound), summary = "",
                destination = SettingDestinationType.SwitchPreference("key_sound_preference", false,
                    R.id.legacyCommonSectionFragment, "key_sound_preference"))
            else if (item.key == "keyboard_screen_preference") item.copy(title = context.getString(R.string.settings_size_position))
            else item
        }
    }

    private val frequentCandidatePreferenceKeys = listOf(
        "morse_maps",
        "morse_key_layout",
        "morse_beginner_guide",
        "morse_style",
        "morse_wpm",
        "morse_auto_boundary",
        "morse_boundary_ms",
        "morse_straight_threshold_ms",
        "morse_reverse",
        "morse_one_hand",
        "morse_pad_width",
        "morse_pad_height",
        "morse_pad_gap",
        "morse_sound",
        "morse_frequency",
        "morse_volume",
        "morse_vibration",
        "keyboard_floating_preference",
        "landscape_force_qwerty_preference",
        "keyboard_key_letter_size_fragment_preference",
        "keyboard_background_image_select_preference",
        "keyboard_background_video_select_preference",
        "keyboard_touch_effect_type_preference",
        "keyboard_touch_effect_liquid_ink_density_preference",
        "keyboard_touch_effect_aurora_ink_density_preference",
        "keyboard_touch_effect_cinematic_wave_color_mode_preference",
        "keyboard_touch_effect_cinematic_wave_type_preference",
        "keyboard_touch_effect_cinematic_wave_primary_color_preference",
        "keyboard_touch_effect_cinematic_wave_secondary_color_auto_preference",
        "keyboard_touch_effect_cinematic_wave_secondary_color_preference",
        "keyboard_touch_effect_cinematic_wave_opacity_percent_preference",
        "keyboard_touch_effect_cinematic_wave_intensity_percent_preference",
        "keyboard_touch_effect_cinematic_wave_motion_preference",
        "keyboard_touch_effect_cinematic_wave_touch_response_preference",
        "keyboard_touch_effect_cinematic_wave_quality_preference",
        "round_corner_keyboard_preference",
        "keyboard_corner_radius_dp_preference",
        "candidate_column_preference",
        "candidate_tab_visibility_preference",
        "stabilize_candidate_strip_height_preference",
        "candidate_fullscreen_button_visibility_preference",
        "candidate_tab_order_preference",
        "live_conversion_preference",
        "live_conversion_start_length_preference",
        "zero_query_suggestion_preference",
        "zero_query_display_as_normal_candidate_preference",
        "zero_query_toggle_visibility_preference",
        "zero_query_include_particles_and_punctuation_preference",
        "enable_typo_correction_japanese_flick_keyboard_preference",
        "enable_typo_correction_qwerty_english_keyboard_preference",
        "omission_search_preference",
        "conversion_cursor_resize_range_preference",
        "conversion_keep_composing_text_preference",
        AppPreference.BUNSETSU_EDIT_BAR_KEY,
        AppPreference.BUNSETSU_EDIT_BAR_HIDE_CANDIDATES_KEY,
        AppPreference.COMMITTED_PREEDIT_INPUT_KEY,
        AppPreference.COMMITTED_PREEDIT_ENTER_BEHAVIOR_KEY,
        AppPreference.COMMITTED_PREEDIT_HOLD_ON_DELETE_KEY,
        "reconversion_preference",
        "keyboard_selection_preference",
        "setting_route_sumire_preferences",
        "setting_route_kana_preferences",
        "setting_route_gojuon_preferences",
        "setting_route_qwerty_preferences",
        "setting_route_qwerty_english_preferences",
        "setting_route_qwerty_romaji_preferences",
        "setting_route_custom_keyboard_preferences",
        "setting_route_tablet_preferences",
        "flick_input_only_preference",
        "flick_editor_preview_preference",
        "flick_editor_preview_delay_ms",
        "flick_sensitivity_preference",
        "flick_threshold_shape_preference",
        "long_press_timeout_preference",
        "independent_multi_touch_preference",
        "delete_key_flick_left_preference",
        "delete_key_long_press_scrubber_preference",
        AppPreference.AUTO_CLOSE_OPENING_BRACKET_KEY,
        "undo_enable_preference",
        "vibration_preference",
        "key_sound_preference",
        "space_key_preference",
        "tenkey_space_flick_preference",
        "qwerty_romaji_space_flick_preference",
        "qwerty_english_space_flick_preference",
        AppPreference.QWERTY_ENGLISH_AUTO_SPACE_AFTER_COMMIT_KEY,
        AppPreference.QWERTY_ENGLISH_DELETE_BY_WORD_KEY,
        "qwerty_english_japanese_key_labels_preference",
        "voice_input_engine",
        "voice_input_model",
        "voice_input_backend",
        "voice_input_projector",
        "voice_input_import_model",
        "voice_input_import_projector",
        "voice_input_load_model",
        "voice_input_ui_style",
        "voice_input_continuous_listening",
        "voice_input_reading_candidates_enabled",
        "voice_input_keyboard_auto_start",
        "voice_input_switch_language_on_key_press",
        "voice_input_show_language_selector",
        "voice_input_language",
        "voice_input_quick_languages",
        "voice_input_language_mode",
        "voice_input_space_replacement_enabled",
        "voice_input_space_replacement",
        "voice_input_space_custom_text",
        "clipboard_history_preference_fragment",
        "clipboard_preview_enable_preference",
        "shortcut_toolbar_visibility_preference",
        "shortcut_toolbar_integrated_in_suggestion_preference",
        "shortcut_toolbar_integrated_panel_preference",
        "shortcut_panel_auto_return_preference",
        "calendar_date_format_settings_preference",
        "shortcut_toolbar_item_preference",
        "shortcut_toolbar_size_setting_fragment_preference",
        "symbol_mode_preference",
        "default_emoji_skin_tone_preference",
        "system_user_dictionary_builder_preference",
        "external_dictionary_settings_preference",
        "dictionary_browser_preference",
        "n_gram_rule_preference",
        "candidate_order_override_preference",
        "ng_word_preference",
        "romaji_english_boundary_rules_preference",
        "physical_keyboard_boundary_rules_preference",
        "learn_dictionary_strength_preference",
        "incognito_mode_detection_preference",
        "show_learned_candidates_in_incognito_preference",
        "user_dictionary_preference",
        "user_template_preference",
        "text_macro_candidate_preference",
        "enable_ai_conversion_zenz_preference",
        "enable_zenz_rerank_preference",
        "enable_ai_conversion_zenzai_preference",
        "zenz_model_select_preference",
        "enable_zenz_right_context_preference",
        "zenz_debounce_time_preference",
        "gemma_translation_enable_preference",
        "gemma_translation_target_language_preference",
        "gemma_prompt_template_management_preference",
    )

    fun categories(context: Context): List<SettingDestination> = listOfNotNull(
        destination(
            key = "setting_route_fit_tenkey",
            title = context.getString(R.string.fit_tenkey_title),
            summary = context.getString(R.string.fit_tenkey_summary),
            category = SettingCategory.INPUT_METHOD,
            keywords = listOf("fit", "フィット", "12キー", "フリック", "位置合わせ", "ボロノイ", "指の癖"),
            destinationId = R.id.fitTenkeyPreferenceFragment,
            iconRes = CoreR.drawable.keyboard_24px,
        ),
        destination(
            key = "setting_route_fit_qwerty",
            title = context.getString(R.string.fit_qwerty_title),
            summary = context.getString(R.string.fit_qwerty_summary),
            category = SettingCategory.INPUT_METHOD,
            keywords = listOf("fit", "フィット", "qwerty", "ローマ字", "位置合わせ", "ボロノイ", "指の癖"),
            destinationId = R.id.fitQwertyPreferenceFragment,
            iconRes = CoreR.drawable.keyboard_24px,
        ),
        destination(
            key = "setting_route_morse",
            title = context.getString(R.string.morse_title),
            summary = context.getString(R.string.morse_summary),
            category = SettingCategory.MORSE,
            keywords = listOf("morse", "モールス", "和文", "パドル", "paddle", "straight", "縦振り"),
            destinationId = R.id.morsePreferenceFragment,
            iconRes = CoreR.drawable.keyboard_24px,
        ),
        destination(
            key = "setting_route_split_keyboard",
            title = context.getString(R.string.split_keyboard_title),
            summary = context.getString(R.string.split_keyboard_summary),
            category = SettingCategory.INPUT_METHOD,
            keywords = listOf("split", "分割", "メイン", "サブ", "floating"),
            destinationId = R.id.splitKeyboardPreferenceFragment,
            iconRes = CoreR.drawable.keyboard_24px,
        ),
        destination(
            key = "setting_route_keyboard_display",
            title = context.getString(R.string.setting_category_keyboard_display_title),
            summary = context.getString(R.string.setting_category_keyboard_display_summary),
            category = SettingCategory.KEYBOARD_DISPLAY,
            keywords = listOf("size", "theme", "background", "appearance"),
            destinationId = R.id.keyboardDisplayPreferenceFragment,
            iconRes = CoreR.drawable.keyboard_24px,
        ),
        destination(
            key = "setting_route_input_method",
            title = context.getString(R.string.setting_category_input_method_title),
            summary = context.getString(R.string.setting_category_input_method_summary),
            category = SettingCategory.INPUT_METHOD,
            keywords = listOf("sumire", "kana", "qwerty", "custom"),
            destinationId = R.id.inputMethodPreferenceFragment,
            iconRes = CoreR.drawable.input_24px,
        ),
        destination(
            key = "setting_route_voice_input",
            title = context.getString(R.string.setting_category_voice_input_title),
            summary = context.getString(R.string.setting_category_voice_input_summary),
            category = SettingCategory.VOICE_INPUT,
            keywords = listOf("voice", "speech", "音声", "スペース", "置換", "区切り"),
            destinationId = R.id.voiceInputPreferenceFragment,
            iconRes = CoreR.drawable.settings_voice_24px,
        ),
        destination(
            key = "setting_route_optimization",
            title = context.getString(R.string.setting_category_optimization_title),
            summary = context.getString(R.string.setting_category_optimization_summary),
            category = SettingCategory.CONVERSION_ENGINE,
            keywords = listOf("optimization", "最適化", "typo", "誤字", "補正", "省略", "nazuna", "なずな", "リランカー", "rerank", "delete", "フリック"),
            destinationId = R.id.optimizationPreferenceFragment,
            iconRes = CoreR.drawable.lightbulb_24dp,
        ),
        destination(
            key = "setting_route_nazuna_preferences",
            title = context.getString(R.string.setting_category_nazuna_title),
            summary = context.getString(R.string.setting_category_nazuna_summary),
            category = SettingCategory.NAZUNA,
            keywords = listOf("nazuna", "なずな", "ナズナ", "rerank", "リランカー", "文脈変換", "表記スタイル"),
            destinationId = R.id.nazunaPreferenceFragment,
            iconRes = CoreR.drawable.lightbulb_24dp,
        ).takeIf { CandidateRerankerProvider.isSupported },
        destination(
            key = "setting_route_candidate_conversion",
            title = context.getString(R.string.setting_category_candidate_conversion_title),
            summary = context.getString(R.string.setting_category_candidate_conversion_summary),
            category = SettingCategory.CANDIDATE_CONVERSION,
            keywords = listOf("candidate", "conversion", "reconversion", "typo"),
            destinationId = R.id.candidateConversionPreferenceFragment,
            iconRes = CoreR.drawable.arrows_output_24px,
        ),
        destination(
            key = "setting_route_conversion_engine",
            title = context.getString(R.string.conversion_engine_category_title),
            summary = context.getString(R.string.setting_category_conversion_engine_summary),
            category = SettingCategory.CONVERSION_ENGINE,
            keywords = listOf("conversion", "engine", "session", "legacy"),
            destinationId = R.id.conversionEnginePreferenceFragment,
            iconRes = CoreR.drawable.swap_horiz_24px,
        ),
        destination(
            key = "setting_route_dictionary",
            title = context.getString(R.string.category_dictionary),
            summary = context.getString(R.string.setting_category_dictionary_summary),
            category = SettingCategory.DICTIONARY,
            keywords = listOf("dictionary", "learn", "ng", "template"),
            destinationId = R.id.dictionaryPreferenceFragment,
            iconRes = CoreR.drawable.dictionary_24px,
        ),
        destination(
            key = "setting_route_ai_conversion",
            title = context.getString(R.string.setting_category_ai_conversion_title),
            summary = context.getString(R.string.setting_category_ai_conversion_summary),
            category = SettingCategory.AI_CONVERSION,
            keywords = listOf("ai", "zenz", "gemma"),
            destinationId = R.id.aiConversionPreferenceFragment,
            iconRes = CoreR.drawable.lightbulb_24dp,
        ),
        destination(
            key = "setting_route_clipboard_shortcut",
            title = context.getString(R.string.setting_category_clipboard_shortcut_title),
            summary = context.getString(R.string.setting_category_clipboard_shortcut_summary),
            category = SettingCategory.CLIPBOARD_SHORTCUT,
            keywords = listOf("clipboard", "shortcut", "symbol", "toolbar"),
            destinationId = R.id.clipboardShortcutPreferenceFragment,
            iconRes = CoreR.drawable.content_paste_24px,
        ),
        destination(
            key = "setting_route_operation_feedback",
            title = context.getString(R.string.setting_category_operation_feedback_title),
            summary = context.getString(R.string.setting_category_operation_feedback_summary),
            category = SettingCategory.OPERATION_FEEDBACK,
            keywords = listOf("long press", "cursor", "delete", "vibration", "sound"),
            destinationId = R.id.operationFeedbackPreferenceFragment,
            iconRes = CoreR.drawable.baseline_settings_24,
        ),
        destination(
            key = "setting_route_backup",
            title = context.getString(R.string.back_up),
            summary = context.getString(R.string.setting_category_backup_summary),
            category = SettingCategory.BACKUP,
            keywords = listOf("backup", "export", "import"),
            destinationId = R.id.generalInfoPreferenceFragment,
            iconRes = CoreR.drawable.baseline_save_24,
        ),
        destination(
            key = "setting_route_app_info",
            title = context.getString(R.string.category_about_app_title),
            summary = context.getString(R.string.setting_category_app_info_summary),
            category = SettingCategory.APP_INFO,
            keywords = listOf("version", "license", "open source"),
            destinationId = R.id.generalInfoPreferenceFragment,
            iconRes = CoreR.drawable.question_mark_24dp,
        ),
        destination(
            key = "setting_route_usability_onboarding",
            title = context.getString(R.string.usability_onboarding_title),
            summary = context.getString(R.string.usability_onboarding_summary),
            category = SettingCategory.FREQUENT,
            keywords = listOf(
                "onboarding",
                "setup",
                "wizard",
                "preset",
                "quick",
                "オンボーディング",
                "初期設定",
                "かんたん設定",
                "使用感",
                "プリセット",
                "トグル",
                "フリック",
                "ライブ変換",
            ),
            destinationId = R.id.usabilityOnboardingFragment,
            iconRes = CoreR.drawable.lightbulb_24dp,
        ),
        destination(
            key = "setting_route_advanced",
            title = context.getString(R.string.setting_category_advanced_title),
            summary = context.getString(R.string.setting_category_advanced_summary),
            category = SettingCategory.ADVANCED,
            keywords = listOf("advanced", "detail", "romaji", "legacy"),
            destinationId = R.id.advancedPreferenceFragment,
            iconRes = CoreR.drawable.more_vert_24px,
        ),
    )

    fun homeCategories(context: Context): List<SettingDestination> {
        fun route(
            key: String,
            title: Int,
            summary: Int,
            id: Int,
            icon: Int,
            category: SettingCategory,
        ) = destination(
            key = key,
            title = context.getString(title),
            summary = context.getString(summary),
            category = category,
            keywords = emptyList(),
            destinationId = id,
            iconRes = icon,
        )
        return buildList {
            add(
                route(
                    key = "setting_route_usability_onboarding",
                    title = R.string.usability_onboarding_title,
                    summary = R.string.usability_onboarding_summary,
                    id = R.id.usabilityOnboardingFragment,
                    icon = CoreR.drawable.lightbulb_24dp,
                    category = SettingCategory.FREQUENT,
                )
            )
            add(
                route(
                    key = "settings_home_keyboard_list",
                    title = R.string.settings_gboard_cat_keyboard,
                    summary = R.string.settings_keyboard_list_summary,
                    id = R.id.keyboardSelectionFragment,
                    icon = CoreR.drawable.keyboard_24px,
                    category = SettingCategory.INPUT_METHOD,
                )
            )
            add(
                route(
                    key = "settings_home_input_flick",
                    title = R.string.settings_gboard_cat_preferences,
                    summary = R.string.settings_input_flick_summary,
                    id = R.id.inputFlickPreferenceFragment,
                    icon = R.drawable.ic_gboard_tune_24,
                    category = SettingCategory.OPERATION_FEEDBACK,
                )
            )
            add(
                route(
                    key = "setting_route_keyboard_display",
                    title = R.string.settings_gboard_cat_theme,
                    summary = R.string.settings_appearance_summary,
                    id = R.id.keyboardDisplayPreferenceFragment,
                    icon = R.drawable.ic_gboard_palette_24,
                    category = SettingCategory.KEYBOARD_DISPLAY,
                )
            )
            add(
                route(
                    key = "setting_route_candidate_conversion",
                    title = R.string.settings_gboard_cat_text_correction,
                    summary = R.string.setting_category_candidate_conversion_summary,
                    id = R.id.candidateConversionPreferenceFragment,
                    icon = R.drawable.ic_gboard_auto_fix_24,
                    category = SettingCategory.CANDIDATE_CONVERSION,
                )
            )
            if (CandidateRerankerProvider.isSupported || AppVariantConfig.hasZenz || AppVariantConfig.hasGemma) {
                add(
                    route(
                        key = "setting_route_ai_conversion",
                        title = R.string.settings_gboard_cat_ai,
                        summary = R.string.setting_category_ai_conversion_summary,
                        id = R.id.aiConversionPreferenceFragment,
                        icon = CoreR.drawable.lightbulb_24dp,
                        category = SettingCategory.AI_CONVERSION,
                    )
                )
            }
            add(
                route(
                    key = "setting_route_dictionary",
                    title = R.string.settings_gboard_cat_dictionary,
                    summary = R.string.settings_dictionary_summary,
                    id = R.id.dictionaryPreferenceFragment,
                    icon = CoreR.drawable.dictionary_24px,
                    category = SettingCategory.DICTIONARY,
                )
            )
            add(
                route(
                    key = "setting_route_clipboard_shortcut",
                    title = R.string.settings_gboard_cat_clipboard,
                    summary = R.string.setting_category_clipboard_shortcut_summary,
                    id = R.id.clipboardShortcutPreferenceFragment,
                    icon = CoreR.drawable.content_paste_24px,
                    category = SettingCategory.CLIPBOARD_SHORTCUT,
                )
            )
            add(
                route(
                    key = "setting_route_voice_input",
                    title = R.string.settings_gboard_cat_voice,
                    summary = R.string.setting_category_voice_input_summary,
                    id = R.id.voiceInputPreferenceFragment,
                    icon = CoreR.drawable.settings_voice_24px,
                    category = SettingCategory.VOICE_INPUT,
                )
            )
            add(
                route(
                    key = "settings_home_external",
                    title = R.string.settings_gboard_cat_external,
                    summary = R.string.settings_external_summary,
                    id = R.id.externalKeyboardPreferenceFragment,
                    icon = CoreR.drawable.keyboard_command_key_24px,
                    category = SettingCategory.INPUT_METHOD,
                )
            )
            add(
                route(
                    key = "setting_route_advanced",
                    title = R.string.settings_gboard_cat_advanced,
                    summary = R.string.setting_category_advanced_summary,
                    id = R.id.advancedPreferenceFragment,
                    icon = CoreR.drawable.baseline_settings_24,
                    category = SettingCategory.ADVANCED,
                )
            )
            add(
                route(
                    key = "setting_route_app_info",
                    title = R.string.settings_gboard_cat_about,
                    summary = R.string.setting_category_app_info_summary,
                    id = R.id.generalInfoPreferenceFragment,
                    icon = R.drawable.ic_gboard_info_24,
                    category = SettingCategory.APP_INFO,
                )
            )
        }
    }

    fun management(context: Context): List<SettingDestination> = listOf(
        destination(
            key = "setting_management_learn_dictionary",
            title = context.getString(R.string.learn_dictionary_fragment_title),
            summary = context.getString(R.string.setting_management_learn_dictionary_summary),
            category = SettingCategory.MANAGEMENT,
            keywords = listOf("learn", "dictionary", "history"),
            destinationId = R.id.navigation_learn_dictionary,
            iconRes = CoreR.drawable.table_lamp_24px,
            destinationType = SettingDestinationType.ManagementDestination(
                destinationId = R.id.navigation_learn_dictionary,
            ),
        ),
        destination(
            key = "setting_management_user_dictionary",
            title = context.getString(R.string.user_dictionary_title),
            summary = context.getString(R.string.setting_management_user_dictionary_summary),
            category = SettingCategory.MANAGEMENT,
            keywords = listOf("user", "dictionary", "word"),
            destinationId = R.id.navigation_user_dictionary,
            iconRes = CoreR.drawable.dictionary_24px,
            destinationType = SettingDestinationType.ManagementDestination(
                destinationId = R.id.navigation_user_dictionary,
            ),
        ),
        destination(
            key = "dictionary_browser_preference",
            title = context.getString(R.string.dictionary_browser_title),
            summary = context.getString(R.string.dictionary_browser_summary),
            category = SettingCategory.MANAGEMENT,
            keywords = listOf("dictionary", "word", "search", "辞書", "単語", "一覧", "検索"),
            destinationId = R.id.dictionaryBrowserFragment,
            iconRes = CoreR.drawable.dictionary_24px,
            destinationType = SettingDestinationType.ManagementDestination(R.id.dictionaryBrowserFragment),
        ),
        destination(
            key = "setting_management_user_template",
            title = context.getString(R.string.user_template_fragment_title),
            summary = context.getString(R.string.setting_management_user_template_summary),
            category = SettingCategory.MANAGEMENT,
            keywords = listOf("template", "snippet"),
            destinationId = R.id.userTemplateFragment,
            iconRes = CoreR.drawable.book_3_24px,
            destinationType = SettingDestinationType.ManagementDestination(
                destinationId = R.id.userTemplateFragment,
            ),
        ),
        destination(
            key = "setting_management_text_macro",
            title = context.getString(R.string.text_macro_title),
            summary = context.getString(R.string.text_macro_management_summary),
            category = SettingCategory.MANAGEMENT,
            keywords = listOf("macro", "dynamic", "template", "snippet"),
            destinationId = R.id.textMacroFragment,
            iconRes = CoreR.drawable.book_3_24px,
            destinationType = SettingDestinationType.ManagementDestination(
                destinationId = R.id.textMacroFragment,
            ),
        ),
        destination(
            key = "setting_management_custom_keyboard",
            title = context.getString(R.string.custom_keyboard_fragment_label),
            summary = context.getString(R.string.setting_management_custom_keyboard_summary),
            category = SettingCategory.MANAGEMENT,
            keywords = listOf("custom", "keyboard", "layout"),
            destinationId = R.id.keyboardListFragment,
            iconRes = CoreR.drawable.keyboard_24px,
            destinationType = SettingDestinationType.ManagementDestination(
                destinationId = R.id.keyboardListFragment,
            ),
        ),
    )

    fun all(context: Context): List<SettingDestination> =
        defaultFrequent(context) + categories(context) + management(context)

    fun categoryTitle(context: Context, category: SettingCategory): String =
        when (category) {
            SettingCategory.FREQUENT -> context.getString(R.string.setting_home_frequent_title)
            SettingCategory.KEYBOARD_DISPLAY -> context.getString(R.string.setting_category_keyboard_display_title)
            SettingCategory.MORSE -> context.getString(R.string.morse_title)
            SettingCategory.INPUT_METHOD -> context.getString(R.string.setting_category_input_method_title)
            SettingCategory.VOICE_INPUT -> context.getString(R.string.setting_category_voice_input_title)
            SettingCategory.CANDIDATE_CONVERSION -> context.getString(R.string.setting_category_candidate_conversion_title)
            SettingCategory.CONVERSION_ENGINE -> context.getString(R.string.conversion_engine_category_title)
            SettingCategory.DICTIONARY -> context.getString(R.string.category_dictionary)
            SettingCategory.TEXT_MACRO -> context.getString(R.string.setting_category_text_macro_title)
            SettingCategory.NAZUNA -> context.getString(R.string.setting_category_nazuna_title)
            SettingCategory.AI_CONVERSION -> context.getString(R.string.setting_category_ai_conversion_title)
            SettingCategory.CLIPBOARD_SHORTCUT -> context.getString(R.string.setting_category_clipboard_shortcut_title)
            SettingCategory.OPERATION_FEEDBACK -> context.getString(R.string.setting_category_operation_feedback_title)
            SettingCategory.MANAGEMENT -> context.getString(R.string.setting_category_management_title)
            SettingCategory.BACKUP -> context.getString(R.string.back_up)
            SettingCategory.APP_INFO -> context.getString(R.string.category_about_app_title)
            SettingCategory.ADVANCED -> context.getString(R.string.setting_category_advanced_title)
        }

    @DrawableRes
    fun defaultIconForCategory(category: SettingCategory): Int =
        when (category) {
            SettingCategory.FREQUENT -> CoreR.drawable.baseline_check_24
            SettingCategory.KEYBOARD_DISPLAY -> CoreR.drawable.keyboard_24px
            SettingCategory.MORSE -> CoreR.drawable.keyboard_24px
            SettingCategory.INPUT_METHOD -> CoreR.drawable.input_24px
            SettingCategory.VOICE_INPUT -> CoreR.drawable.settings_voice_24px
            SettingCategory.CANDIDATE_CONVERSION -> CoreR.drawable.arrows_output_24px
            SettingCategory.CONVERSION_ENGINE -> CoreR.drawable.swap_horiz_24px
            SettingCategory.DICTIONARY -> CoreR.drawable.dictionary_24px
            SettingCategory.TEXT_MACRO -> CoreR.drawable.book_3_24px
            SettingCategory.NAZUNA -> CoreR.drawable.lightbulb_24dp
            SettingCategory.AI_CONVERSION -> CoreR.drawable.lightbulb_24dp
            SettingCategory.CLIPBOARD_SHORTCUT -> CoreR.drawable.content_paste_24px
            SettingCategory.OPERATION_FEEDBACK -> CoreR.drawable.baseline_settings_24
            SettingCategory.MANAGEMENT -> CoreR.drawable.baseline_settings_24
            SettingCategory.BACKUP -> CoreR.drawable.baseline_save_24
            SettingCategory.APP_INFO -> CoreR.drawable.question_mark_24dp
            SettingCategory.ADVANCED -> CoreR.drawable.more_vert_24px
        }

    @IdRes
    fun routeDestinationId(key: String): Int? =
        when (key) {
            "setting_route_keyboard_display" -> R.id.keyboardDisplayPreferenceFragment
            "setting_route_input_method" -> R.id.inputMethodPreferenceFragment
            "setting_route_candidate_conversion" -> R.id.candidateConversionPreferenceFragment
            "setting_route_candidate_display" -> R.id.candidateDisplayPreferenceFragment
            "setting_route_optimization" -> R.id.optimizationPreferenceFragment
            "qwerty_gap_preference" -> R.id.qwertyGapFragment
            "setting_route_conversion_engine" -> R.id.conversionEnginePreferenceFragment
            "setting_route_utility_candidates" -> R.id.utilityCandidatePreferenceFragment
            "setting_route_dictionary" -> R.id.dictionaryPreferenceFragment
            "setting_route_ai_conversion" -> R.id.aiConversionPreferenceFragment
            "setting_route_clipboard_shortcut" -> R.id.clipboardShortcutPreferenceFragment
            "setting_route_operation_feedback" -> R.id.operationFeedbackPreferenceFragment
            "setting_route_general_info" -> R.id.generalInfoPreferenceFragment
            "setting_route_release_notes" -> R.id.releaseNotesFragment
            "setting_route_usability_onboarding" -> R.id.usabilityOnboardingFragment
            "setting_route_backup" -> R.id.generalInfoPreferenceFragment
            "setting_route_app_info" -> R.id.generalInfoPreferenceFragment
            "setting_route_advanced" -> R.id.advancedPreferenceFragment
            "setting_management_learn_dictionary" -> R.id.navigation_learn_dictionary
            "setting_management_user_dictionary" -> R.id.navigation_user_dictionary
            "setting_management_user_template" -> R.id.userTemplateFragment
            "setting_management_text_macro" -> R.id.textMacroFragment
            "setting_management_custom_keyboard" -> R.id.keyboardListFragment
            "setting_route_legacy_settings" -> R.id.settingMainFragment
            "setting_route_keyboard_theme" -> R.id.keyboardThemeFragment
            "theme_custom_candidate_empty_popup_bg_color" -> R.id.candidateDisplayPreferenceFragment
            "theme_custom_candidate_empty_popup_text_color" -> R.id.candidateDisplayPreferenceFragment
            "key_popup_use_custom_color_preference" -> R.id.keyboardThemeFragment
            "key_popup_background_color_preference" -> R.id.keyboardThemeFragment
            "key_popup_text_color_preference" -> R.id.keyboardThemeFragment
            "setting_route_kana_preferences" -> R.id.kanaPreferenceFragment
            "setting_route_gojuon_preferences" -> R.id.gojuonPreferenceFragment
            "setting_route_qwerty_preferences" -> R.id.qwertyPreferenceFragment
            "setting_route_qwerty_english_preferences" -> R.id.qwertyEnglishPreferenceFragment
            "setting_route_qwerty_romaji_preferences" -> R.id.qwertyRomajiPreferenceFragment
            "setting_route_qwerty_modeless_preferences" -> R.id.qwertyModelessPreferenceFragment
            "setting_route_sumire_preferences" -> R.id.sumirePreferenceFragment
            "setting_route_custom_keyboard_preferences" -> R.id.customKeyboardPreferenceFragment
            "setting_route_tablet_preferences" -> R.id.tabletPreferenceFragment
            "setting_route_hardware_keyboard_preferences" -> R.id.hardwareKeyboardPreferenceFragment
            "setting_route_common_preferences" -> R.id.commonPreferenceFragment
            "setting_route_zenz_preferences" -> R.id.zenzPreferenceFragment.takeIf { AppVariantConfig.hasZenz }
            "setting_route_gemma_preferences" -> R.id.gemmaPreferenceFragment.takeIf { AppVariantConfig.hasGemma }
            "setting_route_nazuna_preferences" -> R.id.nazunaPreferenceFragment.takeIf { CandidateRerankerProvider.isSupported }
            "custom_romaji_preference" -> R.id.romajiMapFragment
            "shortcut_toolbar_item_preference" -> R.id.shortcutSettingFragment
            "shortcut_toolbar_size_setting_fragment_preference" ->
                R.id.shortcutToolbarSizeSettingFragment
            "candidate_tab_order_preference" -> R.id.candidateTabOrderFragment
            "candidate_indicator_style_settings" -> R.id.candidateIndicatorPreferenceFragment
            "date_candidate_settings_preference" -> R.id.dateCandidateSettingsFragment
            "calendar_date_format_settings_preference" -> R.id.calendarDateFormatSettingsFragment
            "keyboard_selection_preference" -> R.id.keyboardSelectionFragment
            "keyboard_key_letter_size_fragment_preference" -> R.id.candidateDisplayPreferenceFragment
            "keyboard_screen_landscape_preference" -> R.id.keyboardSizeLandscapeFragment
            "candidate_view_height_setting_fragment_preference" -> R.id.candidateViewHeightSettingFragment
            "candidate_view_height_landscape_setting_fragment_preference" -> R.id.candidateHeightLandscapeSettingFragment
            "clipboard_history_preference_fragment" -> R.id.clipboardHistoryFragment
            "delete_key_flick_left_targets_preference" -> R.id.deleteKeyFlickTargetsFragment
            "cursor_move_after_commit_target_pairs_preference" -> R.id.cursorMoveTargetPairsFragment
            "keyboard_screen_preference" -> R.id.keyboardSettingFragment
            "preference_open_source" -> R.id.openSourceFragment
            "system_user_dictionary_builder_preference" -> R.id.systemUserDictionaryBuilderFragment
            "external_dictionary_settings_preference" -> R.id.externalDictionarySettingsFragment
            "dictionary_browser_preference" -> R.id.dictionaryBrowserFragment
            "n_gram_rule_preference" -> R.id.ngramRuleFragment
            "candidate_order_override_preference" -> R.id.candidateOrderOverrideFragment
            "custom_zero_query_dictionary_preference" -> R.id.customZeroQueryDictionaryFragment
            "ng_word_preference" -> R.id.ngWordFragment
            "gemma_prompt_template_management_preference" -> R.id.gemmaPromptTemplateFragment
            "morse_key_layout" -> R.id.morseLayoutFragment
            "morse_maps" -> R.id.morseMapListFragment
            "gojuon_keyboard_size_preference" -> R.id.gojuonSizeSettingsFragment
            "kana_keyboard_letter_size_preference" -> R.id.tenKeyCandidateLetterSizeFragment
            "tenkey_popup_view_style_preference" -> R.id.tenKeyPopupStyleSettingFragment
            "qwerty_button_size_preference" -> R.id.qwertyMarginSettingFragment
            "qwerty_popup_view_style_preference" -> R.id.qwertyPopupStyleSettingFragment
            "custom_qwerty_popup_style" -> R.id.customQwertyPopupStyleSettingFragment
            "qwerty_number_key_flick_setting_preference" -> R.id.qwertyNumberKeyFlickSettingFragment
            "sumire_keyboard_size_preference" -> R.id.flickKeyboardSizeSettingsFragment
            "custom_keyboard_size_preference" -> R.id.flickKeyboardSizeSettingsFragment
            "flick_keyboard_popup_view_style_preference" -> R.id.flickKeyboardPopupStyleListFragment
            "sumire_custom_angle_preference" -> R.id.circularFlickSettingsFragment
            "flick_sensitivity_studio_preference" -> R.id.flickSensitivityStudioFragment
            "qwerty_flick_sensitivity_studio_preference" -> R.id.flickSensitivityStudioFragment
            "circular_slot_action_setting_preference" -> R.id.circularSlotActionSettingFragment
            "sumire_special_key_editor_preference" -> R.id.sumireSpecialKeyEditorFragment
            "sumire_free_flick_settings" -> R.id.freeFlickSettingsFragment
            "sumire_popup_map_editor_preference" -> R.id.popupMapEditorFragment
            "physical_keyboard_shortcut_setting_preference" -> R.id.physicalKeyboardShortcutListFragment
            else -> null
        }

    fun isManagementDestinationKey(key: String): Boolean =
        key in managementDestinationKeys

    fun plainPreferenceInlineEditException(
        key: String,
        @IdRes destinationId: Int,
        highlightPreferenceKey: String?,
    ): SettingDestinationType? =
        when (key) {
            "long_press_timeout_preference" -> SettingDestinationType.IntPreferenceDialog(
                preferenceKey = key,
                min = 100,
                max = 2000,
                step = 1,
                defaultValue = 300,
                unit = "ms",
                destinationId = destinationId,
                highlightPreferenceKey = highlightPreferenceKey ?: key,
            )

            else -> null
        }

    @IdRes
    fun destinationId(destinationType: SettingDestinationType): Int? =
        when (destinationType) {
            is SettingDestinationType.NavDestination -> destinationType.destinationId
            is SettingDestinationType.ManagementDestination -> destinationType.destinationId
            is SettingDestinationType.SwitchPreference -> destinationType.destinationId
            is SettingDestinationType.ListPreference -> destinationType.destinationId
            is SettingDestinationType.SeekBarPreference -> destinationType.destinationId
            is SettingDestinationType.EditTextPreference -> destinationType.destinationId
            is SettingDestinationType.IntPreferenceDialog -> destinationType.destinationId
        }

    fun highlightPreferenceKey(destinationType: SettingDestinationType): String? =
        when (destinationType) {
            is SettingDestinationType.NavDestination -> destinationType.highlightPreferenceKey
            is SettingDestinationType.ManagementDestination -> destinationType.highlightPreferenceKey
            is SettingDestinationType.SwitchPreference -> destinationType.highlightPreferenceKey
            is SettingDestinationType.ListPreference -> destinationType.highlightPreferenceKey
            is SettingDestinationType.SeekBarPreference -> destinationType.highlightPreferenceKey
            is SettingDestinationType.EditTextPreference -> destinationType.highlightPreferenceKey
            is SettingDestinationType.IntPreferenceDialog -> destinationType.highlightPreferenceKey
        }

    fun destination(
        key: String,
        title: String,
        summary: String,
        category: SettingCategory,
        keywords: List<String>,
        @IdRes destinationId: Int,
        @DrawableRes iconRes: Int,
        highlightPreferenceKey: String? = null,
        destinationType: SettingDestinationType? = null,
        legacyTarget: LegacySettingTarget? = null,
        searchScope: SettingSearchScope = SettingSearchScope.NEW_HOME,
        location: String? = null,
    ): SettingDestination {
        val localizedKeywords = buildList {
            add(title)
            add(summary)
            add(key)
            addAll(keywords)
        }
        return SettingDestination(
            key = key,
            title = title,
            summary = summary,
            category = category,
            keywords = localizedKeywords,
            destination = destinationType ?: SettingDestinationType.NavDestination(
                destinationId = destinationId,
                highlightPreferenceKey = highlightPreferenceKey,
            ),
            iconRes = iconRes,
            legacyTarget = legacyTarget,
            searchScope = searchScope,
            location = location,
        )
    }
}

package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.core.domain.flick.FlickGestureProfile
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.core.data.clicked_symbol.SymbolMode
import com.kazumaproject.markdownhelperkeyboard.ime_service.committed_preedit.CommittedPreeditEnterBehavior
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.CandidateTab
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.ClassifiedDictionaries
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategoryLoadState
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionAggressiveness
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.utility.UtilityCandidateConfig
import com.kazumaproject.markdownhelperkeyboard.converter.date.DateCandidateConfig
import com.kazumaproject.markdownhelperkeyboard.learning.LearningEligibilityPolicy
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.VoiceInputSettings
import com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig

/** Grouped configuration for the interactive bunsetsu editing bar. */
data class BunsetsuEditBarConfig(
    val enabled: Boolean = false,
    val hideCandidatesUntilFocus: Boolean = false,
    val maxLines: Int = 1,
    val highlightUncertain: Boolean = true,
    val showHiragana: Boolean = true,
    val tapToSplit: Boolean = true,
    val floating: Boolean = false,
    val textSizeSp: Int = DEFAULT_TEXT_SIZE_SP,
) {
    companion object {
        const val MIN_TEXT_SIZE_SP = 12
        const val DEFAULT_TEXT_SIZE_SP = 16
        const val MAX_TEXT_SIZE_SP = 24

        fun from(appPreference: AppPreference) = BunsetsuEditBarConfig(
            enabled = appPreference.bunsetsu_edit_bar_preference,
            hideCandidatesUntilFocus = appPreference.bunsetsu_edit_bar_hide_candidates_preference,
            maxLines = appPreference.bunsetsu_edit_bar_max_lines_preference
                .toIntOrNull()?.coerceIn(1, 2) ?: 1,
            highlightUncertain = appPreference.bunsetsu_edit_bar_highlight_uncertain_preference,
            showHiragana = appPreference.bunsetsu_edit_bar_hiragana_preference,
            tapToSplit = appPreference.bunsetsu_edit_bar_tap_to_split_preference,
            floating = appPreference.bunsetsu_edit_bar_floating_preference,
            textSizeSp = appPreference.bunsetsu_edit_bar_text_size_preference,
        )
    }
}

/** Grouped configuration for underline-free committed-state live input. */
data class CommittedPreeditConfig(
    val enabled: Boolean = false,
    val enterBehavior: CommittedPreeditEnterBehavior = CommittedPreeditEnterBehavior.NEWLINE,
    val holdOnDelete: Boolean = false,
)

/** Appearance settings are grouped to keep snapshot copy/default calls within DEX's 255-word limit. */
data class ImeKeyboardAppearance(
    val keyboardThemeMode: String,
    val customThemeBgColor: Int,
    val customThemeKeyColor: Int,
    val customThemeSpecialKeyColor: Int,
    val customThemeKeyTextColor: Int,
    val customThemeSpecialKeyTextColor: Int,
    val customThemeCandidateTextColor: Int,
    val customThemeCandidateItemBgColor: Int,
    val customThemeCandidateItemPressedBgColor: Int,
    val customThemeCandidateEmptyPopupBgColor: Int,
    val customThemeCandidateEmptyPopupTextColor: Int,
    val customThemeShortcutIconColor: Int,
    val customThemeQwertySymbolKeymapTextColor: Int = customThemeKeyTextColor,
    val liquidGlassThemePreference: Boolean,
    val liquidGlassKeyBlurRadiousPreference: Int,
    val keyboardTouchEffectTypePreference: String,
    val keyboardTouchEffectQualityPreference: String,
    val suminagashiInkEffectPreference: Boolean,
    val suminagashiInkColorModePreference: String,
    val suminagashiInkColorPreference: Int,
    val keyboardTouchEffectColorModePreference: String,
    val keyboardTouchEffectColorPreference: Int,
    val keyboardTouchEffectPalettePreference: String,
    val liquidInkDensityPreference: Int,
    val auroraInkDensityPreference: Int,
    val cinematicWaveColorModePreference: String,
    val cinematicWavePrimaryColorPreference: Int,
    val cinematicWaveSecondaryColorPreference: Int,
    val cinematicWaveSecondaryColorAutoPreference: Boolean,
    val cinematicWaveTypePreference: String,
    val cinematicWaveOpacityPercentPreference: Int,
    val cinematicWaveIntensityPercentPreference: Int,
    val cinematicWaveMotionPreference: String,
    val cinematicWaveTouchResponsePreference: String,
    val cinematicWaveQualityPreference: String,
    val customKeyBorderEnablePreference: Boolean,
    val customKeyBorderEnableColor: Int,
    val customComposingTextPreference: Boolean,
    val inputCompositionBackgroundColor: Int,
    val inputCompositionTextColor: Int,
    val inputConversionBackgroundColor: Int,
    val inputConversionTextColor: Int,
    val candidateIndicatorStyles: com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.CandidateIndicatorStyles =
        com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.CandidateIndicatorStyles(),
)

data class ImePreferencesSnapshot(
    val keyboardOrder: List<KeyboardType>,
    val candidateTabOrder: List<CandidateTab>,
    val enabledDictionaryCategories: Set<DictionaryCategory> = emptySet(),
    val isFlickOnlyMode: Boolean,
    val flickEditorPreviewPreference: Boolean,
    val flickEditorPreviewDelayMillis: Int,
    val isOmissionSearchEnable: Boolean,
    val delayTime: Int,
    val isLearnDictionaryMode: Boolean,
    val learningStrength: LearningStrength = if (isLearnDictionaryMode) LearningStrength.HIGH else LearningStrength.OFF,
    val incognitoModeDetectionPreference: Boolean,
    val showLearnedCandidatesInIncognitoPreference: Boolean,
    val isUserDictionaryEnable: Boolean,
    val isUserTemplateEnable: Boolean,
    val isTextMacroCandidateEnable: Boolean,
    val systemNgramDictionaryEnabled: Boolean,
    val customNgramDictionaryEnabled: Boolean,
    val showCharacterIndicators: Boolean,
    val showCharacterTypeLabels: Boolean,
    val showDictionaryCandidateLabels: Boolean,
    val suppressHentaiganaCandidates: Boolean,
    val zeroQuerySuggestionPreference: Boolean,
    val zeroQueryDisplayAsNormalCandidate: Boolean = true,
    val zeroQueryToggleEnabled: Boolean = true,
    val zeroQueryIncludeParticlesAndPunctuation: Boolean = true,
    val hankakuPreference: Boolean,
    val customDirectModeSpaceHankakuPreference: Boolean,
    val isLiveConversionEnable: Boolean,
    val liveConversionStartLength: Int,
    val showLiveConversionCandidateYomi: Boolean,
    val liveConversionCandidateYomiTextSize: Int,
    val liveConversionCandidateYomiMode: String,
    val nBest: Int,
    val conversionBeamWidth: Int,
    val conversionBackend: ConversionBackend,
    val predictionConfig: PredictionConfig,
    val flickSensitivityPreferenceValue: Int,
    val flickThresholdShapePreferenceValue: String,
    val flickGestureProfile: FlickGestureProfile = FlickGestureProfile.DEFAULT,
    val qwertyFlickSettings: com.kazumaproject.core.domain.flick.FlickSurfaceSettings =
        com.kazumaproject.core.domain.flick.FlickSurfaceSettings.DEFAULT,
    val tfbiDiagonalRecognitionModePreferenceValue: String,
    val tfbiFlickRotationPreferenceValue: String,
    val sumireModeKeyHighlight: Boolean,
    val longPressTimeoutPreferenceValue: Int,
    val qwertyShowIMEButtonPreference: Boolean,
    val qwertyShowEmojiButtonPreference: Boolean,
    val tenkeyShowIMEButtonPreference: Boolean,
    val qwertyShowCursorButtonsPreference: Boolean,
    val qwertyShowNumberButtonsPreference: Boolean,
    val qwertyShowSwitchRomajiEnglishPreference: Boolean,
    val qwertyEnglishDirectInputPreference: Boolean,
    val qwertyEnglishJapaneseKeyLabelsPreference: Boolean,
    val qwertyGlideInputPreference: Boolean,
    val qwertyRomajiGlideInputPreference: Boolean,
    val qwertyRomajiGlideDeleteByWordPreference: Boolean,
    val qwertyGlideTrailFadeMsPreference: Int,
    val qwertyGlideTrailWidthDpPreference: Float,
    val qwertyGlideCommitPreviousCandidateOnNewGlidePreference: Boolean,
    val qwertyGlideInsertSpaceAfterCommittingPreviousCandidatePreference: Boolean,
    val qwertyEnglishAutoSpaceAfterCommitPreference: Boolean,
    val qwertyEnglishDeleteByWordPreference: Boolean,
    val qwertyShowPopupWindowPreference: Boolean,
    val tenkeySpaceFlickPreference: Boolean,
    val qwertyRomajiSpaceFlickPreference: Boolean,
    val qwertyEnglishSpaceFlickPreference: Boolean,
    val qwertyEnableFlickUpPreference: Boolean,
    val qwertyEnableFlickDownPreference: Boolean,
    val qwertyNumberKeyFlickUpChars: Map<String, String>,
    val qwertyNumberKeyFlickDownChars: Map<String, String>,
    val qwertyEnableZenkakuSpacePreference: Boolean,
    val qwertyRomajiHankakuNumberPreference: Boolean,
    val qwertyRomajiHankakuSymbolPreference: Boolean,
    val qwertyShowKutoutenButtonsPreference: Boolean,
    val showCandidateInPasswordPreference: Boolean,
    val inlineSuggestionEnabled: Boolean,
    val qwertyShowKeymapSymbolsPreference: Boolean,
    val qwertyRomajiShiftConversionPreference: Boolean,
    val isNgWordEnable: Boolean,
    val deleteKeyHighLight: Boolean,
    val customKeyboardSuggestionPreference: Boolean,
    val customDirectInputReplaceComposingPreference: Boolean,
    val userDictionaryPrefixMatchNumber: Int,
    val isVibration: Boolean,
    val vibrationTimingStr: String,
    val isKeySoundEnabled: Boolean,
    val keySoundVolumePercent: Int,
    val sumireInputKeyType: String,
    val sumireInputKeyLayoutType: String,
    val sumireInputStyle: String,
    val candidateColumns: String,
    val candidateColumnsLandscape: String,
    val candidateTabVisibility: Boolean,
    val stabilizeCandidateStripHeightPreference: Boolean,
    val candidateFullscreenButtonVisibility: Boolean = true,
    val symbolKeyboardFirstItem: SymbolMode,
    val defaultEmojiSkinTone: String,
    val isCustomKeyboardTwoWordsOutputEnable: Boolean,
    val tenkeyQWERTYSwitchNumber: Boolean,
    val tenkeyUseThreeStateKeyboard: Boolean,
    val independentMultiTouchEnabled: Boolean,
    val tenkeyNumberSymbolKeyGapDp: Int,
    val tenkeySwitchNumberToQwertyNumberPreference: Boolean,
    val tenkeyRestoreInputModeOnRestart: Boolean,
    val sumireRestoreInputModeOnRestart: Boolean,
    val tenkeyRestoreInputModeOnlyWithinTime: Boolean,
    val tenkeyRestoreInputModeTimeoutMinutes: Int,
    val tenkeyLastInputModeSavedAtEpochMillis: Long,
    val sumireRestoreInputModeOnlyWithinTime: Boolean,
    val sumireRestoreInputModeTimeoutMinutes: Int,
    val sumireLastInputModeSavedAtEpochMillis: Long,
    val tenkeyLastInputModePreference: String,
    val tenkeyLastInputModePresentationPreference: String,
    val tenkeyLastQwertyNumberReturnTargetPreference: String,
    val sumireLastInputModePreference: String,
    val sumireLastInputModePresentationPreference: String,
    val tabletTenkeyQwertySwitchEnglish: Boolean,
    val tenkeyJapaneseKeymapGuide: Boolean,
    val tenkeyEnglishKeymapGuide: Boolean,
    val tenkeyNumberKeymapGuide: Boolean,
    val sumireJapaneseKeymapGuide: Boolean,
    val sumireEnglishKeymapGuide: Boolean,
    val sumireNumberKeymapGuide: Boolean,
    val tenkeyEnglishShiftModePreference: Boolean,
    val sumireEnglishShiftModePreference: Boolean,
    val customKeymapGuide: Boolean,
    val flickGuideTextSizeSp: Int,
    val flickGuideMaxCharacters: Int,
    val isKeyboardFloatingMode: Boolean,
    val isKeyboardRounded: Boolean,
    val keyboardCornerRadiusDp: Int,
    val keyboardCornerTopLeft: Boolean,
    val keyboardCornerTopRight: Boolean,
    val keyboardCornerBottomLeft: Boolean,
    val keyboardCornerBottomRight: Boolean,
    val bunsetsuSeparation: Boolean,
    val bunsetsuCursorMove: Boolean,
    val conversionCursorResizeRange: Boolean = false,
    val keepComposingTextOnConversion: Boolean = false,
    val bunsetsuEditBarConfig: BunsetsuEditBarConfig = BunsetsuEditBarConfig(),
    val committedPreeditConfig: CommittedPreeditConfig = CommittedPreeditConfig(),
    val reconversionEnabled: Boolean,
    val conversionKeySwipePreference: Boolean,
    val physicalKeyboardInputMode: String,
    val physicalKeyboardModelessPreference: Boolean = false,
    val qwertyModelessCanonicalCasingPreference: Boolean = true,
    val qwertyModelessTop2CandidatesPreference: Boolean = true,
    val qwertyModelessSpaceBehaviorPreference: String = "smart_space",
    val switchQWERTYPassword: Boolean,
    val landscapeForceQwertyPreference: Boolean,
    val landscapeForceQwertyRomajiPreference: Boolean,
    val shortcutTollbarVisibility: Boolean,
    val shortcutToolbarIntegratedInSuggestion: Boolean,
    val shortcutToolbarIntegratedPanel: Boolean = true,
    val shortcutPanelAutoReturn: Boolean = false,
    val shortcutToolbarHeightDp: Int,
    val shortcutToolbarIconSizeDp: Int,
    val isDeleteLeftFlickPreference: Boolean,
    val isDeleteUpFlickPreference: Boolean,
    val isDeleteDownFlickPreference: Boolean,
    val isDeleteLongPressScrubberPreference: Boolean = false,
    val autoCloseOpeningBracketPreference: Boolean = false,
    val zenzDebounceTimePreference: Int,
    val zenzMaximumLetterSizePreference: Int,
    val zenzMaximumContextSizePreference: Int,
    val zenzMaximumThreadSizePreference: Int,
    val clipboardPreviewVisibility: Boolean,
    val clipboardPreviewTapToDelete: Boolean,
    val tenkeyHeightPreferenceValue: Int,
    val tenkeyWidthPreferenceValue: Int,
    val qwertyHeightPreferenceValue: Int,
    val qwertyWidthPreferenceValue: Int,
    val candidateViewHeightPreferenceValue: Int,
    val candidateViewHeightEmptyPreferenceValue: Int,
    val tenkeyPositionPreferenceValue: Boolean,
    val tenkeyBottomMarginPreferenceValue: Int,
    val qwertyPositionPreferenceValue: Boolean,
    val qwertyBottomMarginPreferenceValue: Int,
    val tenkeyStartMarginPreferenceValue: Int,
    val tenkeyEndMarginPreferenceValue: Int,
    val qwertyStartMarginPreferenceValue: Int,
    val qwertyEndMarginPreferenceValue: Int,
    val tenkeyLandscapeStartMarginPreferenceValue: Int,
    val tenkeyLandscapeEndMarginPreferenceValue: Int,
    val qwertyLandscapeStartMarginPreferenceValue: Int,
    val qwertyLandscapeEndMarginPreferenceValue: Int,
    val enableShowLastShownKeyboardInRestart: Boolean,
    val lastSavedKeyboardPosition: Int,
    val tenkeyHeightLandscapePreferenceValue: Int,
    val tenkeyWidthLandscapePreferenceValue: Int,
    val qwertyHeightLandscapePreferenceValue: Int,
    val qwertyWidthLandscapePreferenceValue: Int,
    val candidateViewLandscapeHeightPreferenceValue: Int,
    val candidateViewLandscapeHeightEmptyPreferenceValue: Int,
    val tenkeyLandscapePositionPreferenceValue: Boolean,
    val tenkeyLandscapeBottomMarginPreferenceValue: Int,
    val qwertyLandscapePositionPreferenceValue: Boolean,
    val qwertyLandscapeBottomMarginPreferenceValue: Int,
    val zenzEnableStatePreference: Boolean,
    val zenzProfilePreference: String,
    val zenzEnableLongPressConversionPreference: Boolean,
    val zenzRerankPreference: Boolean,
    val zenzaiDraftPreference: Boolean,
    val qwertyKeyVerticalMargin: Float,
    val qwertyKeyHorizontalGap: Float,
    val qwertyKeyIndentLarge: Float,
    val qwertyKeyIndentSmall: Float,
    val qwertyKeySideMargin: Float,
    val qwertyKeyTextSize: Float,
    val qwertySymbolKeymapTextSize: Float,
    val qwertySpecialKeyTextSize: Float,
    val qwertySpecialKeyIconSize: Float,
    val appearance: ImeKeyboardAppearance,
    val sumireEnglishQwertyPreference: Boolean,
    val conversionCandidatesRomajiEnablePreference: Boolean,
    val enableZenzRightContextPreference: Boolean,
    val learnFirstCandidateDictionaryPreference: Boolean,
    val learningEligibilityPolicy: LearningEligibilityPolicy,
    val enablePredictionSearchLearnDictionaryPreference: Boolean,
    val learnPredictionPreference: Int,
    val userDictionaryPredictionCandidateLimit: Int,
    val learnDictionaryPredictionCandidateLimit: Int,
    val circularFlickWindowScale: Float,
    val circularFlickDirectionCount: Int,
    val customKeyBorderWidth: Int,
    val qwertySwitchNumberKeyWithoutNumberPreference: Boolean,
    val customRomajiZenkakuConversionEnablePreference: Boolean,
    val omissionSearchOffsetScorePreference: Int,
    val enableTypoCorrectionJapaneseFlickKeyboardOffsetScorePreference: Int,
    val enableTypoCorrectionJapaneseFlickKeyboardPreference: Boolean,
    val enableTypoCorrectionQwertyEnglishKeyboardPreference: Boolean,
    val enableGemmaTranslationPreference: Boolean,
    val utilityCandidateConfig: UtilityCandidateConfig,
    val dateCandidateConfig: DateCandidateConfig,
    val calendarDateFormatConfig: com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel.CalendarDateFormatConfig =
        com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel.CalendarDateFormatConfig(),
    val voiceInputSettings: VoiceInputSettings = VoiceInputSettings(),
    val keyboardSkin: KeyboardSkinId = KeyboardSkinId.DEFAULT,
) {
    val keyboardThemeMode get() = appearance.keyboardThemeMode
    val customThemeBgColor get() = appearance.customThemeBgColor
    val customThemeKeyColor get() = appearance.customThemeKeyColor
    val customThemeSpecialKeyColor get() = appearance.customThemeSpecialKeyColor
    val customThemeKeyTextColor get() = appearance.customThemeKeyTextColor
    val customThemeSpecialKeyTextColor get() = appearance.customThemeSpecialKeyTextColor
    val customThemeCandidateTextColor get() = appearance.customThemeCandidateTextColor
    val customThemeCandidateItemBgColor get() = appearance.customThemeCandidateItemBgColor
    val customThemeCandidateItemPressedBgColor get() = appearance.customThemeCandidateItemPressedBgColor
    val customThemeCandidateEmptyPopupBgColor get() = appearance.customThemeCandidateEmptyPopupBgColor
    val customThemeCandidateEmptyPopupTextColor get() = appearance.customThemeCandidateEmptyPopupTextColor
    val customThemeShortcutIconColor get() = appearance.customThemeShortcutIconColor
    val customThemeQwertySymbolKeymapTextColor get() = appearance.customThemeQwertySymbolKeymapTextColor
    val liquidGlassThemePreference get() = appearance.liquidGlassThemePreference
    val liquidGlassKeyBlurRadiousPreference get() = appearance.liquidGlassKeyBlurRadiousPreference
    val keyboardTouchEffectTypePreference get() = appearance.keyboardTouchEffectTypePreference
    val keyboardTouchEffectQualityPreference get() = appearance.keyboardTouchEffectQualityPreference
    val suminagashiInkEffectPreference get() = appearance.suminagashiInkEffectPreference
    val suminagashiInkColorModePreference get() = appearance.suminagashiInkColorModePreference
    val suminagashiInkColorPreference get() = appearance.suminagashiInkColorPreference
    val keyboardTouchEffectColorModePreference get() = appearance.keyboardTouchEffectColorModePreference
    val keyboardTouchEffectColorPreference get() = appearance.keyboardTouchEffectColorPreference
    val keyboardTouchEffectPalettePreference get() = appearance.keyboardTouchEffectPalettePreference
    val liquidInkDensityPreference get() = appearance.liquidInkDensityPreference
    val auroraInkDensityPreference get() = appearance.auroraInkDensityPreference
    val cinematicWaveColorModePreference get() = appearance.cinematicWaveColorModePreference
    val cinematicWavePrimaryColorPreference get() = appearance.cinematicWavePrimaryColorPreference
    val cinematicWaveSecondaryColorPreference get() = appearance.cinematicWaveSecondaryColorPreference
    val cinematicWaveSecondaryColorAutoPreference get() = appearance.cinematicWaveSecondaryColorAutoPreference
    val cinematicWaveTypePreference get() = appearance.cinematicWaveTypePreference
    val cinematicWaveOpacityPercentPreference get() = appearance.cinematicWaveOpacityPercentPreference
    val cinematicWaveIntensityPercentPreference get() = appearance.cinematicWaveIntensityPercentPreference
    val cinematicWaveMotionPreference get() = appearance.cinematicWaveMotionPreference
    val cinematicWaveTouchResponsePreference get() = appearance.cinematicWaveTouchResponsePreference
    val cinematicWaveQualityPreference get() = appearance.cinematicWaveQualityPreference
    val customKeyBorderEnablePreference get() = appearance.customKeyBorderEnablePreference
    val customKeyBorderEnableColor get() = appearance.customKeyBorderEnableColor
    val customComposingTextPreference get() = appearance.customComposingTextPreference
    val inputCompositionBackgroundColor get() = appearance.inputCompositionBackgroundColor
    val inputCompositionTextColor get() = appearance.inputCompositionTextColor
    val inputConversionBackgroundColor get() = appearance.inputConversionBackgroundColor
    val inputConversionTextColor get() = appearance.inputConversionTextColor

    /** Presentation overrides only: saved values and all input/layout fields remain intact. */
    fun withKeyboardSkinAppearance(): ImePreferencesSnapshot {
        val palette = KeyboardSkinRegistry.find(keyboardSkin)?.palette ?: return this
        return copy(
            appearance = appearance.copy(
                keyboardThemeMode = "custom",
                customThemeBgColor = palette.background,
                customThemeKeyColor = palette.key,
                customThemeSpecialKeyColor = palette.specialKey,
                customThemeKeyTextColor = palette.text,
                customThemeSpecialKeyTextColor = palette.specialText,
                customThemeCandidateTextColor = palette.text,
                customThemeCandidateItemBgColor = palette.background,
                customThemeCandidateItemPressedBgColor = palette.pressed,
                customThemeCandidateEmptyPopupBgColor = palette.key,
                customThemeCandidateEmptyPopupTextColor = palette.text,
                customThemeShortcutIconColor = palette.text,
                customThemeQwertySymbolKeymapTextColor = palette.text,
                liquidGlassThemePreference = false,
                liquidGlassKeyBlurRadiousPreference = 255,
                keyboardTouchEffectTypePreference = "none",
                customKeyBorderEnablePreference = false,
            ),
        )
    }

    companion object {
        fun from(
            appPreference: AppPreference,
            dictionarySourceResolver: DictionarySourceResolver? = null,
            customThemeCandidateItemPressedBgColorDefault: Int =
                AppPreference.DEFAULT_CUSTOM_THEME_CANDIDATE_ITEM_PRESSED_BG_COLOR
        ): ImePreferencesSnapshot {
            fun optionalEnabled(category: DictionaryCategory, legacyValue: Boolean?): Boolean {
                val state = dictionarySourceResolver?.resolveCategoryLoadState(category)
                return when (state) {
                    DictionaryCategoryLoadState.User,
                    DictionaryCategoryLoadState.Bundled -> true
                    DictionaryCategoryLoadState.Disabled,
                    DictionaryCategoryLoadState.Partial,
                    DictionaryCategoryLoadState.Invalid,
                    DictionaryCategoryLoadState.Missing -> false
                    null -> legacyValue ?: false
                }
            }
            return ImePreferencesSnapshot(
                keyboardOrder = appPreference.keyboard_order,
                candidateTabOrder = appPreference.candidate_tab_order,
                enabledDictionaryCategories = ClassifiedDictionaries.categories.filterTo(linkedSetOf()) {
                    optionalEnabled(it, true)
                },
                isFlickOnlyMode = appPreference.flick_input_only_preference ?: false,
                flickEditorPreviewPreference = appPreference.flick_editor_preview_preference,
                flickEditorPreviewDelayMillis = appPreference.flick_editor_preview_delay_ms,
                isOmissionSearchEnable = appPreference.omission_search_preference ?: false,
                delayTime = appPreference.time_same_pronounce_typing_preference ?: 1000,
                isLearnDictionaryMode = appPreference.learningStrength.isEnabled,
                learningStrength = appPreference.learningStrength,
                incognitoModeDetectionPreference =
                    appPreference.incognito_mode_detection_preference,
                showLearnedCandidatesInIncognitoPreference =
                    appPreference.show_learned_candidates_in_incognito_preference,
                isUserDictionaryEnable = appPreference.user_dictionary_preference ?: true,
                isUserTemplateEnable = appPreference.user_template_preference ?: true,
                isTextMacroCandidateEnable = appPreference.text_macro_candidate_preference,
                systemNgramDictionaryEnabled =
                    appPreference.system_ngram_dictionary_enable_preference,
                customNgramDictionaryEnabled =
                    appPreference.custom_ngram_dictionary_enable_preference,
                showCharacterIndicators = appPreference.candidate_character_type_indicators_preference,
                showCharacterTypeLabels = appPreference.candidate_character_type_labels_preference,
                showDictionaryCandidateLabels =
                    appPreference.show_dictionary_candidate_labels_preference,
                suppressHentaiganaCandidates =
                    appPreference.suppress_hentaigana_candidates_preference,
                zeroQuerySuggestionPreference = appPreference.zero_query_suggestion_preference,
                zeroQueryDisplayAsNormalCandidate =
                    appPreference.zero_query_display_as_normal_candidate_preference,
                zeroQueryToggleEnabled = appPreference.zero_query_toggle_visibility_preference,
                zeroQueryIncludeParticlesAndPunctuation =
                    appPreference.zero_query_include_particles_and_punctuation_preference,
                hankakuPreference = appPreference.space_hankaku_preference ?: false,
                customDirectModeSpaceHankakuPreference =
                    appPreference.custom_direct_mode_space_hankaku_preference ?: true,
                isLiveConversionEnable = appPreference.live_conversion_preference ?: false,
                liveConversionStartLength =
                    appPreference.live_conversion_start_length_preference ?: 1,
                liveConversionCandidateYomiTextSize = appPreference.live_conversion_candidate_yomi_size,
                liveConversionCandidateYomiMode = appPreference.live_conversion_candidate_yomi_mode,
                showLiveConversionCandidateYomi =
                    appPreference.live_conversion_candidate_yomi_preference ?: false,
                nBest = appPreference.n_best_preference ?: 4,
                conversionBeamWidth = appPreference.conversion_beam_width_preference,
                conversionBackend = if (
                    appPreference.incremental_conversion_session_preference ||
                    appPreference.live_conversion_preference == true
                ) {
                    ConversionBackend.INCREMENTAL_SESSION
                } else {
                    ConversionBackend.LEGACY
                },
                predictionConfig = PredictionConfig(
                    japanesePredictionEnabled =
                        appPreference.japanese_prediction_enable_preference,
                    englishPredictionEnabled =
                        appPreference.english_prediction_enable_preference,
                    systemDictionaryEnabled =
                        appPreference.system_dictionary_prediction_enable_preference,
                    minimumInputLength =
                        appPreference.prediction_minimum_input_length_preference,
                    systemCandidateLimit =
                        appPreference.system_prediction_candidate_limit_preference,
                    lookaheadCharacterCount =
                        appPreference.prediction_lookahead_character_count_preference,
                    aggressiveness = PredictionAggressiveness.fromPreference(
                        appPreference.prediction_aggressiveness_preference,
                    ),
                    systemUserDictionaryEnabled =
                        appPreference.system_user_dictionary_prediction_enable_preference,
                    readingCorrectionEnabled =
                        appPreference.reading_correction_prediction_enable_preference,
                    proverbEnabled = appPreference.proverb_prediction_enable_preference,
                    externalMozcEnabled =
                        appPreference.external_mozc_prediction_enable_preference,
                    symbolEmojiEnabled =
                        appPreference.symbol_emoji_prediction_enable_preference,
                    showSymbolCandidates =
                        appPreference.symbol_candidate_enable_preference,
                    showEmojiCandidates =
                        appPreference.emoji_candidate_enable_preference,
                    showEmoticonCandidates =
                        appPreference.emoticon_candidate_enable_preference,
                ),
                flickSensitivityPreferenceValue = appPreference.flick_sensitivity_preference ?: 100,
                flickThresholdShapePreferenceValue =
                    appPreference.flick_threshold_shape_preference,
                flickGestureProfile = appPreference.flickGestureProfile,
                qwertyFlickSettings = appPreference.qwertyFlickSettings,
                tfbiDiagonalRecognitionModePreferenceValue =
                    appPreference.tfbi_diagonal_recognition_mode_preference.preferenceValue,
                tfbiFlickRotationPreferenceValue =
                    appPreference.sumire_flick_rotation_preference.preferenceValue,
                sumireModeKeyHighlight = appPreference.sumire_mode_key_highlight_preference,
                longPressTimeoutPreferenceValue =
                    appPreference.long_press_timeout_preference ?: 300,
                qwertyShowIMEButtonPreference = appPreference.qwerty_show_ime_button ?: true,
                qwertyShowEmojiButtonPreference = appPreference.qwerty_show_emoji_button ?: false,
                tenkeyShowIMEButtonPreference =
                    appPreference.tenkey_show_language_button_preference,
                qwertyShowCursorButtonsPreference = appPreference.qwerty_show_cursor_buttons
                    ?: false,
                qwertyShowNumberButtonsPreference = appPreference.qwerty_show_number_buttons
                    ?: false,
                qwertyShowSwitchRomajiEnglishPreference =
                    appPreference.qwerty_show_switch_romaji_english_button ?: true,
                qwertyEnglishDirectInputPreference =
                    appPreference.qwerty_english_direct_input_preference,
                qwertyEnglishJapaneseKeyLabelsPreference =
                    appPreference.qwerty_english_japanese_key_labels_preference,
                qwertyGlideInputPreference = appPreference.qwerty_glide_input_preference,
                qwertyRomajiGlideInputPreference = appPreference.qwerty_romaji_glide_input_preference,
                qwertyRomajiGlideDeleteByWordPreference =
                    appPreference.qwerty_romaji_glide_delete_by_word_preference,
                qwertyGlideTrailFadeMsPreference = appPreference.qwerty_glide_trail_fade_ms_preference,
                qwertyGlideTrailWidthDpPreference =
                    appPreference.qwerty_glide_trail_width_tenths_dp_preference / 10f,
                qwertyGlideCommitPreviousCandidateOnNewGlidePreference =
                    appPreference.qwerty_glide_commit_previous_candidate_on_new_glide_preference,
                qwertyGlideInsertSpaceAfterCommittingPreviousCandidatePreference =
                    appPreference.qwerty_glide_insert_space_after_committing_previous_candidate_preference,
                qwertyEnglishAutoSpaceAfterCommitPreference =
                    appPreference.qwerty_english_auto_space_after_commit_preference,
                qwertyEnglishDeleteByWordPreference =
                    appPreference.qwerty_english_delete_by_word_preference,
                qwertyShowPopupWindowPreference = appPreference.qwerty_show_popup_window ?: true,
                tenkeySpaceFlickPreference = appPreference.tenkey_space_flick_preference,
                qwertyRomajiSpaceFlickPreference = appPreference.qwerty_romaji_space_flick_preference,
                qwertyEnglishSpaceFlickPreference = appPreference.qwerty_english_space_flick_preference,
                qwertyEnableFlickUpPreference =
                    appPreference.qwerty_enable_flick_up_preference ?: false,
                qwertyEnableFlickDownPreference =
                    appPreference.qwerty_enable_flick_down_preference ?: false,
                qwertyNumberKeyFlickUpChars = appPreference.getQwertyNumberKeyFlickUpChars(),
                qwertyNumberKeyFlickDownChars = appPreference.getQwertyNumberKeyFlickDownChars(),
                qwertyEnableZenkakuSpacePreference =
                    appPreference.qwerty_enable_zenkaku_space_preference ?: false,
                qwertyRomajiHankakuNumberPreference =
                    appPreference.qwerty_romaji_hankaku_number_preference ?: false,
                qwertyRomajiHankakuSymbolPreference =
                    appPreference.qwerty_romaji_hankaku_symbol_preference ?: false,
                qwertyShowKutoutenButtonsPreference =
                    appPreference.qwerty_show_kutouten_buttons ?: false,
                showCandidateInPasswordPreference = appPreference.show_candidates_password ?: true,
                inlineSuggestionEnabled = appPreference.inline_suggestion_enabled_preference,
                qwertyShowKeymapSymbolsPreference =
                    appPreference.qwerty_show_keymap_symbols ?: false,
                qwertyRomajiShiftConversionPreference =
                    appPreference.qwerty_romaji_shift_conversion_preference,
                isNgWordEnable = appPreference.ng_word_preference ?: true,
                deleteKeyHighLight = appPreference.deleteTapSelectsPreviousCandidate,
                customDirectInputReplaceComposingPreference =
                    appPreference.custom_direct_input_replace_composing_preference,
                customKeyboardSuggestionPreference =
                    appPreference.custom_keyboard_suggestion_preference ?: true,
                userDictionaryPrefixMatchNumber =
                    appPreference.user_dictionary_prefix_match_number_preference ?: 2,
                isVibration = appPreference.vibration_preference ?: true,
                vibrationTimingStr = appPreference.vibration_timing_preference ?: "both",
                isKeySoundEnabled = appPreference.key_sound_preference ?: false,
                keySoundVolumePercent = appPreference.key_sound_volume_percent_preference ?: 0,
                sumireInputKeyType =
                    appPreference.sumire_input_selection_preference ?: "flick-default",
                sumireInputKeyLayoutType = appPreference.sumire_input_method,
                sumireInputStyle = appPreference.sumire_keyboard_style,
                candidateColumns = appPreference.candidate_column_preference,
                candidateColumnsLandscape = appPreference.candidate_column_landscape_preference,
                candidateTabVisibility = appPreference.candidate_tab_preference,
                stabilizeCandidateStripHeightPreference =
                    appPreference.stabilize_candidate_strip_height_preference,
                candidateFullscreenButtonVisibility =
                    appPreference.candidate_fullscreen_button_visibility_preference,
                symbolKeyboardFirstItem = appPreference.symbol_mode_preference,
                defaultEmojiSkinTone = appPreference.default_emoji_skin_tone_preference,
                isCustomKeyboardTwoWordsOutputEnable =
                    appPreference.custom_keyboard_two_words_output ?: true,
                tenkeyQWERTYSwitchNumber =
                    appPreference.tenkey_qwerty_switch_number_layout ?: false,
                independentMultiTouchEnabled = appPreference.independent_multi_touch_preference,
                tenkeyUseThreeStateKeyboard =
                    appPreference.tenkey_use_three_state_keyboard_preference,
                tenkeyNumberSymbolKeyGapDp =
                    appPreference.tenkey_number_symbol_key_gap_preference,
                tenkeySwitchNumberToQwertyNumberPreference =
                    appPreference.tenkey_switch_number_to_qwerty_number_preference,
                tenkeyRestoreInputModeOnRestart =
                    appPreference.tenkey_restore_input_mode_on_restart_preference,
                sumireRestoreInputModeOnRestart =
                    appPreference.sumire_restore_input_mode_on_restart_preference,
                tenkeyRestoreInputModeOnlyWithinTime =
                    appPreference.tenkey_restore_input_mode_only_within_time_preference,
                tenkeyRestoreInputModeTimeoutMinutes =
                    appPreference.tenkey_restore_input_mode_timeout_minutes_preference,
                tenkeyLastInputModeSavedAtEpochMillis =
                    appPreference.tenkey_last_input_mode_saved_at_epoch_millis_preference,
                sumireRestoreInputModeOnlyWithinTime =
                    appPreference.sumire_restore_input_mode_only_within_time_preference,
                sumireRestoreInputModeTimeoutMinutes =
                    appPreference.sumire_restore_input_mode_timeout_minutes_preference,
                sumireLastInputModeSavedAtEpochMillis =
                    appPreference.sumire_last_input_mode_saved_at_epoch_millis_preference,
                tenkeyLastInputModePreference =
                    appPreference.tenkey_last_input_mode_preference,
                tenkeyLastInputModePresentationPreference =
                    appPreference.tenkey_last_input_mode_presentation_preference,
                tenkeyLastQwertyNumberReturnTargetPreference =
                    appPreference.tenkey_last_qwerty_number_return_target_preference,
                sumireLastInputModePreference =
                    appPreference.sumire_last_input_mode_preference,
                sumireLastInputModePresentationPreference =
                    appPreference.sumire_last_input_mode_presentation_preference,
                tabletTenkeyQwertySwitchEnglish =
                    appPreference.tablet_tenkey_qwerty_switch_english_layout,
                tenkeyJapaneseKeymapGuide =
                    appPreference.tenkey_keymap_guide_layout ?: false,
                tenkeyEnglishKeymapGuide = appPreference.tenkey_keymap_guide_english,
                tenkeyNumberKeymapGuide = appPreference.tenkey_keymap_guide_number,
                sumireJapaneseKeymapGuide = appPreference.sumire_keymap_guide_japanese,
                sumireEnglishKeymapGuide = appPreference.sumire_keymap_guide_english,
                sumireNumberKeymapGuide = appPreference.sumire_keymap_guide_number,
                tenkeyEnglishShiftModePreference =
                    appPreference.tenkey_english_shift_mode_preference,
                sumireEnglishShiftModePreference =
                    appPreference.sumire_english_shift_mode_preference,
                customKeymapGuide = appPreference.flick_keymap_guide_layout ?: false,
                flickGuideTextSizeSp = appPreference.flick_guide_text_size_sp_preference ?: 9,
                flickGuideMaxCharacters =
                    appPreference.flick_guide_max_characters_preference ?: 1,
                isKeyboardFloatingMode = appPreference.is_floating_mode ?: false,
                isKeyboardRounded = appPreference.keyboard_corner_round_preference,
                keyboardCornerRadiusDp =
                    appPreference.keyboard_corner_radius_dp_preference.coerceIn(0, 64),
                keyboardCornerTopLeft = appPreference.keyboard_corner_top_left_preference,
                keyboardCornerTopRight = appPreference.keyboard_corner_top_right_preference,
                keyboardCornerBottomLeft = appPreference.keyboard_corner_bottom_left_preference,
                keyboardCornerBottomRight = appPreference.keyboard_corner_bottom_right_preference,
                bunsetsuSeparation = appPreference.bunsetsu_separation_preference,
                bunsetsuCursorMove = appPreference.bunsetsu_cursor_move_preference,
                conversionCursorResizeRange =
                    appPreference.conversion_cursor_resize_range_preference,
                keepComposingTextOnConversion =
                    appPreference.conversion_keep_composing_text_preference,
                bunsetsuEditBarConfig = BunsetsuEditBarConfig.from(appPreference),
                committedPreeditConfig = CommittedPreeditConfig(
                    enabled = appPreference.committed_preedit_input_preference,
                    enterBehavior = CommittedPreeditEnterBehavior.fromPreferenceValue(
                        appPreference.committed_preedit_enter_behavior,
                    ),
                    holdOnDelete = appPreference.committed_preedit_hold_on_delete_preference,
                ),
                reconversionEnabled = appPreference.reconversion_preference,
                conversionKeySwipePreference =
                    appPreference.conversion_key_swipe_cursor_move_preference,
                physicalKeyboardInputMode = appPreference.physical_keyboard_input_mode_preference,
                physicalKeyboardModelessPreference = appPreference.physical_keyboard_modeless_preference,
                qwertyModelessCanonicalCasingPreference = appPreference.qwerty_modeless_canonical_casing_preference,
                qwertyModelessTop2CandidatesPreference = appPreference.qwerty_modeless_top2_candidates_preference,
                qwertyModelessSpaceBehaviorPreference = appPreference.qwerty_modeless_space_behavior_preference,
                switchQWERTYPassword = appPreference.switch_qwerty_password ?: false,
                landscapeForceQwertyPreference =
                    appPreference.landscape_force_qwerty_preference,
                landscapeForceQwertyRomajiPreference =
                    appPreference.landscape_force_qwerty_romaji_preference,
                shortcutTollbarVisibility =
                    appPreference.shortcut_toolbar_visibility_preference,
                shortcutToolbarIntegratedInSuggestion =
                    appPreference.shortcut_toolbar_integrated_in_suggestion_preference,
                shortcutToolbarIntegratedPanel =
                    appPreference.shortcut_toolbar_integrated_panel_preference,
                shortcutPanelAutoReturn =
                    appPreference.shortcut_panel_auto_return_preference,
                shortcutToolbarHeightDp =
                    appPreference.shortcut_toolbar_height_dp_preference,
                shortcutToolbarIconSizeDp =
                    appPreference.shortcut_toolbar_icon_size_dp_preference,
                isDeleteLeftFlickPreference = appPreference.delete_key_left_flick_preference,
                isDeleteUpFlickPreference = appPreference.delete_key_up_flick_preference,
                isDeleteDownFlickPreference = appPreference.delete_key_down_flick_preference,
                isDeleteLongPressScrubberPreference = appPreference.delete_key_long_press_scrubber_preference,
                autoCloseOpeningBracketPreference = appPreference.auto_close_opening_bracket_preference,
                zenzDebounceTimePreference =
                    appPreference.zenz_debounce_time_preference ?: 300,
                zenzMaximumLetterSizePreference =
                    appPreference.zenz_maximum_letter_size_preference ?: 32,
                zenzMaximumContextSizePreference =
                    appPreference.zenz_maximum_context_size_preference ?: 512,
                zenzMaximumThreadSizePreference =
                    appPreference.zenz_maximum_thread_size_preference ?: 4,
                clipboardPreviewVisibility = appPreference.clipboard_preview_preference,
                clipboardPreviewTapToDelete = appPreference.clipboard_preview_tap_delete_preference,
                tenkeyHeightPreferenceValue = appPreference.keyboard_height ?: 280,
                tenkeyWidthPreferenceValue = appPreference.keyboard_width ?: 100,
                qwertyHeightPreferenceValue = appPreference.qwerty_keyboard_height ?: 280,
                qwertyWidthPreferenceValue = appPreference.qwerty_keyboard_width ?: 100,
                candidateViewHeightPreferenceValue = appPreference.candidate_view_height_dp ?: 60,
                candidateViewHeightEmptyPreferenceValue =
                    appPreference.candidate_view_empty_height_dp ?: 60,
                tenkeyPositionPreferenceValue = appPreference.keyboard_position ?: true,
                tenkeyBottomMarginPreferenceValue =
                    appPreference.keyboard_vertical_margin_bottom ?: 0,
                qwertyPositionPreferenceValue =
                    appPreference.qwerty_keyboard_position ?: true,
                qwertyBottomMarginPreferenceValue =
                    appPreference.qwerty_keyboard_vertical_margin_bottom ?: 0,
                tenkeyStartMarginPreferenceValue =
                    appPreference.keyboard_margin_start_dp ?: 0,
                tenkeyEndMarginPreferenceValue = appPreference.keyboard_margin_end_dp ?: 0,
                qwertyStartMarginPreferenceValue =
                    appPreference.qwerty_keyboard_margin_start_dp ?: 0,
                qwertyEndMarginPreferenceValue =
                    appPreference.qwerty_keyboard_margin_end_dp ?: 0,
                tenkeyLandscapeStartMarginPreferenceValue =
                    appPreference.keyboard_margin_start_dp_landscape ?: 0,
                tenkeyLandscapeEndMarginPreferenceValue =
                    appPreference.keyboard_margin_end_dp_landscape ?: 0,
                qwertyLandscapeStartMarginPreferenceValue =
                    appPreference.qwerty_keyboard_margin_start_dp_landscape ?: 0,
                qwertyLandscapeEndMarginPreferenceValue =
                    appPreference.qwerty_keyboard_margin_end_dp_landscape ?: 0,
                enableShowLastShownKeyboardInRestart =
                    appPreference.save_last_used_keyboard_enable_preference,
                lastSavedKeyboardPosition =
                    appPreference.save_last_used_keyboard_position_preference,
                tenkeyHeightLandscapePreferenceValue =
                    appPreference.keyboard_height_landscape ?: 280,
                tenkeyWidthLandscapePreferenceValue =
                    appPreference.keyboard_width_landscape ?: 100,
                qwertyHeightLandscapePreferenceValue =
                    appPreference.qwerty_keyboard_height_landscape ?: 280,
                qwertyWidthLandscapePreferenceValue =
                    appPreference.qwerty_keyboard_width_landscape ?: 100,
                candidateViewLandscapeHeightPreferenceValue =
                    appPreference.candidate_view_height_dp_landscape ?: 60,
                candidateViewLandscapeHeightEmptyPreferenceValue =
                    appPreference.candidate_view_empty_height_dp_landscape ?: 60,
                tenkeyLandscapePositionPreferenceValue =
                    appPreference.keyboard_position_landscape ?: true,
                tenkeyLandscapeBottomMarginPreferenceValue =
                    appPreference.keyboard_vertical_margin_bottom_landscape ?: 0,
                qwertyLandscapePositionPreferenceValue =
                    appPreference.qwerty_keyboard_position_landscape ?: true,
                qwertyLandscapeBottomMarginPreferenceValue =
                    appPreference.qwerty_keyboard_vertical_margin_bottom_landscape ?: 0,
                zenzEnableStatePreference =
                    AppVariantConfig.hasZenz &&
                        appPreference.enable_zenz_preference &&
                        !(com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider.isSupported &&
                            appPreference.enable_joint_ime_reranker_preference),
                zenzProfilePreference = appPreference.zenz_profile_preference,
                zenzEnableLongPressConversionPreference =
                    (AppVariantConfig.hasZenz ||
                        com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider.isSupported) &&
                        appPreference.enable_zenz_long_press_preference,
                zenzRerankPreference =
                    AppVariantConfig.hasZenz &&
                        appPreference.enable_zenz_rerank_preference &&
                        !(com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider.isSupported &&
                            appPreference.enable_joint_ime_reranker_preference),
                zenzaiDraftPreference = AppVariantConfig.hasZenz && appPreference.enable_zenzai_preference,
                qwertyKeyVerticalMargin = appPreference.qwerty_key_vertical_margin ?: 5.0f,
                qwertyKeyHorizontalGap = appPreference.qwerty_key_horizontal_gap ?: 2.0f,
                qwertyKeyIndentLarge = appPreference.qwerty_key_indent_large ?: 23.0f,
                qwertyKeyIndentSmall = appPreference.qwerty_key_indent_small ?: 9.0f,
                qwertyKeySideMargin = appPreference.qwerty_key_side_margin ?: 4.0f,
                qwertyKeyTextSize = appPreference.qwerty_key_text_size ?: 18.0f,
                qwertySymbolKeymapTextSize =
                    appPreference.qwerty_symbol_keymap_text_size ?: 9.0f,
                qwertySpecialKeyTextSize = appPreference.qwerty_special_key_text_size ?: 12.0f,
                qwertySpecialKeyIconSize = appPreference.qwerty_special_key_icon_size ?: 18.0f,
                keyboardSkin = appPreference.keyboardSkin,
                appearance = ImeKeyboardAppearance(
                    candidateIndicatorStyles = appPreference.candidateIndicatorStyles,
                    keyboardThemeMode = appPreference.theme_mode,
                    customThemeBgColor = appPreference.custom_theme_bg_color,
                    customThemeKeyColor = appPreference.custom_theme_key_color,
                    customThemeSpecialKeyColor = appPreference.custom_theme_special_key_color,
                    customThemeKeyTextColor = appPreference.custom_theme_key_text_color,
                    customThemeSpecialKeyTextColor = appPreference.custom_theme_special_key_text_color,
                    customThemeCandidateTextColor = appPreference.getCustomThemeCandidateTextColor(
                        appPreference.custom_theme_key_text_color
                    ),
                    customThemeCandidateItemBgColor = appPreference.getCustomThemeCandidateItemBgColor(
                        AppPreference.DEFAULT_CUSTOM_THEME_CANDIDATE_ITEM_BG_COLOR
                    ),
                    customThemeCandidateItemPressedBgColor =
                        appPreference.getCustomThemeCandidateItemPressedBgColor(
                            customThemeCandidateItemPressedBgColorDefault
                        ),
                    customThemeCandidateEmptyPopupBgColor =
                        appPreference.getCustomThemeCandidateEmptyPopupBgColor(
                            appPreference.custom_theme_special_key_color
                        ),
                    customThemeCandidateEmptyPopupTextColor =
                        appPreference.getCustomThemeCandidateEmptyPopupTextColor(
                            appPreference.custom_theme_special_key_text_color
                        ),
                    customThemeShortcutIconColor = appPreference.getCustomThemeShortcutIconColor(
                        appPreference.custom_theme_special_key_text_color
                    ),
                    customThemeQwertySymbolKeymapTextColor =
                        appPreference.getCustomThemeQwertySymbolKeymapTextColor(
                            appPreference.custom_theme_key_text_color
                        ),
                    liquidGlassThemePreference = appPreference.liquid_glass_preference,
                    liquidGlassKeyBlurRadiousPreference = appPreference.liquid_glass_key_alpha,
                    keyboardTouchEffectTypePreference =
                        appPreference.keyboard_touch_effect_type_preference,
                    keyboardTouchEffectQualityPreference =
                        appPreference.keyboard_touch_effect_quality_preference,
                    suminagashiInkEffectPreference = appPreference.suminagashi_ink_effect_preference,
                    suminagashiInkColorModePreference =
                        appPreference.keyboard_touch_effect_color_mode_preference,
                    suminagashiInkColorPreference = appPreference.keyboard_touch_effect_color_preference,
                    keyboardTouchEffectColorModePreference =
                        appPreference.keyboard_touch_effect_color_mode_preference,
                    keyboardTouchEffectColorPreference = appPreference.keyboard_touch_effect_color_preference,
                    keyboardTouchEffectPalettePreference =
                        appPreference.keyboard_touch_effect_palette_preference,
                    liquidInkDensityPreference =
                        appPreference.keyboard_touch_effect_liquid_ink_density_preference,
                    auroraInkDensityPreference =
                        appPreference.keyboard_touch_effect_aurora_ink_density_preference,
                    cinematicWaveColorModePreference =
                        appPreference.keyboard_touch_effect_cinematic_wave_color_mode_preference,
                    cinematicWavePrimaryColorPreference =
                        appPreference.keyboard_touch_effect_cinematic_wave_primary_color_preference,
                    cinematicWaveSecondaryColorPreference =
                        appPreference.keyboard_touch_effect_cinematic_wave_secondary_color_preference,
                    cinematicWaveSecondaryColorAutoPreference =
                        appPreference
                            .keyboard_touch_effect_cinematic_wave_secondary_color_auto_preference,
                    cinematicWaveTypePreference =
                        appPreference.keyboard_touch_effect_cinematic_wave_type_preference,
                    cinematicWaveOpacityPercentPreference =
                        appPreference.keyboard_touch_effect_cinematic_wave_opacity_percent_preference,
                    cinematicWaveIntensityPercentPreference =
                        appPreference.keyboard_touch_effect_cinematic_wave_intensity_percent_preference,
                    cinematicWaveMotionPreference =
                        appPreference.keyboard_touch_effect_cinematic_wave_motion_preference,
                    cinematicWaveTouchResponsePreference =
                        appPreference.keyboard_touch_effect_cinematic_wave_touch_response_preference,
                    cinematicWaveQualityPreference =
                        appPreference.keyboard_touch_effect_cinematic_wave_quality_preference,
                    customKeyBorderEnablePreference = appPreference.custom_theme_border_enable,
                    customKeyBorderEnableColor = appPreference.custom_theme_border_color,
                    customComposingTextPreference = appPreference.custom_theme_input_color_enable,
                    inputCompositionBackgroundColor = appPreference.custom_theme_pre_edit_bg_color,
                    inputCompositionTextColor = appPreference.custom_theme_pre_edit_text_color,
                    inputConversionBackgroundColor = appPreference.custom_theme_post_edit_bg_color,
                    inputConversionTextColor = appPreference.custom_theme_post_edit_text_color,
                ),
                sumireEnglishQwertyPreference =
                    appPreference.sumire_english_qwerty_preference,
                conversionCandidatesRomajiEnablePreference =
                    appPreference.conversion_candidates_romaji_enable_preference,
                enableZenzRightContextPreference =
                    AppVariantConfig.hasZenz && appPreference.enable_zenz_right_context_preference,
                learnFirstCandidateDictionaryPreference =
                    appPreference.learn_first_candidate_dictionary_preference,
                learningEligibilityPolicy = appPreference.learningEligibilityPolicy,
                enablePredictionSearchLearnDictionaryPreference =
                    appPreference.enable_prediction_search_learn_dictionary_preference,
                learnPredictionPreference = appPreference.learn_prediction_preference,
                userDictionaryPredictionCandidateLimit =
                    appPreference.user_dictionary_prediction_candidate_limit_preference,
                learnDictionaryPredictionCandidateLimit =
                    appPreference.learn_dictionary_prediction_candidate_limit_preference,
                circularFlickWindowScale = appPreference.circular_flickWindow_scale,
                circularFlickDirectionCount = appPreference.circularFlickDirectionCount,
                customKeyBorderWidth = appPreference.custom_theme_border_width,
                qwertySwitchNumberKeyWithoutNumberPreference =
                    appPreference.qwerty_switch_number_key_without_number_preference,
                customRomajiZenkakuConversionEnablePreference =
                    appPreference.custom_romaji_zenkaku_conversion_enable_preference,
                omissionSearchOffsetScorePreference =
                    appPreference.omission_search_offset_score_preference,
                enableTypoCorrectionJapaneseFlickKeyboardOffsetScorePreference =
                    appPreference.enable_typo_correction_japanese_flick_keyboard_offset_score_preference,
                enableTypoCorrectionJapaneseFlickKeyboardPreference =
                    appPreference.enable_typo_correction_japanese_flick_keyboard_preference,
                enableTypoCorrectionQwertyEnglishKeyboardPreference =
                    appPreference.enable_typo_correction_qwerty_english_keyboard_preference,
                enableGemmaTranslationPreference =
                    AppVariantConfig.hasGemma && appPreference.enable_gemma_translation_preference,
                utilityCandidateConfig = appPreference.utility_candidate_config,
                dateCandidateConfig = appPreference.date_candidate_config,
                calendarDateFormatConfig = appPreference.calendar_date_format_config,
                voiceInputSettings = appPreference.voice_input_settings,
            )
        }
    }
}

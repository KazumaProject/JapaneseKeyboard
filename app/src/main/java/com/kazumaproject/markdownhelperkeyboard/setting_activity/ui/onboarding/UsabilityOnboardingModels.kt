package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.onboarding

import android.os.Bundle
import androidx.annotation.StringRes
import com.kazumaproject.core.domain.flick.FlickGestureProfile
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType

internal enum class OnboardingStep(
    @get:StringRes val shortTitleRes: Int,
    @get:StringRes val titleRes: Int,
    @get:StringRes val subtitleRes: Int,
) {
    PRESET(
        shortTitleRes = R.string.onboarding_step_preset_short,
        titleRes = R.string.onboarding_step_preset_title,
        subtitleRes = R.string.onboarding_step_preset_subtitle,
    ),
    KEYBOARDS(
        shortTitleRes = R.string.onboarding_step_keyboards_short,
        titleRes = R.string.onboarding_step_keyboards_title,
        subtitleRes = R.string.onboarding_step_keyboards_subtitle,
    ),
    INPUT_FEEL(
        shortTitleRes = R.string.onboarding_step_input_short,
        titleRes = R.string.onboarding_step_input_title,
        subtitleRes = R.string.onboarding_step_input_subtitle,
    ),
    CONVERSION(
        shortTitleRes = R.string.onboarding_step_conversion_short,
        titleRes = R.string.onboarding_step_conversion_title,
        subtitleRes = R.string.onboarding_step_conversion_subtitle,
    ),
    CANDIDATE_BAR(
        shortTitleRes = R.string.onboarding_step_candidate_short,
        titleRes = R.string.onboarding_step_candidate_title,
        subtitleRes = R.string.onboarding_step_candidate_subtitle,
    ),
    DICTIONARIES(
        shortTitleRes = R.string.onboarding_step_dictionaries_short,
        titleRes = R.string.onboarding_step_dictionaries_title,
        subtitleRes = R.string.onboarding_step_dictionaries_subtitle,
    ),
    FINISH_AND_TRY(
        shortTitleRes = R.string.onboarding_step_finish_short,
        titleRes = R.string.onboarding_step_finish_title,
        subtitleRes = R.string.onboarding_step_finish_subtitle,
    ),
    COMPLETE(
        shortTitleRes = R.string.onboarding_step_complete_short,
        titleRes = R.string.onboarding_step_complete_title,
        subtitleRes = R.string.onboarding_step_complete_subtitle,
    );

    companion object {
        val configurableCount: Int = entries.size - 1
    }
}

internal enum class OnboardingPresetId(
    @get:StringRes val titleRes: Int,
    @get:StringRes val tagRes: Int,
    @get:StringRes val descriptionRes: Int,
    val highlightResIds: List<Int>,
) {
    STANDARD(
        titleRes = R.string.onboarding_preset_standard_title,
        tagRes = R.string.onboarding_preset_standard_tag,
        descriptionRes = R.string.onboarding_preset_standard_desc,
        highlightResIds = listOf(
            R.string.onboarding_highlight_tenkey_qwerty,
            R.string.onboarding_highlight_flick_toggle,
            R.string.onboarding_highlight_candidate_1col,
            R.string.onboarding_highlight_vibe_on,
        ),
    ),
    TOOLBAR_MULTIFUNCTION(
        titleRes = R.string.onboarding_preset_toolbar_title,
        tagRes = R.string.onboarding_preset_toolbar_tag,
        descriptionRes = R.string.onboarding_preset_toolbar_desc,
        highlightResIds = listOf(
            R.string.onboarding_highlight_toolbar_integrated,
            R.string.onboarding_highlight_english_qwerty,
            R.string.onboarding_highlight_space_cursor,
            R.string.onboarding_highlight_candidate_1col,
        ),
    ),
    SIMPLE_FLICK(
        titleRes = R.string.onboarding_preset_simple_flick_title,
        tagRes = R.string.onboarding_preset_simple_flick_tag,
        descriptionRes = R.string.onboarding_preset_simple_flick_desc,
        highlightResIds = listOf(
            R.string.onboarding_highlight_flick_only,
            R.string.onboarding_highlight_clean_keys,
            R.string.onboarding_highlight_no_toolbar,
            R.string.onboarding_highlight_quiet_mode,
        ),
    ),
    LIVE_FAST(
        titleRes = R.string.onboarding_preset_live_fast_title,
        tagRes = R.string.onboarding_preset_live_fast_tag,
        descriptionRes = R.string.onboarding_preset_live_fast_desc,
        highlightResIds = listOf(
            R.string.onboarding_highlight_live_conversion,
            R.string.onboarding_highlight_flick_only,
            R.string.onboarding_highlight_candidate_2col,
            R.string.onboarding_highlight_zero_query,
        ),
    ),
    CUSTOM(
        titleRes = R.string.onboarding_preset_custom_title,
        tagRes = R.string.onboarding_preset_custom_tag,
        descriptionRes = R.string.onboarding_preset_custom_desc,
        highlightResIds = emptyList(),
    );

    companion object {
        val selectable: List<OnboardingPresetId> = listOf(
            STANDARD,
            TOOLBAR_MULTIFUNCTION,
            SIMPLE_FLICK,
            LIVE_FAST,
        )
    }
}

internal enum class OnboardingFlickSensitivity(
    val preferenceValue: Int,
    @get:StringRes val labelRes: Int,
) {
    LIGHT(70, R.string.onboarding_flick_sensitivity_light),
    NORMAL(100, R.string.onboarding_flick_sensitivity_normal),
    HEAVY(135, R.string.onboarding_flick_sensitivity_heavy);

    companion object {
        fun fromPreferenceValue(value: Int): OnboardingFlickSensitivity = when {
            value <= 85 -> LIGHT
            value >= 120 -> HEAVY
            else -> NORMAL
        }
    }
}

internal enum class OnboardingHeightPreset(
    val heightDp: Int,
    @get:StringRes val labelRes: Int,
) {
    COMPACT(190, R.string.onboarding_height_compact),
    NORMAL(220, R.string.onboarding_height_normal),
    TALL(255, R.string.onboarding_height_tall);

    companion object {
        fun fromHeightDp(heightDp: Int): OnboardingHeightPreset = when {
            heightDp <= 205 -> COMPACT
            heightDp >= 238 -> TALL
            else -> NORMAL
        }
    }
}

internal enum class OnboardingSkinChoice(
    val skinId: KeyboardSkinId,
    @get:StringRes val labelRes: Int,
    val previewBgColor: Int,
    val previewKeyColor: Int,
    val previewAccentColor: Int,
) {
    DEFAULT(
        skinId = KeyboardSkinId.DEFAULT,
        labelRes = R.string.onboarding_skin_default,
        previewBgColor = 0xFFE5E7EB.toInt(),
        previewKeyColor = 0xFFFFFFFF.toInt(),
        previewAccentColor = 0xFF6366F1.toInt(),
    ),
    SIMPLE_LIGHT(
        skinId = KeyboardSkinId.CUPERTINO_LIGHT,
        labelRes = R.string.onboarding_skin_simple_light,
        previewBgColor = 0xFFD1D5DB.toInt(),
        previewKeyColor = 0xFFFFFFFF.toInt(),
        previewAccentColor = 0xFF2563EB.toInt(),
    ),
    SIMPLE_DARK(
        skinId = KeyboardSkinId.CUPERTINO_DARK,
        labelRes = R.string.onboarding_skin_simple_dark,
        previewBgColor = 0xFF1C1C1E.toInt(),
        previewKeyColor = 0xFF48484A.toInt(),
        previewAccentColor = 0xFF3B82F6.toInt(),
    ),
    CLASSIC(
        skinId = KeyboardSkinId.CUPERTINO_CLASSIC,
        labelRes = R.string.onboarding_skin_classic,
        previewBgColor = 0xFFC6D0DF.toInt(),
        previewKeyColor = 0xFFF8FAFC.toInt(),
        previewAccentColor = 0xFF3B82F6.toInt(),
    ),
    SUMIRE_BLOOM(
        skinId = KeyboardSkinId.SUMIRE_BLOOM,
        labelRes = R.string.onboarding_skin_sumire_bloom,
        previewBgColor = 0xFFF3ECFA.toInt(),
        previewKeyColor = 0xFFFFFFFF.toInt(),
        previewAccentColor = 0xFF7C3AED.toInt(),
    ),
    INDIGO_INK(
        skinId = KeyboardSkinId.INDIGO_INK,
        labelRes = R.string.onboarding_skin_ink_dark,
        previewBgColor = 0xFF171C28.toInt(),
        previewKeyColor = 0xFF232B3D.toInt(),
        previewAccentColor = 0xFF38BDF8.toInt(),
    );

    companion object {
        fun fromSkinId(skinId: KeyboardSkinId): OnboardingSkinChoice? =
            entries.firstOrNull { it.skinId == skinId }
    }
}

internal enum class OnboardingDictionaryPack(
    @get:StringRes val titleRes: Int,
    @get:StringRes val examplesRes: Int,
    val categories: List<DictionaryCategory>,
) {
    PLACES(
        titleRes = R.string.onboarding_dict_places_title,
        examplesRes = R.string.onboarding_dict_places_examples,
        categories = listOf(
            DictionaryCategory.CLASSIFIED_PLACE,
            DictionaryCategory.CLASSIFIED_ADDRESS,
            DictionaryCategory.CLASSIFIED_STATION,
            DictionaryCategory.CLASSIFIED_TRANSPORT_ROUTE,
            DictionaryCategory.CLASSIFIED_FACILITY_COMMERCIAL_SHOPPING,
            DictionaryCategory.CLASSIFIED_FACILITY_COMMERCIAL_RESTAURANT,
            DictionaryCategory.CLASSIFIED_FACILITY_HOSPITALITY_HOTEL,
            DictionaryCategory.CLASSIFIED_FACILITY_HOSPITALITY_HOT_SPRING,
            DictionaryCategory.CLASSIFIED_FACILITY_TRANSPORT_AIRPORT,
            DictionaryCategory.CLASSIFIED_FACILITY_RECREATION_PARK_GARDEN,
            DictionaryCategory.CLASSIFIED_FACILITY_RELIGIOUS_SHRINE,
            DictionaryCategory.CLASSIFIED_FACILITY_RELIGIOUS_TEMPLE,
        ),
    ),
    PEOPLE(
        titleRes = R.string.onboarding_dict_people_title,
        examplesRes = R.string.onboarding_dict_people_examples,
        categories = listOf(
            DictionaryCategory.CLASSIFIED_PERSON_SURNAME_ORIGIN_JAPANESE,
            DictionaryCategory.CLASSIFIED_PERSON_SURNAME_ORIGIN_UNCONFIRMED,
            DictionaryCategory.CLASSIFIED_PERSON_GIVEN_NAME_ORIGIN_JAPANESE,
            DictionaryCategory.CLASSIFIED_PERSON_GIVEN_NAME_ORIGIN_UNCONFIRMED,
            DictionaryCategory.CLASSIFIED_PERSON_PERSONAL_NAME_ORIGIN_JAPANESE,
            DictionaryCategory.CLASSIFIED_PERSON_ACTOR,
            DictionaryCategory.CLASSIFIED_PERSON_MUSICIAN,
            DictionaryCategory.CLASSIFIED_PERSON_SPORTS,
            DictionaryCategory.CLASSIFIED_PERSON_BUSINESS,
        ),
    ),
    ENTAME(
        titleRes = R.string.onboarding_dict_entame_title,
        examplesRes = R.string.onboarding_dict_entame_examples,
        categories = listOf(
            DictionaryCategory.CLASSIFIED_CHARACTER,
            DictionaryCategory.CLASSIFIED_WORK_FRANCHISE,
            DictionaryCategory.CLASSIFIED_WORK_MANGA,
            DictionaryCategory.CLASSIFIED_WORK_ANIME,
            DictionaryCategory.CLASSIFIED_WORK_GAME,
            DictionaryCategory.CLASSIFIED_WORK_FILM,
            DictionaryCategory.CLASSIFIED_WORK_MUSIC,
            DictionaryCategory.CLASSIFIED_PERSON_VOICE_ACTOR,
            DictionaryCategory.CLASSIFIED_PERSON_MANGA_ILLUSTRATION,
            DictionaryCategory.CLASSIFIED_PERSON_FILM_GAME_CREATOR,
        ),
    ),
    NET_TRENDS(
        titleRes = R.string.onboarding_dict_net_title,
        examplesRes = R.string.onboarding_dict_net_examples,
        categories = listOf(
            DictionaryCategory.CLASSIFIED_TERM_GENERAL_INTERNET_SLANG_CULTURE,
            DictionaryCategory.CLASSIFIED_TERM_GENERAL_NEOLOGISMS_TRENDS_YOUTH_LANGUAGE,
            DictionaryCategory.CLASSIFIED_PERSON_ONLINE_CREATOR,
        ),
    ),
    TECH_BUSINESS(
        titleRes = R.string.onboarding_dict_tech_biz_title,
        examplesRes = R.string.onboarding_dict_tech_biz_examples,
        categories = listOf(
            DictionaryCategory.CLASSIFIED_TERM_SPECIALIST_INFORMATION_COMMUNICATIONS,
            DictionaryCategory.CLASSIFIED_TERM_SPECIALIST_ENGINEERING_TECHNOLOGY,
            DictionaryCategory.CLASSIFIED_TERM_SPECIALIST_ECONOMICS_MANAGEMENT,
            DictionaryCategory.CLASSIFIED_TERM_SPECIALIST_LAW_POLITICS,
            DictionaryCategory.CLASSIFIED_ORGANIZATION,
            DictionaryCategory.CLASSIFIED_PRODUCT,
        ),
    ),
    MEDICAL_KAMPO(
        titleRes = R.string.onboarding_dict_medical_title,
        examplesRes = R.string.onboarding_dict_medical_examples,
        categories = listOf(
            DictionaryCategory.CLASSIFIED_MEDICAL,
            DictionaryCategory.CLASSIFIED_KAMPO,
            DictionaryCategory.CLASSIFIED_FACILITY_HEALTHCARE_HOSPITAL,
            DictionaryCategory.CLASSIFIED_FACILITY_HEALTHCARE_CLINIC,
        ),
    );

    companion object {
        val allManagedCategories: Set<DictionaryCategory> =
            entries.flatMap { it.categories }.toSet()
    }
}

// Controls can represent several independent preferences or a range of values.
// A preset replaces all settings. A draft read from the user's settings starts with no edits.
internal enum class OnboardingOption {
    KEYBOARDS, TENKEY_ENGLISH_QWERTY, FLICK_ONLY, TOGGLE_TIME, FLICK_SENSITIVITY,
    FLICK_CUSTOMIZATION,
    KEYMAP_GUIDE, SUMIRE_INPUT_METHOD, QWERTY_GLIDE, QWERTY_NUMBER_ROW,
    SPACE_SWIPE_CURSOR, DELETE_LEFT_FLICK, LIVE_CONVERSION, LIVE_START_LENGTH,
    LIVE_SHOW_YOMI, ZERO_QUERY, SMART_CORRECTION, RERANKER_STYLE, CANDIDATE_COLUMNS,
    CANDIDATE_TABS, SHORTCUT_TOOLBAR, TOOLBAR_INTEGRATED, EMOJI_EMOTICON,
    VIBRATION, KEY_SOUND, HEIGHT, SKIN,
}

internal data class UsabilityOnboardingDraft(
    val selectedPreset: OnboardingPresetId,
    val keyboards: List<KeyboardType>,
    val tenkeyEnglishQwerty: Boolean,
    val flickOnly: Boolean,
    val toggleTimeMs: Int,
    val flickSensitivity: OnboardingFlickSensitivity,
    val flickSensitivityValue: Int? = null,
    val flickThresholdShape: FlickThresholdShape = FlickThresholdShape.Radial,
    val flickGestureProfile: FlickGestureProfile = FlickGestureProfile.DEFAULT,
    val keymapGuide: Boolean,
    val sumireInputMethod: String,
    val qwertyGlide: Boolean,
    val qwertyNumberRow: Boolean,
    val spaceSwipeCursor: Boolean,
    val deleteLeftFlick: Boolean,
    val liveConversion: Boolean,
    val liveStartLength: Int,
    val liveShowYomi: Boolean,
    val zeroQuery: Boolean,
    val smartCorrection: Boolean,
    val rerankerStyle: String,
    val candidateColumns: Int,
    val candidateTabs: Boolean,
    val shortcutToolbar: Boolean,
    val toolbarIntegrated: Boolean,
    val selectedDictionaryPacks: Set<OnboardingDictionaryPack>,
    val candidateEmojiEmoticon: Boolean,
    val vibration: Boolean,
    val keySound: Boolean,
    val heightPreset: OnboardingHeightPreset,
    val skinId: KeyboardSkinId,
    val optionsToApply: Set<OnboardingOption> = OnboardingOption.entries.toSet(),
    val packsToApply: Set<OnboardingDictionaryPack> = OnboardingDictionaryPack.entries.toSet(),
) {
    fun editing(option: OnboardingOption) = copy(optionsToApply = optionsToApply + option)

    fun togglePack(pack: OnboardingDictionaryPack) = copy(
        selectedDictionaryPacks = if (pack in selectedDictionaryPacks) {
            selectedDictionaryPacks - pack
        } else {
            selectedDictionaryPacks + pack
        },
        packsToApply = packsToApply + pack,
    )

    fun primaryKeyboardType(): KeyboardType =
        keyboards.firstOrNull { it != KeyboardType.VOICE } ?: keyboards.firstOrNull() ?: KeyboardType.TENKEY

    fun hasTenkeyFamily(): Boolean =
        keyboards.any { it == KeyboardType.TENKEY || it == KeyboardType.SUMIRE || it == KeyboardType.GOJUON }

    fun hasQwertyFamily(): Boolean =
        keyboards.any { it == KeyboardType.QWERTY || it == KeyboardType.ROMAJI } || tenkeyEnglishQwerty

    fun effectiveFlickSensitivity(): Int =
        (flickSensitivityValue ?: flickSensitivity.preferenceValue).coerceIn(1, 200)

    fun snappedToggleTimeMs(): Int =
        (((toggleTimeMs + TOGGLE_STEP_MS / 2) / TOGGLE_STEP_MS) * TOGGLE_STEP_MS)
            .coerceIn(MIN_TOGGLE_MS, MAX_TOGGLE_MS)

    fun normalized(
        isTablet: Boolean,
        isNightMode: Boolean,
        isRerankerSupported: Boolean = true,
    ): UsabilityOnboardingDraft {
        val safeKeyboards = keyboards.distinct().ifEmpty {
            listOf(if (isTablet) KeyboardType.GOJUON else KeyboardType.TENKEY, KeyboardType.QWERTY)
        }
        val safeToggleMs = toggleTimeMs.coerceIn(MIN_TOGGLE_MS, MAX_TOGGLE_MS)
        val safeLiveStart = liveStartLength.coerceIn(MIN_LIVE_START_LEN, MAX_LIVE_START_LEN)
        val safeCols = candidateColumns.coerceIn(1, 3)
        val safeSumireMethod = when (sumireInputMethod) {
            "toggle", "flick", "switch-mode-effective" -> sumireInputMethod
            else -> "toggle"
        }
        val safeRerankerStyle = when (rerankerStyle) {
            "standard", "formal", "kana" -> rerankerStyle
            else -> "standard"
        }
        val base = copy(
            keyboards = safeKeyboards,
            toggleTimeMs = safeToggleMs,
            liveStartLength = safeLiveStart,
            candidateColumns = safeCols,
            sumireInputMethod = safeSumireMethod,
            rerankerStyle = safeRerankerStyle,
        )
        val matched = OnboardingPresetId.selectable.firstOrNull { id ->
            base.matchesPresetValues(
                other = preset(id, isTablet = isTablet, isNightMode = isNightMode),
                isRerankerSupported = isRerankerSupported,
            )
        } ?: OnboardingPresetId.CUSTOM
        return base.copy(selectedPreset = matched)
    }

    fun matchesPresetValues(
        other: UsabilityOnboardingDraft,
        isRerankerSupported: Boolean = true,
    ): Boolean {
        if (keyboards != other.keyboards) return false
        if (KeyboardType.TENKEY in keyboards && tenkeyEnglishQwerty != other.tenkeyEnglishQwerty) return false
        if (hasTenkeyFamily()) {
            if (flickOnly != other.flickOnly) return false
            if (!flickOnly && toggleTimeMs != other.toggleTimeMs) return false
            if (flickSensitivity != other.flickSensitivity) return false
            if (flickSensitivityValue != null && flickSensitivityValue != other.effectiveFlickSensitivity()) return false
            if (flickThresholdShape != other.flickThresholdShape) return false
            if (flickGestureProfile != other.flickGestureProfile) return false
            if (keymapGuide != other.keymapGuide) return false
        }
        if (KeyboardType.SUMIRE in keyboards && sumireInputMethod != other.sumireInputMethod) return false
        if (hasQwertyFamily()) {
            if (qwertyGlide != other.qwertyGlide) return false
            if (qwertyNumberRow != other.qwertyNumberRow) return false
        }
        if (spaceSwipeCursor != other.spaceSwipeCursor) return false
        if (deleteLeftFlick != other.deleteLeftFlick) return false
        if (liveConversion != other.liveConversion) return false
        if (liveConversion) {
            if (liveStartLength != other.liveStartLength) return false
            if (liveShowYomi != other.liveShowYomi) return false
        }
        if (zeroQuery != other.zeroQuery) return false
        if (smartCorrection != other.smartCorrection) return false
        if (smartCorrection && isRerankerSupported && rerankerStyle != other.rerankerStyle) return false
        if (candidateColumns != other.candidateColumns) return false
        if (candidateTabs != other.candidateTabs) return false
        if (shortcutToolbar != other.shortcutToolbar) return false
        if (shortcutToolbar && toolbarIntegrated != other.toolbarIntegrated) return false
        if (selectedDictionaryPacks != other.selectedDictionaryPacks) return false
        if (candidateEmojiEmoticon != other.candidateEmojiEmoticon) return false
        if (vibration != other.vibration) return false
        if (keySound != other.keySound) return false
        if (heightPreset != other.heightPreset) return false
        if (skinId != other.skinId) return false
        return true
    }

    fun toBundle(): Bundle = Bundle().apply {
        putString(KEY_PRESET, selectedPreset.name)
        putStringArrayList(KEY_KEYBOARDS, ArrayList(keyboards.map { it.name }))
        putBoolean(KEY_TENKEY_ENGLISH_QWERTY, tenkeyEnglishQwerty)
        putBoolean(KEY_FLICK_ONLY, flickOnly)
        putInt(KEY_TOGGLE_TIME_MS, toggleTimeMs)
        putString(KEY_FLICK_SENSITIVITY, flickSensitivity.name)
        if (flickSensitivityValue != null) {
            putInt(KEY_FLICK_SENSITIVITY_VALUE, flickSensitivityValue)
        }
        putString(KEY_FLICK_THRESHOLD_SHAPE, flickThresholdShape.preferenceValue)
        putInt(KEY_FLICK_UP_SCALE, flickGestureProfile.upScalePercent)
        putInt(KEY_FLICK_DOWN_SCALE, flickGestureProfile.downScalePercent)
        putInt(KEY_FLICK_LEFT_SCALE, flickGestureProfile.leftScalePercent)
        putInt(KEY_FLICK_RIGHT_SCALE, flickGestureProfile.rightScalePercent)
        putInt(KEY_FLICK_TILT_ANGLE, flickGestureProfile.tiltAngleDegrees)
        putInt(KEY_FLICK_HORIZONTAL_SECTOR, flickGestureProfile.horizontalSectorDegrees)
        putInt(KEY_FLICK_RETURN_HYSTERESIS, flickGestureProfile.returnHysteresisPercent)
        putInt(KEY_FLICK_DIRECTION_LOCK, flickGestureProfile.directionLockDegrees)
        putBoolean(KEY_FLICK_FAST_ASSIST, flickGestureProfile.fastFlickAssistEnabled)
        putBoolean(KEY_KEYMAP_GUIDE, keymapGuide)
        putString(KEY_SUMIRE_METHOD, sumireInputMethod)
        putBoolean(KEY_QWERTY_GLIDE, qwertyGlide)
        putBoolean(KEY_QWERTY_NUMBER_ROW, qwertyNumberRow)
        putBoolean(KEY_SPACE_SWIPE_CURSOR, spaceSwipeCursor)
        putBoolean(KEY_DELETE_LEFT_FLICK, deleteLeftFlick)
        putBoolean(KEY_LIVE_CONVERSION, liveConversion)
        putInt(KEY_LIVE_START_LEN, liveStartLength)
        putBoolean(KEY_LIVE_SHOW_YOMI, liveShowYomi)
        putBoolean(KEY_ZERO_QUERY, zeroQuery)
        putBoolean(KEY_SMART_CORRECTION, smartCorrection)
        putString(KEY_RERANKER_STYLE, rerankerStyle)
        putInt(KEY_CANDIDATE_COLUMNS, candidateColumns)
        putBoolean(KEY_CANDIDATE_TABS, candidateTabs)
        putBoolean(KEY_SHORTCUT_TOOLBAR, shortcutToolbar)
        putBoolean(KEY_TOOLBAR_INTEGRATED, toolbarIntegrated)
        putStringArrayList(KEY_DICT_PACKS, ArrayList(selectedDictionaryPacks.map { it.name }))
        putStringArrayList(KEY_PACKS_TO_APPLY, ArrayList(packsToApply.map { it.name }))
        putStringArrayList(KEY_OPTIONS_TO_APPLY, ArrayList(optionsToApply.map { it.name }))
        putBoolean(KEY_EMOJI_EMOTICON, candidateEmojiEmoticon)
        putBoolean(KEY_VIBRATION, vibration)
        putBoolean(KEY_KEY_SOUND, keySound)
        putString(KEY_HEIGHT_PRESET, heightPreset.name)
        putString(KEY_SKIN_ID, skinId.preferenceValue)
    }

    companion object {
        const val MIN_TOGGLE_MS = 150
        const val MAX_TOGGLE_MS = 1000
        const val TOGGLE_STEP_MS = 50
        const val MIN_LIVE_START_LEN = 1
        const val MAX_LIVE_START_LEN = 5

        val selectableKeyboards: List<KeyboardType> = listOf(
            KeyboardType.TENKEY,
            KeyboardType.QWERTY,
            KeyboardType.ROMAJI,
            KeyboardType.SUMIRE,
            KeyboardType.GOJUON,
            KeyboardType.SPLIT,
            KeyboardType.VOICE,
        )

        private const val KEY_PRESET = "draft.preset"
        private const val KEY_KEYBOARDS = "draft.keyboards"
        private const val KEY_TENKEY_ENGLISH_QWERTY = "draft.tenkeyEnglishQwerty"
        private const val KEY_FLICK_ONLY = "draft.flickOnly"
        private const val KEY_TOGGLE_TIME_MS = "draft.toggleTimeMs"
        private const val KEY_FLICK_SENSITIVITY = "draft.flickSensitivity"
        private const val KEY_FLICK_SENSITIVITY_VALUE = "draft.flickSensitivityValue"
        private const val KEY_FLICK_THRESHOLD_SHAPE = "draft.flickThresholdShape"
        private const val KEY_FLICK_UP_SCALE = "draft.flickUpScale"
        private const val KEY_FLICK_DOWN_SCALE = "draft.flickDownScale"
        private const val KEY_FLICK_LEFT_SCALE = "draft.flickLeftScale"
        private const val KEY_FLICK_RIGHT_SCALE = "draft.flickRightScale"
        private const val KEY_FLICK_TILT_ANGLE = "draft.flickTiltAngle"
        private const val KEY_FLICK_HORIZONTAL_SECTOR = "draft.flickHorizontalSector"
        private const val KEY_FLICK_RETURN_HYSTERESIS = "draft.flickReturnHysteresis"
        private const val KEY_FLICK_DIRECTION_LOCK = "draft.flickDirectionLock"
        private const val KEY_FLICK_FAST_ASSIST = "draft.flickFastAssist"
        private const val KEY_KEYMAP_GUIDE = "draft.keymapGuide"
        private const val KEY_SUMIRE_METHOD = "draft.sumireMethod"
        private const val KEY_QWERTY_GLIDE = "draft.qwertyGlide"
        private const val KEY_QWERTY_NUMBER_ROW = "draft.qwertyNumberRow"
        private const val KEY_SPACE_SWIPE_CURSOR = "draft.spaceSwipeCursor"
        private const val KEY_DELETE_LEFT_FLICK = "draft.deleteLeftFlick"
        private const val KEY_LIVE_CONVERSION = "draft.liveConversion"
        private const val KEY_LIVE_START_LEN = "draft.liveStartLen"
        private const val KEY_LIVE_SHOW_YOMI = "draft.liveShowYomi"
        private const val KEY_ZERO_QUERY = "draft.zeroQuery"
        private const val KEY_SMART_CORRECTION = "draft.smartCorrection"
        private const val KEY_RERANKER_STYLE = "draft.rerankerStyle"
        private const val KEY_CANDIDATE_COLUMNS = "draft.candidateColumns"
        private const val KEY_CANDIDATE_TABS = "draft.candidateTabs"
        private const val KEY_SHORTCUT_TOOLBAR = "draft.shortcutToolbar"
        private const val KEY_TOOLBAR_INTEGRATED = "draft.toolbarIntegrated"
        private const val KEY_DICT_PACKS = "draft.dictPacks"
        private const val KEY_PACKS_TO_APPLY = "draft.packsToApply"
        private const val KEY_OPTIONS_TO_APPLY = "draft.optionsToApply"
        private const val KEY_EMOJI_EMOTICON = "draft.emojiEmoticon"
        private const val KEY_VIBRATION = "draft.vibration"
        private const val KEY_KEY_SOUND = "draft.keySound"
        private const val KEY_HEIGHT_PRESET = "draft.heightPreset"
        private const val KEY_SKIN_ID = "draft.skinId"

        fun preset(
            id: OnboardingPresetId,
            isTablet: Boolean = false,
            isNightMode: Boolean = false,
        ): UsabilityOnboardingDraft {
            val standardKeyboards = if (isTablet) {
                listOf(KeyboardType.GOJUON, KeyboardType.QWERTY)
            } else {
                listOf(KeyboardType.TENKEY, KeyboardType.QWERTY)
            }
            return when (id) {
                OnboardingPresetId.STANDARD, OnboardingPresetId.CUSTOM -> UsabilityOnboardingDraft(
                    selectedPreset = OnboardingPresetId.STANDARD,
                    keyboards = standardKeyboards,
                    tenkeyEnglishQwerty = false,
                    flickOnly = false,
                    toggleTimeMs = 700,
                    flickSensitivity = OnboardingFlickSensitivity.NORMAL,
                    keymapGuide = false,
                    sumireInputMethod = "toggle",
                    qwertyGlide = true,
                    qwertyNumberRow = false,
                    spaceSwipeCursor = false,
                    deleteLeftFlick = true,
                    liveConversion = false,
                    liveStartLength = 1,
                    liveShowYomi = false,
                    zeroQuery = false,
                    smartCorrection = true,
                    rerankerStyle = "standard",
                    candidateColumns = 1,
                    candidateTabs = false,
                    shortcutToolbar = false,
                    toolbarIntegrated = false,
                    selectedDictionaryPacks = setOf(OnboardingDictionaryPack.PLACES),
                    candidateEmojiEmoticon = true,
                    vibration = true,
                    keySound = false,
                    heightPreset = OnboardingHeightPreset.NORMAL,
                    skinId = KeyboardSkinId.DEFAULT,
                )

                OnboardingPresetId.TOOLBAR_MULTIFUNCTION -> UsabilityOnboardingDraft(
                    selectedPreset = OnboardingPresetId.TOOLBAR_MULTIFUNCTION,
                    keyboards = listOf(KeyboardType.TENKEY, KeyboardType.QWERTY),
                    tenkeyEnglishQwerty = true,
                    flickOnly = false,
                    toggleTimeMs = 600,
                    flickSensitivity = OnboardingFlickSensitivity.NORMAL,
                    keymapGuide = false,
                    sumireInputMethod = "toggle",
                    qwertyGlide = true,
                    qwertyNumberRow = false,
                    spaceSwipeCursor = true,
                    deleteLeftFlick = true,
                    liveConversion = false,
                    liveStartLength = 1,
                    liveShowYomi = false,
                    zeroQuery = true,
                    smartCorrection = true,
                    rerankerStyle = "standard",
                    candidateColumns = 1,
                    candidateTabs = false,
                    shortcutToolbar = true,
                    toolbarIntegrated = true,
                    selectedDictionaryPacks = setOf(
                        OnboardingDictionaryPack.PLACES,
                        OnboardingDictionaryPack.PEOPLE,
                    ),
                    candidateEmojiEmoticon = true,
                    vibration = true,
                    keySound = false,
                    heightPreset = OnboardingHeightPreset.NORMAL,
                    skinId = KeyboardSkinId.DEFAULT,
                )

                OnboardingPresetId.SIMPLE_FLICK -> UsabilityOnboardingDraft(
                    selectedPreset = OnboardingPresetId.SIMPLE_FLICK,
                    keyboards = listOf(KeyboardType.TENKEY, KeyboardType.QWERTY),
                    tenkeyEnglishQwerty = true,
                    flickOnly = true,
                    toggleTimeMs = 500,
                    flickSensitivity = OnboardingFlickSensitivity.NORMAL,
                    keymapGuide = false,
                    sumireInputMethod = "flick",
                    qwertyGlide = true,
                    qwertyNumberRow = false,
                    spaceSwipeCursor = true,
                    deleteLeftFlick = true,
                    liveConversion = false,
                    liveStartLength = 1,
                    liveShowYomi = false,
                    zeroQuery = true,
                    smartCorrection = true,
                    rerankerStyle = "standard",
                    candidateColumns = 1,
                    candidateTabs = false,
                    shortcutToolbar = false,
                    toolbarIntegrated = false,
                    selectedDictionaryPacks = setOf(OnboardingDictionaryPack.PLACES),
                    candidateEmojiEmoticon = true,
                    vibration = false,
                    keySound = false,
                    heightPreset = OnboardingHeightPreset.NORMAL,
                    skinId = if (isNightMode) KeyboardSkinId.CUPERTINO_DARK else KeyboardSkinId.CUPERTINO_LIGHT,
                )

                OnboardingPresetId.LIVE_FAST -> UsabilityOnboardingDraft(
                    selectedPreset = OnboardingPresetId.LIVE_FAST,
                    keyboards = listOf(KeyboardType.TENKEY, KeyboardType.QWERTY),
                    tenkeyEnglishQwerty = true,
                    flickOnly = true,
                    toggleTimeMs = 500,
                    flickSensitivity = OnboardingFlickSensitivity.LIGHT,
                    keymapGuide = false,
                    sumireInputMethod = "flick",
                    qwertyGlide = true,
                    qwertyNumberRow = false,
                    spaceSwipeCursor = true,
                    deleteLeftFlick = true,
                    liveConversion = true,
                    liveStartLength = 2,
                    liveShowYomi = true,
                    zeroQuery = true,
                    smartCorrection = true,
                    rerankerStyle = "standard",
                    candidateColumns = 2,
                    candidateTabs = false,
                    shortcutToolbar = true,
                    toolbarIntegrated = true,
                    selectedDictionaryPacks = setOf(
                        OnboardingDictionaryPack.PLACES,
                        OnboardingDictionaryPack.PEOPLE,
                        OnboardingDictionaryPack.NET_TRENDS,
                    ),
                    candidateEmojiEmoticon = true,
                    vibration = true,
                    keySound = false,
                    heightPreset = OnboardingHeightPreset.NORMAL,
                    skinId = KeyboardSkinId.SUMIRE_BLOOM,
                )
            }
        }

        fun fromBundle(
            bundle: Bundle,
            isTablet: Boolean,
            isNightMode: Boolean,
        ): UsabilityOnboardingDraft {
            val fallback = preset(OnboardingPresetId.STANDARD, isTablet, isNightMode)
            val keyboards = bundle.getStringArrayList(KEY_KEYBOARDS)
                ?.mapNotNull { name -> KeyboardType.entries.firstOrNull { it.name == name } }
                ?.distinct()
                ?.ifEmpty { fallback.keyboards }
                ?: fallback.keyboards
            val packs = bundle.getStringArrayList(KEY_DICT_PACKS)
                ?.mapNotNull { name -> OnboardingDictionaryPack.entries.firstOrNull { it.name == name } }
                ?.toSet()
                ?: fallback.selectedDictionaryPacks
            val editedPacks = bundle.getStringArrayList(KEY_PACKS_TO_APPLY).orEmpty()
            val editedOptions = bundle.getStringArrayList(KEY_OPTIONS_TO_APPLY).orEmpty()
            val presetId = bundle.getString(KEY_PRESET)
                ?.let { name -> OnboardingPresetId.entries.firstOrNull { it.name == name } }
                ?: fallback.selectedPreset
            val sensitivity = bundle.getString(KEY_FLICK_SENSITIVITY)
                ?.let { name -> OnboardingFlickSensitivity.entries.firstOrNull { it.name == name } }
                ?: fallback.flickSensitivity
            val heightPreset = bundle.getString(KEY_HEIGHT_PRESET)
                ?.let { name -> OnboardingHeightPreset.entries.firstOrNull { it.name == name } }
                ?: fallback.heightPreset
            return UsabilityOnboardingDraft(
                selectedPreset = presetId,
                keyboards = keyboards,
                tenkeyEnglishQwerty = bundle.getBoolean(KEY_TENKEY_ENGLISH_QWERTY, fallback.tenkeyEnglishQwerty),
                flickOnly = bundle.getBoolean(KEY_FLICK_ONLY, fallback.flickOnly),
                toggleTimeMs = bundle.getInt(KEY_TOGGLE_TIME_MS, fallback.toggleTimeMs)
                    .coerceIn(MIN_TOGGLE_MS, MAX_TOGGLE_MS),
                flickSensitivity = sensitivity,
                flickSensitivityValue = if (bundle.containsKey(KEY_FLICK_SENSITIVITY_VALUE)) {
                    bundle.getInt(KEY_FLICK_SENSITIVITY_VALUE).coerceIn(1, 200)
                } else {
                    null
                },
                flickThresholdShape = FlickThresholdShape.fromPreferenceValue(
                    bundle.getString(KEY_FLICK_THRESHOLD_SHAPE)
                ),
                flickGestureProfile = FlickGestureProfile(
                    upScalePercent = bundle.getInt(KEY_FLICK_UP_SCALE, FlickGestureProfile.DEFAULT_SCALE_PERCENT),
                    downScalePercent = bundle.getInt(KEY_FLICK_DOWN_SCALE, FlickGestureProfile.DEFAULT_SCALE_PERCENT),
                    leftScalePercent = bundle.getInt(KEY_FLICK_LEFT_SCALE, FlickGestureProfile.DEFAULT_SCALE_PERCENT),
                    rightScalePercent = bundle.getInt(KEY_FLICK_RIGHT_SCALE, FlickGestureProfile.DEFAULT_SCALE_PERCENT),
                    tiltAngleDegrees = bundle.getInt(KEY_FLICK_TILT_ANGLE, FlickGestureProfile.DEFAULT_TILT_DEGREES),
                    horizontalSectorDegrees = bundle.getInt(
                        KEY_FLICK_HORIZONTAL_SECTOR,
                        FlickGestureProfile.DEFAULT_HORIZONTAL_SECTOR_DEGREES,
                    ),
                    returnHysteresisPercent = bundle.getInt(
                        KEY_FLICK_RETURN_HYSTERESIS,
                        FlickGestureProfile.DEFAULT_HYSTERESIS_PERCENT,
                    ),
                    directionLockDegrees = bundle.getInt(
                        KEY_FLICK_DIRECTION_LOCK,
                        FlickGestureProfile.DEFAULT_DIRECTION_LOCK_DEGREES,
                    ),
                    fastFlickAssistEnabled = bundle.getBoolean(KEY_FLICK_FAST_ASSIST, false),
                ).normalized(),
                keymapGuide = bundle.getBoolean(KEY_KEYMAP_GUIDE, fallback.keymapGuide),
                sumireInputMethod = bundle.getString(KEY_SUMIRE_METHOD, fallback.sumireInputMethod),
                qwertyGlide = bundle.getBoolean(KEY_QWERTY_GLIDE, fallback.qwertyGlide),
                qwertyNumberRow = bundle.getBoolean(KEY_QWERTY_NUMBER_ROW, fallback.qwertyNumberRow),
                spaceSwipeCursor = bundle.getBoolean(KEY_SPACE_SWIPE_CURSOR, fallback.spaceSwipeCursor),
                deleteLeftFlick = bundle.getBoolean(KEY_DELETE_LEFT_FLICK, fallback.deleteLeftFlick),
                liveConversion = bundle.getBoolean(KEY_LIVE_CONVERSION, fallback.liveConversion),
                liveStartLength = bundle.getInt(KEY_LIVE_START_LEN, fallback.liveStartLength)
                    .coerceIn(MIN_LIVE_START_LEN, MAX_LIVE_START_LEN),
                liveShowYomi = bundle.getBoolean(KEY_LIVE_SHOW_YOMI, fallback.liveShowYomi),
                zeroQuery = bundle.getBoolean(KEY_ZERO_QUERY, fallback.zeroQuery),
                smartCorrection = bundle.getBoolean(KEY_SMART_CORRECTION, fallback.smartCorrection),
                rerankerStyle = bundle.getString(KEY_RERANKER_STYLE, fallback.rerankerStyle),
                candidateColumns = bundle.getInt(KEY_CANDIDATE_COLUMNS, fallback.candidateColumns).coerceIn(1, 3),
                candidateTabs = bundle.getBoolean(KEY_CANDIDATE_TABS, fallback.candidateTabs),
                shortcutToolbar = bundle.getBoolean(KEY_SHORTCUT_TOOLBAR, fallback.shortcutToolbar),
                toolbarIntegrated = bundle.getBoolean(KEY_TOOLBAR_INTEGRATED, fallback.toolbarIntegrated),
                selectedDictionaryPacks = packs,
                packsToApply = OnboardingDictionaryPack.entries.filterTo(mutableSetOf()) {
                    it.name in editedPacks
                },
                optionsToApply = OnboardingOption.entries.filterTo(mutableSetOf()) {
                    it.name in editedOptions
                },
                candidateEmojiEmoticon = bundle.getBoolean(KEY_EMOJI_EMOTICON, fallback.candidateEmojiEmoticon),
                vibration = bundle.getBoolean(KEY_VIBRATION, fallback.vibration),
                keySound = bundle.getBoolean(KEY_KEY_SOUND, fallback.keySound),
                heightPreset = heightPreset,
                skinId = KeyboardSkinId.fromPreference(bundle.getString(KEY_SKIN_ID)),
            )
        }
    }
}

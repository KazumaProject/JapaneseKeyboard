package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.tenkey_letter_size_setting

import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TwoStateNumberReturnTarget
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.core.ui.input_mode_witch.TenKeySpecialKeyLabelScales
import com.kazumaproject.custom_keyboard.data.KeyboardInputMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_layout_edit.KeyboardLayoutEditConstraints
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.KeyTextSizePreviewSizing
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.KeyboardSizingControls
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.KeyboardSizingValues
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.ModeKeySizing
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.SizingField
import com.kazumaproject.tenkey.TenKey

class TenKeyCandidateLetterSizeFragment : Fragment(R.layout.fragment_tenkey_candidate_letter_size) {
    private var controls: KeyboardSizingControls? = null
    private var previewInputting: Boolean = true
    private var previewThreeState: Boolean = true
    private var previewReturnTarget: TwoStateNumberReturnTarget = TwoStateNumberReturnTarget.Japanese
    private var switchScales: TenKeySpecialKeyLabelScales = TenKeySpecialKeyLabelScales()
    private var suppressInputSwitchRefresh: Boolean = false
    private var suppressReturnTargetRefresh: Boolean = false
    private var latestPreviewMode: KeyboardInputMode = KeyboardInputMode.HIRAGANA
    private var pendingPreviewSync: Runnable? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private enum class SwitchScaleField {
        THREE_STATE_MODE,
        TWO_STATE_MODE,
        KANA_RETURN,
        ENGLISH_RETURN,
        NUMBER_KEY,
        SYMBOL_KEY,
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val keyboard = view.findViewById<TenKey>(R.id.tenkeyLetterSizePreview)
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        keyboard.layoutParams = keyboard.layoutParams.apply {
            val widthPercent = KeyboardLayoutEditConstraints.normalizeWidthPercent(
                (if (landscape) AppPreference.keyboard_width_landscape else AppPreference.keyboard_width) ?: 100,
            )
            width = if (widthPercent == 100) ViewGroup.LayoutParams.MATCH_PARENT
                else (resources.displayMetrics.widthPixels * widthPercent / 100f).toInt()
            val alignEnd = (if (landscape) AppPreference.keyboard_position_landscape else AppPreference.keyboard_position) != false
            (this as? LinearLayout.LayoutParams)?.gravity = if (alignEnd) Gravity.END else Gravity.START
            height = KeyTextSizePreviewSizing.heightPx(
                (if (landscape) AppPreference.keyboard_height_landscape else AppPreference.keyboard_height)
                    ?: if (landscape) 220 else 280, resources.displayMetrics.density,
            )
        }
        keyboard.applyKeyboardTheme(
            themeMode = AppPreference.theme_mode,
            currentNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK,
            isDynamicColorEnabled = false,
            customBgColor = AppPreference.custom_theme_bg_color,
            customKeyColor = AppPreference.custom_theme_key_color,
            customSpecialKeyColor = AppPreference.custom_theme_special_key_color,
            customKeyTextColor = AppPreference.custom_theme_key_text_color,
            customSpecialKeyTextColor = AppPreference.custom_theme_special_key_text_color,
            liquidGlassEnable = AppPreference.liquid_glass_preference,
            customBorderEnable = AppPreference.custom_theme_border_enable,
            customBorderColor = AppPreference.custom_theme_border_color,
            liquidGlassKeyAlphaEnable = AppPreference.liquid_glass_key_alpha,
            borderWidth = AppPreference.custom_theme_border_width,
            skinId = AppPreference.keyboardSkin,
        )
        keyboard.setKeyboardFont(KeyboardFontApplicator.processSnapshot)
        // Preview always shows the requested TenKey mode, including its numeric keys.
        keyboard.setUseQwertyNumberWhenThreeStateOff(false)
        keyboard.setOnTouchListener { _, _ -> true }

        previewInputting = savedInstanceState?.getBoolean(STATE_PREVIEW_INPUTTING, true) ?: true
        previewThreeState = savedInstanceState?.getBoolean(
            STATE_PREVIEW_THREE_STATE,
            AppPreference.tenkey_use_three_state_keyboard_preference,
        ) ?: AppPreference.tenkey_use_three_state_keyboard_preference
        previewReturnTarget = savedInstanceState?.getString(STATE_PREVIEW_RETURN_TARGET)
            ?.let { name -> TwoStateNumberReturnTarget.entries.firstOrNull { it.name == name } }
            ?: TwoStateNumberReturnTarget.Japanese
        switchScales = AppPreference.tenkeySpecialKeyLabelScales

        val inputSwitch = view.findViewById<MaterialSwitch>(R.id.sizingInputPreview)
        val modeKeyLayoutGroup = view.findViewById<MaterialButtonToggleGroup>(R.id.sizingModeKeyLayout)
        val returnTargetContainer = view.findViewById<View>(R.id.sizingReturnTargetContainer)
        val returnTargetGroup = view.findViewById<MaterialButtonToggleGroup>(R.id.sizingReturnTargetGroup)
        val threeStateSwitchControls = view.findViewById<View>(R.id.sizingThreeStateSwitchControls)
        val twoStateSwitchControls = view.findViewById<View>(R.id.sizingTwoStateSwitchControls)
        val smallKeyLabel = view.findViewById<TextView>(R.id.sizingSmallKeyLabel)
        val smallKeyHelp = view.findViewById<TextView>(R.id.sizingSmallKeyHelp)
        val smallKeySlider = view.findViewById<Slider>(R.id.sizingSmallKey)

        val switchSliders = linkedMapOf(
            SwitchScaleField.THREE_STATE_MODE to (R.id.sizingModeKeyThreeStateScale to R.id.sizingModeKeyThreeStateValue),
            SwitchScaleField.TWO_STATE_MODE to (R.id.sizingModeKeyTwoStateScale to R.id.sizingModeKeyTwoStateValue),
            SwitchScaleField.KANA_RETURN to (R.id.sizingModeKeyKanaReturnScale to R.id.sizingModeKeyKanaReturnValue),
            SwitchScaleField.ENGLISH_RETURN to (R.id.sizingModeKeyEnglishReturnScale to R.id.sizingModeKeyEnglishReturnValue),
            SwitchScaleField.NUMBER_KEY to (R.id.sizingNumberKeyScale to R.id.sizingNumberKeyValue),
            SwitchScaleField.SYMBOL_KEY to (R.id.sizingSymbolKeyScale to R.id.sizingSymbolKeyValue),
        )

        fun readScale(field: SwitchScaleField): Int = when (field) {
            SwitchScaleField.THREE_STATE_MODE -> switchScales.threeStateModePercent
            SwitchScaleField.TWO_STATE_MODE -> switchScales.twoStateModePercent
            SwitchScaleField.KANA_RETURN -> switchScales.twoStateKanaReturnPercent
            SwitchScaleField.ENGLISH_RETURN -> switchScales.twoStateEnglishReturnPercent
            SwitchScaleField.NUMBER_KEY -> switchScales.numberKeyPercent
            SwitchScaleField.SYMBOL_KEY -> switchScales.symbolKeyPercent
        }

        fun updateSwitchScaleState(field: SwitchScaleField, value: Int) {
            switchScales = when (field) {
                SwitchScaleField.THREE_STATE_MODE -> switchScales.copy(threeStateModePercent = value)
                SwitchScaleField.TWO_STATE_MODE -> switchScales.copy(twoStateModePercent = value)
                SwitchScaleField.KANA_RETURN -> switchScales.copy(twoStateKanaReturnPercent = value)
                SwitchScaleField.ENGLISH_RETURN -> switchScales.copy(twoStateEnglishReturnPercent = value)
                SwitchScaleField.NUMBER_KEY -> switchScales.copy(numberKeyPercent = value)
                SwitchScaleField.SYMBOL_KEY -> switchScales.copy(symbolKeyPercent = value)
            }
        }

        fun saveSwitchScale(field: SwitchScaleField, value: Int) {
            when (field) {
                SwitchScaleField.THREE_STATE_MODE -> AppPreference.tenkey_mode_key_three_state_scale_percent = value
                SwitchScaleField.TWO_STATE_MODE -> AppPreference.tenkey_mode_key_two_state_scale_percent = value
                SwitchScaleField.KANA_RETURN -> AppPreference.tenkey_mode_key_kana_return_scale_percent = value
                SwitchScaleField.ENGLISH_RETURN -> AppPreference.tenkey_mode_key_english_return_scale_percent = value
                SwitchScaleField.NUMBER_KEY -> AppPreference.tenkey_number_switch_key_scale_percent = value
                SwitchScaleField.SYMBOL_KEY -> AppPreference.tenkey_symbol_switch_key_scale_percent = value
            }
        }

        fun syncSwitchScaleViews() {
            threeStateSwitchControls.visibility = if (previewThreeState) View.VISIBLE else View.GONE
            twoStateSwitchControls.visibility = if (previewThreeState) View.GONE else View.VISIBLE
            returnTargetContainer.visibility = if (previewThreeState) View.GONE else View.VISIBLE
            switchSliders.forEach { (field, ids) ->
                val slider = view.findViewById<Slider>(ids.first)
                val valueText = view.findViewById<TextView>(ids.second)
                val percent = readScale(field)
                slider.value = percent.toFloat().coerceIn(slider.valueFrom, slider.valueTo)
                valueText.text = getString(R.string.sizing_percent, percent)
            }
        }

        fun syncSmallKeyCopy(mode: KeyboardInputMode) {
            val (labelRes, helpRes) = when (mode) {
                KeyboardInputMode.HIRAGANA ->
                    R.string.tenkey_sizing_small_key_hiragana to R.string.tenkey_sizing_small_key_hiragana_help
                KeyboardInputMode.ENGLISH ->
                    R.string.tenkey_sizing_small_key_english to R.string.tenkey_sizing_small_key_english_help
                KeyboardInputMode.SYMBOLS ->
                    R.string.tenkey_sizing_small_key_number to R.string.tenkey_sizing_small_key_number_help
            }
            smallKeyLabel.setText(labelRes)
            smallKeyHelp.setText(helpRes)
            smallKeySlider.contentDescription = getString(labelRes)
        }

        fun applyPreviewSideAndSmallKeys(mode: KeyboardInputMode) {
            val context = context ?: return
            val showLanguageWhenIdle = AppPreference.tenkey_show_language_button_preference
            keyboard.setLanguageEnableKeyState(!previewInputting && showLanguageWhenIdle)
            when (mode) {
                KeyboardInputMode.HIRAGANA -> {
                    keyboard.setBackgroundSmallLetterKey(
                        isLanguageEnable = !previewInputting && showLanguageWhenIdle,
                        isEnglish = false,
                    )
                    val spaceDrawable = if (previewInputting) {
                        KeyboardFontGlyphDrawable.create(
                            context,
                            com.kazumaproject.core.R.drawable.henkan,
                            KeyboardFontApplicator.processSnapshot,
                        )
                    } else {
                        ContextCompat.getDrawable(
                            context,
                            com.kazumaproject.core.R.drawable.baseline_space_bar_24,
                        )
                    }
                    keyboard.setSideKeySpaceDrawable(spaceDrawable)
                }

                KeyboardInputMode.ENGLISH -> {
                    keyboard.setBackgroundSmallLetterKey(
                        isLanguageEnable = !previewInputting && showLanguageWhenIdle,
                        isEnglish = true,
                    )
                    keyboard.setSideKeySpaceDrawable(
                        ContextCompat.getDrawable(
                            context,
                            com.kazumaproject.core.R.drawable.baseline_space_bar_24,
                        )
                    )
                }

                KeyboardInputMode.SYMBOLS -> {
                    keyboard.setNumberSmallKeyPresentation()
                    keyboard.setSideKeySpaceDrawable(
                        ContextCompat.getDrawable(
                            context,
                            com.kazumaproject.core.R.drawable.baseline_space_bar_24,
                        )
                    )
                }
            }
            val enterDrawable = ContextCompat.getDrawable(
                context,
                if (previewInputting) {
                    com.kazumaproject.core.R.drawable.baseline_keyboard_return_24
                } else {
                    com.kazumaproject.core.R.drawable.baseline_arrow_right_alt_24
                },
            )
            keyboard.setSideKeyEnterDrawable(enterDrawable)
        }

        switchSliders.forEach { (field, ids) ->
            val slider = view.findViewById<Slider>(ids.first)
            val valueText = view.findViewById<TextView>(ids.second)
            slider.valueFrom = TenKeySpecialKeyLabelScales.MIN_PERCENT.toFloat()
            slider.valueTo = TenKeySpecialKeyLabelScales.MAX_PERCENT.toFloat()
            slider.stepSize = 1f
            slider.setLabelFormatter { getString(R.string.sizing_percent, it.toInt()) }
            var touchChanged = false
            slider.addOnChangeListener { _, value, fromUser ->
                if (!fromUser) return@addOnChangeListener
                touchChanged = true
                val percent = value.toInt()
                updateSwitchScaleState(field, percent)
                if (!slider.isPressed) {
                    saveSwitchScale(field, percent)
                    touchChanged = false
                }
                valueText.text = getString(R.string.sizing_percent, percent)
                var rerendered = false
                when (field) {
                    SwitchScaleField.KANA_RETURN, SwitchScaleField.ENGLISH_RETURN -> {
                        val desiredTarget = if (field == SwitchScaleField.ENGLISH_RETURN) {
                            TwoStateNumberReturnTarget.English
                        } else {
                            TwoStateNumberReturnTarget.Japanese
                        }
                        val targetChanged = previewReturnTarget != desiredTarget
                        val modeChanged = latestPreviewMode != KeyboardInputMode.SYMBOLS
                        if (targetChanged) {
                            previewReturnTarget = desiredTarget
                            suppressReturnTargetRefresh = true
                            try {
                                returnTargetGroup.check(
                                    if (desiredTarget == TwoStateNumberReturnTarget.English) {
                                        R.id.sizingReturnTargetEnglish
                                    } else {
                                        R.id.sizingReturnTargetKana
                                    }
                                )
                            } finally {
                                suppressReturnTargetRefresh = false
                            }
                        }
                        if (modeChanged) {
                            controls?.selectMode(KeyboardInputMode.SYMBOLS)
                            rerendered = true
                        } else if (targetChanged) {
                            keyboard.setTwoStateNumberReturnTarget(previewReturnTarget)
                        }
                    }

                    SwitchScaleField.TWO_STATE_MODE -> {
                        if (latestPreviewMode == KeyboardInputMode.SYMBOLS) {
                            controls?.selectMode(KeyboardInputMode.HIRAGANA)
                            rerendered = true
                        }
                    }

                    else -> Unit
                }
                if (!rerendered) {
                    keyboard.setSpecialKeyLabelScales(switchScales)
                }
            }
            slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) = Unit
                override fun onStopTrackingTouch(slider: Slider) {
                    if (touchChanged) {
                        val percent = slider.value.toInt()
                        updateSwitchScaleState(field, percent)
                        saveSwitchScale(field, percent)
                        touchChanged = false
                        valueText.text = getString(R.string.sizing_percent, percent)
                        keyboard.setSpecialKeyLabelScales(switchScales)
                    }
                }
            })
        }

        inputSwitch.isChecked = previewInputting
        inputSwitch.setOnCheckedChangeListener { _, isChecked ->
            previewInputting = isChecked
            if (!suppressInputSwitchRefresh) {
                controls?.refreshPreview()
            }
        }

        modeKeyLayoutGroup.check(
            if (previewThreeState) R.id.sizingModeKeyThreeState else R.id.sizingModeKeyTwoState
        )
        modeKeyLayoutGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            previewThreeState = checkedId == R.id.sizingModeKeyThreeState
            syncSwitchScaleViews()
            controls?.refreshPreview()
        }

        returnTargetGroup.check(
            if (previewReturnTarget == TwoStateNumberReturnTarget.English) {
                R.id.sizingReturnTargetEnglish
            } else {
                R.id.sizingReturnTargetKana
            }
        )
        returnTargetGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            previewReturnTarget = if (checkedId == R.id.sizingReturnTargetEnglish) {
                TwoStateNumberReturnTarget.English
            } else {
                TwoStateNumberReturnTarget.Japanese
            }
            if (!suppressReturnTargetRefresh) {
                if (latestPreviewMode != KeyboardInputMode.SYMBOLS) {
                    controls?.selectMode(KeyboardInputMode.SYMBOLS)
                } else {
                    keyboard.setTwoStateNumberReturnTarget(previewReturnTarget)
                }
            }
        }

        syncSwitchScaleViews()

        controls = KeyboardSizingControls(
            view,
            savedInstanceState,
            tenkey = true,
            smallKeyControl = true,
            read = { mode, guides ->
                KeyboardSizingValues(
                    center = ModeKeySizing.tenkeyCenter(mode, guides),
                    guide = ModeKeySizing.tenkeyGuide(mode),
                    width = (AppPreference.tenkey_key_width_scale_percent ?: 100).toFloat(),
                    height = (AppPreference.tenkey_key_height_scale_percent ?: 100).toFloat(),
                    centerOverride = AppPreference.modeKeySize("tenkey", mode, false),
                    guideOverride = AppPreference.modeKeySize("tenkey", mode, true),
                    smallKey = ModeKeySizing.tenkeySmallKey(mode),
                    smallKeyOverride = AppPreference.tenkeySmallKeySize(mode),
                )
            },
            save = { mode, field, value ->
                when (field) {
                    SizingField.CENTER -> AppPreference.setModeKeySize("tenkey", mode, false, value)
                    SizingField.GUIDE -> AppPreference.setModeKeySize("tenkey", mode, true, value)
                    SizingField.SMALL_KEY -> AppPreference.setTenkeySmallKeySize(mode, value)
                    SizingField.WIDTH -> AppPreference.tenkey_key_width_scale_percent = value.toInt()
                    SizingField.HEIGHT -> AppPreference.tenkey_key_height_scale_percent = value.toInt()
                    else -> Unit
                }
            },
            render = { mode, guides, values ->
                syncSmallKeyCopy(mode)
                returnTargetContainer.visibility = if (previewThreeState) View.GONE else View.VISIBLE
                keyboard.setKeyLetterSizeDelta((AppPreference.key_letter_size ?: 0f).toInt())
                keyboard.setCurrentMode(ModeKeySizing.inputMode(mode))
                keyboard.setUseThreeStateKeyboard(
                    previewThreeState,
                    AppPreference.tenkey_number_symbol_key_gap_preference,
                )
                keyboard.setTwoStateNumberReturnTarget(previewReturnTarget)
                keyboard.setFlickGuideEnabled(guides, guides, guides)
                keyboard.setModeSmallKeySizes(
                    values.smallKeyOverride?.let { mapOf(ModeKeySizing.inputMode(mode) to it) }
                        ?: emptyMap(),
                )
                keyboard.setModeLetterSizes(
                    values.centerOverride?.let { mapOf(ModeKeySizing.inputMode(mode) to it) }
                        ?: emptyMap(),
                    values.guideOverride?.let { mapOf(ModeKeySizing.inputMode(mode) to it) }
                        ?: emptyMap(),
                )
                keyboard.setKeySizeScale(values.width.toInt(), values.height.toInt())
                keyboard.setSpecialKeyLabelScales(switchScales)
                latestPreviewMode = mode
                applyPreviewSideAndSmallKeys(mode)
                pendingPreviewSync?.let(mainHandler::removeCallbacks)
                val sync = Runnable { applyPreviewSideAndSmallKeys(latestPreviewMode) }
                pendingPreviewSync = sync
                mainHandler.post(sync)
            },
            reset = { mode ->
                AppPreference.resetModeKeySizes("tenkey", mode)
                if (mode == null) {
                    AppPreference.key_letter_size = 0f
                    AppPreference.tenkey_key_width_scale_percent = 100
                    AppPreference.tenkey_key_height_scale_percent = 100
                    AppPreference.resetTenkeySpecialKeyLabelScales()
                    switchScales = AppPreference.tenkeySpecialKeyLabelScales
                    syncSwitchScaleViews()
                }
            },
            inherited = { mode ->
                AppPreference.modeKeySize("tenkey", mode, false) == null ||
                    AppPreference.modeKeySize("tenkey", mode, true) == null ||
                    AppPreference.tenkeySmallKeySize(mode) == null
            },
            onUserFieldChanged = { mode, field ->
                if (field == SizingField.SMALL_KEY &&
                    mode != KeyboardInputMode.SYMBOLS &&
                    !previewInputting &&
                    AppPreference.tenkey_show_language_button_preference
                ) {
                    previewInputting = true
                    suppressInputSwitchRefresh = true
                    try {
                        inputSwitch.isChecked = true
                    } finally {
                        suppressInputSwitchRefresh = false
                    }
                }
            },
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        controls?.saveState(outState)
        outState.putBoolean(STATE_PREVIEW_INPUTTING, previewInputting)
        outState.putBoolean(STATE_PREVIEW_THREE_STATE, previewThreeState)
        outState.putString(STATE_PREVIEW_RETURN_TARGET, previewReturnTarget.name)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        pendingPreviewSync?.let(mainHandler::removeCallbacks)
        pendingPreviewSync = null
        controls = null
        super.onDestroyView()
    }

    companion object {
        private const val STATE_PREVIEW_INPUTTING = "tenkeyPreviewInputting"
        private const val STATE_PREVIEW_THREE_STATE = "tenkeyPreviewThreeState"
        private const val STATE_PREVIEW_RETURN_TARGET = "tenkeyPreviewReturnTarget"
    }
}

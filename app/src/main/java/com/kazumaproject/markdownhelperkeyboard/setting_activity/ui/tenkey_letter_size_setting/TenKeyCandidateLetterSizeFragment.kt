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
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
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
    private var suppressInputSwitchRefresh: Boolean = false
    private var latestPreviewMode: KeyboardInputMode = KeyboardInputMode.HIRAGANA
    private var pendingPreviewSync: Runnable? = null
    private val mainHandler = Handler(Looper.getMainLooper())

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
        keyboard.setUseThreeStateKeyboard(
            AppPreference.tenkey_use_three_state_keyboard_preference,
            AppPreference.tenkey_number_symbol_key_gap_preference,
        )
        // Preview always shows the requested TenKey mode, including its numeric keys.
        keyboard.setUseQwertyNumberWhenThreeStateOff(false)
        keyboard.setOnTouchListener { _, _ -> true }

        previewInputting = savedInstanceState?.getBoolean(STATE_PREVIEW_INPUTTING, true) ?: true
        val inputSwitch = view.findViewById<MaterialSwitch>(R.id.sizingInputPreview)
        val smallKeyLabel = view.findViewById<TextView>(R.id.sizingSmallKeyLabel)
        val smallKeyHelp = view.findViewById<TextView>(R.id.sizingSmallKeyHelp)
        val smallKeySlider = view.findViewById<Slider>(R.id.sizingSmallKey)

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

        inputSwitch.isChecked = previewInputting
        inputSwitch.setOnCheckedChangeListener { _, isChecked ->
            previewInputting = isChecked
            if (!suppressInputSwitchRefresh) {
                controls?.refreshPreview()
            }
        }

        controls = KeyboardSizingControls(
            view,
            savedInstanceState,
            tenkey = true,
            specialLabelScaleControl = true,
            smallKeyControl = true,
            read = { mode, guides ->
                KeyboardSizingValues(
                    center = ModeKeySizing.tenkeyCenter(mode, guides),
                    guide = ModeKeySizing.tenkeyGuide(mode),
                    width = (AppPreference.tenkey_key_width_scale_percent ?: 100).toFloat(),
                    height = (AppPreference.tenkey_key_height_scale_percent ?: 100).toFloat(),
                    special = AppPreference.tenkey_special_key_label_scale_percent.toFloat(),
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
                    SizingField.SPECIAL -> AppPreference.tenkey_special_key_label_scale_percent = value.toInt()
                    else -> Unit
                }
            },
            render = { mode, guides, values ->
                syncSmallKeyCopy(mode)
                keyboard.setKeyLetterSizeDelta((AppPreference.key_letter_size ?: 0f).toInt())
                keyboard.setCurrentMode(ModeKeySizing.inputMode(mode))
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
                keyboard.setSpecialKeyLabelScalePercent(values.special.toInt())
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
                    AppPreference.tenkey_special_key_label_scale_percent = 100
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
    }
}

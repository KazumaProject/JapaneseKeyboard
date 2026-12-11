package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui

import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.slider.Slider
import com.kazumaproject.core.domain.state.TwoStateNumberReturnTarget
import com.kazumaproject.core.ui.ScalableKeyLabelButton
import com.kazumaproject.core.ui.input_mode_witch.InputModeSwitch
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.tenkey_letter_size_setting.TenKeyCandidateLetterSizeFragment
import com.kazumaproject.tenkey.TenKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TenkeyModeSwitchPreviewAndIconScalesTest {
    private val appContext: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setup() {
        PreferenceManager.getDefaultSharedPreferences(appContext).edit().clear().commit()
        AppPreference.init(appContext)
    }

    @After
    fun cleanup() {
        PreferenceManager.getDefaultSharedPreferences(appContext).edit().clear().commit()
    }

    @Test
    fun legacySpecialKeyScaleServesAsFallbackUntilIndividualScalesAreSet() {
        AppPreference.tenkey_special_key_label_scale_percent = 125
        val scales = AppPreference.tenkeySpecialKeyLabelScales
        assertEquals(125, scales.threeStateModePercent)
        assertEquals(125, scales.twoStateModePercent)
        assertEquals(125, scales.twoStateKanaReturnPercent)
        assertEquals(125, scales.twoStateEnglishReturnPercent)
        assertEquals(125, scales.numberKeyPercent)
        assertEquals(125, scales.symbolKeyPercent)

        AppPreference.tenkey_mode_key_english_return_scale_percent = 175
        assertEquals(175, AppPreference.tenkeySpecialKeyLabelScales.twoStateEnglishReturnPercent)
        assertEquals(125, AppPreference.tenkeySpecialKeyLabelScales.twoStateKanaReturnPercent)

        // Setting an individual key back to 100% must stick instead of falling back to legacy 125%.
        AppPreference.tenkey_mode_key_kana_return_scale_percent = 100
        assertEquals(100, AppPreference.tenkeySpecialKeyLabelScales.twoStateKanaReturnPercent)
        assertEquals(125, AppPreference.tenkeySpecialKeyLabelScales.twoStateModePercent)

        AppPreference.resetTenkeySpecialKeyLabelScales()
        val reset = AppPreference.tenkeySpecialKeyLabelScales
        assertEquals(100, reset.threeStateModePercent)
        assertEquals(100, reset.twoStateEnglishReturnPercent)
    }

    @Test
    fun fragmentPreviewsThreeStateTwoStateAndReturnTargetsWithoutMutatingUserSetting() {
        AppPreference.tenkey_use_three_state_keyboard_preference = true
        AppPreference.tenkey_mode_key_three_state_scale_percent = 120
        AppPreference.tenkey_mode_key_two_state_scale_percent = 130
        AppPreference.tenkey_mode_key_kana_return_scale_percent = 145
        AppPreference.tenkey_mode_key_english_return_scale_percent = 165
        AppPreference.tenkey_number_switch_key_scale_percent = 155
        AppPreference.tenkey_symbol_switch_key_scale_percent = 115

        val activity = Robolectric.buildActivity(androidx.fragment.app.FragmentActivity::class.java)
            .create().start().resume().get()
        activity.setTheme(R.style.Theme_MarkdownKeyboard)
        val fragment = TenKeyCandidateLetterSizeFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        ShadowLooper.idleMainLooper()

        val root = fragment.requireView()
        val keyboard = root.findViewById<TenKey>(R.id.tenkeyLetterSizePreview)
        val modeSwitch = keyboard.findViewById<InputModeSwitch>(com.kazumaproject.tenkey.R.id.key_switch_key_mode)
        val modes = root.findViewById<MaterialButtonToggleGroup>(R.id.sizingModes)
        val layoutGroup = root.findViewById<MaterialButtonToggleGroup>(R.id.sizingModeKeyLayout)
        val returnContainer = root.findViewById<View>(R.id.sizingReturnTargetContainer)
        val returnGroup = root.findViewById<MaterialButtonToggleGroup>(R.id.sizingReturnTargetGroup)
        val threeControls = root.findViewById<View>(R.id.sizingThreeStateSwitchControls)
        val twoControls = root.findViewById<View>(R.id.sizingTwoStateSwitchControls)

        // Initially 3-state preview
        assertEquals(View.VISIBLE, threeControls.visibility)
        assertEquals(View.GONE, twoControls.visibility)
        assertEquals(View.GONE, returnContainer.visibility)
        assertEquals(1.2f, modeSwitch.labelScale, 0.001f)

        // Switch preview to 2-state: user's actual preference remains true, return-target toggle stays visible to avoid layout jumps.
        layoutGroup.check(R.id.sizingModeKeyTwoState)
        ShadowLooper.idleMainLooper()
        assertTrue(AppPreference.tenkey_use_three_state_keyboard_preference)
        assertEquals(View.GONE, threeControls.visibility)
        assertEquals(View.VISIBLE, twoControls.visibility)
        assertEquals(View.VISIBLE, returnContainer.visibility)
        assertEquals(1.3f, modeSwitch.labelScale, 0.001f)

        // Verify independent 123 and § scales on side container buttons
        val sideButtons = findScalableButtons(keyboard.findViewById(com.kazumaproject.tenkey.R.id.sideKey_symbol_mode_container))
        val numberBtn = sideButtons.first { it.contentDescription == "number_mode" }
        val symbolBtn = sideButtons.first { it.contentDescription == "symbol" }
        assertEquals(1.55f, numberBtn.labelScale, 0.001f)
        assertEquals(1.15f, symbolBtn.labelScale, 0.001f)

        // Switch to Numbers mode: shows あいう / ABC toggle and applies kana-return scale
        modes.check(R.id.sizingNumbers)
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, returnContainer.visibility)
        assertEquals(1.45f, modeSwitch.labelScale, 0.001f)

        // Switch return target preview to ABC: applies english-return scale
        returnGroup.check(R.id.sizingReturnTargetEnglish)
        ShadowLooper.idleMainLooper()
        assertEquals(1.65f, modeSwitch.labelScale, 0.001f)

        // Slider range goes up to 200%
        assertEquals(200f, root.findViewById<Slider>(R.id.sizingModeKeyEnglishReturnScale).valueTo, 0.01f)

        // State save preserves preview toggles
        val saved = Bundle()
        fragment.onSaveInstanceState(saved)
        assertEquals(false, saved.getBoolean("tenkeyPreviewThreeState"))
        assertEquals(TwoStateNumberReturnTarget.English.name, saved.getString("tenkeyPreviewReturnTarget"))

        keyboard.cancelTenKeyScope()
    }

    private fun findScalableButtons(view: View): List<ScalableKeyLabelButton> {
        val result = mutableListOf<ScalableKeyLabelButton>()
        if (view is ScalableKeyLabelButton) result += view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                result += findScalableButtons(view.getChildAt(i))
            }
        }
        return result
    }
}

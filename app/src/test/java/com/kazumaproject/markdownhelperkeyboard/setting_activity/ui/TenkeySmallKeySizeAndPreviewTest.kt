package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui

import android.content.Context
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.ImageButton
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.custom_keyboard.data.KeyboardInputMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.tenkey_letter_size_setting.TenKeyCandidateLetterSizeFragment
import com.kazumaproject.tenkey.TenKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TenkeySmallKeySizeAndPreviewTest {
    private val appContext: Context
        get() = ApplicationProvider.getApplicationContext()

    private val themedContext: Context
        get() = ContextThemeWrapper(appContext, R.style.Theme_MarkdownKeyboard)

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
    fun numberModeKeepsCompactBracketShapeEvenWhenFlickGuideIsEnabled() {
        val root = LayoutInflater.from(themedContext)
            .inflate(R.layout.fragment_tenkey_candidate_letter_size, null)
        val keyboard = root.findViewById<TenKey>(R.id.tenkeyLetterSizePreview)
        try {
            keyboard.setCurrentMode(InputMode.ModeNumber)
            keyboard.setFlickGuideEnabled(true, true, true)
            ShadowLooper.idleMainLooper()
            val smallKey = keyboard.findViewById<ImageButton>(com.kazumaproject.tenkey.R.id.key_small_letter)
            val drawable = smallKey.drawable as KeyboardFontGlyphDrawable
            assertEquals(com.kazumaproject.core.R.drawable.number_small, drawable.resourceId)
        } finally {
            keyboard.cancelTenKeyScope()
        }
    }

    @Test
    fun openingFragmentPreservesInheritedSizesWithoutWritingPreferences() {
        AppPreference.setModeKeySize("tenkey", KeyboardInputMode.SYMBOLS, false, 20f)

        val activity = Robolectric.buildActivity(androidx.fragment.app.FragmentActivity::class.java)
            .create().start().resume().get()
        activity.setTheme(R.style.Theme_MarkdownKeyboard)
        val fragment = TenKeyCandidateLetterSizeFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        ShadowLooper.idleMainLooper()

        val root = fragment.requireView()
        val modes = root.findViewById<MaterialButtonToggleGroup>(R.id.sizingModes)
        val smallKeySlider = root.findViewById<Slider>(R.id.sizingSmallKey)
        assertEquals(14f, smallKeySlider.value, 0.01f)
        assertNull(AppPreference.tenkeySmallKeySize(KeyboardInputMode.HIRAGANA))

        modes.check(R.id.sizingEnglish)
        ShadowLooper.idleMainLooper()
        assertEquals(20f, smallKeySlider.value, 0.01f)
        assertNull(AppPreference.tenkeySmallKeySize(KeyboardInputMode.ENGLISH))

        // Numbers inherits existing center-size override when small-key override is unset.
        modes.check(R.id.sizingNumbers)
        ShadowLooper.idleMainLooper()
        assertEquals(20f, smallKeySlider.value, 0.01f)
        assertNull(AppPreference.tenkeySmallKeySize(KeyboardInputMode.SYMBOLS))

        // User adjustment of center size in Numbers keeps inherited small-key slider in sync without writing override.
        val centerSlider = root.findViewById<Slider>(R.id.sizingCenter)
        centerSlider.requestFocus()
        centerSlider.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
        centerSlider.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(centerSlider.value, smallKeySlider.value, 0.01f)
        assertNull(AppPreference.tenkeySmallKeySize(KeyboardInputMode.SYMBOLS))

        root.findViewById<TenKey>(R.id.tenkeyLetterSizePreview).cancelTenKeyScope()
    }

    @Test
    fun liveLetterSizeUpdatePreservesActiveComposingIcons() {
        val root = LayoutInflater.from(themedContext)
            .inflate(R.layout.fragment_tenkey_candidate_letter_size, null)
        val keyboard = root.findViewById<TenKey>(R.id.tenkeyLetterSizePreview)
        try {
            keyboard.setLanguageEnableKeyState(true)
            keyboard.setCurrentMode(InputMode.ModeJapanese)
            ShadowLooper.idleMainLooper()
            keyboard.setBackgroundSmallLetterKey(isLanguageEnable = false, isEnglish = false)
            keyboard.setSideKeySpaceDrawable(
                KeyboardFontGlyphDrawable.create(themedContext, com.kazumaproject.core.R.drawable.henkan)
            )
            val smallKey = keyboard.findViewById<ImageButton>(com.kazumaproject.tenkey.R.id.key_small_letter)
            val spaceKey = keyboard.findViewById<ImageButton>(com.kazumaproject.tenkey.R.id.key_space)

            // Updating letter sizes live must NOT wipe ゛゜小大 or 変換 back to idle icons.
            AppPreference.setTenkeySmallKeySize(KeyboardInputMode.HIRAGANA, 22f)
            ModeKeySizing.applyTenkeyLetterSizes(keyboard)
            assertEquals(com.kazumaproject.core.R.drawable.kana_small, (smallKey.drawable as KeyboardFontGlyphDrawable).resourceId)
            assertEquals(com.kazumaproject.core.R.drawable.henkan, (spaceKey.drawable as KeyboardFontGlyphDrawable).resourceId)
        } finally {
            keyboard.cancelTenKeyScope()
        }
    }

    @Test
    fun fragmentSyncsSmallKeyLabelsAndTogglesInputtingVsIdlePreview() {
        AppPreference.tenkey_show_language_button_preference = true
        AppPreference.setTenkeySmallKeySize(KeyboardInputMode.HIRAGANA, 18f)
        AppPreference.setTenkeySmallKeySize(KeyboardInputMode.ENGLISH, 21f)
        AppPreference.setTenkeySmallKeySize(KeyboardInputMode.SYMBOLS, 23f)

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
        val smallKey = keyboard.findViewById<ImageButton>(com.kazumaproject.tenkey.R.id.key_small_letter)
        val spaceKey = keyboard.findViewById<ImageButton>(com.kazumaproject.tenkey.R.id.key_space)
        val enterKey = keyboard.findViewById<ImageButton>(com.kazumaproject.tenkey.R.id.key_enter)
        val smallKeyLabel = root.findViewById<TextView>(R.id.sizingSmallKeyLabel)
        val smallKeySlider = root.findViewById<Slider>(R.id.sizingSmallKey)
        val inputSwitch = root.findViewById<MaterialSwitch>(R.id.sizingInputPreview)
        val modes = root.findViewById<MaterialButtonToggleGroup>(R.id.sizingModes)

        // Default preview is inputting in Hiragana: ゛゜小大 + 変換 + return
        assertTrue(inputSwitch.isChecked)
        assertEquals(activity.getString(R.string.tenkey_sizing_small_key_hiragana), smallKeyLabel.text.toString())
        assertEquals(18f, smallKeySlider.value, 0.01f)
        assertEquals(com.kazumaproject.core.R.drawable.kana_small, (smallKey.drawable as KeyboardFontGlyphDrawable).resourceId)
        assertEquals(com.kazumaproject.core.R.drawable.henkan, (spaceKey.drawable as KeyboardFontGlyphDrawable).resourceId)
        assertEquals(com.kazumaproject.core.R.drawable.baseline_keyboard_return_24, Shadows.shadowOf(enterKey.drawable).createdFromResId)

        // Idle preview (未入力時): Hiragana shows globe + space + arrow enter
        inputSwitch.isChecked = false
        ShadowLooper.idleMainLooper()
        assertEquals(com.kazumaproject.core.R.drawable.language_24dp, Shadows.shadowOf(smallKey.drawable).createdFromResId)
        assertEquals(com.kazumaproject.core.R.drawable.baseline_space_bar_24, Shadows.shadowOf(spaceKey.drawable).createdFromResId)
        assertEquals(com.kazumaproject.core.R.drawable.baseline_arrow_right_alt_24, Shadows.shadowOf(enterKey.drawable).createdFromResId)

        // Switch back to inputting and test English and Numbers modes
        inputSwitch.isChecked = true
        modes.check(R.id.sizingEnglish)
        ShadowLooper.idleMainLooper()
        assertEquals(activity.getString(R.string.tenkey_sizing_small_key_english), smallKeyLabel.text.toString())
        assertEquals(21f, smallKeySlider.value, 0.01f)
        assertEquals(com.kazumaproject.core.R.drawable.english_small, (smallKey.drawable as KeyboardFontGlyphDrawable).resourceId)

        modes.check(R.id.sizingNumbers)
        ShadowLooper.idleMainLooper()
        assertEquals(activity.getString(R.string.tenkey_sizing_small_key_number), smallKeyLabel.text.toString())
        assertEquals(23f, smallKeySlider.value, 0.01f)
        assertEquals(com.kazumaproject.core.R.drawable.number_small, (smallKey.drawable as KeyboardFontGlyphDrawable).resourceId)

        // State save preserves previewInputting
        inputSwitch.isChecked = false
        val saved = Bundle()
        fragment.onSaveInstanceState(saved)
        assertFalse(saved.getBoolean("tenkeyPreviewInputting"))

        keyboard.cancelTenKeyScope()
    }
}

package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import androidx.annotation.IdRes
import androidx.annotation.XmlRes
import androidx.fragment.app.Fragment
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_theme.KeyboardThemeFragment
import com.kazumaproject.markdownhelperkeyboard.text_macro.ui.TextMacroFragment
import com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig

data class SettingTabSpec(
    val key: String,
    val title: (Context) -> String,
    @XmlRes val xmlRes: Int?,
    @IdRes val destinationId: Int,
    val fragmentFactory: () -> Fragment,
)

object SettingTabRegistry {
    const val TAB_COMMON = "common"
    const val TAB_OPTIMIZATION = "optimization"
    const val TAB_NAZUNA = "nazuna"
    const val TAB_THEME = "theme"
    const val TAB_CONVERSION_ENGINE = "conversion_engine"
    const val TAB_DICTIONARY = "dictionary"
    const val TAB_TEXT_MACRO = "text_macro"
    const val TAB_VOICE_INPUT = "voice_input"
    const val TAB_KANA = "kana"
    const val TAB_FIT_TENKEY = "fit_tenkey"
    const val TAB_FIT_QWERTY = "fit_qwerty"
    const val TAB_MORSE = "morse"
    const val TAB_GOJUON = "gojuon"
    const val TAB_QWERTY = "qwerty"
    const val TAB_QWERTY_ENGLISH = "qwerty_english"
    const val TAB_QWERTY_ROMAJI = "qwerty_romaji"
    const val TAB_QWERTY_MODELESS = "qwerty_modeless"
    const val TAB_SUMIRE = "sumire"
    const val TAB_SPLIT = "split_keyboard"
    const val TAB_CUSTOM = "custom"
    const val TAB_TABLET = "tablet"
    const val TAB_HARDWARE_KEYBOARD = "hardware_keyboard"
    const val TAB_ZENZ = "zenz"
    const val TAB_GEMMA = "gemma"

    fun createTabs(): List<SettingTabSpec> {
        val tabs = mutableListOf(
            SettingTabSpec(
                key = TAB_COMMON,
                title = { context -> context.getString(R.string.category_common) },
                xmlRes = R.xml.pref_common_legacy,
                destinationId = R.id.legacyCommonPreferenceFragment,
                fragmentFactory = { LegacyCommonPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_OPTIMIZATION,
                title = { context -> context.getString(R.string.setting_category_optimization_title) },
                xmlRes = R.xml.pref_optimization,
                destinationId = R.id.optimizationPreferenceFragment,
                fragmentFactory = { OptimizationPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_THEME,
                title = { context -> context.getString(R.string.keyboardthemefragment) },
                xmlRes = R.xml.pref_theme,
                destinationId = R.id.keyboardThemeFragment,
                fragmentFactory = { KeyboardThemeFragment() },
            ),
        )

        if (CandidateRerankerProvider.isSupported) {
            tabs += SettingTabSpec(
                key = TAB_NAZUNA,
                title = { context -> context.getString(R.string.setting_category_nazuna_title) },
                xmlRes = R.xml.pref_nazuna,
                destinationId = R.id.nazunaPreferenceFragment,
                fragmentFactory = { NazunaPreferenceFragment() },
            )
        }

        if (AppVariantConfig.hasZenz) {
            tabs += SettingTabSpec(
                key = TAB_ZENZ,
                title = { "zenz" },
                xmlRes = R.xml.pref_zenz,
                destinationId = R.id.zenzPreferenceFragment,
                fragmentFactory = { ZenzPreferenceFragment() },
            )
        }

        if (AppVariantConfig.hasGemma) {
            tabs += SettingTabSpec(
                key = TAB_GEMMA,
                title = { it.getString(R.string.category_gemma_translation_title) },
                xmlRes = R.xml.pref_gemma,
                destinationId = R.id.gemmaPreferenceFragment,
                fragmentFactory = { GemmaPreferenceFragment() },
            )
        }

        tabs += listOf(
            SettingTabSpec(
                key = TAB_CONVERSION_ENGINE,
                title = { context -> context.getString(R.string.conversion_engine_category_title) },
                xmlRes = R.xml.pref_conversion_engine,
                destinationId = R.id.conversionEnginePreferenceFragment,
                fragmentFactory = { ConversionEnginePreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_DICTIONARY,
                title = { context -> context.getString(R.string.category_dictionary) },
                xmlRes = R.xml.pref_dictionary,
                destinationId = R.id.dictionaryPreferenceFragment,
                fragmentFactory = { DictionaryPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_TEXT_MACRO,
                title = { context -> context.getString(R.string.setting_category_text_macro_title) },
                xmlRes = null,
                destinationId = R.id.textMacroFragment,
                fragmentFactory = { TextMacroFragment() },
            ),
            SettingTabSpec(
                key = TAB_VOICE_INPUT,
                title = { it.getString(R.string.setting_category_voice_input_title) },
                xmlRes = R.xml.pref_voice_input,
                destinationId = R.id.voiceInputPreferenceFragment,
                fragmentFactory = { VoiceInputPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_KANA,
                title = { context -> context.getString(R.string.category_kana) },
                xmlRes = R.xml.pref_kana,
                destinationId = R.id.kanaPreferenceFragment,
                fragmentFactory = { KanaPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_FIT_TENKEY,
                title = { it.getString(R.string.fit_tenkey_title) },
                xmlRes = R.xml.pref_fit_tenkey,
                destinationId = R.id.fitTenkeyPreferenceFragment,
                fragmentFactory = { com.kazumaproject.markdownhelperkeyboard.adaptive.FitTenkeyPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_FIT_QWERTY,
                title = { it.getString(R.string.fit_qwerty_title) },
                xmlRes = R.xml.pref_fit_qwerty,
                destinationId = R.id.fitQwertyPreferenceFragment,
                fragmentFactory = { com.kazumaproject.markdownhelperkeyboard.adaptive.FitQwertyPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_MORSE,
                title = { it.getString(R.string.morse_title) },
                xmlRes = R.xml.pref_morse,
                destinationId = R.id.morsePreferenceFragment,
                fragmentFactory = { com.kazumaproject.markdownhelperkeyboard.morse.MorsePreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_GOJUON,
                title = { it.getString(R.string.gojuon_settings_tab) },
                xmlRes = R.xml.pref_gojuon,
                destinationId = R.id.gojuonPreferenceFragment,
                fragmentFactory = { GojuonPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_QWERTY,
                title = { it.getString(R.string.qwerty_common_category_title) },
                xmlRes = R.xml.pref_qwerty,
                destinationId = R.id.qwertyPreferenceFragment,
                fragmentFactory = { QwertyPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_QWERTY_ENGLISH,
                title = { it.getString(R.string.qwerty_english_category_title) },
                xmlRes = R.xml.pref_qwerty_english,
                destinationId = R.id.qwertyEnglishPreferenceFragment,
                fragmentFactory = { QwertyEnglishPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_QWERTY_ROMAJI,
                title = { it.getString(R.string.qwerty_romaji_category_title) },
                xmlRes = R.xml.pref_qwerty_romaji,
                destinationId = R.id.qwertyRomajiPreferenceFragment,
                fragmentFactory = { QwertyRomajiPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_QWERTY_MODELESS,
                title = { it.getString(R.string.qwerty_modeless_category_title) },
                xmlRes = R.xml.pref_qwerty_modeless,
                destinationId = R.id.qwertyModelessPreferenceFragment,
                fragmentFactory = { QwertyModelessPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_SUMIRE,
                title = { context -> context.getString(R.string.category_sumire_input_keyboard_title) },
                xmlRes = R.xml.pref_sumire,
                destinationId = R.id.sumirePreferenceFragment,
                fragmentFactory = { SumirePreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_CUSTOM,
                title = { context -> context.getString(R.string.category_custom_keyboard_title) },
                xmlRes = R.xml.pref_custom,
                destinationId = R.id.customKeyboardPreferenceFragment,
                fragmentFactory = { CustomKeyboardPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_SPLIT,
                title = { it.getString(R.string.split_keyboard_title) },
                xmlRes = R.xml.pref_split_keyboard,
                destinationId = R.id.splitKeyboardPreferenceFragment,
                fragmentFactory = { SplitKeyboardPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_TABLET,
                title = { context -> context.getString(R.string.tablet_preference_category_title) },
                xmlRes = R.xml.pref_tablet,
                destinationId = R.id.tabletPreferenceFragment,
                fragmentFactory = { TabletPreferenceFragment() },
            ),
            SettingTabSpec(
                key = TAB_HARDWARE_KEYBOARD,
                title = { context -> context.getString(R.string.hardware_keyboard_category_title) },
                xmlRes = R.xml.pref_hardware_keyboard,
                destinationId = R.id.hardwareKeyboardPreferenceFragment,
                fragmentFactory = { HardwareKeyboardPreferenceFragment() },
            ),
        )

        return tabs
    }
}

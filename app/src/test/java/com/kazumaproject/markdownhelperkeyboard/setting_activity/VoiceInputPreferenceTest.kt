package com.kazumaproject.markdownhelperkeyboard.setting_activity

import android.content.Context
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.gemma.GemmaTranslationManager
import com.kazumaproject.markdownhelperkeyboard.gemma.runtime.GemmaRuntimeClient
import com.kazumaproject.markdownhelperkeyboard.ime_service.ImePreferencesSnapshot
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.VoiceInputLanguageMode
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.VoiceInputSpaceReplacement
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.VoiceInputUiStyle
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.keyboardSettingsDestination
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_selection.getKeyboardDisplayName
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceInputPreferenceTest {
    private lateinit var context: Context
    private val keys = listOf(
        AppPreference.VOICE_INPUT_SPACE_REPLACEMENT_ENABLED_KEY,
        AppPreference.VOICE_INPUT_SPACE_REPLACEMENT_KEY,
        AppPreference.VOICE_INPUT_SPACE_CUSTOM_TEXT_KEY,
        AppPreference.VOICE_INPUT_ENGINE_KEY,
        AppPreference.VOICE_INPUT_MODEL_KEY,
        AppPreference.VOICE_INPUT_BACKEND_KEY,
        AppPreference.VOICE_INPUT_UI_STYLE_KEY,
        AppPreference.VOICE_INPUT_CONTINUOUS_LISTENING_KEY,
        AppPreference.VOICE_INPUT_READING_CANDIDATES_ENABLED_KEY,
        AppPreference.VOICE_INPUT_KEYBOARD_AUTO_START_KEY,
        AppPreference.VOICE_INPUT_SWITCH_LANGUAGE_ON_KEY_PRESS_KEY,
        AppPreference.VOICE_INPUT_SHOW_LANGUAGE_SELECTOR_KEY,
        AppPreference.VOICE_INPUT_LANGUAGE_KEY,
        AppPreference.VOICE_INPUT_QUICK_LANGUAGES_KEY,
        AppPreference.VOICE_INPUT_LANGUAGE_MODE_KEY,
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @After
    fun tearDown() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    @Test
    fun defaultsPersistAndSnapshotRestoresFromBackup() {
        assertFalse(AppPreference.voice_input_settings.enabled)
        assertEquals(VoiceInputSpaceReplacement.REMOVE, AppPreference.voice_input_settings.replacement)
        assertEquals(VoiceInputUiStyle.BAR, AppPreference.voice_input_settings.uiStyle)
        assertTrue(AppPreference.voice_input_settings.continuousListening)
        assertTrue(AppPreference.voice_input_settings.readingCandidatesEnabled)
        assertTrue(AppPreference.voice_input_settings.voiceKeyboardAutoStart)
        assertTrue(AppPreference.voice_input_settings.switchLanguageOnDifferentKeyPress)
        assertTrue(AppPreference.voice_input_settings.showLanguageSelector)
        assertEquals("ja-JP", AppPreference.voice_input_settings.preferredLanguage)
        assertEquals(listOf("ja-JP", "en-US"), AppPreference.voice_input_settings.quickLanguages)
        assertEquals(VoiceInputLanguageMode.FOLLOW_KEYBOARD_MODE, AppPreference.voice_input_settings.languageMode)
        AppPreference.voice_input_space_replacement_enabled = true
        AppPreference.voice_input_space_replacement = "custom"
        AppPreference.voice_input_space_custom_text = " ・ "
        AppPreference.voice_input_ui_style = "overlay"
        AppPreference.voice_input_continuous_listening = false
        AppPreference.voice_input_reading_candidates_enabled = false
        AppPreference.voice_input_keyboard_auto_start = false
        AppPreference.voice_input_switch_language_on_key_press = false
        AppPreference.voice_input_show_language_selector = false
        AppPreference.voice_input_language = "ko-KR"
        AppPreference.voice_input_quick_languages = "ko-KR,ja-JP,en-GB"
        AppPreference.voice_input_language_mode = VoiceInputLanguageMode.FIXED_VOICE_LANGUAGE.preferenceValue
        val expected = AppPreference.voice_input_settings
        assertEquals(expected, ImePreferencesSnapshot.from(AppPreference).voiceInputSettings)
        val backup = AppPreference.exportAllToJson()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.importAllFromJson(backup)
        AppPreference.init(context)
        assertEquals(expected, AppPreference.voice_input_settings)
        AppPreference.voice_input_space_replacement_enabled = false
        assertEquals(expected.copy(enabled = false), AppPreference.voice_input_settings)
        AppPreference.voice_input_space_replacement = "unknown"
        assertEquals(VoiceInputSpaceReplacement.REMOVE, AppPreference.voice_input_settings.replacement)
    }

    @Test
    fun voiceModelSelectionSurvivesBackupWithoutChangingTranslation() {
        AppPreference.gemma_translation_model_path_preference = "/models/translation.gguf"
        AppPreference.voice_input_engine = "ai"
        AppPreference.voice_input_model = "/models/audio.litertlm"
        AppPreference.voice_input_backend = "gpu_if_available"
        val expected = AppPreference.voice_input_settings
        assertEquals(expected, ImePreferencesSnapshot.from(AppPreference).voiceInputSettings)
        val backup = AppPreference.exportAllToJson()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.importAllFromJson(backup)
        AppPreference.init(context)
        assertEquals(expected, AppPreference.voice_input_settings)
        assertEquals("/models/translation.gguf", AppPreference.gemma_translation_model_path_preference)
        AppPreference.voice_input_engine = "system"
        assertEquals("/models/audio.litertlm", AppPreference.voice_input_settings.modelPath)
    }

    @Test
    fun voiceProjectorSelectionDoesNotAutoSelectTranslationModel() = runBlocking {
        val modelDirectory = File(requireNotNull(context.getExternalFilesDir(null)), "gemma").apply { mkdirs() }
        val voiceModel = File.createTempFile("voice-model-", ".gguf", modelDirectory)
        try {
            AppPreference.gemma_translation_model_path_preference = ""
            val manager = GemmaTranslationManager(context, AppPreference, GemmaRuntimeClient(context))

            manager.selectProjectorForModel(voiceModel.absolutePath, "")

            assertEquals("", AppPreference.gemma_translation_model_path_preference)
        } finally {
            voiceModel.delete()
        }
    }

    @Test
    fun bothEntryPointsAndSearchOpenTheSharedScreenWithDependencies() {
        val tab = SettingTabRegistry.createTabs().single { it.key == SettingTabRegistry.TAB_VOICE_INPUT }
        assertEquals(R.xml.pref_voice_input, tab.xmlRes)
        assertEquals(R.id.voiceInputPreferenceFragment, tab.destinationId)
        assertTrue(tab.fragmentFactory() is VoiceInputPreferenceFragment)
        val category = SettingDestinations.categories(context).single { it.category == SettingCategory.VOICE_INPUT }
        assertEquals(tab.destinationId, SettingDestinations.destinationId(category.destination))
        for (scope in SettingSearchScope.entries) {
            val results = SettingSearchIndex.searchable(context, scope)
            for (key in keys) {
                val item = results.single { it.key == key }
                assertEquals(SettingCategory.VOICE_INPUT, item.category)
                assertEquals(tab.destinationId, SettingDestinations.destinationId(item.destination))
                assertEquals(key, SettingDestinations.highlightPreferenceKey(item.destination))
                assertTrue(item.destination is SettingDestinationType.NavDestination)
                if (scope == SettingSearchScope.LEGACY_TABS) {
                    assertTrue(requireNotNull(item.legacyTarget).relatedPreferenceKeys.containsAll(keys))
                }
            }
            assertTrue(SettingSearchIndex.search(context, results, "voice").any { it.key in keys })
        }
        val candidates = SettingDestinations.frequentCandidates(context)
        assertTrue(candidates.map { it.key }.containsAll(keys))
        assertEquals(R.id.voiceInputPreferenceFragment, keyboardSettingsDestination(KeyboardType.VOICE))
        assertTrue(context.getKeyboardDisplayName(KeyboardType.VOICE).isNotBlank())
        assertTrue(FrequentSettingFilters.filters(context, candidates).any { it.category == SettingCategory.VOICE_INPUT })
    }

    @Test
    fun preferenceWidgetsRespectEnablementAndRetainSelectionAcrossOffOn() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(androidx.appcompat.R.style.Theme_AppCompat)
        val activity = controller.create().get()
        val fragment = VoiceInputPreferenceFragment()
        activity.supportFragmentManager.beginTransaction().add(fragment, "voice").commitNow()
        fragment.setPreferencesFromResource(R.xml.pref_voice_input, null)
        val ready = VoiceInputPreferenceFragment::class.java.getDeclaredMethod(
            "onPreferencesReady", Bundle::class.java, String::class.java,
        ).apply { isAccessible = true }
        fragment.preferenceScreen.onAttached()
        ready.invoke(fragment, null, null)
        val enabled = fragment.findPreference<SwitchPreferenceCompat>(keys[0])!!
        val replacement = fragment.findPreference<ListPreference>(keys[1])!!
        val custom = fragment.findPreference<EditTextPreference>(keys[2])!!
        assertFalse(enabled.isChecked)
        assertEquals("remove", replacement.value)
        assertFalse(replacement.isEnabled)
        assertFalse(custom.isEnabled)
        assertTrue(enabled.callChangeListener(true))
        enabled.isChecked = true
        assertTrue(replacement.isEnabled)
        assertFalse(custom.isEnabled)
        assertTrue(replacement.callChangeListener("custom"))
        replacement.value = "custom"
        assertTrue(custom.isEnabled)
        custom.text = " ・ "
        assertTrue(custom.summary.toString().contains(" ・ "))
        assertTrue(enabled.callChangeListener(false))
        enabled.isChecked = false
        assertFalse(replacement.isEnabled)
        assertFalse(custom.isEnabled)
        assertEquals("custom", replacement.value)
        assertEquals(" ・ ", custom.text)
        assertTrue(enabled.callChangeListener(true))
        enabled.isChecked = true
        assertTrue(custom.isEnabled)
        assertTrue(replacement.callChangeListener("comma"))
        replacement.value = "comma"
        assertFalse(custom.isEnabled)

        val showSelector = fragment.findPreference<SwitchPreferenceCompat>(AppPreference.VOICE_INPUT_SHOW_LANGUAGE_SELECTOR_KEY)!!
        val languagePref = fragment.findPreference<ListPreference>(AppPreference.VOICE_INPUT_LANGUAGE_KEY)!!
        val quickPref = fragment.findPreference<androidx.preference.Preference>(AppPreference.VOICE_INPUT_QUICK_LANGUAGES_KEY)!!
        val modePref = fragment.findPreference<ListPreference>(AppPreference.VOICE_INPUT_LANGUAGE_MODE_KEY)!!
        assertTrue(showSelector.isChecked)
        assertEquals("ja-JP", languagePref.value)
        assertTrue(quickPref.summary.toString().contains("EN"))
        assertEquals(VoiceInputLanguageMode.FOLLOW_KEYBOARD_MODE.preferenceValue, modePref.value)
        assertTrue(showSelector.callChangeListener(false))
        assertFalse(AppPreference.voice_input_show_language_selector)
        assertTrue(languagePref.callChangeListener("en-GB"))
        assertEquals("en-GB", AppPreference.voice_input_language)
        assertTrue(languagePref.summary.toString().contains("English (UK)") || languagePref.summary.toString().contains("イギリス"))
        assertTrue(modePref.callChangeListener(VoiceInputLanguageMode.FIXED_VOICE_LANGUAGE.preferenceValue))
        assertEquals(VoiceInputLanguageMode.FIXED_VOICE_LANGUAGE.preferenceValue, AppPreference.voice_input_language_mode)
        // Verify quick-languages dialog cleanup on destroyView without leaking window.
        quickPref.performClick()
        val dialogField = VoiceInputPreferenceFragment::class.java.getDeclaredField("quickLanguagesDialog").apply { isAccessible = true }
        val dialog = dialogField.get(fragment) as? androidx.appcompat.app.AlertDialog
        assertNotNull(dialog)
        assertTrue(dialog!!.isShowing)
        fragment.releaseTransientLanguageUi()
        assertFalse(dialog.isShowing)
        assertNull(dialogField.get(fragment))
        // Also verify supportCheckRecognizer and controller.destroy() clean up without leaking.
        val recognizerField = VoiceInputPreferenceFragment::class.java
            .getDeclaredField("supportCheckRecognizer")
            .apply { isAccessible = true }
        val mockRecognizer = org.mockito.Mockito.mock(android.speech.SpeechRecognizer::class.java)
        recognizerField.set(fragment, mockRecognizer)
        quickPref.performClick()
        val dialog2 = dialogField.get(fragment) as? androidx.appcompat.app.AlertDialog
        assertNotNull(dialog2)
        assertTrue(dialog2!!.isShowing)
        controller.destroy()
        assertFalse(dialog2.isShowing)
        assertNull(dialogField.get(fragment))
        assertNull(recognizerField.get(fragment))
        org.mockito.Mockito.verify(mockRecognizer, org.mockito.Mockito.times(1)).destroy()
    }
}

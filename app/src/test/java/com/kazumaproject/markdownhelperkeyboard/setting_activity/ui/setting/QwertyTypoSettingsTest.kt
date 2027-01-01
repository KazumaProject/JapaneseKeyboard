package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.view.ContextThemeWrapper
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.ImePreferencesSnapshot
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QwertyTypoSettingsTest {

    private lateinit var context: Context
    private val enKey = "enable_typo_correction_qwerty_english_keyboard_preference"

    @Before
    fun setUp() {
        context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext<Context>(),
            R.style.Theme_MarkdownKeyboard,
        )
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @Test
    fun englishCorrectionSharesExistingPreferenceAcrossScreensAndIme() {
        fun toggle(xmlRes: Int): SwitchPreferenceCompat = PreferenceManager(context).run {
            val screen = inflateFromResource(context, xmlRes, null)
            setPreferences(screen)
            screen.onAttached()
            requireNotNull(screen.findPreference<SwitchPreferenceCompat>(enKey))
        }

        assertFalse(ImePreferencesSnapshot.from(AppPreference).enableTypoCorrectionQwertyEnglishKeyboardPreference)
        val optimization = toggle(R.xml.pref_optimization)
        assertFalse(optimization.isChecked)
        optimization.isChecked = true
        assertTrue(ImePreferencesSnapshot.from(AppPreference).enableTypoCorrectionQwertyEnglishKeyboardPreference)
        val backup = AppPreference.exportAllToJson()

        val english = toggle(R.xml.pref_qwerty_english)
        assertTrue(english.isChecked)
        english.isChecked = false
        assertFalse(toggle(R.xml.pref_conversion_engine).isChecked)
        AppPreference.importAllFromJson(backup)
        assertTrue(toggle(R.xml.pref_conversion_engine).isChecked)
    }

    @Test
    fun englishCorrectionIsSearchableInBothSettingsLayouts() {
        val jaConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.JAPANESE) }
        val jaContext = context.createConfigurationContext(jaConfig)
        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val index = SettingSearchIndex.searchable(jaContext, scope)
            val results = SettingSearchIndex.search(jaContext, index, "英語 QWERTY")
            assertTrue("Missing $enKey in $scope", results.any { it.key == enKey })
        }
        assertTrue(SettingDestinations.frequentCandidates(context).any { it.key == enKey })
    }
}

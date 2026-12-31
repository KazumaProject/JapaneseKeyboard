package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.view.ContextThemeWrapper
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.ImePreferencesSnapshot
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
    private val roKey = "enable_typo_correction_qwerty_romaji_keyboard_preference"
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
    fun defaultsSnapshotAndBackupRoundTrip() {
        assertTrue(AppPreference.enable_typo_correction_qwerty_romaji_keyboard_preference)
        assertFalse(AppPreference.enable_typo_correction_qwerty_english_keyboard_preference)
        val initialSnapshot = ImePreferencesSnapshot.from(AppPreference)
        assertTrue(initialSnapshot.enableTypoCorrectionQwertyRomajiKeyboardPreference)
        assertFalse(initialSnapshot.enableTypoCorrectionQwertyEnglishKeyboardPreference)

        AppPreference.enable_typo_correction_qwerty_romaji_keyboard_preference = false
        AppPreference.enable_typo_correction_qwerty_english_keyboard_preference = true
        val backup = AppPreference.exportAllToJson()

        AppPreference.enable_typo_correction_qwerty_romaji_keyboard_preference = true
        AppPreference.enable_typo_correction_qwerty_english_keyboard_preference = false
        AppPreference.importAllFromJson(backup)
        assertFalse(AppPreference.enable_typo_correction_qwerty_romaji_keyboard_preference)
        assertTrue(AppPreference.enable_typo_correction_qwerty_english_keyboard_preference)

        AppPreference.importAllFromJson("{\"entries\":[]}")
        assertTrue(AppPreference.enable_typo_correction_qwerty_romaji_keyboard_preference)
        assertFalse(AppPreference.enable_typo_correction_qwerty_english_keyboard_preference)
    }

    private fun saveDisabledLegacyCorrectionSettings() {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .remove(roKey)
            .putBoolean("enable_smart_japanese_correction_preference", false)
            .putBoolean("enable_typo_correction_japanese_flick_keyboard_preference", false)
            .putBoolean("omission_search_preference", false)
            .putBoolean("enable_joint_ime_reranker_preference", false)
            .putBoolean(enKey, true)
            .commit()
    }

    @Test
    fun disabledLegacyCorrectionsStayOffAfterUpgradeAndRestore() {
        saveDisabledLegacyCorrectionSettings()
        val legacyBackup = AppPreference.exportAllToJson()
        fun checkMigratedSettings() {
            val snapshot = ImePreferencesSnapshot.from(AppPreference)
            assertEquals(!CandidateRerankerProvider.isSupported, snapshot.enableTypoCorrectionQwertyRomajiKeyboardPreference)
            assertTrue(snapshot.enableTypoCorrectionQwertyEnglishKeyboardPreference)
            if (CandidateRerankerProvider.isSupported) {
                val screen = PreferenceManager(context).inflateFromResource(context, R.xml.pref_optimization, null)
                assertFalse(screen.findPreference<SwitchPreferenceCompat>(roKey)!!.isChecked)
            }
        }
        AppPreference.init(context)
        checkMigratedSettings()
        AppPreference.enable_typo_correction_qwerty_romaji_keyboard_preference = true
        AppPreference.importAllFromJson(legacyBackup)
        checkMigratedSettings()
    }

    @Test
    fun upgradePreservesExplicitRomajiChoiceAndDefaultForPartiallyEnabledCorrections() {
        saveDisabledLegacyCorrectionSettings()
        AppPreference.enable_typo_correction_qwerty_romaji_keyboard_preference = true
        AppPreference.init(context)
        assertTrue(AppPreference.enable_typo_correction_qwerty_romaji_keyboard_preference)

        saveDisabledLegacyCorrectionSettings()
        AppPreference.omission_search_preference = true
        AppPreference.init(context)
        assertTrue(AppPreference.enable_typo_correction_qwerty_romaji_keyboard_preference)

        AppPreference.enable_typo_correction_qwerty_romaji_keyboard_preference = false
        AppPreference.init(context)
        assertFalse(AppPreference.enable_typo_correction_qwerty_romaji_keyboard_preference)
    }

    @Test
    fun togglesPresentInNewAndLegacySettingsXmls() {
        fun inflate(xmlRes: Int) = PreferenceManager(context).run {
            inflateFromResource(context, xmlRes, null).also {
                setPreferences(it)
                it.onAttached()
            }
        }

        val opt = inflate(R.xml.pref_optimization)
        assertNotNull(opt.findPreference<SwitchPreferenceCompat>(roKey))
        assertNotNull(opt.findPreference<SwitchPreferenceCompat>(enKey))
        assertTrue(opt.findPreference<SwitchPreferenceCompat>(roKey)!!.isChecked)
        assertFalse(opt.findPreference<SwitchPreferenceCompat>(enKey)!!.isChecked)

        val en = inflate(R.xml.pref_qwerty_english)
        assertNotNull(en.findPreference<SwitchPreferenceCompat>(enKey))

        val ro = inflate(R.xml.pref_qwerty_romaji)
        assertNotNull(ro.findPreference<SwitchPreferenceCompat>(roKey))

        val legacy = inflate(R.xml.pref_conversion_engine)
        assertNotNull(legacy.findPreference<SwitchPreferenceCompat>(roKey))
        assertNotNull(legacy.findPreference<SwitchPreferenceCompat>(enKey))
    }

    @Test
    fun searchableInJapaneseAndEnglishAcrossNewAndLegacyScopes() {
        val jaConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.JAPANESE) }
        val jaContext = context.createConfigurationContext(jaConfig)
        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val jaIndex = SettingSearchIndex.searchable(jaContext, scope)
            assertEquals(
                "Visibility mismatch for $roKey in $scope",
                CandidateRerankerProvider.isSupported,
                jaIndex.any { it.key == roKey },
            )
            assertTrue("Missing $enKey in $scope", jaIndex.any { it.key == enKey })
            val masterKey = "enable_smart_japanese_correction_preference"
            val summaryId = if (CandidateRerankerProvider.isSupported) {
                R.string.enable_smart_japanese_correction_preference_summary
            } else {
                R.string.enable_smart_japanese_correction_preference_summary_lite
            }
            assertEquals(jaContext.getString(summaryId), jaIndex.single { it.key == masterKey }.summary)
            if (!CandidateRerankerProvider.isSupported) {
                assertFalse(SettingSearchIndex.search(jaContext, jaIndex, "ローマ字 QWERTY 補正").any { it.key == masterKey })
            }
            if (CandidateRerankerProvider.isSupported) {
                assertTrue(SettingSearchIndex.search(jaContext, jaIndex, "QWERTY（ローマ字）").any { it.key == roKey })
                assertTrue(SettingSearchIndex.search(jaContext, jaIndex, "ローマ字 QWERTY").any { it.key == roKey })
            }
            assertTrue(SettingSearchIndex.search(jaContext, jaIndex, "英語 QWERTY").any { it.key == enKey })
        }
        assertEquals(
            CandidateRerankerProvider.isSupported,
            SettingDestinations.frequentCandidates(context).any { it.key == roKey },
        )
        assertTrue(SettingDestinations.frequentCandidates(context).any { it.key == enKey })
        if (CandidateRerankerProvider.isSupported) {
            assertEquals(
                "enable_typo_correction_qwerty_romaji_keyboard_preference",
                SettingSearchIndex.searchable(jaContext, SettingSearchScope.NEW_HOME).first { it.key == roKey }.key,
            )
        }
    }

    @Test
    fun twelveKeyFlickAndCorrectionSummaryLabelsAreClearAndSearchable() {
        val jaConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.JAPANESE) }
        val jaContext = context.createConfigurationContext(jaConfig)
        val flickKey = "enable_typo_correction_japanese_flick_keyboard_preference"

        assertEquals(
            "12キーフリックの入力ミスを補正",
            jaContext.getString(R.string.enable_typo_correction_japanese_flick_keyboard_preference_title),
        )
        val fullSummary = jaContext.getString(R.string.settings_engine_correction_summary)
        assertTrue(fullSummary.contains("12キーフリック"))
        assertTrue(fullSummary.contains("ローマ字 QWERTY"))
        val liteSummary = jaContext.getString(R.string.settings_engine_correction_summary_lite)
        assertTrue(liteSummary.contains("12キーフリック"))
        assertFalse(liteSummary.contains("ローマ字 QWERTY"))

        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val jaIndex = SettingSearchIndex.searchable(jaContext, scope)
            assertTrue(SettingSearchIndex.search(jaContext, jaIndex, "12キーフリック").any { it.key == flickKey })
            assertTrue(SettingSearchIndex.search(jaContext, jaIndex, "日本語フリック").any { it.key == flickKey })
        }
    }
}

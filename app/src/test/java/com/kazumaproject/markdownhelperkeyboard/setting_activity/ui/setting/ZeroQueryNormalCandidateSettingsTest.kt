package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.ImePreferencesSnapshot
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ZeroQueryNormalCandidateSettingsTest {
    private lateinit var context: Context
    private val key = AppPreference.ZERO_QUERY_DISPLAY_AS_NORMAL_CANDIDATE_KEY

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @Test
    fun defaultsToTrueAndSnapshotReadsTheSharedSetting() {
        assertTrue(AppPreference.zero_query_display_as_normal_candidate_preference)
        assertTrue(ImePreferencesSnapshot.from(AppPreference).zeroQueryDisplayAsNormalCandidate)

        PreferenceManager.getDefaultSharedPreferences(context).edit().putBoolean(key, false).commit()
        assertFalse(AppPreference.zero_query_display_as_normal_candidate_preference)
        assertFalse(ImePreferencesSnapshot.from(AppPreference).zeroQueryDisplayAsNormalCandidate)

        AppPreference.zero_query_display_as_normal_candidate_preference = true
        assertTrue(PreferenceManager.getDefaultSharedPreferences(context).getBoolean(key, false))
    }

    @Test
    fun preferenceLivesUnderPredictionCategoryWithZeroQueryDependency() {
        val manager = PreferenceManager(context)
        val screen = manager.inflateFromResource(context, R.xml.pref_conversion_engine, null)
        manager.setPreferences(screen)
        screen.onAttached()

        val parentSwitch = screen.findPreference<SwitchPreferenceCompat>("zero_query_suggestion_preference")!!
        val normalStyleSwitch = screen.findPreference<SwitchPreferenceCompat>(key)!!
        assertEquals("settings_engine_prediction", normalStyleSwitch.parent?.key)
        assertEquals("zero_query_suggestion_preference", normalStyleSwitch.dependency)
        assertTrue(normalStyleSwitch.isChecked)
        assertFalse(normalStyleSwitch.isEnabled)

        parentSwitch.isChecked = true
        assertTrue(normalStyleSwitch.isEnabled)

        val candidateConversionScreen = manager.inflateFromResource(context, R.xml.pref_candidate_conversion, null)
        assertNotNull(
            candidateConversionScreen.findPreference<Preference>(
                "setting_route_canonical_settings_engine_prediction"
            )
        )
    }

    @Test
    fun searchableFromBothSettingsAndAvailableForFrequentSettings() {
        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val matches = SettingSearchIndex.searchable(context, scope).filter { it.key == key }
            assertEquals(1, matches.size)
            assertEquals(
                R.id.conversionEnginePreferenceFragment,
                SettingDestinations.destinationId(matches.single().destination),
            )
        }
        assertTrue(SettingDestinations.frequentCandidates(context).any { it.key == key })
    }

    @Test
    fun backupRestoresTheSettingAndOlderBackupsKeepTheDefault() {
        AppPreference.zero_query_display_as_normal_candidate_preference = false
        val backup = AppPreference.exportAllToJson()
        AppPreference.zero_query_display_as_normal_candidate_preference = true
        AppPreference.importAllFromJson(backup)
        assertFalse(AppPreference.zero_query_display_as_normal_candidate_preference)

        AppPreference.importAllFromJson("{\"entries\":[]}")
        assertTrue(AppPreference.zero_query_display_as_normal_candidate_preference)
    }
}

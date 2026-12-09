package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.ImePreferencesSnapshot
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CandidateFullscreenButtonSettingsTest {
    private lateinit var context: Context
    private val key = AppPreference.CANDIDATE_FULLSCREEN_BUTTON_VISIBILITY_KEY

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @Test
    fun defaultsToOnAndSnapshotReadsTheSharedSetting() {
        assertTrue(AppPreference.candidate_fullscreen_button_visibility_preference)
        assertTrue(ImePreferencesSnapshot.from(AppPreference).candidateFullscreenButtonVisibility)

        PreferenceManager.getDefaultSharedPreferences(context).edit().putBoolean(key, false).commit()
        assertFalse(AppPreference.candidate_fullscreen_button_visibility_preference)
        assertFalse(ImePreferencesSnapshot.from(AppPreference).candidateFullscreenButtonVisibility)

        AppPreference.candidate_fullscreen_button_visibility_preference = true
        assertTrue(PreferenceManager.getDefaultSharedPreferences(context).getBoolean(key, false))
    }

    @Test
    fun preferenceLivesInCandidateDisplayScreenWithDefaultChecked() {
        val manager = PreferenceManager(context)
        val screen = manager.inflateFromResource(context, R.xml.pref_candidate_display, null)
        manager.setPreferences(screen)
        screen.onAttached()

        val preference = screen.findPreference<SwitchPreferenceCompat>(key)!!
        assertTrue(preference.isChecked)
        preference.isChecked = false
        assertFalse(AppPreference.candidate_fullscreen_button_visibility_preference)
    }

    @Test
    fun searchableFromBothSettingsAndAvailableForFrequentSettings() {
        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val matches = SettingSearchIndex.searchable(context, scope).filter { it.key == key }
            assertEquals(1, matches.size)
            assertEquals(
                R.id.candidateDisplayPreferenceFragment,
                SettingDestinations.destinationId(matches.single().destination),
            )
        }
        assertTrue(SettingDestinations.frequentCandidates(context).any { it.key == key })
    }

    @Test
    fun backupRestoresTheSettingAndOlderBackupsKeepTheDefault() {
        AppPreference.candidate_fullscreen_button_visibility_preference = false
        val backup = AppPreference.exportAllToJson()
        AppPreference.candidate_fullscreen_button_visibility_preference = true
        AppPreference.importAllFromJson(backup)
        assertFalse(AppPreference.candidate_fullscreen_button_visibility_preference)

        AppPreference.importAllFromJson("{\"entries\":[]}")
        assertTrue(AppPreference.candidate_fullscreen_button_visibility_preference)
    }
}

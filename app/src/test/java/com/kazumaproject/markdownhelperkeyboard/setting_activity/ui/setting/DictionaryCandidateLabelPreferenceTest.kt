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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DictionaryCandidateLabelPreferenceTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @Test
    fun dictionaryCandidateLabelsDefaultToOffAndPersist() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)

        assertFalse(AppPreference.show_dictionary_candidate_labels_preference)
        assertFalse(ImePreferencesSnapshot.from(AppPreference).showDictionaryCandidateLabels)

        AppPreference.show_dictionary_candidate_labels_preference = true

        assertTrue(
            preferences.getBoolean(SHOW_DICTIONARY_CANDIDATE_LABELS_KEY, false)
        )
        assertTrue(AppPreference.show_dictionary_candidate_labels_preference)
        assertTrue(ImePreferencesSnapshot.from(AppPreference).showDictionaryCandidateLabels)
    }

    @Test
    fun bothSearchesOpenTheCandidateDisplaySwitch() {
        val key = SHOW_DICTIONARY_CANDIDATE_LABELS_KEY
        val manager = PreferenceManager(context)
        val dictionary = manager.inflateFromResource(context, R.xml.pref_dictionary, null)
        assertTrue(dictionary.findPreference<Preference>("setting_route_candidate_display") != null)
        assertNull(dictionary.findPreference<Preference>(key))
        val screen = manager.inflateFromResource(context, R.xml.pref_candidate_display, null)
        val switch = requireNotNull(screen.findPreference<SwitchPreferenceCompat>(key))
        assertFalse(switch.isChecked)
        switch.isChecked = true
        assertTrue(ImePreferencesSnapshot.from(AppPreference).showDictionaryCandidateLabels)

        for (scope in SettingSearchScope.entries) {
            val result = SettingSearchIndex.searchable(context, scope).single { it.key == key }
            assertEquals(SettingCategory.CANDIDATE_CONVERSION, result.category)
            assertEquals(
                SettingDestinationType.NavDestination(R.id.candidateDisplayPreferenceFragment, key),
                result.destination,
            )
            assertNull(result.legacyTarget)
        }
    }

    private companion object {
        const val SHOW_DICTIONARY_CANDIDATE_LABELS_KEY =
            "show_dictionary_candidate_labels_preference"
    }
}

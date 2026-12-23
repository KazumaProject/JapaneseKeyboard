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
    private val toggleKey = AppPreference.ZERO_QUERY_TOGGLE_VISIBILITY_KEY
    private val particlePunctKey = AppPreference.ZERO_QUERY_INCLUDE_PARTICLES_AND_PUNCTUATION_KEY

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
    fun bothScreensShareTheToggleImmediatelyAfterTheStyleSetting() {
        val legacy = SettingTabRegistry.createTabs().single { it.key == SettingTabRegistry.TAB_CONVERSION_ENGINE }
        assertEquals(R.xml.pref_conversion_engine, legacy.xmlRes)
        assertEquals(R.id.conversionEnginePreferenceFragment, legacy.destinationId)

        val manager = PreferenceManager(context)
        val screen = manager.inflateFromResource(context, R.xml.pref_conversion_engine, null)
        manager.setPreferences(screen)
        screen.onAttached()
        val parent = screen.findPreference<SwitchPreferenceCompat>("zero_query_suggestion_preference")!!
        val style = screen.findPreference<SwitchPreferenceCompat>(key)!!
        val toggle = screen.findPreference<SwitchPreferenceCompat>(toggleKey)!!
        val group = toggle.parent!!
        assertEquals("settings_engine_prediction", group.key)
        val keys = (0 until group.preferenceCount).map { group.getPreference(it).key }
        assertEquals(keys.indexOf(key) + 1, keys.indexOf(toggleKey))
        assertTrue(toggle.isChecked)
        assertFalse(toggle.isEnabled)
        parent.isChecked = true
        style.isChecked = false
        assertTrue(toggle.isEnabled)
        toggle.isChecked = false
        assertFalse(ImePreferencesSnapshot.from(AppPreference).zeroQueryToggleEnabled)
        assertTrue(parent.isChecked)
        parent.isChecked = false
        assertFalse(toggle.isEnabled)
        parent.isChecked = true
        assertFalse(toggle.isChecked)
        assertTrue(toggle.isEnabled)
    }

    @Test
    fun toggleIsSearchableAndBackedUpIndependentlyOfStyle() {
        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val index = SettingSearchIndex.searchable(context, scope)
            val result = index.single { it.key == toggleKey }
            assertTrue(SettingSearchIndex.search(context, index, "後続語 アイコン").any { it.key == toggleKey })
            assertEquals(R.id.conversionEnginePreferenceFragment, SettingDestinations.destinationId(result.destination))
        }
        assertTrue(SettingDestinations.frequentCandidates(context).any { it.key == toggleKey })
        assertTrue(ImePreferencesSnapshot.from(AppPreference).zeroQueryToggleEnabled)
        AppPreference.zero_query_toggle_visibility_preference = false
        val backup = AppPreference.exportAllToJson()
        AppPreference.zero_query_toggle_visibility_preference = true
        AppPreference.importAllFromJson(backup)
        assertFalse(AppPreference.zero_query_toggle_visibility_preference)
        assertTrue(AppPreference.zero_query_display_as_normal_candidate_preference)
        AppPreference.importAllFromJson("{\"entries\":[]}")
        assertTrue(AppPreference.zero_query_toggle_visibility_preference)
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

    @Test
    fun particlesAndPunctuationPreferenceIsDependentSearchableAndBackedUp() {
        assertTrue(AppPreference.zero_query_include_particles_and_punctuation_preference)
        assertTrue(ImePreferencesSnapshot.from(AppPreference).zeroQueryIncludeParticlesAndPunctuation)

        val manager = PreferenceManager(context)
        val screen = manager.inflateFromResource(context, R.xml.pref_conversion_engine, null)
        manager.setPreferences(screen)
        screen.onAttached()

        val parent = screen.findPreference<SwitchPreferenceCompat>("zero_query_suggestion_preference")!!
        val ppSwitch = screen.findPreference<SwitchPreferenceCompat>(particlePunctKey)!!
        val group = ppSwitch.parent!!
        assertEquals("settings_engine_prediction", group.key)
        assertEquals("zero_query_suggestion_preference", ppSwitch.dependency)
        val keys = (0 until group.preferenceCount).map { group.getPreference(it).key }
        assertEquals(keys.indexOf(toggleKey) + 1, keys.indexOf(particlePunctKey))
        assertTrue(ppSwitch.isChecked)
        assertFalse(ppSwitch.isEnabled)
        parent.isChecked = true
        assertTrue(ppSwitch.isEnabled)

        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val index = SettingSearchIndex.searchable(context, scope)
            val result = index.single { it.key == particlePunctKey }
            assertTrue(SettingSearchIndex.search(context, index, "後続語 助詞").any { it.key == particlePunctKey })
            assertTrue(SettingSearchIndex.search(context, index, "句読点").any { it.key == particlePunctKey })
            assertEquals(R.id.conversionEnginePreferenceFragment, SettingDestinations.destinationId(result.destination))
        }
        assertTrue(SettingDestinations.frequentCandidates(context).any { it.key == particlePunctKey })

        AppPreference.zero_query_include_particles_and_punctuation_preference = false
        assertFalse(ImePreferencesSnapshot.from(AppPreference).zeroQueryIncludeParticlesAndPunctuation)
        val backup = AppPreference.exportAllToJson()
        AppPreference.zero_query_include_particles_and_punctuation_preference = true
        AppPreference.importAllFromJson(backup)
        assertFalse(AppPreference.zero_query_include_particles_and_punctuation_preference)

        AppPreference.importAllFromJson("{\"entries\":[]}")
        assertTrue(AppPreference.zero_query_include_particles_and_punctuation_preference)
    }
}

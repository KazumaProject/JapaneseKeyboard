package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import androidx.preference.ListPreference
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.ImePreferencesSnapshot
import com.kazumaproject.markdownhelperkeyboard.learning.LearningMode
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.learning.SpecialCandidateKind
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
class LearningStrengthPreferenceTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    private fun verifyLearningSwitches(kind: SpecialCandidateKind) {
        val manager = PreferenceManager(context)
        val screen = manager.inflateFromResource(context, R.xml.pref_dictionary, null)
        manager.setPreferences(screen)
        screen.onAttached()
        val parent = requireNotNull(screen.findPreference<SwitchPreferenceCompat>(kind.enabledKey))
        val child = requireNotNull(screen.findPreference<SwitchPreferenceCompat>(kind.standaloneKey))
        val strengthKey = "learn_dictionary_strength_preference"
        assertEquals(screen.findPreference<ListPreference>(strengthKey)!!.parent, parent.parent)
        assertEquals(parent.parent, child.parent)
        assertEquals(parent.order + 1, child.order)
        assertEquals(parent.key, child.dependency)
        assertFalse(parent.isChecked)
        assertTrue(child.isChecked)
        assertFalse(child.isEnabled)
        fun mode() = ImePreferencesSnapshot.from(AppPreference).learningEligibilityPolicy.modes.getValue(kind)
        assertEquals(LearningMode.OFF, mode())
        parent.isChecked = true
        assertEquals(LearningMode.STANDALONE, mode())
        assertTrue(child.isEnabled)
        parent.isEnabled = false
        assertFalse(child.isEnabled)
        parent.isEnabled = true
        child.isChecked = false
        assertEquals(LearningMode.CONTEXT, mode())
        parent.isChecked = false
        assertEquals(LearningMode.OFF, mode())
        parent.isChecked = true
        assertEquals(LearningMode.CONTEXT, mode())
        val policy = ImePreferencesSnapshot.from(AppPreference).learningEligibilityPolicy
        assertTrue(policy.modes.filterKeys { it != kind }.values.all { it == LearningMode.OFF })
        for (scope in SettingSearchScope.entries) {
            val index = SettingSearchIndex.searchable(context, scope)
            for (key in listOf(parent.key, child.key)) {
                val result = index.single { it.key == key }
                assertEquals(SettingCategory.DICTIONARY, result.category)
                val destination = result.destination as SettingDestinationType.NavDestination
                assertEquals(key, destination.highlightPreferenceKey)
                if (scope == SettingSearchScope.LEGACY_TABS) {
                    val related = requireNotNull(result.legacyTarget).relatedPreferenceKeys
                    assertTrue(strengthKey in related)
                    if (key == child.key) assertTrue(parent.key in related)
                }
            }
        }
    }

    @Test
    fun freshInstallDefaultsToMediumAndSyncsLegacyBoolean() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        preferences.edit().clear().commit()

        AppPreference.migrateLearningStrengthPreferenceIfNeeded(isFreshStore = true)

        assertEquals(LearningStrength.MEDIUM, AppPreference.learningStrength)
        assertEquals("medium", AppPreference.learn_dictionary_strength_preference)
        assertTrue(AppPreference.learn_dictionary_preference == true)
        val snapshot = ImePreferencesSnapshot.from(AppPreference)
        assertEquals(LearningStrength.MEDIUM, snapshot.learningStrength)
        assertTrue(snapshot.isLearnDictionaryMode)
    }

    @Test
    fun emojiLearningIsOptInAndSearchableOnBothScreens() {
        verifyLearningSwitches(SpecialCandidateKind.EMOJI)
    }

    @Test
    fun existingUsersMigrateToHighWhenEnabledAndOffWhenDisabled() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)

        // Existing user who explicitly enabled learning
        preferences.edit().clear().putBoolean("learn_dictionary_preference", true).commit()
        AppPreference.migrateLearningStrengthPreferenceIfNeeded(isFreshStore = false)
        assertEquals(LearningStrength.HIGH, AppPreference.learningStrength)
        assertEquals("high", preferences.getString("learn_dictionary_strength_preference", null))

        // Existing user who never toggled learning switch (other keys exist in store)
        preferences.edit().clear().putBoolean("vibration_preference", true).commit()
        AppPreference.migrateLearningStrengthPreferenceIfNeeded(isFreshStore = false)
        assertEquals(LearningStrength.HIGH, AppPreference.learningStrength)
        assertEquals("high", preferences.getString("learn_dictionary_strength_preference", null))

        // Existing user who disabled learning
        preferences.edit().clear().putBoolean("learn_dictionary_preference", false).commit()
        AppPreference.migrateLearningStrengthPreferenceIfNeeded(isFreshStore = false)
        assertEquals(LearningStrength.OFF, AppPreference.learningStrength)
        assertEquals("off", preferences.getString("learn_dictionary_strength_preference", null))
        assertFalse(AppPreference.learn_dictionary_preference == true)
    }

    @Test
    fun emoticonLearningIsOptInAndSearchableOnBothScreens() {
        verifyLearningSwitches(SpecialCandidateKind.EMOTICON)
    }

    @Test
    fun legacyBooleanDisableAlwaysOverridesStoredStrengthForTestCompatibility() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        AppPreference.learn_dictionary_strength_preference = LearningStrength.HIGH.preferenceValue
        assertEquals(LearningStrength.HIGH, AppPreference.learningStrength)

        // Legacy callers / instrumentation tests write only learn_dictionary_preference = false
        preferences.edit().putBoolean("learn_dictionary_preference", false).commit()
        assertEquals(LearningStrength.OFF, AppPreference.learningStrength)
        assertFalse(ImePreferencesSnapshot.from(AppPreference).isLearnDictionaryMode)
        assertEquals(LearningStrength.OFF, ImePreferencesSnapshot.from(AppPreference).learningStrength)

        // Setting a strength via AppPreference re-enables both keys cleanly
        AppPreference.learn_dictionary_strength_preference = LearningStrength.LOW.preferenceValue
        assertEquals(LearningStrength.LOW, AppPreference.learningStrength)
        assertTrue(preferences.getBoolean("learn_dictionary_preference", false))
    }

    @Test
    fun dictionaryPreferenceScreenAndSearchIndexExposeStrengthSettingForNewAndLegacy() {
        val screen = PreferenceManager(context).inflateFromResource(
            context,
            R.xml.pref_dictionary,
            null,
        )
        val strengthPref = screen.findPreference<ListPreference>("learn_dictionary_strength_preference")
        assertNotNull(strengthPref)
        assertEquals(listOf("high", "medium", "low", "off"), strengthPref!!.entryValues.map { it.toString() })

        val newSearch = SettingSearchIndex.searchable(context, SettingSearchScope.NEW_HOME)
        assertEquals(
            SettingCategory.DICTIONARY,
            newSearch.first { it.key == "learn_dictionary_strength_preference" }.category,
        )

        val legacySearch = SettingSearchIndex.searchable(context, SettingSearchScope.LEGACY_TABS)
        assertEquals(
            SettingCategory.DICTIONARY,
            legacySearch.first { it.key == "learn_dictionary_strength_preference" }.category,
        )
    }

    @Test
    fun symbolLearningIsOptInAndSearchableOnBothScreens() {
        verifyLearningSwitches(SpecialCandidateKind.SYMBOL)
    }
}

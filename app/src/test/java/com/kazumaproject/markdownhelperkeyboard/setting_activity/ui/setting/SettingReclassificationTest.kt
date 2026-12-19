package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import androidx.appcompat.view.ContextThemeWrapper
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.preference.SeekBarPreference
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingReclassificationTest {
    private val context: Context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_MarkdownKeyboard)

    @Before fun reset() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        context.getSharedPreferences(CollapsiblePreferenceCategory.STATE_PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit()
        AppPreference.init(context)
    }

    private fun inflate(xml: Int): PreferenceScreen {
        val manager = PreferenceManager(context)
        val screen = manager.inflateFromResource(context, xml, null)
        manager.setPreferences(screen)
        screen.onAttached()
        return screen
    }

    @Test fun categoryOrderAndOwnershipAreStable() {
        val cases = listOf(
            R.xml.pref_common_legacy to listOf("selection", "size", "touch", "editing", "candidates", "clipboard", "symbols", "feedback", "privacy", "app").map { "settings_common_$it" },
            R.xml.pref_theme to listOf("skin", "colors", "text", "background", "corners", "effects").map { "settings_theme_$it" },
            R.xml.pref_conversion_engine to listOf("conversion", "live", "prediction", "dictionaries", "correction", "candidates", "search").map { "settings_engine_$it" },
        )
        cases.forEach { (xml, expected) ->
            val screen = inflate(xml)
            val links = if (xml == R.xml.pref_common_legacy) {
                listOf("setting_route_optimization", "setting_route_nazuna_preferences")
            } else {
                emptyList()
            }
            val items = (0 until screen.preferenceCount).map(screen::getPreference)
            assertEquals(links + expected, items.map { it.key })
            val headings = items.filterIsInstance<CollapsiblePreferenceCategory>()
            assertEquals(expected, headings.map { it.key })
            headings.forEach { assertTrue(it.key, it.isExpanded) }
        }
        val common = inflate(R.xml.pref_common_legacy)
        val theme = inflate(R.xml.pref_theme)
        val engine = inflate(R.xml.pref_conversion_engine)
        val candidate = inflate(R.xml.pref_candidate_display)
        val destinations = mapOf(
            "custom_romaji_preference" to (common to "settings_common_selection"),
            "floating_cursor_enabled" to (common to "settings_common_editing"),
            "composing_guide_text_enabled" to (common to "settings_common_candidates"),
            "inline_suggestion_enabled_preference" to (common to "settings_common_privacy"),
            "composing_guide_text_size_setting" to (theme to "settings_theme_text"),
            "candidate_character_type_labels_preference" to (candidate to null),
            "keyboard_background_image_clear_preference" to (theme to "settings_theme_background"),
            "round_corner_keyboard_preference" to (theme to "settings_theme_corners"),
            "delete_long_press_conversion_behavior" to (engine to "settings_engine_conversion"),
            "live_conversion_preference" to (engine to "settings_engine_live"),
            "zero_query_suggestion_preference" to (engine to "settings_engine_prediction"),
            "conversion_candidates_romaji_enable_preference" to (engine to "settings_engine_candidates"),
            "conversion_beam_width_preference" to (engine to "settings_engine_search"),
        )
        destinations.forEach { (key, expected) -> assertEquals(key, expected.second, expected.first.findPreference<Preference>(key)?.parent?.key) }
        assertNull(theme.findPreference<Preference>("composing_guide_text_size_setting")?.dependency)
        assertNull(candidate.findPreference<Preference>("live_conversion_candidate_yomi_preference")?.dependency)
        assertNull(engine.findPreference<Preference>("delete_long_press_conversion_behavior")?.dependency)
    }

    @Test fun commonShortcutsOpenTheirOwnScreensAndRespectEditionAvailability() {
        val optimization = "setting_route_optimization"
        val nazuna = "setting_route_nazuna_preferences"
        val index = SettingSearchIndex.searchable(context)
        val saved = SettingSearchIndex.destinationsForKeys(context, listOf(optimization, nazuna))
        for (items in listOf(index, saved)) {
            assertEquals(
                SettingDestinationType.NavDestination(R.id.optimizationPreferenceFragment),
                items.single { it.key == optimization }.destination,
            )
            assertEquals(CandidateRerankerProvider.isSupported, items.any { it.key == nazuna })
            if (CandidateRerankerProvider.isSupported) {
                assertEquals(
                    SettingDestinationType.NavDestination(R.id.nazunaPreferenceFragment),
                    items.single { it.key == nazuna }.destination,
                )
            }
        }
    }

    @Test fun searchOnlyListsRerankerControlsAvailableInThisEdition() {
        val keys = setOf(
            "enable_joint_ime_reranker_preference",
            "joint_ime_reranker_style_preference",
            "joint_ime_reranker_threads_preference",
            "joint_ime_reranker_max_candidates_preference",
        )
        val expected = if (CandidateRerankerProvider.isSupported) keys else emptySet()
        for (scope in SettingSearchScope.entries) {
            val results = SettingSearchIndex.searchable(context, scope)
            assertEquals(expected, results.map { it.key }.intersect(keys))
            assertEquals(
                CandidateRerankerProvider.isSupported || AppVariantConfig.hasZenz,
                results.any { it.key == "conversion_key_long_press_ai_conversion_preference" },
            )
        }
    }

    @Test fun sameScreenDependenciesAndSavedValuesSurviveScreenInflation() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean("live_conversion_preference", false).putInt("n_best_preference", 7).commit()
        val screen = inflate(R.xml.pref_conversion_engine)
        val live = screen.findPreference<SwitchPreferenceCompat>("live_conversion_preference")!!
        val length = screen.findPreference<Preference>("live_conversion_start_length_preference")!!
        assertFalse(length.isEnabled)
        live.isChecked = true
        assertTrue(length.isEnabled)
        assertEquals(7, prefs.getInt("n_best_preference", 0))
    }

    @Test fun bothSearchesAndSavedKeysResolveToOneCanonicalEditor() {
        val expected = mapOf(
            "composing_guide_text_size_setting" to R.id.keyboardThemeFragment,
            "round_corner_keyboard_preference" to R.id.keyboardThemeFragment,
            "candidate_character_type_labels_preference" to R.id.candidateDisplayPreferenceFragment,
            "live_conversion_candidate_yomi_preference" to R.id.candidateDisplayPreferenceFragment,
            "candidate_column_preference" to R.id.candidateDisplayPreferenceFragment,
            "show_dictionary_candidate_labels_preference" to R.id.candidateDisplayPreferenceFragment,
            "theme_custom_candidate_item_bg_color" to R.id.candidateDisplayPreferenceFragment,
            "candidate_view_height_landscape_setting_fragment_preference" to R.id.candidateDisplayPreferenceFragment,
            "live_conversion_preference" to R.id.conversionEnginePreferenceFragment,
            "live_conversion_start_length_preference" to R.id.conversionEnginePreferenceFragment,
            "flick_input_only_preference" to R.id.legacyCommonSectionFragment,
            "custom_romaji_preference" to R.id.legacyCommonSectionFragment,
        )
        for (scope in SettingSearchScope.entries) {
            val destinations = SettingSearchIndex.searchable(context, scope)
            expected.forEach { (key, destination) ->
                val matches = destinations.filter { it.key == key }
                assertEquals(key, 1, matches.size)
                assertEquals(key, destination, SettingDestinations.destinationId(matches.single().destination))
            }
        }
        expected.forEach { (key, destination) ->
            val saved = SettingSearchIndex.destinationsForKeys(context, listOf(key)).single()
            assertEquals(destination, SettingDestinations.destinationId(saved.destination))
            assertTrue(saved.destination is SettingDestinationType.NavDestination)
        }
    }

    @Test fun optimizationEditsTheExistingTypingAndLiveConversionPreferences() {
        val engine = inflate(R.xml.pref_conversion_engine)
        val input = inflate(R.xml.pref_input_flick)
        val liveKey = "live_conversion_preference"
        val lengthKey = "live_conversion_start_length_preference"
        val flickKey = "flick_input_only_preference"
        engine.findPreference<SeekBarPreference>(lengthKey)!!.value = 4
        input.findPreference<SwitchPreferenceCompat>(flickKey)!!.isChecked = true

        val optimization = inflate(R.xml.pref_optimization)
        val live = optimization.findPreference<SwitchPreferenceCompat>(liveKey)!!
        val length = optimization.findPreference<SeekBarPreference>(lengthKey)!!
        val flick = optimization.findPreference<SwitchPreferenceCompat>(flickKey)!!
        assertFalse(live.isChecked)
        assertFalse(length.isEnabled)
        assertEquals(4, length.value)
        assertEquals(1, length.min)
        assertEquals(10, length.max)
        assertTrue(flick.isChecked)

        live.isChecked = true
        assertTrue(length.isEnabled)
        length.value = 10
        flick.isChecked = false
        assertEquals(true, AppPreference.live_conversion_preference)
        assertEquals(10, AppPreference.live_conversion_start_length_preference)
        assertEquals(false, AppPreference.flick_input_only_preference)

        live.isChecked = false
        assertFalse(length.isEnabled)
        assertEquals(10, AppPreference.live_conversion_start_length_preference)
    }

    @Test fun nazunaMaxCandidatesPreferenceDefaultsTo16AndSupportsUpTo32() {
        assertEquals(16, AppPreference.joint_ime_reranker_max_candidates_preference)
        for (xml in listOf(R.xml.pref_nazuna, R.xml.pref_conversion_engine)) {
            val screen = inflate(xml)
            val pref = screen.findPreference<androidx.preference.ListPreference>("joint_ime_reranker_max_candidates_preference")!!
            assertEquals("16", pref.value)
            val values = pref.entryValues.map { it.toString() }
            assertEquals(listOf("5", "8", "12", "16", "24", "32"), values)
        }
        AppPreference.joint_ime_reranker_max_candidates_preference = 24
        assertEquals(24, AppPreference.joint_ime_reranker_max_candidates_preference)
        AppPreference.joint_ime_reranker_max_candidates_preference = 99
        assertEquals(32, AppPreference.joint_ime_reranker_max_candidates_preference)
        AppPreference.joint_ime_reranker_max_candidates_preference = 1
        assertEquals(2, AppPreference.joint_ime_reranker_max_candidates_preference)
    }

    @Test fun syncNazunaMaxCandidatesPreferenceMigratesLegacyValuesWithoutNotSet() {
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        val screen = inflate(R.xml.pref_nazuna)
        val pref = screen.findPreference<androidx.preference.ListPreference>("joint_ime_reranker_max_candidates_preference")!!

        // 1. When SharedPreferences has no persisted key, sync mirrors default "16" without persisting.
        prefs.edit().remove("joint_ime_reranker_max_candidates_preference").commit()
        pref.isPersistent = false
        pref.value = null
        pref.isPersistent = true
        syncNazunaMaxCandidatesPreference(pref, prefs)
        assertEquals("16", pref.value)
        assertFalse(
            "Unset max_candidates preference must not persist default on open",
            prefs.contains("joint_ime_reranker_max_candidates_preference"),
        )
        assertTrue("Entry label must resolve (never Not set)", pref.entry != null)

        // 2. Legacy values from older releases (2, 3, 4, 6, 10) persisted before XML inflation
        //    would leave ListPreference.entry == null ("Not set"); sync must migrate them cleanly.
        val legacyExpectations = mapOf(
            "2" to "5",
            "3" to "5",
            "4" to "5",
            "6" to "8",
            "10" to "12",
        )
        for ((legacy, expected) in legacyExpectations) {
            prefs.edit().putString("joint_ime_reranker_max_candidates_preference", legacy).commit()
            val upgradedPref = inflate(R.xml.pref_nazuna)
                .findPreference<androidx.preference.ListPreference>("joint_ime_reranker_max_candidates_preference")!!
            assertEquals("Pre-sync inflated legacy value", legacy, upgradedPref.value)
            assertTrue("Pre-sync legacy value '$legacy' has no matching entry", upgradedPref.entry == null)
            syncNazunaMaxCandidatesPreference(upgradedPref, prefs)
            assertEquals("Legacy value '$legacy' must normalize to '$expected'", expected, upgradedPref.value)
            assertEquals(expected, prefs.getString("joint_ime_reranker_max_candidates_preference", null))
            assertEquals(expected.toInt(), AppPreference.joint_ime_reranker_max_candidates_preference)
            assertTrue("Migrated value '$expected' must have a non-null entry", upgradedPref.entry != null)
        }

        // 3. Valid persisted values (including old default "5") remain untouched.
        for (valid in listOf("5", "8", "12", "16", "24", "32")) {
            prefs.edit().putString("joint_ime_reranker_max_candidates_preference", valid).commit()
            syncNazunaMaxCandidatesPreference(pref, prefs)
            assertEquals(valid, pref.value)
            assertEquals(valid, prefs.getString("joint_ime_reranker_max_candidates_preference", null))
            assertTrue("Valid value '$valid' must have a non-null entry", pref.entry != null)
        }
    }
}

// A search opens the owning screen and highlights the row. Tapping a link there opens its editor.
internal fun assertConversionEngineSearchTarget(context: Context, key: String) {
    val expected = SettingDestinationType.NavDestination(R.id.conversionEnginePreferenceFragment, key)
    for (scope in SettingSearchScope.entries) {
        val result = SettingSearchIndex.searchable(context, scope).single { it.key == key }
        assertEquals(SettingCategory.CONVERSION_ENGINE, result.category)
        assertEquals(expected, result.destination)
        if (scope == SettingSearchScope.LEGACY_TABS) {
            val target = requireNotNull(result.legacyTarget)
            assertEquals(SettingTabRegistry.TAB_CONVERSION_ENGINE, target.tabKey)
            assertEquals(R.id.conversionEnginePreferenceFragment, target.destinationId)
            assertEquals(key, target.preferenceKey)
        }
    }
    assertEquals(expected, SettingSearchIndex.destinationsForKeys(context, listOf(key)).single().destination)
}

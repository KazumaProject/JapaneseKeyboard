package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import androidx.appcompat.view.ContextThemeWrapper
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.SeekBarPreference
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class SettingInlinePreferenceClassificationInstrumentedTest {

    private lateinit var context: Context
    private lateinit var controller: SettingCardEditorController

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
        controller = SettingCardEditorController(context)
    }

    // Common, theme and candidate settings are edited on their owning pages in both modes.
    private fun assertPageDestination(key: String, destinationId: Int) {
        for (scope in SettingSearchScope.entries) {
            val item = SettingSearchIndex.searchable(context, scope).single { it.key == key }
            assertEquals(SettingDestinationType.NavDestination(destinationId, key), item.destination)
            assertNull(controller.currentValueLabel(item))
            assertFalse(controller.handleClick(item) { error("Navigation must not write $key") })
        }
    }

    private inline fun <reified T : Preference> pagePreference(key: String, xml: Int, destinationId: Int): T {
        assertPageDestination(key, destinationId)
        val themed = ContextThemeWrapper(context, R.style.Theme_MarkdownKeyboard)
        val screen = PreferenceManager(themed).inflateFromResource(themed, xml, null)
        return requireNotNull(screen.findPreference<T>(key))
    }

    @Test
    fun floatingSwitchOpensCommonSettingsAndDefaultsToOff() {
        val target = pagePreference<SwitchPreferenceCompat>(
            "keyboard_floating_preference", R.xml.pref_common_legacy, R.id.legacyCommonSectionFragment,
        )
        assertFalse(target.isChecked)
    }

    @Test
    fun fullscreenPreferenceUsesDeviceResourceDefaultInSearchAndAppPreference() {
        val key = AppPreference.ALLOW_FULLSCREEN_MODE_KEY
        val deviceDefault = context.resources.getBoolean(R.bool.config_allow_fullscreen_mode)
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        assertEquals(deviceDefault, AppPreference.isFullscreenModeAllowed(deviceDefault))
        val target = pagePreference<SwitchPreferenceCompat>(
            key, R.xml.pref_common_legacy, R.id.legacyCommonSectionFragment,
        )
        assertEquals(deviceDefault, target.isChecked)
        preferences.edit().putBoolean(key, !deviceDefault).commit()
        assertEquals(!deviceDefault, AppPreference.isFullscreenModeAllowed(deviceDefault))
    }

    @Test
    fun fullscreenPreferenceIsAvailableInNewAndLegacySettings() {
        val key = AppPreference.ALLOW_FULLSCREEN_MODE_KEY
        assertTrue(key in realPreferenceKeys(listOf(R.xml.pref_common_legacy)))
        assertPageDestination(key, R.id.legacyCommonSectionFragment)
    }

    @Test
    fun candidateColumnsOpenCandidateDisplayWithMatchingEntriesAndValues() {
        val target = pagePreference<ListPreference>(
            "candidate_column_preference", R.xml.pref_candidate_display, R.id.candidateDisplayPreferenceFragment,
        )
        assertEquals("1", target.value)
        assertEquals(listOf("1", "2", "3"), target.entryValues.map { it.toString() })
        assertEquals(target.entries.size, target.entryValues.size)
    }

    @Test
    fun keyboardTouchEffectTypeIncludesLiquidInkAsListPreference() {
        val target = pagePreference<ListPreference>(
            "keyboard_touch_effect_type_preference", R.xml.pref_theme, R.id.keyboardThemeFragment,
        )
        assertEquals("none", target.value)
        assertEquals(target.entries.size, target.entryValues.size)
        assertTrue("liquid_ink" in target.entryValues)
    }

    @Test
    fun keyboardTouchEffectColorModeIsClassifiedAsListPreference() {
        val target = pagePreference<ListPreference>(
            "keyboard_touch_effect_color_mode_preference", R.xml.pref_theme, R.id.keyboardThemeFragment,
        )
        assertEquals("random", target.value)
        assertEquals(target.entries.size, target.entryValues.size)
        assertEquals(listOf("random", "fixed", "palette", "theme"), target.entryValues.map { it.toString() })
    }

    @Test
    fun flickSensitivityOpensCommonSettingsWithBoundsAndDefaultValue() {
        val target = pagePreference<SeekBarPreference>(
            "flick_sensitivity_preference", R.xml.pref_common_legacy, R.id.legacyCommonSectionFragment,
        )
        assertEquals(1, target.min)
        assertEquals(200, target.max)
        assertEquals(5, target.seekBarIncrement)
        assertEquals(100, target.value)
    }

    @Test
    fun seekBarPreferenceXmlItemIsClassifiedWithBoundsAndDefaultValue() {
        val key = "tenkey_restore_input_mode_timeout_minutes_preference"
        val target = destinationForKey(key).destination as SettingDestinationType.SeekBarPreference
        assertEquals(key, target.preferenceKey)
        assertEquals(1, target.min)
        assertEquals(60, target.max)
        assertEquals(1, target.increment)
        assertEquals(5, target.defaultValue)
        assertEquals(R.id.kanaPreferenceFragment, target.destinationId)
    }

    @Test
    fun flickThresholdShapeIsClassifiedAsRadialDefaultListPreference() {
        val target = pagePreference<ListPreference>(
            "flick_threshold_shape_preference", R.xml.pref_common_legacy, R.id.legacyCommonSectionFragment,
        )
        val entryValues = target.entryValues.map { it.toString() }
        assertEquals("radial", target.value)
        assertEquals(listOf("radial", "elliptical", "rectangular", "diamond"), entryValues)
    }

    @Test
    fun editTextPreferenceXmlItemIsClassifiedAsEditTextPreference() {
        assumeTrue(AppVariantConfig.hasZenz)

        val destination = destinationForKey("zenz_profile_string_preference")
        val target = destination.destination as SettingDestinationType.EditTextPreference

        assertEquals("zenz_profile_string_preference", target.preferenceKey)
        assertEquals("", target.defaultValue)
        assertFalse(target.obscureValue)
    }

    @Test
    fun managementKeysAreNotClassifiedAsDirectInlineEditors() {
        val userDictionary =
            destinationForKey("user_dictionary_preference").destination
        assertTrue(userDictionary is SettingDestinationType.ManagementDestination)
        assertPageDestination("candidate_tab_order_preference", R.id.candidateDisplayPreferenceFragment)
    }

    @Test
    fun directEditExceptionKeysStayLimitedToXmlUnavailablePlainPreferences() {
        assertEquals(
            setOf("long_press_timeout_preference"),
            SettingDestinations.inlineEditExceptionKeysForTesting,
        )
        val key = "long_press_timeout_preference"
        assertPageDestination(key, R.id.legacyCommonSectionFragment)
        assertTrue(
            SettingDestinations.plainPreferenceInlineEditException(key, R.id.legacyCommonSectionFragment, key)
                is SettingDestinationType.IntPreferenceDialog
        )
    }

    @Test
    fun frequentAndSearchUseTheSameXmlClassification() {
        val key = "keyboard_floating_preference"
        val indexed = destinationForKey(key)
        val frequent = SettingDestinations.frequentCandidates(context)
            .first { it.key == key }
        val searchable = SettingSearchIndex.searchable(context)
            .first { it.key == key }

        assertEquals(indexed.destination, frequent.destination)
        assertEquals(indexed.destination, searchable.destination)
    }

    @Test
    fun switchClickSavesSharedPreferenceAndUpdatesCardValueLabel() {
        val key = "tenkey_kana_english_qwerty_preference"
        val destination = destinationForKey(key)
        val target = destination.destination as SettingDestinationType.SwitchPreference
        assertEquals(key, target.preferenceKey)
        assertFalse(target.defaultValue)
        assertEquals(R.id.kanaPreferenceFragment, target.destinationId)
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        var changed = false

        assertEquals(
            context.getString(R.string.setting_status_disabled),
            controller.currentValueLabel(destination),
        )

        val handled = controller.handleClick(destination) {
            changed = true
        }

        assertTrue(handled)
        assertTrue(changed)
        assertTrue(preferences.getBoolean(key, false))
        assertEquals(
            context.getString(R.string.setting_status_enabled),
            controller.currentValueLabel(destination),
        )
    }

    @Test
    fun listPreferenceDisplayUsesEntryLabelAndFallsBackToRawUnknownValue() {
        val key = "tenkey_flick_popup_position_preference"
        val destination = destinationForKey(key)
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val target = destination.destination as SettingDestinationType.ListPreference
        val entries = context.resources.getStringArray(target.entriesResId)

        val entryValues = context.resources.getStringArray(target.entryValuesResId)
        assertEquals(key, target.preferenceKey)
        assertEquals("around_key", target.defaultValue)
        assertEquals(listOf("around_key", "above_key"), entryValues.toList())
        assertEquals(entries.size, entryValues.size)
        preferences.edit().putString(key, "above_key").commit()
        assertEquals(entries[1], controller.currentValueLabel(destination))

        preferences.edit().putString(key, "unexpected").commit()
        assertEquals("unexpected", controller.currentValueLabel(destination))
    }

    @Test
    fun routeOrPlainNavigationItemsRemainNavigationDestinations() {
        assertNotEquals(
            SettingDestinationType.SwitchPreference::class,
            destinationForKey("keyboard_screen_preference").destination::class,
        )
        assertTrue(
            destinationForKey("keyboard_screen_preference").destination
                is SettingDestinationType.NavDestination
        )
    }

    @Test
    fun legacySearchCatalogDoesNotIncludeNewHomeRoutes() {
        val legacyKeys = SettingSearchIndex.searchable(context, SettingSearchScope.LEGACY_TABS)
            .map { it.key }

        assertEquals(
            listOf("setting_route_utility_candidates"),
            legacyKeys.filter { it.startsWith("setting_route_") },
        )
        assertFalse(legacyKeys.contains("setting_route_clipboard_shortcut"))
        assertFalse(legacyKeys.contains("setting_route_legacy_settings"))
    }

    @Test
    fun legacySearchCatalogMapsIntegratedShortcutSettingToLegacyCommon() {
        val destination = SettingSearchIndex.legacyDestinationsForKeys(
            context,
            listOf("shortcut_toolbar_integrated_in_suggestion_preference"),
        ).single()
        val target = destination.legacyTarget

        assertNotNull(target)
        requireNotNull(target)
        assertEquals(SettingTabRegistry.TAB_COMMON, target.tabKey)
        assertEquals(R.id.legacyCommonSectionFragment, target.destinationId)
        assertEquals(
            "shortcut_toolbar_integrated_in_suggestion_preference",
            target.preferenceKey,
        )
        assertTrue(target.relatedPreferenceKeys.contains("shortcut_toolbar_visibility_preference"))
        assertNotEquals(R.id.clipboardShortcutPreferenceFragment, target.destinationId)
    }

    @Test
    fun legacySearchFindsIntegratedShortcutFromShortcutQuery() {
        val results = SettingSearchIndex.search(
            context = context,
            destinations = SettingSearchIndex.searchable(context, SettingSearchScope.LEGACY_TABS),
            query = "shortcut",
        )

        assertTrue(
            results.any { it.key == "shortcut_toolbar_integrated_in_suggestion_preference" }
        )
    }

    @Test
    fun legacySearchLocationUsesLegacyTabLocation() {
        val destination = SettingSearchIndex.legacyDestinationsForKeys(
            context,
            listOf("shortcut_toolbar_integrated_in_suggestion_preference"),
        ).single()

        assertEquals(
            context.getString(
                R.string.setting_search_legacy_location,
                context.getString(R.string.category_common),
            ) + " › " + context.getString(R.string.settings_common_clipboard_title),
            destination.location,
        )
    }

    @Test
    fun newHomeSearchCatalogStillIncludesRoutes() {
        val newHomeKeys = SettingSearchIndex.searchable(context, SettingSearchScope.NEW_HOME)
            .map { it.key }

        assertTrue(newHomeKeys.contains("setting_route_clipboard_shortcut"))
    }

    @Test
    fun legacyPreferenceResultFilterKeepsTargetAndDependencyOnly() {
        val manager = PreferenceManager(context)
        val screen = manager.createPreferenceScreen(context)
        manager.setPreferences(screen)
        val category = PreferenceCategory(context).apply {
            title = "Common"
        }
        screen.addPreference(category)
        category.addPreference(
            SwitchPreferenceCompat(context).apply {
                key = "shortcut_toolbar_visibility_preference"
            }
        )
        val dependent = SwitchPreferenceCompat(context).apply {
            key = "shortcut_toolbar_integrated_in_suggestion_preference"
        }
        category.addPreference(dependent)
        dependent.dependency = "shortcut_toolbar_visibility_preference"
        category.addPreference(
            Preference(context).apply {
                key = "unrelated_preference"
            }
        )

        LegacyPreferenceResultFilter.filterPreferenceScreen(
            screen = screen,
            targetKey = "shortcut_toolbar_integrated_in_suggestion_preference",
            relatedKeys = emptyList(),
        )

        val remainingKeys = collectPreferenceKeys(screen)
        assertTrue(remainingKeys.contains("shortcut_toolbar_visibility_preference"))
        assertTrue(remainingKeys.contains("shortcut_toolbar_integrated_in_suggestion_preference"))
        assertFalse(remainingKeys.contains("unrelated_preference"))
    }

    @Test
    fun newRealPreferenceKeysArePresentInLegacyXml() {
        val newKeys = realPreferenceKeys(newSettingXmlResources())
        val legacyKeys = realPreferenceKeys(legacySettingXmlResources())
        val unexpectedMissing = newKeys - legacyKeys - allowedNewOnlyPreferenceKeys

        assertEquals(emptySet<String>(), unexpectedMissing)
    }

    private fun destinationForKey(key: String): SettingDestination =
        SettingSearchIndex.destinationsForKeys(context, listOf(key))
            .first { it.key == key }

    private fun collectPreferenceKeys(group: PreferenceGroup): Set<String> =
        buildSet {
            for (index in 0 until group.preferenceCount) {
                val preference = group.getPreference(index)
                preference.key?.let(::add)
                if (preference is PreferenceGroup) {
                    addAll(collectPreferenceKeys(preference))
                }
            }
        }

    private fun realPreferenceKeys(xmlResources: List<Int>): Set<String> {
        val androidNamespace = "http://schemas.android.com/apk/res/android"
        return xmlResources.flatMap { xmlRes ->
            val parser = context.resources.getXml(xmlRes)
            parser.use {
                buildList {
                    while (parser.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                        if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                            val key = parser.getAttributeValue(androidNamespace, "key")
                            if (
                                !key.isNullOrBlank() &&
                                !key.startsWith("setting_route_") &&
                                parser.name.substringAfterLast('.') !in
                                setOf("PreferenceCategory", "PreferenceScreen")
                            ) {
                                add(key)
                            }
                        }
                        parser.next()
                    }
                }
            }
        }.toSet()
    }

    private fun newSettingXmlResources(): List<Int> = buildList {
        add(R.xml.pref_common)
        add(R.xml.pref_keyboard_display)
        add(R.xml.pref_input_method)
        add(R.xml.pref_candidate_conversion)
        add(R.xml.pref_conversion_engine)
        add(R.xml.pref_clipboard_shortcut)
        add(R.xml.pref_operation_feedback)
        add(R.xml.pref_general_info)
        add(R.xml.pref_advanced)
        add(R.xml.pref_dictionary)
        add(R.xml.pref_kana)
        add(R.xml.pref_qwerty)
        add(R.xml.pref_qwerty_english)
        add(R.xml.pref_qwerty_romaji)
        add(R.xml.pref_sumire)
        add(R.xml.pref_custom)
        add(R.xml.pref_tablet)
        add(R.xml.pref_hardware_keyboard)
        if (AppVariantConfig.hasZenz || AppVariantConfig.hasGemma) {
            add(R.xml.pref_ai_conversion)
        }
        if (AppVariantConfig.hasZenz) {
            add(R.xml.pref_zenz)
        }
        if (AppVariantConfig.hasGemma) {
            add(R.xml.pref_gemma)
        }
    }

    private fun legacySettingXmlResources(): List<Int> = buildList {
        add(R.xml.pref_common_legacy)
        add(R.xml.pref_conversion_engine)
        add(R.xml.pref_dictionary)
        add(R.xml.pref_kana)
        add(R.xml.pref_qwerty)
        add(R.xml.pref_qwerty_english)
        add(R.xml.pref_qwerty_romaji)
        add(R.xml.pref_sumire)
        add(R.xml.pref_custom)
        add(R.xml.pref_tablet)
        add(R.xml.pref_hardware_keyboard)
        if (AppVariantConfig.hasZenz) {
            add(R.xml.pref_zenz)
        }
        if (AppVariantConfig.hasGemma) {
            add(R.xml.pref_gemma)
        }
    }

    private val allowedNewOnlyPreferenceKeys = emptySet<String>()
}

package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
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
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.spy
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConversionKeepComposingTextPreferenceTest {

    private lateinit var context: Context
    private val key = AppPreference.CONVERSION_KEEP_COMPOSING_TEXT_KEY

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @Test
    fun defaultsToFalseAndPersistsToSnapshot() {
        assertFalse(AppPreference.conversion_keep_composing_text_preference)
        assertFalse(ImePreferencesSnapshot.from(AppPreference).keepComposingTextOnConversion)

        AppPreference.conversion_keep_composing_text_preference = true

        assertTrue(AppPreference.conversion_keep_composing_text_preference)
        assertTrue(ImePreferencesSnapshot.from(AppPreference).keepComposingTextOnConversion)
    }

    @Test
    fun livesInConversionEngineCategorySharedByLegacyAndNewSettings() {
        val tab = SettingTabRegistry.createTabs().single { it.key == SettingTabRegistry.TAB_CONVERSION_ENGINE }
        assertEquals(R.xml.pref_conversion_engine, tab.xmlRes)
        assertEquals(R.id.conversionEnginePreferenceFragment, tab.destinationId)

        val manager = PreferenceManager(context)
        val engine = manager.inflateFromResource(context, R.xml.pref_conversion_engine, null)
        manager.setPreferences(engine)
        engine.onAttached()

        val pref = requireNotNull(engine.findPreference<SwitchPreferenceCompat>(key))
        val parent = requireNotNull(pref.parent)
        assertEquals("settings_engine_conversion", parent.key)
        assertFalse(pref.isChecked)

        val siblingKeys = (0 until parent.preferenceCount).map { parent.getPreference(it).key }
        assertEquals(
            siblingKeys.indexOf("conversion_bunsetsu_cursor_move_preference") + 1,
            siblingKeys.indexOf(key),
        )

        val candidateConversion = manager.inflateFromResource(context, R.xml.pref_candidate_conversion, null)
        assertNotNull(
            candidateConversion.findPreference<Preference>("setting_route_canonical_settings_engine_conversion")
        )
    }

    @Test
    fun searchableInBothScopesAvailableForFrequentAndBackedUp() {
        assertConversionEngineSearchTarget(context, key)

        val jaConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.JAPANESE) }
        val jaContext = context.createConfigurationContext(jaConfig)
        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val index = SettingSearchIndex.searchable(jaContext, scope)
            assertTrue(SettingSearchIndex.search(jaContext, index, "iPhone").any { it.key == key })
            assertTrue(SettingSearchIndex.search(jaContext, index, "未確定文字").any { it.key == key })
            assertTrue(SettingSearchIndex.search(jaContext, index, "確定まで").any { it.key == key })
        }

        assertTrue(SettingDestinations.frequentCandidates(context).any { it.key == key })

        AppPreference.conversion_keep_composing_text_preference = true
        val backup = AppPreference.exportAllToJson()
        AppPreference.conversion_keep_composing_text_preference = false
        AppPreference.importAllFromJson(backup)
        assertTrue(AppPreference.conversion_keep_composing_text_preference)

        // Older backups without the key must keep the OFF default.
        AppPreference.importAllFromJson("{\"entries\":[]}")
        assertFalse(AppPreference.conversion_keep_composing_text_preference)
    }

    @Test
    fun descriptionsExplicitlyStateExistingFeaturesTakePriorityInBothLocales() {
        val jaConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.JAPANESE) }
        val jaContext = context.createConfigurationContext(jaConfig)
        assertTrue(
            jaContext.getString(R.string.conversion_keep_composing_text_summary_off).contains("既存機能が優先")
        )
        assertTrue(
            jaContext.getString(R.string.conversion_keep_composing_text_summary_on).contains("既存機能が優先")
        )
        assertTrue(
            jaContext.getString(R.string.conversion_keep_composing_text_summary_on_live_priority).contains("優先")
        )
        assertTrue(
            jaContext.getString(R.string.conversion_keep_composing_text_summary_on_bunsetsu_priority).contains("優先")
        )
        assertTrue(
            jaContext.getString(R.string.conversion_keep_composing_text_summary_on_both_priority).contains("優先")
        )

        val enConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        val enContext = context.createConfigurationContext(enConfig)
        assertTrue(
            enContext.getString(R.string.conversion_keep_composing_text_summary_off).contains("take priority")
        )
        assertTrue(
            enContext.getString(R.string.conversion_keep_composing_text_summary_on).contains("take priority")
        )
        assertTrue(
            enContext.getString(R.string.conversion_keep_composing_text_summary_on_live_priority).contains("priority")
        )
        assertTrue(
            enContext.getString(R.string.conversion_keep_composing_text_summary_on_bunsetsu_priority).contains("priority")
        )
        assertTrue(
            enContext.getString(R.string.conversion_keep_composing_text_summary_on_both_priority).contains("priority")
        )
    }

    @Test
    fun dynamicSummaryExplainsWhichExistingFeatureTakesPriorityWithoutDisablingSwitch() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val manager = PreferenceManager(context)
        val engine = manager.inflateFromResource(context, R.xml.pref_conversion_engine, null)
        manager.setPreferences(engine)
        engine.onAttached()

        val pref = requireNotNull(engine.findPreference<SwitchPreferenceCompat>(key))
        pref.isChecked = true

        // Neither live conversion nor bunsetsu separation enabled -> standard ON summary
        prefs.edit()
            .putBoolean("live_conversion_preference", false)
            .putBoolean("conversion_bunsetsu_separation_preference", false)
            .commit()
        syncKeepComposingTextPrioritySummary(pref, prefs, context)
        assertTrue(pref.isEnabled)
        assertEquals(context.getString(R.string.conversion_keep_composing_text_summary_on), pref.summaryOn)

        // Live conversion ON -> live priority summary
        prefs.edit().putBoolean("live_conversion_preference", true).commit()
        syncKeepComposingTextPrioritySummary(pref, prefs, context)
        assertTrue(pref.isEnabled)
        assertEquals(
            context.getString(R.string.conversion_keep_composing_text_summary_on_live_priority),
            pref.summaryOn,
        )

        // Both live conversion and bunsetsu separation ON -> both priority summary
        prefs.edit().putBoolean("conversion_bunsetsu_separation_preference", true).commit()
        syncKeepComposingTextPrioritySummary(pref, prefs, context)
        assertTrue(pref.isEnabled)
        assertEquals(
            context.getString(R.string.conversion_keep_composing_text_summary_on_both_priority),
            pref.summaryOn,
        )

        // Only bunsetsu separation ON -> bunsetsu priority summary
        prefs.edit().putBoolean("live_conversion_preference", false).commit()
        syncKeepComposingTextPrioritySummary(pref, prefs, context)
        assertTrue(pref.isEnabled)
        assertEquals(
            context.getString(R.string.conversion_keep_composing_text_summary_on_bunsetsu_priority),
            pref.summaryOn,
        )
    }

    @Test
    fun conversionEnginePreferenceFragmentUpdatesPrioritySummaryLiveAndUnregistersOnStop() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val manager = PreferenceManager(context)
        val engine = manager.inflateFromResource(context, R.xml.pref_conversion_engine, null)
        manager.setPreferences(engine)
        engine.onAttached()

        val fragment = spy(ConversionEnginePreferenceFragment::class.java)
        Reflect.setField(fragment, "mPreferenceManager", manager)
        doReturn(context).`when`(fragment).requireContext()
        doReturn(context).`when`(fragment).context

        fragment.onStart()
        val listener = Reflect.getField<SharedPreferences.OnSharedPreferenceChangeListener>(
            fragment,
            "dictionaryListener",
        )
        val listenersField = prefs.javaClass.getDeclaredField("mListeners").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        assertTrue(
            "dictionaryListener must be registered in onStart",
            (listenersField.get(prefs) as Map<Any, Any>).containsKey(listener),
        )

        val pref = requireNotNull(fragment.findPreference<SwitchPreferenceCompat>(key))
        prefs.edit().putBoolean("live_conversion_preference", true).commit()
        assertEquals(
            context.getString(R.string.conversion_keep_composing_text_summary_on_live_priority),
            pref.summaryOn,
        )

        prefs.edit().putBoolean("conversion_bunsetsu_separation_preference", true).commit()
        assertEquals(
            context.getString(R.string.conversion_keep_composing_text_summary_on_both_priority),
            pref.summaryOn,
        )

        fragment.onStop()
        @Suppress("UNCHECKED_CAST")
        assertFalse(
            "dictionaryListener must be unregistered in onStop to prevent leaks",
            (listenersField.get(prefs) as Map<Any, Any>).containsKey(listener),
        )

        // Mutating preferences after onStop must not invoke callbacks on the stopped fragment.
        prefs.edit()
            .putBoolean("live_conversion_preference", false)
            .putBoolean("conversion_bunsetsu_separation_preference", false)
            .commit()
        assertEquals(
            context.getString(R.string.conversion_keep_composing_text_summary_on_both_priority),
            pref.summaryOn,
        )
    }
}

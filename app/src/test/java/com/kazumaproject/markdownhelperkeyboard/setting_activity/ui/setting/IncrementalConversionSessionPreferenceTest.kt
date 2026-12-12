package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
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
class IncrementalConversionSessionPreferenceTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @Test
    fun defaultsToLegacyAndPersistsSessionBackend() {
        assertFalse(AppPreference.incremental_conversion_session_preference)
        assertEquals(
            ConversionBackend.LEGACY,
            ImePreferencesSnapshot.from(AppPreference).conversionBackend,
        )

        AppPreference.incremental_conversion_session_preference = true

        assertTrue(AppPreference.incremental_conversion_session_preference)
        assertEquals(
            ConversionBackend.INCREMENTAL_SESSION,
            ImePreferencesSnapshot.from(AppPreference).conversionBackend,
        )
    }

    @Test
    fun liveConversionAlwaysUsesIncrementalSession() {
        AppPreference.incremental_conversion_session_preference = false
        AppPreference.live_conversion_preference = true

        assertEquals(
            ConversionBackend.INCREMENTAL_SESSION,
            ImePreferencesSnapshot.from(AppPreference).conversionBackend,
        )
    }

    @Test
    fun switchIsSharedByNewAndLegacyConversionEngineSettings() {
        val category = SettingDestinations.categories(context).single { it.key == "setting_route_conversion_engine" }
        val tab = SettingTabRegistry.createTabs().single { it.key == SettingTabRegistry.TAB_CONVERSION_ENGINE }
        assertEquals(SettingCategory.CONVERSION_ENGINE, category.category)
        assertEquals(R.id.conversionEnginePreferenceFragment, SettingDestinations.destinationId(category.destination))
        assertEquals(R.xml.pref_conversion_engine, tab.xmlRes)
        assertEquals(R.id.conversionEnginePreferenceFragment, tab.destinationId)

        val manager = PreferenceManager(context)
        val dictionary = manager.inflateFromResource(context, R.xml.pref_dictionary, null)
        assertNull(dictionary.findPreference<Preference>(KEY))
        val engine = manager.inflateFromResource(context, requireNotNull(tab.xmlRes), null)
        val switch = requireNotNull(engine.findPreference<SwitchPreferenceCompat>(KEY))
        assertEquals("settings_engine_conversion", switch.parent?.key)
        assertFalse(switch.isChecked)
        switch.isChecked = true
        assertEquals(ConversionBackend.INCREMENTAL_SESSION, ImePreferencesSnapshot.from(AppPreference).conversionBackend)
        assertConversionEngineSearchTarget(context, KEY)
    }

    private companion object {
        const val KEY = "incremental_conversion_session_preference"
    }
}

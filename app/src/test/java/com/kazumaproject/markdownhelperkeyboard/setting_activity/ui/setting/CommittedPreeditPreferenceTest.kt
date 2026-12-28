package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.content.res.Configuration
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
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommittedPreeditPreferenceTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @Test
    fun defaultsOffAndSnapshotReflectsChanges() {
        assertFalse(AppPreference.committed_preedit_input_preference)
        assertFalse(ImePreferencesSnapshot.from(AppPreference).committedPreeditConfig.enabled)

        AppPreference.committed_preedit_input_preference = true
        assertTrue(ImePreferencesSnapshot.from(AppPreference).committedPreeditConfig.enabled)
    }

    @Test
    fun livesInConversionEngineCategoryWithoutBreakingExistingOrder() {
        val manager = PreferenceManager(context)
        val engine = manager.inflateFromResource(context, R.xml.pref_conversion_engine, null)
        manager.setPreferences(engine)
        engine.onAttached()

        val pref = requireNotNull(
            engine.findPreference<SwitchPreferenceCompat>(AppPreference.COMMITTED_PREEDIT_INPUT_KEY),
        )
        assertEquals("settings_engine_conversion", pref.parent?.key)
        assertFalse(pref.isChecked)
        assertTrue(pref.isEnabled)
    }

    @Test
    fun searchableInBothScopesFrequentCandidateAndBackupSafe() {
        val jaConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.JAPANESE) }
        val jaContext = context.createConfigurationContext(jaConfig)
        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val index = SettingSearchIndex.searchable(jaContext, scope)
            assertEquals(
                1,
                index.count { it.key == AppPreference.COMMITTED_PREEDIT_INPUT_KEY },
            )
            assertTrue(
                SettingSearchIndex.search(jaContext, index, "確定なし入力").any {
                    it.key == AppPreference.COMMITTED_PREEDIT_INPUT_KEY
                },
            )
            assertTrue(
                SettingSearchIndex.search(jaContext, index, "下線なし").any {
                    it.key == AppPreference.COMMITTED_PREEDIT_INPUT_KEY
                },
            )
        }

        assertTrue(
            SettingDestinations.frequentCandidates(context).any {
                it.key == AppPreference.COMMITTED_PREEDIT_INPUT_KEY
            },
        )

        AppPreference.committed_preedit_input_preference = true
        val backup = AppPreference.exportAllToJson()
        AppPreference.committed_preedit_input_preference = false
        AppPreference.importAllFromJson(backup)
        assertTrue(AppPreference.committed_preedit_input_preference)

        // Legacy backup missing the key must default back to OFF.
        AppPreference.importAllFromJson("{\"entries\":[]}")
        assertFalse(AppPreference.committed_preedit_input_preference)
    }
}

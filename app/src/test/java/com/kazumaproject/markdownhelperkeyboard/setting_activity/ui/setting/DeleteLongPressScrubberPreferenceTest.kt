package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.content.res.Configuration
import android.view.View
import androidx.appcompat.view.ContextThemeWrapper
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
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeleteLongPressScrubberPreferenceTest {

    private lateinit var context: Context
    private val key = AppPreference.DELETE_KEY_LONG_PRESS_SCRUBBER_KEY
    private val previewKey = "delete_key_long_press_scrubber_preview"

    @Before
    fun setUp() {
        context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext<Context>(),
            R.style.Theme_MarkdownKeyboard,
        )
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        context.getSharedPreferences(CollapsiblePreferenceCategory.STATE_PREFERENCES, Context.MODE_PRIVATE)
            .edit().clear().commit()
        AppPreference.init(context)
    }

    @Test
    fun defaultsToFalseAndPersistsToSnapshotAndBackup() {
        assertFalse(AppPreference.delete_key_long_press_scrubber_preference)
        assertFalse(ImePreferencesSnapshot.from(AppPreference).isDeleteLongPressScrubberPreference)

        AppPreference.delete_key_long_press_scrubber_preference = true
        assertTrue(AppPreference.delete_key_long_press_scrubber_preference)
        assertTrue(ImePreferencesSnapshot.from(AppPreference).isDeleteLongPressScrubberPreference)

        val backup = AppPreference.exportAllToJson()
        AppPreference.delete_key_long_press_scrubber_preference = false
        AppPreference.importAllFromJson(backup)
        assertTrue(AppPreference.delete_key_long_press_scrubber_preference)

        // Older backups missing the key must fall back to OFF (classic repeat delete).
        AppPreference.importAllFromJson("{\"entries\":[]}")
        assertFalse(AppPreference.delete_key_long_press_scrubber_preference)
    }

    @Test
    fun existsInBothLegacyAndNewSettingsWithPreviewNextToDeleteFlicks() {
        val manager = PreferenceManager(context)

        val legacy = manager.inflateFromResource(context, R.xml.pref_common_legacy, null)
        manager.setPreferences(legacy)
        legacy.onAttached()
        val legacySwitch = requireNotNull(legacy.findPreference<SwitchPreferenceCompat>(key))
        val legacyPreview = requireNotNull(legacy.findPreference<DeleteLongPressPreviewPreference>(previewKey))
        assertEquals("settings_common_editing", legacySwitch.parent?.key)
        assertEquals("settings_common_editing", legacyPreview.parent?.key)
        assertFalse(legacySwitch.isChecked)

        val opt = manager.inflateFromResource(context, R.xml.pref_optimization, null)
        manager.setPreferences(opt)
        opt.onAttached()
        val optSwitch = requireNotNull(opt.findPreference<SwitchPreferenceCompat>(key))
        val optPreview = requireNotNull(opt.findPreference<DeleteLongPressPreviewPreference>(previewKey))
        assertNotNull(optSwitch.parent)
        assertEquals(optSwitch.parent?.key, optPreview.parent?.key)
        assertFalse(optSwitch.isChecked)
    }

    @Test
    fun searchableInBothScopesPreviewExcludedAndFrequentCandidate() {
        val jaConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.JAPANESE) }
        val jaContext = context.createConfigurationContext(jaConfig)
        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val index = SettingSearchIndex.searchable(jaContext, scope)
            assertTrue(index.any { it.key == key })
            assertFalse("Preview row should be excluded from search", index.any { it.key == previewKey })
            assertTrue(SettingSearchIndex.search(jaContext, index, "スクラバー").any { it.key == key })
            assertTrue(SettingSearchIndex.search(jaContext, index, "削除キー").any { it.key == key })
        }
        assertTrue(SettingDestinations.frequentCandidates(context).any { it.key == key })
    }

    @Test
    fun previewViewStopsAnimatorOnHideAndClearReferenceDropsCallback() {
        val preview = DeleteLongPressPreviewView(context)
        var picked: Boolean? = null
        preview.onModeSelected = { picked = it }

        preview.setSelectedMode(true)
        assertTrue(preview.getSelectedMode())
        preview.setSelectedMode(false)
        assertFalse(preview.getSelectedMode())

        preview.visibility = View.GONE
        assertFalse(preview.isAnimationRunningForTest())
        preview.visibility = View.VISIBLE
        assertFalse(preview.isAnimationRunningForTest()) // not attached

        val pref = DeleteLongPressPreviewPreference(context)
        pref.onModeSelected = { picked = it }
        pref.clearPreviewReference()
        assertEquals(null, pref.onModeSelected)
        assertEquals(null, picked)
    }
}

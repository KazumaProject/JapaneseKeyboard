package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.view.ContextThemeWrapper
import androidx.preference.Preference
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
class AutoCloseOpeningBracketPreferenceTest {

    private lateinit var context: Context
    private val key = AppPreference.AUTO_CLOSE_OPENING_BRACKET_KEY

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
        assertFalse(AppPreference.auto_close_opening_bracket_preference)
        assertFalse(ImePreferencesSnapshot.from(AppPreference).autoCloseOpeningBracketPreference)

        AppPreference.auto_close_opening_bracket_preference = true
        assertTrue(AppPreference.auto_close_opening_bracket_preference)
        assertTrue(ImePreferencesSnapshot.from(AppPreference).autoCloseOpeningBracketPreference)

        val backup = AppPreference.exportAllToJson()
        AppPreference.auto_close_opening_bracket_preference = false
        AppPreference.importAllFromJson(backup)
        assertTrue(AppPreference.auto_close_opening_bracket_preference)

        AppPreference.importAllFromJson("{\"entries\":[]}")
        assertFalse(AppPreference.auto_close_opening_bracket_preference)
    }

    @Test
    fun placedInEditingSectionRightAfterCursorMoveTargetPairs() {
        val manager = PreferenceManager(context)
        val screen = manager.inflateFromResource(context, R.xml.pref_common_legacy, null)
        manager.setPreferences(screen)
        screen.onAttached()

        val targetPairs = requireNotNull(
            screen.findPreference<Preference>("cursor_move_after_commit_target_pairs_preference")
        )
        val autoClose = requireNotNull(screen.findPreference<SwitchPreferenceCompat>(key))
        assertEquals("settings_common_editing", targetPairs.parent?.key)
        assertEquals("settings_common_editing", autoClose.parent?.key)
        assertEquals(targetPairs.order + 1, autoClose.order)
        assertFalse(autoClose.isChecked)
    }

    @Test
    fun searchableInBothScopesAndAvailableAsFrequentCandidate() {
        val jaConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.JAPANESE) }
        val jaContext = context.createConfigurationContext(jaConfig)

        val newIndex = SettingSearchIndex.searchable(jaContext, SettingSearchScope.NEW_HOME)
        val newEntry = newIndex.single { it.key == key }
        assertEquals(R.id.legacyCommonSectionFragment, SettingDestinations.destinationId(newEntry.destination))
        assertTrue(SettingSearchIndex.search(jaContext, newIndex, "開きカッコ").any { it.key == key })
        assertTrue(SettingSearchIndex.search(jaContext, newIndex, "閉じカッコ").any { it.key == key })

        val legacyIndex = SettingSearchIndex.searchable(jaContext, SettingSearchScope.LEGACY_TABS)
        val legacyEntry = legacyIndex.single { it.key == key }
        assertEquals(SettingTabRegistry.TAB_COMMON, legacyEntry.legacyTarget?.tabKey)
        assertTrue(SettingSearchIndex.search(jaContext, legacyIndex, "開きカッコ").any { it.key == key })

        assertTrue(SettingDestinations.frequentCandidates(context).any { it.key == key })
    }
}

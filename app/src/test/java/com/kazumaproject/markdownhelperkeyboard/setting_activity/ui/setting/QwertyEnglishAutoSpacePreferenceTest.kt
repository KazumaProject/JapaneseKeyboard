package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.view.ContextThemeWrapper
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
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QwertyEnglishAutoSpacePreferenceTest {

    private lateinit var context: Context
    private val key = AppPreference.QWERTY_ENGLISH_AUTO_SPACE_AFTER_COMMIT_KEY

    @Before
    fun setUp() {
        context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext<Context>(),
            R.style.Theme_MarkdownKeyboard,
        )
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @Test
    fun defaultsToFalseAndPersistsToSnapshotAndBackup() {
        assertFalse(AppPreference.qwerty_english_auto_space_after_commit_preference)
        assertFalse(ImePreferencesSnapshot.from(AppPreference).qwertyEnglishAutoSpaceAfterCommitPreference)

        AppPreference.qwerty_english_auto_space_after_commit_preference = true
        assertTrue(AppPreference.qwerty_english_auto_space_after_commit_preference)
        assertTrue(ImePreferencesSnapshot.from(AppPreference).qwertyEnglishAutoSpaceAfterCommitPreference)

        val backup = AppPreference.exportAllToJson()
        AppPreference.qwerty_english_auto_space_after_commit_preference = false
        AppPreference.importAllFromJson(backup)
        assertTrue(AppPreference.qwerty_english_auto_space_after_commit_preference)

        AppPreference.importAllFromJson("{\"entries\":[]}")
        assertFalse(AppPreference.qwerty_english_auto_space_after_commit_preference)
    }

    @Test
    fun placedInQwertyEnglishXmlWithoutGlideDependency() {
        val manager = PreferenceManager(context)
        val screen = manager.inflateFromResource(context, R.xml.pref_qwerty_english, null)
        manager.setPreferences(screen)
        screen.onAttached()

        val pref = requireNotNull(screen.findPreference<SwitchPreferenceCompat>(key))
        assertFalse(pref.isChecked)
        assertNull(pref.dependency)

        val previous = requireNotNull(
            screen.findPreference<SwitchPreferenceCompat>(
                "qwerty_glide_insert_space_after_committing_previous_candidate_preference"
            )
        )
        assertEquals(previous.parent?.key, pref.parent?.key)
        assertEquals(previous.order + 1, pref.order)
    }

    @Test
    fun searchableInBothScopesAndAvailableAsFrequentCandidate() {
        val jaConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.JAPANESE) }
        val jaContext = context.createConfigurationContext(jaConfig)
        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val index = SettingSearchIndex.searchable(jaContext, scope)
            val entry = index.single { it.key == key }
            assertEquals(R.id.qwertyEnglishPreferenceFragment, SettingDestinations.destinationId(entry.destination))
            assertTrue(SettingSearchIndex.search(jaContext, index, "半角スペース").any { it.key == key })
            assertTrue(SettingSearchIndex.search(jaContext, index, "タップ入力").any { it.key == key })
        }
        assertTrue(SettingDestinations.frequentCandidates(context).any { it.key == key })
    }
}

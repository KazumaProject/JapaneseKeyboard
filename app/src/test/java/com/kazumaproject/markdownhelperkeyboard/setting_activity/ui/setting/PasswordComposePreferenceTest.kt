package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import androidx.appcompat.view.ContextThemeWrapper
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.ImePreferencesSnapshot
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PasswordComposePreferenceTest {

    private val context: Context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext<Context>(),
        R.style.Theme_MarkdownKeyboard,
    )

    @Before
    fun setUp() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        context.getSharedPreferences(CollapsiblePreferenceCategory.STATE_PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        AppPreference.init(context)
    }

    @After
    fun tearDown() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    @Test
    fun settingLivesInCommonPrivacyCategoryAndDependsOnHideCandidatePassword() {
        assertFalse(AppPreference.PASSWORD_COMPOSE_KEY in preferenceKeys(R.xml.pref_common))
        assertTrue(AppPreference.PASSWORD_COMPOSE_KEY in preferenceKeys(R.xml.pref_common_legacy))
        assertEquals(
            "true",
            preferenceAttribute(R.xml.pref_common_legacy, AppPreference.PASSWORD_COMPOSE_KEY, "defaultValue"),
        )
        assertEquals(
            AppPreference.HIDE_CANDIDATE_PASSWORD_KEY,
            preferenceAttribute(R.xml.pref_common_legacy, AppPreference.PASSWORD_COMPOSE_KEY, "dependency"),
        )

        val manager = PreferenceManager(context)
        val screen = manager.inflateFromResource(context, R.xml.pref_common_legacy, null)
        manager.setPreferences(screen)
        screen.onAttached()

        val parentSwitch = screen.findPreference<SwitchPreferenceCompat>(AppPreference.HIDE_CANDIDATE_PASSWORD_KEY)!!
        val childSwitch = screen.findPreference<SwitchPreferenceCompat>(AppPreference.PASSWORD_COMPOSE_KEY)!!
        assertEquals("settings_common_privacy", childSwitch.parent?.key)
        assertTrue(parentSwitch.isChecked)
        assertTrue(childSwitch.isEnabled)
        assertTrue(childSwitch.isChecked)

        parentSwitch.isChecked = false
        assertFalse(childSwitch.isEnabled)

        parentSwitch.isChecked = true
        assertTrue(childSwitch.isEnabled)
    }

    @Test
    fun appPreferenceAndSnapshotDefaultToTrueAndPersistChanges() {
        assertEquals(true, AppPreference.show_candidates_password_compose)
        assertTrue(ImePreferencesSnapshot.from(AppPreference).passwordComposePreference)

        AppPreference.show_candidates_password_compose = false
        assertEquals(false, AppPreference.show_candidates_password_compose)
        assertFalse(ImePreferencesSnapshot.from(AppPreference).passwordComposePreference)

        AppPreference.show_candidates_password_compose = true
        assertEquals(true, AppPreference.show_candidates_password_compose)
        assertTrue(ImePreferencesSnapshot.from(AppPreference).passwordComposePreference)
    }

    @Test
    fun searchIndexFindsSettingOnceAndSearchFilterKeepsParentDependency() {
        for (scope in SettingSearchScope.entries) {
            val matches = SettingSearchIndex.searchable(context, scope)
                .filter { it.key == AppPreference.PASSWORD_COMPOSE_KEY }
            assertEquals("scope=$scope", 1, matches.size)
            assertEquals(
                R.id.legacyCommonSectionFragment,
                SettingDestinations.destinationId(matches.single().destination),
            )
        }

        val manager = PreferenceManager(context)
        val screen = manager.inflateFromResource(context, R.xml.pref_common_legacy, null)
        val visible = LegacyPreferenceResultFilter.filterPreferenceScreen(
            screen = screen,
            targetKey = AppPreference.PASSWORD_COMPOSE_KEY,
            relatedKeys = emptyList(),
        )
        assertTrue(AppPreference.PASSWORD_COMPOSE_KEY in visible)
        assertTrue(AppPreference.HIDE_CANDIDATE_PASSWORD_KEY in visible)
        assertTrue(screen.findPreference<Preference>(AppPreference.PASSWORD_COMPOSE_KEY) != null)
        assertTrue(screen.findPreference<Preference>(AppPreference.HIDE_CANDIDATE_PASSWORD_KEY) != null)
    }

    private fun preferenceKeys(xmlRes: Int): Set<String> {
        val parser = context.resources.getXml(xmlRes)
        return try {
            buildSet {
                while (parser.next() != XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType != XmlPullParser.START_TAG) continue
                    parser.getAttributeValue(ANDROID_NS, "key")?.let(::add)
                }
            }
        } finally {
            parser.close()
        }
    }

    private fun preferenceAttribute(xmlRes: Int, key: String, attrName: String): String? {
        val parser = context.resources.getXml(xmlRes)
        return try {
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG) continue
                if (parser.getAttributeValue(ANDROID_NS, "key") != key) continue
                return parser.getAttributeValue(ANDROID_NS, attrName)
            }
            null
        } finally {
            parser.close()
        }
    }

    private companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}

package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.content.res.XmlResourceParser
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.ImePreferencesSnapshot
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EnglishShiftModePreferenceTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @After
    fun tearDown() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    @Test
    fun preferencesDefaultToFalse_andPersistThroughAppPreferenceAndSnapshot() {
        assertFalse(AppPreference.tenkey_english_shift_mode_preference)
        assertFalse(AppPreference.sumire_english_shift_mode_preference)
        val defaultSnapshot = ImePreferencesSnapshot.from(AppPreference)
        assertFalse(defaultSnapshot.tenkeyEnglishShiftModePreference)
        assertFalse(defaultSnapshot.sumireEnglishShiftModePreference)

        AppPreference.tenkey_english_shift_mode_preference = true
        AppPreference.sumire_english_shift_mode_preference = true

        assertTrue(AppPreference.tenkey_english_shift_mode_preference)
        assertTrue(AppPreference.sumire_english_shift_mode_preference)
        val enabledSnapshot = ImePreferencesSnapshot.from(AppPreference)
        assertTrue(enabledSnapshot.tenkeyEnglishShiftModePreference)
        assertTrue(enabledSnapshot.sumireEnglishShiftModePreference)
    }

    @Test
    fun xmlScreensDeclareBothPreferencesWithDefaultFalse_andSearchIndexContainsBoth() {
        val kanaDefault = findPreferenceDefaultValue(R.xml.pref_kana, AppPreference.TENKEY_ENGLISH_SHIFT_MODE_KEY)
        assertEquals("false", kanaDefault)

        val sumireDefault = findPreferenceDefaultValue(R.xml.pref_sumire, AppPreference.SUMIRE_ENGLISH_SHIFT_MODE_KEY)
        assertEquals("false", sumireDefault)

        val entries = SettingSearchIndex.searchable(context)
        assertNotNull(entries.firstOrNull { it.key == AppPreference.TENKEY_ENGLISH_SHIFT_MODE_KEY })
        assertNotNull(entries.firstOrNull { it.key == AppPreference.SUMIRE_ENGLISH_SHIFT_MODE_KEY })
    }

    private fun findPreferenceDefaultValue(xmlResId: Int, targetKey: String): String? {
        val androidNs = "http://schemas.android.com/apk/res/android"
        val parser: XmlResourceParser = context.resources.getXml(xmlResId)
        parser.use {
            var event = it.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    val key = it.getAttributeValue(androidNs, "key")
                    if (key == targetKey) {
                        return it.getAttributeValue(androidNs, "defaultValue")
                    }
                }
                event = it.next()
            }
        }
        return null
    }
}

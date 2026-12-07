package com.kazumaproject.markdownhelperkeyboard.setting_activity

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QwertyRomajiGlidePreferenceTest {
    @Test
    fun glideIsOffInitiallyAndRespectsOptInWhenSettingsAreOpenedAgain() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)

        assertFalse(AppPreference.qwerty_romaji_glide_input_preference)
        PreferenceManager.setDefaultValues(context, R.xml.pref_qwerty_romaji, true)
        assertFalse(AppPreference.qwerty_romaji_glide_input_preference)

        AppPreference.qwerty_romaji_glide_input_preference = true
        PreferenceManager.setDefaultValues(context, R.xml.pref_qwerty_romaji, true)
        assertTrue(AppPreference.qwerty_romaji_glide_input_preference)
    }
}

package com.kazumaproject.markdownhelperkeyboard.setting_activity

import android.app.Application
import android.content.Context
import android.view.ContextThemeWrapper
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.ImePreferencesSnapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShortcutToolbarDefaultsTest {
    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_MarkdownKeyboard
    )

    @Test
    fun firstLaunchEnablesBothSwitchesAndRespectsLaterChanges() {
        AppPreference.init(context)
        val snapshot = ImePreferencesSnapshot.from(AppPreference)
        assertTrue(snapshot.shortcutTollbarVisibility)
        assertTrue(snapshot.shortcutToolbarIntegratedInSuggestion)

        val screen = PreferenceManager(context)
            .inflateFromResource(context, R.xml.pref_common_legacy, null)
        val visibility = requireNotNull(
            screen.findPreference<SwitchPreferenceCompat>("shortcut_toolbar_visibility_preference")
        )
        val integration = requireNotNull(
            screen.findPreference<SwitchPreferenceCompat>("shortcut_toolbar_integrated_in_suggestion_preference")
        )
        assertTrue(visibility.isChecked)
        assertTrue(integration.isChecked)

        integration.isChecked = false
        visibility.isChecked = false
        AppPreference.init(context)
        val afterRestart = ImePreferencesSnapshot.from(AppPreference)
        assertFalse(afterRestart.shortcutTollbarVisibility)
        assertFalse(afterRestart.shortcutToolbarIntegratedInSuggestion)
    }

    @Test
    fun existingPreferencesWithoutToolbarKeysKeepBothSwitchesOff() {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean("save_last_used_keyboard", true).apply()

        AppPreference.init(context)

        assertFalse(AppPreference.shortcut_toolbar_visibility_preference)
        assertFalse(AppPreference.shortcut_toolbar_integrated_in_suggestion_preference)
    }

    @Test
    fun existingStandaloneToolbarKeepsItsPlacement() {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean("shortcut_toolbar_visibility_preference", true).apply()

        AppPreference.init(context)

        assertTrue(AppPreference.shortcut_toolbar_visibility_preference)
        assertFalse(AppPreference.shortcut_toolbar_integrated_in_suggestion_preference)
    }
}

package com.kazumaproject.markdownhelperkeyboard.setting_activity

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NavigationPreferenceListenerTest {
    @Test
    fun pendingSettingsWriteReleasesOldActivityAfterRecreationAndClose() {
        // SharedPreferences can retain the original listener until its write completes.
        lateinit var first: DisposablePreferenceListener
        lateinit var second: DisposablePreferenceListener
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.awaitSettingsContentReady()
            scenario.onActivity { first = it.navigationListener() }
            assertNotNull(first.callback())

            scenario.recreate()
            scenario.awaitSettingsContentReady()
            scenario.onActivity { second = it.navigationListener() }
            assertNotSame(first, second)
            assertNull(first.callback())
            assertNotNull(second.callback())
        }
        assertNull(second.callback())
    }

    private fun MainActivity.navigationListener() =
        MainActivity::class.java.getDeclaredField("navigationPreferencesListener")
            .apply { isAccessible = true }.get(this) as DisposablePreferenceListener

    private fun DisposablePreferenceListener.callback() =
        DisposablePreferenceListener::class.java.getDeclaredField("callback")
            .apply { isAccessible = true }.get(this)
}

package com.kazumaproject.markdownhelperkeyboard.setting_activity

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.LegacyCommonPreferenceFragment
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingSearchIndex
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingSearchScope
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PurposeSettingsPagesInstrumentedTest {
    private fun host(activity: MainActivity) = activity.supportFragmentManager
        .findFragmentById(R.id.nav_host_fragment_activity_main) as NavHostFragment
    private fun page(activity: MainActivity) = host(activity).childFragmentManager
        .primaryNavigationFragment as? LegacyCommonPreferenceFragment

    private fun await(scenario: ActivityScenario<MainActivity>, message: String, condition: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            scenario.onActivity { ready = condition(it) }
            if (ready) return
            SystemClock.sleep(50)
        }
        fail(message)
    }

    private fun awaitInitialNavigation(scenario: ActivityScenario<MainActivity>) {
        scenario.awaitSettingsContentReady()
        // The home page can still redirect to keyboard setup after the nav host is ready.
        await(scenario, "Initial keyboard status check did not finish") { activity ->
            val current = host(activity).childFragmentManager.primaryNavigationFragment
            current?.isResumed == true &&
                current.view?.findViewById<View>(R.id.settings_loading_overlay)?.visibility != View.VISIBLE
        }
    }

    @Test fun commonIndexOpensAllTenSectionsAndRestoresItsPositionInBothModes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assumeTrue(context.packageName.endsWith(".settingsuxreview"))
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val mode = prefs.getBoolean("setting_use_new_home_screen_preference", true)
        try {
            for (newHome in listOf(false, true)) {
                prefs.edit().putBoolean("setting_use_new_home_screen_preference", newHome).commit()
                ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                    awaitInitialNavigation(scenario)
                    scenario.onActivity { host(it).navController.navigate(R.id.legacyCommonPreferenceFragment) }
                    val shortcuts = buildList {
                        add("setting_route_optimization")
                        if (CandidateRerankerProvider.isSupported) add("setting_route_nazuna_preferences")
                    }
                    val keys = listOf(
                        "selection", "size", "touch", "editing", "candidates",
                        "clipboard", "symbols", "feedback", "privacy", "app",
                    ).map { "settings_common_$it" }
                    val index = shortcuts + keys
                    fun indexReady(activity: MainActivity): Boolean {
                        val fragment = page(activity) ?: return false
                        return fragment.preferenceScreen?.preferenceCount == index.size && fragment.listView.adapter != null
                    }
                    await(scenario, "Common index did not load", ::indexReady)
                    val expected = mutableMapOf<String, List<String>>()
                    scenario.onActivity { activity ->
                        val screen = page(activity)!!.preferenceScreen
                        index.forEachIndexed { position, key ->
                            val item = screen.getPreference(position)
                            assertEquals(key, item.key)
                            assertFalse("Index entries must be destinations", item is PreferenceGroup)
                        }
                        // Compare every page with its original XML group, including previews and hidden items.
                        val original = PreferenceManager(activity).inflateFromResource(activity, R.xml.pref_common_legacy, null)
                        for (key in keys) {
                            val group = requireNotNull(original.findPreference<PreferenceGroup>(key))
                            expected[key] = (0 until group.preferenceCount).map { group.getPreference(it).key }
                        }
                    }
                    // The optional delete scrubber adds a switch and a preview as a pair.
                    val scrubber = listOf(
                        "delete_key_long_press_scrubber_preference",
                        "delete_key_long_press_scrubber_preview",
                    )
                    val editing = expected.getValue("settings_common_editing")
                    val additions = editing.filter { it in scrubber }
                    if (additions.isNotEmpty()) assertEquals(scrubber, additions)
                    var total = 0
                    for (key in keys) {
                        scenario.onActivity { page(it)!!.findPreference<Preference>(key)!!.performClick() }
                        await(scenario, "Section $key did not open") { host(it).navController.currentDestination?.id == R.id.legacyCommonSectionFragment && page(it)?.preferenceScreen?.preferenceCount == 1 && page(it)?.listView?.adapter != null }
                        scenario.onActivity { activity ->
                            val group = page(activity)!!.preferenceScreen.getPreference(0) as PreferenceGroup
                            assertEquals(key, group.key)
                            val children = (0 until group.preferenceCount).map { group.getPreference(it).key }
                            assertEquals(key, expected.getValue(key), children)
                            val extra = if (key == "settings_common_editing") additions.size else 0
                            assertTrue(key, group.preferenceCount - extra in 2..12)
                            assertFalse(group.isSelectable)
                            total += group.preferenceCount
                            assertTrue(host(activity).navController.popBackStack())
                        }
                        await(scenario, "Common index did not return", ::indexReady)
                    }
                    assertEquals("Every original setting must remain reachable", 65 + additions.size, total)
                    var position = 0
                    var offset = 0
                    scenario.onActivity { (page(it)!!.listView.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(7, 0) }
                    SystemClock.sleep(250)
                    scenario.onActivity {
                        val manager = page(it)!!.listView.layoutManager as LinearLayoutManager
                        position = manager.findFirstVisibleItemPosition()
                        offset = manager.findViewByPosition(position)!!.top
                        page(it)!!.findPreference<Preference>(keys.last())!!.performClick()
                    }
                    await(scenario, "Last section did not load") { page(it)?.preferenceScreen?.preferenceCount == 1 && page(it)?.listView?.adapter != null }
                    scenario.recreate(); scenario.awaitSettingsContentReady()
                    await(scenario, "Section was lost during recreation") { page(it)?.preferenceScreen?.getPreference(0)?.key == keys.last() }
                    scenario.onActivity { assertTrue(host(it).navController.popBackStack()) }
                    await(scenario, "Index scroll position was lost") {
                        val manager = page(it)?.listView?.layoutManager as? LinearLayoutManager
                        indexReady(it) && manager?.findFirstVisibleItemPosition() == position && manager.findViewByPosition(position)?.top == offset
                    }
                }
            }
        } finally {
            prefs.edit().putBoolean("setting_use_new_home_screen_preference", mode).commit()
        }
    }

    @Test fun searchTargetsTheOwningSectionAndKeepsTheSavedPreferenceValue() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assumeTrue(context.packageName.endsWith(".settingsuxreview"))
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val key = "flick_threshold_shape_preference"
        val original = prefs.getString(key, null)
        try {
            prefs.edit().putString(key, "rectangular").commit()
            for (scope in SettingSearchScope.entries) {
                val result = SettingSearchIndex.searchable(context, scope).first { it.key == key }
                val destination = result.legacyTarget?.destinationId
                    ?: com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingDestinations.destinationId(result.destination)
                assertEquals(R.id.legacyCommonSectionFragment, destination)
                ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                    awaitInitialNavigation(scenario)
                    scenario.onActivity {
                        host(it).navController.navigate(destination!!, android.os.Bundle().apply { putString(com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.CommonPreferenceFragment.ARG_HIGHLIGHT_PREFERENCE_KEY, key) })
                    }
                    await(scenario, "Search did not open the owning section") { page(it)?.findPreference<Preference>(key) != null }
                    scenario.onActivity {
                        assertEquals("settings_common_touch", page(it)!!.preferenceScreen.getPreference(0).key)
                        assertEquals("rectangular", prefs.getString(key, null))
                    }
                }
            }
        } finally {
            prefs.edit().apply { if (original == null) remove(key) else putString(key, original) }.commit()
        }
    }
}

package com.kazumaproject.markdownhelperkeyboard.setting_activity.release_notes

import android.content.Context
import android.content.res.Configuration
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingDestinations
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingSearchIndex
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingSearchScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class ReleaseNotesRepositoryTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
        ReleaseNotesRepository.clearCache()
    }

    @Test
    fun parseSortsByVersionCodeDescendingAndMapsTypes() {
        val json = """
            [
              {
                "versionName": "1.7.180",
                "versionCode": 933,
                "date": "2026-12",
                "headline": "v1.7.180",
                "summary": "older",
                "items": [
                  { "type": "fix", "text": "Fixed crash" }
                ]
              },
              {
                "versionName": "1.7.182",
                "versionCode": 939,
                "date": "2026-12",
                "headline": "v1.7.182",
                "summary": "latest",
                "items": [
                  { "type": "performance", "text": "Faster startup" },
                  { "type": "feature", "text": "New toggle", "settingKey": "candidate_fullscreen_button_visibility_preference" }
                ]
              }
            ]
        """.trimIndent()

        val entries = ReleaseNotesRepository.parse(json)
        assertEquals(2, entries.size)
        assertEquals("1.7.182", entries[0].versionName)
        assertEquals(939, entries[0].versionCode)
        assertEquals(ReleaseNoteType.PERFORMANCE, entries[0].items[0].type)
        assertEquals(ReleaseNoteType.FEATURE, entries[0].items[1].type)
        assertEquals("candidate_fullscreen_button_visibility_preference", entries[0].items[1].settingKey)
        assertEquals("1.7.180", entries[1].versionName)
        assertEquals(ReleaseNoteType.FIX, entries[1].items[0].type)
    }

    @Test
    fun parseReturnsEmptyListForMalformedOrBlankJson() {
        assertTrue(ReleaseNotesRepository.parse("").isEmpty())
        assertTrue(ReleaseNotesRepository.parse("{not-an-array").isEmpty())
    }

    @Test
    fun parseToleratesNullFieldsAndRejectsBooleanVersionCodeWithoutWipingValidEntries() {
        val json = """
            [
              {
                "versionName": "bad-bool",
                "versionCode": true,
                "date": "2026-12",
                "items": [{ "type": "fix", "text": "ignored" }]
              },
              {
                "versionName": "1.7.183",
                "versionCode": 942,
                "date": null,
                "headline": null,
                "summary": null,
                "items": [
                  { "type": null, "text": "Valid item with null type", "settingKey": null },
                  { "type": "fix", "text": null }
                ]
              }
            ]
        """.trimIndent()

        val entries = ReleaseNotesRepository.parse(json)
        assertEquals(1, entries.size)
        assertEquals("1.7.183", entries[0].versionName)
        assertEquals(942, entries[0].versionCode)
        assertEquals("", entries[0].date)
        assertEquals("v1.7.183", entries[0].headline)
        assertEquals("Valid item with null type", entries[0].summary)
        assertEquals(1, entries[0].items.size)
        assertEquals(ReleaseNoteType.IMPROVEMENT, entries[0].items[0].type)
        assertNull(entries[0].items[0].settingKey)
    }

    @Test
    fun parseCapsToLatestThreeVersionsAndSupportsOneOrTwo() {
        fun entryJson(name: String, code: Int) = """
            {
              "versionName": "$name",
              "versionCode": $code,
              "date": "2026-12",
              "headline": "v$name",
              "summary": "summary $name",
              "items": [{ "type": "improvement", "text": "change $name" }]
            }
        """.trimIndent()

        val one = ReleaseNotesRepository.parse("[${entryJson("1.0.0", 100)}]")
        assertEquals(listOf("1.0.0"), one.map { it.versionName })

        val two = ReleaseNotesRepository.parse("[${entryJson("1.0.0", 100)}, ${entryJson("1.0.1", 101)}]")
        assertEquals(listOf("1.0.1", "1.0.0"), two.map { it.versionName })

        val four = ReleaseNotesRepository.parse(
            "[${entryJson("1.0.0", 100)}, ${entryJson("1.0.3", 103)}, ${entryJson("1.0.1", 101)}, ${entryJson("1.0.2", 102)}]"
        )
        assertEquals(3, four.size)
        assertEquals(listOf("1.0.3", "1.0.2", "1.0.1"), four.map { it.versionName })
    }

    @Test
    fun bundledReleaseNotesLoadInBothEnglishAndJapaneseAndResolveAnySettingKeys() {
        val jaConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.JAPANESE) }
        val jaContext = context.createConfigurationContext(jaConfig)

        val enEntries = ReleaseNotesRepository.load(context)
        val jaEntries = ReleaseNotesRepository.load(jaContext)

        assertTrue("Bundled EN release notes should have 1..3 entries", enEntries.size in 1..ReleaseNotesRepository.MAX_DISPLAY_VERSIONS)
        assertTrue("Bundled JA release notes should have 1..3 entries", jaEntries.size in 1..ReleaseNotesRepository.MAX_DISPLAY_VERSIONS)
        assertEquals(enEntries.map { it.versionCode }, jaEntries.map { it.versionCode })
        assertEquals(enEntries.map { it.versionName }, jaEntries.map { it.versionName })

        val latest = ReleaseNotesRepository.latest(context)
        assertNotNull(latest)
        assertTrue(ReleaseNotesRepository.hasUnread(context, 0))
        assertFalse(ReleaseNotesRepository.hasUnread(context, latest!!.versionCode))
        assertEquals(true, ReleaseNotesRepository.hasUnreadCached(context, 0))
        assertEquals(false, ReleaseNotesRepository.hasUnreadCached(context, latest.versionCode))

        val keys = (enEntries + jaEntries).flatMap { it.items }.mapNotNull { it.settingKey }.distinct()
        if (keys.isNotEmpty()) {
            val resolved = SettingSearchIndex.destinationsForKeys(context, keys).associateBy { it.key }
            keys.forEach { key ->
                val destId = resolved[key]?.let { SettingDestinations.destinationId(it.destination) }
                    ?: SettingDestinations.routeDestinationId(key)
                assertNotNull("Setting shortcut key '$key' must resolve to a valid destination", destId)
            }
        }
    }

    @Test
    fun settingShortcutResolutionWorksForKnownFixtureKey() {
        val key = "candidate_fullscreen_button_visibility_preference"
        val resolved = SettingSearchIndex.destinationsForKeys(context, listOf(key)).singleOrNull()
        assertNotNull(resolved)
        assertNotNull(SettingDestinations.destinationId(resolved!!.destination))
    }

    @Test
    fun gboardHomeCategoriesAllResolveAndLegacySearchExcludesManagementLinks() {
        val categories = SettingDestinations.homeCategories(context)
        assertTrue("Expected at least 10 Gboard categories", categories.size >= 10)
        categories.forEach { category ->
            assertNotNull(
                "Category ${category.key} should have valid destinationId",
                SettingDestinations.destinationId(category.destination),
            )
            assertTrue(category.title.isNotBlank())
        }
        assertNotNull(SettingDestinations.routeDestinationId("setting_route_release_notes"))

        val legacyResults = SettingSearchIndex.searchable(context, SettingSearchScope.LEGACY_TABS)
        assertTrue(
            "Legacy search must not leak setting_management_* routes from pref_dictionary.xml",
            legacyResults.none { it.key.startsWith("setting_management_") },
        )
    }
}

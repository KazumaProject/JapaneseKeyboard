package com.kazumaproject.markdownhelperkeyboard.setting_activity.release_notes

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingDestinations
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingSearchIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReleaseNotesRepositoryTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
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
    fun bundledOfflineReleaseNotesLoadAndResolveSettingKeys() {
        val entries = ReleaseNotesRepository.load(context)
        assertTrue("Bundled release notes should not be empty", entries.isNotEmpty())
        val latest = ReleaseNotesRepository.latest(context)
        assertNotNull(latest)
        assertEquals(entries.first(), latest)

        assertTrue(ReleaseNotesRepository.hasUnread(context, 0))
        assertFalse(ReleaseNotesRepository.hasUnread(context, latest!!.versionCode))

        val keys = entries.flatMap { it.items }.mapNotNull { it.settingKey }
        assertTrue("At least one setting shortcut key expected", keys.isNotEmpty())
        val resolved = SettingSearchIndex.destinationsForKeys(context, keys)
        assertEquals(keys.distinct().size, resolved.size)
    }

    @Test
    fun gboardHomeCategoriesAllResolveToValidDestinations() {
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
    }
}

package com.kazumaproject.markdownhelperkeyboard.custom_keyboard

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardRestartPresentation
import com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CustomKeyboardInputModePersistenceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)

    @Before
    fun setUp() {
        preferences.edit().clear().commit()
        AppPreference.init(context)
    }

    @After
    fun tearDown() {
        preferences.edit().clear().commit()
    }

    @Test
    fun migration57To58_createsInputModesTableWithCascadeForeignKeyAndPreservesLayouts() = runBlocking {
        val dbName = "custom-kb-input-modes-mig-${System.nanoTime()}.db"

        fun openDb(): AppDatabase = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_57_58)
            .allowMainThreadQueries()
            .build()

        try {
            openDb().let { database ->
                try {
                    val sqlDb = database.openHelper.writableDatabase
                    sqlDb.execSQL("DROP TABLE IF EXISTS `custom_keyboard_input_modes`")
                    sqlDb.execSQL(
                        """
                        INSERT INTO `keyboard_layouts`
                        (`layoutId`, `name`, `columnCount`, `rowCount`, `isRomaji`, `isDirectMode`, `createdAt`, `sortOrder`, `stableId`, `isFlexiblePlacementLayout`, `usageMode`, `romajiMapId`)
                        VALUES (1, 'Existing Romaji', 5, 4, 1, 0, 1000, 1, 'stable-existing-1', 0, 'Normal', NULL)
                        """.trimIndent()
                    )
                    sqlDb.execSQL("PRAGMA user_version = 57")
                } finally {
                    database.close()
                }
            }

            openDb().let { migratedDb ->
                try {
                    val dao = migratedDb.keyboardLayoutDao()
                    val repo = KeyboardRepository(dao)

                    val items = repo.getLayoutsWithInputModesNotFlow()
                    assertEquals(1, items.size)
                    assertEquals("Existing Romaji", items.single().layout.name)
                    assertTrue(items.single().layout.isRomaji)
                    assertNull(items.single().savedRomajiMode)
                    assertNull(items.single().savedDirectMode)

                    repo.updateLastRomajiMode(1L, false)
                    assertEquals(false, repo.getInputModeStateOneShot(1L)?.lastRomajiMode)
                    assertNull(repo.getInputModeStateOneShot(1L)?.lastDirectMode)

                    repo.deleteLayoutConfirmed(1L)
                    assertNull(repo.getInputModeStateOneShot(1L))
                } finally {
                    migratedDb.close()
                }
            }
        } finally {
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun repositoryUnifiesTogglePersistenceEditResetDuplicationAndCascadeDelete() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = KeyboardRepository(db.keyboardLayoutDao())
            val template = KeyboardDefaultLayouts.createQwertyTemplateLayout().copy(
                isRomaji = true,
                isDirectMode = false
            )
            val id = repo.saveLayout(template, "Romaji KB", null)

            // Updating only romaji leaves direct null; updating direct preserves romaji.
            repo.updateLastRomajiMode(id, false)
            var state = repo.getInputModeStateOneShot(id)
            assertNotNull(state)
            assertEquals(false, state?.lastRomajiMode)
            assertNull(state?.lastDirectMode)

            repo.updateLastDirectMode(id, true)
            state = repo.getInputModeStateOneShot(id)
            assertEquals(false, state?.lastRomajiMode)
            assertEquals(true, state?.lastDirectMode)

            // Transactionally consistent snapshot via LEFT JOIN reflects both values.
            val joined = repo.getLayoutsWithInputModes().first().single { it.layout.layoutId == id }
            assertEquals(false, joined.savedRomajiMode)
            assertEquals(true, joined.savedDirectMode)

            // Duplicating does not inherit saved toggle overrides.
            repo.duplicateLayout(id)
            val allAfterDup = repo.getLayoutsWithInputModesNotFlow()
            val copy = allAfterDup.single { it.layout.layoutId != id }
            assertTrue(copy.layout.isRomaji)
            assertNull(copy.savedRomajiMode)
            assertNull(copy.savedDirectMode)

            // Saving an edit in the editor clears saved toggle overrides in the same transaction.
            repo.saveLayout(template.copy(isRomaji = true, isDirectMode = false), "Romaji KB", id)
            assertNull(repo.getInputModeStateOneShot(id))
            val joinedAfterSave = repo.getLayoutsWithInputModesNotFlow().single { it.layout.layoutId == id }
            assertTrue(joinedAfterSave.layout.isRomaji)
            assertNull(joinedAfterSave.savedRomajiMode)
            assertNull(joinedAfterSave.savedDirectMode)

            // Deleting a layout cascades to its saved input mode row.
            repo.updateLastRomajiMode(id, false)
            assertNotNull(repo.getInputModeStateOneShot(id))
            repo.deleteLayoutConfirmed(id)
            assertNull(repo.getInputModeStateOneShot(id))

            // Updating a deleted/non-existent layoutId is a safe no-op without FK crash.
            repo.updateLastRomajiMode(id, false)
            repo.updateLastDirectMode(id, true)
            assertNull(repo.getInputModeStateOneShot(id))
        } finally {
            db.close()
        }
    }

    @Test
    fun appPreferenceInitAndBackupImportPurgeRetiredSharedPreferenceModeKeys() {
        preferences.edit()
            .putBoolean("custom_keyboard_last_romaji_mode_legacy-stable-1", false)
            .putBoolean("custom_keyboard_last_direct_mode_legacy-stable-1", true)
            .putBoolean("remember_custom_keyboard_input_mode_preference", true)
            .commit()

        AppPreference.init(context)

        assertFalse(preferences.contains("custom_keyboard_last_romaji_mode_legacy-stable-1"))
        assertFalse(preferences.contains("custom_keyboard_last_direct_mode_legacy-stable-1"))
        assertTrue(AppPreference.remember_custom_keyboard_input_mode_preference == true)

        val legacyBackupJson = """
            {
              "version": 1,
              "entries": [
                { "key": "remember_custom_keyboard_input_mode_preference", "type": "boolean", "value": true },
                { "key": "custom_keyboard_last_romaji_mode_from-backup", "type": "boolean", "value": false },
                { "key": "custom_keyboard_last_direct_mode_from-backup", "type": "boolean", "value": true }
              ]
            }
        """.trimIndent()
        AppPreference.importAllFromJson(legacyBackupJson, replaceAll = true)

        assertFalse(preferences.contains("custom_keyboard_last_romaji_mode_from-backup"))
        assertFalse(preferences.contains("custom_keyboard_last_direct_mode_from-backup"))
        assertTrue(AppPreference.remember_custom_keyboard_input_mode_preference == true)
    }

    @Test
    fun restartPresentationRespectsPreferenceToggleAndFallbackDefaults() {
        AppPreference.remember_custom_keyboard_input_mode_preference = false
        assertTrue(KeyboardRestartPresentation.customRomaji(default = true, saved = false))
        assertFalse(KeyboardRestartPresentation.customDirect(default = false, saved = true))

        AppPreference.remember_custom_keyboard_input_mode_preference = true
        assertFalse(KeyboardRestartPresentation.customRomaji(default = true, saved = false))
        assertTrue(KeyboardRestartPresentation.customRomaji(default = true, saved = null))
        assertTrue(KeyboardRestartPresentation.customDirect(default = false, saved = true))
        assertFalse(KeyboardRestartPresentation.customDirect(default = false, saved = null))
    }
}

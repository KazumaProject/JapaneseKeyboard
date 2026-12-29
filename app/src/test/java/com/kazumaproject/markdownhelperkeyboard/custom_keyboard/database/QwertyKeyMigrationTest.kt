package com.kazumaproject.markdownhelperkeyboard.custom_keyboard.database

import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.KeyDefinition
import com.kazumaproject.markdownhelperkeyboard.database.verifyAppDatabaseMigration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class QwertyKeyMigrationTest {
    @Test fun existingKeysRemainAndMigratedSchemaPassesRoomValidation() {
        verifyAppDatabaseMigration(
            fromVersion = 49,
            prepare = { initial ->
                val db = initial.openHelper.writableDatabase
                db.execSQL("INSERT INTO keyboard_layouts (layoutId, name, columnCount, rowCount, isRomaji, isDirectMode, createdAt, sortOrder, stableId, isFlexiblePlacementLayout, usageMode) VALUES (1, 'Original', 1, 1, 0, 0, 0, 0, 'original', 0, 'Normal')")
                initial.keyboardLayoutDao().insertKeys(listOf(KeyDefinition(ownerLayoutId = 1,
                    label = "Existing", row = 0, column = 0, keyType = KeyType.NORMAL,
                    keyIdentifier = "existing")))
                db.execSQL("ALTER TABLE key_definitions DROP COLUMN popupMapConfigJson")
                db.execSQL("ALTER TABLE key_definitions ADD COLUMN hierarchicalFlickJson TEXT")
                db.execSQL("ALTER TABLE key_definitions DROP COLUMN qwertyConfigJson")
                db.execSQL("ALTER TABLE key_definitions DROP COLUMN longPressAction")
            },
            verify = { migrated ->
                val db = migrated.openHelper.writableDatabase
                db.query("SELECT name FROM keyboard_layouts WHERE layoutId = 1").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("Original", it.getString(0))
                }
                db.query("SELECT label, keyType, qwertyConfigJson FROM key_definitions").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("Existing", it.getString(0))
                    assertEquals("NORMAL", it.getString(1))
                    assertTrue(it.isNull(2))
                }
            },
        )
    }
}

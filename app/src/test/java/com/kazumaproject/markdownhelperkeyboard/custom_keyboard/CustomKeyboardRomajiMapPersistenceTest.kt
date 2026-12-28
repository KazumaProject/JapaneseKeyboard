package com.kazumaproject.markdownhelperkeyboard.custom_keyboard

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.FullKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.KeyDefinition
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.KeyWithFlicks
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.import_export.KeyboardLayoutImportResult
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.import_export.KeyboardLayoutJsonExporter
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.import_export.KeyboardLayoutJsonImporter
import com.kazumaproject.markdownhelperkeyboard.custom_romaji.database.RomajiMapEntity
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository
import com.kazumaproject.markdownhelperkeyboard.repository.RomajiMapRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CustomKeyboardRomajiMapPersistenceTest {

    @Test
    fun migration56To57_addsNullableRomajiMapIdAndPreservesExistingLayouts() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "custom-kb-romaji-mig-${System.nanoTime()}.db"

        fun openDb(): AppDatabase = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_56_57, AppDatabase.MIGRATION_57_58)
            .allowMainThreadQueries()
            .build()

        try {
            openDb().let { database ->
                try {
                    val sqlDb = database.openHelper.writableDatabase
                    sqlDb.execSQL("DROP TABLE `keyboard_layouts`")
                    sqlDb.execSQL(
                        """
                        CREATE TABLE `keyboard_layouts` (
                            `layoutId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `name` TEXT NOT NULL,
                            `columnCount` INTEGER NOT NULL,
                            `rowCount` INTEGER NOT NULL,
                            `isRomaji` INTEGER NOT NULL,
                            `isDirectMode` INTEGER NOT NULL,
                            `createdAt` INTEGER NOT NULL,
                            `sortOrder` INTEGER NOT NULL,
                            `stableId` TEXT NOT NULL,
                            `isFlexiblePlacementLayout` INTEGER NOT NULL,
                            `usageMode` TEXT NOT NULL
                        )
                        """.trimIndent()
                    )
                    sqlDb.execSQL(
                        "CREATE UNIQUE INDEX `index_keyboard_layouts_stableId` ON `keyboard_layouts` (`stableId`)"
                    )
                    sqlDb.execSQL(
                        """
                        INSERT INTO `keyboard_layouts`
                        (`layoutId`, `name`, `columnCount`, `rowCount`, `isRomaji`, `isDirectMode`, `createdAt`, `sortOrder`, `stableId`, `isFlexiblePlacementLayout`, `usageMode`)
                        VALUES (1, 'Legacy Romaji Layout', 5, 4, 1, 0, 1000, 1, 'legacy-stable-1', 0, 'Normal')
                        """.trimIndent()
                    )
                    sqlDb.execSQL("PRAGMA user_version = 56")
                } finally {
                    database.close()
                }
            }

            openDb().let { migratedDb ->
                try {
                    val dao = migratedDb.keyboardLayoutDao()
                    val romajiRepo = RomajiMapRepository(migratedDb.romajiMapDao(), dao)
                    val kbRepo = KeyboardRepository(dao, romajiRepo)

                    val existing = dao.getLayoutsListNotFlow().single()
                    assertEquals("Legacy Romaji Layout", existing.name)
                    assertTrue(existing.isRomaji)
                    assertNull(existing.romajiMapId)

                    val customMapId = romajiRepo.insertAndGetId(
                        RomajiMapEntity(
                            name = "AZIK",
                            mapData = mapOf(";" to ("ん" to 1), "kz" to ("かん" to 2)),
                            isActive = false,
                            isDeletable = true,
                            autoSokuon = true,
                            autoN = false
                        )
                    )
                    val full = kbRepo.getFullLayout(existing.layoutId).first()
                    kbRepo.saveLayout(
                        layout = full.copy(romajiMapId = customMapId),
                        name = existing.name,
                        id = existing.layoutId
                    )
                } finally {
                    migratedDb.close()
                }
            }

            openDb().let { reopenedDb ->
                try {
                    val dao = reopenedDb.keyboardLayoutDao()
                    val romajiRepo = RomajiMapRepository(reopenedDb.romajiMapDao(), dao)
                    val kbRepo = KeyboardRepository(dao, romajiRepo)
                    val saved = dao.getLayoutsListNotFlow().single()
                    assertNotNull(saved.romajiMapId)
                    assertEquals(saved.romajiMapId, kbRepo.getFullLayout(saved.layoutId).first().romajiMapId)

                    // Deleting the assigned Romaji map clears the reference back to null (follow global).
                    val mapToDelete = romajiRepo.getAllMapsOneShot().single { it.id == saved.romajiMapId }
                    romajiRepo.delete(mapToDelete)

                    val cleared = dao.getLayoutsListNotFlow().single()
                    assertNull(cleared.romajiMapId)
                } finally {
                    reopenedDb.close()
                }
            }
        } finally {
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun backupExportImport_bundlesAssignedRomajiMapsAndResolvesWithoutDuplicatesOrCollisions() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val targetDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val sourceRomajiRepo = RomajiMapRepository(sourceDb.romajiMapDao(), sourceDb.keyboardLayoutDao())
            val sourceKbRepo = KeyboardRepository(sourceDb.keyboardLayoutDao(), sourceRomajiRepo)
            sourceRomajiRepo.createDefaultMapIfNotExist()
            val sourceDefaultMap = sourceRomajiRepo.getNonDeletableMap()!!

            val azikId = sourceRomajiRepo.insertAndGetId(
                RomajiMapEntity(
                    name = "AZIK",
                    mapData = mapOf(";" to ("ん" to 1), "kz" to ("かん" to 2)),
                    isActive = false,
                    isDeletable = true,
                    autoSokuon = false,
                    autoN = false
                )
            )
            val collidingId = sourceRomajiRepo.insertAndGetId(
                RomajiMapEntity(
                    name = "MyMap",
                    mapData = mapOf("qa" to ("くぁ" to 2)),
                    isActive = false,
                    isDeletable = true,
                    autoSokuon = true,
                    autoN = false
                )
            )

            // Save 4 layouts: (1) Global (null), (2) Built-in Default, (3 & 4) Shared AZIK, (5) Colliding name
            sourceKbRepo.saveLayout(
                KeyboardLayout(emptyList(), emptyMap(), 5, 4, isRomaji = true, romajiMapId = null),
                "GlobalLayout",
                null
            )
            sourceKbRepo.saveLayout(
                KeyboardLayout(emptyList(), emptyMap(), 5, 4, isRomaji = true, romajiMapId = sourceDefaultMap.id),
                "BuiltInDefaultLayout",
                null
            )
            sourceKbRepo.saveLayout(
                KeyboardLayout(emptyList(), emptyMap(), 5, 4, isRomaji = true, romajiMapId = azikId),
                "AzikLayoutA",
                null
            )
            sourceKbRepo.saveLayout(
                KeyboardLayout(emptyList(), emptyMap(), 5, 4, isRomaji = true, romajiMapId = azikId),
                "AzikLayoutB",
                null
            )
            sourceKbRepo.saveLayout(
                KeyboardLayout(emptyList(), emptyMap(), 5, 4, isRomaji = true, romajiMapId = collidingId),
                "CollidingMapLayout",
                null
            )

            val exportedJson = KeyboardLayoutJsonExporter.toJson(
                fullLayouts = sourceKbRepo.getAllFullLayoutsForExport(),
                romajiMapsById = sourceRomajiRepo.getAllMapsOneShot().associateBy { it.id }
            )

            // Prepare target DB with a different ID for Default map and a conflicting "MyMap" with different rules.
            val targetRomajiRepo = RomajiMapRepository(targetDb.romajiMapDao(), targetDb.keyboardLayoutDao())
            val targetKbRepo = KeyboardRepository(targetDb.keyboardLayoutDao(), targetRomajiRepo)
            val preExistingMyMapId = targetRomajiRepo.insertAndGetId(
                RomajiMapEntity(
                    name = "MyMap",
                    mapData = mapOf("xx" to ("っ" to 2)),
                    isActive = true,
                    isDeletable = true,
                    autoSokuon = true,
                    autoN = true
                )
            )
            val targetDefaultId = targetRomajiRepo.insertAndGetId(
                RomajiMapEntity(
                    name = "デフォルト",
                    mapData = targetRomajiRepo.getDefaultMapData(),
                    isActive = false,
                    isDeletable = false
                )
            )
            assertNotEquals(sourceDefaultMap.id, targetDefaultId)

            val parsed = (KeyboardLayoutJsonImporter.parse(exportedJson) as KeyboardLayoutImportResult.Success).layouts
            val importResult = targetKbRepo.importLayouts(parsed)
            assertTrue(importResult is KeyboardLayoutImportResult.Success)

            val targetLayoutsByName = targetKbRepo.getLayoutsNotFlow().associateBy { it.name }
            val targetMaps = targetRomajiRepo.getAllMapsOneShot()
            val targetMapsById = targetMaps.associateBy { it.id }

            // 1) Global remains null
            assertNull(targetLayoutsByName.getValue("GlobalLayout").romajiMapId)

            // 2) Built-in Default resolves to target DB's non-deletable default ID
            assertEquals(targetDefaultId, targetLayoutsByName.getValue("BuiltInDefaultLayout").romajiMapId)

            // 3 & 4) Shared AZIK map was auto-created once (inactive) and linked to both layouts
            val importedAzikIdA = targetLayoutsByName.getValue("AzikLayoutA").romajiMapId
            val importedAzikIdB = targetLayoutsByName.getValue("AzikLayoutB").romajiMapId
            assertNotNull(importedAzikIdA)
            assertEquals(importedAzikIdA, importedAzikIdB)
            assertEquals(1, targetMaps.count { it.name == "AZIK" })
            val importedAzik = targetMapsById.getValue(importedAzikIdA!!)
            assertFalse("Auto-created map must not hijack global active map", importedAzik.isActive)
            assertFalse(importedAzik.autoSokuon)
            assertFalse(importedAzik.autoN)
            assertEquals(mapOf(";" to ("ん" to 1), "kz" to ("かん" to 2)), importedAzik.mapData)

            // 5) Colliding "MyMap" with different rules did NOT overwrite existing "MyMap", created "MyMap (1)"
            val preExistingAfter = targetMapsById.getValue(preExistingMyMapId)
            assertEquals(mapOf("xx" to ("っ" to 2)), preExistingAfter.mapData)
            assertTrue(preExistingAfter.isActive)
            val collidingAssignedId = targetLayoutsByName.getValue("CollidingMapLayout").romajiMapId!!
            assertNotEquals(preExistingMyMapId, collidingAssignedId)
            val createdRenamedMap = targetMapsById.getValue(collidingAssignedId)
            assertEquals("MyMap (1)", createdRenamedMap.name)
            assertEquals(mapOf("qa" to ("くぁ" to 2)), createdRenamedMap.mapData)
            assertFalse(createdRenamedMap.autoN)

            // Re-importing the exact same backup reuses both "AZIK" and the renamed "MyMap (1)"
            // instead of proliferating "MyMap (2)", "MyMap (3)", etc.
            val secondParsed = (KeyboardLayoutJsonImporter.parse(exportedJson) as KeyboardLayoutImportResult.Success).layouts
            targetKbRepo.importLayouts(secondParsed)
            val mapsAfterSecondImport = targetRomajiRepo.getAllMapsOneShot()
            assertEquals(1, mapsAfterSecondImport.count { it.name == "AZIK" })
            assertEquals(1, mapsAfterSecondImport.count { it.name.startsWith("MyMap (") })
            val reimportedAzikLayout = targetKbRepo.getLayoutsNotFlow().first { it.name == "AzikLayoutA (1)" }
            assertEquals(importedAzikIdA, reimportedAzikLayout.romajiMapId)
            val reimportedCollidingLayout = targetKbRepo.getLayoutsNotFlow().first { it.name == "CollidingMapLayout (1)" }
            assertEquals(collidingAssignedId, reimportedCollidingLayout.romajiMapId)
        } finally {
            sourceDb.close()
            targetDb.close()
        }
    }

    private suspend fun <T> withRepositories(
        block: suspend (KeyboardRepository, RomajiMapRepository) -> T
    ): T {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val maps = RomajiMapRepository(db.romajiMapDao(), db.keyboardLayoutDao())
            maps.createDefaultMapIfNotExist()
            return block(KeyboardRepository(db.keyboardLayoutDao(), maps), maps)
        } finally {
            db.close()
        }
    }

    @Test
    fun backupPreservesNumberedAndPlainMapAssignmentsAndAnExplicitlyEmptyMap() = runBlocking {
        val json = exportAssignedLayouts("MyMap (1)", "MyMap", "Empty")
        val layouts = (KeyboardLayoutJsonImporter.parse(json) as KeyboardLayoutImportResult.Success).layouts
        withRepositories { keyboards, maps ->
            repeat(2) {
                assertTrue(keyboards.importLayouts(layouts) is KeyboardLayoutImportResult.Success)
            }
            val restored = maps.getAllMapsOneShot().filter { it.isDeletable }
            assertEquals(3, restored.size)
            val empty = restored.single { it.name == "Empty" }
            assertTrue(empty.mapData.isEmpty())
            assertFalse(empty.autoN)
            assertFalse(empty.autoSokuon)
            val numbered = restored.single { it.name == "MyMap (1)" }
            val plain = restored.single { it.name == "MyMap" }
            val saved = keyboards.getLayoutsNotFlow().associateBy { it.name }
            for (suffix in listOf("", " (1)")) {
                assertEquals(numbered.id, saved.getValue("Keyboard 0$suffix").romajiMapId)
                assertEquals(plain.id, saved.getValue("Keyboard 1$suffix").romajiMapId)
                assertEquals(empty.id, saved.getValue("Keyboard 2$suffix").romajiMapId)
            }
            // The numbered map has a lower ID. It must not win even if only the plain name is imported.
            assertTrue(keyboards.importLayouts(listOf(layouts[1])) is KeyboardLayoutImportResult.Success)
            maps.delete(numbered)
            val afterDelete = keyboards.getLayoutsNotFlow().associateBy { it.name }
            assertNull(afterDelete.getValue("Keyboard 0").romajiMapId)
            assertEquals(plain.id, afterDelete.getValue("Keyboard 1").romajiMapId)
            assertEquals(plain.id, afterDelete.getValue("Keyboard 1 (2)").romajiMapId)
        }
    }

    @Test
    fun nameConflictDoesNotClaimAnExplicitNumberedMapEvenWhenPlainMapComesFirst() = runBlocking {
        val json = exportAssignedLayouts("MyMap", "MyMap (1)")
        val layouts = (KeyboardLayoutJsonImporter.parse(json) as KeyboardLayoutImportResult.Success).layouts
        withRepositories { keyboards, maps ->
            val original = maps.insertAndGetId(
                RomajiMapEntity(name = "MyMap", mapData = mapOf("xx" to ("っ" to 2)))
            )
            repeat(2) {
                assertTrue(keyboards.importLayouts(layouts) is KeyboardLayoutImportResult.Success)
            }
            val restored = maps.getAllMapsOneShot().filter { it.isDeletable }
            assertEquals(3, restored.size)
            assertEquals(original, restored.single { it.name == "MyMap" }.id)
            val byName = keyboards.getLayoutsNotFlow().associateBy { it.name }
            val renamedId = restored.single { it.name == "MyMap (2)" }.id
            val numberedId = restored.single { it.name == "MyMap (1)" }.id
            for (suffix in listOf("", " (1)")) {
                assertEquals(renamedId, byName.getValue("Keyboard 0$suffix").romajiMapId)
                assertEquals(numberedId, byName.getValue("Keyboard 1$suffix").romajiMapId)
            }
        }
    }

    private suspend fun exportAssignedLayouts(vararg names: String): String =
        withRepositories { keyboards, maps ->
            val template = KeyboardDefaultLayouts.createQwertyTemplateLayout()
            names.forEachIndexed { index, name ->
                val mapId = maps.insertAndGetId(
                    RomajiMapEntity(
                        name = name,
                        mapData = if (name == "Empty") emptyMap() else mapOf("ka" to ("か" to 2)),
                        autoN = false,
                        autoSokuon = false
                    )
                )
                keyboards.saveLayout(
                    template.copy(isRomaji = true, romajiMapId = mapId),
                    "Keyboard $index", null
                )
            }
            KeyboardLayoutJsonExporter.toJson(
                keyboards.getAllFullLayoutsForExport().sortedBy { it.layout.layoutId },
                maps.getAllMapsOneShot().associateBy { it.id }
            )
        }

    @Test
    fun exporterWithoutMapLookup_omitsBrokenOrphanMapReferenceCleanly() {
        val orphanLayout = FullKeyboardLayout(
            layout = CustomKeyboardLayout(
                layoutId = 10,
                name = "OrphanRomajiMap",
                columnCount = 1,
                rowCount = 1,
                isRomaji = true,
                stableId = "orphan-stable",
                romajiMapId = 9999L
            ),
            keysWithFlicks = listOf(
                KeyWithFlicks(
                    key = KeyDefinition(
                        keyId = 1,
                        ownerLayoutId = 10,
                        label = "a",
                        row = 0,
                        column = 0,
                        keyType = KeyType.NORMAL,
                        keyIdentifier = "k1"
                    ),
                    flicks = emptyList(),
                    circularFlicks = emptyList(),
                    twoStepFlicks = emptyList(),
                    longPressFlicks = emptyList(),
                    twoStepLongPressFlicks = emptyList()
                )
            ),
            spacers = emptyList()
        )
        val json = KeyboardLayoutJsonExporter.toJson(listOf(orphanLayout), emptyMap())
        val parsed = (KeyboardLayoutJsonImporter.parse(json) as KeyboardLayoutImportResult.Success).layouts.single()
        assertNull(parsed.assignedRomajiMap)
        assertNull(parsed.layout.romajiMapId)
    }
}

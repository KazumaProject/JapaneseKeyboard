package com.kazumaproject.markdownhelperkeyboard.database

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.ime_service.di.AppModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse

/** Run the production Room migration chain in a fresh Robolectric application. */
internal fun verifyAppDatabaseMigration(
    fromVersion: Int,
    prepare: suspend (AppDatabase) -> Unit,
    verify: suspend (AppDatabase) -> Unit = {},
    verifyAfterReopen: (suspend (AppDatabase) -> Unit)? = null,
) = runBlocking<Unit>(Dispatchers.IO) {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val name = "learn_database"
    check(!context.getDatabasePath(name).exists()) { "Migration fixture requires a fresh database" }

    suspend fun withDatabase(block: suspend (AppDatabase) -> Unit) {
        val database = AppModule.providesLearnDatabase(context)
        try {
            val db = database.openHelper.writableDatabase
            assertEquals(58, db.version)
            db.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            block(database)
        } finally {
            database.close()
        }
    }

    try {
        withDatabase { initial ->
            prepare(initial)
            val db = initial.openHelper.writableDatabase
            db.removePost52SchemaAdditions()
            db.execSQL("PRAGMA user_version = $fromVersion")
            assertEquals(fromVersion, db.version)
        }
        withDatabase(verify)
        if (verifyAfterReopen != null) withDatabase(verifyAfterReopen)
    } finally {
        context.deleteDatabase(name)
    }
}

// The v46–50 fixtures already reconstruct their historical key, romaji and NG tables.
// Undo the later changes to the other tables so Room can apply migrations 52 through 58.
private fun SupportSQLiteDatabase.removePost52SchemaAdditions() {
    execSQL("DROP TABLE custom_keyboard_input_modes")
    execSQL("ALTER TABLE keyboard_layouts DROP COLUMN romajiMapId")
    execSQL("DROP TABLE learn_event_seq_meta")
    execSQL("DROP TABLE learn_bigram_table")
    for (column in listOf("lastUsedEventSeq", "baseScore", "explicitCount", "penaltyCount", "isManualScore")) {
        execSQL("ALTER TABLE learn_table DROP COLUMN $column")
    }
}

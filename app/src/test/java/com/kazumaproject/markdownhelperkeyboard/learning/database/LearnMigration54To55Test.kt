package com.kazumaproject.markdownhelperkeyboard.learning.database

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LearnMigration54To55Test {

    @Test
    fun migration54To55AddsLastUsedEventSeqWithZeroDefaultAndPreservesExistingRows() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "learn-migration-54-55-${System.nanoTime()}.db"
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE learn_table (
                                id INTEGER PRIMARY KEY AUTOINCREMENT,
                                input TEXT NOT NULL,
                                out TEXT NOT NULL,
                                score INTEGER NOT NULL,
                                leftId INTEGER,
                                rightId INTEGER,
                                usageCount INTEGER NOT NULL DEFAULT 1,
                                lastUsedAt INTEGER NOT NULL DEFAULT 0,
                                isPhrase INTEGER NOT NULL DEFAULT 0,
                                baseScore INTEGER NOT NULL DEFAULT 4500,
                                explicitCount INTEGER NOT NULL DEFAULT 0,
                                penaltyCount INTEGER NOT NULL DEFAULT 0,
                                isManualScore INTEGER NOT NULL DEFAULT 0
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        try {
            val db = helper.writableDatabase
            db.execSQL(
                "INSERT INTO learn_table (input, out, score, usageCount, lastUsedAt, isPhrase, baseScore, explicitCount, penaltyCount, isManualScore) VALUES ('こうせい', '構成', 2200, 4, 1000, 0, 4500, 2, 0, 0)"
            )

            AppDatabase.MIGRATION_54_55.migrate(db)

            db.query("SELECT input, out, usageCount, lastUsedEventSeq FROM learn_table")
                .use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("こうせい", cursor.getString(0))
                    assertEquals("構成", cursor.getString(1))
                    assertEquals(4, cursor.getInt(2))
                    assertEquals(0L, cursor.getLong(3))
                }

            db.execSQL(
                "INSERT INTO learn_table (input, out, score, usageCount, lastUsedAt, isPhrase, baseScore, explicitCount, penaltyCount, isManualScore, lastUsedEventSeq) VALUES ('すみれ', 'スミレ', 1800, 2, 2000, 0, 4500, 1, 0, 0, 42)"
            )
            db.query("SELECT COALESCE(MAX(lastUsedEventSeq), 0) FROM learn_table")
                .use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(42L, cursor.getLong(0))
                }

            // Simulate upgrading a pre-meta v55 DB to v56: table is created and seeded with MAX(lastUsedEventSeq).
            AppDatabase.MIGRATION_55_56.migrate(db)
            db.query("SELECT lastEventSeq FROM learn_event_seq_meta WHERE id = 1")
                .use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(42L, cursor.getLong(0))
                }

            db.execSQL("INSERT OR REPLACE INTO learn_event_seq_meta (id, lastEventSeq) VALUES (1, 10000)")
            db.query("SELECT lastEventSeq FROM learn_event_seq_meta WHERE id = 1")
                .use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(10_000L, cursor.getLong(0))
                }
        } finally {
            helper.close()
            context.deleteDatabase(name)
        }
    }
}

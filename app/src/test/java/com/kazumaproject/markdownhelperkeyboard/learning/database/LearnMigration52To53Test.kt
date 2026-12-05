package com.kazumaproject.markdownhelperkeyboard.learning.database

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LearnMigration52To53Test {

    @Test
    fun migration52To53NormalizesSaturatedZeroScoreAndPreservesUsageAsExplicitCount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "learn-migration-52-53-${System.nanoTime()}.db"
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
                                isPhrase INTEGER NOT NULL DEFAULT 0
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
                "INSERT INTO learn_table (input, out, score, usageCount, lastUsedAt, isPhrase) VALUES ('こうせい', '構成', 0, 5, 1000, 0)"
            )
            db.execSQL(
                "INSERT INTO learn_table (input, out, score, usageCount, lastUsedAt, isPhrase) VALUES ('すみれ', '菫', 4200, 2, 2000, 0)"
            )

            AppDatabase.MIGRATION_52_53.migrate(db)

            db.query("SELECT input, baseScore, explicitCount, penaltyCount, isManualScore FROM learn_table ORDER BY input ASC")
                .use { cursor ->
                    cursor.moveToFirst()
                    assertEquals("こうせい", cursor.getString(0))
                    assertEquals(4500, cursor.getInt(1))
                    assertEquals(5, cursor.getInt(2))
                    assertEquals(0, cursor.getInt(3))
                    assertEquals(0, cursor.getInt(4))

                    cursor.moveToNext()
                    assertEquals("すみれ", cursor.getString(0))
                    assertEquals(4200, cursor.getInt(1))
                    assertEquals(2, cursor.getInt(2))
                    assertEquals(0, cursor.getInt(3))
                    assertEquals(0, cursor.getInt(4))
                }
        } finally {
            helper.close()
            context.deleteDatabase(name)
        }
    }
}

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
class LearnMigration53To54Test {

    @Test
    fun migration53To54CreatesLearnBigramTableAndExpectedIndices() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "learn-migration-53-54-${System.nanoTime()}.db"
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        try {
            val db = helper.writableDatabase
            AppDatabase.MIGRATION_53_54.migrate(db)

            db.execSQL(
                "INSERT INTO learn_bigram_table (prevOut, nextInput, nextOut, usageCount, lastUsedAt) VALUES ('お疲れ様です', 'よろしく', 'よろしくお願いします', 2, 1000)"
            )

            db.query("SELECT prevOut, nextInput, nextOut, usageCount, lastUsedAt FROM learn_bigram_table")
                .use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("お疲れ様です", cursor.getString(0))
                    assertEquals("よろしく", cursor.getString(1))
                    assertEquals("よろしくお願いします", cursor.getString(2))
                    assertEquals(2, cursor.getInt(3))
                    assertEquals(1000L, cursor.getLong(4))
                }

            val indexNames = mutableSetOf<String>()
            db.query("PRAGMA index_list('learn_bigram_table')").use { cursor ->
                while (cursor.moveToNext()) {
                    indexNames.add(cursor.getString(1))
                }
            }
            assertTrue("index_learn_bigram_table_prevOut_nextInput_nextOut" in indexNames)
            assertTrue("index_learn_bigram_table_prevOut_lastUsedAt" in indexNames)
            assertTrue("index_learn_bigram_table_prevOut_nextInput" in indexNames)
        } finally {
            helper.close()
            context.deleteDatabase(name)
        }
    }
}

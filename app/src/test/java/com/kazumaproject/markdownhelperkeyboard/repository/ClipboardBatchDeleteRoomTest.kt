package com.kazumaproject.markdownhelperkeyboard.repository

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.data.clipboard.ClipboardItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardFileStore
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipboardBatchDeleteRoomTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val repo = ClipboardHistoryRepository(db.clipboardHistoryDao(), ClipboardFileStore(context))

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun rejectedBatchDeletePreservesFullText() = runBlocking {
        val original = "x".repeat(200)
        repo.insertFromClipboard(ClipboardItem.Text(id = 0L, text = original))
        val item = repo.getHistorySnapshot().single()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_write BEFORE DELETE ON clipboard_history " +
                "BEGIN SELECT RAISE(ABORT, 'reject write'); END"
        )

        val error = runCatching { repo.deleteByIds(listOf(item.id)) }.exceptionOrNull()

        assertTrue(error is SQLiteException)
        assertEquals(item, repo.getHistorySnapshot().single())
        assertEquals(original, repo.getFullText(item))
        assertEquals(1, File(item.contentPath).parentFile!!.listFiles()!!.size)
    }
}

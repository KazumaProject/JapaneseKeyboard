package com.kazumaproject.markdownhelperkeyboard.repository

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.data.clipboard.ClipboardItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardFileStore
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryDao
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryItem
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    private val fileStore = ClipboardFileStore(context)
    private val repo = ClipboardHistoryRepository(db.clipboardHistoryDao(), fileStore)

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun rejectedBatchDeletePreservesFullText() = assertRejectedWritePreservesText("DELETE") {
        repo.deleteByIds(listOf(it.id))
    }

    @Test
    fun rejectedSingleDeletePreservesFullText() = assertRejectedWritePreservesText("DELETE") {
        repo.deleteById(it.id)
    }

    @Test
    fun rejectedExpiryPreservesFullText() = assertRejectedWritePreservesText("DELETE") {
        repo.deleteExpiredUnpinnedItems(retentionHours = 1)
    }

    @Test
    fun rejectedClearPreservesFullText() = assertRejectedWritePreservesText("DELETE") {
        repo.deleteAll()
    }

    @Test
    fun rejectedEditPreservesFullText() = assertRejectedWritePreservesText("UPDATE") {
        repo.updateTextContent(it, "replacement")
    }

    private fun assertRejectedWritePreservesText(
        operation: String,
        write: suspend (ClipboardHistoryItem) -> Unit,
    ) = runBlocking {
        val original = "x".repeat(200)
        repo.insertFromClipboard(ClipboardItem.Text(id = 0L, text = original))
        val item = repo.getHistorySnapshot().single().copy(timestamp = 0L)
        repo.update(item)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_write BEFORE $operation ON clipboard_history " +
                "BEGIN SELECT RAISE(ABORT, 'reject write'); END"
        )

        val error = runCatching { write(item) }.exceptionOrNull()

        assertTrue(error is SQLiteException)
        assertEquals(item, repo.getHistorySnapshot().single())
        assertEquals(original, repo.getFullText(item))
        assertEquals(1, File(item.contentPath).parentFile!!.listFiles()!!.size)
    }

    @Test
    fun clearingHistoryDuringAnIncomingSaveKeepsTheNewClipsFile() = runBlocking {
        val dao = db.clipboardHistoryDao()
        val clearBeforeInsert = object : ClipboardHistoryDao by dao {
            override suspend fun insert(item: ClipboardHistoryItem): Long {
                // The new file has been written, but the row is not visible to deleteAll yet.
                repo.deleteAll()
                return dao.insert(item)
            }
        }
        repo.insertFromClipboard(ClipboardItem.Text(id = 0L, text = "old"))
        val old = repo.getHistorySnapshot().single()
        val text = "x".repeat(200)
        ClipboardHistoryRepository(clearBeforeInsert, fileStore)
            .insertFromClipboard(ClipboardItem.Text(id = 0L, text = text))

        assertEquals(text, repo.getFullText(repo.getHistorySnapshot().single()))
        assertFalse(File(old.contentPath).exists())
    }

    @Test
    fun successfulEditsAndDeletesRemoveObsoleteFiles() = runBlocking {
        repo.insertFromClipboard(ClipboardItem.Text(id = 0L, text = "before"))
        val original = repo.getHistorySnapshot().single()
        repo.updateTextContent(original, "after")
        val edited = repo.getHistorySnapshot().single()
        assertEquals("after", repo.getFullText(edited))
        assertFalse(File(original.contentPath).exists())
        repo.deleteById(edited.id)
        assertFalse(File(edited.contentPath).exists())

        repo.insertFromClipboard(ClipboardItem.Text(id = 0L, text = "expired"))
        val expired = repo.getHistorySnapshot().single().copy(timestamp = 0L)
        repo.update(expired)
        repo.insertFromClipboard(ClipboardItem.Text(id = 0L, text = "pinned"), isPinned = true)
        assertEquals(1, repo.deleteExpiredUnpinnedItems(retentionHours = 1))
        assertFalse(File(expired.contentPath).exists())
        val pinned = repo.getHistorySnapshot().single()
        assertEquals("pinned", repo.getFullText(pinned))
        repo.deleteAll()
        assertTrue(repo.getHistorySnapshot().isEmpty())
        assertFalse(File(pinned.contentPath).exists())
    }
}

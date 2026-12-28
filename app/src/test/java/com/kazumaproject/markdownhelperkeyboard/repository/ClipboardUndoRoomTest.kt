package com.kazumaproject.markdownhelperkeyboard.repository

import android.content.Context
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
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
class ClipboardUndoRoomTest {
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
    fun rejectedTextUpdatePreservesFullText() = runBlocking {
        val original = "x".repeat(200)
        repo.insertFromClipboard(ClipboardItem.Text(id = 0L, text = original))
        val item = repo.getHistorySnapshot().single()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_write BEFORE UPDATE ON clipboard_history " +
                "BEGIN SELECT RAISE(ABORT, 'reject write'); END"
        )

        val error = runCatching { repo.updateTextContentById(item.id, "updated") }.exceptionOrNull()

        assertTrue(error is SQLiteException)
        assertEquals(item, repo.getHistorySnapshot().single())
        assertEquals(original, repo.getFullText(item))
        assertEquals(1, File(item.contentPath).parentFile!!.listFiles()!!.size)
    }

    @Test
    fun rejectedSecondBatchPreservesTextAndImageFiles() = runBlocking {
        repeat(500) {
            repo.insertFromClipboard(ClipboardItem.Text(id = 0L, text = "clip $it"))
        }
        repo.insertFromClipboard(ClipboardItem.Image(0L, Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)))
        val items = repo.getHistorySnapshot()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_delete BEFORE DELETE ON clipboard_history " +
                "WHEN OLD.id = ${items.last().id} BEGIN SELECT RAISE(ABORT, 'reject delete'); END"
        )

        val error = runCatching { repo.deleteByIdsWithUndo(items.map { it.id }) }.exceptionOrNull()

        assertTrue(error is SQLiteException)
        assertEquals(items, repo.getHistorySnapshot())
        assertTrue(items.all { File(it.contentPath).isFile })
        assertTrue(File(context.filesDir, "clipboard_history/undo_staging").listFiles()!!.isEmpty())
    }

    @Test
    fun successfulDeleteAndUndoRoundTripsLongTextAndImage() = runBlocking {
        val original = "x".repeat(200)
        repo.insertFromClipboard(ClipboardItem.Text(id = 0L, text = original), isPinned = true)
        repo.insertFromClipboard(ClipboardItem.Image(0L, Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)))
        val items = repo.getHistorySnapshot()
        val imageBytes = File(items.single { !it.isPinned }.contentPath).readBytes()

        val records = repo.deleteByIdsWithUndo(items.map { it.id })

        assertTrue(repo.getHistorySnapshot().isEmpty())
        assertTrue(items.none { File(it.contentPath).exists() })
        assertEquals(2, repo.restoreUndoRecords(records))
        val restored = repo.getHistorySnapshot()
        assertEquals(original, repo.getFullText(restored.single { it.isPinned }))
        assertTrue(imageBytes.contentEquals(File(restored.single { !it.isPinned }.contentPath).readBytes()))
        assertTrue(File(context.filesDir, "clipboard_history/undo_staging").listFiles()!!.isEmpty())
    }

    @Test
    fun failedImageStagingDoesNotDeleteImageOrOfferFakeUndo() = runBlocking {
        repo.insertFromClipboard(ClipboardItem.Image(0L, Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)))
        val image = repo.getHistorySnapshot().single()
        val staging = File(context.filesDir, "clipboard_history/undo_staging")
        assertTrue(staging.delete() && staging.createNewFile())

        val records = repo.deleteByIdsWithUndo(listOf(image.id))

        assertEquals(listOf(image), repo.getHistorySnapshot())
        assertTrue(records.isEmpty())
        assertTrue(File(image.contentPath).isFile)
    }
}

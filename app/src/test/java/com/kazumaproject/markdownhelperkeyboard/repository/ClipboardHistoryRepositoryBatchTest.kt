package com.kazumaproject.markdownhelperkeyboard.repository

import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardFileStore
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryDao
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ItemType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class ClipboardHistoryRepositoryBatchTest {

    private class FakeDao : ClipboardHistoryDao {
        val setPinnedCalls = mutableListOf<Pair<List<Long>, Boolean>>()
        val deletedIdChunks = mutableListOf<List<Long>>()
        val pathsById = mutableMapOf<Long, String>()
        val itemsById = mutableMapOf<Long, ClipboardHistoryItem>()
        val insertedItems = mutableListOf<ClipboardHistoryItem>()
        val updatedItems = mutableListOf<ClipboardHistoryItem>()

        override suspend fun insert(item: ClipboardHistoryItem): Long {
            insertedItems.add(item)
            return item.id
        }
        override suspend fun update(item: ClipboardHistoryItem) {
            updatedItems.add(item)
            itemsById[item.id] = item
        }
        override fun getAllHistory(): Flow<List<ClipboardHistoryItem>> = emptyFlow()
        override suspend fun getAllHistorySuspended(): List<ClipboardHistoryItem> = emptyList()
        override suspend fun getLatestItem(): ClipboardHistoryItem? = null
        override suspend fun getById(id: Long): ClipboardHistoryItem? = itemsById[id]
        override suspend fun getByIds(ids: List<Long>): List<ClipboardHistoryItem> =
            ids.mapNotNull { itemsById[it] }
        override suspend fun setPinned(id: Long, isPinned: Boolean) = Unit
        override suspend fun setPinnedByIds(ids: List<Long>, isPinned: Boolean) {
            setPinnedCalls.add(ids to isPinned)
        }
        override suspend fun getExpiredUnpinnedItems(threshold: Long): List<ClipboardHistoryItem> = emptyList()
        override suspend fun deleteById(id: Long) = Unit
        override suspend fun deleteByIds(ids: List<Long>) {
            deletedIdChunks.add(ids)
        }
        override suspend fun deleteAll() = Unit
        override suspend fun getContentPathById(id: Long): String? = pathsById[id]
        override suspend fun getContentPathsByIds(ids: List<Long>): List<String> =
            ids.mapNotNull { pathsById[it] }
    }

    @Test
    fun setPinnedByIdsIgnoresEmptyAndNonPositiveAndDeduplicates() = runBlocking {
        val dao = FakeDao()
        val fileStore = mock<ClipboardFileStore>()
        val repo = ClipboardHistoryRepository(dao, fileStore)

        repo.setPinnedByIds(emptyList(), isPinned = true)
        repo.setPinnedByIds(listOf(0L, -1L, -42L), isPinned = true)
        assertTrue(dao.setPinnedCalls.isEmpty())

        repo.setPinnedByIds(listOf(0L, 1L, 2L, 1L, -3L, 3L), isPinned = true)
        assertEquals(listOf(listOf(1L, 2L, 3L) to true), dao.setPinnedCalls)
        verifyNoInteractions(fileStore)
    }

    @Test
    fun setPinnedByIdsChunksAbove500() = runBlocking {
        val dao = FakeDao()
        val fileStore = mock<ClipboardFileStore>()
        val repo = ClipboardHistoryRepository(dao, fileStore)

        val ids = (1L..1205L).toList()
        repo.setPinnedByIds(ids, isPinned = false)

        assertEquals(3, dao.setPinnedCalls.size)
        assertEquals(500, dao.setPinnedCalls[0].first.size)
        assertEquals(500, dao.setPinnedCalls[1].first.size)
        assertEquals(205, dao.setPinnedCalls[2].first.size)
        assertTrue(dao.setPinnedCalls.all { !it.second })
    }

    @Test
    fun deleteByIdsDeletesBackingFilesAndChunksAbove500() = runBlocking {
        val dao = FakeDao()
        val fileStore = mock<ClipboardFileStore>()
        val repo = ClipboardHistoryRepository(dao, fileStore)

        repo.deleteByIds(emptyList())
        repo.deleteByIds(listOf(0L, -5L))
        assertTrue(dao.deletedIdChunks.isEmpty())
        verifyNoInteractions(fileStore)

        dao.pathsById[1L] = "/files/1.txt"
        dao.pathsById[501L] = "/files/501.png"
        val ids = listOf(0L, 1L, 1L) + (2L..505L).toList()
        repo.deleteByIds(ids)

        assertEquals(2, dao.deletedIdChunks.size)
        assertEquals(500, dao.deletedIdChunks[0].size)
        assertEquals(5, dao.deletedIdChunks[1].size)
        verify(fileStore).deleteFile("/files/1.txt")
        verify(fileStore).deleteFile("/files/501.png")
    }

    @Test
    fun updateTextContentByIdReplacesFileAndPreservesOrUpdatesPin() = runBlocking {
        val dao = FakeDao()
        val fileStore = mock<ClipboardFileStore>()
        val repo = ClipboardHistoryRepository(dao, fileStore)
        whenever(fileStore.saveText("updated text")).thenReturn("/files/new.txt")

        assertFalse(repo.updateTextContentById(99L, "missing"))

        dao.itemsById[7L] = ClipboardHistoryItem(
            id = 7L,
            itemType = ItemType.IMAGE,
            preview = "[画像]",
            contentPath = "/files/img.png",
            isPinned = false,
        )
        assertFalse(repo.updateTextContentById(7L, "cannot edit image"))

        dao.itemsById[8L] = ClipboardHistoryItem(
            id = 8L,
            itemType = ItemType.TEXT,
            preview = "old",
            contentPath = "/files/old.txt",
            isPinned = false,
        )
        assertTrue(repo.updateTextContentById(8L, "updated text", isPinned = true))
        verify(fileStore).deleteFile("/files/old.txt")
        verify(fileStore).saveText("updated text")
        assertEquals(1, dao.updatedItems.size)
        assertEquals("/files/new.txt", dao.updatedItems[0].contentPath)
        assertEquals("updated text", dao.updatedItems[0].preview)
        assertTrue(dao.updatedItems[0].isPinned)
    }

    @Test
    fun deleteByIdsWithUndoStagesImagesRestoresMetadataAndDiscardsStagedFiles() = runBlocking {
        val dao = FakeDao()
        val fileStore = mock<ClipboardFileStore>()
        val repo = ClipboardHistoryRepository(dao, fileStore)

        dao.itemsById[1L] = ClipboardHistoryItem(
            id = 1L,
            itemType = ItemType.TEXT,
            preview = "short...",
            contentPath = "/files/1.txt",
            timestamp = 1111L,
            isPinned = true,
        )
        dao.itemsById[2L] = ClipboardHistoryItem(
            id = 2L,
            itemType = ItemType.IMAGE,
            preview = "[画像]",
            contentPath = "/files/2.png",
            timestamp = 2222L,
            isPinned = false,
        )
        whenever(fileStore.readText("/files/1.txt")).thenReturn("full untruncated body text")
        whenever(fileStore.stageFileForUndo("/files/2.png")).thenReturn("/undo/2.png")
        whenever(fileStore.saveText("full untruncated body text")).thenReturn("/files/1_restored.txt")
        whenever(fileStore.restoreStagedImage("/undo/2.png")).thenReturn("/files/2_restored.png")

        val records = repo.deleteByIdsWithUndo(listOf(0L, 1L, 1L, 2L))
        assertEquals(2, records.size)
        verify(fileStore).deleteFile("/files/1.txt")
        verify(fileStore).stageFileForUndo("/files/2.png")
        assertEquals("full untruncated body text", records[0].textContent)
        assertNull(records[0].stagedImagePath)
        assertEquals("/undo/2.png", records[1].stagedImagePath)

        val restoredCount = repo.restoreUndoRecords(records)
        assertEquals(2, restoredCount)
        assertEquals(2, dao.insertedItems.size)
        assertEquals(1111L, dao.insertedItems[0].timestamp)
        assertTrue(dao.insertedItems[0].isPinned)
        assertEquals("/files/1_restored.txt", dao.insertedItems[0].contentPath)
        assertEquals(2222L, dao.insertedItems[1].timestamp)
        assertFalse(dao.insertedItems[1].isPinned)
        assertEquals("/files/2_restored.png", dao.insertedItems[1].contentPath)

        repo.discardUndoRecords(records)
        verify(fileStore).deleteStagedFile("/undo/2.png")
    }
}

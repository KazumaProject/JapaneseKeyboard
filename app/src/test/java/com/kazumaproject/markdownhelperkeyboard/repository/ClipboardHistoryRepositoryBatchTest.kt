package com.kazumaproject.markdownhelperkeyboard.repository

import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardFileStore
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryDao
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions

class ClipboardHistoryRepositoryBatchTest {

    private class FakeDao : ClipboardHistoryDao {
        val setPinnedCalls = mutableListOf<Pair<List<Long>, Boolean>>()
        val deletedIdChunks = mutableListOf<List<Long>>()
        val pathsById = mutableMapOf<Long, String>()

        override suspend fun insert(item: ClipboardHistoryItem): Long = item.id
        override suspend fun update(item: ClipboardHistoryItem) = Unit
        override fun getAllHistory(): Flow<List<ClipboardHistoryItem>> = emptyFlow()
        override suspend fun getAllHistorySuspended(): List<ClipboardHistoryItem> = emptyList()
        override suspend fun getLatestItem(): ClipboardHistoryItem? = null
        override suspend fun getById(id: Long): ClipboardHistoryItem? = null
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
}

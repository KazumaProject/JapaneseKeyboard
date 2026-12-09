package com.kazumaproject.markdownhelperkeyboard.repository

import androidx.lifecycle.LiveData
import com.kazumaproject.markdownhelperkeyboard.user_template.database.UserTemplate
import com.kazumaproject.markdownhelperkeyboard.user_template.database.UserTemplateDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UserTemplateRepository @Inject constructor(
    private val userTemplateDao: UserTemplateDao
) {
    @Volatile
    private var readingSnapshot: Map<String, List<UserTemplate>>? = null
    private val snapshotRevision = AtomicLong(0L)
    private val snapshotStateLock = Any()
    private val snapshotMutex = Mutex()

    suspend fun editEntry(entry: UserTemplate) {
        check(userTemplateDao.editEntry(entry) == 1)
        invalidateSnapshot()
    }

    suspend fun insertStrict(entry: UserTemplate) {
        userTemplateDao.insertStrict(entry)
        invalidateSnapshot()
    }

    val allTemplates: LiveData<List<UserTemplate>> = userTemplateDao.getAll()

    suspend fun allTemplatesSuspend(): List<UserTemplate> = withContext(Dispatchers.IO) {
        userTemplateDao.getAllSuspend()
    }


    suspend fun insert(userTemplate: UserTemplate) {
        userTemplateDao.insert(userTemplate)
        invalidateSnapshot()
    }

    suspend fun insertAll(templates: List<UserTemplate>) {
        userTemplateDao.insertAll(templates)
        invalidateSnapshot()
    }

    suspend fun update(userTemplate: UserTemplate) {
        userTemplateDao.update(userTemplate)
        invalidateSnapshot()
    }

    suspend fun existsDuplicateForUpdate(word: String, reading: String, excludeId: Int): Boolean {
        return userTemplateDao.existsDuplicateForUpdate(word, reading, excludeId)
    }

    suspend fun delete(id: Int) {
        userTemplateDao.delete(id)
        invalidateSnapshot()
    }

    suspend fun deleteAll() {
        userTemplateDao.deleteAll()
        invalidateSnapshot()
    }

    fun searchByReadingExactUI(reading: String): LiveData<List<UserTemplate>> {
        return userTemplateDao.searchByReadingExact(reading)
    }

    fun searchByReadingIfCached(reading: String, limit: Int): List<UserTemplate>? {
        if (limit <= 0) return emptyList()
        val snapshot = readingSnapshot ?: return null
        return snapshot[reading]?.take(limit).orEmpty()
    }

    suspend fun warmSnapshot() {
        getReadingSnapshot()
    }

    suspend fun searchByReading(reading: String, limit: Int): List<UserTemplate> {
        if (limit <= 0) return emptyList()
        return getReadingSnapshot()[reading]?.take(limit).orEmpty()
    }

    private suspend fun getReadingSnapshot(): Map<String, List<UserTemplate>> {
        readingSnapshot?.let { return it }
        snapshotMutex.withLock {
            readingSnapshot?.let { return it }
            while (true) {
                val revisionBeforeRead = snapshotRevision.get()
                val loaded = userTemplateDao.getAllSuspend()
                    .groupBy { it.reading }
                    .mapValues { (_, items) -> items.sortedByDescending { it.id } }
                val committed = synchronized(snapshotStateLock) {
                    if (snapshotRevision.get() == revisionBeforeRead) {
                        readingSnapshot = loaded
                        true
                    } else {
                        false
                    }
                }
                if (committed) return loaded
            }
        }
    }

    private fun invalidateSnapshot() {
        synchronized(snapshotStateLock) {
            snapshotRevision.incrementAndGet()
            readingSnapshot = null
        }
    }
}

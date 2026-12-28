package com.kazumaproject.markdownhelperkeyboard.repository

import android.database.sqlite.SQLiteException
import com.kazumaproject.core.data.clipboard.ClipboardItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardFileStore
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryDao
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ItemType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * クリップボード履歴のデータ操作を抽象化するリポジトリクラス。
 * DB (軽量メタデータ) と FileStore (重い実データ) の整合性を一元管理します。
 */
class ClipboardHistoryRepository @Inject constructor(
    private val dao: ClipboardHistoryDao,
    private val fileStore: ClipboardFileStore
) {

    /**
     * すべてのクリップボード履歴(メタデータ)をFlowとして提供します。
     */
    val allHistory: Flow<List<ClipboardHistoryItem>> = dao.getAllHistory()

    /**
     * 【重要】IMEService から呼ばれる保存メソッド
     * 実データをファイルへ保存し、DBにパスとプレビューを記録します。
     */
    suspend fun insertFromClipboard(item: ClipboardItem, isPinned: Boolean = false) =
        withContext(Dispatchers.IO) {
            val historyItem = when (item) {
                is ClipboardItem.Text -> {
                    val path = fileStore.saveText(item.text)
                    ClipboardHistoryItem(
                        itemType = ItemType.TEXT,
                        preview = createTextPreview(item.text),
                        contentPath = path,
                        isPinned = isPinned
                    )
                }

                is ClipboardItem.Image -> {
                    val path = fileStore.saveImage(item.bitmap)
                    ClipboardHistoryItem(
                        itemType = ItemType.IMAGE,
                        preview = "[画像]",
                        contentPath = path,
                        isPinned = isPinned
                    )
                }

                else -> null
            }
            historyItem?.let { dao.insert(it) }
        }

    /**
     * insertFromClipboard と同じ処理を別名でも提供（ViewModel等からの呼び出し用）
     */
    suspend fun insertClipboardItem(item: ClipboardItem, isPinned: Boolean = false) =
        insertFromClipboard(item, isPinned)

    /**
     * 単純なEntityの更新
     */
    suspend fun update(item: ClipboardHistoryItem) = withContext(Dispatchers.IO) {
        dao.update(item)
    }

    suspend fun setPinned(id: Long, isPinned: Boolean) = withContext(Dispatchers.IO) {
        dao.setPinned(id, isPinned)
    }

    suspend fun setPinnedByIds(ids: List<Long>, isPinned: Boolean) = withContext(Dispatchers.IO) {
        val validIds = ids.filter { it > 0L }.distinct()
        if (validIds.isEmpty()) return@withContext
        validIds.chunked(SQLITE_BIND_BATCH_SIZE).forEach { chunk ->
            dao.setPinnedByIds(chunk, isPinned)
        }
    }

    /**
     * 本文テキストの取得
     */
    suspend fun getFullText(item: ClipboardHistoryItem): String = withContext(Dispatchers.IO) {
        if (item.itemType != ItemType.TEXT) return@withContext ""
        return@withContext fileStore.readText(item.contentPath) ?: item.preview
    }

    data class ClipboardUndoRecord(
        val itemType: ItemType,
        val preview: String,
        val textContent: String?,
        val stagedImagePath: String?,
        val timestamp: Long,
        val isPinned: Boolean,
    )

    /**
     * 本文テキストの編集・更新（ファイル上書き + DBプレビュー更新）
     */
    suspend fun updateTextContent(item: ClipboardHistoryItem, newFullText: String) =
        withContext(Dispatchers.IO) {
            if (item.itemType != ItemType.TEXT) return@withContext

            val newPath = fileStore.saveText(newFullText)

            val updatedItem = item.copy(
                preview = createTextPreview(newFullText),
                contentPath = newPath,
                timestamp = System.currentTimeMillis()
            )
            try {
                dao.update(updatedItem)
            } catch (error: SQLiteException) {
                fileStore.deleteFile(newPath)
                throw error
            }
            fileStore.deleteFile(item.contentPath)
        }

    suspend fun updateTextContentById(
        id: Long,
        newFullText: String,
        isPinned: Boolean? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        if (id <= 0L) return@withContext false
        val existing = dao.getById(id) ?: return@withContext false
        if (existing.itemType != ItemType.TEXT) return@withContext false

        val newPath = fileStore.saveText(newFullText)
        try {
            dao.update(
                existing.copy(
                    preview = createTextPreview(newFullText),
                    contentPath = newPath,
                    timestamp = System.currentTimeMillis(),
                    isPinned = isPinned ?: existing.isPinned,
                )
            )
        } catch (error: Throwable) {
            fileStore.deleteFile(newPath)
            throw error
        }
        fileStore.deleteFile(existing.contentPath)
        true
    }

    /**
     * 履歴のメタデータから実データを読み出します（貼り付け時などに使用）。
     */
    suspend fun getFullContent(item: ClipboardHistoryItem): ClipboardItem =
        withContext(Dispatchers.IO) {
            return@withContext when (item.itemType) {
                ItemType.TEXT -> {
                    val text = fileStore.readText(item.contentPath) ?: item.preview
                    ClipboardItem.Text(id = item.id, text = text, isPinned = item.isPinned)
                }

                ItemType.IMAGE -> {
                    val bitmap = fileStore.readImage(item.contentPath)
                    if (bitmap != null) {
                        ClipboardItem.Image(id = item.id, bitmap = bitmap, isPinned = item.isPinned)
                    } else {
                        ClipboardItem.Empty
                    }
                }
            }
        }

    suspend fun getFullContentById(id: Long): ClipboardItem = withContext(Dispatchers.IO) {
        val item = dao.getById(id) ?: return@withContext ClipboardItem.Empty
        return@withContext getFullContent(item)
    }

    fun clearThumbnailCache() {
        fileStore.clearThumbnailCache()
    }

    /**
     * 一覧表示用の縮小された画像（サムネイル）を取得します。
     */
    suspend fun getThumbnail(
        item: ClipboardHistoryItem,
        targetWidth: Int = 300,
        targetHeight: Int = 300
    ): ClipboardItem =
        withContext(Dispatchers.IO) {
            if (item.itemType != ItemType.IMAGE) return@withContext ClipboardItem.Empty

            // FileStore にサムネイル読み込み機能を実装するか、ここでデコードを制御する
            val bitmap = fileStore.readImageThumbnail(item.contentPath, targetWidth, targetHeight)
            return@withContext if (bitmap != null) {
                ClipboardItem.Image(id = item.id, bitmap = bitmap, isPinned = item.isPinned)
            } else {
                ClipboardItem.Empty
            }
        }


    /**
     * 指定されたIDの履歴とファイルを削除します。
     */
    suspend fun deleteById(id: Long) = withContext(Dispatchers.IO) {
        val path = dao.getContentPathById(id)
        dao.deleteById(id)
        fileStore.deleteFile(path)
    }

    suspend fun deleteByIds(ids: List<Long>) = withContext(Dispatchers.IO) {
        val validIds = ids.filter { it > 0L }.distinct()
        if (validIds.isEmpty()) return@withContext
        validIds.chunked(SQLITE_BIND_BATCH_SIZE).forEach { chunk ->
            val paths = dao.getContentPathsByIds(chunk)
            dao.deleteByIds(chunk)
            paths.forEach { path -> fileStore.deleteFile(path) }
        }
    }

    suspend fun deleteByIdsWithUndo(ids: List<Long>): List<ClipboardUndoRecord> =
        withContext(Dispatchers.IO) {
            val validIds = ids.filter { it > 0L }.distinct()
            if (validIds.isEmpty()) return@withContext emptyList()
            val entities = validIds.chunked(SQLITE_BIND_BATCH_SIZE).flatMap { dao.getByIds(it) }
            val records = mutableListOf<ClipboardUndoRecord>()
            var committed = false
            try {
                for (entity in entities) {
                    val text = if (entity.itemType == ItemType.TEXT) {
                        fileStore.readText(entity.contentPath) ?: entity.preview
                    } else null
                    val staged = if (entity.itemType == ItemType.IMAGE) {
                        fileStore.stageFileForUndo(entity.contentPath) ?: return@withContext emptyList()
                    } else null
                    records.add(
                        ClipboardUndoRecord(
                            itemType = entity.itemType,
                            preview = entity.preview,
                            textContent = text,
                            stagedImagePath = staged,
                            timestamp = entity.timestamp,
                            isPinned = entity.isPinned,
                        )
                    )
                }
                dao.deleteForUndo(entities.map { it.id }.chunked(SQLITE_BIND_BATCH_SIZE))
                committed = true
            } finally {
                if (!committed) records.forEach { fileStore.deleteStagedFile(it.stagedImagePath) }
            }
            entities.forEach { fileStore.deleteFile(it.contentPath) }
            records
        }

    suspend fun restoreUndoRecords(records: List<ClipboardUndoRecord>): Int =
        withContext(Dispatchers.IO) {
            var restored = 0
            records.forEach { record ->
                when (record.itemType) {
                    ItemType.TEXT -> {
                        val content = record.textContent ?: record.preview
                        val path = fileStore.saveText(content)
                        dao.insert(
                            ClipboardHistoryItem(
                                itemType = ItemType.TEXT,
                                preview = createTextPreview(content),
                                contentPath = path,
                                timestamp = record.timestamp,
                                isPinned = record.isPinned,
                            )
                        )
                        restored++
                    }

                    ItemType.IMAGE -> {
                        val stagedPath = record.stagedImagePath ?: return@forEach
                        val restoredPath = fileStore.restoreStagedImage(stagedPath) ?: return@forEach
                        dao.insert(
                            ClipboardHistoryItem(
                                itemType = ItemType.IMAGE,
                                preview = record.preview,
                                contentPath = restoredPath,
                                timestamp = record.timestamp,
                                isPinned = record.isPinned,
                            )
                        )
                        restored++
                    }
                }
            }
            restored
        }

    suspend fun discardUndoRecords(records: List<ClipboardUndoRecord>) =
        withContext(Dispatchers.IO) {
            records.forEach { record ->
                fileStore.deleteStagedFile(record.stagedImagePath)
            }
        }

    suspend fun deleteExpiredUnpinnedItems(retentionHours: Int): Int = withContext(Dispatchers.IO) {
        val retentionMillis = retentionHours.coerceIn(1, 72) * 60L * 60L * 1000L
        val threshold = System.currentTimeMillis() - retentionMillis
        val expiredItems = dao.getExpiredUnpinnedItems(threshold)
        expiredItems.forEach { item ->
            dao.deleteById(item.id)
            fileStore.deleteFile(item.contentPath)
        }
        return@withContext expiredItems.size
    }

    /**
     * すべての履歴とファイルを削除します。
     */
    suspend fun deleteAll() = withContext(Dispatchers.IO) {
        // An incoming clip can already have a file while its insert is still pending.
        val paths = dao.deleteAllAndGetPaths()
        fileStore.clearThumbnailCache()
        paths.forEach { fileStore.deleteFile(it) }
    }

    /**
     * 最新の履歴アイテムを取得します（重複チェック用）。
     */
    suspend fun getLatestItem(): ClipboardHistoryItem? = withContext(Dispatchers.IO) {
        return@withContext dao.getLatestItem()
    }

    /**
     * 現在の履歴のスナップショットを取得します。
     */
    suspend fun getHistorySnapshot(): List<ClipboardHistoryItem> = withContext(Dispatchers.IO) {
        return@withContext dao.getAllHistorySuspended()
    }

    /**
     * プレビュー文字列を生成します。
     */
    private fun createTextPreview(text: String): String {
        return text.take(150)
            .replace(Regex("[\\n\\r\\s]+"), " ")
            .trim()
            .let { if (text.length > 150) "$it..." else it }
    }

    companion object {
        private const val SQLITE_BIND_BATCH_SIZE = 500
    }
}

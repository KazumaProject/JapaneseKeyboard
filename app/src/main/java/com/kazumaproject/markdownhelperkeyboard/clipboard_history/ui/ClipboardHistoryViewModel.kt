package com.kazumaproject.markdownhelperkeyboard.clipboard_history.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.kazumaproject.core.data.clipboard.ClipboardItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardFileStore
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ItemType
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.dto.ClipboardHistoryDto
import com.kazumaproject.markdownhelperkeyboard.repository.ClipboardHistoryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import javax.inject.Inject

enum class ClipboardHistoryFilter {
    ALL,
    PINNED,
    TEXT,
    IMAGE,
}

sealed class ClipboardHistoryListItem {
    enum class HeaderKind {
        PINNED,
        RECENT,
    }

    data class Header(
        val kind: HeaderKind,
        val count: Int,
    ) : ClipboardHistoryListItem()

    data class Content(
        val item: ClipboardHistoryItem,
    ) : ClipboardHistoryListItem()
}

@HiltViewModel
class ClipboardHistoryViewModel @Inject constructor(
    private val repository: ClipboardHistoryRepository,
    private val fileStore: ClipboardFileStore,
    @param:ApplicationContext private val context: Context,
) : ViewModel() {

    private data class SettingsUndoEntry(
        val itemType: ItemType,
        val textContent: String?,
        val tempImagePath: String?,
        val isPinned: Boolean,
    )

    private val undoDir: File by lazy {
        File(context.cacheDir, "clipboard_settings_undo").apply {
            if (!exists()) mkdirs()
        }
    }

    private var pendingUndoEntries: List<SettingsUndoEntry> = emptyList()
    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    val allHistory: StateFlow<List<ClipboardHistoryItem>> = repository.allHistory.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList(),
    )

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _activeFilter = MutableStateFlow(ClipboardHistoryFilter.ALL)
    val activeFilter: StateFlow<ClipboardHistoryFilter> = _activeFilter.asStateFlow()

    private val _selectedIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedIds: StateFlow<Set<Long>> = _selectedIds.asStateFlow()

    private val _isSelectionMode = MutableStateFlow(false)
    val isSelectionMode: StateFlow<Boolean> = _isSelectionMode.asStateFlow()

    val filteredItems: StateFlow<List<ClipboardHistoryItem>> = combine(
        allHistory,
        _searchQuery,
        _activeFilter,
    ) { items, query, filter ->
        filterItems(items, query, filter)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList(),
    )

    init {
        viewModelScope.launch(ioDispatcher) {
            clearUndoDir()
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setFilter(filter: ClipboardHistoryFilter) {
        _activeFilter.value = filter
    }

    fun enterSelectionMode(initialId: Long? = null) {
        _isSelectionMode.value = true
        _selectedIds.value = if (initialId != null && initialId > 0L) setOf(initialId) else emptySet()
    }

    fun exitSelectionMode() {
        _isSelectionMode.value = false
        _selectedIds.value = emptySet()
    }

    fun toggleSelection(id: Long) {
        if (id <= 0L) return
        val next = _selectedIds.value.toMutableSet()
        if (!next.remove(id)) next.add(id)
        _selectedIds.value = next
    }

    fun toggleSelectAll(visibleIds: List<Long>) {
        val valid = visibleIds.filter { it > 0L }.toSet()
        if (valid.isEmpty()) {
            _selectedIds.value = emptySet()
            return
        }
        _selectedIds.value = if (_selectedIds.value.size == valid.size && _selectedIds.value.containsAll(valid)) {
            emptySet()
        } else {
            valid
        }
    }

    fun pruneSelection(validItems: List<ClipboardHistoryItem>) {
        val validIds = validItems.map { it.id }.toSet()
        val pruned = _selectedIds.value.intersect(validIds)
        if (pruned != _selectedIds.value) {
            _selectedIds.value = pruned
        }
        if (_isSelectionMode.value && validItems.isEmpty()) {
            exitSelectionMode()
        }
    }

    fun insertNewText(text: String, isPinned: Boolean) = viewModelScope.launch {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return@launch
        repository.insertClipboardItem(
            ClipboardItem.Text(id = 0L, text = trimmed, isPinned = isPinned),
            isPinned = isPinned,
        )
    }

    fun setPinned(id: Long, isPinned: Boolean) = viewModelScope.launch {
        if (id <= 0L) return@launch
        repository.setPinned(id, isPinned)
    }

    fun setPinnedByIds(ids: List<Long>, isPinned: Boolean) = viewModelScope.launch {
        repository.setPinnedByIds(ids, isPinned)
    }

    // 消さずに維持: 単純なメタデータ更新
    fun update(item: ClipboardHistoryItem) = viewModelScope.launch {
        repository.update(item)
    }

    // 本文内容の更新（ファイル上書きとプレビュー生成を含む）
    fun updateTextContent(item: ClipboardHistoryItem, newText: String) = viewModelScope.launch {
        repository.updateTextContent(item, newText)
    }

    fun updateTextContent(item: ClipboardHistoryItem, newText: String, isPinned: Boolean) =
        viewModelScope.launch {
            repository.updateTextContent(item, newText)
            if (item.isPinned != isPinned) {
                repository.setPinned(item.id, isPinned)
            }
        }

    // ファイルも削除するように repository 経由で実行
    fun delete(id: Long) = viewModelScope.launch {
        repository.deleteById(id)
    }

    fun deleteWithUndo(
        items: List<ClipboardHistoryItem>,
        onDeleted: (Int) -> Unit,
    ) = viewModelScope.launch {
        val targets = items.distinctBy { it.id }.filter { it.id > 0L }
        if (targets.isEmpty()) return@launch
        val entries = withContext(ioDispatcher) {
            targets.map { item ->
                when (item.itemType) {
                    ItemType.TEXT -> {
                        val fullText = repository.getFullText(item)
                        SettingsUndoEntry(
                            itemType = ItemType.TEXT,
                            textContent = fullText,
                            tempImagePath = null,
                            isPinned = item.isPinned,
                        )
                    }

                    ItemType.IMAGE -> {
                        val tempPath = copyImageForUndo(item.contentPath)
                        SettingsUndoEntry(
                            itemType = ItemType.IMAGE,
                            textContent = null,
                            tempImagePath = tempPath,
                            isPinned = item.isPinned,
                        )
                    }
                }
            }
        }
        if (entries.any { it.itemType == ItemType.IMAGE && it.tempImagePath == null }) {
            withContext(ioDispatcher) { deleteUndoFiles(entries) }
            onDeleted(0)
            return@launch
        }
        repository.deleteByIds(targets.map { it.id })
        // Publish the buffer and its Snackbar together, without suspending in between.
        val previous = pendingUndoEntries
        pendingUndoEntries = entries
        onDeleted(entries.size)
        if (previous.isNotEmpty()) {
            withContext(ioDispatcher) { deleteUndoFiles(previous) }
        }
    }

    fun undoLastDeletion() {
        val entries = pendingUndoEntries
        pendingUndoEntries = emptyList()
        if (entries.isEmpty()) return
        viewModelScope.launch(ioDispatcher) {
            entries.forEach { entry ->
                when (entry.itemType) {
                    ItemType.TEXT -> {
                        val text = entry.textContent ?: return@forEach
                        repository.insertClipboardItem(
                            ClipboardItem.Text(id = 0L, text = text, isPinned = entry.isPinned),
                            isPinned = entry.isPinned,
                        )
                    }

                    ItemType.IMAGE -> {
                        val tempPath = entry.tempImagePath ?: return@forEach
                        val file = File(tempPath)
                        val bitmap = if (file.exists()) BitmapFactory.decodeFile(tempPath) else null
                        try {
                            if (bitmap != null) {
                                repository.insertClipboardItem(
                                    ClipboardItem.Image(id = 0L, bitmap = bitmap, isPinned = entry.isPinned),
                                    isPinned = entry.isPinned,
                                )
                            }
                        } finally {
                            if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
                            if (file.exists()) file.delete()
                        }
                    }
                }
            }
        }
    }

    fun discardUndoBuffer() {
        val entries = pendingUndoEntries
        pendingUndoEntries = emptyList()
        if (entries.isEmpty()) return
        viewModelScope.launch(ioDispatcher) {
            deleteUndoFiles(entries)
        }
    }

    fun deleteAll() = viewModelScope.launch {
        discardUndoBuffer()
        repository.deleteAll()
    }

    // --- 実データの取得 ---

    suspend fun getFullText(item: ClipboardHistoryItem): String {
        return repository.getFullText(item)
    }

    // Fragmentのダイアログ表示用
    suspend fun getFullImage(item: ClipboardHistoryItem): Bitmap? {
        val content = repository.getFullContent(item)
        return if (content is ClipboardItem.Image) content.bitmap else null
    }

    // --- インポート / エクスポート ---

    fun importFromJson(jsonString: String): Int {
        val type = object : TypeToken<List<ClipboardHistoryDto>>() {}.type
        val dtoList: List<ClipboardHistoryDto> = try {
            Gson().fromJson(jsonString, type)
        } catch (e: Exception) {
            emptyList()
        }

        viewModelScope.launch {
            dtoList.forEach { dto ->
                val clipboardItem = when (dto.itemType) {
                    ItemType.TEXT -> {
                        if (dto.textData != null) ClipboardItem.Text(
                            id = 0L,
                            text = dto.textData
                        ) else null
                    }

                    ItemType.IMAGE -> {
                        dto.imageDataBase64?.let { base64 ->
                            ClipboardItem.Image(id = 0L, bitmap = base64ToBitmap(base64))
                        }
                    }
                }
                clipboardItem?.let { item ->
                    try {
                        repository.insertClipboardItem(item, dto.isPinned)
                    } finally {
                        if (item is ClipboardItem.Image && !item.bitmap.isRecycled) {
                            item.bitmap.recycle()
                        }
                    }
                }
            }
        }
        return dtoList.size
    }

    suspend fun exportToJson(): String = withContext(Dispatchers.IO) {
        val currentList = repository.getHistorySnapshot()
        val dtoList = currentList.map { entity ->
            val fullContent = repository.getFullContent(entity)
            try {
                ClipboardHistoryDto(
                    itemType = entity.itemType,
                    textData = if (fullContent is ClipboardItem.Text) fullContent.text else null,
                    imageDataBase64 = if (fullContent is ClipboardItem.Image) bitmapToBase64(fullContent.bitmap) else null,
                    timestamp = entity.timestamp,
                    isPinned = entity.isPinned
                )
            } finally {
                if (fullContent is ClipboardItem.Image && !fullContent.bitmap.isRecycled) {
                    fullContent.bitmap.recycle()
                }
            }
        }
        Gson().toJson(dtoList)
    }

    override fun onCleared() {
        val entries = pendingUndoEntries
        pendingUndoEntries = emptyList()
        deleteUndoFiles(entries)
        super.onCleared()
    }

    private fun copyImageForUndo(sourcePath: String): String? {
        val source = File(sourcePath)
        if (!source.exists()) return null
        val target = File(undoDir, "undo_${UUID.randomUUID()}.png")
        return try {
            if (!undoDir.exists()) undoDir.mkdirs()
            source.copyTo(target, overwrite = true)
            target.absolutePath
        } catch (_: Exception) {
            target.delete()
            null
        }
    }

    private fun deleteUndoFiles(entries: List<SettingsUndoEntry>) {
        entries.forEach { entry ->
            val path = entry.tempImagePath ?: return@forEach
            runCatching { File(path).takeIf { it.exists() }?.delete() }
        }
    }

    private fun clearUndoDir() {
        if (!undoDir.exists()) return
        undoDir.listFiles()?.forEach { file ->
            if (file.isFile) runCatching { file.delete() }
        }
    }

    private fun bitmapToBase64(bitmap: Bitmap): String {
        val outputStream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
        val byteArray = outputStream.toByteArray()
        return Base64.encodeToString(byteArray, Base64.DEFAULT)
    }

    private fun base64ToBitmap(base64Str: String): Bitmap {
        val decodedBytes = Base64.decode(base64Str, Base64.DEFAULT)
        return BitmapFactory.decodeByteArray(decodedBytes, 0, decodedBytes.size)
    }

    companion object {
        fun filterItems(
            items: List<ClipboardHistoryItem>,
            query: String,
            filter: ClipboardHistoryFilter,
        ): List<ClipboardHistoryItem> {
            val normalizedQuery = query.trim().lowercase()
            return items.filter { item ->
                val matchesFilter = when (filter) {
                    ClipboardHistoryFilter.ALL -> true
                    ClipboardHistoryFilter.PINNED -> item.isPinned
                    ClipboardHistoryFilter.TEXT -> item.itemType == ItemType.TEXT
                    ClipboardHistoryFilter.IMAGE -> item.itemType == ItemType.IMAGE
                }
                if (!matchesFilter) return@filter false
                if (normalizedQuery.isEmpty()) return@filter true
                item.preview.lowercase().contains(normalizedQuery) ||
                    (item.itemType == ItemType.IMAGE && normalizedQuery in listOf("image", "画像"))
            }
        }

        fun buildSectionedList(items: List<ClipboardHistoryItem>): List<ClipboardHistoryListItem> {
            val pinned = items.filter { it.isPinned }
            val recent = items.filterNot { it.isPinned }
            return buildList {
                if (pinned.isNotEmpty()) {
                    add(
                        ClipboardHistoryListItem.Header(
                            kind = ClipboardHistoryListItem.HeaderKind.PINNED,
                            count = pinned.size,
                        )
                    )
                    addAll(pinned.map { ClipboardHistoryListItem.Content(it) })
                }
                if (recent.isNotEmpty()) {
                    add(
                        ClipboardHistoryListItem.Header(
                            kind = ClipboardHistoryListItem.HeaderKind.RECENT,
                            count = recent.size,
                        )
                    )
                    addAll(recent.map { ClipboardHistoryListItem.Content(it) })
                }
            }
        }
    }
}

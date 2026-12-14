package com.kazumaproject.markdownhelperkeyboard.clipboard_history.ui

import android.graphics.Bitmap
import android.util.LruCache
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardFileStore
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ItemType
import com.kazumaproject.markdownhelperkeyboard.databinding.ItemClipboardImageBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.ItemClipboardTextBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ClipboardHistoryAdapter(
    private val onItemClicked: (ClipboardHistoryItem) -> Unit
) : ListAdapter<ClipboardHistoryItem, RecyclerView.ViewHolder>(DiffCallback) {

    private val dateFormat = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault())
    private val thumbnailCache = object : LruCache<String, Bitmap>(MAX_THUMBNAIL_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.allocationByteCount.coerceAtLeast(1)
        }
    }

    fun clearCache() {
        thumbnailCache.evictAll()
    }

    companion object {
        private const val VIEW_TYPE_TEXT = 1
        private const val VIEW_TYPE_IMAGE = 2
        private const val THUMBNAIL_MAX_PX = 480
        private const val MAX_THUMBNAIL_CACHE_BYTES = 6 * 1024 * 1024 // 6 MiB

        private val DiffCallback = object : DiffUtil.ItemCallback<ClipboardHistoryItem>() {
            override fun areItemsTheSame(
                oldItem: ClipboardHistoryItem,
                newItem: ClipboardHistoryItem
            ): Boolean {
                return oldItem.id == newItem.id
            }

            override fun areContentsTheSame(
                oldItem: ClipboardHistoryItem,
                newItem: ClipboardHistoryItem
            ): Boolean {
                return oldItem == newItem
            }
        }
    }

    override fun getItemViewType(position: Int): Int {
        return when (getItem(position).itemType) {
            ItemType.TEXT -> VIEW_TYPE_TEXT
            ItemType.IMAGE -> VIEW_TYPE_IMAGE
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            VIEW_TYPE_TEXT -> TextViewHolder(
                ItemClipboardTextBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )

            VIEW_TYPE_IMAGE -> ImageViewHolder(
                ItemClipboardImageBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
            )

            else -> throw IllegalArgumentException("Invalid view type")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = getItem(position)
        holder.itemView.setOnClickListener { onItemClicked(item) }

        when (holder) {
            is TextViewHolder -> holder.bind(item)
            is ImageViewHolder -> holder.bind(item)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        if (holder is ImageViewHolder) {
            holder.clearImage()
        }
    }

    inner class TextViewHolder(private val binding: ItemClipboardTextBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(item: ClipboardHistoryItem) {
            // textData の代わりに preview を使用
            binding.textViewContent.text = item.preview
            binding.textViewTimestamp.text = dateFormat.format(Date(item.timestamp))
        }
    }

    inner class ImageViewHolder(private val binding: ItemClipboardImageBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(item: ClipboardHistoryItem) {
            val path = item.contentPath
            val bitmap = thumbnailCache.get(path)?.takeUnless { it.isRecycled }
                ?: ClipboardFileStore.decodeImageThumbnail(path, THUMBNAIL_MAX_PX, THUMBNAIL_MAX_PX)
                    ?.also { thumbnailCache.put(path, it) }
            binding.imageViewContent.setImageBitmap(bitmap)
            binding.textViewTimestamp.text = dateFormat.format(Date(item.timestamp))
        }

        fun clearImage() {
            binding.imageViewContent.setImageDrawable(null)
        }
    }
}

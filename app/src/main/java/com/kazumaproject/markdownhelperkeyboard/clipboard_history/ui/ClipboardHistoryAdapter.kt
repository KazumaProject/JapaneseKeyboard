package com.kazumaproject.markdownhelperkeyboard.clipboard_history.ui

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardFileStore
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ItemType
import com.kazumaproject.markdownhelperkeyboard.databinding.ItemClipboardImageBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.ItemClipboardSectionHeaderBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.ItemClipboardTextBinding
import com.kazumaproject.symbol_keyboard.ClipboardContentClassifier
import com.kazumaproject.symbol_keyboard.ClipboardContentType
import com.kazumaproject.symbol_keyboard.ClipboardUiColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.kazumaproject.symbol_keyboard.R as SymR

class ClipboardHistoryAdapter(
    private val onItemClicked: (ClipboardHistoryItem) -> Unit,
    private val onItemLongClicked: (ClipboardHistoryItem) -> Unit = {},
    private val onPinToggleClicked: (ClipboardHistoryItem) -> Unit = {},
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val dateFormat = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault())
    private var rows: List<ClipboardHistoryListItem> = emptyList()
    private var colors: ClipboardUiColors = ClipboardUiColors.defaultLight()
    private var isSelectionMode: Boolean = false
    private var selectedIds: Set<Long> = emptySet()

    private val thumbnailCache = object : LruCache<String, Bitmap>(MAX_THUMBNAIL_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.allocationByteCount.coerceAtLeast(1)
        }
    }

    fun setThemeColors(newColors: ClipboardUiColors) {
        if (colors == newColors) return
        colors = newColors
        notifyDataSetChanged()
    }

    fun setSelectionState(editMode: Boolean, ids: Set<Long>) {
        if (isSelectionMode == editMode && selectedIds == ids) return
        isSelectionMode = editMode
        selectedIds = ids.toSet()
        notifyDataSetChanged()
    }

    fun submitList(newRows: List<ClipboardHistoryListItem>) {
        val oldRows = rows
        val updated = newRows.toList()
        if (oldRows === updated) return
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldRows.size
            override fun getNewListSize(): Int = updated.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val old = oldRows[oldItemPosition]
                val next = updated[newItemPosition]
                return when {
                    old is ClipboardHistoryListItem.Header && next is ClipboardHistoryListItem.Header ->
                        old.kind == next.kind

                    old is ClipboardHistoryListItem.Content && next is ClipboardHistoryListItem.Content ->
                        old.item.id == next.item.id

                    else -> false
                }
            }

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                return oldRows[oldItemPosition] == updated[newItemPosition]
            }
        })
        rows = updated
        diff.dispatchUpdatesTo(this)
    }

    fun clearCache() {
        thumbnailCache.evictAll()
        if (rows.isNotEmpty()) {
            rows = emptyList()
            notifyDataSetChanged()
        }
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int {
        return when (val row = rows[position]) {
            is ClipboardHistoryListItem.Header -> VIEW_TYPE_HEADER
            is ClipboardHistoryListItem.Content -> when (row.item.itemType) {
                ItemType.TEXT -> VIEW_TYPE_TEXT
                ItemType.IMAGE -> VIEW_TYPE_IMAGE
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_HEADER -> HeaderViewHolder(
                ItemClipboardSectionHeaderBinding.inflate(inflater, parent, false)
            )

            VIEW_TYPE_TEXT -> TextViewHolder(
                ItemClipboardTextBinding.inflate(inflater, parent, false)
            )

            VIEW_TYPE_IMAGE -> ImageViewHolder(
                ItemClipboardImageBinding.inflate(inflater, parent, false)
            )

            else -> throw IllegalArgumentException("Invalid view type: $viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        applyFullSpan(holder, holder is HeaderViewHolder)
        when (val row = rows[position]) {
            is ClipboardHistoryListItem.Header -> (holder as HeaderViewHolder).bind(row)
            is ClipboardHistoryListItem.Content -> {
                val item = row.item
                when (holder) {
                    is TextViewHolder -> holder.bind(item)
                    is ImageViewHolder -> holder.bind(item)
                }
            }
        }
    }

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        super.onViewAttachedToWindow(holder)
        applyFullSpan(holder, holder is HeaderViewHolder)
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        if (holder is ImageViewHolder) {
            holder.clearImage()
        }
    }

    private fun applyFullSpan(holder: RecyclerView.ViewHolder, fullSpan: Boolean) {
        val lp = holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams ?: return
        if (lp.isFullSpan != fullSpan) {
            lp.isFullSpan = fullSpan
        }
    }

    inner class HeaderViewHolder(
        private val binding: ItemClipboardSectionHeaderBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(header: ClipboardHistoryListItem.Header) {
            val isPinned = header.kind == ClipboardHistoryListItem.HeaderKind.PINNED
            binding.imageSectionIcon.setImageResource(
                if (isPinned) SymR.drawable.ic_clipboard_pin_24
                else SymR.drawable.ic_clipboard_clock_24
            )
            ImageViewCompat.setImageTintList(
                binding.imageSectionIcon,
                ColorStateList.valueOf(if (isPinned) colors.accent else colors.iconMuted),
            )
            binding.textSectionTitle.setText(
                if (isPinned) SymR.string.symbol_clipboard_section_pinned
                else SymR.string.symbol_clipboard_section_recent
            )
            binding.textSectionTitle.setTextColor(colors.textPrimary)
            binding.textSectionCount.text = header.count.toString()
            binding.textSectionCount.setTextColor(colors.textSecondary)
            binding.textSectionCount.background = pillDrawable(colors.keySurface, binding.root.dp(999f))
        }
    }

    inner class TextViewHolder(
        private val binding: ItemClipboardTextBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: ClipboardHistoryItem) {
            val isSelected = isSelectionMode && selectedIds.contains(item.id)
            binding.cardClipboardText.setCardBackgroundColor(
                when {
                    isSelected -> colors.selectedCardBackground
                    item.isPinned -> colors.pinnedCardBackground
                    else -> colors.cardBackground
                }
            )
            binding.cardClipboardText.strokeColor = when {
                isSelected -> colors.selectedCardBorder
                item.isPinned -> colors.pinnedCardBorder
                else -> colors.cardBorder
            }
            binding.cardClipboardText.strokeWidth = binding.root.dp(if (isSelected) 2f else 1f).toInt()
            binding.cardClipboardText.rippleColor = ColorStateList.valueOf(colors.rippleColor)

            val contentType = ClipboardContentClassifier.classifyText(item.preview)
            if (contentType != ClipboardContentType.TEXT) {
                binding.clipboardTypeChip.visibility = View.VISIBLE
                binding.clipboardTypeChip.setText(contentType.labelRes())
                binding.clipboardTypeChip.setTextColor(
                    if (isSelected) colors.accentSoftInk else colors.chipText
                )
                binding.clipboardTypeChip.background = pillDrawable(
                    if (isSelected) ColorUtils.setAlphaComponent(colors.accent, 42) else colors.chipBackground,
                    binding.root.dp(6f),
                )
            } else {
                binding.clipboardTypeChip.visibility = View.GONE
            }

            binding.clipboardPinIndicator.visibility =
                if (isSelectionMode && item.isPinned) View.VISIBLE else View.GONE
            ImageViewCompat.setImageTintList(
                binding.clipboardPinIndicator,
                ColorStateList.valueOf(colors.accent),
            )

            bindCornerControls(
                pinButton = binding.buttonTogglePin,
                checkBadge = binding.imageSelectCheck,
                item = item,
                isSelected = isSelected,
                overImage = false,
            )

            binding.textViewContent.text = item.preview
            binding.textViewContent.setTextColor(if (isSelected) colors.accentSoftInk else colors.textPrimary)
            binding.textViewTimestamp.text = dateFormat.format(Date(item.timestamp))
            binding.textViewTimestamp.setTextColor(colors.textSecondary)

            binding.cardClipboardText.setOnClickListener { onItemClicked(item) }
            binding.cardClipboardText.setOnLongClickListener {
                onItemLongClicked(item)
                true
            }
        }
    }

    inner class ImageViewHolder(
        private val binding: ItemClipboardImageBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: ClipboardHistoryItem) {
            val isSelected = isSelectionMode && selectedIds.contains(item.id)
            binding.cardClipboardImage.setCardBackgroundColor(
                when {
                    isSelected -> colors.selectedCardBackground
                    item.isPinned -> colors.pinnedCardBackground
                    else -> colors.cardBackground
                }
            )
            binding.cardClipboardImage.strokeColor = when {
                isSelected -> colors.selectedCardBorder
                item.isPinned -> colors.pinnedCardBorder
                else -> colors.cardBorder
            }
            binding.cardClipboardImage.strokeWidth = binding.root.dp(if (isSelected) 2f else 1f).toInt()
            binding.cardClipboardImage.rippleColor = ColorStateList.valueOf(colors.rippleColor)

            val path = item.contentPath
            val bitmap = thumbnailCache.get(path)?.takeUnless { it.isRecycled }
                ?: ClipboardFileStore.decodeImageThumbnail(path, THUMBNAIL_MAX_PX, THUMBNAIL_MAX_PX)
                    ?.also { thumbnailCache.put(path, it) }
            if (bitmap != null && !bitmap.isRecycled) {
                binding.imageViewContent.setImageBitmap(bitmap)
            } else {
                binding.imageViewContent.setImageDrawable(null)
            }

            binding.clipboardImagePinBadge.visibility =
                if (isSelectionMode && item.isPinned) View.VISIBLE else View.GONE
            binding.clipboardImagePinBadge.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(this@ClipboardHistoryAdapter.colors.accent)
            }
            ImageViewCompat.setImageTintList(
                binding.clipboardImagePinBadge,
                ColorStateList.valueOf(colors.onAccent),
            )

            binding.clipboardImageTypeBadge.setTextColor(Color.WHITE)
            binding.clipboardImageTypeBadge.background = pillDrawable(
                ColorUtils.setAlphaComponent(Color.parseColor("#0F172A"), 190),
                binding.root.dp(999f),
            )

            bindCornerControls(
                pinButton = binding.buttonTogglePin,
                checkBadge = binding.imageSelectCheck,
                item = item,
                isSelected = isSelected,
                overImage = true,
            )

            binding.textViewTimestamp.text = dateFormat.format(Date(item.timestamp))
            binding.textViewTimestamp.setTextColor(colors.textSecondary)

            binding.cardClipboardImage.setOnClickListener { onItemClicked(item) }
            binding.cardClipboardImage.setOnLongClickListener {
                onItemLongClicked(item)
                true
            }
        }

        fun clearImage() {
            binding.imageViewContent.setImageDrawable(null)
        }
    }

    private fun bindCornerControls(
        pinButton: View,
        checkBadge: android.widget.ImageView,
        item: ClipboardHistoryItem,
        isSelected: Boolean,
        overImage: Boolean,
    ) {
        if (isSelectionMode) {
            pinButton.visibility = View.GONE
            checkBadge.visibility = View.VISIBLE
            checkBadge.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (isSelected) {
                    setColor(this@ClipboardHistoryAdapter.colors.accent)
                    setStroke(pinButton.dp(2f).toInt(), this@ClipboardHistoryAdapter.colors.accent)
                } else {
                    setColor(ColorUtils.setAlphaComponent(Color.BLACK, if (overImage) 96 else 36))
                    setStroke(
                        pinButton.dp(2f).toInt(),
                        if (overImage) Color.WHITE else this@ClipboardHistoryAdapter.colors.textPrimary,
                    )
                }
            }
            ImageViewCompat.setImageTintList(
                checkBadge,
                ColorStateList.valueOf(if (isSelected) colors.onAccent else Color.TRANSPARENT),
            )
        } else {
            checkBadge.visibility = View.GONE
            pinButton.visibility = View.VISIBLE
            val iconView = pinButton as android.widget.ImageView
            iconView.setImageResource(
                if (item.isPinned) SymR.drawable.ic_clipboard_pin_24
                else SymR.drawable.ic_clipboard_pin_outline_24
            )
            iconView.background = pillDrawable(
                if (overImage) ColorUtils.setAlphaComponent(Color.parseColor("#0F172A"), 165)
                else ColorUtils.setAlphaComponent(colors.keySurface, 195),
                pinButton.dp(999f),
            )
            ImageViewCompat.setImageTintList(
                iconView,
                ColorStateList.valueOf(
                    when {
                        overImage && item.isPinned -> colors.accent
                        overImage -> Color.WHITE
                        item.isPinned -> colors.accent
                        else -> colors.iconMuted
                    }
                ),
            )
            iconView.contentDescription = iconView.context.getString(
                if (item.isPinned) SymR.string.symbol_clipboard_action_unpin
                else SymR.string.symbol_clipboard_action_pin
            )
            iconView.setOnClickListener { onPinToggleClicked(item) }
        }
    }

    @StringRes
    private fun ClipboardContentType.labelRes(): Int {
        return when (this) {
            ClipboardContentType.URL -> SymR.string.symbol_clipboard_type_url
            ClipboardContentType.EMAIL -> SymR.string.symbol_clipboard_type_email
            ClipboardContentType.PHONE -> SymR.string.symbol_clipboard_type_phone
            ClipboardContentType.COMMAND -> SymR.string.symbol_clipboard_type_command
            ClipboardContentType.IMAGE -> SymR.string.symbol_clipboard_type_image
            ClipboardContentType.TEXT -> SymR.string.symbol_clipboard_title
        }
    }

    private fun pillDrawable(fillColor: Int, radiusPx: Float): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
        }
    }

    private fun View.dp(value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            resources.displayMetrics,
        )
    }

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_TEXT = 1
        private const val VIEW_TYPE_IMAGE = 2
        private const val THUMBNAIL_MAX_PX = 480
        private const val MAX_THUMBNAIL_CACHE_BYTES = 6 * 1024 * 1024 // 6 MiB
    }
}

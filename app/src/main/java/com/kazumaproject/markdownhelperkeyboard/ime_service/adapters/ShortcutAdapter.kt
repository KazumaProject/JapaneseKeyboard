package com.kazumaproject.markdownhelperkeyboard.ime_service.adapters

import android.graphics.PorterDuff
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType

internal class ShortcutIconColorState {
    var iconColor: Int? = null
        private set

    fun setIconColor(color: Int?): Boolean {
        if (iconColor == color) return false
        iconColor = color
        return true
    }
}

class ShortcutAdapter : ListAdapter<ShortcutType, ShortcutAdapter.ViewHolder>(DiffCallback) {

    private object ActiveStatePayload

    /**
     * A listener that gets called when an item is clicked.
     * The listener receives the resource ID of the clicked item.
     */
    var onItemClicked: ((ShortcutType) -> Unit)? = null

    private val iconColorState = ShortcutIconColorState()
    private var keyboardFontSnapshot = KeyboardFontApplicator.processSnapshot
    private var activeShortcutTypes: Set<ShortcutType> = emptySet()
    private var toolbarHeightPx: Int = 0
    private var iconSizePx: Int = 0
    private var floatingPanel = false

    internal fun floatingPanelItemWidth(context: android.content.Context): Int = maxOf(context.dpToPx(48), iconSizePx + context.dpToPx(16))

    internal fun floatingPanelItemHeight(context: android.content.Context): Int = maxOf(context.dpToPx(48), toolbarHeightPx)

    fun setFloatingPanel(value: Boolean) {
        if (floatingPanel == value) return
        floatingPanel = value
        notifyItemRangeChanged(0, itemCount)
    }

    /**
     * ViewHolder now captures clicks and calls the adapter's listener.
     * It's an 'inner class' to access the adapter's onItemClicked property.
     */
    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val imageView: ImageView = view.findViewById(R.id.item_image)

        init {
            itemView.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) {
                    onItemClicked?.invoke(getItem(position))
                }
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_shortcut_toolbar, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        holder.itemView.contentDescription = item.description
        applyShortcutToolbarSize(holder)
        applyShortcutIcon(holder, item)
    }

    override fun onBindViewHolder(
        holder: ViewHolder,
        position: Int,
        payloads: MutableList<Any>,
    ) {
        if (payloads.isNotEmpty() && payloads.all { it === ActiveStatePayload }) {
            applyShortcutIcon(holder, getItem(position))
        } else {
            onBindViewHolder(holder, position)
        }
    }

    private fun applyShortcutIcon(holder: ViewHolder, item: ShortcutType) {
        KeyboardFontGlyphDrawable.setImageResource(
            holder.imageView,
            item.resolveIconResId(),
            keyboardFontSnapshot,
        ) // Enumからアイコン取得

        if (item == ShortcutType.VOICE_INPUT && item in activeShortcutTypes) {
            val activeVoiceColor = androidx.core.content.ContextCompat.getColor(
                holder.itemView.context,
                com.kazumaproject.core.R.color.red,
            )
            holder.imageView.setColorFilter(activeVoiceColor, PorterDuff.Mode.SRC_IN)
            return
        }

        // ★追加: 色が設定されていれば適用し、なければ解除する
        iconColorState.iconColor?.let { color ->
            holder.imageView.setColorFilter(color, PorterDuff.Mode.SRC_IN)
        } ?: run {
            holder.imageView.clearColorFilter()
        }
    }

    fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        if (keyboardFontSnapshot == snapshot) return
        keyboardFontSnapshot = snapshot
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
    }

    fun setShortcutToolbarSize(
        toolbarHeightPx: Int,
        iconSizePx: Int
    ) {
        if (
            this.toolbarHeightPx == toolbarHeightPx &&
            this.iconSizePx == iconSizePx
        ) {
            return
        }
        this.toolbarHeightPx = toolbarHeightPx
        this.iconSizePx = iconSizePx
        if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount)
        }
    }

    // ★追加: 外部から色を設定するメソッド
    fun setIconColor(color: Int?) {
        if (!iconColorState.setIconColor(color)) return
        notifyItemRangeChanged(0, itemCount)
    }

    fun setActiveShortcutTypes(activeTypes: Set<ShortcutType>) {
        if (activeShortcutTypes == activeTypes) return
        val oldActive = activeShortcutTypes
        activeShortcutTypes = activeTypes

        ((oldActive - activeTypes) + (activeTypes - oldActive)).forEach { type ->
            val index = currentList.indexOf(type)
            if (index >= 0) {
                // Keep the touched holder while changing its icon, so a close/reopen tap
                // is not lost when DefaultItemAnimator replaces the item view.
                notifyItemChanged(index, ActiveStatePayload)
            }
        }
    }

    fun setKeyboardLayoutEditActive(active: Boolean) {
        setActiveShortcutTypes(
            if (active) {
                activeShortcutTypes + ShortcutType.KEYBOARD_LAYOUT_EDIT
            } else {
                activeShortcutTypes - ShortcutType.KEYBOARD_LAYOUT_EDIT
            }
        )
    }

    fun setVoiceInputActive(active: Boolean) {
        setActiveShortcutTypes(
            if (active) {
                activeShortcutTypes + ShortcutType.VOICE_INPUT
            } else {
                activeShortcutTypes - ShortcutType.VOICE_INPUT
            }
        )
    }

    private fun applyShortcutToolbarSize(holder: ViewHolder) {
        if (toolbarHeightPx <= 0 || iconSizePx <= 0) return
        val context = holder.itemView.context
        val itemMinWidthPx = context.dpToPx(64)
        val horizontalPaddingPx = context.dpToPx(36)
        val itemWidthPx = maxOf(itemMinWidthPx, iconSizePx + horizontalPaddingPx)

        holder.itemView.layoutParams = holder.itemView.layoutParams.apply {
            width = if (floatingPanel) ViewGroup.LayoutParams.MATCH_PARENT else itemWidthPx
            height = if (floatingPanel) floatingPanelItemHeight(context) else toolbarHeightPx
        }
        holder.imageView.layoutParams = holder.imageView.layoutParams.apply {
            width = iconSizePx
            height = iconSizePx
        }
    }

    private fun ShortcutType.resolveIconResId(): Int {
        return if (this in activeShortcutTypes) {
            activeIconResId ?: iconResId
        } else {
            iconResId
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<ShortcutType>() {
        override fun areItemsTheSame(oldItem: ShortcutType, newItem: ShortcutType): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: ShortcutType, newItem: ShortcutType): Boolean =
            oldItem == newItem
    }
}

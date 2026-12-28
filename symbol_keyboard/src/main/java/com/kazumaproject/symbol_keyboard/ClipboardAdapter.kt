package com.kazumaproject.symbol_keyboard

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textview.MaterialTextView
import com.kazumaproject.core.data.clipboard.ClipboardItem
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.listeners.ClipboardItemAction

class ClipboardAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var items: List<ClipboardListItem> = emptyList()
    private var keyboardFontSnapshot = KeyboardFontApplicator.processSnapshot
    private var colors: ClipboardUiColors = ClipboardUiColors.defaultLight()
    private var showTypeChips: Boolean = true
    private var isSelectionMode: Boolean = false
    private var selectedIds: Set<Long> = emptySet()

    private var activeActionPopup: PopupWindow? = null

    private var onItemClickListener: ((ClipboardItem) -> Unit)? = null
    private var onItemActionListener: ((ClipboardItem, ClipboardItemAction) -> Unit)? = null
    private var onEditItemListener: ((ClipboardItem.Text) -> Unit)? = null
    private var onSelectionToggleListener: ((ClipboardItem) -> Unit)? = null
    private var onEnterSelectionModeListener: ((ClipboardItem) -> Unit)? = null

    fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        if (keyboardFontSnapshot == snapshot) return
        keyboardFontSnapshot = snapshot
        dismissActivePopupMenu()
        notifyDataSetChanged()
    }

    fun setThemeColors(newColors: ClipboardUiColors) {
        if (colors == newColors) return
        colors = newColors
        dismissActivePopupMenu()
        notifyDataSetChanged()
    }

    fun setShowTypeChips(enabled: Boolean) {
        if (showTypeChips == enabled) return
        showTypeChips = enabled
        notifyDataSetChanged()
    }

    fun setSelectionState(editMode: Boolean, newSelectedIds: Set<Long>) {
        if (isSelectionMode == editMode && selectedIds == newSelectedIds) return
        isSelectionMode = editMode
        selectedIds = newSelectedIds.toSet()
        if (editMode) dismissActivePopupMenu()
        notifyDataSetChanged()
    }

    fun setOnItemClickListener(listener: ((ClipboardItem) -> Unit)?) {
        this.onItemClickListener = listener
    }

    fun setOnItemActionListener(listener: ((ClipboardItem, ClipboardItemAction) -> Unit)?) {
        this.onItemActionListener = listener
    }

    fun setOnEditItemListener(listener: ((ClipboardItem.Text) -> Unit)?) {
        this.onEditItemListener = listener
    }

    fun setOnSelectionToggleListener(listener: ((ClipboardItem) -> Unit)?) {
        this.onSelectionToggleListener = listener
    }

    fun setOnEnterSelectionModeListener(listener: ((ClipboardItem) -> Unit)?) {
        this.onEnterSelectionModeListener = listener
    }

    override fun getItemCount(): Int = items.size

    private fun getItem(position: Int): ClipboardListItem = items[position]

    fun submitList(newItems: List<ClipboardListItem>, commitCallback: (() -> Unit)? = null) {
        val oldItems = items
        val updated = newItems.toList()
        if (oldItems === updated) {
            commitCallback?.invoke()
            return
        }
        if (oldItems != updated) {
            dismissActivePopupMenu()
        }
        val diffResult = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldItems.size
            override fun getNewListSize(): Int = updated.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val oldItem = oldItems[oldItemPosition]
                val newItem = updated[newItemPosition]
                return when {
                    oldItem is ClipboardListItem.Header && newItem is ClipboardListItem.Header ->
                        oldItem.kind == newItem.kind

                    oldItem is ClipboardListItem.Content && newItem is ClipboardListItem.Content ->
                        clipboardItemId(oldItem.item) == clipboardItemId(newItem.item)

                    else -> false
                }
            }

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                return oldItems[oldItemPosition] == updated[newItemPosition]
            }
        })
        items = updated
        diffResult.dispatchUpdatesTo(this)
        commitCallback?.invoke()
    }

    fun isHeader(position: Int): Boolean {
        return position in items.indices && items[position] is ClipboardListItem.Header
    }

    fun isActionPopupShowing(): Boolean = activeActionPopup?.isShowing == true

    fun release() {
        dismissActivePopupMenu()
        if (items.isNotEmpty()) {
            items = emptyList()
            notifyDataSetChanged()
        }
        onItemClickListener = null
        onItemActionListener = null
        onEditItemListener = null
        onSelectionToggleListener = null
        onEnterSelectionModeListener = null
    }

    inner class ClipboardHeaderViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val iconView: ImageView = itemView.findViewById(R.id.clipboard_section_icon)
        private val titleView: MaterialTextView = itemView.findViewById(R.id.clipboard_header_text)
        private val countView: MaterialTextView = itemView.findViewById(R.id.clipboard_section_count)
        private val subtitleView: MaterialTextView =
            itemView.findViewById(R.id.clipboard_section_subtitle)

        fun bind(item: ClipboardListItem.Header) {
            val isPinnedHeader = item.kind == ClipboardListItem.HeaderKind.PINNED
            iconView.setImageResource(
                if (isPinnedHeader) R.drawable.ic_clipboard_pin_24
                else R.drawable.ic_clipboard_clock_24
            )
            ImageViewCompat.setImageTintList(
                iconView,
                ColorStateList.valueOf(if (isPinnedHeader) colors.accent else colors.iconMuted),
            )

            titleView.text = item.title
            titleView.setTextColor(colors.textPrimary)
            KeyboardFontApplicator.apply(titleView, keyboardFontSnapshot)

            countView.text = item.count.toString()
            countView.setTextColor(colors.textSecondary)
            countView.background = pillDrawable(colors.keySurface, itemView.dp(999).toFloat())
            KeyboardFontApplicator.apply(countView, keyboardFontSnapshot)

            if (item.subtitle.isNullOrBlank()) {
                subtitleView.visibility = View.GONE
            } else {
                subtitleView.visibility = View.VISIBLE
                subtitleView.text = item.subtitle
                subtitleView.setTextColor(colors.textSecondary)
                KeyboardFontApplicator.apply(subtitleView, keyboardFontSnapshot)
            }
        }
    }

    inner class ClipboardViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val cardView: MaterialCardView = itemView.findViewById(R.id.clipboard_text_card_view)
        private val textContainer: LinearLayout = itemView.findViewById(R.id.clipboard_text_container)
        private val metaRow: LinearLayout = itemView.findViewById(R.id.clipboard_meta_row)
        private val typeChip: MaterialTextView = itemView.findViewById(R.id.clipboard_type_chip)
        private val pinIndicator: ImageView = itemView.findViewById(R.id.clipboard_pin_indicator)
        private val textView: MaterialTextView = itemView.findViewById(R.id.clipboard_text_view)
        private val imageContainer: FrameLayout = itemView.findViewById(R.id.clipboard_image_container)
        private val imageView: ImageView = itemView.findViewById(R.id.clipboard_image_view)
        private val imagePinBadge: ImageView = itemView.findViewById(R.id.clipboard_image_pin_badge)
        private val imageTypeBadge: MaterialTextView =
            itemView.findViewById(R.id.clipboard_image_type_badge)
        private val menuButton: ImageView = itemView.findViewById(R.id.clipboard_card_menu_button)
        private val checkBadge: ImageView = itemView.findViewById(R.id.clipboard_card_check_badge)

        init {
            itemView.setOnClickListener {
                val item = getContentItem() ?: return@setOnClickListener
                if (isSelectionMode) {
                    onSelectionToggleListener?.invoke(item)
                } else {
                    onItemClickListener?.invoke(item)
                }
            }
            itemView.setOnLongClickListener {
                val item = getContentItem() ?: return@setOnLongClickListener true
                if (isSelectionMode) {
                    onSelectionToggleListener?.invoke(item)
                } else {
                    showClipboardActionPopup(cardView, item)
                }
                true
            }
            menuButton.setOnClickListener {
                val item = getContentItem() ?: return@setOnClickListener
                if (!isSelectionMode) {
                    showClipboardActionPopup(cardView, item)
                }
            }
        }

        fun bind(item: ClipboardItem) {
            if (item is ClipboardItem.Empty) {
                cardView.visibility = View.GONE
                clearImage()
                return
            }
            cardView.visibility = View.VISIBLE

            val isPinned = item.isPinned()
            val isSelected = isSelectionMode && selectedIds.contains(item.itemId())

            val cardBg = when {
                isSelected -> colors.selectedCardBackground
                isPinned -> colors.pinnedCardBackground
                else -> colors.cardBackground
            }
            val cardStroke = when {
                isSelected -> colors.selectedCardBorder
                isPinned -> colors.pinnedCardBorder
                else -> colors.cardBorder
            }
            val strokePx = itemView.dp(if (isSelected) 2 else 1)
            cardView.setCardBackgroundColor(cardBg)
            cardView.strokeColor = cardStroke
            cardView.strokeWidth = strokePx
            cardView.rippleColor = ColorStateList.valueOf(colors.rippleColor)

            // Corner action button vs selection checkbox
            if (isSelectionMode) {
                menuButton.visibility = View.GONE
                checkBadge.visibility = View.VISIBLE
                val badgeBg = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (isSelected) {
                        setColor(this@ClipboardAdapter.colors.accent)
                        setStroke(itemView.dp(2), this@ClipboardAdapter.colors.accent)
                    } else {
                        setColor(ColorUtils.setAlphaComponent(Color.BLACK, 44))
                        setStroke(itemView.dp(2), this@ClipboardAdapter.colors.textPrimary)
                    }
                }
                checkBadge.background = badgeBg
                ImageViewCompat.setImageTintList(
                    checkBadge,
                    ColorStateList.valueOf(if (isSelected) colors.onAccent else Color.TRANSPARENT),
                )
            } else {
                checkBadge.visibility = View.GONE
                menuButton.visibility = View.VISIBLE
                menuButton.background = RippleDrawable(
                    ColorStateList.valueOf(colors.rippleColor),
                    pillDrawable(
                        ColorUtils.setAlphaComponent(colors.keySurface, 195),
                        itemView.dp(999).toFloat(),
                    ),
                    null,
                )
                ImageViewCompat.setImageTintList(
                    menuButton,
                    ColorStateList.valueOf(colors.iconPrimary),
                )
            }

            when (item) {
                is ClipboardItem.Image -> bindImage(item, isPinned)
                is ClipboardItem.Text -> bindText(item, isPinned, isSelected)
                ClipboardItem.Empty -> Unit
            }
        }

        private fun bindImage(item: ClipboardItem.Image, isPinned: Boolean) {
            textContainer.visibility = View.GONE
            imageContainer.visibility = View.VISIBLE
            if (item.bitmap.isRecycled) {
                imageView.setImageDrawable(null)
            } else {
                imageView.setImageBitmap(item.bitmap)
            }
            imageView.scaleType = ImageView.ScaleType.CENTER_CROP

            if (isPinned) {
                imagePinBadge.visibility = View.VISIBLE
                imagePinBadge.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(this@ClipboardAdapter.colors.accent)
                }
                ImageViewCompat.setImageTintList(
                    imagePinBadge,
                    ColorStateList.valueOf(colors.onAccent),
                )
            } else {
                imagePinBadge.visibility = View.GONE
            }

            if (showTypeChips) {
                imageTypeBadge.visibility = View.VISIBLE
                imageTypeBadge.setText(R.string.symbol_clipboard_type_image)
                imageTypeBadge.setTextColor(Color.WHITE)
                imageTypeBadge.background = pillDrawable(
                    ColorUtils.setAlphaComponent(Color.parseColor("#0F172A"), 190),
                    itemView.dp(999).toFloat(),
                )
                KeyboardFontApplicator.apply(imageTypeBadge, keyboardFontSnapshot)
            } else {
                imageTypeBadge.visibility = View.GONE
            }
        }

        private fun bindText(item: ClipboardItem.Text, isPinned: Boolean, isSelected: Boolean) {
            clearImage()
            imageContainer.visibility = View.GONE
            textContainer.visibility = View.VISIBLE

            val contentType = ClipboardContentClassifier.classify(item)
            val showChip = showTypeChips && contentType != ClipboardContentType.TEXT

            if (showChip) {
                typeChip.visibility = View.VISIBLE
                typeChip.setText(contentType.labelRes())
                typeChip.setTextColor(if (isSelected) colors.accentSoftInk else colors.chipText)
                typeChip.background = pillDrawable(
                    if (isSelected) ColorUtils.setAlphaComponent(colors.accent, 42) else colors.chipBackground,
                    itemView.dp(6).toFloat(),
                )
                KeyboardFontApplicator.apply(typeChip, keyboardFontSnapshot)
            } else {
                typeChip.visibility = View.GONE
            }

            if (isPinned) {
                pinIndicator.visibility = View.VISIBLE
                ImageViewCompat.setImageTintList(
                    pinIndicator,
                    ColorStateList.valueOf(colors.accent),
                )
            } else {
                pinIndicator.visibility = View.GONE
            }

            val hasMetaRow = showChip || isPinned
            metaRow.visibility = if (hasMetaRow) View.VISIBLE else View.GONE
            textView.setPaddingRelative(0, 0, if (hasMetaRow) 0 else itemView.dp(28), 0)

            textView.text = item.text
            textView.setTextColor(if (isSelected) colors.accentSoftInk else colors.textPrimary)
            KeyboardFontApplicator.apply(textView, keyboardFontSnapshot)
        }

        fun clearImage() {
            imageView.setImageDrawable(null)
        }

        private fun getContentItem(): ClipboardItem? {
            val position = bindingAdapterPosition
            if (position == RecyclerView.NO_POSITION || position >= itemCount) return null
            return (getItem(position) as? ClipboardListItem.Content)?.item
        }
    }

    override fun getItemViewType(position: Int): Int {
        return when (getItem(position)) {
            is ClipboardListItem.Header -> VIEW_TYPE_HEADER
            is ClipboardListItem.Content -> VIEW_TYPE_CONTENT
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_HEADER -> {
                val view = inflater.inflate(R.layout.clipboard_section_header, parent, false)
                ClipboardHeaderViewHolder(view)
            }

            else -> {
                val view = inflater.inflate(R.layout.clipboard_item_view, parent, false)
                ClipboardViewHolder(view)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        applyFullSpan(holder, holder is ClipboardHeaderViewHolder)
        when (val item = getItem(position)) {
            is ClipboardListItem.Header -> (holder as ClipboardHeaderViewHolder).bind(item)
            is ClipboardListItem.Content -> (holder as ClipboardViewHolder).bind(item.item)
        }
    }

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        super.onViewAttachedToWindow(holder)
        applyFullSpan(holder, holder is ClipboardHeaderViewHolder)
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        if (holder is ClipboardViewHolder) {
            holder.clearImage()
        }
    }

    private fun applyFullSpan(holder: RecyclerView.ViewHolder, fullSpan: Boolean) {
        val lp = holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams ?: return
        if (lp.isFullSpan != fullSpan) {
            lp.isFullSpan = fullSpan
        }
    }

    fun dismissActivePopupMenu() {
        val popup = activeActionPopup
        activeActionPopup = null
        popup?.dismiss()
    }

    private fun showClipboardActionPopup(anchor: View, item: ClipboardItem) {
        if (!anchor.isAttachedToWindow || anchor.windowToken == null) return
        dismissActivePopupMenu()

        val context = anchor.context
        val pad = anchor.dp(6)
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = anchor.dp(16).toFloat()
                setColor(this@ClipboardAdapter.colors.popoverBackground)
                setStroke(anchor.dp(1), this@ClipboardAdapter.colors.popoverBorder)
            }
        }

        val popup = PopupWindow(
            content,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false,
        ).apply {
            isFocusable = false
            isOutsideTouchable = true
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setIsClippedToScreen(true)
            }
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = anchor.dp(8).toFloat()
        }

        fun addButton(
            @DrawableRes iconRes: Int,
            @StringRes labelRes: Int,
            @ColorInt bgColor: Int,
            @ColorInt fgColor: Int,
            isFirst: Boolean = false,
            onClick: () -> Unit,
        ) {
            val button = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumWidth = anchor.dp(54)
                setPadding(anchor.dp(6), anchor.dp(8), anchor.dp(6), anchor.dp(8))
                isClickable = true
                isFocusable = false
                background = RippleDrawable(
                    ColorStateList.valueOf(colors.rippleColor),
                    pillDrawable(bgColor, anchor.dp(12).toFloat()),
                    null,
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (!isFirst) marginStart = anchor.dp(4)
                }
                setOnClickListener {
                    dismissActivePopupMenu()
                    onClick()
                }
            }
            val icon = ImageView(context).apply {
                setImageResource(iconRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
                ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(fgColor))
            }
            val label = MaterialTextView(context).apply {
                setText(labelRes)
                setTextColor(fgColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                KeyboardFontApplicator.apply(this, keyboardFontSnapshot)
            }
            button.addView(icon, LinearLayout.LayoutParams(anchor.dp(18), anchor.dp(18)))
            button.addView(
                label,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = anchor.dp(4) },
            )
            content.addView(button)
        }

        val isPinned = item.isPinned()
        addButton(
            iconRes = com.kazumaproject.core.R.drawable.content_paste_24px,
            labelRes = R.string.symbol_clipboard_action_paste,
            bgColor = colors.accentSoft,
            fgColor = colors.accentSoftInk,
            isFirst = true,
        ) {
            onItemActionListener?.invoke(item, ClipboardItemAction.PASTE)
        }
        addButton(
            iconRes = R.drawable.ic_clipboard_pin_outline_24,
            labelRes = if (isPinned) R.string.symbol_clipboard_action_unpin_short else R.string.symbol_clipboard_action_pin,
            bgColor = colors.keySurface,
            fgColor = colors.textPrimary,
        ) {
            onItemActionListener?.invoke(
                item,
                if (isPinned) ClipboardItemAction.UNPIN else ClipboardItemAction.PIN,
            )
        }
        val editListener = onEditItemListener
        if (item is ClipboardItem.Text && editListener != null) {
            addButton(
                iconRes = R.drawable.ic_clipboard_edit_24,
                labelRes = R.string.symbol_clipboard_action_edit,
                bgColor = colors.keySurface,
                fgColor = colors.textPrimary,
            ) {
                editListener.invoke(item)
            }
        }
        addButton(
            iconRes = R.drawable.ic_clipboard_select_all_24,
            labelRes = R.string.symbol_clipboard_action_select,
            bgColor = colors.keySurface,
            fgColor = colors.textPrimary,
        ) {
            onEnterSelectionModeListener?.invoke(item)
        }
        addButton(
            iconRes = com.kazumaproject.core.R.drawable.baseline_delete_24,
            labelRes = R.string.symbol_clipboard_action_delete,
            bgColor = colors.dangerBackground,
            fgColor = colors.dangerText,
        ) {
            onItemActionListener?.invoke(item, ClipboardItemAction.DELETE)
        }

        popup.setOnDismissListener {
            if (activeActionPopup === popup) {
                activeActionPopup = null
            }
        }

        content.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )

        val popW = content.measuredWidth
        val popH = content.measuredHeight
        val margin = anchor.dp(6)
        val root = anchor.rootView
        val anchorLoc = IntArray(2).also { anchor.getLocationOnScreen(it) }
        val rootLoc = IntArray(2).also { root.getLocationOnScreen(it) }
        val rootWidth = root.width
        val rootHeight = root.height

        val xOff: Int
        val yOff: Int
        if (rootWidth > 0 && rootHeight > 0) {
            val anchorLeft = anchorLoc[0] - rootLoc[0]
            val anchorTop = anchorLoc[1] - rootLoc[1]
            val minX = margin
            val maxX = maxOf(minX, rootWidth - popW - margin)
            val clampedX = anchorLeft.coerceIn(minX, maxX)
            xOff = clampedX - anchorLeft

            val belowTop = anchorTop + anchor.height + margin
            yOff = if (belowTop + popH <= rootHeight - margin) {
                margin
            } else {
                val aboveTop = (anchorTop - popH - margin).coerceAtLeast(margin)
                aboveTop - (anchorTop + anchor.height)
            }
        } else {
            xOff = 0
            yOff = margin
        }

        try {
            popup.showAsDropDown(anchor, xOff, yOff)
            activeActionPopup = popup
        } catch (_: WindowManager.BadTokenException) {
            activeActionPopup = null
        }
    }

    private fun ClipboardItem.isPinned(): Boolean {
        return when (this) {
            is ClipboardItem.Image -> isPinned
            is ClipboardItem.Text -> isPinned
            ClipboardItem.Empty -> false
        }
    }

    private fun ClipboardItem.itemId(): Long = clipboardItemId(this)

    @StringRes
    private fun ClipboardContentType.labelRes(): Int {
        return when (this) {
            ClipboardContentType.URL -> R.string.symbol_clipboard_type_url
            ClipboardContentType.EMAIL -> R.string.symbol_clipboard_type_email
            ClipboardContentType.PHONE -> R.string.symbol_clipboard_type_phone
            ClipboardContentType.COMMAND -> R.string.symbol_clipboard_type_command
            ClipboardContentType.IMAGE -> R.string.symbol_clipboard_type_image
            ClipboardContentType.TEXT -> R.string.symbol_clipboard_title
        }
    }

    private fun pillDrawable(@ColorInt fillColor: Int, radiusPx: Float): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
        }
    }

    private fun View.dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics,
        ).toInt()
    }

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_CONTENT = 1

        internal fun clipboardItemId(item: ClipboardItem): Long {
            return when (item) {
                is ClipboardItem.Image -> item.id
                is ClipboardItem.Text -> item.id
                ClipboardItem.Empty -> Long.MIN_VALUE
            }
        }
    }
}

package com.kazumaproject.markdownhelperkeyboard.ime_service.floating_clipboard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import androidx.core.widget.TextViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.google.android.material.switchmaterial.SwitchMaterial
import com.kazumaproject.core.data.clipboard.ClipboardItem
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.listeners.ClipboardItemAction
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.FloatingPanelFrame
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.FloatingWindowCoordinates
import com.kazumaproject.symbol_keyboard.ClipboardContentClassifier
import com.kazumaproject.symbol_keyboard.ClipboardContentType
import com.kazumaproject.symbol_keyboard.R as SymR

/** A history list that never takes the application's input focus. */
internal class FloatingClipboardView(
    context: Context,
    onEdit: () -> Unit,
    onHandle: (MotionEvent) -> Unit,
    onHide: () -> Unit,
    private val onHistoryEnabled: (Boolean) -> Unit,
    private val onAction: (ClipboardItem, ClipboardItemAction) -> Unit,
) : FloatingPanelFrame(context, onEdit, onHandle, onHide = onHide) {
    private var font = KeyboardFontApplicator.processSnapshot
    private var menu: PopupWindow? = null
    private var busy = false
    private var changingSwitch = false
    private var historyEnabled = false
    private var unpinnedRetentionHours: Int? = null
    private var currentVisibleItems: List<ClipboardItem> = emptyList()
    private var isViewInitialized = false

    private val headerBar = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }
    private val history = SwitchMaterial(context).apply {
        setText(R.string.floating_clipboard_history)
        textSize = 13f
        minHeight = dp(44)
        setPadding(dp(8), 0, dp(8), 0)
        isFocusable = false
        setOnCheckedChangeListener { _, checked ->
            if (!changingSwitch) {
                historyEnabled = checked
                renderBannerAndEmptyState()
                onHistoryEnabled(checked)
            }
        }
    }
    private val headerDivider = View(context)

    private val pausedBanner = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(5), dp(8), dp(5))
        visibility = GONE
    }
    private val pausedBannerText = TextView(context).apply {
        setText(SymR.string.symbol_clipboard_paused_banner_message)
        textSize = 11.5f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val pausedBannerCta = TextView(context).apply {
        setText(SymR.string.symbol_clipboard_paused_banner_cta)
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        setPadding(dp(10), dp(4), dp(10), dp(4))
        isClickable = true
        isFocusable = false
        setOnClickListener {
            if (!busy && !editing) {
                updateHistoryEnabled(true)
                onHistoryEnabled(true)
            }
        }
    }

    private val emptyContainer = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(20), dp(16), dp(16))
        visibility = GONE
    }
    private val emptyIcon = ImageView(context).apply {
        setImageResource(SymR.drawable.ic_clipboard_off_48)
        contentDescription = null
    }
    private val empty = TextView(context).apply {
        setText(R.string.floating_clipboard_empty)
        textSize = 13f
        gravity = Gravity.CENTER
        setPadding(dp(4), dp(8), dp(4), 0)
    }
    private val error = TextView(context).apply {
        setText(R.string.update_failed)
        textSize = 12f
        setPadding(dp(8), dp(4), dp(8), dp(4))
        visibility = GONE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private val staggeredLM = StaggeredGridLayoutManager(1, StaggeredGridLayoutManager.VERTICAL).apply {
        gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS
    }
    private val popupScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState != RecyclerView.SCROLL_STATE_IDLE) dismissMenu()
        }
    }
    private val adapter = Items()
    private val recycler = RecyclerView(context).apply {
        layoutManager = staggeredLM
        adapter = this@FloatingClipboardView.adapter
        itemAnimator = null
        overScrollMode = OVER_SCROLL_NEVER
        setPadding(dp(2), dp(2), dp(2), dp(4))
        clipToPadding = false
        addOnScrollListener(popupScrollListener)
    }

    init {
        contentDescription = context.getString(R.string.floating_clipboard_title)
        pausedBanner.addView(pausedBannerText, LinearLayout.LayoutParams(0, -2, 1f))
        pausedBanner.addView(pausedBannerCta, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        emptyContainer.addView(emptyIcon, LinearLayout.LayoutParams(dp(36), dp(36)))
        emptyContainer.addView(empty, LinearLayout.LayoutParams(-2, -2))

        headerBar.addView(history, LinearLayout.LayoutParams(-1, dp(44)))
        headerBar.addView(headerDivider, LinearLayout.LayoutParams(-1, dp(1).coerceAtLeast(1)))

        contentContainer.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(headerBar, LinearLayout.LayoutParams(-1, -2))
            addView(pausedBanner, LinearLayout.LayoutParams(-1, -2))
            addView(error, LinearLayout.LayoutParams(-1, -2))
            addView(emptyContainer, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(recycler, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        paintContent()
        setKeyboardFont(font)
        isViewInitialized = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val targetSpan = if (w >= dp(TWO_COLUMN_MIN_WIDTH_DP)) 2 else 1
        if (staggeredLM.spanCount != targetSpan) {
            staggeredLM.spanCount = targetSpan
            staggeredLM.invalidateSpanAssignments()
        }
    }

    fun updateItems(items: List<ClipboardItem>) {
        val visible = items.filter { it !== ClipboardItem.Empty }
        currentVisibleItems = visible
        renderBannerAndEmptyState()
        submitRows()
    }

    fun updateUnpinnedRetentionHours(hours: Int?) {
        val normalized = hours?.coerceIn(1, 72)
        if (unpinnedRetentionHours == normalized) return
        unpinnedRetentionHours = normalized
        submitRows()
    }

    private fun submitRows() {
        val visible = currentVisibleItems
        val rows = buildList {
            val pinned = visible.filter { it.pinned() }
            val unpinned = visible.filterNot { it.pinned() }
            if (pinned.isNotEmpty()) {
                add(Row.Header(HeaderKind.PINNED, SymR.string.symbol_clipboard_section_pinned, null))
                addAll(pinned.map { Row.Content(it) })
            }
            if (unpinned.isNotEmpty()) {
                val subtitle = unpinnedRetentionHours?.let {
                    context.resources.getString(SymR.string.symbol_clipboard_retention_hours, it)
                }
                add(Row.Header(HeaderKind.RECENT, SymR.string.symbol_clipboard_section_recent, subtitle))
                addAll(unpinned.map { Row.Content(it) })
            }
        }
        adapter.submitItems(rows)
    }

    private fun renderBannerAndEmptyState() {
        val isEmpty = currentVisibleItems.isEmpty()
        emptyContainer.visibility = if (isEmpty) VISIBLE else GONE
        recycler.visibility = if (isEmpty) GONE else VISIBLE
        pausedBanner.visibility = if (!historyEnabled && !isEmpty) VISIBLE else GONE
        emptyIcon.setImageResource(
            if (historyEnabled) com.kazumaproject.core.R.drawable.clip_board
            else SymR.drawable.ic_clipboard_off_48
        )
    }

    fun updateHistoryEnabled(enabled: Boolean) {
        historyEnabled = enabled
        changingSwitch = true
        try {
            history.isChecked = enabled
        } finally {
            changingSwitch = false
        }
        renderBannerAndEmptyState()
    }

    fun setBusy(value: Boolean) {
        busy = value
        history.isEnabled = !value && !editing
        pausedBannerCta.isEnabled = !value && !editing
        pausedBannerCta.alpha = if (value || editing) 0.5f else 1f
        recycler.isEnabled = !value && !editing
        if (value) error.visibility = GONE
    }

    fun showError() {
        error.visibility = VISIBLE
    }

    fun dismissMenu() {
        val popup = menu
        menu = null
        popup?.dismiss()
    }

    fun release() {
        dismissMenu()
        recycler.removeOnScrollListener(popupScrollListener)
        currentVisibleItems = emptyList()
        adapter.submitItems(emptyList())
    }

    private fun dispatch(item: ClipboardItem, action: ClipboardItemAction) {
        if (!busy && !editing) onAction(item, action)
    }

    private fun highContrastAccent(): Int {
        val isLight = ColorUtils.calculateLuminance(colors.background) > 0.5
        val lum = ColorUtils.calculateLuminance(accent)
        return when {
            isLight && lum > 0.45 -> Color.parseColor("#0061A4")
            !isLight && lum < 0.25 -> Color.parseColor("#8CCAFF")
            else -> accent
        }
    }

    private fun onHighContrastAccent(): Int {
        return if (ColorUtils.calculateLuminance(highContrastAccent()) > 0.45) {
            Color.parseColor("#003259")
        } else {
            Color.WHITE
        }
    }

    private fun accentSoftColor(): Int {
        val isLight = ColorUtils.calculateLuminance(colors.background) > 0.5
        return ColorUtils.blendARGB(colors.background, highContrastAccent(), if (isLight) 0.14f else 0.26f)
    }

    private fun accentSoftInk(): Int {
        val soft = accentSoftColor()
        return if (ColorUtils.calculateLuminance(soft) > 0.45) {
            if (ColorUtils.calculateLuminance(inkColor) < 0.3) inkColor else Color.parseColor("#003259")
        } else {
            Color.WHITE
        }
    }

    private fun dangerBackground(): Int {
        val isLight = ColorUtils.calculateLuminance(colors.background) > 0.5
        return if (isLight) Color.parseColor("#FFDAD6") else Color.parseColor("#690005")
    }

    private fun dangerText(): Int {
        val isLight = ColorUtils.calculateLuminance(colors.background) > 0.5
        return if (isLight) Color.parseColor("#BA1A1A") else Color.parseColor("#FFB4AB")
    }

    private fun showMenu(anchor: View, item: ClipboardItem) {
        dismissMenu()
        val isLight = ColorUtils.calculateLuminance(colors.background) > 0.5
        val actions = listOf(
            Triple(
                ClipboardItemAction.PASTE,
                SymR.string.symbol_clipboard_action_paste,
                com.kazumaproject.core.R.drawable.content_paste_24px,
            ),
            Triple(
                if (item.pinned()) ClipboardItemAction.UNPIN else ClipboardItemAction.PIN,
                if (item.pinned()) SymR.string.symbol_clipboard_action_unpin
                else SymR.string.symbol_clipboard_action_pin,
                SymR.drawable.ic_clipboard_pin_outline_24,
            ),
            Triple(
                ClipboardItemAction.DELETE,
                SymR.string.symbol_clipboard_action_delete,
                com.kazumaproject.core.R.drawable.baseline_delete_24,
            ),
        )
        val pad = dp(8)
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(this@FloatingClipboardView.colors.background)
                setStroke(dp(1), ColorUtils.setAlphaComponent(inkColor, if (isLight) 36 else 56))
            }
        }
        val softBg = accentSoftColor()
        val softInk = accentSoftInk()
        val neutralBg = colors.candidate
        val redBg = dangerBackground()
        val redText = dangerText()
        actions.forEachIndexed { index, (action, labelRes, iconRes) ->
            val bg = when (action) {
                ClipboardItemAction.PASTE -> softBg
                ClipboardItemAction.DELETE -> redBg
                else -> neutralBg
            }
            val fg = when (action) {
                ClipboardItemAction.PASTE -> softInk
                ClipboardItemAction.DELETE -> redText
                else -> inkColor
            }
            content.addView(TextView(context).apply {
                setText(labelRes)
                textSize = 11.5f
                setTextColor(fg)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                minimumWidth = dp(64)
                minimumHeight = dp(68)
                setPadding(dp(8), dp(10), dp(8), dp(10))
                setCompoundDrawablesWithIntrinsicBounds(0, iconRes, 0, 0)
                compoundDrawablePadding = dp(5)
                TextViewCompat.setCompoundDrawableTintList(this, ColorStateList.valueOf(fg))
                tag = action
                isFocusable = false
                isClickable = true
                background = RippleDrawable(
                    ColorStateList.valueOf(ColorUtils.setAlphaComponent(inkColor, 32)),
                    GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(12).toFloat()
                        setColor(bg)
                    },
                    null,
                )
                KeyboardFontApplicator.apply(this, font)
                setOnClickListener {
                    popupDismissAndDispatch(item, action)
                }
            }, LinearLayout.LayoutParams(-2, -2).apply {
                if (index > 0) marginStart = dp(6)
            })
        }

        content.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val popW = content.measuredWidth.coerceAtLeast(dp(208))
        val popH = content.measuredHeight.coerceAtLeast(dp(84))

        // A focusable menu can restart the application's editor when dismissed.
        // Keep the IME and its target connected while offering the same long-press actions.
        val popup = PopupWindow(content, popW, popH, false).apply {
            isOutsideTouchable = true
            if (Build.VERSION.SDK_INT >= 29) setIsClippedToScreen(true)
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            windowLayoutType = WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL
            elevation = dp(8).toFloat()
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        popup.setOnDismissListener { if (menu === popup) menu = null }
        menu = popup
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                popup.showAsDropDown(anchor, 0, 0, Gravity.END)
            } else {
                // Pre-26 drop-downs use the row's sub-window token, which WindowManager
                // rejects for another sub-window. Attach to the IME's parent window instead.
                // We clamp to the display ourselves; the old framework otherwise clips
                // this child to the IME's content frame and moves it away from the row.
                popup.isClippingEnabled = false
                val parent = applicationWindowView ?: anchor.rootView
                // A NO_LIMITS panel can report a ±10000 window frame on old releases;
                // use the physical display and system insets as the menu's outer bounds.
                val frame = FloatingWindowCoordinates(context.getSystemService(WindowManager::class.java))
                    .safeArea(anchor)
                val row = IntArray(2).also(anchor::getLocationOnScreen)
                val parentScreen = IntArray(2).also(parent::getLocationOnScreen)
                val parentWindow = IntArray(2).also(parent::getLocationInWindow)
                val rightAligned = Gravity.getAbsoluteGravity(Gravity.END, anchor.layoutDirection) and
                    Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.RIGHT
                val x = (if (rightAligned) row[0] + anchor.width - popup.width else row[0])
                    .coerceIn(frame.left, maxOf(frame.left, frame.right - popup.width))
                val below = row[1] + anchor.height
                val y = (if (below + popup.height <= frame.bottom) below else row[1] - popup.height)
                    .coerceIn(frame.top, maxOf(frame.top, frame.bottom - popup.height))
                popup.showAtLocation(
                    parent,
                    Gravity.TOP or Gravity.LEFT,
                    x - (parentScreen[0] - parentWindow[0]),
                    y - (parentScreen[1] - parentWindow[1]),
                )
            }
        } catch (_: WindowManager.BadTokenException) {
            if (menu === popup) menu = null
        }
    }

    private fun popupDismissAndDispatch(item: ClipboardItem, action: ClipboardItemAction) {
        dismissMenu()
        dispatch(item, action)
    }

    override fun setColors(value: CandidatePanelColors) {
        if (colors == value) return
        super.setColors(value)
        paintContent()
    }

    private fun paintContent() {
        val isLight = ColorUtils.calculateLuminance(colors.background) > 0.5
        val uiAccent = highContrastAccent()
        val onAccent = onHighContrastAccent()
        val softBg = accentSoftColor()
        val softInk = accentSoftInk()

        history.setTextColor(inkColor)
        val switchStates = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(-android.R.attr.state_checked),
        )
        history.thumbTintList = ColorStateList(switchStates, intArrayOf(onAccent, Color.WHITE))
        history.trackTintList = ColorStateList(
            switchStates,
            intArrayOf(uiAccent, ColorUtils.setAlphaComponent(colors.icon, 96)),
        )
        headerDivider.setBackgroundColor(ColorUtils.setAlphaComponent(inkColor, if (isLight) 24 else 32))

        pausedBanner.setBackgroundColor(softBg)
        pausedBannerText.setTextColor(softInk)
        pausedBannerCta.setTextColor(onAccent)
        pausedBannerCta.background = RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(inkColor, 32)),
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(uiAccent)
            },
            null,
        )

        ImageViewCompat.setImageTintList(emptyIcon, ColorStateList.valueOf(ColorUtils.setAlphaComponent(inkColor, 150)))
        empty.setTextColor(ColorUtils.setAlphaComponent(inkColor, 190))
        error.setTextColor(dangerText())
        adapter.notifyDataSetChanged()
    }

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        super.setKeyboardFont(snapshot)
        font = snapshot
        listOf(history, pausedBannerText, pausedBannerCta, empty, error).forEach {
            KeyboardFontApplicator.apply(it, snapshot)
        }
        dismissMenu()
        adapter.notifyDataSetChanged()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isViewInitialized) return
        if (visibility != VISIBLE) dismissMenu()
    }

    override fun onDetachedFromWindow() {
        dismissMenu()
        super.onDetachedFromWindow()
    }

    private enum class HeaderKind {
        PINNED,
        RECENT,
    }

    private sealed interface Row {
        data class Header(
            val kind: HeaderKind,
            @param:StringRes val resource: Int,
            val subtitle: String?,
        ) : Row

        data class Content(val item: ClipboardItem) : Row
    }

    private inner class Items : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows: List<Row> = emptyList()

        fun submitItems(newRows: List<Row>) {
            val oldRows = rows
            val updated = newRows.toList()
            if (oldRows === updated) return
            if (oldRows != updated) dismissMenu()
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = oldRows.size
                override fun getNewListSize(): Int = updated.size

                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                    val a = oldRows[oldItemPosition]
                    val b = updated[newItemPosition]
                    return when {
                        a is Row.Header && b is Row.Header -> a.kind == b.kind
                        a is Row.Content && b is Row.Content -> a.item.id() == b.item.id()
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

        override fun getItemCount(): Int = rows.size

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is Row.Header -> VIEW_TYPE_HEADER
            is Row.Content -> VIEW_TYPE_CONTENT
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return if (viewType == VIEW_TYPE_HEADER) {
                val container = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(4), dp(8), dp(4), dp(3))
                    layoutParams = StaggeredGridLayoutManager.LayoutParams(-1, -2).apply {
                        isFullSpan = true
                    }
                }
                val icon = ImageView(context)
                val title = TextView(context).apply {
                    textSize = 11.5f
                    typeface = Typeface.DEFAULT_BOLD
                    includeFontPadding = false
                }
                container.addView(icon, LinearLayout.LayoutParams(dp(14), dp(14)))
                container.addView(title, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(5) })
                HeaderHolder(container, icon, title)
            } else {
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    isFocusable = false
                    layoutParams = StaggeredGridLayoutManager.LayoutParams(-1, -2).apply {
                        setMargins(dp(3), dp(3), dp(3), dp(3))
                    }
                }
                val textBody = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                }
                val metaRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, 0, 0, dp(4))
                }
                val chip = TextView(context).apply {
                    textSize = 10f
                    typeface = Typeface.DEFAULT_BOLD
                    includeFontPadding = false
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                }
                val pinIcon = ImageView(context).apply {
                    setImageResource(SymR.drawable.ic_clipboard_pin_24)
                    contentDescription = null
                }
                val textMenuBtn = ImageView(context).apply {
                    setImageResource(SymR.drawable.ic_clipboard_more_horiz_24)
                    contentDescription = context.getString(SymR.string.symbol_clipboard_card_menu)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    isClickable = true
                    isFocusable = false
                }
                metaRow.addView(chip, LinearLayout.LayoutParams(-2, -2))
                metaRow.addView(pinIcon, LinearLayout.LayoutParams(dp(13), dp(13)).apply { marginStart = dp(4) })
                metaRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                metaRow.addView(textMenuBtn, LinearLayout.LayoutParams(dp(22), dp(22)))

                val text = TextView(context).apply {
                    textSize = 13.5f
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                    setLineSpacing(0f, 1.15f)
                }
                textBody.addView(metaRow, LinearLayout.LayoutParams(-1, -2))
                textBody.addView(text, LinearLayout.LayoutParams(-1, -2))

                val imageFrame = FrameLayout(context).apply {
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, dp(13).toFloat())
                        }
                    }
                    clipToOutline = true
                    visibility = GONE
                }
                val image = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                val imagePinBadge = ImageView(context).apply {
                    setImageResource(SymR.drawable.ic_clipboard_pin_24)
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    visibility = GONE
                }
                val imageTypeBadge = TextView(context).apply {
                    setText(SymR.string.symbol_clipboard_type_image)
                    textSize = 10f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    includeFontPadding = false
                    setPadding(dp(7), dp(2), dp(7), dp(2))
                }
                val imageMenuBtn = ImageView(context).apply {
                    setImageResource(SymR.drawable.ic_clipboard_more_horiz_24)
                    contentDescription = context.getString(SymR.string.symbol_clipboard_card_menu)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    isClickable = true
                    isFocusable = false
                }
                imageFrame.addView(image, FrameLayout.LayoutParams(-1, -1))
                imageFrame.addView(imagePinBadge, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP or Gravity.START).apply {
                    setMargins(dp(6), dp(6), 0, 0)
                })
                imageFrame.addView(imageMenuBtn, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP or Gravity.END).apply {
                    setMargins(0, dp(6), dp(6), 0)
                })
                imageFrame.addView(imageTypeBadge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                    setMargins(0, 0, dp(6), dp(6))
                })

                card.addView(textBody, LinearLayout.LayoutParams(-1, -2))
                card.addView(imageFrame, LinearLayout.LayoutParams(-1, dp(96)))
                ContentHolder(
                    card,
                    textBody,
                    chip,
                    pinIcon,
                    textMenuBtn,
                    text,
                    imageFrame,
                    image,
                    imagePinBadge,
                    imageTypeBadge,
                    imageMenuBtn,
                )
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val lp = holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams
            lp?.isFullSpan = holder is HeaderHolder

            when (val row = rows[position]) {
                is Row.Header -> (holder as HeaderHolder).bind(row)
                is Row.Content -> (holder as ContentHolder).bind(row.item)
            }
        }

        override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
            super.onViewAttachedToWindow(holder)
            (holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams)?.isFullSpan =
                holder is HeaderHolder
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            super.onViewRecycled(holder)
            if (holder is ContentHolder) holder.clearImage()
        }
    }

    private inner class HeaderHolder(
        container: LinearLayout,
        private val icon: ImageView,
        private val title: TextView,
    ) : RecyclerView.ViewHolder(container) {
        fun bind(row: Row.Header) {
            val isPinned = row.kind == HeaderKind.PINNED
            icon.setImageResource(
                if (isPinned) SymR.drawable.ic_clipboard_pin_24
                else SymR.drawable.ic_clipboard_clock_24
            )
            ImageViewCompat.setImageTintList(
                icon,
                ColorStateList.valueOf(if (isPinned) highContrastAccent() else ColorUtils.setAlphaComponent(inkColor, 165)),
            )
            // Keep strictly 1 TextView in the Pinned header row (contract in FloatingClipboardTest).
            title.text = if (!isPinned && !row.subtitle.isNullOrBlank()) {
                "${context.getString(row.resource)} · ${row.subtitle}"
            } else {
                context.getString(row.resource)
            }
            title.setTextColor(ColorUtils.setAlphaComponent(inkColor, 210))
            KeyboardFontApplicator.apply(title, font)
        }
    }

    private inner class ContentHolder(
        card: LinearLayout,
        private val textBody: LinearLayout,
        private val chip: TextView,
        private val pinIcon: ImageView,
        private val textMenuBtn: ImageView,
        private val text: TextView,
        private val imageFrame: FrameLayout,
        private val image: ImageView,
        private val imagePinBadge: ImageView,
        private val imageTypeBadge: TextView,
        private val imageMenuBtn: ImageView,
    ) : RecyclerView.ViewHolder(card) {
        fun bind(item: ClipboardItem) {
            val isPinned = item.pinned()
            val isLight = ColorUtils.calculateLuminance(colors.background) > 0.5
            val uiAccent = highContrastAccent()
            val onAccent = onHighContrastAccent()
            val cardBg = if (isPinned) {
                ColorUtils.blendARGB(colors.candidate, uiAccent, if (isLight) 0.10f else 0.22f)
            } else {
                colors.candidate
            }
            val borderColor = if (isPinned) {
                ColorUtils.blendARGB(uiAccent, colors.candidate, if (isLight) 0.55f else 0.35f)
            } else {
                ColorUtils.setAlphaComponent(inkColor, if (isLight) 24 else 32)
            }

            itemView.background = RippleDrawable(
                ColorStateList.valueOf(ColorUtils.setAlphaComponent(inkColor, 32)),
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(14).toFloat()
                    setColor(cardBg)
                    setStroke(dp(1), borderColor)
                },
                null,
            )
            itemView.setOnClickListener { dispatch(item, ClipboardItemAction.PASTE) }
            itemView.setOnLongClickListener {
                if (!busy && !editing) showMenu(it, item)
                true
            }
            val openMenu = View.OnClickListener {
                if (!busy && !editing) showMenu(itemView, item)
            }
            textMenuBtn.setOnClickListener(openMenu)
            imageMenuBtn.setOnClickListener(openMenu)

            val menuBgColor = ColorUtils.setAlphaComponent(if (isLight) Color.BLACK else Color.WHITE, 20)
            textMenuBtn.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(menuBgColor)
            }
            ImageViewCompat.setImageTintList(textMenuBtn, ColorStateList.valueOf(inkColor))

            when (item) {
                is ClipboardItem.Image -> {
                    textBody.visibility = GONE
                    imageFrame.visibility = VISIBLE
                    if (item.bitmap.isRecycled) {
                        image.setImageDrawable(null)
                    } else {
                        image.setImageBitmap(item.bitmap)
                    }
                    imagePinBadge.visibility = if (isPinned) VISIBLE else GONE
                    imagePinBadge.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(uiAccent)
                    }
                    ImageViewCompat.setImageTintList(imagePinBadge, ColorStateList.valueOf(onAccent))
                    imageTypeBadge.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(999).toFloat()
                        setColor(ColorUtils.setAlphaComponent(Color.parseColor("#0F172A"), 190))
                    }
                    KeyboardFontApplicator.apply(imageTypeBadge, font)
                    imageMenuBtn.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(ColorUtils.setAlphaComponent(Color.parseColor("#0F172A"), 175))
                    }
                    ImageViewCompat.setImageTintList(imageMenuBtn, ColorStateList.valueOf(Color.WHITE))
                    itemView.contentDescription = context.getString(R.string.floating_clipboard_image)
                }

                is ClipboardItem.Text -> {
                    clearImage()
                    imageFrame.visibility = GONE
                    textBody.visibility = VISIBLE
                    val type = ClipboardContentClassifier.classify(item)
                    if (type != ClipboardContentType.TEXT) {
                        chip.visibility = VISIBLE
                        chip.setText(type.labelRes())
                        chip.setTextColor(ColorUtils.setAlphaComponent(inkColor, 220))
                        chip.background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = dp(6).toFloat()
                            setColor(ColorUtils.setAlphaComponent(inkColor, if (isLight) 18 else 30))
                        }
                        KeyboardFontApplicator.apply(chip, font)
                    } else {
                        chip.visibility = GONE
                    }
                    pinIcon.visibility = if (isPinned) VISIBLE else GONE
                    (pinIcon.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                        val targetMargin = if (chip.visibility == VISIBLE) dp(4) else 0
                        if (lp.marginStart != targetMargin) {
                            lp.marginStart = targetMargin
                            pinIcon.layoutParams = lp
                        }
                    }
                    ImageViewCompat.setImageTintList(pinIcon, ColorStateList.valueOf(uiAccent))
                    text.text = item.text
                    text.setTextColor(inkColor)
                    KeyboardFontApplicator.apply(text, font)
                    itemView.contentDescription = item.text
                }

                ClipboardItem.Empty -> {
                    clearImage()
                    imageFrame.visibility = GONE
                    textBody.visibility = GONE
                    itemView.contentDescription = null
                }
            }
        }

        fun clearImage() {
            image.setImageDrawable(null)
        }
    }

    @StringRes
    private fun ClipboardContentType.labelRes(): Int = when (this) {
        ClipboardContentType.URL -> SymR.string.symbol_clipboard_type_url
        ClipboardContentType.EMAIL -> SymR.string.symbol_clipboard_type_email
        ClipboardContentType.PHONE -> SymR.string.symbol_clipboard_type_phone
        ClipboardContentType.COMMAND -> SymR.string.symbol_clipboard_type_command
        ClipboardContentType.IMAGE -> SymR.string.symbol_clipboard_type_image
        ClipboardContentType.TEXT -> SymR.string.symbol_clipboard_title
    }

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_CONTENT = 1
        private const val TWO_COLUMN_MIN_WIDTH_DP = 320
    }
}

internal fun ClipboardItem.pinned(): Boolean = when (this) {
    is ClipboardItem.Text -> isPinned
    is ClipboardItem.Image -> isPinned
    ClipboardItem.Empty -> false
}

internal fun ClipboardItem.id(): Long = when (this) {
    is ClipboardItem.Text -> id
    is ClipboardItem.Image -> id
    ClipboardItem.Empty -> 0
}

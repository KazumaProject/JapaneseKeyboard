package com.kazumaproject.symbol_keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnLayout
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textview.MaterialTextView
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.KeyFaceDrawable
import com.kazumaproject.core.ui.font.KeyboardFontAware
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.core.data.clicked_symbol.SymbolMode
import com.kazumaproject.core.data.clipboard.ClipboardItem
import com.kazumaproject.data.clicked_symbol.ClickedSymbol
import com.kazumaproject.data.emoji.Emoji
import com.kazumaproject.data.emoji.EmojiCategory
import com.kazumaproject.data.emoticon.Emoticon
import com.kazumaproject.data.emoticon.EmoticonCategory
import com.kazumaproject.data.symbol.Symbol
import com.kazumaproject.data.symbol.SymbolCategory
import com.kazumaproject.domain.EmojiSkinToneSupport
import com.kazumaproject.listeners.ClipboardHistoryToggleListener
import com.kazumaproject.listeners.ClipboardItemAction
import com.kazumaproject.listeners.ClipboardItemLongClickListener
import com.kazumaproject.listeners.DeleteButtonSymbolViewClickListener
import com.kazumaproject.listeners.DeleteButtonSymbolViewLongClickListener
import com.kazumaproject.listeners.ImageItemClickListener
import com.kazumaproject.listeners.ReturnToTenKeyButtonClickListener
import com.kazumaproject.listeners.SymbolRecyclerViewItemClickListener
import com.kazumaproject.listeners.SymbolRecyclerViewItemLongClickListener
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@SuppressLint("ClickableViewAccessibility")
class CustomSymbolKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ConstraintLayout(context, attrs, defStyleAttr), KeyboardFontAware {

    private val categoryTab: TabLayout
    private val modeTab: TabLayout
    private val recycler: RecyclerView
    private val symbolAdapter = SymbolAdapter()
    private val clipboardAdapter = ClipboardAdapter()
    private val gridLM = GridLayoutManager(context, 3, RecyclerView.HORIZONTAL, false)
    private val clipboardLayoutManager = StaggeredGridLayoutManager(
        2,
        StaggeredGridLayoutManager.VERTICAL,
    ).apply {
        gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS
    }

    // Clipboard header & empty state views
    private val clipboardHeaderContainer: View
    private val clipboardHeaderDivider: View
    private val clipboardHeaderNormal: View
    private val clipboardHeaderEdit: View
    private val clipboardHeaderIcon: ImageView
    private val clipboardHeaderTitle: MaterialTextView
    private val clipboardHeaderCount: MaterialTextView
    private val clipboardAddButton: ImageView
    private val clipboardEditButton: ImageView
    private val clipboardHistorySwitch: SwitchMaterial
    private val clipboardEditCloseButton: ImageView
    private val clipboardEditCountText: MaterialTextView
    private val clipboardEditSelectAllButton: MaterialTextView
    private val clipboardEditPinButton: ImageView
    private val clipboardEditDeleteButton: ImageView
    private val clipboardEmptyStateContainer: View
    private val clipboardEmptyIcon: ImageView
    private val clipboardEmptyTitle: MaterialTextView
    private val clipboardEmptyMessage: MaterialTextView
    private val clipboardEmptyCtaButton: MaterialTextView
    private val clipboardPausedBanner: View
    private val clipboardPausedBannerText: MaterialTextView
    private val clipboardPausedBannerCta: MaterialTextView
    private val clipboardUndoBar: View
    private val clipboardUndoMessage: MaterialTextView
    private val clipboardUndoActionButton: MaterialTextView

    // View References for functional keys
    private val returnButton: ShapeableImageView
    private val deleteButton: ShapeableImageView

    // Theme Colors (Default values)
    private var themeBackgroundColor: Int = Color.WHITE
    private var themeIconColor: Int = Color.GRAY
    private var themeSelectedIconColor: Int = Color.BLUE
    private var themeKeyBackgroundColor: Int = Color.LTGRAY
    private var keyAlpha = 255
    private var isLiquidGlassEnabled = false
    private var clipboardColors: ClipboardUiColors = ClipboardUiColors.defaultLight()

    // Flag to check if custom theme is applied
    private var isCustomThemeApplied = false

    private var emojiMap: Map<EmojiCategory, List<Emoji>> = emptyMap()
    private var emoticonMap: Map<EmoticonCategory, List<String>> = emptyMap()
    private var symbolMap: Map<SymbolCategory, List<String>> = emptyMap()

    private var historyEmojiList: MutableList<String> = mutableListOf()
    private var historyEmoticonList: MutableList<String> = mutableListOf()
    private var historySymbolList: MutableList<String> = mutableListOf()

    private var symbolsHistory: List<ClickedSymbol> = emptyList()
    private var clipBoardItems: List<ClipboardItem> = emptyList()
    private var currentMode: SymbolMode = SymbolMode.EMOJI
    private var keyboardFontSnapshot = KeyboardFontApplicator.processSnapshot

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        KeyboardFontApplicator.track(this)
        keyboardFontSnapshot = snapshot
        KeyboardFontApplicator.applyToTextViews(modeTab, snapshot) { true }
        KeyboardFontApplicator.applyToTextViews(categoryTab, snapshot) { true }
        KeyboardFontApplicator.applyToTextViews(clipboardHeaderContainer, snapshot) { true }
        KeyboardFontApplicator.applyToTextViews(clipboardPausedBanner, snapshot) { true }
        KeyboardFontApplicator.applyToTextViews(clipboardEmptyStateContainer, snapshot) { true }
        KeyboardFontApplicator.applyToTextViews(clipboardUndoBar, snapshot) { true }
        symbolAdapter.setKeyboardFont(snapshot, currentMode != SymbolMode.EMOJI)
        clipboardAdapter.setKeyboardFont(snapshot)
        KeyboardFontGlyphDrawable.setImageResource(
            returnButton,
            com.kazumaproject.core.R.drawable.language_japanese_kana_24px,
            snapshot,
        )
        updateEmojiCategoryTabIcons(snapshot)
    }

    private var pagingJob: Job? = null
    private var lifecycleOwner: LifecycleOwner? = null
    private var skinTonePopup: PopupWindow? = null
    private var defaultEmojiSkinTone: String = EmojiSkinToneSupport.DEFAULT_SKIN_TONE

    private var returnListener: ReturnToTenKeyButtonClickListener? = null
    private var deleteClickListener: DeleteButtonSymbolViewClickListener? = null
    private var deleteLongListener: DeleteButtonSymbolViewLongClickListener? = null
    private var itemClickListener: SymbolRecyclerViewItemClickListener? = null
    private var itemLongClickListener: SymbolRecyclerViewItemLongClickListener? = null
    private var imageItemClickListener: ImageItemClickListener? = null
    private var clipboardItemClickListener: ((ClipboardItem) -> Unit)? = null
    private var clipboardItemLongClickListener: ClipboardItemLongClickListener? = null
    private var clipboardBatchActionListener: ((List<ClipboardItem>, ClipboardItemAction) -> Unit)? = null
    private var clipboardAddClickListener: (() -> Unit)? = null
    private var clipboardUndoDeleteListener: (() -> Unit)? = null
    private var clipboardUndoDismissedListener: (() -> Unit)? = null
    private var clipboardHistoryToggleListener: ClipboardHistoryToggleListener? = null
    private var defaultEmojiSkinToneChangeListener: ((String) -> Unit)? = null
    private var modeSelectedListener: ((SymbolMode) -> Unit)? = null
    private var isClipboardHistoryEnabled: Boolean = false
    private var isUpdatingClipboardSwitch: Boolean = false
    private var isClipboardEditMode: Boolean = false
    private val selectedClipboardIds = LinkedHashSet<Long>()
    private var clipboardUnpinnedRetentionHours: Int? = null
    private var showClipboardTypeChips: Boolean = true
    private var onDeleteFingerUpListener: (() -> Unit)? = null
    private val deleteLongPressHandler = Handler(Looper.getMainLooper())
    private var deleteLongPressRunnable: Runnable? = null
    private val clipboardUndoHandler = Handler(Looper.getMainLooper())
    private var clipboardUndoHideRunnable: Runnable? = null
    private var isViewInitialized = false
    private val clipboardPopupScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState != RecyclerView.SCROLL_STATE_IDLE) {
                clipboardAdapter.dismissActivePopupMenu()
            }
        }
    }

    init {
        inflate(context, R.layout.symbol_keyboard_main_layout, this)

        categoryTab = findViewById(R.id.category_tab_layout)
        modeTab = findViewById(R.id.mode_tab_layout)
        recycler = findViewById(R.id.symbol_candidate_recycler_view)
        returnButton = findViewById(R.id.return_jp_keyboard_button)
        deleteButton = findViewById(R.id.symbol_keyboard_delete_key)
        clipboardHeaderContainer = findViewById(R.id.clipboard_header_container)
        clipboardHeaderDivider = findViewById(R.id.clipboard_header_divider)
        clipboardHeaderNormal = findViewById(R.id.clipboard_header_normal)
        clipboardHeaderEdit = findViewById(R.id.clipboard_header_edit)
        clipboardHeaderIcon = findViewById(R.id.clipboard_header_icon)
        clipboardHeaderTitle = findViewById(R.id.clipboard_header_title)
        clipboardHeaderCount = findViewById(R.id.clipboard_header_count)
        clipboardAddButton = findViewById(R.id.clipboard_add_button)
        clipboardEditButton = findViewById(R.id.clipboard_edit_button)
        clipboardHistorySwitch = findViewById(R.id.clipboard_tab_switch)
        clipboardEditCloseButton = findViewById(R.id.clipboard_edit_close_button)
        clipboardEditCountText = findViewById(R.id.clipboard_edit_count_text)
        clipboardEditSelectAllButton = findViewById(R.id.clipboard_edit_select_all_button)
        clipboardEditPinButton = findViewById(R.id.clipboard_edit_pin_button)
        clipboardEditDeleteButton = findViewById(R.id.clipboard_edit_delete_button)
        clipboardEmptyStateContainer = findViewById(R.id.clipboard_empty_state_container)
        clipboardEmptyIcon = findViewById(R.id.clipboard_empty_icon)
        clipboardEmptyTitle = findViewById(R.id.clipboard_empty_title)
        clipboardEmptyMessage = findViewById(R.id.clipboard_empty_message)
        clipboardEmptyCtaButton = findViewById(R.id.clipboard_empty_cta_button)
        clipboardPausedBanner = findViewById(R.id.clipboard_paused_banner)
        clipboardPausedBannerText = findViewById(R.id.clipboard_paused_banner_text)
        clipboardPausedBannerCta = findViewById(R.id.clipboard_paused_banner_cta)
        clipboardUndoBar = findViewById(R.id.clipboard_undo_bar)
        clipboardUndoMessage = findViewById(R.id.clipboard_undo_message)
        clipboardUndoActionButton = findViewById(R.id.clipboard_undo_action_button)
        KeyboardFontGlyphDrawable.setImageResource(
            returnButton,
            com.kazumaproject.core.R.drawable.language_japanese_kana_24px,
            keyboardFontSnapshot,
        )

        // Initialize default colors
        themeIconColor =
            ContextCompat.getColor(context, com.kazumaproject.core.R.color.keyboard_icon_color)
        themeSelectedIconColor =
            ContextCompat.getColor(context, com.kazumaproject.core.R.color.enter_key_bg)
        themeKeyBackgroundColor =
            ContextCompat.getColor(context, com.kazumaproject.core.R.color.keyboard_bg)

        recycler.apply {
            layoutManager = gridLM
            adapter = symbolAdapter
            itemAnimator = null
            addOnScrollListener(clipboardPopupScrollListener)
        }

        symbolAdapter.setOnItemClickListener { str ->
            itemClickListener?.onClick(ClickedSymbol(mode = currentMode, symbol = str))
        }

        clipboardAdapter.setShowTypeChips(showClipboardTypeChips)

        clipboardAdapter.setOnItemClickListener { item ->
            clipboardItemClickListener?.invoke(item)
        }

        clipboardAdapter.setOnItemActionListener { item, action ->
            clipboardItemLongClickListener?.onAction(item, action)
        }

        clipboardAdapter.setOnSelectionToggleListener { item ->
            toggleClipboardSelection(item)
        }

        clipboardAdapter.setOnEnterSelectionModeListener { item ->
            enterClipboardEditMode(initialItem = item)
        }

        clipboardHistorySwitch.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingClipboardSwitch) return@setOnCheckedChangeListener
            isClipboardHistoryEnabled = isChecked
            clipboardHistoryToggleListener?.onToggled(isChecked)
            if (currentMode == SymbolMode.CLIPBOARD) {
                renderClipboardState(resetScroll = false)
            }
        }

        clipboardAddButton.setOnClickListener {
            clipboardAdapter.dismissActivePopupMenu()
            clipboardAddClickListener?.invoke()
        }

        clipboardUndoActionButton.setOnClickListener {
            hideClipboardUndoBar(notifyDismissed = false)
            clipboardUndoDeleteListener?.invoke()
        }

        clipboardEditButton.setOnClickListener {
            if (visibleClipboardItems().isNotEmpty()) {
                enterClipboardEditMode(initialItem = null)
            }
        }

        clipboardEditCloseButton.setOnClickListener {
            exitClipboardEditMode()
        }

        clipboardEditSelectAllButton.setOnClickListener {
            val visible = visibleClipboardItems()
            if (visible.isEmpty()) return@setOnClickListener
            val visibleIds = visible.map { ClipboardAdapter.clipboardItemId(it) }.toSet()
            if (selectedClipboardIds.size == visibleIds.size && selectedClipboardIds.containsAll(visibleIds)) {
                selectedClipboardIds.clear()
            } else {
                selectedClipboardIds.clear()
                selectedClipboardIds.addAll(visibleIds)
            }
            renderClipboardState(resetScroll = false)
        }

        clipboardEditPinButton.setOnClickListener {
            val selectedItems = selectedClipboardItems()
            if (selectedItems.isEmpty()) return@setOnClickListener
            val action = if (selectedItems.all { it.isPinned() }) {
                ClipboardItemAction.UNPIN
            } else {
                ClipboardItemAction.PIN
            }
            dispatchClipboardBatchAction(selectedItems, action)
            exitClipboardEditMode()
        }

        clipboardEditDeleteButton.setOnClickListener {
            val selectedItems = selectedClipboardItems()
            if (selectedItems.isEmpty()) return@setOnClickListener
            dispatchClipboardBatchAction(selectedItems, ClipboardItemAction.DELETE)
            exitClipboardEditMode()
        }

        clipboardEmptyCtaButton.setOnClickListener {
            setClipboardHistoryEnabled(true)
            clipboardHistoryToggleListener?.onToggled(true)
        }

        clipboardPausedBannerCta.setOnClickListener {
            setClipboardHistoryEnabled(true)
            clipboardHistoryToggleListener?.onToggled(true)
        }

        applyClipboardTheme()

        symbolAdapter.setOnItemLongClickListener { str, pos, anchor ->
            if (
                currentMode == SymbolMode.EMOJI &&
                !isHistoryCategorySelected() &&
                EmojiSkinToneSupport.hasSkinToneVariants(str)
            ) {
                showSkinTonePopup(str, anchor)
                return@setOnItemLongClickListener
            }

            val historyList = when (currentMode) {
                SymbolMode.EMOJI -> historyEmojiList
                SymbolMode.EMOTICON -> historyEmoticonList
                SymbolMode.SYMBOL -> historySymbolList
                else -> emptyList()
            }
            if (historyList.isNotEmpty()
                && categoryTab.selectedTabPosition == 0
                && pos in historyList.indices
            ) {
                itemLongClickListener?.onLongClick(
                    ClickedSymbol(mode = currentMode, symbol = str),
                    position = pos
                )
                when (currentMode) {
                    SymbolMode.EMOJI -> historyEmojiList =
                        historyEmojiList.toMutableList().apply { removeAt(pos) }

                    SymbolMode.EMOTICON -> historyEmoticonList =
                        historyEmoticonList.toMutableList().apply { removeAt(pos) }

                    SymbolMode.SYMBOL -> historySymbolList =
                        historySymbolList.toMutableList().apply { removeAt(pos) }

                    else -> {}
                }
                updateSymbolsForCategory(0)
            }
        }

        returnButton.setOnClickListener {
            skinTonePopup?.dismiss()
            skinTonePopup = null
            clipboardAdapter.dismissActivePopupMenu()
            returnListener?.onClick()
        }

        deleteButton.apply {
            var isLongPressed = false

            val longPressRunnable = Runnable {
                isLongPressed = true
                deleteLongListener?.onLongClickListener()
            }
            deleteLongPressRunnable = longPressRunnable

            setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        isLongPressed = false
                        deleteLongPressHandler.removeCallbacks(longPressRunnable)
                        deleteLongPressHandler.postDelayed(
                            longPressRunnable,
                            ViewConfiguration.getLongPressTimeout().toLong()
                        )
                        true
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        deleteLongPressHandler.removeCallbacks(longPressRunnable)
                        if (isLongPressed) {
                            onDeleteFingerUpListener?.invoke()
                        } else {
                            deleteClickListener?.onClick()
                        }
                        true
                    }

                    else -> false
                }
            }
            setOnClickListener(null)
        }

        modeTab.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                currentMode = SymbolMode.entries[tab?.position ?: 0]
                symbolAdapter.setKeyboardFont(keyboardFontSnapshot, currentMode != SymbolMode.EMOJI)
                buildCategoryTabs()
                if (categoryTab.tabCount > 0) {
                    categoryTab.getTabAt(0)?.select()
                }
                updateSymbolsForCategory(0)
                modeSelectedListener?.invoke(currentMode)
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        categoryTab.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                updateSymbolsForCategory(tab?.position ?: 0)
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })
        isViewInitialized = true
    }

    /**
     * 動的にテーマカラーを適用するメソッド
     */
    // Capture the existing XML appearance before the first override, including tab geometry.
    // Do NOT retain a strong reference to `view` here so WeakHashMap entries for recycled TabViews
    // are reclaimed automatically.
    private class OriginalAppearance(view: View) {
        val background = view.background
        val tint = view.backgroundTintList
        val padding = intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
        val margins = (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            intArrayOf(it.leftMargin, it.topMargin, it.rightMargin, it.bottomMargin)
        }
        val clipChildren = (view as? ViewGroup)?.clipChildren
        val clipPadding = (view as? ViewGroup)?.clipToPadding
        val iconTint = (view as? TabLayout)?.tabIconTint
        val textColors = (view as? TabLayout)?.tabTextColors
        val ripple = (view as? TabLayout)?.tabRippleColor
        val imageTint = (view as? android.widget.ImageView)?.imageTintList
        fun restore(view: View) {
            view.background = background
            view.backgroundTintList = tint
            view.setPadding(padding[0], padding[1], padding[2], padding[3])
            margins?.let { m -> (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
                it.setMargins(m[0],m[1],m[2],m[3]); view.layoutParams = it
            } }
            (view as? ViewGroup)?.let { it.clipChildren = clipChildren!!; it.clipToPadding = clipPadding!! }
            (view as? TabLayout)?.let { it.tabIconTint = iconTint; it.tabTextColors = textColors; it.tabRippleColor = ripple }
            (view as? android.widget.ImageView)?.let { it.clearColorFilter(); it.imageTintList = imageTint }
        }
    }
    private val originalAppearance = java.util.WeakHashMap<View, OriginalAppearance>()
    private var themeRevision = 0
    private fun rememberAppearance(view: View) {
        originalAppearance.getOrPut(view) { OriginalAppearance(view) }
    }

    fun restoreDefaultKeyboardTheme() {
        if (!isCustomThemeApplied) return
        themeRevision++
        skinTonePopup?.dismiss()
        keyboardSkinId = KeyboardSkinId.DEFAULT
        isCustomThemeApplied = false
        isLiquidGlassEnabled = false
        keyAlpha = 255
        originalAppearance.entries.toList().forEach { entry ->
            val view = entry.key ?: return@forEach
            entry.value?.restore(view)
        }
        originalAppearance.clear()
        themeBackgroundColor = Color.WHITE
        themeIconColor = ContextCompat.getColor(context, com.kazumaproject.core.R.color.keyboard_icon_color)
        themeSelectedIconColor = ContextCompat.getColor(context, com.kazumaproject.core.R.color.enter_key_bg)
        themeKeyBackgroundColor = ContextCompat.getColor(context, com.kazumaproject.core.R.color.keyboard_bg)
        symbolAdapter.setThemeColors(null, null)
        applyClipboardTheme()
        // Rebuild selection colors using the same path as a fresh Default view.
        val mode = currentMode
        buildModeTabs()
        modeTab.getTabAt(mode.ordinal)?.select()
        buildCategoryTabs()
    }

    private var keyboardSkinId = KeyboardSkinId.DEFAULT

    fun setKeyboardTheme(
        @ColorInt backgroundColor: Int,
        @ColorInt iconColor: Int,
        @ColorInt selectedIconColor: Int,
        @ColorInt keyBackgroundColor: Int,
        liquidGlassEnable: Boolean,
        skinId: KeyboardSkinId = KeyboardSkinId.DEFAULT,
        keyAlpha: Int = 255,
    ) {
        themeRevision++
        skinTonePopup?.dismiss()
        listOf(this, categoryTab, modeTab, returnButton, deleteButton).forEach(::rememberAppearance)
        listOf(categoryTab, modeTab).forEach { it.getChildAt(0)?.let(::rememberAppearance) }
        keyboardSkinId = skinId
        this.themeBackgroundColor = backgroundColor
        this.themeIconColor = iconColor
        this.themeSelectedIconColor = selectedIconColor
        this.themeKeyBackgroundColor = keyBackgroundColor
        this.isCustomThemeApplied = true
        this.isLiquidGlassEnabled = liquidGlassEnable
        this.keyAlpha = if (liquidGlassEnable) keyAlpha.coerceIn(0, 255) else 255

        // 1. 全体の背景色
        if (liquidGlassEnable) {
            this.setBackgroundColor(ColorUtils.setAlphaComponent(backgroundColor, 0))
        } else {
            this.setBackgroundColor(backgroundColor)
        }

        // 2. ColorStateList の作成
        val states = arrayOf(
            intArrayOf(android.R.attr.state_selected),
            intArrayOf(-android.R.attr.state_selected)
        )
        val colors = intArrayOf(
            selectedIconColor,
            iconColor
        )
        val tabColorStateList = ColorStateList(states, colors)
        val bgTintList = ColorStateList.valueOf(if (liquidGlassEnable) Color.TRANSPARENT else backgroundColor)

        // 3. Category Tab の全体設定
        categoryTab.backgroundTintList = bgTintList

        categoryTab.tabIconTint = tabColorStateList
        categoryTab.setTabTextColors(iconColor, selectedIconColor)
        categoryTab.setSelectedTabIndicatorColor(Color.TRANSPARENT)
        categoryTab.tabRippleColor = null // リップル削除

        // ★重要: ニューモーフィズムの影が切れないようにクリッピングを無効化
        disableClipping(categoryTab)

        // ★重要: タブの生成完了を待ってから背景を適用 (postを使用)
        postTabTheme(categoryTab)

        // 4. Mode Tab (Bottom Bar) の全体設定
        modeTab.backgroundTintList = bgTintList
        modeTab.tabIconTint = tabColorStateList
        modeTab.setSelectedTabIndicatorColor(Color.TRANSPARENT)
        modeTab.tabRippleColor = null

        // ★重要: クリッピング無効化と遅延適用
        disableClipping(modeTab)
        postTabTheme(modeTab)

        // 5. 機能キー (Return/Delete) のニューモーフィズム設定
        val keyRadius = dpToPx(25).toFloat()
        returnButton.background = getTabNeumorphDrawable(keyBackgroundColor, keyRadius)
        deleteButton.background = getTabNeumorphDrawable(keyBackgroundColor, keyRadius)

        val p = dpToPx(8)
        returnButton.setPadding(p, p, p, p)
        deleteButton.setPadding(p, p, p, p)

        returnButton.setColorFilter(iconColor, PorterDuff.Mode.SRC_IN)
        deleteButton.setColorFilter(iconColor, PorterDuff.Mode.SRC_IN)

        applyClipboardTheme()

        symbolAdapter.setThemeColors(
            textColor = iconColor,
            highlightColor = selectedIconColor
        )
    }

    /**
     * TabLayoutとその内部のSlidingTabStripのクリッピングを無効にする
     * これにより、領域外の「影」が描画されるようになります
     */
    private fun disableClipping(tabLayout: TabLayout) {
        tabLayout.clipChildren = false
        tabLayout.clipToPadding = false
        val slidingTabStrip = tabLayout.getChildAt(0) as? ViewGroup
        slidingTabStrip?.clipChildren = false
        slidingTabStrip?.clipToPadding = false
    }

    /**
     * TabLayout内のすべてのタブViewに対して、ニューモーフィズム背景とマージンを適用する
     */
    private fun postTabTheme(tabLayout: TabLayout) {
        val revision = themeRevision
        tabLayout.post {
            if (isCustomThemeApplied && revision == themeRevision) applyThemeToTabs(tabLayout, themeBackgroundColor)
        }
    }

    private fun applyThemeToTabs(tabLayout: TabLayout, @ColorInt baseColor: Int) {
        val slidingTabStrip = tabLayout.getChildAt(0) as? ViewGroup ?: return

        for (i in 0 until slidingTabStrip.childCount) {
            val tabView = slidingTabStrip.getChildAt(i)
            rememberAppearance(tabView)

            // マージンを設定 (影のスペースを確保するため 4dp 程度確保)
            val params = tabView.layoutParams as? ViewGroup.MarginLayoutParams
            if (params != null) {
                val m = dpToPx(6) // 影(4dp) + 余白(2dp) で余裕を持たせる
                params.setMargins(m, m, m, m)
                tabView.layoutParams = params
            }

            // 背景を設定
            val radius = dpToPx(8).toFloat()
            tabView.background = getTabNeumorphDrawable(baseColor, radius)

            // パディング調整 (Drawable内のpaddingとは別に、Viewのコンテンツ位置調整)
            // TenKeyのロジックではDrawable自体がpaddingを持つため、View自体のpaddingは少なめでOK
            val p = dpToPx(4)
            tabView.setPadding(p, p, p, p)

            // 再描画要求
            tabView.invalidate()
        }
        tabLayout.requestLayout()
    }

    /**
     * TenKeyの getDynamicNeumorphDrawable と同等の実装
     */
    private fun getTabNeumorphDrawable(@ColorInt baseColor: Int, radius: Float): Drawable {
        KeyboardSkinRegistry.find(keyboardSkinId)?.let {
            return it.keyDrawable(resources, role = com.kazumaproject.core.ui.skin.SkinKeyRole.MODIFIER)
        }
        // 1. 色の計算 (TenKeyと同じ係数を使用)
        // ハイライト色: 明るくする (1.2f)
        val highlightColor = manipulateColor(baseColor, 1.2f)
        // シャドウ色: 暗くする (0.8f)
        val shadowColor = manipulateColor(baseColor, 0.8f)
        // 押下時の色: ベースより少し暗く (0.95f)
        val pressedColor = manipulateColor(baseColor, 0.95f)

        // 2. オフセット量とパディング (TenKeyの設定に合わせる)
        val density = resources.displayMetrics.density
        val offset = (4 * density).toInt() // 影のずれ幅
        val padding = (2 * density).toInt() // メイン面の縮小幅

        // --- A. 通常状態 (Idle) の作成 ---

        // レイヤー0: 暗い影 (右下に配置)
        val shadowDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(shadowColor)
        }

        // レイヤー1: 明るいハイライト (左上に配置)
        val highlightDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(highlightColor)
        }

        // レイヤー2: メインの面
        val surfaceDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(baseColor)
        }

        // LayerDrawableで重ねる (下から順に描画)
        val idleLayer = LayerDrawable(arrayOf(shadowDrawable, highlightDrawable, surfaceDrawable))

        // インセット設定 (TenKeyと一致させる)
        // 影: 左と上を空けて、右下に表示
        idleLayer.setLayerInset(0, offset, offset, 0, 0)
        // ハイライト: 右と下を空けて、左上に表示
        idleLayer.setLayerInset(1, 0, 0, offset, offset)
        // メイン面: 全体にpaddingを入れて中央に配置
        idleLayer.setLayerInset(2, padding, padding, padding, padding)


        // --- B. 押下・選択状態 (Pressed / Selected) の作成 ---

        val pressedDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(pressedColor)
        }

        // サイズが変わらないようにLayerDrawableにして同じInsetを与える
        val pressedLayer = LayerDrawable(arrayOf(pressedDrawable))
        pressedLayer.setLayerInset(0, padding, padding, padding, padding)


        // --- C. StateListDrawable (Selector) にまとめる ---
        val stateListDrawable = StateListDrawable()

        // 選択中 (TabLayout用)
        stateListDrawable.addState(
            intArrayOf(android.R.attr.state_selected),
            pressedLayer
        )
        // 押下中 (ボタン用)
        stateListDrawable.addState(
            intArrayOf(android.R.attr.state_pressed),
            pressedLayer
        )
        // 通常時
        stateListDrawable.addState(
            intArrayOf(),
            KeyFaceDrawable(idleLayer)
        )

        return stateListDrawable.apply { alpha = keyAlpha }
    }

    fun setOnDeleteButtonFingerUpListener(listener: () -> Unit) {
        onDeleteFingerUpListener = listener
    }

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            private val SWIPE_DISTANCE_THRESHOLD = 30f
            private val SWIPE_VELOCITY_THRESHOLD = 100

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y

                if (kotlin.math.abs(dx) > SWIPE_DISTANCE_THRESHOLD
                    && kotlin.math.abs(vx) > SWIPE_VELOCITY_THRESHOLD
                    && kotlin.math.abs(dx) > kotlin.math.abs(dy)
                ) {
                    if (dx > 0) selectPreviousCategory()
                    else selectNextCategory()
                    return true
                }
                return false
            }
        }
    )

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (currentMode != SymbolMode.CLIPBOARD) {
            val loc = IntArray(2).also { recycler.getLocationOnScreen(it) }
            val y = ev.rawY
            if (y >= loc[1] && y <= loc[1] + recycler.height) {
                gestureDetector.onTouchEvent(ev)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    fun setLifecycleOwner(owner: LifecycleOwner) {
        lifecycleOwner = owner
    }

    fun setOnReturnToTenKeyButtonClickListener(l: ReturnToTenKeyButtonClickListener) {
        returnListener = l
    }

    fun setOnDeleteButtonSymbolViewClickListener(l: DeleteButtonSymbolViewClickListener) {
        deleteClickListener = l
    }

    fun setOnDeleteButtonSymbolViewLongClickListener(l: DeleteButtonSymbolViewLongClickListener) {
        deleteLongListener = l
    }

    fun setOnSymbolRecyclerViewItemClickListener(l: SymbolRecyclerViewItemClickListener) {
        itemClickListener = l
    }

    fun setOnSymbolRecyclerViewItemLongClickListener(l: SymbolRecyclerViewItemLongClickListener) {
        itemLongClickListener = l
    }

    fun setOnImageItemClickListener(l: ImageItemClickListener) {
        imageItemClickListener = l
    }

    fun setOnClipboardItemClickListener(l: (ClipboardItem) -> Unit) {
        clipboardItemClickListener = l
    }

    fun setOnClipboardItemLongClickListener(l: ClipboardItemLongClickListener) {
        clipboardItemLongClickListener = l
    }

    fun setOnClipboardBatchActionListener(listener: ((List<ClipboardItem>, ClipboardItemAction) -> Unit)?) {
        clipboardBatchActionListener = listener
    }

    fun setOnClipboardAddClickListener(listener: (() -> Unit)?) {
        clipboardAddClickListener = listener
    }

    fun setOnClipboardEditItemListener(listener: ((ClipboardItem.Text) -> Unit)?) {
        clipboardAdapter.setOnEditItemListener(listener)
    }

    fun setOnClipboardUndoDeleteListener(listener: (() -> Unit)?) {
        clipboardUndoDeleteListener = listener
    }

    fun setOnClipboardUndoDismissedListener(listener: (() -> Unit)?) {
        clipboardUndoDismissedListener = listener
    }

    fun showClipboardUndoBar(deletedCount: Int, durationMs: Long = UNDO_BAR_TIMEOUT_MS) {
        if (deletedCount <= 0 || currentMode != SymbolMode.CLIPBOARD) return
        clipboardUndoHideRunnable?.let(clipboardUndoHandler::removeCallbacks)
        clipboardUndoMessage.text = if (deletedCount == 1) {
            resources.getString(R.string.symbol_clipboard_deleted_single)
        } else {
            resources.getString(R.string.symbol_clipboard_deleted_multiple, deletedCount)
        }
        clipboardUndoBar.visibility = View.VISIBLE
        val runnable = Runnable {
            hideClipboardUndoBar(notifyDismissed = true)
        }
        clipboardUndoHideRunnable = runnable
        clipboardUndoHandler.postDelayed(runnable, durationMs)
    }

    fun hideClipboardUndoBar(notifyDismissed: Boolean = false) {
        clipboardUndoHideRunnable?.let(clipboardUndoHandler::removeCallbacks)
        clipboardUndoHideRunnable = null
        val wasVisible = clipboardUndoBar.visibility == View.VISIBLE
        clipboardUndoBar.visibility = View.GONE
        if (notifyDismissed && wasVisible) {
            clipboardUndoDismissedListener?.invoke()
        }
    }

    fun setClipboardUnpinnedRetentionHours(hours: Int?) {
        val normalized = hours?.coerceIn(1, 72)
        if (clipboardUnpinnedRetentionHours == normalized) return
        clipboardUnpinnedRetentionHours = normalized
        if (currentMode == SymbolMode.CLIPBOARD) {
            renderClipboardState(resetScroll = false)
        }
    }

    fun setShowClipboardTypeChips(enabled: Boolean) {
        if (showClipboardTypeChips == enabled) return
        showClipboardTypeChips = enabled
        clipboardAdapter.setShowTypeChips(enabled)
    }

    fun dismissClipboardPopupMenu() {
        clipboardAdapter.dismissActivePopupMenu()
    }

    fun exitClipboardEditMode() {
        exitClipboardEditMode(render = true)
    }

    private fun exitClipboardEditMode(render: Boolean) {
        if (!isClipboardEditMode && selectedClipboardIds.isEmpty()) return
        isClipboardEditMode = false
        selectedClipboardIds.clear()
        if (render && currentMode == SymbolMode.CLIPBOARD) {
            renderClipboardState(resetScroll = false)
        } else {
            clipboardAdapter.setSelectionState(false, emptySet())
        }
    }

    fun updateClipboardItems(newItems: List<ClipboardItem>) {
        val visible = newItems.filter { it !== ClipboardItem.Empty }
        this.clipBoardItems = visible
        val validIds = visible.map { ClipboardAdapter.clipboardItemId(it) }.toSet()
        selectedClipboardIds.retainAll(validIds)
        if (isClipboardEditMode && visible.isEmpty()) {
            isClipboardEditMode = false
            selectedClipboardIds.clear()
        }
        if (currentMode == SymbolMode.CLIPBOARD) {
            renderClipboardState(resetScroll = false)
        }
    }

    fun setClipboardHistoryEnabled(isEnabled: Boolean) {
        this.isClipboardHistoryEnabled = isEnabled
        isUpdatingClipboardSwitch = true
        try {
            clipboardHistorySwitch.isChecked = isEnabled
        } finally {
            isUpdatingClipboardSwitch = false
        }
        if (currentMode == SymbolMode.CLIPBOARD) {
            renderClipboardState(resetScroll = false)
        }
    }

    fun setOnClipboardHistoryToggleListener(l: ClipboardHistoryToggleListener) {
        this.clipboardHistoryToggleListener = l
    }

    fun setOnDefaultEmojiSkinToneChangeListener(l: (String) -> Unit) {
        defaultEmojiSkinToneChangeListener = l
    }

    fun setOnModeSelectedListener(listener: ((SymbolMode) -> Unit)?) {
        modeSelectedListener = listener
    }

    fun isClipboardModeActive(): Boolean = currentMode == SymbolMode.CLIPBOARD

    fun setDefaultEmojiSkinTone(skinTone: String) {
        defaultEmojiSkinTone =
            if (EmojiSkinToneSupport.isSupportedSkinToneValue(skinTone)) {
                skinTone
            } else {
                EmojiSkinToneSupport.DEFAULT_SKIN_TONE
            }
        if (currentMode == SymbolMode.EMOJI && !isHistoryCategorySelected()) {
            updateSymbolsForCategory(categoryTab.selectedTabPosition)
        }
    }

    fun setSymbolLists(
        emojiList: List<Emoji>,
        emoticons: List<Emoticon>,
        symbols: List<Symbol>,
        clipBoardItems: List<ClipboardItem>,
        symbolsHistory: List<ClickedSymbol>,
        symbolMode: SymbolMode = SymbolMode.EMOJI,
        defaultEmojiSkinTone: String = EmojiSkinToneSupport.DEFAULT_SKIN_TONE
    ) {
        this.symbolsHistory = symbolsHistory
        this.clipBoardItems = clipBoardItems.filter { it !== ClipboardItem.Empty }
        val validIds = this.clipBoardItems.map { ClipboardAdapter.clipboardItemId(it) }.toSet()
        selectedClipboardIds.retainAll(validIds)
        if (this.clipBoardItems.isEmpty() || symbolMode != SymbolMode.CLIPBOARD) {
            isClipboardEditMode = false
            selectedClipboardIds.clear()
        }
        this.defaultEmojiSkinTone =
            if (EmojiSkinToneSupport.isSupportedSkinToneValue(defaultEmojiSkinTone)) {
                defaultEmojiSkinTone
            } else {
                EmojiSkinToneSupport.DEFAULT_SKIN_TONE
            }

        historyEmojiList = symbolsHistory
            .filter { it.mode == SymbolMode.EMOJI }
            .map { it.symbol }
            .toMutableList()
        historyEmoticonList = symbolsHistory
            .filter { it.mode == SymbolMode.EMOTICON }
            .map { it.symbol }
            .toMutableList()
        historySymbolList = symbolsHistory
            .filter { it.mode == SymbolMode.SYMBOL }
            .map { it.symbol }
            .toMutableList()

        this.emoticonMap = emoticons
            .groupBy { it.category }
            .mapValues { entry -> entry.value.map { it.symbol } }
        this.symbolMap = symbols
            .groupBy { it.category }
            .mapValues { entry -> entry.value.map { it.symbol } }
        this.emojiMap = emojiList
            .groupBy { it.category }
            .toSortedMap(categoryOrder)

        currentMode = symbolMode
        buildModeTabs()
        buildCategoryTabs()
        modeTab.getTabAt(symbolMode.ordinal)?.select()
        if (categoryTab.tabCount > 0) {
            categoryTab.getTabAt(0)?.select()
        }
        updateSymbolsForCategory(0)
    }

    private fun buildModeTabs() {
        modeTab.removeAllTabs()
        listOf(
            com.kazumaproject.core.R.drawable.mood_24px,
            com.kazumaproject.core.R.drawable.emoticon_24px,
            com.kazumaproject.core.R.drawable.star_24px,
            com.kazumaproject.core.R.drawable.clip_board,
        ).forEach { res ->
            modeTab.addTab(modeTab.newTab().setIcon(res))
        }

        // ★ テーマ適用フラグが立っている場合、タブ再構築後にテーマを適用
        if (isCustomThemeApplied) {
            // postを使って描画後に適用
            postTabTheme(modeTab)
        }
    }

    private fun buildCategoryTabs() {
        categoryTab.removeAllTabs()
        val historyIcon = com.kazumaproject.core.R.drawable.history_24dp

        val normalColor = themeIconColor
        val selectedColor = themeSelectedIconColor

        categoryTab.setTabTextColors(normalColor, selectedColor)
        categoryTab.setSelectedTabIndicatorColor(if (isCustomThemeApplied) Color.TRANSPARENT else selectedColor)

        val states = arrayOf(
            intArrayOf(android.R.attr.state_selected),
            intArrayOf(-android.R.attr.state_selected)
        )
        val colors = intArrayOf(
            selectedColor,
            normalColor
        )
        val tabColorStateList = ColorStateList(states, colors)
        categoryTab.tabIconTint = tabColorStateList

        when (currentMode) {
            SymbolMode.EMOJI -> {
                if (historyEmojiList.isNotEmpty()) {
                    categoryTab.addTab(categoryTab.newTab().setIcon(historyIcon))
                }
                emojiMap.keys.forEach { cat ->
                    categoryTab.addTab(
                        categoryTab.newTab().setIcon(
                            KeyboardFontGlyphDrawable.create(
                                context,
                                categoryIconRes[cat] ?: com.kazumaproject.core.R.drawable.logo_key,
                                keyboardFontSnapshot,
                            )
                        ).setContentDescription(emojiCategoryLabelRes.getValue(cat))
                    )
                }
            }

            SymbolMode.EMOTICON -> {
                if (historyEmoticonList.isNotEmpty()) {
                    categoryTab.addTab(categoryTab.newTab().setIcon(historyIcon))
                }
                val orderedKeys = EmoticonCategory.entries
                orderedKeys.forEach { category ->
                    if (emoticonMap.containsKey(category)) {
                        val tabText = when (category) {
                            EmoticonCategory.SMILE -> "笑顔"
                            EmoticonCategory.SWEAT -> "焦っている顔"
                            EmoticonCategory.SURPRISE -> "驚いている顔"
                            EmoticonCategory.SADNESS -> "泣いている顔"
                            EmoticonCategory.DISPLEASURE -> "不満げな顔"
                            EmoticonCategory.UNKNOWN -> "その他"
                        }
                        categoryTab.addTab(categoryTab.newTab().setText(tabText))
                    }
                }
            }

            SymbolMode.SYMBOL -> {
                if (historySymbolList.isNotEmpty()) {
                    categoryTab.addTab(categoryTab.newTab().setIcon(historyIcon))
                }
                val orderedKeys = SymbolCategory.entries
                orderedKeys.forEach { category ->
                    if (symbolMap.containsKey(category)) {
                        val tabText = when (category) {
                            SymbolCategory.BRACKETS_AND_QUOTES -> "括弧と引用符"
                            SymbolCategory.PUNCTUATION_AND_DIACRITICS -> "区切り文字と発音区別符号"
                            SymbolCategory.Hankaku -> "半角"
                            SymbolCategory.GENERAL -> "全般"
                            SymbolCategory.ARROWS -> "矢印"
                            SymbolCategory.MATH_AND_UNITS -> "数学と単位"
                            SymbolCategory.GEOMETRIC_SHAPES -> "図形"
                            SymbolCategory.ALPHABET_LATIN -> "ラテン文字"
                            SymbolCategory.ALPHABET_GREEK -> "ギリシャ文字"
                            SymbolCategory.ALPHABET_CYRILLIC -> "キリル文字"
                            SymbolCategory.BOX_DRAWING -> "罫線"
                            SymbolCategory.PICTOGRAPHS_AND_ICONS -> "アイコン"
                            SymbolCategory.ROMAN_NUMERALS -> "ローマ数字"
                            SymbolCategory.ENCLOSED_CHARACTERS -> "囲み文字"
                            SymbolCategory.PHONETIC_SYMBOLS -> "発音記号"
                            SymbolCategory.JAPANESE_KANA_AND_VARIANTS -> "日本語仮名・特殊文字"
                            SymbolCategory.CJK_AND_RADICALS -> "CJK・部首"
                            SymbolCategory.CONTROL_CHARACTERS -> "制御文字"
                        }
                        categoryTab.addTab(categoryTab.newTab().setText(tabText))
                    }
                }
            }

            SymbolMode.CLIPBOARD -> {
                // Clipboard uses clipboardHeaderContainer instead of categoryTab.
            }
        }

        // Recycled tabs retain old bounds until layout; align the selected tab using its new bounds.
        categoryTab.doOnLayout {
            categoryTab.setScrollPosition(categoryTab.selectedTabPosition, 0f, true)
        }

        // ★ テーマ適用フラグが立っている場合、タブ再構築後にテーマを適用
        if (isCustomThemeApplied) {
            // postを使って描画後に適用
            postTabTheme(categoryTab)
        }
    }

    private fun updateEmojiCategoryTabIcons(snapshot: KeyboardFontSnapshot) {
        if (currentMode != SymbolMode.EMOJI) return
        var tabIndex = if (historyEmojiList.isNotEmpty()) 1 else 0
        emojiMap.keys.forEach { category ->
            val resourceId = categoryIconRes[category] ?: com.kazumaproject.core.R.drawable.logo_key
            categoryTab.getTabAt(tabIndex++)?.setIcon(
                KeyboardFontGlyphDrawable.create(context, resourceId, snapshot)
            )
        }
    }

    private fun visibleClipboardItems(): List<ClipboardItem> =
        clipBoardItems.filter { it !== ClipboardItem.Empty }

    private fun selectedClipboardItems(): List<ClipboardItem> =
        visibleClipboardItems().filter { selectedClipboardIds.contains(ClipboardAdapter.clipboardItemId(it)) }

    private fun enterClipboardEditMode(initialItem: ClipboardItem?) {
        clipboardAdapter.dismissActivePopupMenu()
        if (visibleClipboardItems().isEmpty()) return
        isClipboardEditMode = true
        selectedClipboardIds.clear()
        if (initialItem != null && initialItem !== ClipboardItem.Empty) {
            selectedClipboardIds.add(ClipboardAdapter.clipboardItemId(initialItem))
        }
        renderClipboardState(resetScroll = false)
    }

    private fun toggleClipboardSelection(item: ClipboardItem) {
        if (item === ClipboardItem.Empty) return
        val id = ClipboardAdapter.clipboardItemId(item)
        if (!selectedClipboardIds.remove(id)) {
            selectedClipboardIds.add(id)
        }
        renderClipboardState(resetScroll = false)
    }

    private fun dispatchClipboardBatchAction(items: List<ClipboardItem>, action: ClipboardItemAction) {
        val batchListener = clipboardBatchActionListener
        if (batchListener != null) {
            batchListener.invoke(items, action)
        } else {
            val singleListener = clipboardItemLongClickListener
            if (singleListener != null) {
                items.forEach { singleListener.onAction(it, action) }
            }
        }
    }

    private fun buildClipboardListItems(items: List<ClipboardItem>): List<ClipboardListItem> {
        val visible = items.filter { it !== ClipboardItem.Empty }
        val pinned = visible.filter { it.isPinned() }
        val unpinned = visible.filterNot { it.isPinned() }
        val retentionSubtitle = clipboardUnpinnedRetentionHours?.let {
            resources.getString(R.string.symbol_clipboard_retention_hours, it)
        }
        return buildList {
            if (pinned.isNotEmpty()) {
                add(
                    ClipboardListItem.Header(
                        kind = ClipboardListItem.HeaderKind.PINNED,
                        title = resources.getString(R.string.symbol_clipboard_section_pinned),
                        count = pinned.size,
                    )
                )
                addAll(pinned.map { ClipboardListItem.Content(it) })
            }
            if (unpinned.isNotEmpty()) {
                add(
                    ClipboardListItem.Header(
                        kind = ClipboardListItem.HeaderKind.RECENT,
                        title = resources.getString(R.string.symbol_clipboard_section_recent),
                        count = unpinned.size,
                        subtitle = retentionSubtitle,
                    )
                )
                addAll(unpinned.map { ClipboardListItem.Content(it) })
            }
        }
    }

    private fun renderClipboardState(resetScroll: Boolean) {
        val visibleItems = visibleClipboardItems()
        isUpdatingClipboardSwitch = true
        try {
            clipboardHistorySwitch.isChecked = isClipboardHistoryEnabled
        } finally {
            isUpdatingClipboardSwitch = false
        }

        if (isClipboardEditMode && visibleItems.isEmpty()) {
            isClipboardEditMode = false
            selectedClipboardIds.clear()
        }

        clipboardHeaderNormal.visibility = if (isClipboardEditMode) View.GONE else View.VISIBLE
        clipboardHeaderEdit.visibility = if (isClipboardEditMode) View.VISIBLE else View.GONE

        clipboardHeaderCount.text = visibleItems.size.toString()
        val canEdit = visibleItems.isNotEmpty()
        clipboardEditButton.isEnabled = canEdit
        clipboardEditButton.alpha = if (canEdit) 1f else 0.4f

        if (isClipboardEditMode) {
            val selectedItems = selectedClipboardItems()
            val selectedCount = selectedItems.size
            val allSelected = visibleItems.isNotEmpty() && selectedCount == visibleItems.size
            val hasSelection = selectedCount > 0

            clipboardEditCountText.text = resources.getString(
                R.string.symbol_clipboard_selected_count,
                selectedCount,
            )
            clipboardEditSelectAllButton.setText(
                if (allSelected) R.string.symbol_clipboard_clear_selection
                else R.string.symbol_clipboard_select_all
            )
            clipboardEditSelectAllButton.setTextColor(
                if (allSelected) clipboardColors.accentSoftInk else clipboardColors.textPrimary
            )
            clipboardEditSelectAllButton.background = roundedRectDrawable(
                if (allSelected) clipboardColors.accentSoft else clipboardColors.keySurface,
                dpToPx(999).toFloat(),
            )

            clipboardEditPinButton.isEnabled = hasSelection
            clipboardEditPinButton.alpha = if (hasSelection) 1f else 0.4f
            val allSelectedPinned = hasSelection && selectedItems.all { it.isPinned() }
            clipboardEditPinButton.contentDescription = resources.getString(
                if (allSelectedPinned) R.string.symbol_clipboard_action_unpin
                else R.string.symbol_clipboard_action_pin
            )

            clipboardEditDeleteButton.isEnabled = hasSelection
            clipboardEditDeleteButton.alpha = if (hasSelection) 1f else 0.4f
        }

        clipboardAdapter.setSelectionState(isClipboardEditMode, selectedClipboardIds)

        if (visibleItems.isEmpty()) {
            clipboardPausedBanner.visibility = View.GONE
            clipboardEmptyStateContainer.visibility = View.VISIBLE
            recycler.visibility = View.GONE
            if (!isClipboardHistoryEnabled) {
                clipboardEmptyIcon.setImageResource(R.drawable.ic_clipboard_off_48)
                clipboardEmptyTitle.setText(R.string.symbol_clipboard_history_off_title)
                clipboardEmptyMessage.setText(R.string.symbol_clipboard_history_off_message)
                clipboardEmptyCtaButton.visibility = View.VISIBLE
            } else {
                clipboardEmptyIcon.setImageResource(com.kazumaproject.core.R.drawable.clip_board)
                clipboardEmptyTitle.setText(R.string.symbol_clipboard_empty_title)
                clipboardEmptyMessage.setText(R.string.symbol_clipboard_empty_message)
                clipboardEmptyCtaButton.visibility = View.GONE
            }
            clipboardAdapter.submitList(emptyList())
            return
        }

        clipboardEmptyStateContainer.visibility = View.GONE
        clipboardPausedBanner.visibility = if (isClipboardHistoryEnabled) View.GONE else View.VISIBLE
        recycler.visibility = View.VISIBLE
        val listItems = buildClipboardListItems(visibleItems)
        clipboardAdapter.submitList(listItems) {
            if (currentMode == SymbolMode.CLIPBOARD) {
                clipboardLayoutManager.invalidateSpanAssignments()
                if (resetScroll) {
                    recycler.scrollToPosition(0)
                }
            }
        }
    }

    private fun applyClipboardTheme() {
        val colors = ClipboardUiColors.resolve(
            context = context,
            isCustomTheme = isCustomThemeApplied,
            backgroundColor = themeBackgroundColor,
            iconColor = themeIconColor,
            selectedIconColor = themeSelectedIconColor,
            keyBackgroundColor = themeKeyBackgroundColor,
            liquidGlassEnable = isLiquidGlassEnabled,
            keyAlpha = keyAlpha,
        )
        clipboardColors = colors
        clipboardHeaderContainer.setBackgroundColor(colors.headerBackground)
        clipboardHeaderDivider.setBackgroundColor(colors.headerDivider)

        ImageViewCompat.setImageTintList(clipboardHeaderIcon, ColorStateList.valueOf(colors.accent))
        clipboardHeaderTitle.setTextColor(colors.textPrimary)
        clipboardHeaderCount.setTextColor(colors.accentSoftInk)
        clipboardHeaderCount.background = roundedRectDrawable(colors.accentSoft, dpToPx(999).toFloat())

        val iconButtonBg = { bg: Int ->
            android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(colors.rippleColor),
                roundedRectDrawable(bg, dpToPx(999).toFloat()),
                null,
            )
        }
        clipboardAddButton.background = iconButtonBg(colors.keySurface)
        ImageViewCompat.setImageTintList(clipboardAddButton, ColorStateList.valueOf(colors.iconPrimary))

        clipboardEditButton.background = iconButtonBg(colors.keySurface)
        ImageViewCompat.setImageTintList(clipboardEditButton, ColorStateList.valueOf(colors.iconPrimary))

        clipboardEditCloseButton.background = iconButtonBg(colors.keySurface)
        ImageViewCompat.setImageTintList(clipboardEditCloseButton, ColorStateList.valueOf(colors.iconPrimary))

        clipboardEditCountText.setTextColor(colors.textPrimary)

        clipboardEditPinButton.background = iconButtonBg(colors.keySurface)
        ImageViewCompat.setImageTintList(clipboardEditPinButton, ColorStateList.valueOf(colors.iconPrimary))

        clipboardEditDeleteButton.background = iconButtonBg(colors.dangerBackground)
        ImageViewCompat.setImageTintList(clipboardEditDeleteButton, ColorStateList.valueOf(colors.dangerText))

        val switchStates = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(-android.R.attr.state_checked),
        )
        clipboardHistorySwitch.trackTintList = ColorStateList(
            switchStates,
            intArrayOf(colors.accent, colors.switchTrackOff),
        )
        clipboardHistorySwitch.thumbTintList = ColorStateList(
            switchStates,
            intArrayOf(colors.onAccent, colors.switchThumbOff),
        )

        ImageViewCompat.setImageTintList(clipboardEmptyIcon, ColorStateList.valueOf(colors.iconMuted))
        clipboardEmptyTitle.setTextColor(colors.textPrimary)
        clipboardEmptyMessage.setTextColor(colors.textSecondary)
        clipboardEmptyCtaButton.setTextColor(colors.onAccent)
        clipboardEmptyCtaButton.background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(colors.rippleColor),
            roundedRectDrawable(colors.accent, dpToPx(999).toFloat()),
            null,
        )

        clipboardPausedBanner.setBackgroundColor(colors.accentSoft)
        clipboardPausedBannerText.setTextColor(colors.accentSoftInk)
        clipboardPausedBannerCta.setTextColor(colors.onAccent)
        clipboardPausedBannerCta.background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(colors.rippleColor),
            roundedRectDrawable(colors.accent, dpToPx(999).toFloat()),
            null,
        )

        clipboardUndoBar.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpToPx(14).toFloat()
            setColor(colors.popoverBackground)
            setStroke(dpToPx(1), colors.popoverBorder)
        }
        clipboardUndoMessage.setTextColor(colors.textPrimary)
        clipboardUndoActionButton.setTextColor(colors.accentSoftInk)
        clipboardUndoActionButton.background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(colors.rippleColor),
            roundedRectDrawable(colors.accentSoft, dpToPx(999).toFloat()),
            null,
        )

        clipboardAdapter.setThemeColors(colors)
        if (currentMode == SymbolMode.CLIPBOARD && isClipboardEditMode) {
            renderClipboardState(resetScroll = false)
        }
    }

    private fun roundedRectDrawable(@ColorInt fillColor: Int, radiusPx: Float): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
        }
    }

    private fun ClipboardItem.isPinned(): Boolean {
        return when (this) {
            is ClipboardItem.Image -> isPinned
            is ClipboardItem.Text -> isPinned
            ClipboardItem.Empty -> false
        }
    }

    private fun updateSymbolsForCategory(index: Int) {
        KeyboardFontApplicator.applyToTextViews(modeTab, keyboardFontSnapshot) { true }
        KeyboardFontApplicator.applyToTextViews(categoryTab, keyboardFontSnapshot) { true }
        KeyboardFontApplicator.applyToTextViews(clipboardHeaderContainer, keyboardFontSnapshot) { true }
        KeyboardFontApplicator.applyToTextViews(clipboardPausedBanner, keyboardFontSnapshot) { true }
        KeyboardFontApplicator.applyToTextViews(clipboardEmptyStateContainer, keyboardFontSnapshot) { true }
        KeyboardFontApplicator.applyToTextViews(clipboardUndoBar, keyboardFontSnapshot) { true }
        symbolAdapter.setKeyboardFont(keyboardFontSnapshot, currentMode != SymbolMode.EMOJI)
        clipboardAdapter.setKeyboardFont(keyboardFontSnapshot)
        skinTonePopup?.dismiss()
        pagingJob?.cancel()

        if (currentMode == SymbolMode.CLIPBOARD) {
            categoryTab.visibility = View.GONE
            clipboardHeaderContainer.visibility = View.VISIBLE
            clipboardLayoutManager.spanCount =
                if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) 2 else 3
            if (recycler.layoutManager !== clipboardLayoutManager) {
                recycler.layoutManager = clipboardLayoutManager
            }
            if (recycler.adapter !== clipboardAdapter) {
                recycler.adapter = clipboardAdapter
            }
            recycler.setPadding(dpToPx(4), dpToPx(2), dpToPx(4), dpToPx(4))
            recycler.clipToPadding = false
            renderClipboardState(resetScroll = true)
            return
        }

        exitClipboardEditMode(render = false)
        hideClipboardUndoBar(notifyDismissed = true)
        clipboardAdapter.dismissActivePopupMenu()
        clipboardHeaderContainer.visibility = View.GONE
        clipboardPausedBanner.visibility = View.GONE
        clipboardEmptyStateContainer.visibility = View.GONE
        categoryTab.visibility = View.VISIBLE
        recycler.visibility = View.VISIBLE
        recycler.setPadding(0, 0, 0, 0)
        recycler.clipToPadding = true
        if (recycler.layoutManager !== gridLM) {
            recycler.layoutManager = gridLM
        }
        if (recycler.adapter !== symbolAdapter) {
            recycler.adapter = symbolAdapter
        }

        lifecycleOwner?.let { owner ->
            pagingJob = owner.lifecycleScope.launch {
                symbolAdapter.submitData(PagingData.empty())
                recycler.scrollToPosition(0)

                gridLM.spanSizeLookup = GridLayoutManager.DefaultSpanSizeLookup()
                val listForPaging = when (currentMode) {
                    SymbolMode.EMOJI -> {
                        val hasHistory = historyEmojiList.isNotEmpty()
                        if (hasHistory && index == 0) historyEmojiList
                        else {
                            val adj = index - if (hasHistory) 1 else 0
                            emojiMap.keys.elementAtOrNull(adj)
                                ?.let {
                                    emojiMap[it]?.map { e ->
                                        EmojiSkinToneSupport.withSkinTone(
                                            e.symbol,
                                            this@CustomSymbolKeyboardView.defaultEmojiSkinTone
                                        )
                                    }
                                } ?: emptyList()
                        }
                    }

                    SymbolMode.EMOTICON -> {
                        val hasHistory = historyEmoticonList.isNotEmpty()
                        if (hasHistory && index == 0) historyEmoticonList
                        else {
                            val adj = index - if (hasHistory) 1 else 0
                            val orderedKeys = EmoticonCategory.entries
                                .filter { emoticonMap.containsKey(it) }
                            orderedKeys.elementAtOrNull(adj)?.let { emoticonMap[it] }
                                ?: emptyList()
                        }
                    }

                    SymbolMode.SYMBOL -> {
                        val hasHistory = historySymbolList.isNotEmpty()
                        if (hasHistory && index == 0) historySymbolList
                        else {
                            val adj = index - if (hasHistory) 1 else 0
                            val orderedKeys = SymbolCategory.entries
                                .filter { symbolMap.containsKey(it) }
                            orderedKeys.elementAtOrNull(adj)?.let { symbolMap[it] }
                                ?: emptyList()
                        }
                    }

                    else -> emptyList()
                }

                when (currentMode) {
                    SymbolMode.EMOTICON -> symbolAdapter.setItemMargins(10, 8, context)
                    SymbolMode.SYMBOL -> symbolAdapter.setItemMargins(14, 8, context)
                    else -> symbolAdapter.setItemMargins(4, 3, context)
                }

                symbolAdapter.showSkinToneIndicators =
                    currentMode == SymbolMode.EMOJI && !isHistoryCategorySelected()

                symbolAdapter.symbolTextSize = when (currentMode) {
                    SymbolMode.EMOJI -> {
                        if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) 36f else 30f
                    }

                    SymbolMode.EMOTICON -> 14f
                    SymbolMode.SYMBOL -> 13f
                    SymbolMode.CLIPBOARD -> 16f
                }

                gridLM.spanCount = when (currentMode) {
                    SymbolMode.EMOJI -> 7
                    SymbolMode.EMOTICON -> 3
                    SymbolMode.SYMBOL -> 5
                    else -> 5
                }
                gridLM.orientation = RecyclerView.VERTICAL

                Pager(
                    config = PagingConfig(pageSize = 100, enablePlaceholders = false),
                    pagingSourceFactory = { SymbolPagingSource(listForPaging) }
                ).flow.collectLatest { symbolAdapter.submitData(it) }
            }
        }
    }

    private fun showSkinTonePopup(symbol: String, anchor: View) {
        val variants = EmojiSkinToneSupport.skinToneVariants(symbol)
        if (variants.isEmpty() || !anchor.isAttachedToWindow) return

        skinTonePopup?.dismiss()

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dpToPx(6), dpToPx(5), dpToPx(6), dpToPx(5))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(12).toFloat()
                setColor(themeKeyBackgroundColor)
            }
        }

        KeyboardSkinRegistry.find(keyboardSkinId.popupSkinId)?.let { skin ->
            content.background = skin.popupDrawable(resources, com.kazumaproject.core.ui.skin.PopupDirection.CENTER)
            skin.showPopup(content)
        }
        variants.forEach { variant ->
            content.addView(
                TextView(context).apply {
                    text = variant
                    textSize =
                        if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) 30f else 26f
                    gravity = android.view.Gravity.CENTER
                    includeFontPadding = false
                    setTextColor(themeIconColor)
                    layoutParams = LinearLayout.LayoutParams(dpToPx(44), dpToPx(44))
                    setOnClickListener {
                        skinTonePopup?.dismiss()
                        updateDefaultEmojiSkinTone(
                            EmojiSkinToneSupport.skinToneValueFromEmoji(variant)
                        )
                        itemClickListener?.onClick(
                            ClickedSymbol(mode = SymbolMode.EMOJI, symbol = variant)
                        )
                    }
                }
            )
        }

        content.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )

        skinTonePopup = PopupWindow(
            content,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false
        ).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = if (keyboardSkinId.popupSkinId == KeyboardSkinId.DEFAULT) dpToPx(8).toFloat() else 0f
            if (keyboardSkinId.popupSkinId != KeyboardSkinId.DEFAULT) animationStyle = 0
            showAsDropDown(
                anchor,
                (anchor.width - content.measuredWidth) / 2,
                -anchor.height - content.measuredHeight
            )
        }
    }

    private fun updateDefaultEmojiSkinTone(skinTone: String) {
        val supportedSkinTone =
            if (EmojiSkinToneSupport.isSupportedSkinToneValue(skinTone)) {
                skinTone
            } else {
                EmojiSkinToneSupport.DEFAULT_SKIN_TONE
            }
        if (defaultEmojiSkinTone == supportedSkinTone) return

        defaultEmojiSkinTone = supportedSkinTone
        defaultEmojiSkinToneChangeListener?.invoke(supportedSkinTone)
        if (currentMode == SymbolMode.EMOJI && !isHistoryCategorySelected()) {
            updateSymbolsForCategory(categoryTab.selectedTabPosition)
        }
    }

    private fun isHistoryCategorySelected(): Boolean {
        return when (currentMode) {
            SymbolMode.EMOJI -> historyEmojiList.isNotEmpty() && categoryTab.selectedTabPosition == 0
            SymbolMode.EMOTICON -> historyEmoticonList.isNotEmpty() && categoryTab.selectedTabPosition == 0
            SymbolMode.SYMBOL -> historySymbolList.isNotEmpty() && categoryTab.selectedTabPosition == 0
            SymbolMode.CLIPBOARD -> false
        }
    }

    private fun selectPreviousCategory() {
        val i = categoryTab.selectedTabPosition
        if (i > 0) categoryTab.getTabAt(i - 1)?.select()
    }

    private fun selectNextCategory() {
        val i = categoryTab.selectedTabPosition
        val last = categoryTab.tabCount - 1
        if (i < last) categoryTab.getTabAt(i + 1)?.select()
    }

    /**
     * TenKeyと同じ色計算ロジック
     * @param color 元の色
     * @param factor 1.0より大＝明るく、1.0より小＝暗く
     */
    private fun manipulateColor(color: Int, factor: Float): Int {
        val a = Color.alpha(color)
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isViewInitialized) return
        if (visibility != View.VISIBLE) {
            skinTonePopup?.dismiss()
            skinTonePopup = null
            clipboardAdapter.dismissActivePopupMenu()
            hideClipboardUndoBar(notifyDismissed = true)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        skinTonePopup?.dismiss()
        skinTonePopup = null
        clipboardAdapter.dismissActivePopupMenu()
        val targetSpanCount =
            if (newConfig.orientation == Configuration.ORIENTATION_PORTRAIT) 2 else 3
        if (clipboardLayoutManager.spanCount != targetSpanCount) {
            clipboardLayoutManager.spanCount = targetSpanCount
            clipboardLayoutManager.invalidateSpanAssignments()
        }
        if (!isCustomThemeApplied) {
            applyClipboardTheme()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) {
            skinTonePopup?.dismiss()
            skinTonePopup = null
            clipboardAdapter.dismissActivePopupMenu()
            hideClipboardUndoBar(notifyDismissed = true)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        deleteLongPressRunnable?.let(deleteLongPressHandler::removeCallbacks)
        deleteLongPressHandler.removeCallbacksAndMessages(null)
        hideClipboardUndoBar(notifyDismissed = true)
        clipboardUndoHandler.removeCallbacksAndMessages(null)
        skinTonePopup?.dismiss()
        skinTonePopup = null
        clipboardAdapter.dismissActivePopupMenu()
    }

    fun release() {
        deleteLongPressRunnable?.let(deleteLongPressHandler::removeCallbacks)
        deleteLongPressHandler.removeCallbacksAndMessages(null)
        hideClipboardUndoBar(notifyDismissed = true)
        clipboardUndoHandler.removeCallbacksAndMessages(null)
        skinTonePopup?.dismiss()
        skinTonePopup = null
        clipboardAdapter.release()
        recycler.removeOnScrollListener(clipboardPopupScrollListener)
        clipBoardItems = emptyList()
        isClipboardEditMode = false
        selectedClipboardIds.clear()
        originalAppearance.clear()
        pagingJob?.cancel()
        pagingJob = null
        lifecycleOwner = null
        returnListener = null
        deleteClickListener = null
        deleteLongListener = null
        onDeleteFingerUpListener = null
        itemClickListener = null
        itemLongClickListener = null
        imageItemClickListener = null
        clipboardItemClickListener = null
        clipboardItemLongClickListener = null
        clipboardBatchActionListener = null
        clipboardAddClickListener = null
        clipboardUndoDeleteListener = null
        clipboardUndoDismissedListener = null
        clipboardHistoryToggleListener = null
        defaultEmojiSkinToneChangeListener = null
        modeSelectedListener = null
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private val emojiCategoryLabelRes = mapOf(
        EmojiCategory.SMILEYS_EMOTION to R.string.emoji_category_smileys_emotion,
        EmojiCategory.PEOPLE_BODY to R.string.emoji_category_people_body,
        EmojiCategory.ANIMALS_NATURE to R.string.emoji_category_animals_nature,
        EmojiCategory.FOOD_DRINK to R.string.emoji_category_food_drink,
        EmojiCategory.TRAVEL_PLACES to R.string.emoji_category_travel_places,
        EmojiCategory.ACTIVITIES to R.string.emoji_category_activities,
        EmojiCategory.OBJECTS to R.string.emoji_category_objects,
        EmojiCategory.SYMBOLS to R.string.emoji_category_symbols,
        EmojiCategory.FLAGS to R.string.emoji_category_flags,
        EmojiCategory.UNKNOWN to R.string.emoji_category_unknown,
    )

    private val categoryIconRes = mapOf(
        EmojiCategory.SMILEYS_EMOTION to com.kazumaproject.core.R.drawable.mood_24px,
        EmojiCategory.PEOPLE_BODY to com.kazumaproject.core.R.drawable.person_24dp,
        EmojiCategory.ANIMALS_NATURE to com.kazumaproject.core.R.drawable.pets_24dp,
        EmojiCategory.FOOD_DRINK to com.kazumaproject.core.R.drawable.fastfood_24dp,
        EmojiCategory.TRAVEL_PLACES to com.kazumaproject.core.R.drawable.travel_explore_24dp,
        EmojiCategory.ACTIVITIES to com.kazumaproject.core.R.drawable.celebration_24dp,
        EmojiCategory.OBJECTS to com.kazumaproject.core.R.drawable.lightbulb_24dp,
        EmojiCategory.SYMBOLS to com.kazumaproject.core.R.drawable.emoji_symbols,
        EmojiCategory.FLAGS to com.kazumaproject.core.R.drawable.flag_24dp,
        EmojiCategory.UNKNOWN to com.kazumaproject.core.R.drawable.question_mark_24dp
    )

    private val categoryOrder = compareBy<EmojiCategory> { it.ordinal }

    fun switchToClipboardMode(selectCategoryIndex: Int = 0) {
        currentMode = SymbolMode.CLIPBOARD
        buildModeTabs()
        buildCategoryTabs()
        modeTab.getTabAt(SymbolMode.CLIPBOARD.ordinal)?.select()
        if (categoryTab.tabCount > 0) {
            categoryTab.getTabAt(selectCategoryIndex.coerceIn(0, categoryTab.tabCount - 1))?.select()
        }
        updateSymbolsForCategory(0)
    }

    fun switchToSymbolMode(mode: SymbolMode, selectCategoryIndex: Int = 0) {
        currentMode = mode
        buildModeTabs()
        buildCategoryTabs()
        modeTab.getTabAt(mode.ordinal)?.select()
        if (categoryTab.tabCount > 0) {
            categoryTab.getTabAt(selectCategoryIndex.coerceIn(0, categoryTab.tabCount - 1))?.select()
        }
        updateSymbolsForCategory(categoryTab.selectedTabPosition.coerceAtLeast(0))
    }

    companion object {
        const val UNDO_BAR_TIMEOUT_MS = 5000L
    }

}

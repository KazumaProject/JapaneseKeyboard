package com.kazumaproject.markdownhelperkeyboard.ime_service.adapters

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Choreographer
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatImageButton
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.AsyncDifferConfig
import androidx.recyclerview.widget.AsyncListDiffer
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListUpdateCallback
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.DynamicColors
import com.google.android.material.textview.MaterialTextView
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.core.domain.extensions.isDarkThemeOn
import com.kazumaproject.core.domain.extensions.setDrawableSolidColor
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_ERA
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CALCULATION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_FORMULA_TEX
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_FORMULA_UNICODE
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TIME
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_UNIT_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_TEMPLATE
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TEXT_MACRO
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.QWERTY_GLIDE_CANDIDATE_TYPE
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.gemma.GemmaTranslationManager
import com.kazumaproject.markdownhelperkeyboard.ime_service.CandidateStripLayoutPolicy
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.InlineSuggestionToggle
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.correctReading
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.debugPrintCodePoints
import com.kazumaproject.markdownhelperkeyboard.ime_service.measureDebugSection
import com.kazumaproject.markdownhelperkeyboard.ime_service.traceDebugSection
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.verticalCandidateText
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.verticalCandidateColumns
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.verticalCandidateMaxLines
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.ellipsizeVerticalLines
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.SideCandidateSizing
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import timber.log.Timber
import java.util.IdentityHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal class CandidateItemColorState {
    var backgroundColor: Int? = null
        private set
    var pressedBackgroundColor: Int? = null
        private set
    var cornerRadiusDp: Float = 16f
        private set

    fun setBackgroundColor(color: Int): Boolean {
        if (backgroundColor == color) return false
        backgroundColor = color
        return true
    }

    fun setPressedBackgroundColor(color: Int): Boolean {
        if (pressedBackgroundColor == color) return false
        pressedBackgroundColor = color
        return true
    }

    fun setColors(
        backgroundColor: Int?,
        pressedBackgroundColor: Int?,
        cornerRadiusDp: Float = 16f,
    ): Boolean {
        if (
            this.backgroundColor == backgroundColor &&
            this.pressedBackgroundColor == pressedBackgroundColor &&
            this.cornerRadiusDp == cornerRadiusDp
        ) {
            return false
        }
        this.backgroundColor = backgroundColor
        this.pressedBackgroundColor = pressedBackgroundColor
        this.cornerRadiusDp = cornerRadiusDp
        return true
    }
}

internal fun createCandidateItemBackgroundDrawable(
    backgroundColor: Int,
    pressedColor: Int,
    density: Float,
    cornerRadiusDp: Float,
): StateListDrawable = StateListDrawable().apply {
    addState(
        intArrayOf(android.R.attr.state_pressed),
        GradientDrawable().apply {
            setColor(pressedColor)
            cornerRadius = cornerRadiusDp * density
        },
    )
    addState(
        intArrayOf(),
        GradientDrawable().apply {
            setColor(backgroundColor)
            cornerRadius = cornerRadiusDp * density
        },
    )
}

internal data class CandidateYomiPresentation(
    val isVisible: Boolean,
    val text: String,
    val textSize: Float,
    val annotations: List<CandidateRubyAnnotation>? = null,
)

/**
 * Framework-owned inline views shown by the compact candidate strip.
 *
 * The list deliberately uses View rather than InlineContentView so this adapter can still be
 * loaded on Android versions earlier than API 30.
 */
internal data class CenteredClipboardPreviewLayout(
    val itemWidthPx: Int,
    val centerAgainstLeadingWidthPx: Int,
)

internal fun resolveCenteredClipboardPreviewLayout(
    stripContentWidthPx: Int,
    leadingWidthPx: Int,
    minContentWidthPx: Int,
): CenteredClipboardPreviewLayout {
    if (stripContentWidthPx <= 0) {
        return CenteredClipboardPreviewLayout(
            itemWidthPx = ViewGroup.LayoutParams.MATCH_PARENT,
            centerAgainstLeadingWidthPx = 0,
        )
    }
    if (leadingWidthPx <= 0) {
        return CenteredClipboardPreviewLayout(
            itemWidthPx = stripContentWidthPx,
            centerAgainstLeadingWidthPx = 0,
        )
    }
    val remainingWidthPx = (stripContentWidthPx - leadingWidthPx).coerceAtLeast(0)
    if (remainingWidthPx < minContentWidthPx) {
        return CenteredClipboardPreviewLayout(
            itemWidthPx = ViewGroup.LayoutParams.WRAP_CONTENT,
            centerAgainstLeadingWidthPx = 0,
        )
    }
    return CenteredClipboardPreviewLayout(
        itemWidthPx = remainingWidthPx,
        centerAgainstLeadingWidthPx = leadingWidthPx,
    )
}

internal fun resolveCenteredClipboardPreviewChildLeft(
    contentLeft: Int,
    contentWidth: Int,
    leadingWidthPx: Int,
    childWidth: Int,
    isRtl: Boolean,
): Int {
    val maxOffset = (contentWidth - childWidth).coerceAtLeast(0)
    val desiredOffset = if (isRtl) {
        (contentWidth + leadingWidthPx - childWidth) / 2
    } else {
        (contentWidth - leadingWidthPx - childWidth) / 2
    }
    return contentLeft + desiredOffset.coerceIn(0, maxOffset)
}

internal data class InlineSuggestionStripState(
    val views: List<View> = emptyList(),
    val showInlineSuggestions: Boolean = false,
    val toggle: InlineSuggestionToggle? = null,
)

internal fun resolveCandidateYomiPresentation(
    showCandidateYomiForLiveConversion: Boolean,
    isFirstCandidate: Boolean,
    suggestion: Candidate,
    readingTextSize: Float,
    readingMode: String = AppPreference.CANDIDATE_YOMI_MODE_WHOLE,
): CandidateYomiPresentation {
    val yomi = suggestion.yomi
    val shouldShowYomi =
        showCandidateYomiForLiveConversion &&
                isFirstCandidate &&
                !yomi.isNullOrBlank() &&
                yomi != suggestion.string
    val annotations = if (
        shouldShowYomi && suggestion.type != 15.toByte() &&
        readingMode == AppPreference.CANDIDATE_YOMI_MODE_RUBY
    ) {
        resolveCandidateRubyAnnotations(suggestion.string, yomi.orEmpty(), suggestion.conversionSegments)
    } else null
    val visible = shouldShowYomi && (annotations == null || annotations.isNotEmpty())
    return CandidateYomiPresentation(
        isVisible = visible,
        text = if (!visible) "" else annotations?.joinToString(" ") { it.reading } ?: yomi.orEmpty(),
        textSize = readingTextSize,
        annotations = annotations,
    )
}

class SuggestionAdapter internal constructor(
    private val backgroundDiffExecutor: Executor = diffExecutor
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var keyboardFontSnapshot = KeyboardFontApplicator.processSnapshot

    fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        if (keyboardFontSnapshot == snapshot) return
        keyboardFontSnapshot = snapshot
        notifyDataSetChanged()
    }

    private fun applyKeyboardFont(holder: RecyclerView.ViewHolder) {
        when (holder) {
            is SuggestionViewHolder -> {
                KeyboardFontApplicator.apply(holder.text, keyboardFontSnapshot)
                KeyboardFontApplicator.apply(holder.yomiText, keyboardFontSnapshot)
                KeyboardFontApplicator.apply(holder.typeText, keyboardFontSnapshot)
            }
            is SelectionActionViewHolder -> {
                KeyboardFontApplicator.apply(holder.badgeText, keyboardFontSnapshot)
                KeyboardFontApplicator.apply(holder.actionText, keyboardFontSnapshot)
            }
            is InlineSuggestionToggleViewHolder -> KeyboardFontApplicator.apply(holder.badgeText, keyboardFontSnapshot)
            is ZeroQueryViewHolder -> KeyboardFontApplicator.apply(holder.text, keyboardFontSnapshot)
            is ClipboardPreviewViewHolder -> {
                holder.clipboardPreviewText?.let { KeyboardFontApplicator.apply(it, keyboardFontSnapshot) }
                holder.clipboardPreviewTextDescription?.let { KeyboardFontApplicator.apply(it, keyboardFontSnapshot) }
            }
            is CustomLayoutViewHolder -> KeyboardFontApplicator.apply(holder.nameTextView, keyboardFontSnapshot)
            // Icon-only shortcuts/actions and framework-owned inline suggestions keep their
            // icon/framework typography.
        }
    }

    companion object {
        private const val FLOATING_VIEW_TYPE_OFFSET = 10000
        private const val DEFAULT_CANDIDATE_DIVIDER_VERTICAL_MARGIN_DP = 18
        private const val SHORTCUT_ENTRY_WIDTH_DP = 56
        private const val INLINE_SUGGESTION_TOGGLE_WIDTH_DP = 48
        private const val MIN_CENTERED_CLIPBOARD_PREVIEW_WIDTH_DP = 120
        const val VIEW_TYPE_EMPTY = 0
        const val VIEW_TYPE_SUGGESTION = 1
        const val VIEW_TYPE_CUSTOM_LAYOUT_PICKER = 2
        const val VIEW_TYPE_SELECTION_ACTION = 3
        const val VIEW_TYPE_SHORTCUT = 4
        const val VIEW_TYPE_CLIPBOARD_PREVIEW = 5
        const val VIEW_TYPE_SHORTCUT_ENTRY = 6
        const val VIEW_TYPE_ZERO_QUERY_CLOSE = 7
        const val VIEW_TYPE_ZERO_QUERY_CANDIDATE = 8
        const val VIEW_TYPE_INLINE_TOGGLE = 9
        const val VIEW_TYPE_INLINE_SUGGESTION = 10
        const val VIEW_TYPE_ZERO_QUERY_TOGGLE = 11

        private val diffThreadIndex = AtomicInteger(0)
        private val diffExecutor: Executor = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "SuggestionAdapterDiff-${diffThreadIndex.incrementAndGet()}").apply {
                isDaemon = true
            }
        }
    }

    enum class HelperIcon {
        UNDO, REDO, RECONVERT, PASTE
    }

    internal enum class SuggestionDisplayItemKind {
        CandidateItem,
        SelectionActionItem,
        InlineSuggestionToggleItem,
        InlineSuggestionItem,
        ZeroQueryCloseItem,
        ZeroQueryCandidateItem,
        ZeroQueryToggleItem,
        ZeroQueryNormalCandidateItem,
        QuickActionsItem,
        ClipboardPreviewItem,
        ShortcutEntryItem,
        ShortcutMenuItem,
        ShortcutItem,
        CustomLayoutItem
    }

    internal enum class StartAnchorRole {
        QuickActions,
        ShortcutItems,
        ShortcutEntry,
        ExpandedShortcutEntry,
        ClipboardPreview,
        InlineSuggestionToggle,
    }

    internal data class QuickActionsVisibilitySignature(
        val incognitoVisible: Boolean,
        val undoVisible: Boolean,
        val redoVisible: Boolean,
        val reconvertVisible: Boolean
    )

    internal data class StartAnchorSignature(
        val role: StartAnchorRole,
        val quickActions: QuickActionsVisibilitySignature? = null,
        val trailingRole: StartAnchorRole? = null,
    )

    private sealed class SuggestionDisplayItem {
        data class CandidateItem(
            val candidate: Candidate,
            val candidateIndex: Int,
        ) : SuggestionDisplayItem()

        data class SelectionActionItem(
            val candidate: Candidate,
            val candidateIndex: Int,
        ) : SuggestionDisplayItem()

        data class InlineSuggestionToggleItem(
            val toggle: InlineSuggestionToggle,
        ) : SuggestionDisplayItem()

        data class InlineSuggestionItem(
            val view: View,
            val index: Int,
        ) : SuggestionDisplayItem()

        object ZeroQueryCloseItem : SuggestionDisplayItem()

        data class ZeroQueryCandidateItem(
            val candidate: Candidate,
            val candidateIndex: Int,
        ) : SuggestionDisplayItem()

        data class ZeroQueryToggleItem(
            val zeroQueryVisible: Boolean,
        ) : SuggestionDisplayItem()

        data class ZeroQueryNormalCandidateItem(
            val candidate: Candidate,
            val candidateIndex: Int,
        ) : SuggestionDisplayItem()

        data class QuickActionsItem(
            val state: QuickActionsState,
        ) : SuggestionDisplayItem()

        data class ClipboardPreviewItem(
            val state: ClipboardPreviewState,
        ) : SuggestionDisplayItem()

        object ShortcutEntryItem : SuggestionDisplayItem()

        object ShortcutMenuItem : SuggestionDisplayItem()

        data class ShortcutItem(
            val shortcutType: ShortcutType,
        ) : SuggestionDisplayItem()

        data class CustomLayoutItem(
            val layout: CustomKeyboardLayout,
            val layoutIndex: Int,
        ) : SuggestionDisplayItem()
    }

    private data class QuickActionsState(
        val undoEnabled: Boolean,
        val redoEnabled: Boolean,
        val reconvertEnabled: Boolean,
        val undoText: String,
        val redoText: String,
        val incognitoIconDrawable: android.graphics.drawable.Drawable?,
    ) {
        val hasVisibleAction: Boolean
            get() = undoEnabled ||
                    redoEnabled ||
                    reconvertEnabled ||
                    incognitoIconDrawable != null
    }

    internal data class ClipboardPreviewState(
        val pasteEnabled: Boolean,
        val clipboardDescriptionShown: Boolean,
        val clipboardText: String,
        val clipboardBitmap: Bitmap?,
        val centerInStrip: Boolean,
        val offsetForLeadingShortcutEntry: Boolean,
        val addInlineStartMargin: Boolean,
        val leadingOccupiedWidthDp: Int = 0,
    ) {
        val hasClipboardPreview: Boolean
            get() = pasteEnabled && (clipboardBitmap != null || clipboardText.isNotBlank())
    }

    // Listeners for clicks
    private var onItemClickListener: ((Candidate, Int) -> Unit)? = null
    private var onItemLongClickListener: ((Candidate, Int) -> Unit)? = null
    private var onItemHelperIconClickListener: ((HelperIcon) -> Unit)? = null
    private var onItemHelperIconLongClickListener: ((HelperIcon) -> Unit)? = null
    private var onCustomLayoutItemClickListener: ((Int) -> Unit)? = null
    private var onShortcutItemClickListener: ((ShortcutType) -> Unit)? = null
    private var onShortcutEntryClickListener: ((View) -> Unit)? = null
    private var onShortcutMenuClickListener: ((View) -> Unit)? = null
    private var onInlineSuggestionToggleClickListener: (() -> Unit)? = null
    private var onZeroQueryCandidateClickListener: ((Candidate) -> Unit)? = null
    private var onZeroQueryCloseClickListener: (() -> Unit)? = null
    private var onShowSoftKeyboardClick: (() -> Unit)? = null

    private val adapterScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    var onListUpdated: (() -> Unit)? = null
    var onStartAnchoredContentCommitted: (() -> Unit)? = null

    // Holds the preview content for the empty state.
    private var clipboardText: String = ""
    private var clipboardBitmap: Bitmap? = null // ★追加: Bitmapを保持するフィールド
    private var undoText: String = ""
    private var redoText: String = ""
    private var isReconvertEnabled: Boolean = false

    // Internal flags to track enable/disable state
    private var isUndoEnabled: Boolean = false
    private var isRedoEnabled: Boolean = false
    private var isPasteEnabled: Boolean = true
    private var isClipboardDescriptionShow: Boolean = true

    private var currentMode: TenKeyQWERTYMode = TenKeyQWERTYMode.Default
    private var customLayouts: List<CustomKeyboardLayout> = emptyList()

    private var inlineSuggestionStripState = InlineSuggestionStripState()
    private val attachedRecyclerViews = IdentityHashMap<RecyclerView, InlineSuggestionItemDecoration>()
    private val stripTouchGuards = IdentityHashMap<RecyclerView, StripTouchGuard>()
    private var stripTransition = 0L

    // A tap must finish on the same surface where it began, even for candidates → toolbar → candidates.
    private inner class StripTouchGuard : RecyclerView.SimpleOnItemTouchListener() {
        private var touchStart = 0L
        private var touchedView: View? = null

        fun pressedCandidateChanged(strip: RecyclerView, items: List<SuggestionDisplayItem>): Boolean {
            val view = touchedView?.takeIf { it.parent === strip } ?: return false
            val holder = strip.getChildViewHolder(view) as? SuggestionViewHolder ?: return false
            val pressed = holder.boundCandidate ?: return false
            val next = items.getOrNull(holder.bindingAdapterPosition)
            return (next as? SuggestionDisplayItem.CandidateItem)?.candidate != pressed
        }

        fun cancelPress() {
            if (highlightedPosition == RecyclerView.NO_POSITION) touchedView?.isPressed = false
            touchedView = null
        }

        override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchStart = stripTransition
                    val child = rv.findChildViewUnder(e.x, e.y)
                    touchedView = child
                    // Space can flush a frame before the holder displays its new candidate.
                    // Do not let a down on the old text start a gesture on the new item.
                    if (child != null && rv.hasPendingAdapterUpdates()) {
                        val holder = rv.getChildViewHolder(child) as? SuggestionViewHolder
                        if (holder?.boundCandidate != null) {
                            val item = displayItems.getOrNull(holder.bindingAdapterPosition)
                            if ((item as? SuggestionDisplayItem.CandidateItem)?.candidate != holder.boundCandidate) {
                                return true
                            }
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touchedView = null
            }
            return touchStart != stripTransition
        }
    }

    private val inlineScrollListeners = IdentityHashMap<RecyclerView, RecyclerView.OnScrollListener>()
    private val recyclerViewLayoutListeners =
        IdentityHashMap<RecyclerView, View.OnLayoutChangeListener>()
    private val originalClipToPadding = IdentityHashMap<RecyclerView, Boolean>()
    private val originalRecyclerViewPadding = IdentityHashMap<RecyclerView, Rect>()
    private val inlineViewLayoutListeners = IdentityHashMap<View, View.OnLayoutChangeListener>()

    private var showCustomTab: Boolean = true

    private var shortcutItems: List<ShortcutType> = emptyList()
    private var showIntegratedShortcutItems: Boolean = false
    private var showIntegratedShortcutEntry: Boolean = false
    private var integratedShortcutEntryExpanded: Boolean = false
    private var shortcutIconColor: Int? = null
    private var activeShortcutTypes: Set<ShortcutType> = emptySet()

    private var incognitoIconDrawable: android.graphics.drawable.Drawable? = null

    private var candidateTextSize: Float = 14f
    private var sideCandidateVerticalText = false
    private var sideCandidateColumnWidth = 0
    private var sideCandidatePanelWidth = 0
    private var sideCandidatePanelHeight = 0
    private var sideCandidateWrapLongText = false
    private var sideCandidateRightToLeft = false
    private var sideCandidateSpacingDp = SideCandidateSizing.DEFAULT_SPACING_DP
    private var sideCandidateVerticalSpacingDp = SideCandidateSizing.DEFAULT_VERTICAL_SPACING_DP
    private var candidateTextColor: Int? = null
    private var candidateDividerColor: Int? = null
    private var candidateDividerVerticalMarginDp: Int? = null
    private var candidateYomiTextSize: Float = AppPreference.DEFAULT_LIVE_CONVERSION_CANDIDATE_YOMI_SIZE.toFloat()
    private var candidateYomiMode: String = AppPreference.CANDIDATE_YOMI_MODE_WHOLE
    private var showCandidateYomiForLiveConversion: Boolean = false
    private var showCharacterIndicators: Boolean = false
    private var showCharacterTypeLabels: Boolean = true
    private var characterStyles = CandidateIndicatorStyles()

    /** A side-panel presentation only; candidate strings and click actions stay unchanged. */
    internal fun setSideCandidateVerticalText(
        enabled: Boolean, columnWidth: Int = 0, panelHeight: Int = 0, panelWidth: Int = 0,
        wrapLongText: Boolean = false, rightToLeft: Boolean = false,
        spacingDp: Int = SideCandidateSizing.DEFAULT_SPACING_DP,
        verticalSpacingDp: Int = SideCandidateSizing.DEFAULT_VERTICAL_SPACING_DP,
    ) {
        val width = if (enabled) columnWidth else 0
        val height = if (enabled) panelHeight else 0
        val fullWidth = if (enabled) panelWidth else 0
        val spacing = if (enabled) spacingDp.coerceIn(0, SideCandidateSizing.MAX_SPACING_DP)
            else SideCandidateSizing.DEFAULT_SPACING_DP
        val verticalSpacing = if (enabled) verticalSpacingDp.coerceIn(0, SideCandidateSizing.MAX_VERTICAL_SPACING_DP)
            else SideCandidateSizing.DEFAULT_VERTICAL_SPACING_DP
        if (sideCandidateVerticalText == enabled && sideCandidateColumnWidth == width &&
            sideCandidatePanelHeight == height && sideCandidatePanelWidth == fullWidth &&
            sideCandidateWrapLongText == (enabled && wrapLongText) &&
            sideCandidateRightToLeft == (enabled && rightToLeft) && sideCandidateSpacingDp == spacing &&
            sideCandidateVerticalSpacingDp == verticalSpacing) return
        sideCandidateVerticalText = enabled
        sideCandidateColumnWidth = width
        sideCandidatePanelHeight = height
        sideCandidatePanelWidth = fullWidth
        sideCandidateWrapLongText = enabled && wrapLongText
        sideCandidateRightToLeft = enabled && rightToLeft
        sideCandidateSpacingDp = spacing
        sideCandidateVerticalSpacingDp = verticalSpacing
        val busy = attachedRecyclerViews.keys.firstOrNull { it.isComputingLayout }
        if (busy != null) busy.post { if (!released) notifyDataSetChanged() } else notifyDataSetChanged()
    }

    internal fun sideCandidateTextSizeSp(): Float =
        if (floatingPanelWidth > 0) candidateTextSize.coerceAtLeast(18f) else candidateTextSize

    fun setCharacterIndicatorStyles(styles: CandidateIndicatorStyles) {
        if (characterStyles == styles) return
        characterStyles = styles
        notifyDataSetChanged()
    }

    private var showDictionaryCandidateLabels: Boolean = false
    private val candidateItemColorState = CandidateItemColorState()
    private var feverCandidateBorders = false

    private var candidateEmptyDrawableColor: Int? = null
    private var candidateEmptyDrawableTextColor: Int? = null
    private var released: Boolean = false
    private var displayGeneration: Int = 0
    private var committedStartAnchorSignature: StartAnchorSignature? = null
    private var currentContent: CandidateStripContent = CandidateStripContent.Empty
    private var lastSubmittedDisplayItems: List<SuggestionDisplayItem> = emptyList()

    /** Independent split strip: share data and commands, never framework-owned inline Views. */
    fun mirrorSplitContentFrom(source: SuggestionAdapter) {
        clipboardText = source.clipboardText
        clipboardBitmap = source.clipboardBitmap
        undoText = source.undoText
        redoText = source.redoText
        isReconvertEnabled = source.isReconvertEnabled
        isUndoEnabled = source.isUndoEnabled
        isRedoEnabled = source.isRedoEnabled
        isPasteEnabled = source.isPasteEnabled
        isClipboardDescriptionShow = source.isClipboardDescriptionShow
        shortcutItems = source.shortcutItems
        showIntegratedShortcutItems = source.showIntegratedShortcutItems
        showIntegratedShortcutEntry = source.showIntegratedShortcutEntry
        integratedShortcutEntryExpanded = source.integratedShortcutEntryExpanded
        shortcutIconColor = source.shortcutIconColor
        inlineSuggestionIconBackgroundTint = source.inlineSuggestionIconBackgroundTint
        activeShortcutTypes = source.activeShortcutTypes
        incognitoIconDrawable = source.incognitoIconDrawable
        candidateYomiTextSize = source.candidateYomiTextSize
        candidateYomiMode = source.candidateYomiMode
        candidateTextSize = source.candidateTextSize
        candidateTextColor = source.candidateTextColor
        feverCandidateBorders = source.feverCandidateBorders
        candidateDividerColor = source.candidateDividerColor
        candidateDividerVerticalMarginDp = source.candidateDividerVerticalMarginDp
        showCandidateYomiForLiveConversion = source.showCandidateYomiForLiveConversion
        setShowDictionaryCandidateLabels(source.showDictionaryCandidateLabels)
        setShowCharacterTypeLabels(source.showCharacterTypeLabels)
        setShowCharacterIndicators(source.showCharacterIndicators)
        setCharacterIndicatorStyles(source.characterStyles)
        candidateEmptyDrawableColor = source.candidateEmptyDrawableColor
        candidateEmptyDrawableTextColor = source.candidateEmptyDrawableTextColor
        showCustomTab = false
        candidateItemColorState.setColors(source.candidateItemColorState.backgroundColor,
            source.candidateItemColorState.pressedBackgroundColor, source.candidateItemColorState.cornerRadiusDp)
        onItemClickListener = { a, b -> source.onItemClickListener?.invoke(a, b) }
        onItemLongClickListener = { a, b -> source.onItemLongClickListener?.invoke(a, b) }
        onItemHelperIconClickListener = { a -> source.onItemHelperIconClickListener?.invoke(a) }
        onItemHelperIconLongClickListener = { a -> source.onItemHelperIconLongClickListener?.invoke(a) }
        onShortcutItemClickListener = { a -> source.onShortcutItemClickListener?.invoke(a) }
        onShortcutEntryClickListener = { a -> source.onShortcutEntryClickListener?.invoke(a) }
        onShortcutMenuClickListener = if (source.onShortcutMenuClickListener != null) {
            { view -> source.onShortcutMenuClickListener?.invoke(view) }
        } else null
        onZeroQueryCandidateClickListener = { a -> source.onZeroQueryCandidateClickListener?.invoke(a) }
        onZeroQueryCloseClickListener = { source.onZeroQueryCloseClickListener?.invoke() }
        onShowSoftKeyboardClick = { source.onShowSoftKeyboardClick?.invoke() }
        mirrorSplitRowFrom(source)
        updateHighlightPosition(source.highlightedPosition, source.editBarColors)
    }

    internal fun mirrorSplitRowFrom(source: SuggestionAdapter) {
        val content = if (source.currentContent is CandidateStripContent.CustomLayoutPicker)
            CandidateStripContent.Empty else source.currentContent
        submitContent(
            content,
            InlineSuggestionStripState(),
            keepRowWhileTyping = source.showingRetainedCandidates && !source.retainedForPendingZeroQuery,
            retainRowForPendingZeroQuery = source.retainedForPendingZeroQuery,
        )
    }

    fun setOnItemClickListener(onItemClick: (Candidate, Int) -> Unit) {
        this.onItemClickListener = onItemClick
    }

    fun setOnItemLongClickListener(onItemLongClick: (Candidate, Int) -> Unit) {
        this.onItemLongClickListener = onItemLongClick
    }

    fun setOnItemHelperIconClickListener(onItemHelperIconClickListener: (HelperIcon) -> Unit) {
        this.onItemHelperIconClickListener = onItemHelperIconClickListener
    }

    fun setOnItemHelperIconLongClickListener(onItemHelperIconLongClickListener: (HelperIcon) -> Unit) {
        this.onItemHelperIconLongClickListener = onItemHelperIconLongClickListener
    }

    fun setOnCustomLayoutItemClickListener(listener: (Int) -> Unit) {
        this.onCustomLayoutItemClickListener = listener
    }

    fun setOnShortcutItemClickListener(listener: (ShortcutType) -> Unit) {
        this.onShortcutItemClickListener = listener
    }

    fun setOnShortcutEntryClickListener(listener: (View) -> Unit) {
        this.onShortcutEntryClickListener = listener
    }

    fun setOnShortcutMenuClickListener(listener: (View) -> Unit) {
        val insert = onShortcutMenuClickListener == null
        onShortcutMenuClickListener = listener
        if (insert) rebuildDisplayItems()
    }

    fun setOnInlineSuggestionToggleClickListener(listener: () -> Unit) {
        this.onInlineSuggestionToggleClickListener = listener
    }

    fun setOnZeroQueryCandidateClickListener(listener: (Candidate) -> Unit) {
        this.onZeroQueryCandidateClickListener = listener
    }

    fun setOnZeroQueryCloseClickListener(listener: () -> Unit) {
        this.onZeroQueryCloseClickListener = listener
    }

    fun setOnPhysicalKeyboardListener(listener: () -> Unit) {
        this.onShowSoftKeyboardClick = listener
    }

    fun release() {
        cancelStripFrame()
        attachedRecyclerViews.keys.toList().forEach { recyclerView ->
            CandidateReadingViewport.release(recyclerView)
            stripTouchGuards.remove(recyclerView)?.let(recyclerView::removeOnItemTouchListener)
            detachInlineSuggestionViews(recyclerView)
            attachedRecyclerViews.remove(recyclerView)?.let(recyclerView::removeItemDecoration)
            inlineScrollListeners.remove(recyclerView)?.let(recyclerView::removeOnScrollListener)
            recyclerViewLayoutListeners.remove(recyclerView)?.let {
                recyclerView.removeOnLayoutChangeListener(it)
            }
            originalClipToPadding.remove(recyclerView)?.let {
                recyclerView.clipToPadding = it
            }
            originalRecyclerViewPadding.remove(recyclerView)?.let { padding ->
                recyclerView.setPadding(padding.left, padding.top, padding.right, padding.bottom)
            }
        }
        attachedRecyclerViews.clear()
        inlineScrollListeners.clear()
        recyclerViewLayoutListeners.clear()
        originalClipToPadding.clear()
        originalRecyclerViewPadding.clear()
        inlineSuggestionStripState.views.forEach { view ->
            inlineViewLayoutListeners.remove(view)?.let(view::removeOnLayoutChangeListener)
            view.clipBounds = null
            (view.parent as? ViewGroup)?.removeView(view)
        }
        inlineViewLayoutListeners.clear()
        inlineSuggestionStripState = InlineSuggestionStripState()
        released = true
        syncDisplayItems = syncDisplayItems?.map { item ->
            when (item) {
                is SuggestionDisplayItem.ClipboardPreviewItem ->
                    item.copy(state = item.state.copy(clipboardBitmap = null))

                is SuggestionDisplayItem.QuickActionsItem ->
                    item.copy(state = item.state.copy(incognitoIconDrawable = null))

                else -> item
            }
        }
        lastSubmittedDisplayItems = emptyList()
        currentContent = CandidateStripContent.Empty
        retainedForPendingZeroQuery = false
        clipboardBitmap = null
        onItemClickListener = null
        onItemLongClickListener = null
        onItemHelperIconClickListener = null
        onItemHelperIconLongClickListener = null
        onCustomLayoutItemClickListener = null
        onShortcutItemClickListener = null
        onShortcutEntryClickListener = null
        onShortcutMenuClickListener = null
        onInlineSuggestionToggleClickListener = null
        onZeroQueryCandidateClickListener = null
        onZeroQueryCloseClickListener = null
        onShowSoftKeyboardClick = null
        onListUpdated = null
        onStartAnchoredContentCommitted = null
        incognitoIconDrawable = null
        adapterScope.cancel()
    }

    private fun rebuildDisplayItemsIfNotRetained() {
        if (!showingRetainedCandidates) {
            rebuildDisplayItems()
        }
    }

    /**
     * ★新しい関数: シークレットモードのアイコンを設定します。
     * Drawableがnullでなければアイコンを表示し、nullなら非表示にします。
     */
    fun setIncognitoIcon(
        drawable: android.graphics.drawable.Drawable?,
        rebuild: Boolean = true,
    ) {
        if (incognitoIconDrawable === drawable) return
        this.incognitoIconDrawable = drawable
        if (rebuild) {
            rebuildDisplayItemsIfNotRetained()
        }
    }

    fun setUndoEnabled(enabled: Boolean) {
        if (isUndoEnabled == enabled) return
        isUndoEnabled = enabled
        rebuildDisplayItemsIfNotRetained()
    }

    fun setPasteEnabled(enabled: Boolean) {
        if (isPasteEnabled == enabled) return
        isPasteEnabled = enabled
        rebuildDisplayItemsIfNotRetained()
    }

    fun setRedoEnabled(enabled: Boolean) {
        if (isRedoEnabled == enabled) return
        isRedoEnabled = enabled
        rebuildDisplayItemsIfNotRetained()
    }

    fun setReconvertEnabled(enabled: Boolean) {
        if (isReconvertEnabled == enabled) return
        isReconvertEnabled = enabled
        rebuildDisplayItemsIfNotRetained()
    }

    fun setClipboardDescriptionTextVisibility(visibility: Boolean) {
        if (isClipboardDescriptionShow == visibility) return
        isClipboardDescriptionShow = visibility
        rebuildDisplayItemsIfNotRetained()
    }

    /**
     * テキストのクリップボードプレビューを設定します。
     * このとき、画像のプレビューはクリアされます。
     */
    fun setClipboardPreview(text: String) {
        if (clipboardText == text && clipboardBitmap == null) return
        clipboardText = text
        clipboardBitmap = null // ★追加: テキスト設定時に画像はクリア
        rebuildDisplayItemsIfNotRetained()
    }

    /**
     * ★新しい関数: 画像のクリップボードプレビューを設定します。
     * このとき、テキストのプレビューはクリアされます。
     */
    fun setClipboardImagePreview(bitmap: Bitmap?) {
        if (clipboardBitmap == bitmap && clipboardText.isEmpty()) return
        clipboardBitmap = bitmap
        clipboardText = "" // 画像設定時にテキストはクリア
        rebuildDisplayItemsIfNotRetained()
    }

    fun isShowingClipboardPreviewForEmptyState(): Boolean {
        return (currentContent as? CandidateStripContent.EmptyState)?.clipboardPreview != null
    }

    fun isShowingCustomLayoutPicker(): Boolean {
        return currentContent is CandidateStripContent.CustomLayoutPicker
    }

    fun setShortcutItems(items: List<ShortcutType>) {
        val shouldCollapseExpandedEntry = items.isEmpty() && integratedShortcutEntryExpanded
        if (shortcutItems == items && !shouldCollapseExpandedEntry) return
        shortcutItems = items
        if (items.isEmpty()) {
            integratedShortcutEntryExpanded = false
        }
        rebuildDisplayItemsIfNotRetained()
    }

    fun setIntegratedShortcutItemsVisibility(visible: Boolean) {
        val shouldCollapseExpandedEntry = visible && integratedShortcutEntryExpanded
        if (showIntegratedShortcutItems == visible && !shouldCollapseExpandedEntry) return
        showIntegratedShortcutItems = visible
        if (visible) {
            integratedShortcutEntryExpanded = false
        }
        rebuildDisplayItemsIfNotRetained()
    }

    fun setIntegratedShortcutEntryVisibility(visible: Boolean) {
        val shouldCollapseExpandedEntry = !visible && integratedShortcutEntryExpanded
        if (showIntegratedShortcutEntry == visible && !shouldCollapseExpandedEntry) return
        showIntegratedShortcutEntry = visible
        if (!visible) {
            integratedShortcutEntryExpanded = false
        }
        rebuildDisplayItemsIfNotRetained()
    }

    fun setIntegratedShortcutEntryExpanded(expanded: Boolean) {
        val normalizedExpanded =
            expanded &&
                    showIntegratedShortcutEntry &&
                    shortcutItems.isNotEmpty()
        if (integratedShortcutEntryExpanded == normalizedExpanded) return
        integratedShortcutEntryExpanded = normalizedExpanded
        rebuildDisplayItems()
    }

    fun toggleIntegratedShortcutEntryExpansion() {
        setIntegratedShortcutEntryExpanded(!integratedShortcutEntryExpanded)
    }

    fun setShortcutIconColor(color: Int?) {
        if (shortcutIconColor == color) return
        shortcutIconColor = color
        if (showIntegratedShortcutItems || showIntegratedShortcutEntry ||
            SuggestionDisplayItem.ShortcutMenuItem in displayItems
        ) {
            notifyItemRangeChanged(0, itemCount)
        }
    }

    fun setActiveShortcutTypes(activeTypes: Set<ShortcutType>) {
        if (activeShortcutTypes == activeTypes) return
        val oldActive = activeShortcutTypes
        activeShortcutTypes = activeTypes
        (oldActive union activeTypes).forEach { type ->
            notifyShortcutItemChanged(type)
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


    fun setUndoPreviewText(text: String) {
        if (undoText == text) return
        undoText = text
        rebuildDisplayItemsIfNotRetained()
    }

    fun setRedoPreviewText(text: String) {
        if (redoText == text) return
        redoText = text
        rebuildDisplayItemsIfNotRetained()
    }

    fun updateState(mode: TenKeyQWERTYMode, layouts: List<CustomKeyboardLayout>) {
        val needsFullRefresh = (currentMode != mode) || (customLayouts != layouts)
        currentMode = mode
        customLayouts = layouts
        if (needsFullRefresh) {
            rebuildDisplayItems()
        }
    }

    fun updateCustomTabVisibility(visibility: Boolean) {
        if (showCustomTab == visibility) return
        showCustomTab = visibility
        rebuildDisplayItemsIfNotRetained()
    }

    private var candidateSuggestions: List<Candidate> = emptyList()
    private val displayItemCallback = object : DiffUtil.ItemCallback<SuggestionDisplayItem>() {
        override fun areItemsTheSame(
            oldItem: SuggestionDisplayItem,
            newItem: SuggestionDisplayItem
        ): Boolean {
            return when {
                oldItem is SuggestionDisplayItem.CandidateItem &&
                        newItem is SuggestionDisplayItem.CandidateItem ->
                    // Candidate rows are positional slots. The RecyclerView has no move
                    // animation, and onBindViewHolder installs the current candidate click
                    // listener, so a changed candidate at the same slot is a content change.
                    // Treating its text/type as identity made every keystroke look like a set
                    // of removals and insertions to DiffUtil.
                    oldItem.candidateIndex == newItem.candidateIndex

                oldItem is SuggestionDisplayItem.SelectionActionItem &&
                        newItem is SuggestionDisplayItem.SelectionActionItem ->
                    oldItem.candidateIndex == newItem.candidateIndex

                oldItem is SuggestionDisplayItem.ZeroQueryCloseItem &&
                        newItem is SuggestionDisplayItem.ZeroQueryCloseItem -> true

                oldItem is SuggestionDisplayItem.ZeroQueryCandidateItem &&
                        newItem is SuggestionDisplayItem.ZeroQueryCandidateItem ->
                    oldItem.candidateIndex == newItem.candidateIndex

                oldItem is SuggestionDisplayItem.ZeroQueryToggleItem &&
                        newItem is SuggestionDisplayItem.ZeroQueryToggleItem -> true

                oldItem is SuggestionDisplayItem.ZeroQueryNormalCandidateItem &&
                        newItem is SuggestionDisplayItem.ZeroQueryNormalCandidateItem ->
                    oldItem.candidateIndex == newItem.candidateIndex

                oldItem is SuggestionDisplayItem.QuickActionsItem &&
                        newItem is SuggestionDisplayItem.QuickActionsItem -> true

                oldItem is SuggestionDisplayItem.ClipboardPreviewItem &&
                        newItem is SuggestionDisplayItem.ClipboardPreviewItem -> true

                oldItem is SuggestionDisplayItem.ShortcutEntryItem &&
                        newItem is SuggestionDisplayItem.ShortcutEntryItem -> true

                oldItem is SuggestionDisplayItem.ShortcutMenuItem &&
                        newItem is SuggestionDisplayItem.ShortcutMenuItem -> true

                oldItem is SuggestionDisplayItem.ShortcutItem &&
                        newItem is SuggestionDisplayItem.ShortcutItem ->
                    oldItem.shortcutType == newItem.shortcutType

                oldItem is SuggestionDisplayItem.InlineSuggestionToggleItem &&
                        newItem is SuggestionDisplayItem.InlineSuggestionToggleItem -> true

                oldItem is SuggestionDisplayItem.InlineSuggestionItem &&
                        newItem is SuggestionDisplayItem.InlineSuggestionItem ->
                    oldItem.view === newItem.view

                oldItem is SuggestionDisplayItem.CustomLayoutItem &&
                        newItem is SuggestionDisplayItem.CustomLayoutItem ->
                    oldItem.layout.stableId == newItem.layout.stableId

                else -> false
            }
        }

        override fun areContentsTheSame(
            oldItem: SuggestionDisplayItem,
            newItem: SuggestionDisplayItem
        ): Boolean = oldItem == newItem
    }

    private val displayListUpdateCallback = object : ListUpdateCallback {
        override fun onInserted(position: Int, count: Int) {
            if (!released && syncDisplayItems == null) notifyItemRangeInserted(position, count)
        }

        override fun onRemoved(position: Int, count: Int) {
            if (!released && syncDisplayItems == null) notifyItemRangeRemoved(position, count)
        }

        override fun onMoved(fromPosition: Int, toPosition: Int) {
            if (!released && syncDisplayItems == null) notifyItemMoved(fromPosition, toPosition)
        }

        override fun onChanged(position: Int, count: Int, payload: Any?) {
            if (!released && syncDisplayItems == null) notifyItemRangeChanged(position, count, payload)
        }
    }

    private var syncDisplayItems: List<SuggestionDisplayItem>? = null

    private val differ = AsyncListDiffer(
        displayListUpdateCallback,
        AsyncDifferConfig.Builder(displayItemCallback)
            .setBackgroundThreadExecutor { command ->
                backgroundDiffExecutor.execute {
                    measureDebugSection("SuggestionAdapter.DiffUtil.calculateDiff") {
                        command.run()
                    }
                }
            }
            .build()
    )

    private val displayItems: List<SuggestionDisplayItem>
        get() = syncDisplayItems ?: differ.currentList

    var suggestions: List<Candidate>
        get() = candidateSuggestions
        set(value) {
            traceDebugSection("SuggestionAdapter.suggestions.set") {
                if (candidateSuggestions == value) return

                submitContent(
                    if (value.isEmpty()) {
                        CandidateStripContent.Empty
                    } else if (value.all { it.isSelectionActionCandidate() }) {
                        CandidateStripContent.SelectionActions(
                            actions = value,
                            showShortcutEntry = false
                        )
                    } else {
                        CandidateStripContent.Candidates(
                            candidates = value
                        )
                    },
                    onCommitted = {
                        onListUpdated?.invoke()
                    }
                )
            }
        }

    private var highlightedPosition: Int = RecyclerView.NO_POSITION
    private var editBarColors: CandidatePanelColors? = null
    internal var retainedForPendingZeroQuery: Boolean = false
        private set

    init {
        val initialItems = buildDisplayItems()
        lastSubmittedDisplayItems = initialItems
        syncDisplayItems = initialItems
    }

    fun submitContent(content: CandidateStripContent) {
        submitContent(content, inlineSuggestionStripState)
    }

    internal fun submitContent(
        content: CandidateStripContent,
        inlineSuggestionState: InlineSuggestionStripState,
        commitInitialCandidates: Boolean = false,
        coalesceToolbarTransitions: Boolean = false,
        liveComposingText: String? = null,
        keepRowWhileTyping: Boolean = false,
        retainRowForPendingZeroQuery: Boolean = false,
    ) {
        val layoutModeChanged =
            CandidateStripLayoutPolicy.shouldUseLinearHorizontalLayout(currentContent) !=
                    CandidateStripLayoutPolicy.shouldUseLinearHorizontalLayout(content) ||
                    inlineSuggestionStripState.showInlineSuggestions !=
                    inlineSuggestionState.showInlineSuggestions
        val zeroQueryChanged =
            (currentContent as? CandidateStripContent.ZeroQuerySuggestions)?.candidates !=
                    (content as? CandidateStripContent.ZeroQuerySuggestions)?.candidates ||
                    (currentContent is CandidateStripContent.ZeroQuerySuggestions) !=
                    (content is CandidateStripContent.ZeroQuerySuggestions)
        val customLayoutPickerChanged =
            (currentContent is CandidateStripContent.CustomLayoutPicker) !=
                    (content is CandidateStripContent.CustomLayoutPicker)
        val nextCandidates = content.candidatesForClicks()
        submitContent(
            content = content,
            inlineSuggestionState = inlineSuggestionState,
            commitInitialCandidates = commitInitialCandidates,
            coalesceToolbarTransitions = coalesceToolbarTransitions,
            liveComposingText = liveComposingText,
            keepRowWhileTyping = keepRowWhileTyping,
            retainRowForPendingZeroQuery = retainRowForPendingZeroQuery,
            onCommitted = if (
                layoutModeChanged ||
                candidateSuggestions != nextCandidates ||
                zeroQueryChanged ||
                customLayoutPickerChanged
            ) {
                { onListUpdated?.invoke() }
            } else {
                null
            }
        )
    }

    private fun submitContent(
        content: CandidateStripContent,
        inlineSuggestionState: InlineSuggestionStripState = this.inlineSuggestionStripState,
        commitInitialCandidates: Boolean = false,
        coalesceToolbarTransitions: Boolean = false,
        liveComposingText: String? = null,
        keepRowWhileTyping: Boolean = false,
        retainRowForPendingZeroQuery: Boolean = false,
        onCommitted: (() -> Unit)?,
    ) {
        traceDebugSection("SuggestionAdapter.submitContent") {
            if (
                currentContent == content &&
                inlineSuggestionStripState == inlineSuggestionState
            ) {
                if (showingRetainedCandidates) {
                    val keepExisting = !commitInitialCandidates &&
                        !isInlineSuggestionStripShown() &&
                        when {
                            retainRowForPendingZeroQuery &&
                                (content is CandidateStripContent.EmptyState || content is CandidateStripContent.Empty) ->
                                canRetainCandidateStrip() && hasSubmittedRetainableRow()

                            keepRowWhileTyping && content is CandidateStripContent.AwaitingCandidates ->
                                canRetainCandidateStrip() && canKeepRow(liveComposingText, keepRowWhileTyping = true)

                            !retainRowForPendingZeroQuery && content is CandidateStripContent.AwaitingCandidates ->
                                coalesceToolbarTransitions && canBatchStripUpdates() &&
                                    canKeepRow(liveComposingText, keepRowWhileTyping = false)

                            else -> false
                        }
                    if (keepExisting) {
                        retainedForPendingZeroQuery = retainRowForPendingZeroQuery &&
                            content !is CandidateStripContent.AwaitingCandidates
                        invalidateStripPresses()
                    } else {
                        onComposingTextWritten()
                    }
                }
                if (!coalesceToolbarTransitions || commitInitialCandidates) flushStripFrame()
                return
            }
            val previousInlineViews = inlineSuggestionStripState.views
            val canBatch = coalesceToolbarTransitions && !commitInitialCandidates &&
                previousInlineViews.isEmpty() && inlineSuggestionState.views.isEmpty() &&
                canBatchStripUpdates()
            val coalesce = canBatch && isPlainToolbarTransition(currentContent, content)
            val retainingForZeroQuery = retainRowForPendingZeroQuery &&
                (content is CandidateStripContent.EmptyState || content is CandidateStripContent.Empty)
            // Autofill keeps its views while the user has switched back to normal candidates.
            val canRetainRow = !commitInitialCandidates &&
                !isInlineSuggestionStripShown() && !inlineSuggestionState.showInlineSuggestions &&
                if (keepRowWhileTyping || retainingForZeroQuery) canRetainCandidateStrip() else canBatch
            val previousToggle = when (val previous = currentContent) {
                is CandidateStripContent.Candidates -> previous.inlineSuggestionToggle
                is CandidateStripContent.ZeroQuerySuggestions -> previous.inlineSuggestionToggle
                is CandidateStripContent.AwaitingCandidates ->
                    if (showingRetainedCandidates) previous.inlineSuggestionToggle else null
                is CandidateStripContent.EmptyState ->
                    if (retainedForPendingZeroQuery) previous.inlineSuggestionToggle else null
                else -> null
            }
            val hadCandidateRow = currentContent is CandidateStripContent.Candidates ||
                showingRetainedCandidates ||
                ((keepRowWhileTyping || retainingForZeroQuery) &&
                    currentContent is CandidateStripContent.ZeroQuerySuggestions)
            val contentToggle = when (content) {
                is CandidateStripContent.AwaitingCandidates -> content.inlineSuggestionToggle
                is CandidateStripContent.EmptyState -> content.inlineSuggestionToggle
                else -> null
            }
            val inlineToggleCompatible = when {
                retainingForZeroQuery -> hadCandidateRow && contentToggle == previousToggle
                keepRowWhileTyping -> content is CandidateStripContent.AwaitingCandidates &&
                    hadCandidateRow &&
                    content.inlineSuggestionToggle == previousToggle
                else -> content is CandidateStripContent.AwaitingCandidates &&
                    content.inlineSuggestionToggle == null
            }
            // Only retain the rendered items. The list used for actions is cleared below.
            val keepRow = canRetainRow && hadCandidateRow &&
                inlineToggleCompatible &&
                if (retainingForZeroQuery) {
                    hasSubmittedRetainableRow()
                } else {
                    canKeepRow(liveComposingText, keepRowWhileTyping)
                }
            if (coalesce || keepRow || showingRetainedCandidates || pendingStripCommit != null) {
                invalidateStripPresses()
            } else if (currentContent is CandidateStripContent.AwaitingCandidates ||
                content is CandidateStripContent.AwaitingCandidates
            ) stripTransition++
            // The next keystroke can arrive before the frame containing the last
            // editor write. Let that frame draw its matching list, but immediately
            // revoke every action on it, including Space and accessibility clicks.
            currentContent = content
            inlineSuggestionStripState = inlineSuggestionState
            retainedForPendingZeroQuery = keepRow && retainingForZeroQuery
            if (previousInlineViews.isNotEmpty()) {
                val activeInlineViews = inlineSuggestionState.views
                for (oldView in previousInlineViews) {
                    if (activeInlineViews.none { it === oldView }) {
                        inlineViewLayoutListeners.remove(oldView)?.let(oldView::removeOnLayoutChangeListener)
                        oldView.clipBounds = null
                    }
                }
            }
            candidateSuggestions = content.candidatesForClicks()
            if (keepRow) return
            if (!coalesce) updateInlineSuggestionRecyclerViews()
            rebuildDisplayItems(onCommitted, coalesce)
        }
    }

    private fun submittedFirstCandidate(): String? =
        lastSubmittedDisplayItems.firstNotNullOfOrNull {
            (it as? SuggestionDisplayItem.CandidateItem)?.candidate?.string
        }

    private fun hasSubmittedRetainableRow(): Boolean =
        lastSubmittedDisplayItems.any {
            it is SuggestionDisplayItem.CandidateItem ||
                it is SuggestionDisplayItem.ZeroQueryNormalCandidateItem ||
                it is SuggestionDisplayItem.ZeroQueryCandidateItem
        }

    private fun canRetainCandidateStrip(): Boolean =
        syncDisplayItems != null &&
            attachedRecyclerViews.keys.any { it.isAttachedToWindow && it.isShown }

    private fun canKeepRow(liveText: String?, keepRowWhileTyping: Boolean): Boolean {
        if (keepRowWhileTyping) {
            return hasSubmittedRetainableRow() && canRetainCandidateStrip()
        }
        val first = submittedFirstCandidate() ?: return false
        if (liveText.isNullOrEmpty() || liveText != first) return false
        val strip = attachedRecyclerViews.keys.singleOrNull() ?: return false
        return !strip.canScrollTowardStart()
    }

    internal val showingRetainedCandidates: Boolean
        get() = (currentContent is CandidateStripContent.AwaitingCandidates ||
            retainedForPendingZeroQuery) && hasSubmittedRetainableRow()

    // A new editor write supersedes the visible row even if conversion has no
    // result yet. A real list submitted in this frame replaces the toolbar as usual.
    internal fun onComposingTextWritten() {
        if (!showingRetainedCandidates) return
        retainedForPendingZeroQuery = false
        rebuildDisplayItems({ onListUpdated?.invoke() }, coalesce = canBatchStripUpdates())
    }

    internal fun invalidateStripPresses() {
        stripTransition++
        // Reused holders keep their View's long-press timer, even when no further
        // MotionEvent reaches the strip before the timeout.
        for ((strip, guard) in stripTouchGuards) {
            strip.cancelPendingInputEvents()
            guard.cancelPress()
        }
    }

    private fun isPlainToolbarTransition(from: CandidateStripContent, to: CandidateStripContent): Boolean {
        fun CandidateStripContent.isToolbar() = this is CandidateStripContent.AwaitingCandidates &&
            shortcutItems.isNotEmpty() && inlineSuggestionToggle == null
        fun CandidateStripContent.isCandidates() = this is CandidateStripContent.Candidates &&
            candidates.isNotEmpty() && inlineSuggestionToggle == null
        return (from.isToolbar() && to.isCandidates()) || (from.isCandidates() && to.isToolbar())
    }

    private fun RecyclerView.canScrollTowardStart(): Boolean {
        if (layoutDirection != View.LAYOUT_DIRECTION_RTL) return canScrollHorizontally(-1)
        // View.canScrollHorizontally(1) reports false one pixel short of the RTL start.
        return canScrollHorizontally(1) ||
            (layoutManager?.findViewByPosition(0)?.right ?: 0) > width - paddingRight
    }

    private fun canBatchStripUpdates(): Boolean {
        val strip = attachedRecyclerViews.keys.singleOrNull() ?: return false
        val manager = strip.layoutManager
        return syncDisplayItems != null && strip.isAttachedToWindow && strip.isShown &&
            manager is LinearLayoutManager && manager !is GridLayoutManager &&
            manager.orientation == RecyclerView.HORIZONTAL && strip.scrollState == RecyclerView.SCROLL_STATE_IDLE
    }

    // Only the RecyclerView diff waits for the animation phase. Space and click guards
    // already use the latest suggestions, submitted items and touch generation.
    private var pendingStripCommit: (() -> Unit)? = null
    private val stripFrame = Choreographer.FrameCallback {
        val commit = pendingStripCommit
        pendingStripCommit = null
        commit?.invoke()
    }

    private fun cancelStripFrame() {
        if (pendingStripCommit == null) return
        Choreographer.getInstance().removeFrameCallback(stripFrame)
        pendingStripCommit = null
    }

    private fun flushStripFrame() {
        val commit = pendingStripCommit ?: return
        cancelStripFrame()
        commit()
    }

    private fun rebuildDisplayItems(
        onCommitted: (() -> Unit)? = null,
        coalesce: Boolean = false,
    ) {
        if (released) return
        retainedForPendingZeroQuery = false

        measureDebugSection("SuggestionAdapter.rebuildDisplayItems") {
            val newItems = buildDisplayItems()
            // differ.currentList is the last committed list, not necessarily the latest submitted
            // list. Comparing against it can drop A in a rapid A -> B -> A transition while the
            // diff for B is still pending, allowing the stale B result to become visible.
            if (lastSubmittedDisplayItems == newItems) {
                // A retained row can be scrolled while waiting for the same results to return.
                if (currentContent is CandidateStripContent.Candidates && syncDisplayItems == lastSubmittedDisplayItems) {
                    notifyIfScrolled(onCommitted)
                }
                // Ending composition can replace waiting with an identical idle shortcut row.
                if (!coalesce) flushStripFrame()
                return@measureDebugSection
            }
            // Ranking can replace a candidate under a finger without passing through
            // AwaitingCandidates. Cancel that gesture before its holder is rebound.
            if (stripTouchGuards.any { (strip, guard) -> guard.pressedCandidateChanged(strip, newItems) }) {
                invalidateStripPresses()
            }
            lastSubmittedDisplayItems = newItems

            val newStartAnchorSignature = startAnchorSignatureFor(newItems)
            val generation = ++displayGeneration
            if (coalesce && syncDisplayItems != newItems) {
                if (pendingStripCommit == null) Choreographer.getInstance().postFrameCallback(stripFrame)
                pendingStripCommit = {
                    if (!released && generation == displayGeneration) {
                        // Reject a gesture begun on the previous surface during this frame.
                        invalidateStripPresses()
                        commitSyncItems(newItems, newStartAnchorSignature, generation, onCommitted)
                    }
                }
                return@measureDebugSection
            }
            cancelStripFrame()
            if (shouldCommitSynchronously(currentContent, newItems)) {
                commitSyncItems(newItems, newStartAnchorSignature, generation, onCommitted)
                return@measureDebugSection
            }
            val previousSync = syncDisplayItems
            if (previousSync != null) {
                syncDisplayItems = null
                if (previousSync.isNotEmpty()) {
                    notifyItemRangeRemoved(0, previousSync.size)
                }
            }
            differ.submitList(newItems) {
                if (released || generation != displayGeneration) return@submitList
                val previousStartAnchorSignature = committedStartAnchorSignature
                committedStartAnchorSignature = newStartAnchorSignature
                onCommitted?.invoke()
                if (released || generation != displayGeneration) return@submitList
                if (
                    newStartAnchorSignature != null &&
                    previousStartAnchorSignature != newStartAnchorSignature
                ) {
                    onStartAnchoredContentCommitted?.invoke()
                }
            }
        }
    }

    private fun notifyIfScrolled(onCommitted: (() -> Unit)?) {
        if (onCommitted == null) return
        if (attachedRecyclerViews.keys.any { it.canScrollTowardStart() }) onCommitted()
    }

    private fun commitSyncItems(
        newItems: List<SuggestionDisplayItem>,
        signature: StartAnchorSignature?,
        generation: Int,
        onCommitted: (() -> Unit)?,
    ) {
        val previous = syncDisplayItems
        if (previous == newItems) {
            // Keep a scrolled strip's return-to-start behavior without relaying out an unchanged row.
            notifyIfScrolled(onCommitted)
            return
        }
        if (previous != null) {
            syncDisplayItems = newItems
            dispatchSyncDisplayItemUpdates(previous, newItems)
        } else {
            // Cancel any pending background diff before installing the synchronous items.
            differ.submitList(null)
            syncDisplayItems = newItems
            if (newItems.isNotEmpty()) notifyItemRangeInserted(0, newItems.size)
        }
        if (released || generation != displayGeneration) return
        val previousSignature = committedStartAnchorSignature
        committedStartAnchorSignature = signature
        onCommitted?.invoke()
        if (released || generation != displayGeneration) return
        if (signature != null && previousSignature != signature) onStartAnchoredContentCommitted?.invoke()
    }

    private fun shouldCommitSynchronously(
        content: CandidateStripContent,
        items: List<SuggestionDisplayItem>,
    ): Boolean = !(
        inlineSuggestionStripState.showInlineSuggestions &&
            inlineSuggestionStripState.views.isNotEmpty()
    )

    private fun dispatchSyncDisplayItemUpdates(
        oldItems: List<SuggestionDisplayItem>,
        newItems: List<SuggestionDisplayItem>,
    ) {
        // Keep synchronous strips in the current frame. Rebind changed runs while item
        // identities line up, including candidate slots following an inline toggle.
        val commonSize = minOf(oldItems.size, newItems.size)
        var prefix = 0
        var runStart = -1
        while (prefix < commonSize) {
            val oldItem = oldItems[prefix]
            val newItem = newItems[prefix]
            if (!displayItemCallback.areItemsTheSame(oldItem, newItem)) break
            if (!displayItemCallback.areContentsTheSame(oldItem, newItem)) {
                if (runStart < 0) runStart = prefix
            } else if (runStart >= 0) {
                notifyItemRangeChanged(runStart, prefix - runStart)
                runStart = -1
            }
            prefix++
        }
        if (runStart >= 0) {
            notifyItemRangeChanged(runStart, prefix - runStart)
        }

        // Keep unchanged trailing shortcuts when leading actions appear or disappear.
        // Shifted positional candidates/actions need a fresh bind because their styling depends on position.
        var oldEnd = oldItems.size
        var newEnd = newItems.size
        while (oldEnd > prefix && newEnd > prefix) {
            val oldItem = oldItems[oldEnd - 1]
            if (oldItem is SuggestionDisplayItem.CandidateItem ||
                oldItem is SuggestionDisplayItem.ZeroQueryCandidateItem ||
                oldItem is SuggestionDisplayItem.ZeroQueryNormalCandidateItem ||
                oldItem is SuggestionDisplayItem.SelectionActionItem ||
                oldItem != newItems[newEnd - 1]
            ) break
            oldEnd--
            newEnd--
        }
        if (oldEnd > prefix) notifyItemRangeRemoved(prefix, oldEnd - prefix)
        if (newEnd > prefix) notifyItemRangeInserted(prefix, newEnd - prefix)
    }

    private fun buildDisplayItems(): List<SuggestionDisplayItem> {
        if (
            inlineSuggestionStripState.showInlineSuggestions &&
            inlineSuggestionStripState.views.isNotEmpty()
        ) {
            return buildInlineSuggestionItems()
        }
        return when (val content = currentContent) {
            is CandidateStripContent.Candidates -> buildCandidateItems(content)
            is CandidateStripContent.AwaitingCandidates -> buildList {
                content.inlineSuggestionToggle?.let { add(SuggestionDisplayItem.InlineSuggestionToggleItem(it)) }
                content.shortcutItems.forEach { add(SuggestionDisplayItem.ShortcutItem(it)) }
            }
            is CandidateStripContent.SelectionActions -> buildSelectionActionItems(content)
            is CandidateStripContent.ZeroQuerySuggestions -> buildZeroQueryItems(content)
            is CandidateStripContent.CustomLayoutPicker -> buildCustomLayoutItems(content)
            is CandidateStripContent.ExpandedShortcutEntry -> buildExpandedShortcutEntryItems(
                content
            )

            is CandidateStripContent.EmptyState -> buildEmptyStateItems(content)
            CandidateStripContent.Empty -> emptyList()
        }
    }

    private fun buildInlineSuggestionItems(): List<SuggestionDisplayItem> = buildList {
        inlineSuggestionStripState.toggle?.let { toggle ->
            add(SuggestionDisplayItem.InlineSuggestionToggleItem(toggle))
        }
        inlineSuggestionStripState.views.forEachIndexed { index, view ->
            add(SuggestionDisplayItem.InlineSuggestionItem(view, index))
        }
    }

    private fun buildCandidateItems(
        content: CandidateStripContent.Candidates
    ): List<SuggestionDisplayItem> =
        buildList {
            content.inlineSuggestionToggle?.let { toggle ->
                add(SuggestionDisplayItem.InlineSuggestionToggleItem(toggle))
            }
            content.candidates.forEachIndexed { index, candidate ->
                add(SuggestionDisplayItem.CandidateItem(candidate, index))
            }
        }

    private fun buildZeroQueryItems(
        content: CandidateStripContent.ZeroQuerySuggestions
    ): List<SuggestionDisplayItem> =
        buildList {
            content.inlineSuggestionToggle?.let { toggle ->
                add(SuggestionDisplayItem.InlineSuggestionToggleItem(toggle))
            }
            if (content.useNormalCandidateStyle) {
                if (content.showToggle) {
                    add(SuggestionDisplayItem.ZeroQueryToggleItem(zeroQueryVisible = true))
                }
                content.candidates.forEachIndexed { index, candidate ->
                    add(SuggestionDisplayItem.ZeroQueryNormalCandidateItem(candidate, index))
                }
            } else {
                if (content.showToggle) {
                    add(SuggestionDisplayItem.ZeroQueryCloseItem)
                }
                content.candidates.forEachIndexed { index, candidate ->
                    add(SuggestionDisplayItem.ZeroQueryCandidateItem(candidate, index))
                }
            }
        }

    private fun buildSelectionActionItems(
        content: CandidateStripContent.SelectionActions
    ): List<SuggestionDisplayItem> =
        buildList {
            content.inlineSuggestionToggle?.let { toggle ->
                add(SuggestionDisplayItem.InlineSuggestionToggleItem(toggle))
            }
            if (content.showShortcutEntry) {
                add(SuggestionDisplayItem.ShortcutEntryItem)
            }
            content.actions.forEachIndexed { index, candidate ->
                add(SuggestionDisplayItem.SelectionActionItem(candidate, index))
            }
        }

    private fun buildCustomLayoutItems(
        content: CandidateStripContent.CustomLayoutPicker
    ): List<SuggestionDisplayItem> = buildList {
        content.inlineSuggestionToggle?.let { toggle ->
            add(SuggestionDisplayItem.InlineSuggestionToggleItem(toggle))
        }
        content.layouts.forEachIndexed { index, layout ->
            add(SuggestionDisplayItem.CustomLayoutItem(layout, index))
        }
    }

    private fun buildEmptyStateItems(
        content: CandidateStripContent.EmptyState
    ): List<SuggestionDisplayItem> =
        buildList {
            content.inlineSuggestionToggle?.let { toggle ->
                add(SuggestionDisplayItem.InlineSuggestionToggleItem(toggle))
            }
            if (content.showZeroQueryToggle) {
                if (content.useNormalZeroQueryToggleIcon) {
                    add(SuggestionDisplayItem.ZeroQueryToggleItem(zeroQueryVisible = false))
                } else {
                    add(SuggestionDisplayItem.ZeroQueryCloseItem)
                }
            }
            if (content.showShortcutEntry) {
                add(SuggestionDisplayItem.ShortcutEntryItem)
            }
            if (content.showIntegratedShortcuts && onShortcutMenuClickListener != null) {
                add(SuggestionDisplayItem.ShortcutMenuItem)
            }
            val quickActionsState = QuickActionsState(
                undoEnabled = content.quickActions.undoEnabled,
                redoEnabled = content.quickActions.redoEnabled,
                reconvertEnabled = content.quickActions.reconvertEnabled,
                undoText = content.quickActions.undoText,
                redoText = content.quickActions.redoText,
                incognitoIconDrawable = incognitoIconDrawable.takeIf {
                    content.quickActions.incognitoVisible
                }
            )
            if (content.quickActions.hasAnyAction) {
                add(SuggestionDisplayItem.QuickActionsItem(quickActionsState))
            }
            content.clipboardPreview?.let { preview ->
                val leadingOccupiedWidthDp =
                    (if (content.inlineSuggestionToggle != null) INLINE_SUGGESTION_TOGGLE_WIDTH_DP else 0) +
                        (if (content.showShortcutEntry) SHORTCUT_ENTRY_WIDTH_DP else 0)
                add(
                    SuggestionDisplayItem.ClipboardPreviewItem(
                        ClipboardPreviewState(
                            pasteEnabled = true,
                            clipboardDescriptionShown = preview.descriptionShown,
                            clipboardText = preview.text,
                            clipboardBitmap = preview.bitmap,
                            centerInStrip = content.shouldCenterClipboardPreview(),
                            offsetForLeadingShortcutEntry =
                                content.shouldOffsetCenteredClipboardPreview(),
                            addInlineStartMargin = content.shouldAddClipboardPreviewStartMargin(),
                            leadingOccupiedWidthDp = leadingOccupiedWidthDp,
                        )
                    )
                )
            }
            if (content.showIntegratedShortcuts) {
                content.shortcutItems.forEach { shortcutType ->
                    add(SuggestionDisplayItem.ShortcutItem(shortcutType))
                }
            }
        }

    private fun buildExpandedShortcutEntryItems(
        content: CandidateStripContent.ExpandedShortcutEntry
    ): List<SuggestionDisplayItem> =
        buildList {
            content.inlineSuggestionToggle?.let { toggle ->
                add(SuggestionDisplayItem.InlineSuggestionToggleItem(toggle))
            }
            add(SuggestionDisplayItem.ShortcutEntryItem)
            if (onShortcutMenuClickListener != null) add(SuggestionDisplayItem.ShortcutMenuItem)
            content.shortcutItems.forEach { shortcutType ->
                add(SuggestionDisplayItem.ShortcutItem(shortcutType))
            }
        }

    private fun CandidateStripContent.candidatesForClicks(): List<Candidate> {
        return when (this) {
            is CandidateStripContent.Candidates -> candidates
            is CandidateStripContent.SelectionActions -> actions
            else -> emptyList()
        }
    }

    internal fun buildDisplayItemKindsForTesting(): List<SuggestionDisplayItemKind> {
        return buildDisplayItems().map { it.kind() }
    }

    internal fun isInlineSuggestionStripShown(): Boolean {
        return inlineSuggestionStripState.showInlineSuggestions &&
            inlineSuggestionStripState.views.isNotEmpty()
    }

    internal fun buildZeroQueryDisplayTextsForTesting(): List<String> {
        return buildDisplayItems().mapNotNull { item ->
            when (item) {
                SuggestionDisplayItem.ZeroQueryCloseItem -> "[ ... ]"
                is SuggestionDisplayItem.ZeroQueryCandidateItem -> item.candidate.string
                else -> null
            }
        }
    }

    internal fun buildClickCandidatesForTesting(): List<Candidate> {
        return currentContent.candidatesForClicks()
    }

    internal fun buildStartAnchorSignatureForTesting(): StartAnchorSignature? {
        return startAnchorSignatureFor(buildDisplayItems())
    }

    internal fun isStartAnchoredContentExpected(): Boolean {
        return startAnchorSignatureFor(buildDisplayItems()) != null
    }

    internal fun buildClipboardPreviewCenterInStripFlagsForTesting(): List<Boolean> {
        return buildDisplayItems()
            .filterIsInstance<SuggestionDisplayItem.ClipboardPreviewItem>()
            .map { it.state.centerInStrip }
    }

    internal fun buildClipboardPreviewOffsetForLeadingShortcutEntryFlagsForTesting(): List<Boolean> {
        return buildDisplayItems()
            .filterIsInstance<SuggestionDisplayItem.ClipboardPreviewItem>()
            .map { it.state.offsetForLeadingShortcutEntry }
    }

    internal fun buildClipboardPreviewInlineStartMarginFlagsForTesting(): List<Boolean> {
        return buildDisplayItems()
            .filterIsInstance<SuggestionDisplayItem.ClipboardPreviewItem>()
            .map { it.state.addInlineStartMargin }
    }

    private fun currentQuickActionsState(): QuickActionsState =
        QuickActionsState(
            undoEnabled = isUndoEnabled,
            redoEnabled = isRedoEnabled,
            reconvertEnabled = isReconvertEnabled,
            undoText = undoText,
            redoText = redoText,
            incognitoIconDrawable = incognitoIconDrawable,
        )

    private fun currentClipboardPreviewState(
        centerInStrip: Boolean
    ): ClipboardPreviewState =
        ClipboardPreviewState(
            pasteEnabled = isPasteEnabled,
            clipboardDescriptionShown = isClipboardDescriptionShow,
            clipboardText = clipboardText,
            clipboardBitmap = clipboardBitmap,
            centerInStrip = centerInStrip,
            offsetForLeadingShortcutEntry = false,
            addInlineStartMargin = false,
        )

    private fun SuggestionDisplayItem.kind(): SuggestionDisplayItemKind =
        when (this) {
            is SuggestionDisplayItem.CandidateItem ->
                SuggestionDisplayItemKind.CandidateItem

            is SuggestionDisplayItem.SelectionActionItem ->
                SuggestionDisplayItemKind.SelectionActionItem

            is SuggestionDisplayItem.InlineSuggestionToggleItem ->
                SuggestionDisplayItemKind.InlineSuggestionToggleItem

            is SuggestionDisplayItem.InlineSuggestionItem ->
                SuggestionDisplayItemKind.InlineSuggestionItem

            SuggestionDisplayItem.ZeroQueryCloseItem ->
                SuggestionDisplayItemKind.ZeroQueryCloseItem

            is SuggestionDisplayItem.ZeroQueryCandidateItem ->
                SuggestionDisplayItemKind.ZeroQueryCandidateItem

            is SuggestionDisplayItem.ZeroQueryToggleItem ->
                SuggestionDisplayItemKind.ZeroQueryToggleItem

            is SuggestionDisplayItem.ZeroQueryNormalCandidateItem ->
                SuggestionDisplayItemKind.ZeroQueryNormalCandidateItem

            is SuggestionDisplayItem.QuickActionsItem ->
                SuggestionDisplayItemKind.QuickActionsItem

            is SuggestionDisplayItem.ClipboardPreviewItem ->
                SuggestionDisplayItemKind.ClipboardPreviewItem

            SuggestionDisplayItem.ShortcutEntryItem ->
                SuggestionDisplayItemKind.ShortcutEntryItem

            SuggestionDisplayItem.ShortcutMenuItem ->
                SuggestionDisplayItemKind.ShortcutMenuItem

            is SuggestionDisplayItem.ShortcutItem ->
                SuggestionDisplayItemKind.ShortcutItem

            is SuggestionDisplayItem.CustomLayoutItem ->
                SuggestionDisplayItemKind.CustomLayoutItem
        }

    private fun startAnchorSignatureFor(items: List<SuggestionDisplayItem>): StartAnchorSignature? {
        val visibleItems = items.filter {
            it !is SuggestionDisplayItem.ZeroQueryCloseItem &&
                it !is SuggestionDisplayItem.ZeroQueryToggleItem &&
                it !is SuggestionDisplayItem.ShortcutMenuItem
        }
        return when (val first = visibleItems.firstOrNull()) {
            is SuggestionDisplayItem.QuickActionsItem ->
                StartAnchorSignature(
                    role = StartAnchorRole.QuickActions,
                    quickActions = QuickActionsVisibilitySignature(
                        incognitoVisible = first.state.incognitoIconDrawable != null,
                        undoVisible = first.state.undoEnabled,
                        redoVisible = first.state.redoEnabled,
                        reconvertVisible = first.state.reconvertEnabled
                    )
                )

            SuggestionDisplayItem.ShortcutEntryItem ->
                StartAnchorSignature(
                    role = if (currentContent is CandidateStripContent.ExpandedShortcutEntry) {
                        StartAnchorRole.ExpandedShortcutEntry
                    } else {
                        StartAnchorRole.ShortcutEntry
                    }
                )

            is SuggestionDisplayItem.ShortcutItem ->
                StartAnchorSignature(role = StartAnchorRole.ShortcutItems)

            is SuggestionDisplayItem.ClipboardPreviewItem ->
                StartAnchorSignature(role = StartAnchorRole.ClipboardPreview)

            is SuggestionDisplayItem.InlineSuggestionToggleItem -> {
                val trailing = visibleItems.getOrNull(1)
                val trailingSignature = when (trailing) {
                    is SuggestionDisplayItem.QuickActionsItem ->
                        StartAnchorSignature(
                            role = StartAnchorRole.InlineSuggestionToggle,
                            quickActions = QuickActionsVisibilitySignature(
                                incognitoVisible = trailing.state.incognitoIconDrawable != null,
                                undoVisible = trailing.state.undoEnabled,
                                redoVisible = trailing.state.redoEnabled,
                                reconvertVisible = trailing.state.reconvertEnabled,
                            ),
                            trailingRole = StartAnchorRole.QuickActions,
                        )

                    SuggestionDisplayItem.ShortcutEntryItem ->
                        StartAnchorSignature(
                            role = StartAnchorRole.InlineSuggestionToggle,
                            trailingRole = if (currentContent is CandidateStripContent.ExpandedShortcutEntry) {
                                StartAnchorRole.ExpandedShortcutEntry
                            } else {
                                StartAnchorRole.ShortcutEntry
                            },
                        )

                    is SuggestionDisplayItem.ShortcutItem ->
                        StartAnchorSignature(
                            role = StartAnchorRole.InlineSuggestionToggle,
                            trailingRole = StartAnchorRole.ShortcutItems,
                        )

                    is SuggestionDisplayItem.ClipboardPreviewItem ->
                        StartAnchorSignature(
                            role = StartAnchorRole.InlineSuggestionToggle,
                            trailingRole = StartAnchorRole.ClipboardPreview,
                        )

                    else ->
                        StartAnchorSignature(role = StartAnchorRole.InlineSuggestionToggle)
                }
                trailingSignature
            }

            else -> null
        }
    }

    internal data class VerticalCandidateState(
        val maxLines: Int, val ellipsize: android.text.TextUtils.TruncateAt?, val gravity: Int,
        val alignment: Int, val contentDescription: CharSequence?, val itemWidth: Int, val itemHeight: Int,
        val itemMinHeight: Int, val itemMinWidth: Int,
        val dividerVisibility: Int?,
        var columns: VerticalCandidateColumns? = null,
    )

    internal data class VerticalCandidateColumns(
        val parent: ViewGroup, val wrapper: LinearLayout, val index: Int,
        val textLayoutParams: ViewGroup.LayoutParams,
    )

    inner class SuggestionViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        internal var boundCandidate: Candidate? = null
        val formulaView: FormulaView = itemView.findViewById(R.id.suggestion_item_formula_view)
        val text: MaterialTextView = itemView.findViewById(R.id.suggestion_item_text_view)
        val yomiText: MaterialTextView = itemView.findViewById(R.id.suggestion_item_yomi_text_view)
        val typeText: MaterialTextView = itemView.findViewById(R.id.suggestion_item_type_text_view)
        internal var verticalState: VerticalCandidateState? = null
    }

    inner class SelectionActionViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val badgeText: MaterialTextView = itemView.findViewById(R.id.suggestion_gemma_action_badge)
        val actionText: MaterialTextView = itemView.findViewById(R.id.suggestion_gemma_action_text)
    }

    inner class InlineSuggestionToggleViewHolder(itemView: View) :
        RecyclerView.ViewHolder(itemView) {
        val badgeText: MaterialTextView =
            itemView.findViewById(R.id.suggestion_inline_toggle_badge)
        val badgeIcon: ImageView = itemView.findViewById(R.id.suggestion_inline_toggle_icon)
    }

    inner class InlineSuggestionViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val container: FrameLayout = itemView as FrameLayout
        var inlineView: View? = null
    }

    inner class ZeroQueryViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val text: MaterialTextView = itemView.findViewById(R.id.zero_query_item_text_view)
        internal var verticalState: VerticalCandidateState? = null
    }

    inner class ZeroQueryToggleViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val icon: ImageView = itemView.findViewById(R.id.suggestion_zero_query_toggle_icon)
        val divider: View = itemView.findViewById(R.id.suggestion_zero_query_toggle_divider)
    }

    inner class QuickActionsViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val undoIconParent: ConstraintLayout? = itemView.findViewById(R.id.undo_icon_parent)
        val undoImageView: ImageView? = itemView.findViewById(R.id.imageView)
        val undoIcon: MaterialTextView? = itemView.findViewById(R.id.undo_icon)
        val redoIconParent: ConstraintLayout? = itemView.findViewById(R.id.redo_icon_parent)
        val redoImageView: ImageView? = itemView.findViewById(R.id.redo_image_view)
        val redoIcon: MaterialTextView? = itemView.findViewById(R.id.redo_icon)
        val reconvertIconParent: ConstraintLayout? =
            itemView.findViewById(R.id.reconvert_icon_parent)
        val reconvertIcon: MaterialTextView? = itemView.findViewById(R.id.reconvert_icon)
        val reconvertImageView: ImageView? = itemView.findViewById(R.id.reconvert_image_view)
        val incognitoIcon: AppCompatImageButton? = itemView.findViewById(R.id.incognito_icon)
    }

    inner class ClipboardPreviewViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val pasteIconParent: ConstraintLayout? = itemView.findViewById(R.id.paste_icon_patent)
        val pasteIcon: ImageView? = itemView.findViewById(R.id.paste_icon)
        val clipboardPreviewText: MaterialTextView? =
            itemView.findViewById(R.id.clipboard_text_preview)
        val clipboardPreviewTextDescription: MaterialTextView? =
            itemView.findViewById(R.id.clipboard_preview_text_description)
    }

    inner class CustomLayoutViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val nameTextView: MaterialTextView = itemView.findViewById(R.id.custom_layout_name)
    }

    inner class ShortcutViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val imageView: ImageView = itemView.findViewById(R.id.item_image)
    }

    inner class ShortcutEntryViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val imageView: ImageView = itemView.findViewById(R.id.shortcut_entry_image)
    }

    private var floatingPanelColors: CandidatePanelColors? = null
    internal fun setFloatingPanelColors(colors: CandidatePanelColors) {
        if (floatingPanelColors == colors) return
        floatingPanelColors = colors
        if (floatingPanelWidth > 0) notifyDataSetChanged()
    }
    private var floatingPanelWidth = 0
    fun setFloatingPanelWidth(width: Int) {
        if (floatingPanelWidth == width) return
        floatingPanelWidth = width
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int {
        return viewTypeFor(displayItems[position]) + if (floatingPanelWidth > 0) FLOATING_VIEW_TYPE_OFFSET else 0
    }

    private fun viewTypeFor(item: SuggestionDisplayItem): Int {
        return when (item) {
            is SuggestionDisplayItem.CandidateItem,
            is SuggestionDisplayItem.ZeroQueryNormalCandidateItem -> VIEW_TYPE_SUGGESTION
            SuggestionDisplayItem.ZeroQueryCloseItem -> VIEW_TYPE_ZERO_QUERY_CLOSE
            is SuggestionDisplayItem.ZeroQueryCandidateItem -> VIEW_TYPE_ZERO_QUERY_CANDIDATE
            is SuggestionDisplayItem.ZeroQueryToggleItem -> VIEW_TYPE_ZERO_QUERY_TOGGLE
            is SuggestionDisplayItem.SelectionActionItem -> VIEW_TYPE_SELECTION_ACTION
            is SuggestionDisplayItem.InlineSuggestionToggleItem -> VIEW_TYPE_INLINE_TOGGLE
            is SuggestionDisplayItem.InlineSuggestionItem -> VIEW_TYPE_INLINE_SUGGESTION
            is SuggestionDisplayItem.QuickActionsItem -> VIEW_TYPE_EMPTY
            is SuggestionDisplayItem.ClipboardPreviewItem -> VIEW_TYPE_CLIPBOARD_PREVIEW
            SuggestionDisplayItem.ShortcutEntryItem,
            SuggestionDisplayItem.ShortcutMenuItem -> VIEW_TYPE_SHORTCUT_ENTRY
            is SuggestionDisplayItem.ShortcutItem -> VIEW_TYPE_SHORTCUT
            is SuggestionDisplayItem.CustomLayoutItem -> VIEW_TYPE_CUSTOM_LAYOUT_PICKER
        }
    }

    override fun getItemCount(): Int {
        return displayItems.size
    }

    // Preserve XML ColorStateLists so returning from a skin restores each role, including
    // badge and secondary text colors, rather than substituting one hard-coded color.
    private val originalTextColors = java.util.WeakHashMap<android.widget.TextView, android.content.res.ColorStateList>()
    private val originalImageTints = java.util.WeakHashMap<ImageView, android.content.res.ColorStateList?>()

    private fun visitAppearanceViews(view: View, capture: Boolean) {
        if (view is android.widget.TextView) {
            if (capture) originalTextColors[view] = view.textColors
            else originalTextColors[view]?.let(view::setTextColor)
        }
        if (view is ImageView) {
            if (capture) originalImageTints[view] = view.imageTintList
            else if (originalImageTints.containsKey(view) && view.imageTintList != originalImageTints[view]) {
                // Setting null on an already-untinted ImageView clears a vector's own XML tint.
                view.imageTintList = originalImageTints[view]
            }
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) visitAppearanceViews(view.getChildAt(index), capture)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val isDynamicColorEnable = DynamicColors.isDynamicColorAvailable()
        return when (viewType % FLOATING_VIEW_TYPE_OFFSET) {
            VIEW_TYPE_EMPTY -> {
                val emptyView = LayoutInflater.from(parent.context)
                    .inflate(R.layout.suggestion_quick_actions_item, parent, false)
                QuickActionsViewHolder(emptyView)
            }

            VIEW_TYPE_CLIPBOARD_PREVIEW -> {
                val clipboardPreviewView = LayoutInflater.from(parent.context)
                    .inflate(R.layout.suggestion_clipboard_preview_item, parent, false)
                ClipboardPreviewViewHolder(clipboardPreviewView)
            }

            VIEW_TYPE_CUSTOM_LAYOUT_PICKER -> {
                val customView = LayoutInflater.from(parent.context)
                    .inflate(R.layout.suggestion_custom_layout_item, parent, false)
                CustomLayoutViewHolder(customView)
            }

            VIEW_TYPE_ZERO_QUERY_CLOSE,
            VIEW_TYPE_ZERO_QUERY_CANDIDATE -> {
                val itemView = LayoutInflater.from(parent.context)
                    .inflate(R.layout.suggestion_zero_query_item, parent, false)
                itemView.setBackgroundResource(
                    if (isDynamicColorEnable) com.kazumaproject.core.R.drawable.recyclerview_item_bg_material else com.kazumaproject.core.R.drawable.recyclerview_item_bg
                )
                ZeroQueryViewHolder(itemView)
            }

            VIEW_TYPE_ZERO_QUERY_TOGGLE -> {
                val itemView = LayoutInflater.from(parent.context)
                    .inflate(R.layout.suggestion_zero_query_toggle_item, parent, false)
                ZeroQueryToggleViewHolder(itemView)
            }

            VIEW_TYPE_SUGGESTION -> {
                val itemView = LayoutInflater.from(parent.context)
                    .inflate(R.layout.suggestion_item, parent, false)
                itemView.setBackgroundResource(
                    if (isDynamicColorEnable) com.kazumaproject.core.R.drawable.recyclerview_item_bg_material else com.kazumaproject.core.R.drawable.recyclerview_item_bg
                )
                SuggestionViewHolder(itemView)
            }

            VIEW_TYPE_SELECTION_ACTION -> {
                val itemView = LayoutInflater.from(parent.context)
                    .inflate(R.layout.suggestion_gemma_action_item, parent, false)
                itemView.setBackgroundResource(
                    if (isDynamicColorEnable) com.kazumaproject.core.R.drawable.recyclerview_item_bg_material else com.kazumaproject.core.R.drawable.recyclerview_item_bg
                )
                SelectionActionViewHolder(itemView)
            }

            VIEW_TYPE_INLINE_TOGGLE -> {
                val itemView = LayoutInflater.from(parent.context)
                    .inflate(R.layout.suggestion_inline_toggle_item, parent, false)
                InlineSuggestionToggleViewHolder(itemView)
            }

            VIEW_TYPE_INLINE_SUGGESTION -> {
                val density = parent.resources.displayMetrics.density
                val itemView = FrameLayout(parent.context).apply {
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        (58 * density).toInt(),
                    )
                    clipChildren = true
                    clipToPadding = true
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                InlineSuggestionViewHolder(itemView)
            }

            VIEW_TYPE_SHORTCUT -> {
                val itemView = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_shortcut, parent, false)
                ShortcutViewHolder(itemView).apply {
                    if (onShortcutMenuClickListener != null) {
                        val margin = itemView.context.dpToPx(2)
                        (imageView.layoutParams as ViewGroup.MarginLayoutParams).apply {
                            marginStart = margin
                            marginEnd = margin
                        }
                    }
                }
            }

            VIEW_TYPE_SHORTCUT_ENTRY -> {
                val itemView = LayoutInflater.from(parent.context)
                    .inflate(R.layout.suggestion_shortcut_entry_item, parent, false)
                ShortcutEntryViewHolder(itemView)
            }

            else -> throw IllegalArgumentException("Unknown view type: $viewType")
    }.also {
        if (onShortcutMenuClickListener != null && floatingPanelWidth == 0 &&
            (it is ShortcutViewHolder || it is ShortcutEntryViewHolder)
        ) {
            // Keep the XML height on a normal strip, but fit the user-configured idle height.
            it.itemView.minimumHeight = it.itemView.layoutParams.height
            it.itemView.layoutParams.height = ViewGroup.LayoutParams.MATCH_PARENT
            if (it is ShortcutViewHolder) it.imageView.layoutParams.height = ViewGroup.LayoutParams.MATCH_PARENT
        }
        visitAppearanceViews(it.itemView, capture = true)
        applyKeyboardFont(it)
    }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = displayItems.getOrNull(position) ?: return
        restoreVerticalCandidate(holder)
        if (candidateTextColor == null) visitAppearanceViews(holder.itemView, capture = false)
        when (getItemViewType(position) % FLOATING_VIEW_TYPE_OFFSET) {
            VIEW_TYPE_EMPTY -> onBindQuickActionsViewHolder(
                holder as QuickActionsViewHolder,
                (item as SuggestionDisplayItem.QuickActionsItem).state,
            )

            VIEW_TYPE_CLIPBOARD_PREVIEW -> onBindClipboardPreviewViewHolder(
                holder as ClipboardPreviewViewHolder,
                (item as SuggestionDisplayItem.ClipboardPreviewItem).state,
            )

            VIEW_TYPE_SUGGESTION -> {
                val suggestionHolder = holder as SuggestionViewHolder
                val nextCandidate = (item as? SuggestionDisplayItem.CandidateItem)?.candidate
                if (suggestionHolder.boundCandidate != null && suggestionHolder.boundCandidate != nextCandidate) {
                    // ACTION_UP can post performClick for execution after this rebind.
                    suggestionHolder.itemView.cancelPendingInputEvents()
                }
                suggestionHolder.boundCandidate = nextCandidate
                when (item) {
                    is SuggestionDisplayItem.CandidateItem -> onBindSuggestionViewHolder(
                        suggestionHolder,
                        item,
                    )

                    is SuggestionDisplayItem.ZeroQueryNormalCandidateItem ->
                        onBindZeroQueryNormalCandidateViewHolder(
                            suggestionHolder,
                            item,
                        )

                    else -> Unit
                }
            }

            VIEW_TYPE_ZERO_QUERY_CLOSE -> onBindZeroQueryCloseViewHolder(
                holder as ZeroQueryViewHolder,
            )

            VIEW_TYPE_ZERO_QUERY_CANDIDATE -> onBindZeroQueryCandidateViewHolder(
                holder as ZeroQueryViewHolder,
                item as SuggestionDisplayItem.ZeroQueryCandidateItem,
            )

            VIEW_TYPE_ZERO_QUERY_TOGGLE -> onBindZeroQueryToggleViewHolder(
                holder as ZeroQueryToggleViewHolder,
                item as SuggestionDisplayItem.ZeroQueryToggleItem,
            )

            VIEW_TYPE_SELECTION_ACTION -> {
                onBindSelectionActionViewHolder(
                    holder as SelectionActionViewHolder,
                    item as SuggestionDisplayItem.SelectionActionItem,
                )
            }

            VIEW_TYPE_INLINE_TOGGLE -> onBindInlineSuggestionToggleViewHolder(
                holder as InlineSuggestionToggleViewHolder,
                item as SuggestionDisplayItem.InlineSuggestionToggleItem,
            )

            VIEW_TYPE_INLINE_SUGGESTION -> onBindInlineSuggestionViewHolder(
                holder as InlineSuggestionViewHolder,
                item as SuggestionDisplayItem.InlineSuggestionItem,
            )

            VIEW_TYPE_SHORTCUT -> onBindShortcutViewHolder(
                holder as ShortcutViewHolder,
                item as SuggestionDisplayItem.ShortcutItem,
            )

            VIEW_TYPE_SHORTCUT_ENTRY -> onBindShortcutEntryViewHolder(
                holder as ShortcutEntryViewHolder,
                item == SuggestionDisplayItem.ShortcutMenuItem,
            )

            VIEW_TYPE_CUSTOM_LAYOUT_PICKER -> onBindCustomLayoutViewHolder(
                holder as CustomLayoutViewHolder,
                item as SuggestionDisplayItem.CustomLayoutItem,
            )
        }
        applyKeyboardFont(holder)
        styleFloatingItem(holder, position)
        if (sideCandidateVerticalText) applyVerticalCandidate(holder, item)
    }

    private fun restoreVerticalCandidate(holder: RecyclerView.ViewHolder) {
        val state = when (holder) {
            is SuggestionViewHolder -> holder.verticalState.also { holder.verticalState = null }
            is ZeroQueryViewHolder -> holder.verticalState.also { holder.verticalState = null }
            else -> null
        } ?: return
        val text = when (holder) {
            is SuggestionViewHolder -> holder.text
            is ZeroQueryViewHolder -> holder.text
            else -> return
        }
        state.columns?.let { columns ->
            columns.wrapper.removeView(text)
            columns.parent.removeView(columns.wrapper)
            columns.parent.addView(text, columns.index.coerceAtMost(columns.parent.childCount), columns.textLayoutParams)
        }
        state.dividerVisibility?.let { holder.itemView.findViewById<View>(R.id.candidate_divider)?.visibility = it }
        text.maxLines = state.maxLines; text.ellipsize = state.ellipsize
        text.gravity = state.gravity; text.textAlignment = state.alignment
        text.contentDescription = state.contentDescription
        holder.itemView.minimumHeight = state.itemMinHeight
        holder.itemView.minimumWidth = state.itemMinWidth
        holder.itemView.layoutParams?.let { it.width = state.itemWidth; it.height = state.itemHeight; holder.itemView.layoutParams = it }
    }

    private fun applyVerticalCandidate(holder: RecyclerView.ViewHolder, item: SuggestionDisplayItem) {
        val candidate = when (item) {
            is SuggestionDisplayItem.CandidateItem -> item.candidate
            is SuggestionDisplayItem.ZeroQueryNormalCandidateItem -> item.candidate
            is SuggestionDisplayItem.ZeroQueryCandidateItem -> item.candidate
            else -> return
        }
        val text = when (holder) {
            is SuggestionViewHolder -> holder.text
            is ZeroQueryViewHolder -> holder.text
            else -> return
        }
        val root = holder.itemView
        val divider = root.findViewById<View>(R.id.candidate_divider)
        val state = VerticalCandidateState(text.maxLines, text.ellipsize, text.gravity,
            text.textAlignment, text.contentDescription, root.layoutParams?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT,
            root.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT,
            root.minimumHeight, root.minimumWidth, divider?.visibility)
        when (holder) {
            is SuggestionViewHolder -> holder.verticalState = state
            is ZeroQueryViewHolder -> holder.verticalState = state
        }
        divider?.visibility = View.GONE
        val spacing = (sideCandidateSpacingDp * root.resources.displayMetrics.density).toInt()
        val verticalSpacing = (sideCandidateVerticalSpacingDp * root.resources.displayMetrics.density).toInt()
        val availableHeight = (sideCandidatePanelHeight - verticalSpacing).coerceAtLeast(1)
        val availableTextHeight = (availableHeight - root.paddingTop - root.paddingBottom - verticalSpacing / 2).coerceAtLeast(1)
        // Rich presentations retain their own rendering and occupy a whole column.
        if (candidate.presentation != null) {
            if (sideCandidatePanelHeight > 0) root.minimumHeight = maxOf(state.itemMinHeight, availableHeight)
            root.minimumWidth = maxOf(state.itemMinWidth, sideCandidatePanelWidth)
            root.layoutParams?.let {
                if (sideCandidatePanelWidth > 0) it.width = sideCandidatePanelWidth
                it.height = ViewGroup.LayoutParams.WRAP_CONTENT
                root.layoutParams = it
            }
            return
        }
        val body = if (candidate.type == 15.toByte()) candidate.string.correctReading().first else candidate.string
        val verticalText = if (sideCandidateWrapLongText && sideCandidatePanelHeight > 0)
            verticalCandidateColumns(body, Int.MAX_VALUE).firstOrNull().orEmpty() else verticalCandidateText(body)
        val maxLines = if (sideCandidatePanelHeight > 0)
            verticalCandidateMaxLines(text, verticalText, availableTextHeight) else Int.MAX_VALUE
        val columns = if (sideCandidateWrapLongText && sideCandidatePanelHeight > 0) {
            verticalCandidateColumns(body, maxLines)
        } else emptyList()
        val formatted = if (columns.isNotEmpty()) columns.first() else
            ellipsizeVerticalLines(verticalText, maxLines)
        text.text = formatted
        text.maxLines = maxLines
        text.ellipsize = if (sideCandidatePanelHeight > 0 && !sideCandidateWrapLongText) android.text.TextUtils.TruncateAt.END else null
        text.gravity = Gravity.CENTER; text.textAlignment = View.TEXT_ALIGNMENT_CENTER
        var description = body
        if (text is CandidateCharacterTextView) {
            val selected = (item as? SuggestionDisplayItem.CandidateItem)?.candidateIndex == highlightedPosition
            text.setCharacterIndicators(formatted, showCharacterIndicators, selected = selected, styles = characterStyles)
            description = text.contentDescription?.toString()?.replace(formatted, body) ?: body
        }
        text.contentDescription = description
        var wrappedTextWidth = 0
        if (columns.size > 1) {
            val parent = text.parent as ViewGroup
            val index = parent.indexOfChild(text)
            val originalParams = text.layoutParams
            parent.removeView(text)
            val wrapper = LinearLayout(root.context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = if (sideCandidateRightToLeft) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                gravity = Gravity.TOP
            }
            parent.addView(wrapper, index, originalParams)
            state.columns = VerticalCandidateColumns(parent, wrapper, index, originalParams)
            val glyphWidth = columns.asSequence().flatMap { it.split('\n').asSequence() }
                .maxOfOrNull { text.paint.measureText(it) } ?: 0f
            val textWidth = kotlin.math.ceil(maxOf(text.textSize, glyphWidth) +
                text.compoundPaddingLeft + text.compoundPaddingRight + spacing).toInt().coerceAtLeast(1)
            wrappedTextWidth = (textWidth.toLong() * columns.size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            wrapper.addView(text, LinearLayout.LayoutParams(textWidth, ViewGroup.LayoutParams.WRAP_CONTENT))
            columns.drop(1).forEach { column ->
                val continuation = if (text is CandidateCharacterTextView) CandidateCharacterTextView(root.context)
                    else MaterialTextView(root.context)
                continuation.apply {
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, text.textSize)
                    typeface = text.typeface
                    setTextColor(text.textColors)
                    gravity = Gravity.CENTER
                    textAlignment = View.TEXT_ALIGNMENT_CENTER
                    this.maxLines = text.maxLines
                    ellipsize = null
                    this.text = column
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                if (continuation is CandidateCharacterTextView) {
                    val selected = (item as? SuggestionDisplayItem.CandidateItem)?.candidateIndex == highlightedPosition
                    continuation.setCharacterIndicators(column, showCharacterIndicators,
                        selected = selected, styles = characterStyles)
                }
                wrapper.addView(continuation, LinearLayout.LayoutParams(textWidth, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        if (holder is SuggestionViewHolder && holder.yomiText.isVisible) {
            // The horizontal ruby overlay cannot follow multiline text. Keep the reading
            // beside the vertical candidate instead of dropping it or drawing it incorrectly.
            val reading = holder.yomiText.text.toString()
            holder.yomiText.isVisible = false
            val label = holder.typeText.text.toString()
            val readingLines = if (sideCandidatePanelHeight > 0)
                (availableTextHeight / holder.typeText.lineHeight.coerceAtLeast(1) - 1).coerceAtLeast(1) else Int.MAX_VALUE
            val displayedReading = listOf(label, verticalCandidateText(reading)).filter { it.isNotEmpty() }.joinToString("\n")
            holder.typeText.text = ellipsizeVerticalLines(displayedReading, readingLines)
            holder.typeText.maxLines = readingLines
            holder.typeText.ellipsize = if (sideCandidatePanelHeight > 0) android.text.TextUtils.TruncateAt.END else null
            holder.typeText.contentDescription = listOf(label, reading).filter { it.isNotEmpty() }.joinToString(", ")
        }
        root.minimumHeight = maxOf(state.itemMinHeight, (48f * root.resources.displayMetrics.density).toInt())
        val columnWidth = maxOf(sideCandidateColumnWidth, (48f * root.resources.displayMetrics.density).toInt())
        val typeText = (holder as? SuggestionViewHolder)?.typeText
        val labelWidth = typeText?.takeIf { it.isVisible && it.text.isNotEmpty() }?.let { label ->
            val textWidth = label.text.toString().split('\n').maxOfOrNull { label.paint.measureText(it) } ?: 0f
            val margins = label.layoutParams as? ViewGroup.MarginLayoutParams
            kotlin.math.ceil(textWidth).toInt() + (margins?.marginStart ?: 0) + (margins?.marginEnd ?: 0)
        } ?: 0
        val itemWidth = if (columns.size > 1) maxOf(columnWidth,
            (wrappedTextWidth.toLong() + root.paddingLeft + root.paddingRight + labelWidth).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        else columnWidth
        root.minimumWidth = maxOf(state.itemMinWidth, itemWidth)
        root.layoutParams?.let {
            if (sideCandidateColumnWidth > 0) it.width = itemWidth
            it.height = ViewGroup.LayoutParams.WRAP_CONTENT
            root.layoutParams = it
        }
    }

    private fun styleFloatingItem(holder: RecyclerView.ViewHolder, position: Int) {
        if (floatingPanelWidth <= 0 || holder is InlineSuggestionViewHolder) return
        val root = holder.itemView
        val density = root.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val colors = floatingPanelColors ?: CandidatePanelColors.resolve(root.context)
        val ink = colors.text
        if (holder is ShortcutViewHolder || holder is ShortcutEntryViewHolder || holder is ZeroQueryToggleViewHolder) {
            if (holder is ZeroQueryToggleViewHolder) {
                holder.divider.isVisible = false
                holder.icon.imageTintList = android.content.res.ColorStateList.valueOf(colors.icon)
            }
            if (colors.cupertinoClassic) {
                root.background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(colors.pressed, 100)),
                    null,
                    android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT),
                )
                return
            }
            root.background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(colors.pressed, 100)),
                null, GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(android.graphics.Color.WHITE) })
            return
        }
        if (holder is QuickActionsViewHolder) {
            // Status icons and individually styled actions are not candidate chips.
            root.background = null
            return
        }
        val selected = if (editBarColors != null && holder is SuggestionViewHolder) {
            root.isSelected
        } else position == 0 && (holder is SuggestionViewHolder || holder is ZeroQueryViewHolder)
        val candidateText = when (holder) {
            is SuggestionViewHolder -> holder.text
            is ZeroQueryViewHolder -> holder.text
            else -> null
        }
        if (candidateText != null) {
            root.minimumHeight = dp(44)
            root.setPadding(dp(12), dp(8), dp(12), dp(8))
            root.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
            candidateText.text = candidateText.text.trim()
            candidateText.maxLines = Int.MAX_VALUE
            candidateText.maxWidth = (floatingPanelWidth - dp(64)).coerceAtLeast(dp(40))
            candidateText.textSize = candidateTextSize.coerceAtLeast(18f)
            candidateText.setTextColor(if (selected) colors.selectionText else ink)
            if (holder is SuggestionViewHolder) {
                holder.typeText.setTextColor(if (selected) colors.selectionText else ink)
                holder.yomiText.setTextColor(if (selected) colors.selectionText else ink)
                holder.formulaView.setFormulaTextColor(if (selected) colors.selectionText else ink)
                (holder.text as CandidateCharacterTextView).setCharacterIndicators(
                    candidateText.text.toString(), showCharacterIndicators && !holder.formulaView.isVisible,
                    selected = selected, styles = characterStyles
                )
            }
            root.findViewById<View>(R.id.candidate_divider)?.apply {
                visibility = if (colors.cupertinoClassic) View.VISIBLE else View.GONE
                if (colors.cupertinoClassic) setBackgroundColor(
                    com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome.dividerColor
                )
            }
        }
        val chip = GradientDrawable().apply {
            cornerRadius = if (colors.cupertinoClassic) 0f else dp(10).toFloat()
            setColor(if (selected) colors.selection else colors.candidate)
            if (!colors.cupertinoClassic) setStroke(dp(1), androidx.core.graphics.ColorUtils.setAlphaComponent(ink, 24))
        }
        root.background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(colors.pressed, 100)), chip, null)
    }

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        super.onViewAttachedToWindow(holder)
        if (holder is InlineSuggestionViewHolder) {
            holder.inlineView?.post { updateInlineSuggestionClipBounds(holder) }
        }
    }

    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        if (holder is InlineSuggestionViewHolder) {
            holder.inlineView
                ?.takeIf { it.parent === holder.container }
                ?.clipBounds = null
        }
        super.onViewDetachedFromWindow(holder)
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is InlineSuggestionViewHolder) {
            detachInlineSuggestionView(holder)
        }
        super.onViewRecycled(holder)
    }

    override fun onFailedToRecycleView(holder: RecyclerView.ViewHolder): Boolean {
        if (holder is InlineSuggestionViewHolder) {
            detachInlineSuggestionView(holder)
        }
        return super.onFailedToRecycleView(holder)
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        stripTouchGuards[recyclerView] = StripTouchGuard().also(recyclerView::addOnItemTouchListener)
        attachedRecyclerViews[recyclerView] = InlineSuggestionItemDecoration(
            edgeSpacing = (4 * recyclerView.resources.displayMetrics.density).toInt(),
            itemSpacing = (4 * recyclerView.resources.displayMetrics.density).toInt(),
        )
        inlineScrollListeners[recyclerView] = object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                updateInlineSuggestionClipBounds(recyclerView)
            }
        }.also(recyclerView::addOnScrollListener)
        originalClipToPadding[recyclerView] = recyclerView.clipToPadding
        originalRecyclerViewPadding[recyclerView] = Rect(
            recyclerView.paddingLeft,
            recyclerView.paddingTop,
            recyclerView.paddingRight,
            recyclerView.paddingBottom,
        )
        val layoutListener = View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft) {
                val first = recyclerView.getChildAt(0) as? CandidateReadingLayout
                if (first?.fitFirstCandidate == true) first.requestLayout()
            }
            if (bottom - top != oldBottom - oldTop && onShortcutMenuClickListener != null) {
                // Do not cache a compressed cell when the next strip has more room.
                for (index in 0 until recyclerView.childCount) {
                    val cell = recyclerView.getChildAt(index)
                    if (cell.height >= cell.minimumHeight) continue
                    val holder = recyclerView.getChildViewHolder(cell)
                    if (holder is ShortcutViewHolder || holder is ShortcutEntryViewHolder) cell.forceLayout()
                }
            }
            updateInlineSuggestionClipBounds(recyclerView)
        }
        recyclerViewLayoutListeners[recyclerView] = layoutListener
        recyclerView.addOnLayoutChangeListener(layoutListener)
        updateInlineSuggestionRecyclerViews()
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        val hasOtherAttachedStrip = attachedRecyclerViews.keys.any {
            it !== recyclerView && it.isAttachedToWindow && it.isShown
        }
        if (!hasOtherAttachedStrip) {
            onComposingTextWritten()
            flushStripFrame()
        }
        CandidateReadingViewport.release(recyclerView)
        stripTouchGuards.remove(recyclerView)?.let(recyclerView::removeOnItemTouchListener)
        detachInlineSuggestionViews(recyclerView)
        attachedRecyclerViews.remove(recyclerView)?.let(recyclerView::removeItemDecoration)
        inlineScrollListeners.remove(recyclerView)?.let(recyclerView::removeOnScrollListener)
        recyclerViewLayoutListeners.remove(recyclerView)?.let {
            recyclerView.removeOnLayoutChangeListener(it)
        }
        originalClipToPadding.remove(recyclerView)?.let { recyclerView.clipToPadding = it }
        originalRecyclerViewPadding.remove(recyclerView)?.let { padding ->
            recyclerView.setPadding(padding.left, padding.top, padding.right, padding.bottom)
        }
        super.onDetachedFromRecyclerView(recyclerView)
    }

    internal fun setBaseHorizontalPadding(
        recyclerView: RecyclerView,
        horizontalPaddingPx: Int,
    ) {
        val safePadding = horizontalPaddingPx.coerceAtLeast(0)
        val existing = originalRecyclerViewPadding[recyclerView]
        if (existing != null) {
            if (existing.left == safePadding && existing.right == safePadding) {
                if (
                    !isInlineSuggestionStripShown() &&
                    (recyclerView.paddingLeft != safePadding || recyclerView.paddingRight != safePadding)
                ) {
                    recyclerView.setPadding(
                        safePadding,
                        existing.top,
                        safePadding,
                        existing.bottom,
                    )
                }
                return
            }
            val updated = Rect(safePadding, existing.top, safePadding, existing.bottom)
            originalRecyclerViewPadding[recyclerView] = updated
            if (!isInlineSuggestionStripShown()) {
                recyclerView.setPadding(updated.left, updated.top, updated.right, updated.bottom)
            }
        } else if (recyclerView.paddingLeft != safePadding || recyclerView.paddingRight != safePadding) {
            recyclerView.setPadding(
                safePadding,
                recyclerView.paddingTop,
                safePadding,
                recyclerView.paddingBottom,
            )
        }
    }

    private fun updateInlineSuggestionRecyclerViews() {
        val showInline =
            inlineSuggestionStripState.showInlineSuggestions &&
                inlineSuggestionStripState.views.isNotEmpty()
        attachedRecyclerViews.forEach { (recyclerView, decoration) ->
            recyclerView.removeItemDecoration(decoration)
            if (showInline) {
                recyclerView.addItemDecoration(decoration)
                recyclerView.setPadding(0, 0, 0, 0)
                recyclerView.clipToPadding = true
                recyclerView.post { updateInlineSuggestionClipBounds(recyclerView) }
            } else {
                if (!sideCandidateVerticalText) {
                    originalRecyclerViewPadding[recyclerView]?.let { padding ->
                        recyclerView.setPadding(
                            padding.left,
                            padding.top,
                            padding.right,
                            padding.bottom,
                        )
                    }
                    recyclerView.clipToPadding = originalClipToPadding[recyclerView] ?: false
                }
            }
        }
    }

    private fun onBindInlineSuggestionViewHolder(
        holder: InlineSuggestionViewHolder,
        item: SuggestionDisplayItem.InlineSuggestionItem,
    ) {
        detachInlineSuggestionView(holder)
        val view = item.view
        inlineViewLayoutListeners.remove(view)?.let(view::removeOnLayoutChangeListener)
        (view.parent as? ViewGroup)?.removeView(view)
        val width = view.layoutParams?.width?.takeIf { it > 0 }
            ?: ViewGroup.LayoutParams.WRAP_CONTENT
        val height = view.layoutParams?.height?.takeIf { it > 0 }
            ?: ViewGroup.LayoutParams.WRAP_CONTENT
        holder.container.addView(
            view,
            FrameLayout.LayoutParams(width, height).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
            }
        )
        holder.inlineView = view
        val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            holder.itemView.post { updateInlineSuggestionClipBounds(holder) }
        }
        inlineViewLayoutListeners[view] = layoutListener
        view.addOnLayoutChangeListener(layoutListener)
        holder.itemView.contentDescription = null
        view.clipBounds = null
        holder.itemView.post { updateInlineSuggestionClipBounds(holder) }
    }

    private fun detachInlineSuggestionViews(recyclerView: RecyclerView) {
        for (index in 0 until recyclerView.childCount) {
            val holder = recyclerView.getChildViewHolder(recyclerView.getChildAt(index))
            if (holder is InlineSuggestionViewHolder) {
                detachInlineSuggestionView(holder)
            }
        }
    }

    private fun detachInlineSuggestionView(holder: InlineSuggestionViewHolder) {
        holder.inlineView?.let { view ->
            if (view.parent === holder.container) {
                inlineViewLayoutListeners.remove(view)?.let(view::removeOnLayoutChangeListener)
                view.clipBounds = null
            } else if (view.parent == null) {
                inlineViewLayoutListeners.remove(view)?.let(view::removeOnLayoutChangeListener)
                view.clipBounds = null
            }
        }
        holder.container.removeAllViews()
        holder.inlineView = null
    }

    private fun updateInlineSuggestionClipBounds(holder: InlineSuggestionViewHolder) {
        val view = holder.inlineView ?: return
        if (view.parent !== holder.container) return
        val recyclerView = holder.itemView.parent as? RecyclerView ?: return
        val recyclerLocation = IntArray(2)
        val viewLocation = IntArray(2)
        recyclerView.getLocationInWindow(recyclerLocation)
        view.getLocationInWindow(viewLocation)

        val viewportLeft = recyclerLocation[0] + recyclerView.paddingLeft
        val viewportTop = recyclerLocation[1] + recyclerView.paddingTop
        val viewportRight = recyclerLocation[0] + recyclerView.width - recyclerView.paddingRight
        val viewportBottom = recyclerLocation[1] + recyclerView.height - recyclerView.paddingBottom
        val clip = Rect(
            (viewportLeft - viewLocation[0]).coerceAtLeast(0),
            (viewportTop - viewLocation[1]).coerceAtLeast(0),
            (viewportRight - viewLocation[0]).coerceAtMost(view.width),
            (viewportBottom - viewLocation[1]).coerceAtMost(view.height),
        )
        if (clip.left >= clip.right || clip.top >= clip.bottom) {
            view.clipBounds = Rect(0, 0, 0, 0)
        } else {
            view.clipBounds = clip
        }
    }

    private fun updateInlineSuggestionClipBounds(recyclerView: RecyclerView) {
        for (index in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(index)
            (recyclerView.getChildViewHolder(child) as? InlineSuggestionViewHolder)?.let {
                updateInlineSuggestionClipBounds(it)
            }
        }
    }

    private fun onBindQuickActionsViewHolder(
        holder: QuickActionsViewHolder,
        state: QuickActionsState
    ) {
        val isDynamicColorEnable = DynamicColors.isDynamicColorAvailable()
        holder.apply {
            incognitoIcon?.apply {
                if (state.incognitoIconDrawable != null) {
                    visibility = View.VISIBLE
                    setImageDrawable(state.incognitoIconDrawable)
                } else {
                    visibility = View.GONE
                }
            }
            applyEmptyHelperIconColor(incognitoIcon)

            undoIcon?.apply {
                isVisible = state.undoEnabled
                isFocusable = false
                Timber.d("undo text: ${state.undoText}")
                debugPrintCodePoints(state.undoText)
                text = state.undoText
            }
            redoIcon?.apply {
                isVisible = state.redoEnabled
                isFocusable = false
                text = state.redoText
            }
            reconvertIcon?.apply {
                isVisible = state.reconvertEnabled
                isFocusable = false
            }

            applyEmptyHelperButtonStyle(
                parent = undoIconParent,
                text = undoIcon,
                icon = undoImageView,
                isDynamicColorEnable = isDynamicColorEnable,
            )
            applyEmptyHelperButtonStyle(
                parent = redoIconParent,
                text = redoIcon,
                icon = redoImageView,
                isDynamicColorEnable = isDynamicColorEnable,
            )
            applyEmptyHelperButtonStyle(
                parent = reconvertIconParent,
                text = reconvertIcon,
                icon = reconvertImageView,
                isDynamicColorEnable = isDynamicColorEnable,
            )

            undoIconParent?.apply {
                isVisible = state.undoEnabled
                setOnClickListener {
                    onItemHelperIconClickListener?.invoke(HelperIcon.UNDO)
                }
                setOnLongClickListener {
                    onItemHelperIconLongClickListener?.invoke(HelperIcon.UNDO)
                    true
                }
            }

            redoIconParent?.apply {
                isVisible = state.redoEnabled
                setOnClickListener {
                    onItemHelperIconClickListener?.invoke(HelperIcon.REDO)
                }
                setOnLongClickListener {
                    onItemHelperIconLongClickListener?.invoke(HelperIcon.REDO)
                    true
                }
            }

            reconvertIconParent?.apply {
                isVisible = state.reconvertEnabled
                setOnClickListener {
                    onItemHelperIconClickListener?.invoke(HelperIcon.RECONVERT)
                }
                setOnLongClickListener {
                    false
                }
            }
        }
    }

    private fun onBindClipboardPreviewViewHolder(
        holder: ClipboardPreviewViewHolder,
        state: ClipboardPreviewState
    ) {
        val isDynamicColorEnable = DynamicColors.isDynamicColorAvailable()
        Timber.d("SuggestionAdapter onBindClipboardPreviewViewHolder: ${state.clipboardText} ${state.pasteEnabled}")
        applyClipboardPreviewLayout(holder.itemView, state)
        holder.apply {
            pasteIconParent?.apply {
                isEnabled = state.pasteEnabled
                visibility = if (state.pasteEnabled) View.VISIBLE else View.GONE
                isFocusable = false
            }

            pasteIcon?.apply {
                if (state.clipboardBitmap != null) {
                    setImageBitmap(state.clipboardBitmap)
                    clearColorFilter()
                    scaleType = ImageView.ScaleType.CENTER_CROP
                } else {
                    setImageResource(com.kazumaproject.core.R.drawable.content_paste_24px)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                }
            }

            clipboardPreviewText?.text =
                if (state.clipboardBitmap == null) state.clipboardText else ""

            applyEmptyHelperButtonStyle(
                parent = pasteIconParent,
                text = clipboardPreviewText,
                icon = if (state.clipboardBitmap == null) pasteIcon else null,
                isDynamicColorEnable = isDynamicColorEnable,
            )
            applyEmptyHelperTextColor(clipboardPreviewTextDescription)
            clipboardPreviewTextDescription?.isVisible = state.clipboardDescriptionShown
            pasteIconParent?.apply {
                setOnClickListener {
                    onItemHelperIconClickListener?.invoke(HelperIcon.PASTE)
                }
                setOnLongClickListener {
                    onItemHelperIconLongClickListener?.invoke(HelperIcon.PASTE)
                    true
                }
            }
        }
    }

    private fun CandidateStripContent.EmptyState.shouldCenterClipboardPreview(): Boolean {
        return !quickActions.hasAnyAction &&
                !showIntegratedShortcuts &&
                !showZeroQueryToggle
    }

    private fun CandidateStripContent.EmptyState.shouldOffsetCenteredClipboardPreview(): Boolean {
        return shouldCenterClipboardPreview() && showShortcutEntry
    }

    private fun CandidateStripContent.EmptyState.shouldAddClipboardPreviewStartMargin(): Boolean {
        return !shouldCenterClipboardPreview() && (quickActions.hasAnyAction || showZeroQueryToggle)
    }

    private fun applyClipboardPreviewLayout(
        itemView: View,
        state: ClipboardPreviewState,
    ) {
        val density = itemView.resources.displayMetrics.density
        if (itemView.translationX != 0f) {
            itemView.translationX = 0f
        }
        val useSinglePassCenteredStrip =
            state.centerInStrip && floatingPanelWidth <= 0 && !sideCandidateVerticalText
        (itemView as? ClipboardPreviewContainerView)?.configureCenteredStripLayout(
            centerInStrip = useSinglePassCenteredStrip,
            leadingOccupiedWidthPx = (state.leadingOccupiedWidthDp * density).toInt(),
            minCenteredContentWidthPx = (MIN_CENTERED_CLIPBOARD_PREVIEW_WIDTH_DP * density).toInt(),
        )
        val targetWidth = if (state.centerInStrip) {
            ViewGroup.LayoutParams.MATCH_PARENT
        } else {
            ViewGroup.LayoutParams.WRAP_CONTENT
        }
        val targetStartMargin = if (!state.centerInStrip && state.addInlineStartMargin) {
            (density * 8f).toInt()
        } else {
            0
        }
        val currentLayoutParams = itemView.layoutParams ?: return
        var changed = false
        if (currentLayoutParams.width != targetWidth) {
            currentLayoutParams.width = targetWidth
            changed = true
        }
        if (
            currentLayoutParams is ViewGroup.MarginLayoutParams &&
            currentLayoutParams.marginStart != targetStartMargin
        ) {
            currentLayoutParams.marginStart = targetStartMargin
            changed = true
        }
        if (changed) {
            itemView.layoutParams = currentLayoutParams
        }
    }

    private fun applyEmptyHelperButtonStyle(
        parent: ConstraintLayout?,
        text: MaterialTextView?,
        icon: ImageView?,
        isDynamicColorEnable: Boolean,
    ) {
        applyEmptyHelperButtonBackground(parent, isDynamicColorEnable)
        applyEmptyHelperTextColor(text)
        applyEmptyHelperIconColor(icon)
    }

    private fun applyEmptyHelperIconColor(icon: ImageView?) {
        candidateEmptyDrawableTextColor?.let { color ->
            icon?.setColorFilter(color, PorterDuff.Mode.SRC_IN)
        } ?: icon?.clearColorFilter()
    }

    private fun applyEmptyHelperTextColor(text: MaterialTextView?) {
        text ?: return
        text.setTextColor(
            candidateEmptyDrawableTextColor ?: ContextCompat.getColor(
                text.context,
                com.kazumaproject.core.R.color.keyboard_icon_color,
            )
        )
    }

    private fun applyEmptyHelperButtonBackground(
        parent: ConstraintLayout?,
        isDynamicColorEnable: Boolean,
    ) {
        parent ?: return
        val customBackgroundColor = candidateEmptyDrawableColor
        if (customBackgroundColor != null) {
            parent.setBackgroundResource(com.kazumaproject.core.R.drawable.ten_keys_center_bg)
            parent.setDrawableSolidColor(customBackgroundColor)
            return
        }
        if (isDynamicColorEnable) {
            parent.setBackgroundResource(
                if (parent.context.isDarkThemeOn()) {
                    com.kazumaproject.core.R.drawable.ten_keys_side_bg_material
                } else {
                    com.kazumaproject.core.R.drawable.ten_keys_side_bg_material_light
                }
            )
        } else {
            parent.setBackgroundResource(com.kazumaproject.core.R.drawable.ten_keys_center_bg)
        }
    }

    private fun onBindShortcutViewHolder(
        holder: ShortcutViewHolder,
        item: SuggestionDisplayItem.ShortcutItem,
    ) {
        val shortcutType = item.shortcutType
        holder.imageView.apply {
            KeyboardFontGlyphDrawable.setImageResource(
                this,
                shortcutType.resolveShortcutIconResId(),
                keyboardFontSnapshot,
            )
            contentDescription = shortcutType.description
            shortcutIconColor?.let { color ->
                setColorFilter(color, PorterDuff.Mode.SRC_IN)
            } ?: clearColorFilter()
        }
        holder.itemView.contentDescription = shortcutType.description
        holder.itemView.setOnClickListener {
            val adapterPosition = holder.bindingAdapterPosition
            if (adapterPosition != RecyclerView.NO_POSITION) {
                val currentItem = displayItems.getOrNull(adapterPosition)
                if (currentItem == item && lastSubmittedDisplayItems.getOrNull(adapterPosition) == item) {
                    onShortcutItemClickListener?.invoke(item.shortcutType)
                }
            }
        }
    }

    private fun onBindShortcutEntryViewHolder(
        holder: ShortcutEntryViewHolder,
        menu: Boolean,
    ) {
        val cell = holder.itemView
        cell.layoutParams = cell.layoutParams.apply {
            width = cell.context.dpToPx(if (menu) 52 else SHORTCUT_ENTRY_WIDTH_DP)
        }
        if (menu) {
            holder.imageView.bindShortcutMenuButton(cell, shortcutIconColor)
            cell.setOnClickListener {
                val position = holder.bindingAdapterPosition
                if (displayItems.getOrNull(position) == SuggestionDisplayItem.ShortcutMenuItem &&
                    lastSubmittedDisplayItems.getOrNull(position) == SuggestionDisplayItem.ShortcutMenuItem
                ) {
                    onShortcutMenuClickListener?.invoke(it)
                }
            }
            return
        }
        holder.imageView.apply {
            background = null
            isDuplicateParentStateEnabled = false
            adjustViewBounds = false
            setPadding(0, 0, 0, 0)
            layoutParams = layoutParams.apply {
                width = context.dpToPx(48)
                height = width
            }
            setImageResource(R.drawable.more_horiz_24px)
            contentDescription = context.getString(R.string.shortcut_entry_content_description)
            shortcutIconColor?.let { color ->
                setColorFilter(color, PorterDuff.Mode.SRC_IN)
            } ?: clearColorFilter()
        }
        holder.itemView.contentDescription =
            holder.itemView.context.getString(R.string.shortcut_entry_content_description)
        holder.itemView.setOnClickListener {
            onShortcutEntryClickListener?.invoke(holder.itemView)
        }
    }

    private fun ShortcutType.resolveShortcutIconResId(): Int {
        return if (this in activeShortcutTypes) {
            activeIconResId ?: iconResId
        } else {
            iconResId
        }
    }

    private fun notifyShortcutItemChanged(shortcutType: ShortcutType) {
        val index = displayItems.indexOfFirst {
            it is SuggestionDisplayItem.ShortcutItem && it.shortcutType == shortcutType
        }
        if (index >= 0) {
            notifyItemChanged(index)
        }
    }

    fun setCandidateTextSize(size: Float) {
        if (candidateTextSize == size) return
        candidateTextSize = size
        notifyItemRangeChanged(0, itemCount)
    }

    fun setCandidateYomiTextSize(size: Float) {
        if (candidateYomiTextSize == size) return
        candidateYomiTextSize = size
        notifyItemRangeChanged(0, itemCount)
    }

    fun setCandidateYomiMode(mode: String) {
        if (candidateYomiMode == mode) return
        candidateYomiMode = mode
        notifyItemRangeChanged(0, itemCount)
    }

    fun setShowCandidateYomiForLiveConversion(enabled: Boolean) {
        if (showCandidateYomiForLiveConversion == enabled) return
        showCandidateYomiForLiveConversion = enabled
        notifyItemRangeChanged(0, itemCount)
    }

    fun setShowCharacterIndicators(enabled: Boolean) {
        if (showCharacterIndicators == enabled) return
        showCharacterIndicators = enabled
        notifyItemRangeChanged(0, itemCount)
    }

    fun setShowCharacterTypeLabels(enabled: Boolean) {
        if (showCharacterTypeLabels == enabled) return
        showCharacterTypeLabels = enabled
        notifyItemRangeChanged(0, itemCount)
    }

    fun setShowDictionaryCandidateLabels(enabled: Boolean) {
        if (showDictionaryCandidateLabels == enabled) return
        showDictionaryCandidateLabels = enabled
        notifyItemRangeChanged(0, itemCount)
    }

    fun setCandidateTextColor(color: Int?) {
        if (candidateTextColor == color) return
        candidateTextColor = color
        // 全アイテムを更新して色を反映させる
        notifyItemRangeChanged(0, itemCount)
    }

    fun setCandidateItemBackgroundColor(color: Int) {
        if (!candidateItemColorState.setBackgroundColor(color)) return
        notifyItemRangeChanged(0, itemCount)
    }

    fun setCandidateItemPressedBackgroundColor(color: Int) {
        if (!candidateItemColorState.setPressedBackgroundColor(color)) return
        notifyItemRangeChanged(0, itemCount)
    }

    fun setFeverCandidateBorders(enabled: Boolean) {
        if (feverCandidateBorders == enabled) return
        feverCandidateBorders = enabled
        notifyItemRangeChanged(0, itemCount)
    }

    fun setCandidateItemColors(backgroundColor: Int?, pressedColor: Int?, cornerRadiusDp: Float = 16f) {
        if (!candidateItemColorState.setColors(backgroundColor, pressedColor, cornerRadiusDp)) return
        notifyItemRangeChanged(0, itemCount)
    }

    fun setCandidateDividerColor(color: Int?, verticalMarginDp: Int? = null) {
        if (candidateDividerColor == color && candidateDividerVerticalMarginDp == verticalMarginDp) return
        candidateDividerColor = color
        candidateDividerVerticalMarginDp = verticalMarginDp
        notifyItemRangeChanged(0, itemCount)
    }

    fun setCandidateEmptyDrawableColor(color: Int) {
        if (candidateEmptyDrawableColor == color) return
        candidateEmptyDrawableColor = color
        // 全アイテムを更新して色を反映させる
        notifyItemRangeChanged(0, itemCount)
    }

    fun setCandidateEmptyDrawableTextColor(color: Int) {
        if (candidateEmptyDrawableTextColor == color) return
        candidateEmptyDrawableTextColor = color
        // 全アイテムを更新して色を反映させる
        notifyItemRangeChanged(0, itemCount)
    }

    fun setCandidateEmptyPopupColors(backgroundColor: Int, textColor: Int) {
        if (
            candidateEmptyDrawableColor == backgroundColor &&
            candidateEmptyDrawableTextColor == textColor
        ) {
            return
        }
        candidateEmptyDrawableColor = backgroundColor
        candidateEmptyDrawableTextColor = textColor
        notifyItemRangeChanged(0, itemCount)
    }

    fun clearCandidateEmptyPopupColors() {
        if (candidateEmptyDrawableColor == null && candidateEmptyDrawableTextColor == null) return
        candidateEmptyDrawableColor = null
        candidateEmptyDrawableTextColor = null
        notifyItemRangeChanged(0, itemCount)
    }

    private fun onBindSuggestionViewHolder(
        holder: SuggestionViewHolder,
        item: SuggestionDisplayItem.CandidateItem,
    ) {
        bindNormalSuggestionPresentation(
            holder = holder,
            suggestion = item.candidate,
            position = item.candidateIndex,
            allowYomi = true,
            isHighlighted = item.candidateIndex == highlightedPosition,
        )
        holder.itemView.setOnClickListener {
            if (showingRetainedCandidates || item !in lastSubmittedDisplayItems) return@setOnClickListener
            onItemClickListener?.invoke(item.candidate, item.candidateIndex)
        }
        holder.itemView.setOnLongClickListener {
            if (showingRetainedCandidates || item !in lastSubmittedDisplayItems) return@setOnLongClickListener true
            onItemLongClickListener?.invoke(item.candidate, item.candidateIndex)
            true
        }
    }

    private fun onBindZeroQueryNormalCandidateViewHolder(
        holder: SuggestionViewHolder,
        item: SuggestionDisplayItem.ZeroQueryNormalCandidateItem,
    ) {
        bindNormalSuggestionPresentation(
            holder = holder,
            suggestion = item.candidate,
            position = item.candidateIndex,
            allowYomi = false,
            isHighlighted = false,
        )
        holder.itemView.setOnClickListener {
            if (showingRetainedCandidates || lastSubmittedDisplayItems.none { it == item }) return@setOnClickListener
            onZeroQueryCandidateClickListener?.invoke(item.candidate)
        }
        holder.itemView.setOnLongClickListener {
            true
        }
    }

    private fun bindNormalSuggestionPresentation(
        holder: SuggestionViewHolder,
        suggestion: Candidate,
        position: Int,
        allowYomi: Boolean,
        isHighlighted: Boolean,
    ) {
        // Pressed state ends on touch-up, but a segment choice stays selected.
        val selected = editBarColors?.takeIf { isHighlighted }
        holder.itemView.isSelected = selected != null
        applyCandidateItemBackground(holder.itemView, selected?.selection)
        val formulaPresentation = suggestion.presentation
        val isFormula = formulaPresentation != null
        (holder.itemView as? CandidateReadingLayout)?.fitFirstCandidate =
            allowYomi && position == 0 && !isFormula && floatingPanelWidth == 0 && !sideCandidateVerticalText &&
                suggestion.string.any { it in 'ぁ'..'ヿ' || it in '一'..'鿿' }
        val paddingLength = if (floatingPanelWidth > 0) 0 else when {
            position == 0 -> 4
            suggestion.string.length == 1 -> 4
            suggestion.string.length == 2 -> 2
            else -> 1
        }
        val readingCorrectionString =
            if (suggestion.type == (15).toByte()) suggestion.string.correctReading() else Pair(
                "", ""
            )
        holder.text.text = if (suggestion.type == (15).toByte()) {
            readingCorrectionString.first.padStart(readingCorrectionString.first.length + paddingLength)
                .plus(" ".repeat(paddingLength))
        } else {
            suggestion.string.padStart(suggestion.string.length + paddingLength)
                .plus(" ".repeat(paddingLength))
        }
        holder.formulaView.isVisible = isFormula
        holder.formulaView.setPresentation(formulaPresentation)
        holder.formulaView.setFormulaTextSizeSp(candidateTextSize)
        holder.text.isVisible = !isFormula

        holder.text.textSize = candidateTextSize
        val yomiPresentation = resolveCandidateYomiPresentation(
            showCandidateYomiForLiveConversion = allowYomi && showCandidateYomiForLiveConversion,
            isFirstCandidate = allowYomi && position == 0,
            suggestion = suggestion,
            readingTextSize = candidateYomiTextSize,
            readingMode = candidateYomiMode
        )
        holder.yomiText.isVisible = yomiPresentation.isVisible && !isFormula
        holder.yomiText.text = yomiPresentation.text
        (holder.yomiText as CandidateReadingTextView).setRubyAnnotations(
            yomiPresentation.annotations, paddingLength
        )
        holder.yomiText.textSize = if (yomiPresentation.isVisible) {
            CandidateReadingSizeLimits.clamp(
                holder.itemView.context, yomiPresentation.textSize)
        } else yomiPresentation.textSize

        (selected?.selectionText ?: candidateTextColor)?.let { color ->
            holder.text.setTextColor(color)
            holder.typeText.setTextColor(color)
            holder.yomiText.setTextColor(color)
        }
        holder.formulaView.setFormulaTextColor(holder.text.currentTextColor)

        val displayedBody = if (suggestion.type == 15.toByte()) readingCorrectionString.first else suggestion.string
        (holder.text as CandidateCharacterTextView).setCharacterIndicators(
            displayedBody, showCharacterIndicators && !isFormula, paddingLength, isHighlighted, styles = characterStyles
        )
        holder.typeText.text = candidateLabelPresentation(
            holder.itemView.context, suggestion, showDictionaryCandidateLabels, showCharacterTypeLabels
        )
        holder.typeText.contentDescription = holder.typeText.text
        holder.typeText.maxLines = 1
        holder.typeText.ellipsize = android.text.TextUtils.TruncateAt.END
        holder.typeText.maxWidth = holder.itemView.resources.displayMetrics.widthPixels / 2
        holder.itemView.isPressed = isHighlighted
    }

    private fun onBindZeroQueryToggleViewHolder(
        holder: ZeroQueryToggleViewHolder,
        item: SuggestionDisplayItem.ZeroQueryToggleItem,
    ) {
        val context = holder.itemView.context
        val density = context.resources.displayMetrics.density
        applyCandidateItemBackground(holder.itemView)
        holder.itemView.layoutParams?.let { params ->
            val targetHeight = when {
                !item.zeroQueryVisible -> (58f * density).toInt()
                params is androidx.recyclerview.widget.GridLayoutManager.LayoutParams ->
                    ViewGroup.LayoutParams.MATCH_PARENT
                else -> ViewGroup.LayoutParams.WRAP_CONTENT
            }
            if (params.height != targetHeight) {
                params.height = targetHeight
                holder.itemView.layoutParams = params
            }
        }
        val iconSize = ((if (item.zeroQueryVisible) 36f else 40f) * density).toInt()
        holder.icon.layoutParams?.let { params ->
            if (params.width != iconSize || params.height != iconSize) {
                params.width = iconSize
                params.height = iconSize
                holder.icon.layoutParams = params
            }
        }
        val iconResId = if (item.zeroQueryVisible) {
            R.drawable.shortcut_grid_24
        } else {
            com.kazumaproject.core.R.drawable.outline_arrow_left_alt_24
        }
        val contentDescriptionResId = if (item.zeroQueryVisible) {
            R.string.zero_query_toggle_show_empty_content_description
        } else {
            R.string.zero_query_toggle_show_candidates_content_description
        }
        holder.divider.isVisible = item.zeroQueryVisible
        holder.divider.setBackgroundColor(
            candidateDividerColor ?: ContextCompat.getColor(
                context,
                com.kazumaproject.core.R.color.sub_text_color,
            )
        )
        holder.icon.backgroundTintList = inlineSuggestionIconBackgroundTint
        holder.icon.background = if (item.zeroQueryVisible) {
            null
        } else {
            ContextCompat.getDrawable(context, com.kazumaproject.core.R.drawable.suggestion_icon_bg)
        }
        // Reload even when the resource is unchanged so vector XML tint is restored cleanly on reuse.
        holder.icon.setImageDrawable(ContextCompat.getDrawable(context, iconResId)?.mutate())
        val iconTint = if (floatingPanelWidth > 0) {
            shortcutIconColor ?: candidateTextColor
        } else {
            candidateTextColor ?: shortcutIconColor
        }
        if (iconTint != null) {
            holder.icon.imageTintList = android.content.res.ColorStateList.valueOf(iconTint)
        }
        val description = context.getString(contentDescriptionResId)
        holder.icon.contentDescription = description
        holder.itemView.contentDescription = description
        holder.itemView.isPressed = false
        holder.itemView.setOnClickListener {
            if (showingRetainedCandidates || item !in lastSubmittedDisplayItems) return@setOnClickListener
            onZeroQueryCloseClickListener?.invoke()
        }
        holder.itemView.setOnLongClickListener {
            true
        }
    }

    private fun onBindZeroQueryCloseViewHolder(
        holder: ZeroQueryViewHolder,
    ) {
        applyCandidateItemBackground(holder.itemView)
        holder.text.text = "[ ... ]"
        holder.text.textSize = candidateTextSize
        candidateTextColor?.let { color ->
            holder.text.setTextColor(color)
        }
        holder.itemView.isPressed = false
        holder.itemView.setOnClickListener {
            if (showingRetainedCandidates || SuggestionDisplayItem.ZeroQueryCloseItem !in lastSubmittedDisplayItems) {
                return@setOnClickListener
            }
            onZeroQueryCloseClickListener?.invoke()
        }
        holder.itemView.setOnLongClickListener {
            true
        }
    }

    private fun onBindZeroQueryCandidateViewHolder(
        holder: ZeroQueryViewHolder,
        item: SuggestionDisplayItem.ZeroQueryCandidateItem,
    ) {
        applyCandidateItemBackground(holder.itemView)
        holder.text.text = formatZeroQueryCandidateText(
            suggestion = item.candidate,
            position = item.candidateIndex,
        )
        holder.text.textSize = candidateTextSize
        candidateTextColor?.let { color ->
            holder.text.setTextColor(color)
        }
        holder.itemView.isPressed = false
        holder.itemView.setOnClickListener {
            if (showingRetainedCandidates || item !in lastSubmittedDisplayItems) return@setOnClickListener
            onZeroQueryCandidateClickListener?.invoke(item.candidate)
        }
        holder.itemView.setOnLongClickListener {
            true
        }
    }

    private fun formatZeroQueryCandidateText(
        suggestion: Candidate,
        position: Int,
    ): CharSequence {
        val paddingLength = if (floatingPanelWidth > 0) 0 else when {
            position == 0 -> 4
            suggestion.string.length == 1 -> 4
            suggestion.string.length == 2 -> 2
            else -> 1
        }
        return if (suggestion.type == (15).toByte()) {
            val readingCorrectionString = suggestion.string.correctReading()
            readingCorrectionString.first.padStart(
                readingCorrectionString.first.length + paddingLength
            ).plus(" ".repeat(paddingLength))
        } else {
            suggestion.string.padStart(suggestion.string.length + paddingLength)
                .plus(" ".repeat(paddingLength))
        }
    }

    private fun onBindSelectionActionViewHolder(
        holder: SelectionActionViewHolder,
        item: SuggestionDisplayItem.SelectionActionItem,
    ) {
        applyCandidateItemBackground(holder.itemView)
        val suggestion = item.candidate
        val position = item.candidateIndex
        holder.actionText.visibility = View.VISIBLE
        holder.itemView.contentDescription = null
        holder.actionText.text = suggestion.string
        holder.actionText.textSize = candidateTextSize
        holder.badgeText.text = when (suggestion.type) {
            GemmaTranslationManager.SELECTION_TRANSLATE_ACTION_CANDIDATE_TYPE.toByte() -> "訳"
            GemmaTranslationManager.SELECTION_PROMPT_ACTION_CANDIDATE_TYPE.toByte() -> "AI"
            else -> ""
        }

        candidateTextColor?.let { color ->
            holder.actionText.setTextColor(color)
            holder.badgeText.setTextColor(color)
        }

        holder.itemView.isPressed = position == highlightedPosition
        holder.itemView.setOnClickListener {
            if (lastSubmittedDisplayItems.none { it == item }) return@setOnClickListener
            onItemClickListener?.invoke(suggestion, position)
        }
        holder.itemView.setOnLongClickListener {
            if (lastSubmittedDisplayItems.none { it == item }) return@setOnLongClickListener true
            onItemLongClickListener?.invoke(suggestion, position)
            true
        }
    }

    private var inlineSuggestionIconBackgroundTint: android.content.res.ColorStateList? = null

    internal fun setInlineSuggestionIconBackgroundTint(tint: android.content.res.ColorStateList?) {
        if (inlineSuggestionIconBackgroundTint == tint) return
        inlineSuggestionIconBackgroundTint = tint
        notifyItemRangeChanged(0, itemCount)
    }

    private fun onBindInlineSuggestionToggleViewHolder(
        holder: InlineSuggestionToggleViewHolder,
        item: SuggestionDisplayItem.InlineSuggestionToggleItem,
    ) {
        applyCandidateItemBackground(holder.itemView)
        holder.badgeText.text = item.toggle.badge.orEmpty()
        holder.badgeText.isVisible = !item.toggle.badge.isNullOrEmpty()
        holder.badgeIcon.isVisible = item.toggle.iconResId != null
        holder.badgeIcon.backgroundTintList = inlineSuggestionIconBackgroundTint
        holder.badgeIcon.background = item.toggle.iconBackgroundResId?.let { backgroundResId ->
            ContextCompat.getDrawable(holder.itemView.context, backgroundResId)
        }
        // Reload even when the resource is unchanged: clearing ImageView tint on reuse
        // also clears the vector's XML tint, which setImageResource would otherwise retain.
        holder.badgeIcon.setImageDrawable(item.toggle.iconResId?.let { iconResId ->
            ContextCompat.getDrawable(holder.itemView.context, iconResId)?.mutate()
        })
        holder.itemView.contentDescription = item.toggle.contentDescription
        candidateTextColor?.let { color ->
            holder.badgeText.setTextColor(color)
            holder.badgeIcon.imageTintList = android.content.res.ColorStateList.valueOf(color)
        }
        holder.itemView.isPressed = false
        holder.itemView.setOnClickListener {
            onInlineSuggestionToggleClickListener?.invoke()
        }
        holder.itemView.setOnLongClickListener { true }
    }

    private fun onBindCustomLayoutViewHolder(
        holder: CustomLayoutViewHolder,
        item: SuggestionDisplayItem.CustomLayoutItem,
    ) {
        holder.nameTextView.text = item.layout.name
        holder.itemView.setOnClickListener {
            onCustomLayoutItemClickListener?.invoke(item.layoutIndex)
        }
    }

    private fun applyCandidateItemBackground(itemView: View, selection: Int? = null) {
        val backgroundColor = candidateItemColorState.backgroundColor
        val pressedColor = candidateItemColorState.pressedBackgroundColor
        itemView.findViewById<View>(R.id.candidate_divider)?.let { divider ->
            divider.setBackgroundColor(
                candidateDividerColor ?: ContextCompat.getColor(
                    itemView.context,
                    com.kazumaproject.core.R.color.sub_text_color,
                )
            )
            (divider.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
                val density = itemView.resources.displayMetrics.density
                val verticalMargin = (
                    (candidateDividerVerticalMarginDp ?: DEFAULT_CANDIDATE_DIVIDER_VERTICAL_MARGIN_DP) * density
                ).toInt()
                if (params.topMargin != verticalMargin || params.bottomMargin != verticalMargin) {
                    params.topMargin = verticalMargin
                    params.bottomMargin = verticalMargin
                    divider.layoutParams = params
                }
            }
        }
        if (selection != null) {
            itemView.background = GradientDrawable().apply {
                cornerRadius = candidateItemColorState.cornerRadiusDp * itemView.resources.displayMetrics.density
                setColor(selection)
            }
            return
        }
        if (feverCandidateBorders) {
            itemView.background = com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
                .find(com.kazumaproject.core.domain.skin.KeyboardSkinId.FEVER)?.keyDrawable(itemView.resources)
            return
        }
        if (backgroundColor == null && pressedColor == null) {
            itemView.setBackgroundResource(defaultCandidateItemBackgroundRes())
            return
        }

        itemView.background = createCandidateItemBackgroundDrawable(
            backgroundColor ?: Color.TRANSPARENT,
            pressedColor ?: ContextCompat.getColor(
                itemView.context,
                com.kazumaproject.core.R.color.qwety_key_bg_color,
            ),
            itemView.context.resources.displayMetrics.density,
            candidateItemColorState.cornerRadiusDp,
        )
    }

    private fun defaultCandidateItemBackgroundRes(): Int {
        return if (DynamicColors.isDynamicColorAvailable()) {
            com.kazumaproject.core.R.drawable.recyclerview_item_bg_material
        } else {
            com.kazumaproject.core.R.drawable.recyclerview_item_bg
        }
    }

    internal fun updateHighlightPosition(newPosition: Int, segmentColors: CandidatePanelColors? = null) {
        if (newPosition != RecyclerView.NO_POSITION) flushStripFrame()
        val previous = highlightedPosition
        highlightedPosition = newPosition
        editBarColors = segmentColors
        if (previous != RecyclerView.NO_POSITION) {
            notifyCandidateDisplayItemChanged(previous)
        }
        if (highlightedPosition != RecyclerView.NO_POSITION) {
            notifyCandidateDisplayItemChanged(highlightedPosition)
        }
    }

    private fun notifyCandidateDisplayItemChanged(candidateIndex: Int) {
        val displayIndex = displayItems.indexOfFirst { item ->
            when (item) {
                is SuggestionDisplayItem.CandidateItem -> item.candidateIndex == candidateIndex
                is SuggestionDisplayItem.SelectionActionItem -> item.candidateIndex == candidateIndex
                else -> false
            }
        }
        if (displayIndex != -1) {
            notifyItemChanged(displayIndex)
        }
    }

    private fun Candidate.isSelectionActionCandidate(): Boolean {
        return type == GemmaTranslationManager.SELECTION_TRANSLATE_ACTION_CANDIDATE_TYPE.toByte() ||
                type == GemmaTranslationManager.SELECTION_PROMPT_ACTION_CANDIDATE_TYPE.toByte()
    }

}

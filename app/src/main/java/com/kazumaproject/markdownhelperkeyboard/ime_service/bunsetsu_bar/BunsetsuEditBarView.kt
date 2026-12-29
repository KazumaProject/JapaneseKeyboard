package com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnLayout
import com.kazumaproject.android.flexbox.FlexboxLayout
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuEditBarConfig
import com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuEditBarConfig.Companion.DEFAULT_TEXT_SIZE_SP
import com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuEditBarConfig.Companion.MAX_TEXT_SIZE_SP
import com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuEditBarConfig.Companion.MIN_TEXT_SIZE_SP
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Edits the same kana positions as the drag preview, independent of the chosen surface text. */
class BunsetsuEditBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    companion object {
        private fun baseSizeSp(size: Int) = size * 14f / DEFAULT_TEXT_SIZE_SP
        private fun rubySizeSp(size: Int) = size * 9f / DEFAULT_TEXT_SIZE_SP

        /** Reserve stable space for the configured number of rows, even before a conversion arrives. */
        internal fun maxHeightPx(context: Context, config: BunsetsuEditBarConfig): Int {
            val metrics = context.resources.displayMetrics
            fun dp(value: Int) = (value * metrics.density).roundToInt()
            fun sp(value: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, metrics)

            val size = config.textSizeSp.coerceIn(MIN_TEXT_SIZE_SP, MAX_TEXT_SIZE_SP)
            // Convert each label separately to respect Android's non-linear font scaling.
            // Japanese fallback glyphs can occupy 1.5 em. Each TextView rounds independently.
            fun lineHeight(sizeSp: Float) = ceil(sp(sizeSp) * 1.5f).toInt()
            val textHeight = if (config.showHiragana) lineHeight(size.toFloat())
                else lineHeight(baseSizeSp(size)) + lineHeight(rubySizeSp(size))
            val rowHeight = textHeight + dp(9)
            return if (config.maxLines == 2) maxOf(dp(96), 2 * (rowHeight + dp(4)) + dp(8))
                else maxOf(dp(56), rowHeight + dp(14))
        }
    }

    interface Listener {
        fun popupAnchor(): View? = null
        fun onSegmentTapped(segmentIndex: Int)
        fun onBoundaryTapJoin(rightSegmentIndex: Int)
        fun onBoundaryEditCommitted(outcome: BoundaryEditOutcome)
        fun onUndoJoinClicked()
        fun onConfirmClicked()
        fun onRegisterWordClicked(segmentIndex: Int) {}
    }

    var listener: Listener? = null

    private val singleScroll: HorizontalScrollView
    private val singleBand: LinearLayout
    private val wrapScroll: ScrollView
    private val wrapBand: FlexboxLayout
    private val registerWordButton: ImageButton
    private val splitButton: ImageButton
    private val confirmButton: ImageButton

    private val touchSlop: Int = ViewConfiguration.get(context).scaledTouchSlop
    private val undoClearHandler = Handler(Looper.getMainLooper())
    private var undoClearRunnable: Runnable? = null

    private var dragPopupWindow: PopupWindow? = null
    private var currentItems: List<BunsetsuBandItem> = emptyList()
    private var currentFocusedIndex: Int = -1
    private var currentUndoIndex: Int = -1
    private var currentMaxLines: Int = 1
    private var currentHighlightUncertain: Boolean = true
    private var currentShowHiragana = true
    private var currentTapToSplit = true
    private var currentTextSizeSp = DEFAULT_TEXT_SIZE_SP
    private lateinit var colors: CandidatePanelColors
    private val kanaSizePx: Float
        get() = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, currentTextSizeSp.toFloat(), resources.displayMetrics)

    init {
        LayoutInflater.from(context).inflate(R.layout.view_bunsetsu_edit_bar, this, true)
        singleScroll = findViewById(R.id.bunsetsu_bar_scroll)
        singleBand = findViewById(R.id.bunsetsu_bar_band_single)
        wrapScroll = findViewById(R.id.bunsetsu_bar_wrap_scroll)
        wrapBand = findViewById(R.id.bunsetsu_bar_band_wrap)
        registerWordButton = findViewById(R.id.bunsetsu_bar_register_word_button)
        splitButton = findViewById(R.id.bunsetsu_bar_split_button)
        confirmButton = findViewById(R.id.bunsetsu_bar_confirm_button)

        registerWordButton.setOnClickListener {
            val idx = currentFocusedIndex
            if (idx in currentItems.indices) {
                listener?.onRegisterWordClicked(idx)
            }
        }
        confirmButton.setOnClickListener { listener?.onConfirmClicked() }
        attachSplitButtonTouch()
        applyThemeColors(CandidatePanelColors.resolve(context))
    }

    internal fun setReadOnly(readOnly: Boolean) {
        if (isEnabled == !readOnly) return
        isEnabled = !readOnly
        importantForAccessibility = if (readOnly) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (readOnly) {
            dismissDragPopup()
            clearUndoTimer()
        }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean =
        !isEnabled || super.onInterceptTouchEvent(event)

    internal fun applyThemeColors(themeColors: CandidatePanelColors) {
        if (::colors.isInitialized && colors == themeColors) return
        colors = themeColors
        dismissDragPopup()
        confirmButton.background = buildCircleBg(colors.selection)
        confirmButton.setColorFilter(colors.selectionText)
        // Custom shortcut icons can be configured for a different background.
        for (button in listOf(registerWordButton, splitButton)) {
            button.background = buildCircleBg(colors.candidate)
            button.imageTintList = ColorStateList.valueOf(colors.text)
        }
        if (currentItems.isNotEmpty()) {
            rebuildSegments()
        }
    }

    fun render(
        items: List<BunsetsuBandItem>,
        focusedIndex: Int,
        undoSegmentIndex: Int,
        maxLines: Int = 1,
        highlightUncertain: Boolean = true,
        undoRemainingMs: Long = 0L,
        allowWordRegister: Boolean = true,
        showHiragana: Boolean = true,
        tapToSplit: Boolean = true,
        textSizeSp: Int = DEFAULT_TEXT_SIZE_SP,
    ) {
        val size = textSizeSp.coerceIn(MIN_TEXT_SIZE_SP, MAX_TEXT_SIZE_SP)
        val lines = maxLines.coerceIn(1, 2)
        val changed = currentItems != items || currentFocusedIndex != focusedIndex ||
            currentUndoIndex != undoSegmentIndex || currentMaxLines != lines ||
            currentHighlightUncertain != highlightUncertain || currentTextSizeSp != size ||
            currentShowHiragana != showHiragana || currentTapToSplit != tapToSplit
        currentItems = items
        currentFocusedIndex = focusedIndex
        currentUndoIndex = undoSegmentIndex
        currentMaxLines = lines
        currentHighlightUncertain = highlightUncertain
        currentShowHiragana = showHiragana
        currentTapToSplit = tapToSplit
        currentTextSizeSp = size

        val focusedCanRegister = allowWordRegister &&
            focusedIndex in items.indices &&
            items[focusedIndex].reading.isNotBlank()
        registerWordButton.visibility = if (focusedCanRegister) View.VISIBLE else View.GONE

        val focusedCanSplit = !tapToSplit && focusedIndex in items.indices &&
            items[focusedIndex].reading.codePointCount(0, items[focusedIndex].reading.length) >= 2
        splitButton.visibility = if (focusedCanSplit) View.VISIBLE else View.GONE

        if (!changed) {
            if (!hasPendingUndoTimer()) scheduleUndoExpiry(undoSegmentIndex, undoRemainingMs)
            return
        }
        singleScroll.visibility = if (currentMaxLines == 1) View.VISIBLE else View.GONE
        wrapScroll.visibility = if (currentMaxLines == 2) View.VISIBLE else View.GONE
        rebuildSegments()
        scheduleUndoExpiry(undoSegmentIndex, undoRemainingMs)
    }

    fun isDragPopupShowing(): Boolean = dragPopupWindow?.isShowing == true

    fun hasPendingUndoTimer(): Boolean = undoClearRunnable != null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (currentMaxLines != 2 || MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) return
        // Use the actual wrapped rows on the first frame, including larger ruby and system fonts.
        val lines = wrapBand.flexLines
        if (lines.size <= 2) return
        val overflow = wrapScroll.measuredHeight - lines[0].crossSize - lines[1].crossSize
        if (overflow > 0) {
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(measuredHeight - overflow, MeasureSpec.AT_MOST))
        }
    }

    fun dismissDragPopup() {
        val popup = dragPopupWindow
        dragPopupWindow = null
        if (popup != null) {
            runCatching {
                popup.dismiss()
                popup.contentView = null
            }
        }
    }

    fun clearUndoTimer() {
        val runnable = undoClearRunnable ?: return
        undoClearRunnable = null
        undoClearHandler.removeCallbacks(runnable)
    }

    /** Explicitly release popup windows, timers, listeners, and child views on IME teardown. */
    fun release() {
        dismissDragPopup()
        clearUndoTimer()
        listener = null
        registerWordButton.setOnClickListener(null)
        confirmButton.setOnClickListener(null)
        splitButton.setOnTouchListener(null)
        clearBandContainer(singleBand)
        clearBandContainer(wrapBand)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE) {
            dismissDragPopup()
            clearUndoTimer()
        }
    }

    override fun onDetachedFromWindow() {
        dismissDragPopup()
        clearUndoTimer()
        super.onDetachedFromWindow()
    }

    private fun clearBandContainer(group: ViewGroup) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            child.setOnClickListener(null)
            child.setOnTouchListener(null)
            if (child is ViewGroup) {
                clearBandContainer(child)
            }
        }
        group.removeAllViews()
    }

    private object UndoBadgeTag

    private fun scheduleUndoExpiry(undoSegmentIndex: Int, remainingMs: Long) {
        clearUndoTimer()
        if (undoSegmentIndex !in currentItems.indices || remainingMs <= 0L) return
        val runnable = Runnable {
            undoClearRunnable = null
            if (currentUndoIndex != -1) {
                currentUndoIndex = -1
                // Rebuilding the row removes the active divider's touch listener before UP.
                // Only retire the badge so a drag spanning the timeout can still finish.
                findViewWithTag<View>(UndoBadgeTag)?.let { badge ->
                    (badge.parent as? ViewGroup)?.removeView(badge)
                }
            }
        }
        undoClearRunnable = runnable
        undoClearHandler.postDelayed(runnable, remainingMs)
    }

    private fun rebuildSegments() {
        clearBandContainer(singleBand)
        clearBandContainer(wrapBand)
        if (currentItems.isEmpty()) return

        val target: ViewGroup = if (currentMaxLines == 2) wrapBand else singleBand
        if (currentMaxLines == 1) {
            val pill = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = buildRoundedBg(colors.candidate, dpF(17f))
                setPadding(dp(3), dp(3), dp(3), dp(3))
            }
            populateSegmentsInto(pill, wrapped = false)
            singleBand.addView(
                pill,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
        } else {
            populateSegmentsInto(target, wrapped = true)
        }
    }

    private fun populateSegmentsInto(container: ViewGroup, wrapped: Boolean) {
        val starts = BunsetsuBandEditor.segmentStartCodePoints(currentItems)
        currentItems.forEachIndexed { index, item ->
            val segmentView = buildSegmentView(
                index = index,
                item = item,
                startCp = starts[index],
                focused = index == currentFocusedIndex,
                showUndo = index == currentUndoIndex,
                wrapped = wrapped,
            )
            if (index == currentFocusedIndex) {
                segmentView.doOnLayout { view ->
                    view.requestRectangleOnScreen(android.graphics.Rect(0, 0, view.width, view.height), true)
                }
            }
            if (wrapped && index > 0) {
                val boundaryCp = starts[index]
                val handle = buildBoundaryHandle(
                    rightSegmentIndex = index,
                    originBoundaryCp = boundaryCp,
                    leftText = currentItems[index - 1].displayText,
                    rightText = item.displayText,
                )
                val pair = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = FlexboxLayout.LayoutParams(
                        LayoutParams.WRAP_CONTENT,
                        LayoutParams.WRAP_CONTENT,
                    )
                    addView(handle, LinearLayout.LayoutParams(dp(28), dp(38)))
                    addView(segmentView)
                }
                container.addView(pair)
            } else {
                container.addView(segmentView)
                if (!wrapped && index < currentItems.lastIndex) {
                    val boundaryCp = starts[index + 1]
                    val handle = buildBoundaryHandle(
                        rightSegmentIndex = index + 1,
                        originBoundaryCp = boundaryCp,
                        leftText = item.displayText,
                        rightText = currentItems[index + 1].displayText,
                    )
                    container.addView(handle)
                }
            }
        }
    }

    private fun buildSegmentView(
        index: Int,
        item: BunsetsuBandItem,
        startCp: Int,
        focused: Boolean,
        showUndo: Boolean,
        wrapped: Boolean,
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(38)
            setPadding(dp(9), dp(3), dp(9), dp(6))
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(
                R.string.bunsetsu_edit_bar_segment_cd,
                item.displayText,
                item.reading,
            )
            val isUncertainStyle = currentHighlightUncertain && item.uncertain && !item.userChosen && !focused
            val bgColor = when {
                focused -> colors.selection
                wrapped -> colors.candidate
                else -> Color.TRANSPARENT
            }
            val baseBg = buildRoundedBg(bgColor, dpF(13f))
            background = if (isUncertainStyle) {
                buildUncertainSegmentBg(
                    baseBg = baseBg,
                    dashColor = colors.text,
                )
            } else {
                baseBg
            }
        }

        val textColor = if (focused) colors.selectionText else colors.text
        fun label(value: String, size: Float, bold: Boolean) = TextView(context).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(textColor)
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            includeFontPadding = false
            maxLines = 1
        }

        // Map the actual text layout to reading offsets. A kanji can cover several kana,
        // so in annotated mode measure its ruby rather than indexing the surface string.
        val readingLabels = mutableListOf<TextView>()
        if (currentShowHiragana) {
            val reading = label(item.reading, currentTextSizeSp.toFloat(), focused)
            row.addView(reading)
            readingLabels.add(reading)
        } else {
            val spans = BunsetsuRubySplitter.split(item.displayText, item.reading)
            val hasRuby = spans.any { it.ruby.isNotEmpty() }
            for (span in spans) {
                val cell = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                val base = label(span.base, baseSizeSp(currentTextSizeSp), focused)
                val ruby = if (hasRuby) label(span.ruby, rubySizeSp(currentTextSizeSp), false) else null
                if (ruby != null) cell.addView(ruby)
                cell.addView(base)
                row.addView(cell)
                readingLabels.add(if (span.ruby.isNotEmpty() && ruby != null) ruby else base)
            }
        }

        val length = item.reading.codePointCount(0, item.reading.length)
        var tapX: Float? = null
        if (currentTapToSplit && length > 1) {
            // Keep native click cancellation for scrolling. Accessibility clicks without
            // coordinates still select the segment.
            row.setOnTouchListener { _, event ->
                tapX = event.x.takeIf { event.actionMasked == MotionEvent.ACTION_UP }
                false
            }
        }
        row.setOnClickListener {
            val offset = tapX?.let { x -> readingOffsetAt(row, readingLabels, x) }
            tapX = null
            if (offset != null && offset in 1 until length) {
                val outcome = BunsetsuBandEditor.evaluateDragOutcome(
                    items = currentItems,
                    kind = BoundaryEditKind.SPLIT,
                    originBoundaryCp = startCp + length,
                    targetBoundaryCp = startCp + offset,
                )
                if (!outcome.isNoOp) listener?.onBoundaryEditCommitted(outcome)
            } else {
                listener?.onSegmentTapped(index)
            }
        }

        if (showUndo) {
            val undoBadge = TextView(context).apply {
                tag = UndoBadgeTag
                text = "↶"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(colors.selectionText)
                gravity = Gravity.CENTER
                minimumWidth = dp(24)
                minimumHeight = dp(24)
                background = buildRoundedBg(colors.selection, dpF(12f))
                contentDescription = context.getString(R.string.bunsetsu_edit_bar_undo_cd)
                setOnClickListener {
                    clearUndoTimer()
                    listener?.onUndoJoinClicked()
                }
            }
            row.addView(
                undoBadge,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(6)
                },
            )
        }

        val lp = if (wrapped) {
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(1), dp(2), dp(1), dp(2))
            }
        } else {
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }
        row.layoutParams = lp
        return row
    }

    private fun readingOffsetAt(row: ViewGroup, labels: List<TextView>, x: Float): Int {
        val bounds = android.graphics.Rect()
        var preceding = 0
        for (label in labels) {
            label.getDrawingRect(bounds)
            row.offsetDescendantRectToMyCoords(label, bounds)
            val text = label.text
            if (x <= bounds.right) {
                val offset = label.getOffsetForPosition(x - bounds.left, 0f).coerceIn(0, text.length)
                return preceding + Character.codePointCount(text, 0, offset)
            }
            preceding += Character.codePointCount(text, 0, text.length)
        }
        return preceding
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildBoundaryHandle(
        rightSegmentIndex: Int,
        originBoundaryCp: Int,
        leftText: String,
        rightText: String,
    ): View {
        val handle = FrameLayout(context).apply {
            minimumWidth = dp(28)
            minimumHeight = dp(36)
            contentDescription = context.getString(
                R.string.bunsetsu_edit_bar_boundary_cd,
                leftText,
                rightText,
            )
            addView(
                View(context).apply {
                    background = buildRoundedBg(ColorUtils.setAlphaComponent(colors.text, 125), dpF(2f))
                },
                LayoutParams(dp(3), dp(22), Gravity.CENTER),
            )
            layoutParams = if (currentMaxLines == 2) {
                FlexboxLayout.LayoutParams(dp(28), dp(36))
            } else {
                LinearLayout.LayoutParams(dp(28), dp(36))
            }
        }

        var downRawX = 0f
        var downRawY = 0f
        var dragging = false
        var activeOutcome: BoundaryEditOutcome? = null
        var lastTargetCp = originBoundaryCp

        handle.setOnTouchListener { view, event ->
            val itemsSnapshot = currentItems
            val totalCp = BunsetsuBandEditor.totalReadingCodePoints(itemsSnapshot)
            if (totalCp <= 0) return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    dragging = false
                    lastTargetCp = originBoundaryCp
                    activeOutcome = null
                    if (currentMaxLines == 1) {
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging) {
                        if (currentMaxLines == 2 && abs(dy) >= touchSlop && abs(dy) > abs(dx)) {
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            return@setOnTouchListener false
                        }
                        if (abs(dx) >= touchSlop && (currentMaxLines == 1 || abs(dx) >= abs(dy))) {
                            dragging = true
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                    if (dragging) {
                        val stepPx = kanaSizePx.coerceAtLeast(1f)
                        val deltaCp = (dx / stepPx).roundToInt()
                        val targetCp = (originBoundaryCp + deltaCp).coerceIn(0, totalCp)
                        lastTargetCp = targetCp
                        val outcome = BunsetsuBandEditor.evaluateDragOutcome(
                            items = itemsSnapshot,
                            kind = BoundaryEditKind.MOVE,
                            originBoundaryCp = originBoundaryCp,
                            targetBoundaryCp = targetCp,
                        )
                        activeOutcome = outcome
                        showOrUpdateDragPopup(itemsSnapshot, outcome, targetCp)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    val outcome = activeOutcome
                    dismissDragPopup()
                    if (!dragging) {
                        listener?.onBoundaryTapJoin(rightSegmentIndex)
                    } else if (outcome != null && !outcome.isNoOp && lastTargetCp != originBoundaryCp) {
                        listener?.onBoundaryEditCommitted(outcome)
                    }
                    dragging = false
                    activeOutcome = null
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    dismissDragPopup()
                    dragging = false
                    activeOutcome = null
                    true
                }

                else -> false
            }
        }
        return handle
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachSplitButtonTouch() {
        var downRawX = 0f
        var activeOutcome: BoundaryEditOutcome? = null

        splitButton.setOnTouchListener { view, event ->
            val itemsSnapshot = currentItems
            val focusedIdx = currentFocusedIndex
            if (focusedIdx !in itemsSnapshot.indices) return@setOnTouchListener false
            val starts = BunsetsuBandEditor.segmentStartCodePoints(itemsSnapshot)
            val segStart = starts[focusedIdx]
            val segLen = itemsSnapshot[focusedIdx].reading.codePointCount(
                0,
                itemsSnapshot[focusedIdx].reading.length,
            )
            if (segLen < 2) return@setOnTouchListener false
            val segEnd = segStart + segLen

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    val midCp = segStart + segLen / 2
                    val outcome = BunsetsuBandEditor.evaluateDragOutcome(
                        items = itemsSnapshot,
                        kind = BoundaryEditKind.SPLIT,
                        originBoundaryCp = segEnd,
                        targetBoundaryCp = midCp,
                    )
                    activeOutcome = outcome
                    showOrUpdateDragPopup(itemsSnapshot, outcome, midCp)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val stepPx = kanaSizePx.coerceAtLeast(1f)
                    val midCp = segStart + segLen / 2
                    val targetCp = (midCp + (dx / stepPx).roundToInt()).coerceIn(segStart + 1, segEnd - 1)
                    val outcome = BunsetsuBandEditor.evaluateDragOutcome(
                        items = itemsSnapshot,
                        kind = BoundaryEditKind.SPLIT,
                        originBoundaryCp = segEnd,
                        targetBoundaryCp = targetCp,
                    )
                    activeOutcome = outcome
                    showOrUpdateDragPopup(itemsSnapshot, outcome, targetCp)
                    true
                }

                MotionEvent.ACTION_UP -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    val outcome = activeOutcome
                    dismissDragPopup()
                    activeOutcome = null
                    if (outcome != null && !outcome.isNoOp) {
                        listener?.onBoundaryEditCommitted(outcome)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    dismissDragPopup()
                    activeOutcome = null
                    true
                }

                else -> false
            }
        }
    }

    private inner class DragPreview : HorizontalScrollView(context) {
        private val surface = ColorUtils.setAlphaComponent(colors.background, 255)
        private val ink = readableText(colors.text, surface)
        private val accent = ColorUtils.compositeColors(colors.selection, surface)
            .takeIf { ColorUtils.calculateContrast(it, surface) >= 3.0 } ?: ink
        private var lastCursorCp = -1
        private val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
        }
        private val marker = View(context).apply {
            background = buildRoundedBg(ink, dpF(2f))
            layoutParams = LinearLayout.LayoutParams(dp(3), dp(32)).apply {
                setMargins(dp(5), 0, dp(5), 0)
            }
        }

        init {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = buildRoundedBg(surface, dpF(12f))
            addView(row)
        }

        private fun readableText(preferred: Int, fill: Int): Int = when {
            ColorUtils.calculateContrast(preferred, fill) >= 4.5 -> ColorUtils.compositeColors(preferred, fill)
            ColorUtils.calculateContrast(Color.WHITE, fill) >= 4.5 -> Color.WHITE
            else -> Color.BLACK
        }

        fun render(items: List<BunsetsuBandItem>, outcome: BoundaryEditOutcome, cursorCp: Int) {
            if (cursorCp == lastCursorCp) return
            lastCursorCp = cursorCp
            // Both sides can have the same change role. Use the actual proposed clauses,
            // or the original boundaries when the drag returns to its starting point.
            val clauses = outcome.clauses.ifEmpty {
                items.map { ResegmentClause.Keep(it.reading, it.displayText) }
            }
            // The IME selects the first re-converted segment on release.
            val focus = clauses.indexOfFirst { it !is ResegmentClause.Keep }
            row.removeAllViews()
            var startCp = 0
            clauses.forEachIndexed { index, clause ->
                if (startCp == cursorCp) row.addView(marker)
                val changed = clause !is ResegmentClause.Keep
                val fill = when {
                    index == focus -> accent
                    changed -> surface
                    else -> ColorUtils.blendARGB(surface, ink, 0.08f)
                }
                val label = TextView(context).apply {
                    text = clause.reading
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, currentTextSizeSp * 15f / DEFAULT_TEXT_SIZE_SP)
                    setTextColor(readableText(if (index == focus) colors.selectionText else ink, fill))
                    if (changed) typeface = Typeface.DEFAULT_BOLD
                    includeFontPadding = false
                    maxLines = 1
                    gravity = Gravity.CENTER
                    minimumHeight = dp(32)
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    background = buildRoundedBg(fill, dpF(8f)).apply {
                        if (changed && index != focus) setStroke(dpF(1.5f).roundToInt(), accent)
                    }
                }
                row.addView(label, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    if (index > 0 && startCp != cursorCp) marginStart = dp(4)
                })
                startCp += clause.reading.codePointCount(0, clause.reading.length)
            }
            if (startCp == cursorCp) row.addView(marker)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            // Keep the edit in view even when the entire reading cannot fit.
            scrollTo(marker.left + marker.width / 2 - (width - paddingLeft - paddingRight) / 2, 0)
        }
    }

    private fun showOrUpdateDragPopup(
        items: List<BunsetsuBandItem>,
        outcome: BoundaryEditOutcome,
        cursorCp: Int,
    ) {
        val preview = dragPopupWindow?.contentView as? DragPreview ?: DragPreview()
        preview.render(items, outcome, cursorCp)
        // A floating bar is itself a subwindow. Attach its drag preview to the IME window.
        val anchor = listener?.popupAnchor() ?: this
        val windowWidth = anchor.rootView.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val margin = dp(4)
        preview.measure(
            MeasureSpec.makeMeasureSpec((windowWidth - 2 * margin).coerceAtLeast(1), MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        val popupWidth = preview.measuredWidth
        val popupHeight = preview.measuredHeight
        val popup = dragPopupWindow ?: PopupWindow(preview, popupWidth, popupHeight, false).apply {
            isTouchable = false
            isOutsideTouchable = false
            isClippingEnabled = true
            elevation = dpF(6f)
        }.also { dragPopupWindow = it }

        val loc = IntArray(2)
        getLocationOnScreen(loc)
        var popupX = (loc[0] + (width - popupWidth) / 2)
            .coerceIn(margin, (windowWidth - popupWidth - margin).coerceAtLeast(margin))
        var popupY = (loc[1] - popupHeight - dp(8)).coerceAtLeast(0)
        if (Build.VERSION.SDK_INT >= 29) {
            popup.setIsLaidOutInScreen(true)
        } else {
            val inWindow = IntArray(2)
            anchor.getLocationOnScreen(loc)
            anchor.getLocationInWindow(inWindow)
            popupX -= loc[0] - inWindow[0]
            popupY -= loc[1] - inWindow[1]
        }

        runCatching {
            if (popup.isShowing) {
                popup.update(popupX, popupY, popupWidth, popupHeight)
            } else {
                popup.showAtLocation(anchor, Gravity.NO_GRAVITY, popupX, popupY)
            }
        }
    }

    private fun buildRoundedBg(
        @ColorInt fillColor: Int,
        radiusPx: Float,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
    }

    private fun buildUncertainSegmentBg(
        baseBg: Drawable,
        @ColorInt dashColor: Int,
    ): Drawable = object : Drawable() {
        private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.6f)
            strokeCap = Paint.Cap.ROUND
            color = dashColor
            pathEffect = DashPathEffect(floatArrayOf(dpF(3.5f), dpF(2.5f)), 0f)
        }

        override fun onBoundsChange(bounds: android.graphics.Rect) {
            super.onBoundsChange(bounds)
            baseBg.bounds = bounds
        }

        override fun draw(canvas: Canvas) {
            baseBg.draw(canvas)
            val b = bounds
            val insetX = dpF(8f)
            if (b.width() <= insetX * 2f) return
            val y = b.bottom - dpF(3f)
            canvas.drawLine(b.left + insetX, y, b.right - insetX, y, dashPaint)
        }

        override fun setAlpha(alpha: Int) {
            baseBg.alpha = alpha
            dashPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            baseBg.colorFilter = colorFilter
            dashPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private fun buildCircleBg(@ColorInt fillColor: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fillColor)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun dpF(value: Float): Float = value * resources.displayMetrics.density
}

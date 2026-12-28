package com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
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
import com.kazumaproject.android.flexbox.FlexboxLayout
import com.kazumaproject.markdownhelperkeyboard.R
import kotlin.math.abs
import kotlin.math.roundToInt

/** Theme palette applied to [BunsetsuEditBarView] to match the active keyboard theme/skin. */
data class BunsetsuEditBarThemeColors(
    @ColorInt val barBackground: Int,
    @ColorInt val bandSurface: Int,
    @ColorInt val bandStroke: Int,
    @ColorInt val textPrimary: Int,
    @ColorInt val textRuby: Int,
    @ColorInt val accent: Int,
    @ColorInt val accentContainer: Int,
    @ColorInt val onAccentContainer: Int,
    @ColorInt val uncertainTint: Int,
    @ColorInt val divider: Int,
    @ColorInt val onAccent: Int,
) {
    companion object {
        fun defaultForDarkMode(isDark: Boolean): BunsetsuEditBarThemeColors = if (isDark) {
            BunsetsuEditBarThemeColors(
                barBackground = Color.TRANSPARENT,
                bandSurface = Color.parseColor("#2A2D34"),
                bandStroke = Color.parseColor("#444954"),
                textPrimary = Color.parseColor("#F1F3F5"),
                textRuby = Color.parseColor("#AEB6C2"),
                accent = Color.parseColor("#7AA2F7"),
                accentContainer = Color.parseColor("#2D3F6B"),
                onAccentContainer = Color.parseColor("#E6EEFF"),
                uncertainTint = Color.parseColor("#4A3B22"),
                divider = Color.parseColor("#545A68"),
                onAccent = Color.parseColor("#0F172A"),
            )
        } else {
            BunsetsuEditBarThemeColors(
                barBackground = Color.TRANSPARENT,
                bandSurface = Color.parseColor("#FFFFFF"),
                bandStroke = Color.parseColor("#D5DAE3"),
                textPrimary = Color.parseColor("#1B2029"),
                textRuby = Color.parseColor("#616B7A"),
                accent = Color.parseColor("#2563EB"),
                accentContainer = Color.parseColor("#DBEAFE"),
                onAccentContainer = Color.parseColor("#1E3A8A"),
                uncertainTint = Color.parseColor("#FEF3C7"),
                divider = Color.parseColor("#CBD2DC"),
                onAccent = Color.WHITE,
            )
        }
    }
}

/**
 * Interactive connected-pill bar displaying bunsetsu segments with per-kanji ruby,
 * uncertain-segment tinting, wide hairline tap-to-join + Undo, horizontal boundary
 * drag with a lifted kana preview [PopupWindow], and drag-to-split from the `+` chip.
 */
class BunsetsuEditBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    interface Listener {
        fun onSegmentTapped(segmentIndex: Int)
        fun onBoundaryTapJoin(rightSegmentIndex: Int)
        fun onBoundaryEditCommitted(outcome: BoundaryEditOutcome)
        fun onUndoJoinClicked()
        fun onConfirmClicked()
        fun onRegisterWordClicked(segmentIndex: Int) {}
    }

    var listener: Listener? = null

    private val rootRow: LinearLayout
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
    private var wrapResizeRunnable: Runnable? = null

    private var dragPopupWindow: PopupWindow? = null
    private var dragPopupContent: LinearLayout? = null
    private var currentItems: List<BunsetsuBandItem> = emptyList()
    private var currentFocusedIndex: Int = -1
    private var currentUndoIndex: Int = -1
    private var currentMaxLines: Int = 1
    private var currentHighlightUncertain: Boolean = true
    private var colors: BunsetsuEditBarThemeColors = BunsetsuEditBarThemeColors.defaultForDarkMode(false)

    init {
        LayoutInflater.from(context).inflate(R.layout.view_bunsetsu_edit_bar, this, true)
        rootRow = findViewById(R.id.bunsetsu_bar_root)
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
        applyThemeColors(colors)
    }

    fun applyThemeColors(themeColors: BunsetsuEditBarThemeColors) {
        colors = themeColors
        rootRow.setBackgroundColor(themeColors.barBackground)
        confirmButton.background = buildCircleRippleBg(
            ColorUtils.setAlphaComponent(themeColors.accent, 36),
        )
        confirmButton.setColorFilter(themeColors.accent)
        registerWordButton.background = buildCircleRippleBg(
            ColorUtils.setAlphaComponent(themeColors.bandSurface, 235),
            strokeColor = themeColors.bandStroke,
        )
        registerWordButton.setColorFilter(themeColors.textPrimary)
        splitButton.background = buildCircleRippleBg(
            ColorUtils.setAlphaComponent(themeColors.bandSurface, 235),
            strokeColor = themeColors.bandStroke,
        )
        splitButton.setColorFilter(themeColors.textPrimary)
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
    ) {
        currentItems = items
        currentFocusedIndex = focusedIndex
        currentUndoIndex = undoSegmentIndex
        currentMaxLines = maxLines.coerceIn(1, 2)
        currentHighlightUncertain = highlightUncertain

        val focusedCanRegister = allowWordRegister &&
            focusedIndex in items.indices &&
            items[focusedIndex].reading.isNotBlank()
        registerWordButton.visibility = if (focusedCanRegister) View.VISIBLE else View.GONE

        val focusedCanSplit = focusedIndex in items.indices &&
            items[focusedIndex].reading.codePointCount(0, items[focusedIndex].reading.length) >= 2
        splitButton.visibility = if (focusedCanSplit) View.VISIBLE else View.GONE

        singleScroll.visibility = if (currentMaxLines == 1) View.VISIBLE else View.GONE
        wrapScroll.visibility = if (currentMaxLines == 2) View.VISIBLE else View.GONE
        clearWrapResizeRunnable()
        if (currentMaxLines == 2) {
            val resizeRunnable = Runnable {
                wrapResizeRunnable = null
                val maxWrapHeight = dp(96)
                val lp = wrapScroll.layoutParams ?: return@Runnable
                if (wrapBand.measuredHeight > maxWrapHeight) {
                    if (lp.height != maxWrapHeight) {
                        lp.height = maxWrapHeight
                        wrapScroll.layoutParams = lp
                    }
                } else if (lp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    wrapScroll.layoutParams = lp
                }
            }
            wrapResizeRunnable = resizeRunnable
            wrapScroll.post(resizeRunnable)
        }

        rebuildSegments()
        scheduleUndoExpiry(undoSegmentIndex, undoRemainingMs)
    }

    fun isDragPopupShowing(): Boolean = dragPopupWindow?.isShowing == true

    fun hasPendingUndoTimer(): Boolean = undoClearRunnable != null

    fun hasPendingWrapResize(): Boolean = wrapResizeRunnable != null

    private fun clearWrapResizeRunnable() {
        val runnable = wrapResizeRunnable ?: return
        wrapResizeRunnable = null
        wrapScroll.removeCallbacks(runnable)
    }

    fun dismissDragPopup() {
        val popup = dragPopupWindow
        dragPopupWindow = null
        dragPopupContent = null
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
        clearWrapResizeRunnable()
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
            clearWrapResizeRunnable()
        }
    }

    override fun onDetachedFromWindow() {
        dismissDragPopup()
        clearUndoTimer()
        clearWrapResizeRunnable()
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

    private fun scheduleUndoExpiry(undoSegmentIndex: Int, remainingMs: Long) {
        clearUndoTimer()
        if (undoSegmentIndex !in currentItems.indices || remainingMs <= 0L) return
        val runnable = Runnable {
            undoClearRunnable = null
            if (currentUndoIndex != -1) {
                currentUndoIndex = -1
                rebuildSegments()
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
                background = buildRoundedBg(colors.bandSurface, dpF(17f), colors.bandStroke, dp(1))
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
                focused = index == currentFocusedIndex,
                showUndo = index == currentUndoIndex,
                wrapped = wrapped,
            )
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
                    addView(handle, LinearLayout.LayoutParams(dp(18), dp(38)))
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
                focused -> colors.accentContainer
                isUncertainStyle -> colors.uncertainTint
                wrapped -> colors.bandSurface
                else -> Color.TRANSPARENT
            }
            val strokeColor = when {
                focused -> colors.accent
                wrapped -> colors.bandStroke
                else -> Color.TRANSPARENT
            }
            val strokeWidth = if (focused) dp(2).coerceAtLeast(2) else if (wrapped) dp(1) else 0
            val baseBg = buildRoundedBg(bgColor, dpF(13f), strokeColor, strokeWidth)
            background = if (isUncertainStyle) {
                buildUncertainSegmentBg(
                    baseBg = baseBg,
                    dashColor = ColorUtils.setAlphaComponent(this@BunsetsuEditBarView.colors.accent, 175),
                )
            } else {
                baseBg
            }
            setOnClickListener { listener?.onSegmentTapped(index) }
        }

        val textColor = if (focused) colors.onAccentContainer else colors.textPrimary
        val rubyColor = if (focused) {
            ColorUtils.setAlphaComponent(colors.onAccentContainer, 210)
        } else {
            colors.textRuby
        }

        val rubySpans = BunsetsuRubySplitter.split(item.displayText, item.reading)
        val rubyGroup = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        val hasAnyRuby = rubySpans.any { it.ruby.isNotEmpty() }
        for (span in rubySpans) {
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            if (hasAnyRuby) {
                cell.addView(
                    TextView(context).apply {
                        text = span.ruby
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                        setTextColor(rubyColor)
                        includeFontPadding = false
                        maxLines = 1
                    },
                )
            }
            cell.addView(
                TextView(context).apply {
                    text = span.base
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(textColor)
                    typeface = if (focused) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    includeFontPadding = false
                    maxLines = 1
                },
            )
            rubyGroup.addView(cell)
        }
        row.addView(rubyGroup)

        if (showUndo) {
            val undoBadge = TextView(context).apply {
                text = "↶"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(colors.onAccent)
                gravity = Gravity.CENTER
                minimumWidth = dp(24)
                minimumHeight = dp(24)
                background = buildRoundedBg(colors.accent, dpF(12f), Color.TRANSPARENT, 0)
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

    @SuppressLint("ClickableViewAccessibility")
    private fun buildBoundaryHandle(
        rightSegmentIndex: Int,
        originBoundaryCp: Int,
        leftText: String,
        rightText: String,
    ): View {
        val handle = FrameLayout(context).apply {
            minimumWidth = dp(22)
            minimumHeight = dp(36)
            contentDescription = context.getString(
                R.string.bunsetsu_edit_bar_boundary_cd,
                leftText,
                rightText,
            )
            addView(
                View(context).apply {
                    setBackgroundColor(colors.divider)
                },
                LayoutParams(dp(1).coerceAtLeast(1), dp(22), Gravity.CENTER),
            )
            layoutParams = if (currentMaxLines == 2) {
                FlexboxLayout.LayoutParams(dp(22), dp(36))
            } else {
                LinearLayout.LayoutParams(dp(22), dp(36))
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
                        val stepPx = dpF(18f).coerceAtLeast(1f)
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
                    val stepPx = dpF(18f).coerceAtLeast(1f)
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

    private fun showOrUpdateDragPopup(
        items: List<BunsetsuBandItem>,
        outcome: BoundaryEditOutcome,
        cursorCp: Int,
    ) {
        val fullReading = items.joinToString("") { it.reading }
        val cps = ArrayList<String>(outcome.charRoles.size)
        var offset = 0
        while (offset < fullReading.length) {
            val cp = fullReading.codePointAt(offset)
            cps.add(String(Character.toChars(cp)))
            offset += Character.charCount(cp)
        }
        if (cps.isEmpty()) return

        val row = dragPopupContent ?: LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = buildRoundedBg(colors.bandSurface, dpF(12f), colors.bandStroke, dp(1))
            elevation = dpF(6f)
        }.also { dragPopupContent = it }

        row.removeAllViews()
        for (i in 0..cps.size) {
            if (i == cursorCp) {
                row.addView(
                    View(context).apply {
                        setBackgroundColor(colors.accent)
                    },
                    LinearLayout.LayoutParams(dp(2).coerceAtLeast(2), dp(26)),
                )
            }
            if (i < cps.size) {
                val role = outcome.charRoles.getOrNull(i) ?: CharChangeRole.KEEP
                val cellBg = when (role) {
                    CharChangeRole.KEEP -> Color.TRANSPARENT
                    CharChangeRole.MOVED, CharChangeRole.SPLIT -> colors.accentContainer
                    CharChangeRole.MERGED, CharChangeRole.AUTO_RESEGMENT -> colors.uncertainTint
                }
                val cellTextColor = when (role) {
                    CharChangeRole.MOVED, CharChangeRole.SPLIT -> colors.onAccentContainer
                    else -> colors.textPrimary
                }
                row.addView(
                    TextView(context).apply {
                        text = cps[i]
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        setTextColor(cellTextColor)
                        typeface = if (role != CharChangeRole.KEEP) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                        gravity = Gravity.CENTER
                        minimumWidth = dp(20)
                        setPadding(dp(3), dp(3), dp(3), dp(3))
                        background = buildRoundedBg(cellBg, dpF(5f), Color.TRANSPARENT, 0)
                    },
                )
            }
        }

        val popup = dragPopupWindow ?: PopupWindow(
            row,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false,
        ).apply {
            isTouchable = false
            isOutsideTouchable = false
            isClippingEnabled = true
        }.also { dragPopupWindow = it }

        row.measure(
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val popupX = (loc[0] + (width - row.measuredWidth) / 2).coerceAtLeast(dp(4))
        val popupY = (loc[1] - row.measuredHeight - dp(8)).coerceAtLeast(0)

        runCatching {
            if (popup.isShowing) {
                popup.update(popupX, popupY, row.measuredWidth, row.measuredHeight)
            } else {
                popup.showAtLocation(this, Gravity.NO_GRAVITY, popupX, popupY)
            }
        }
    }

    private fun buildRoundedBg(
        @ColorInt fillColor: Int,
        radiusPx: Float,
        @ColorInt strokeColor: Int,
        strokeWidthPx: Int,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        if (strokeWidthPx > 0 && strokeColor != Color.TRANSPARENT) {
            setStroke(strokeWidthPx, strokeColor)
        }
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

    private fun buildCircleRippleBg(
        @ColorInt fillColor: Int,
        @ColorInt strokeColor: Int = Color.TRANSPARENT,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fillColor)
        if (strokeColor != Color.TRANSPARENT) {
            setStroke(dp(1), strokeColor)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun dpF(value: Float): Float = value * resources.displayMetrics.density
}

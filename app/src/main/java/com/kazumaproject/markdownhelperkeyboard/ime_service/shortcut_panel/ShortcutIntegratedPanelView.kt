package com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontAware
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.user_template.database.UserTemplate
import java.util.Calendar

/**
 * Keyboard-integrated panel for Templates, Text Macros, and Calendar/Date Picker (Option A).
 *
 * Visually mirrors the Gboard-style Clipboard surface (`CustomSymbolKeyboardView`) and strictly
 * releases every handler, runnable, popup, adapter, and callback in [onDetachedFromWindow] and
 * [release] to prevent memory leaks.
 */
class ShortcutIntegratedPanelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ConstraintLayout(context, attrs, defStyleAttr), KeyboardFontAware {

    private var currentMode: ShortcutPanelMode = ShortcutPanelMode.TEMPLATE
    private var colors: ShortcutPanelColors = ShortcutPanelColors.defaultLight()
    private var fontSnapshot: KeyboardFontSnapshot = KeyboardFontApplicator.processSnapshot

    private var allTemplates: List<UserTemplate> = emptyList()
    private var pinnedTemplateIds: Set<String> = emptySet()
    private var selectedTemplateGroup: TemplateGroupKey = TemplateGroupKey.ALL
    private var filteredTemplates: List<ShortcutTemplateEntry> = emptyList()

    private var allMacros: List<ShortcutMacroEntry> = emptyList()
    private var selectedMacroFilter: MacroFilterKey = MacroFilterKey.ALL
    private var filteredMacros: List<ShortcutMacroEntry> = emptyList()

    private var formatConfig: CalendarDateFormatConfig = CalendarDateFormatConfig()
    private var selectedDate: Calendar = Calendar.getInstance()
    private var displayYear: Int = selectedDate.get(Calendar.YEAR)
    private var displayMonthZeroBased: Int = selectedDate.get(Calendar.MONTH)
    private var currentMonthGrid: CalendarMonthGrid? = null

    private var onTemplateSelected: ((UserTemplate) -> Unit)? = null
    private var onToggleTemplatePin: ((Int) -> Unit)? = null
    private var onOpenTemplateSettings: (() -> Unit)? = null
    private var onMacroSelected: ((Long) -> Unit)? = null
    private var onOpenMacroSettings: (() -> Unit)? = null
    private var onDateTextSelected: ((String) -> Unit)? = null
    private var onOpenCalendarFormatSettings: (() -> Unit)? = null
    private var onSwitchMode: ((ShortcutPanelMode) -> Unit)? = null
    private var onSwitchToClipboard: (() -> Unit)? = null
    private var onReturnRequested: (() -> Unit)? = null
    private var onBackspaceRequested: (() -> Unit)? = null

    private var activeActionPopup: PopupWindow? = null

    private val clockHandler = Handler(Looper.getMainLooper())
    private var clockRunnable: Runnable? = null

    private val deleteHandler = Handler(Looper.getMainLooper())
    private var deleteRepeatRunnable: Runnable? = null

    // View hierarchy references
    private val rootColumn: LinearLayout
    private val headerBar: LinearLayout
    private val headerScroll: HorizontalScrollView
    private val headerChipContainer: LinearLayout
    private val headerDateReadout: TextView
    private val headerSettingsBtn: ImageButton
    private val headerDivider: View

    private val contentFrame: FrameLayout
    private val templatePage: FrameLayout
    private val templateRecycler: RecyclerView
    private val templateEmptyBox: LinearLayout
    private val templateEmptyText: TextView
    private val templateEmptyBtn: TextView

    private val macroPage: FrameLayout
    private val macroRecycler: RecyclerView
    private val macroEmptyBox: LinearLayout
    private val macroEmptyText: TextView
    private val macroEmptyBtn: TextView

    private val calendarPage: LinearLayout
    private val calendarLeftPane: LinearLayout
    private val calendarPrevBtn: ImageButton
    private val calendarMonthTitle: TextView
    private val calendarNextBtn: ImageButton
    private val calendarWeekdayRow: LinearLayout
    private val calendarWeekdayViews = ArrayList<TextView>(7)
    private val calendarDayCells = ArrayList<CircleDayCellView>(42)
    private val calendarPaneDivider: View
    private val calendarFormatRecycler: RecyclerView
    private val calendarEmptyBox: LinearLayout
    private val calendarEmptyText: TextView
    private val calendarEmptyBtn: TextView

    private val bottomDivider: View
    private val bottomBar: LinearLayout
    private val returnKeyBtn: TextView
    private val tabTemplate: TabWidgets
    private val tabMacro: TabWidgets
    private val tabCalendar: TabWidgets
    private val tabClipboard: TabWidgets
    private val backspaceBtn: ImageButton

    private val templateAdapter = TemplateCardAdapter()
    private val macroAdapter = MacroCardAdapter()
    private val formatAdapter = FormatRowAdapter()

    private data class TabWidgets(
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView,
    )

    private inner class CircleDayCellView(context: Context) : TextView(context) {
        private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var fillColor: Int? = null
        private var strokeColor: Int? = null
        private var strokeWidthPx: Float = 0f

        fun setCircleStyle(fillColor: Int?, strokeColor: Int?, strokeWidthPx: Float) {
            this.fillColor = fillColor
            this.strokeColor = strokeColor
            this.strokeWidthPx = strokeWidthPx
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val fill = fillColor
            val stroke = strokeColor
            val cx = width / 2f
            val cy = height / 2f
            val maxRadius = (minOf(width, height) / 2f - 2f * density).coerceAtLeast(1f)
            if (fill != null) {
                circlePaint.style = Paint.Style.FILL
                circlePaint.color = fill
                canvas.drawCircle(cx, cy, maxRadius, circlePaint)
            }
            if (stroke != null && strokeWidthPx > 0f) {
                circlePaint.style = Paint.Style.STROKE
                circlePaint.strokeWidth = strokeWidthPx
                circlePaint.color = stroke
                canvas.drawCircle(cx, cy, (maxRadius - strokeWidthPx / 2f).coerceAtLeast(1f), circlePaint)
            }
            super.onDraw(canvas)
        }
    }

    private val density: Float get() = resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).toInt()
    private fun dp(value: Int): Int = (value * density).toInt()

    private val isLandscape: Boolean
        get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    init {
        isClickable = true
        isFocusable = false

        rootColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(rootColumn)

        // Header bar
        headerBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(4), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(40),
            )
        }
        headerScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        headerChipContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        headerScroll.addView(headerChipContainer)
        headerDateReadout = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(6), 0, dp(4), 0)
            isVisible = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        headerSettingsBtn = ImageButton(context).apply {
            setImageResource(com.kazumaproject.core.R.drawable.baseline_settings_24)
            contentDescription = context.getString(R.string.shortcut_panel_settings_desc)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            setOnClickListener {
                when (currentMode) {
                    ShortcutPanelMode.TEMPLATE -> onOpenTemplateSettings?.invoke()
                    ShortcutPanelMode.TEXT_MACRO -> onOpenMacroSettings?.invoke()
                    ShortcutPanelMode.DATE_PICKER -> onOpenCalendarFormatSettings?.invoke()
                }
            }
        }
        headerBar.addView(headerScroll)
        headerBar.addView(headerDateReadout)
        headerBar.addView(headerSettingsBtn)
        rootColumn.addView(headerBar)

        headerDivider = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
        }
        rootColumn.addView(headerDivider)

        // Content Frame
        contentFrame = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        rootColumn.addView(contentFrame)

        // --- Template page ---
        templatePage = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        templateRecycler = RecyclerView(context).apply {
            layoutManager = GridLayoutManager(context, if (isLandscape) 4 else 2)
            adapter = templateAdapter
            setPadding(dp(6), dp(6), dp(6), dp(6))
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        val (tBox, tText, tBtn) = buildEmptyState(
            R.string.shortcut_panel_empty_templates,
            R.string.shortcut_panel_open_template_settings,
        ) { onOpenTemplateSettings?.invoke() }
        templateEmptyBox = tBox
        templateEmptyText = tText
        templateEmptyBtn = tBtn
        templatePage.addView(templateRecycler)
        templatePage.addView(templateEmptyBox)
        contentFrame.addView(templatePage)

        // --- Macro page ---
        macroPage = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            isVisible = false
        }
        macroRecycler = RecyclerView(context).apply {
            layoutManager = GridLayoutManager(context, if (isLandscape) 4 else 2)
            adapter = macroAdapter
            setPadding(dp(6), dp(6), dp(6), dp(6))
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        val (mBox, mText, mBtn) = buildEmptyState(
            R.string.shortcut_panel_empty_macros,
            R.string.shortcut_panel_open_macro_settings,
        ) { onOpenMacroSettings?.invoke() }
        macroEmptyBox = mBox
        macroEmptyText = mText
        macroEmptyBtn = mBtn
        macroPage.addView(macroRecycler)
        macroPage.addView(macroEmptyBox)
        contentFrame.addView(macroPage)

        // --- Calendar page (Option A: 2-pane mini calendar + live format list) ---
        calendarPage = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            isVisible = false
        }
        calendarLeftPane = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
            layoutParams = if (isLandscape) {
                LinearLayout.LayoutParams(dp(240), LinearLayout.LayoutParams.MATCH_PARENT)
            } else {
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.54f)
            }
        }
        val monthNavRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(26),
            )
        }
        calendarPrevBtn = ImageButton(context).apply {
            setImageResource(com.kazumaproject.core.R.drawable.baseline_arrow_left_24)
            contentDescription = context.getString(R.string.shortcut_panel_prev_month_desc)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(2), dp(2), dp(2), dp(2))
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(26))
            setOnClickListener { shiftDisplayedMonth(-1) }
        }
        calendarMonthTitle = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        calendarNextBtn = ImageButton(context).apply {
            setImageResource(com.kazumaproject.core.R.drawable.baseline_arrow_right_24)
            contentDescription = context.getString(R.string.shortcut_panel_next_month_desc)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(2), dp(2), dp(2), dp(2))
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(26))
            setOnClickListener { shiftDisplayedMonth(1) }
        }
        monthNavRow.addView(calendarPrevBtn)
        monthNavRow.addView(calendarMonthTitle)
        monthNavRow.addView(calendarNextBtn)
        calendarLeftPane.addView(monthNavRow)

        calendarWeekdayRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(16),
            )
        }
        val weekdayLabels = listOf("日", "月", "火", "水", "木", "金", "土")
        weekdayLabels.forEach { label ->
            val tv = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            }
            calendarWeekdayViews += tv
            calendarWeekdayRow.addView(tv)
        }
        calendarLeftPane.addView(calendarWeekdayRow)

        val gridContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        for (week in 0 until 6) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f,
                )
            }
            for (dow in 0 until 7) {
                val cellIndex = week * 7 + dow
                val cellView = CircleDayCellView(context).apply {
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    isClickable = true
                    isFocusable = false
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                    setOnClickListener {
                        val cell = currentMonthGrid?.cells?.getOrNull(cellIndex) ?: return@setOnClickListener
                        onCalendarCellTapped(cell)
                    }
                }
                calendarDayCells += cellView
                row.addView(cellView)
            }
            gridContainer.addView(row)
        }
        calendarLeftPane.addView(gridContainer)
        calendarPage.addView(calendarLeftPane)

        calendarPaneDivider = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(1, LinearLayout.LayoutParams.MATCH_PARENT)
        }
        calendarPage.addView(calendarPaneDivider)

        val rightPane = FrameLayout(context).apply {
            layoutParams = if (isLandscape) {
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            } else {
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.46f)
            }
        }
        calendarFormatRecycler = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = formatAdapter
            setPadding(dp(6), dp(5), dp(6), dp(5))
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        val (cBox, cText, cBtn) = buildEmptyState(
            R.string.shortcut_panel_empty_formats,
            R.string.shortcut_panel_open_format_settings,
        ) { onOpenCalendarFormatSettings?.invoke() }
        calendarEmptyBox = cBox
        calendarEmptyText = cText
        calendarEmptyBtn = cBtn
        rightPane.addView(calendarFormatRecycler)
        rightPane.addView(calendarEmptyBox)
        calendarPage.addView(rightPane)
        contentFrame.addView(calendarPage)

        // Bottom divider & unified navigation bar
        bottomDivider = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
        }
        rootColumn.addView(bottomDivider)

        bottomBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(46),
            )
        }

        returnKeyBtn = TextView(context).apply {
            text = context.getString(R.string.shortcut_panel_return_key)
            contentDescription = context.getString(R.string.shortcut_panel_return_desc)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            isClickable = true
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(36)).apply {
                marginEnd = dp(4)
            }
            setOnClickListener { onReturnRequested?.invoke() }
        }
        bottomBar.addView(returnKeyBtn)

        val tabsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        tabTemplate = buildTab(
            com.kazumaproject.core.R.drawable.book_3_24px,
            R.string.shortcut_panel_tab_template,
        ) { selectMode(ShortcutPanelMode.TEMPLATE, notify = true) }
        tabMacro = buildTab(
            R.drawable.ic_shortcut_macro_bolt_24,
            R.string.shortcut_panel_tab_macro,
        ) { selectMode(ShortcutPanelMode.TEXT_MACRO, notify = true) }
        tabCalendar = buildTab(
            com.kazumaproject.core.R.drawable.calendar_today_24px,
            R.string.shortcut_panel_tab_calendar,
        ) { selectMode(ShortcutPanelMode.DATE_PICKER, notify = true) }
        tabClipboard = buildTab(
            R.drawable.shortcut_clip_board,
            R.string.shortcut_panel_tab_clipboard,
        ) {
            dismissActionPopup()
            stopClockTicker()
            onSwitchToClipboard?.invoke()
        }
        tabsRow.addView(tabTemplate.container)
        tabsRow.addView(tabMacro.container)
        tabsRow.addView(tabCalendar.container)
        tabsRow.addView(tabClipboard.container)
        bottomBar.addView(tabsRow)

        backspaceBtn = ImageButton(context).apply {
            setImageResource(com.kazumaproject.core.R.drawable.baseline_backspace_24)
            contentDescription = context.getString(R.string.shortcut_panel_delete_desc)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(36)).apply {
                marginStart = dp(4)
            }
            installRepeatDeleteTouchListener(this)
        }
        bottomBar.addView(backspaceBtn)
        rootColumn.addView(bottomBar)

        applyColorsInternal()
        renderMode()
    }

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        fontSnapshot = snapshot
        applyFontRecursively(this)
    }

    private fun applyFontRecursively(view: View) {
        if (view is TextView) {
            KeyboardFontApplicator.apply(view, fontSnapshot)
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyFontRecursively(view.getChildAt(i))
            }
        }
    }

    fun setCallbacks(
        onTemplateSelected: (UserTemplate) -> Unit,
        onToggleTemplatePin: (Int) -> Unit,
        onOpenTemplateSettings: () -> Unit,
        onMacroSelected: (Long) -> Unit,
        onOpenMacroSettings: () -> Unit,
        onDateTextSelected: (String) -> Unit,
        onOpenCalendarFormatSettings: () -> Unit,
        onSwitchMode: (ShortcutPanelMode) -> Unit,
        onSwitchToClipboard: () -> Unit,
        onReturnRequested: () -> Unit,
        onBackspaceRequested: () -> Unit,
    ) {
        this.onTemplateSelected = onTemplateSelected
        this.onToggleTemplatePin = onToggleTemplatePin
        this.onOpenTemplateSettings = onOpenTemplateSettings
        this.onMacroSelected = onMacroSelected
        this.onOpenMacroSettings = onOpenMacroSettings
        this.onDateTextSelected = onDateTextSelected
        this.onOpenCalendarFormatSettings = onOpenCalendarFormatSettings
        this.onSwitchMode = onSwitchMode
        this.onSwitchToClipboard = onSwitchToClipboard
        this.onReturnRequested = onReturnRequested
        this.onBackspaceRequested = onBackspaceRequested
    }

    fun applyColors(newColors: ShortcutPanelColors) {
        colors = newColors
        applyColorsInternal()
        renderHeader()
        renderTabs()
        renderCalendarGrid()
        templateAdapter.notifyDataSetChanged()
        macroAdapter.notifyDataSetChanged()
        formatAdapter.notifyDataSetChanged()
    }

    fun setMode(mode: ShortcutPanelMode) {
        ensureAdaptersAttached()
        selectMode(mode, notify = false)
    }

    fun updateTemplates(templates: List<UserTemplate>, pinnedIds: Set<String>) {
        allTemplates = templates
        pinnedTemplateIds = pinnedIds
        val entries = ShortcutTemplateGrouping.buildEntries(templates, pinnedIds)
        val groups = ShortcutTemplateGrouping.availableGroups(entries)
        if (selectedTemplateGroup !in groups) {
            selectedTemplateGroup = TemplateGroupKey.ALL
        }
        filteredTemplates = ShortcutTemplateGrouping.filter(entries, selectedTemplateGroup)
        ensureAdaptersAttached()
        templateAdapter.notifyDataSetChanged()
        updateEmptyStates()
        if (currentMode == ShortcutPanelMode.TEMPLATE) {
            renderHeader()
        }
    }

    fun updateMacros(macros: List<ShortcutMacroEntry>) {
        allMacros = macros
        filteredMacros = ShortcutMacroClassifier.filter(macros, selectedMacroFilter)
        ensureAdaptersAttached()
        macroAdapter.notifyDataSetChanged()
        updateEmptyStates()
        if (currentMode == ShortcutPanelMode.TEXT_MACRO) {
            renderHeader()
        }
    }

    fun updateCalendarFormats(config: CalendarDateFormatConfig) {
        formatConfig = config.normalized()
        ensureAdaptersAttached()
        formatAdapter.notifyDataSetChanged()
        updateEmptyStates()
        syncClockTicker()
    }

    fun resetCalendarToToday() {
        val now = Calendar.getInstance()
        selectedDate = now
        displayYear = now.get(Calendar.YEAR)
        displayMonthZeroBased = now.get(Calendar.MONTH)
        renderCalendarGrid()
        formatAdapter.notifyDataSetChanged()
        if (currentMode == ShortcutPanelMode.DATE_PICKER) {
            renderHeader()
        }
    }

    fun dismissPopups() {
        dismissActionPopup()
    }

    /**
     * Releases every callback, popup, handler runnable, and RecyclerView adapter so detached
     * panel instances never retain IME services, contexts, or item view holders.
     */
    fun release() {
        dismissActionPopup()
        stopClockTicker()
        stopDeleteRepeat()
        headerChipContainer.removeAllViews()
        templateRecycler.adapter = null
        macroRecycler.adapter = null
        calendarFormatRecycler.adapter = null
        onTemplateSelected = null
        onToggleTemplatePin = null
        onOpenTemplateSettings = null
        onMacroSelected = null
        onOpenMacroSettings = null
        onDateTextSelected = null
        onOpenCalendarFormatSettings = null
        onSwitchMode = null
        onSwitchToClipboard = null
        onReturnRequested = null
        onBackspaceRequested = null
    }

    private fun ensureAdaptersAttached() {
        if (templateRecycler.adapter == null) templateRecycler.adapter = templateAdapter
        if (macroRecycler.adapter == null) macroRecycler.adapter = macroAdapter
        if (calendarFormatRecycler.adapter == null) calendarFormatRecycler.adapter = formatAdapter
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE) {
            dismissActionPopup()
            stopClockTicker()
            stopDeleteRepeat()
        } else {
            syncClockTicker()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateOrientationSizing()
        if (currentMode == ShortcutPanelMode.DATE_PICKER) {
            renderCalendarGrid()
        }
        syncClockTicker()
    }

    override fun onDetachedFromWindow() {
        dismissActionPopup()
        stopClockTicker()
        stopDeleteRepeat()
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateOrientationSizing()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val resolvedHeightSpec = if (heightMode == MeasureSpec.UNSPECIFIED ||
            (heightMode == MeasureSpec.AT_MOST && layoutParams?.height == ViewGroup.LayoutParams.WRAP_CONTENT)
        ) {
            MeasureSpec.makeMeasureSpec(dp(if (isLandscape) 180 else 256), MeasureSpec.EXACTLY)
        } else {
            heightMeasureSpec
        }
        super.onMeasure(widthMeasureSpec, resolvedHeightSpec)
    }

    private fun updateOrientationSizing() {
        val span = if (isLandscape) 4 else 2
        (templateRecycler.layoutManager as? GridLayoutManager)?.spanCount = span
        (macroRecycler.layoutManager as? GridLayoutManager)?.spanCount = span
        val leftLp = calendarLeftPane.layoutParams as? LinearLayout.LayoutParams
        val rightLp = calendarPaneDivider.nextRightSibling()?.layoutParams as? LinearLayout.LayoutParams
        if (leftLp != null && rightLp != null) {
            if (isLandscape) {
                leftLp.width = dp(240)
                leftLp.weight = 0f
                rightLp.width = 0
                rightLp.weight = 1f
            } else {
                leftLp.width = 0
                leftLp.weight = 0.54f
                rightLp.width = 0
                rightLp.weight = 0.46f
            }
            calendarLeftPane.layoutParams = leftLp
            calendarPaneDivider.nextRightSibling()?.layoutParams = rightLp
        }
    }

    private fun View.nextRightSibling(): View? {
        val parentGroup = parent as? ViewGroup ?: return null
        val index = parentGroup.indexOfChild(this)
        return if (index >= 0 && index + 1 < parentGroup.childCount) parentGroup.getChildAt(index + 1) else null
    }

    private fun selectMode(mode: ShortcutPanelMode, notify: Boolean) {
        val changed = currentMode != mode
        currentMode = mode
        dismissActionPopup()
        if (mode == ShortcutPanelMode.DATE_PICKER) {
            updateCalendarFormats(formatConfig)
        }
        renderMode()
        syncClockTicker()
        if (changed && notify) {
            onSwitchMode?.invoke(mode)
        }
    }

    private fun renderMode() {
        templatePage.isVisible = currentMode == ShortcutPanelMode.TEMPLATE
        macroPage.isVisible = currentMode == ShortcutPanelMode.TEXT_MACRO
        calendarPage.isVisible = currentMode == ShortcutPanelMode.DATE_PICKER
        renderHeader()
        renderTabs()
        updateEmptyStates()
        if (currentMode == ShortcutPanelMode.DATE_PICKER) {
            renderCalendarGrid()
        }
    }

    private fun updateEmptyStates() {
        val hasTemplates = filteredTemplates.isNotEmpty()
        templateRecycler.isVisible = hasTemplates
        templateEmptyBox.isVisible = !hasTemplates

        val hasMacros = filteredMacros.isNotEmpty()
        macroRecycler.isVisible = hasMacros
        macroEmptyBox.isVisible = !hasMacros

        val hasFormats = formatConfig.enabledItems.isNotEmpty()
        calendarFormatRecycler.isVisible = hasFormats
        calendarEmptyBox.isVisible = !hasFormats
    }

    private fun applyColorsInternal() {
        setBackgroundColor(colors.panelBackground)
        headerBar.setBackgroundColor(colors.headerBackground)
        headerDivider.setBackgroundColor(colors.dividerColor)
        headerDateReadout.setTextColor(colors.textSecondary)
        headerSettingsBtn.imageTintList = ColorStateList.valueOf(colors.iconMuted)
        headerSettingsBtn.background = roundedRipple(Color.TRANSPARENT, 999f)

        calendarPaneDivider.setBackgroundColor(colors.dividerColor)
        calendarMonthTitle.setTextColor(colors.textPrimary)
        calendarPrevBtn.imageTintList = ColorStateList.valueOf(colors.iconPrimary)
        calendarNextBtn.imageTintList = ColorStateList.valueOf(colors.iconPrimary)
        calendarPrevBtn.background = roundedRipple(Color.TRANSPARENT, 999f)
        calendarNextBtn.background = roundedRipple(Color.TRANSPARENT, 999f)
        calendarWeekdayViews.forEachIndexed { idx, tv ->
            val color = when (idx) {
                0 -> colors.sundayText
                6 -> colors.saturdayText
                else -> colors.textSecondary
            }
            tv.setTextColor(color)
        }

        listOf(templateEmptyText, macroEmptyText, calendarEmptyText).forEach {
            it.setTextColor(colors.textSecondary)
        }
        listOf(templateEmptyBtn, macroEmptyBtn, calendarEmptyBtn).forEach { btn ->
            btn.setTextColor(colors.accent)
            btn.background = roundedRipple(Color.TRANSPARENT, 999f, strokeColor = colors.accent, strokeWidthPx = dp(1).coerceAtLeast(1))
        }

        bottomDivider.setBackgroundColor(colors.dividerColor)
        bottomBar.setBackgroundColor(colors.bottomBarBackground)
        returnKeyBtn.setTextColor(colors.textPrimary)
        returnKeyBtn.background = roundedRipple(colors.bottomKeySurface, 12f, strokeColor = colors.cardBorder, strokeWidthPx = 1)
        backspaceBtn.imageTintList = ColorStateList.valueOf(colors.iconPrimary)
        backspaceBtn.background = roundedRipple(colors.bottomKeySurface, 12f, strokeColor = colors.cardBorder, strokeWidthPx = 1)
    }

    private fun renderHeader() {
        headerChipContainer.removeAllViews()
        when (currentMode) {
            ShortcutPanelMode.TEMPLATE -> {
                headerDateReadout.isVisible = false
                val entries = ShortcutTemplateGrouping.buildEntries(allTemplates, pinnedTemplateIds)
                val groups = ShortcutTemplateGrouping.availableGroups(entries)
                groups.forEach { group ->
                    val label = when (group) {
                        TemplateGroupKey.ALL -> context.getString(R.string.shortcut_panel_group_all)
                        TemplateGroupKey.PINNED -> context.getString(R.string.shortcut_panel_group_pinned)
                        else -> group.labelJa
                    }
                    addHeaderChip(label, selected = group == selectedTemplateGroup) {
                        selectedTemplateGroup = group
                        filteredTemplates = ShortcutTemplateGrouping.filter(entries, group)
                        templateAdapter.notifyDataSetChanged()
                        updateEmptyStates()
                        renderHeader()
                    }
                }
            }
            ShortcutPanelMode.TEXT_MACRO -> {
                headerDateReadout.isVisible = false
                val filters = listOf(
                    MacroFilterKey.ALL to context.getString(R.string.shortcut_panel_macro_filter_all),
                    MacroFilterKey.DIRECT to context.getString(R.string.shortcut_panel_macro_filter_direct),
                    MacroFilterKey.CONTEXT_REQUIRED to context.getString(R.string.shortcut_panel_macro_filter_context),
                )
                filters.forEach { (key, label) ->
                    addHeaderChip(label, selected = key == selectedMacroFilter) {
                        selectedMacroFilter = key
                        filteredMacros = ShortcutMacroClassifier.filter(allMacros, key)
                        macroAdapter.notifyDataSetChanged()
                        updateEmptyStates()
                        renderHeader()
                    }
                }
            }
            ShortcutPanelMode.DATE_PICKER -> {
                headerDateReadout.isVisible = true
                val dowLabel = CalendarDateFormatter.format("{E}", selectedDate, selectedDate.timeInMillis)
                headerDateReadout.text = context.getString(
                    R.string.shortcut_panel_calendar_selected_format,
                    selectedDate.get(Calendar.YEAR),
                    selectedDate.get(Calendar.MONTH) + 1,
                    selectedDate.get(Calendar.DAY_OF_MONTH),
                    dowLabel,
                )
                val today = Calendar.getInstance()
                val presets = listOf(
                    -1 to context.getString(R.string.shortcut_panel_date_yesterday),
                    0 to context.getString(R.string.shortcut_panel_date_today),
                    1 to context.getString(R.string.shortcut_panel_date_tomorrow),
                    7 to context.getString(R.string.shortcut_panel_date_next_week),
                )
                presets.forEach { (delta, label) ->
                    val target = ShortcutDateCalendarModel.offsetDaysFrom(today, delta)
                    val isSameDay = target.get(Calendar.YEAR) == selectedDate.get(Calendar.YEAR) &&
                        target.get(Calendar.MONTH) == selectedDate.get(Calendar.MONTH) &&
                        target.get(Calendar.DAY_OF_MONTH) == selectedDate.get(Calendar.DAY_OF_MONTH)
                    addHeaderChip(label, selected = isSameDay) {
                        selectedDate = target
                        displayYear = target.get(Calendar.YEAR)
                        displayMonthZeroBased = target.get(Calendar.MONTH)
                        renderCalendarGrid()
                        formatAdapter.notifyDataSetChanged()
                        renderHeader()
                    }
                }
            }
        }
    }

    private fun addHeaderChip(label: String, selected: Boolean, onClick: () -> Unit) {
        val chip = TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(if (selected) colors.onAccent else colors.chipText)
            setPadding(dp(11), dp(5), dp(11), dp(5))
            background = roundedRipple(
                fillColor = if (selected) colors.accent else colors.chipBackground,
                radiusDp = 999f,
            )
            KeyboardFontApplicator.apply(this, fontSnapshot)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(28),
            ).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { onClick() }
        }
        headerChipContainer.addView(chip)
    }

    private fun renderTabs() {
        styleTab(tabTemplate, active = currentMode == ShortcutPanelMode.TEMPLATE)
        styleTab(tabMacro, active = currentMode == ShortcutPanelMode.TEXT_MACRO)
        styleTab(tabCalendar, active = currentMode == ShortcutPanelMode.DATE_PICKER)
        styleTab(tabClipboard, active = false)
    }

    private fun styleTab(tab: TabWidgets, active: Boolean) {
        val tint = if (active) colors.accentSoftInk else colors.iconMuted
        tab.container.background = if (active) {
            roundedRipple(colors.accentSoft, 12f, strokeColor = ColorUtils.setAlphaComponent(colors.accent, 90), strokeWidthPx = 1)
        } else {
            roundedRipple(Color.TRANSPARENT, 12f)
        }
        tab.icon.imageTintList = ColorStateList.valueOf(if (active) colors.accent else colors.iconMuted)
        tab.label.setTextColor(tint)
        tab.label.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun buildTab(iconRes: Int, labelRes: Int, onClick: () -> Unit): TabWidgets {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = false
            setPadding(dp(2), dp(2), dp(2), dp(2))
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }
            setOnClickListener { onClick() }
        }
        val icon = ImageView(context).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        }
        val label = TextView(context).apply {
            setText(labelRes)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
        }
        container.addView(icon)
        container.addView(label)
        return TabWidgets(container, icon, label)
    }

    private fun buildEmptyState(
        messageRes: Int,
        buttonRes: Int,
        onAction: () -> Unit,
    ): Triple<LinearLayout, TextView, TextView> {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isVisible = false
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        val msg = TextView(context).apply {
            setText(messageRes)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        }
        val btn = TextView(context).apply {
            setText(buttonRes)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(14), dp(7), dp(14), dp(7))
            isClickable = true
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(8)
            }
            setOnClickListener { onAction() }
        }
        box.addView(msg)
        box.addView(btn)
        return Triple(box, msg, btn)
    }

    private fun shiftDisplayedMonth(delta: Int) {
        val (y, m) = ShortcutDateCalendarModel.shiftMonth(displayYear, displayMonthZeroBased, delta)
        displayYear = y
        displayMonthZeroBased = m
        renderCalendarGrid()
    }

    private fun onCalendarCellTapped(cell: CalendarDayCell) {
        selectedDate = cell.toCalendar(selectedDate.timeZone)
        if (!cell.isCurrentMonth) {
            displayYear = cell.year
            displayMonthZeroBased = cell.monthZeroBased
        }
        renderCalendarGrid()
        formatAdapter.notifyDataSetChanged()
        renderHeader()
    }

    private fun renderCalendarGrid() {
        val grid = ShortcutDateCalendarModel.buildMonthGrid(
            displayYear = displayYear,
            displayMonthZeroBased = displayMonthZeroBased,
            selectedDate = selectedDate,
        )
        currentMonthGrid = grid
        calendarMonthTitle.text = context.getString(
            R.string.shortcut_panel_calendar_month_format,
            grid.year,
            grid.monthOneBased,
        )
        val cellCount = grid.cells.size
        for (i in 0 until 42) {
            val view = calendarDayCells[i]
            val rowParent = view.parent as? View
            if (i >= cellCount) {
                view.isVisible = false
                if (i == 35) rowParent?.isVisible = false
                continue
            }
            if (i == 35) rowParent?.isVisible = true
            view.isVisible = true
            val cell = grid.cells[i]
            view.text = cell.dayOfMonth.toString()
            when {
                cell.isSelected -> {
                    view.setTextColor(colors.onAccent)
                    view.typeface = Typeface.DEFAULT_BOLD
                    view.alpha = 1f
                    view.setCircleStyle(fillColor = colors.accent, strokeColor = null, strokeWidthPx = 0f)
                    view.background = roundedRipple(Color.TRANSPARENT, 999f)
                }
                cell.isToday -> {
                    view.setTextColor(colors.accent)
                    view.typeface = Typeface.DEFAULT_BOLD
                    view.alpha = 1f
                    view.setCircleStyle(
                        fillColor = null,
                        strokeColor = colors.accent,
                        strokeWidthPx = dp(1.5f).coerceAtLeast(1).toFloat(),
                    )
                    view.background = roundedRipple(Color.TRANSPARENT, 999f)
                }
                else -> {
                    val baseColor = when (cell.dayOfWeek) {
                        Calendar.SUNDAY -> colors.sundayText
                        Calendar.SATURDAY -> colors.saturdayText
                        else -> colors.textPrimary
                    }
                    view.setTextColor(baseColor)
                    view.typeface = Typeface.DEFAULT
                    view.alpha = if (cell.isCurrentMonth) 1f else 0.36f
                    view.setCircleStyle(fillColor = null, strokeColor = null, strokeWidthPx = 0f)
                    view.background = roundedRipple(Color.TRANSPARENT, 999f)
                }
            }
            KeyboardFontApplicator.apply(view, fontSnapshot)
        }
    }

    private fun syncClockTicker() {
        val shouldTick = isAttachedToWindow &&
            visibility == View.VISIBLE &&
            currentMode == ShortcutPanelMode.DATE_PICKER &&
            formatConfig.enabledItems.any { CalendarDateFormatter.usesLiveClock(it.pattern) }
        if (!shouldTick) {
            stopClockTicker()
            return
        }
        if (clockRunnable != null) return
        val tick = object : Runnable {
            override fun run() {
                if (!isAttachedToWindow || visibility != View.VISIBLE || currentMode != ShortcutPanelMode.DATE_PICKER) {
                    stopClockTicker()
                    return
                }
                formatAdapter.refreshLiveClockRows(calendarFormatRecycler)
                clockHandler.postDelayed(this, CLOCK_TICK_MS)
            }
        }
        clockRunnable = tick
        clockHandler.postDelayed(tick, CLOCK_TICK_MS)
    }

    private fun stopClockTicker() {
        clockRunnable?.let { clockHandler.removeCallbacks(it) }
        clockRunnable = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installRepeatDeleteTouchListener(view: View) {
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.isPressed = true
                    onBackspaceRequested?.invoke()
                    stopDeleteRepeat()
                    val repeat = object : Runnable {
                        override fun run() {
                            if (!isAttachedToWindow || visibility != View.VISIBLE) {
                                stopDeleteRepeat()
                                return
                            }
                            onBackspaceRequested?.invoke()
                            deleteHandler.postDelayed(this, DELETE_REPEAT_INTERVAL_MS)
                        }
                    }
                    deleteRepeatRunnable = repeat
                    deleteHandler.postDelayed(repeat, DELETE_REPEAT_INITIAL_DELAY_MS)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    stopDeleteRepeat()
                    true
                }
                else -> false
            }
        }
    }

    private fun stopDeleteRepeat() {
        deleteRepeatRunnable?.let { deleteHandler.removeCallbacks(it) }
        deleteRepeatRunnable = null
    }

    private fun showTemplateActionPopup(anchor: View, entry: ShortcutTemplateEntry) {
        dismissActionPopup()
        val menu = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(this@ShortcutIntegratedPanelView.colors.popoverBackground)
                setStroke(1, this@ShortcutIntegratedPanelView.colors.popoverBorder)
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        fun addAction(label: String, onClick: () -> Unit) {
            val tv = TextView(context).apply {
                text = label
                setTextColor(colors.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setPadding(dp(12), dp(9), dp(14), dp(9))
                background = roundedRipple(Color.TRANSPARENT, 8f)
                KeyboardFontApplicator.apply(this, fontSnapshot)
                setOnClickListener {
                    dismissActionPopup()
                    onClick()
                }
            }
            menu.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        addAction(context.getString(R.string.shortcut_panel_menu_insert)) {
            onTemplateSelected?.invoke(entry.template)
        }
        addAction(
            context.getString(
                if (entry.isPinned) R.string.shortcut_panel_menu_unpin else R.string.shortcut_panel_menu_pin,
            ),
        ) {
            onToggleTemplatePin?.invoke(entry.template.id)
        }
        addAction(context.getString(R.string.shortcut_panel_menu_edit_templates)) {
            onOpenTemplateSettings?.invoke()
        }

        menu.measure(
            MeasureSpec.makeMeasureSpec(dp(200), MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        val popupWidth = menu.measuredWidth.coerceAtLeast(dp(150))
        val popup = PopupWindow(menu, popupWidth, menu.measuredHeight, false).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            elevation = 8f * density
            setOnDismissListener {
                if (activeActionPopup === this) activeActionPopup = null
            }
        }
        activeActionPopup = popup
        runCatching {
            popup.showAsDropDown(anchor, -(popupWidth - anchor.width).coerceAtLeast(0), 0)
        }.onFailure {
            if (activeActionPopup === popup) activeActionPopup = null
        }
    }

    private fun dismissActionPopup() {
        val current = activeActionPopup ?: return
        activeActionPopup = null
        if (current.isShowing) {
            runCatching { current.dismiss() }
        }
    }

    private fun roundedRipple(
        fillColor: Int,
        radiusDp: Float,
        strokeColor: Int? = null,
        strokeWidthPx: Int = 0,
    ): RippleDrawable {
        val radiusPx = radiusDp * density
        val content = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
            if (strokeColor != null && strokeWidthPx > 0) {
                setStroke(strokeWidthPx, strokeColor)
            }
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(colors.rippleColor), content, mask)
    }

    // --- Adapters ---

    private inner class TemplateCardAdapter : RecyclerView.Adapter<TemplateCardAdapter.Holder>() {
        inner class Holder(
            val card: LinearLayout,
            val pinIcon: ImageView,
            val readingView: TextView,
            val moreBtn: ImageButton,
            val bodyView: TextView,
        ) : RecyclerView.ViewHolder(card)

        override fun getItemCount(): Int = filteredTemplates.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(7), dp(6), dp(8))
                isClickable = true
                isFocusable = false
                layoutParams = ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    val m = dp(3)
                    setMargins(m, m, m, m)
                }
            }
            val topRow = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            val pinIcon = ImageView(parent.context).apply {
                setImageResource(com.kazumaproject.symbol_keyboard.R.drawable.ic_clipboard_pin_24)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(13), dp(13)).apply {
                    marginEnd = dp(3)
                }
            }
            val readingView = TextView(parent.context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val moreBtn = ImageButton(parent.context).apply {
                setImageResource(com.kazumaproject.core.R.drawable.more_vert_24px)
                contentDescription = context.getString(R.string.shortcut_panel_more_desc)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(4), dp(2), dp(4), dp(2))
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(24))
            }
            topRow.addView(pinIcon)
            topRow.addView(readingView)
            topRow.addView(moreBtn)

            val bodyView = TextView(parent.context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                maxLines = 3
                minLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), dp(4), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            card.addView(topRow)
            card.addView(bodyView)
            return Holder(card, pinIcon, readingView, moreBtn, bodyView)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = filteredTemplates[position]
            val fill = if (entry.isPinned) colors.pinnedCardBackground else colors.cardBackground
            val border = if (entry.isPinned) colors.pinnedCardBorder else colors.cardBorder
            holder.card.background = roundedRipple(fill, 12f, strokeColor = border, strokeWidthPx = 1)
            holder.pinIcon.isVisible = entry.isPinned
            holder.pinIcon.imageTintList = ColorStateList.valueOf(colors.accent)
            holder.readingView.text = entry.template.reading.ifBlank { entry.group.labelJa }
            holder.readingView.setTextColor(if (entry.isPinned) colors.accent else colors.textSecondary)
            holder.moreBtn.imageTintList = ColorStateList.valueOf(colors.iconMuted)
            holder.moreBtn.background = roundedRipple(Color.TRANSPARENT, 999f)
            holder.bodyView.text = entry.template.word
            holder.bodyView.setTextColor(colors.textPrimary)
            KeyboardFontApplicator.apply(holder.readingView, fontSnapshot)
            KeyboardFontApplicator.apply(holder.bodyView, fontSnapshot)

            holder.card.setOnClickListener { onTemplateSelected?.invoke(entry.template) }
            holder.card.setOnLongClickListener {
                showTemplateActionPopup(holder.moreBtn, entry)
                true
            }
            holder.moreBtn.setOnClickListener {
                showTemplateActionPopup(holder.moreBtn, entry)
            }
        }
    }

    private inner class MacroCardAdapter : RecyclerView.Adapter<MacroCardAdapter.Holder>() {
        inner class Holder(
            val card: LinearLayout,
            val titleView: TextView,
            val readingView: TextView,
            val badgesRow: LinearLayout,
        ) : RecyclerView.ViewHolder(card)

        override fun getItemCount(): Int = filteredMacros.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                isClickable = true
                isFocusable = false
                layoutParams = ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    val m = dp(3)
                    setMargins(m, m, m, m)
                }
            }
            val titleView = TextView(parent.context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val readingView = TextView(parent.context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(1), 0, 0)
            }
            val badgesRow = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(4), 0, 0)
            }
            card.addView(titleView)
            card.addView(readingView)
            card.addView(badgesRow)
            return Holder(card, titleView, readingView, badgesRow)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = filteredMacros[position]
            holder.card.background = roundedRipple(colors.cardBackground, 12f, strokeColor = colors.cardBorder, strokeWidthPx = 1)
            holder.card.alpha = if (entry.isValidSyntax) 1f else 0.5f
            holder.card.isEnabled = entry.isValidSyntax
            holder.titleView.text = entry.name
            holder.titleView.setTextColor(colors.textPrimary)
            val reading = entry.reading.orEmpty()
            holder.readingView.isVisible = reading.isNotBlank()
            holder.readingView.text = reading
            holder.readingView.setTextColor(colors.textSecondary)
            holder.badgesRow.removeAllViews()
            entry.badges.take(3).forEach { badge ->
                val textRes = when (badge) {
                    MacroTokenBadge.DATE -> R.string.shortcut_panel_macro_badge_date
                    MacroTokenBadge.TIME -> R.string.shortcut_panel_macro_badge_time
                    MacroTokenBadge.SELECTION -> R.string.shortcut_panel_macro_badge_selection
                    MacroTokenBadge.CLIPBOARD -> R.string.shortcut_panel_macro_badge_clipboard
                    MacroTokenBadge.NEWLINE -> R.string.shortcut_panel_macro_badge_newline
                    MacroTokenBadge.CURSOR -> R.string.shortcut_panel_macro_badge_cursor
                }
                val isContextBadge = badge == MacroTokenBadge.SELECTION || badge == MacroTokenBadge.CLIPBOARD
                val tv = TextView(context).apply {
                    setText(textRes)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    includeFontPadding = false
                    setTextColor(if (isContextBadge) colors.accentSoftInk else colors.chipText)
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 999f * density
                        setColor(
                            if (isContextBadge) this@ShortcutIntegratedPanelView.colors.accentSoft
                            else this@ShortcutIntegratedPanelView.colors.chipBackground,
                        )
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        marginEnd = dp(4)
                    }
                }
                KeyboardFontApplicator.apply(tv, fontSnapshot)
                holder.badgesRow.addView(tv)
            }
            holder.badgesRow.isVisible = entry.badges.isNotEmpty()
            KeyboardFontApplicator.apply(holder.titleView, fontSnapshot)
            KeyboardFontApplicator.apply(holder.readingView, fontSnapshot)
            holder.card.setOnClickListener {
                if (entry.isValidSyntax) onMacroSelected?.invoke(entry.id)
            }
        }
    }

    private inner class FormatRowAdapter : RecyclerView.Adapter<FormatRowAdapter.Holder>() {
        inner class Holder(
            val card: LinearLayout,
            val valueView: TextView,
            val labelView: TextView,
            var boundPattern: String = "",
        ) : RecyclerView.ViewHolder(card)

        private val items: List<CalendarDateFormatItem>
            get() = formatConfig.enabledItems

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(7), dp(10), dp(7))
                isClickable = true
                isFocusable = false
                layoutParams = ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = dp(5)
                }
            }
            val valueView = TextView(parent.context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val labelView = TextView(parent.context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            card.addView(valueView)
            card.addView(labelView)
            return Holder(card, valueView, labelView)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val now = System.currentTimeMillis()
            holder.boundPattern = item.pattern
            holder.card.background = roundedRipple(colors.cardBackground, 10f, strokeColor = colors.cardBorder, strokeWidthPx = 1)
            holder.valueView.text = CalendarDateFormatter.format(item.pattern, selectedDate, now)
            holder.valueView.setTextColor(colors.textPrimary)
            val label = item.label.ifBlank { item.pattern }
            holder.labelView.text = label
            holder.labelView.setTextColor(colors.textSecondary)
            KeyboardFontApplicator.apply(holder.valueView, fontSnapshot)
            KeyboardFontApplicator.apply(holder.labelView, fontSnapshot)
            holder.card.setOnClickListener {
                // Capture exact tap instant so milliseconds / seconds / UNIX timestamps are live.
                val text = CalendarDateFormatter.format(item.pattern, selectedDate, System.currentTimeMillis())
                onDateTextSelected?.invoke(text)
            }
        }

        fun refreshLiveClockRows(recyclerView: RecyclerView) {
            val now = System.currentTimeMillis()
            for (i in 0 until recyclerView.childCount) {
                val child = recyclerView.getChildAt(i)
                val holder = recyclerView.getChildViewHolder(child) as? Holder ?: continue
                if (CalendarDateFormatter.usesLiveClock(holder.boundPattern)) {
                    holder.valueView.text = CalendarDateFormatter.format(holder.boundPattern, selectedDate, now)
                }
            }
        }
    }

    companion object {
        private const val CLOCK_TICK_MS = 250L
        private const val DELETE_REPEAT_INITIAL_DELAY_MS = 420L
        private const val DELETE_REPEAT_INTERVAL_MS = 55L
    }
}

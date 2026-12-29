package com.kazumaproject.markdownhelperkeyboard.short_cut

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.children
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import com.kazumaproject.core.R as CoreR

/** Pinned shortcuts live in the strip. All other available tools live in the grid. */
internal class ShortcutMenuView(
    context: Context,
    private val order: ShortcutMenuOrder,
    private val active: Set<ShortcutType>,
    private val colors: CandidatePanelColors,
    widthPx: Int,
    private val onAction: (ShortcutType) -> Unit,
    private val onSave: (List<ShortcutType>) -> Unit,
    private val onClose: () -> Unit,
) : LinearLayout(context) {
    private val strip = LinearLayout(context)
    private val scroller = HorizontalScrollView(context)
    private val close = ImageView(context)
    private val save = ImageView(context)
    private val hint = TextView(context)
    private val resetHint = Runnable { hint.setText(R.string.shortcut_menu_hint) }
    private val grid = LinearLayout(context)
    private val scroll = ScrollView(context)
    private val columns = (widthPx / dp(148)).coerceIn(1, 5)
    private val slotWidth = dp(50)
    private val rowHeight = dp(50)
    private val accent = ColorUtils.blendARGB(colors.background, colors.selection, 0.2f)
    private val fill = ColorUtils.blendARGB(colors.background, colors.text, 0.09f)
    private val editing get() = save.isVisible
    private val rtl get() = strip.layoutDirection == LAYOUT_DIRECTION_RTL

    init {
        orientation = VERTICAL
        setBackgroundColor(ColorUtils.setAlphaComponent(colors.background, 255))
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
            addView(close, dp(48), dp(48))
            scroller.isHorizontalScrollBarEnabled = false
            scroller.addView(strip, WRAP_CONTENT, MATCH_PARENT)
            addView(scroller, LayoutParams(0, dp(48), 1f))
            addView(save, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(4) })
        }
        addView(header, MATCH_PARENT, WRAP_CONTENT)
        close.button(CoreR.drawable.ic_close, R.string.close, false)
        close.setOnClickListener { onClose() }
        save.button(CoreR.drawable.baseline_check_24, R.string.shortcut_menu_save, true)
        save.isVisible = false
        save.setOnClickListener { onSave(order.shortcuts) }
        hint.apply {
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            setText(R.string.shortcut_menu_hint)
            gravity = Gravity.CENTER
            setTextColor(colors.text)
            textSize = 12f
            setPadding(dp(4), dp(4), dp(4), dp(6))
            isVisible = false
        }
        addView(hint, MATCH_PARENT, WRAP_CONTENT)
        val pencil = ImageView(context).apply {
            button(R.drawable.composing_guide_edit, R.string.shortcut_menu_edit, false)
            setOnClickListener { beginEditing() }
        }
        val pages = ShortcutMenuPages(
            context, columns, dp(45), pencil, ColorUtils.setAlphaComponent(colors.text, 80), colors.selection,
        )
        addView(pages, LayoutParams(MATCH_PARENT, 0, 1f))
        renderStrip()
        pages.submit(order.grid.mapIndexed { index, type -> tile(type).apply { bind(type, false, index) } })
    }

    private fun dp(value: Int) = context.dpToPx(value)

    private fun pill(fill: Int, outlined: Boolean = false) = GradientDrawable().apply {
        cornerRadius = dp(24).toFloat()
        setColor(fill)
        if (outlined) setStroke(dp(2), this@ShortcutMenuView.colors.selection)
    }

    private fun surface(fill: Int) = RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(colors.text, 45)), pill(fill), null,
    )

    private fun ImageView.button(icon: Int, description: Int, highlighted: Boolean) {
        setImageResource(icon)
        contentDescription = context.getString(description)
        setColorFilter(if (highlighted) colors.selectionText else colors.icon)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        background = surface(if (highlighted) colors.selection else colors.background)
        isFocusable = true
    }

    private fun icon(type: ShortcutType) = ImageView(context).apply {
        val res = if (type in active) type.activeIconResId ?: type.iconResId else type.iconResId
        KeyboardFontGlyphDrawable.setImageResource(this, res, KeyboardFontApplicator.processSnapshot)
        setColorFilter(colors.icon)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun beginEditing() {
        removeViewAt(childCount - 1)
        close.contentDescription = context.getString(android.R.string.cancel)
        save.isVisible = true
        hint.isVisible = true
        scroller.background = pill(accent, outlined = true)
        scroller.clipToOutline = true
        grid.orientation = VERTICAL
        grid.clipChildren = false
        scroll.background = pill(colors.background, outlined = true)
        scroll.clipToOutline = true
        scroll.setPadding(dp(4), dp(3), dp(4), dp(3))
        scroll.addView(grid, MATCH_PARENT, WRAP_CONTENT)
        addView(scroll, LayoutParams(MATCH_PARENT, 0, 1f).apply {
            setMargins(dp(4), 0, dp(4), dp(4))
        })
        renderStrip()
        renderGrid()
        setOnDragListener { _, event -> handleDrag(event) }
    }

    private fun renderStrip() {
        strip.removeAllViews()
        order.visible.forEachIndexed { index, type ->
            val button = FrameLayout(context)
            button.addView(icon(type), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
            button.background = surface(if (type in active) accent else android.graphics.Color.TRANSPARENT)
            button.bind(type, true, index)
            strip.addView(button, slotWidth, MATCH_PARENT)
        }
    }

    private fun renderGrid() {
        grid.removeAllViews()
        order.grid.chunked(columns).forEachIndexed { rowIndex, items ->
            val row = LinearLayout(context).apply { clipChildren = false }
            repeat(columns) { column ->
                val button = items.getOrNull(column)?.let {
                    tile(it).apply { bind(it, false, rowIndex * columns + column) }
                } ?: View(context)
                row.addView(button, LayoutParams(0, MATCH_PARENT, 1f).apply {
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                })
            }
            grid.addView(row, MATCH_PARENT, rowHeight)
        }
    }

    private fun tile(type: ShortcutType) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), 0, dp(8), 0)
        isSelected = type in active
        background = surface(if (isSelected) accent else fill)
        addView(icon(type), dp(22), dp(22))
        addView(TextView(context).apply {
            text = type.menuLabel(context)
            setTextColor(colors.text)
            textSize = 13f
            // Narrow floating panels cannot fit two lines at large font sizes.
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
            setPaddingRelative(dp(8), 0, 0, 0)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(0, WRAP_CONTENT, 1f))
        KeyboardFontApplicator.applyToKeyboardViews(this, KeyboardFontApplicator.processSnapshot)
    }

    private fun View.bind(type: ShortcutType, inStrip: Boolean, index: Int) {
        val label = type.menuLabel(context)
        contentDescription = label
        isFocusable = true
        if (!editing) {
            setOnClickListener { onAction(type) }
            return
        }
        // A short tap in the editor must not launch or unpin a tool.
        setOnLongClickListener {
            val drag = Drag(type, inStrip)
            val preview = Preview(drag)
            shadow = preview
            startDragAndDrop(null, preview, drag, DRAG_FLAG_OPAQUE).also { if (!it) shadow = null }
        }
        val toggle = if (inStrip) R.string.shortcut_toolbar_remove_content_description
            else R.string.shortcut_toolbar_add_content_description
        ViewCompat.addAccessibilityAction(this, context.getString(toggle, label)) { _, _ ->
            place(type, Slot(!inStrip, 0))
            true
        }
        val count = if (inStrip) order.visible.size else order.grid.size
        for (delta in listOf(-1, 1)) {
            if (index + delta !in 0 until count) continue
            val action = if ((delta < 0) != rtl) R.string.shortcut_menu_left else R.string.shortcut_menu_right
            ViewCompat.addAccessibilityAction(this, context.getString(action, label)) { _, _ ->
                place(type, Slot(inStrip, index + delta))
                true
            }
        }
    }

    internal data class Drag(val type: ShortcutType, val inStrip: Boolean)
    private data class Slot(val inStrip: Boolean, val index: Int)

    // Keep the touch point fixed as the labelled tile changes to a toolbar icon and back.
    private inner class Preview(drag: Drag) : DragShadowBuilder() {
        private val width = (grid.width / columns).coerceAtLeast(slotWidth)
        private val label = tile(drag.type).apply {
            background = pill(ColorUtils.blendARGB(colors.background, colors.text, 0.18f), outlined = true)
        }
        private val symbol = FrameLayout(context).apply {
            val image = icon(drag.type).apply { setColorFilter(colors.selectionText) }
            addView(image, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
            background = pill(colors.selection)
        }
        var compact = drag.inStrip

        override fun onProvideShadowMetrics(outSize: Point, outTouchPoint: Point) {
            outSize.set(width, rowHeight)
            outTouchPoint.set(width / 2, rowHeight / 2)
        }

        override fun onDrawShadow(canvas: Canvas) {
            val view = if (compact) symbol else label
            val w = if (compact) slotWidth else width
            view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY))
            view.layout(0, 0, w, rowHeight)
            canvas.translate((width - w) / 2f, 0f)
            view.draw(canvas)
        }
    }

    private var gridItems = emptyList<View>()
    private var shadow: Preview? = null
    private var source: Slot? = null
    private var target: Slot? = null
    private var dragX = 0f
    private var dragY = 0f
    private var scrollStep = 0
    private val edgeScroll = object : Runnable {
        override fun run() {
            val step = scrollStep
            if (step == 0) return
            if (target?.inStrip == true) {
                if (!scroller.canScrollHorizontally(step)) return
                scroller.scrollBy(step, 0)
            } else {
                if (!scroll.canScrollVertically(step)) return
                scroll.scrollBy(0, step)
            }
            preview(slotAt(dragX, dragY))
            postDelayed(this, 16)
        }
    }

    private fun slotAt(x: Float, y: Float): Slot? {
        if (x < 0 || x >= width || y < 0 || y >= height) return null
        val from = source ?: return null
        if (y < getChildAt(0).bottom && x >= scroller.left && x < scroller.right) {
            val local = x - scroller.left + scroller.scrollX - strip.left
            val slot = (if (rtl) strip.width - local else local) / slotWidth
            val size = strip.childCount
            val index = if (!from.inStrip && slot >= size - 0.5f) size
                else slot.toInt().coerceIn(0, (size - 1).coerceAtLeast(0))
            return Slot(true, index)
        }
        if (y < scroll.top || grid.width == 0) return null
        val local = x - grid.left
        val col = (((if (rtl) grid.width - local else local) / grid.width) * columns)
            .toInt().coerceIn(0, columns - 1)
        val row = ((y - scroll.top + scroll.scrollY - grid.top) / rowHeight).toInt()
        val last = if (from.inStrip) gridItems.size else gridItems.lastIndex
        return Slot(false, (row * columns + col).coerceIn(0, last))
    }

    private fun startPreview(drag: Drag): Boolean {
        val index = (if (drag.inStrip) order.visible else order.grid).indexOf(drag.type)
        if (index < 0) return false
        source = Slot(drag.inStrip, index)
        gridItems = grid.children.flatMap { (it as LinearLayout).children }
            .take(order.grid.size).toList()
        val button = if (drag.inStrip) strip.getChildAt(index) else gridItems[index]
        button.visibility = INVISIBLE
        // Reserve room for a new last slot without changing any of the drop hit boxes.
        if (drag.inStrip && gridItems.size % columns == 0) grid.setPadding(0, 0, 0, rowHeight)
        if (!drag.inStrip) strip.setPaddingRelative(0, 0, slotWidth, 0)
        return true
    }

    // Only move the painted views, never the slots under the pointer or the draft order.
    private fun preview(next: Slot?) {
        if (target == next) return
        val from = source ?: return
        target = next
        shadow?.let {
            val compact = next?.inStrip ?: it.compact
            if (it.compact != compact) {
                it.compact = compact
                updateDragShadow(it)
            }
        }
        fun shift(item: View, inStrip: Boolean, index: Int) {
            val start = if (from.inStrip == inStrip) from.index else Int.MAX_VALUE
            if (index == start) return
            var end = index
            if (next?.inStrip == inStrip) {
                if (index > start) end--
                if (end >= next.index) end++
            }
            val span = if (inStrip) 1 else columns
            val dx = if (inStrip) (end - index) * slotWidth
                else (end % span - index % span) * grid.width / span
            val dy = if (inStrip) 0 else (end / span - index / span) * rowHeight
            item.animate().translationX(if (rtl) -dx.toFloat() else dx.toFloat())
                .translationY(dy.toFloat()).setDuration(140).start()
        }
        strip.children.forEachIndexed { i, view -> shift(view, true, i) }
        gridItems.forEachIndexed { i, view -> shift(view, false, i) }
    }

    private fun movePreview(x: Float, y: Float) {
        dragX = x
        dragY = y
        val next = slotAt(x, y)
        val changedScroller = target?.inStrip != next?.inStrip
        preview(next)
        val edge = dp(20)
        val step = when {
            next == null -> 0
            next.inStrip && x < scroller.left + edge -> -dp(5)
            next.inStrip && x > scroller.right - edge -> dp(5)
            !next.inStrip && y < scroll.top + edge -> -dp(5)
            !next.inStrip && y > scroll.bottom - edge -> dp(5)
            else -> 0
        }
        // The old scroller may have stopped at its limit even if the new one uses the same step.
        if (step != scrollStep || changedScroller) {
            removeCallbacks(edgeScroll)
            scrollStep = step
            if (step != 0) postOnAnimation(edgeScroll)
        }
    }

    private fun clearPreview() {
        shadow = null
        if (source == null) return
        source = null
        target = null
        scrollStep = 0
        removeCallbacks(edgeScroll)
        strip.setPaddingRelative(0, 0, 0, 0)
        grid.setPadding(0, 0, 0, 0)
        (strip.children + gridItems).forEach {
            it.animate().cancel()
            it.translationX = 0f
            it.translationY = 0f
            it.visibility = VISIBLE
        }
        gridItems = emptyList()
    }

    private fun showEditError(message: Int) {
        hint.removeCallbacks(resetHint)
        hint.setText(message)
        hint.postDelayed(resetHint, 3500L)
    }

    override fun onDetachedFromWindow() {
        hint.removeCallbacks(resetHint)
        clearPreview()
        super.onDetachedFromWindow()
    }

    private fun handleDrag(event: DragEvent): Boolean {
        val drag = event.localState as? Drag ?: return false
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> return startPreview(drag)
            DragEvent.ACTION_DRAG_LOCATION -> movePreview(event.x, event.y)
            DragEvent.ACTION_DRAG_EXITED -> movePreview(-1f, -1f)
            DragEvent.ACTION_DRAG_ENDED -> clearPreview()
            DragEvent.ACTION_DROP -> {
                val slot = slotAt(event.x, event.y)
                clearPreview()
                if (slot != null) place(drag.type, slot)
            }
        }
        return true
    }

    private fun place(type: ShortcutType, slot: Slot) {
        if (slot.inStrip) {
            if (type !in order.shortcuts && (type == ShortcutType.VOICE_INPUT || type == ShortcutType.GEMMA_AUDIO) &&
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
            ) {
                showEditError(R.string.shortcut_toolbar_voice_permission_denied)
                return
            }
            order.place(type, slot.index)
        } else if (!order.placeInGrid(type, slot.index)) {
            showEditError(R.string.shortcut_toolbar_cannot_remove_last)
            return
        }
        hint.removeCallbacks(resetHint)
        resetHint.run()
        renderStrip()
        renderGrid()
        val parent = if (slot.inStrip) strip else grid
        parent.doOnLayout {
            val item = if (slot.inStrip) strip.getChildAt(slot.index)
                else (grid.getChildAt(slot.index / columns) as LinearLayout).getChildAt(slot.index % columns)
            item.requestRectangleOnScreen(Rect(0, 0, item.width, item.height), true)
        }
    }
}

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
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import com.kazumaproject.core.R as CoreR

/** The same shortcuts can be launched from the strip or by name in the grid below it. */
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
    private val edit = ImageView(context)
    private val close = ImageView(context)
    private val hint = TextView(context)
    private val grid = LinearLayout(context)
    private val columns = (widthPx / dp(112)).coerceIn(1, 6)
    private val slotWidth = dp(50)
    private val accent = ColorUtils.blendARGB(colors.background, colors.selection, 0.20f)
    private var editing = false
    private val dropMarker = GradientDrawable().apply {
        setColor(this@ShortcutMenuView.colors.selection)
        cornerRadius = dp(2).toFloat()
    }
    private var dragX = 0f
    private var dragFrom = -1
    private var scrollStep = 0
    private val edgeScroll = object : Runnable {
        override fun run() {
            if (scrollStep == 0 || !scroller.canScrollHorizontally(scrollStep)) return
            scroller.scrollBy(scrollStep, 0)
            showDropMarker()
            postDelayed(this, 16)
        }
    }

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
            addView(edit, dp(48), dp(48))
        }
        addView(header, MATCH_PARENT, WRAP_CONTENT)
        close.setOnClickListener { onClose() }
        edit.setOnClickListener {
            if (editing) onSave(order.shortcuts) else beginEditing()
        }
        hint.apply {
            setText(R.string.shortcut_menu_hint)
            gravity = Gravity.CENTER
            setTextColor(colors.text)
            textSize = 12f
            setPadding(dp(4), 0, dp(4), dp(4))
            isVisible = false
        }
        addView(hint, MATCH_PARENT, WRAP_CONTENT)
        grid.orientation = VERTICAL
        grid.setPadding(dp(5), 0, dp(5), dp(6))
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            scrollBarSize = dp(2)
            addView(grid, MATCH_PARENT, WRAP_CONTENT)
        }
        addView(scroll, LayoutParams(MATCH_PARENT, 0, 1f))
        overlay.add(dropMarker)
        setOnDragListener { _, event -> handleDrag(event) }
        render()
    }

    private fun dp(value: Int) = context.dpToPx(value)

    private fun surface(fill: Int) = RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(colors.text, 45)),
        GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(fill)
        }, null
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
        if (editing) return
        editing = true
        hint.isVisible = true
        render()
    }

    private fun render() {
        close.button(CoreR.drawable.ic_close, if (editing) android.R.string.cancel else R.string.close, false)
        edit.button(
            if (editing) CoreR.drawable.baseline_check_24 else R.drawable.composing_guide_edit,
            if (editing) R.string.shortcut_menu_save else R.string.shortcut_menu_edit,
            editing,
        )
        scroller.background = if (editing) surface(accent) else null
        strip.removeAllViews()
        order.visible.forEachIndexed { index, type ->
            val button = FrameLayout(context)
            button.addView(icon(type), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
            button.background = surface(when {
                editing -> android.graphics.Color.TRANSPARENT
                type in active -> accent
                else -> colors.background
            })
            bind(button, type, inStrip = true)
            if (editing) {
                button.addBadge(CoreR.drawable.remove)
                val name = type.menuLabel(context)
                for (delta in listOf(-1, 1)) {
                    if (index + delta !in order.visible.indices) continue
                    val left = (delta < 0) != isStripRtl
                    val label = if (left) R.string.shortcut_menu_left else R.string.shortcut_menu_right
                    ViewCompat.addAccessibilityAction(button, context.getString(label, name)) { _, _ ->
                        place(type, index + delta)
                        true
                    }
                }
            }
            strip.addView(button, slotWidth, MATCH_PARENT)
        }
        grid.removeAllViews()
        order.tools.chunked(columns).forEach { items ->
            val row = LinearLayout(context)
            for (i in 0 until columns) {
                val tile = items.getOrNull(i)?.let(::tile) ?: View(context)
                row.addView(tile, LayoutParams(0, MATCH_PARENT, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            grid.addView(row, MATCH_PARENT, WRAP_CONTENT)
        }
        KeyboardFontApplicator.applyToKeyboardViews(grid, KeyboardFontApplicator.processSnapshot)
    }

    private fun tile(type: ShortcutType) = FrameLayout(context).apply {
        val selected = if (editing) type in order.visible else type in active
        val fill = ColorUtils.blendARGB(colors.background, colors.text, 0.075f)
        background = surface(if (selected) accent else fill)
        minimumHeight = dp(if (editing) 58 else 65)
        isSelected = selected
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(3), dp(5), dp(3), dp(5))
            addView(icon(type), dp(24), dp(24))
            addView(TextView(context).apply {
                text = type.menuLabel(context)
                setTextColor(colors.text)
                textSize = 12f
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, 0)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            })
        }
        addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        if (editing) addBadge(if (selected) CoreR.drawable.baseline_check_24 else CoreR.drawable.baseline_add_circle_outline_24)
        bind(this, type, inStrip = false)
    }

    private fun FrameLayout.addBadge(res: Int) {
        addView(ImageView(context).apply {
            setImageResource(res)
            setColorFilter(colors.selection)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(dp(17), dp(17), Gravity.TOP or Gravity.END).apply {
            marginEnd = dp(4)
            topMargin = dp(3)
        })
    }

    private fun bind(view: View, type: ShortcutType, inStrip: Boolean) {
        val label = type.menuLabel(context)
        view.contentDescription = when {
            !editing -> label
            type in order.visible -> context.getString(R.string.shortcut_toolbar_remove_content_description, label)
            else -> context.getString(R.string.shortcut_toolbar_add_content_description, label)
        }
        view.isFocusable = true
        view.setOnClickListener {
            when {
                !editing -> onAction(type)
                type in order.visible -> remove(type)
                else -> place(type, 0)
            }
        }
        view.setOnLongClickListener {
            if (it.startDragAndDrop(null, dragShadow(type), Drag(type, inStrip), 0)) {
                beginEditing()
            }
            true
        }
    }

    // Lift the icon above the finger so the full grid tile never covers the drop marker.
    private fun dragShadow(type: ShortcutType) = object : DragShadowBuilder() {
        private val size = dp(40)
        private val preview = icon(type).apply {
            setColorFilter(colors.selectionText)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(this@ShortcutMenuView.colors.selection)
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layout(0, 0, size, size)
        }

        override fun onProvideShadowMetrics(outSize: Point, outTouchPoint: Point) {
            outSize.set(size, size + dp(24))
            outTouchPoint.set(size / 2, outSize.y - 1)
        }

        override fun onDrawShadow(canvas: Canvas) = preview.draw(canvas)
    }

    internal data class Drag(val type: ShortcutType, val inStrip: Boolean)

    private val isStripRtl get() = strip.layoutDirection == LAYOUT_DIRECTION_RTL

    // Existing tools move onto a slot. A new tool can also go in the gap after the last slot.
    private fun dropIndex(x: Float, from: Int): Int {
        val local = x - scroller.left + scroller.scrollX - strip.left
        val slot = (if (isStripRtl) strip.width - local else local) / slotWidth
        return if (from < 0) (slot + 0.5f).toInt().coerceIn(0, strip.childCount)
        else slot.toInt().coerceIn(0, strip.childCount - 1)
    }

    private fun showDropMarker() {
        val index = dropIndex(dragX, dragFrom)
        val gap = if (dragFrom in 0 until index) index + 1 else index
        val offset = if (isStripRtl) strip.right - gap * slotWidth else strip.left + gap * slotWidth
        val thickness = dp(3)
        val x = (scroller.left + offset - scroller.scrollX - thickness / 2)
            .coerceIn(scroller.left, scroller.right - thickness)
        dropMarker.setBounds(x, scroller.top + dp(6), x + thickness, scroller.bottom - dp(6))
        // setBounds only invalidates the previous bounds, which are empty on entry.
        dropMarker.invalidateSelf()
    }

    private fun stopDragFeedback() {
        scrollStep = 0
        removeCallbacks(edgeScroll)
        dropMarker.setBounds(0, 0, 0, 0)
    }

    override fun onDetachedFromWindow() {
        stopDragFeedback()
        super.onDetachedFromWindow()
    }

    private fun handleDrag(event: DragEvent): Boolean {
        val drag = event.localState as? Drag ?: return false
        val overStrip = event.y >= 0 && event.y < getChildAt(0).bottom &&
            event.x >= scroller.left && event.x < scroller.right
        when (event.action) {
            DragEvent.ACTION_DRAG_LOCATION -> {
                if (!overStrip) {
                    stopDragFeedback()
                    return true
                }
                dragX = event.x
                dragFrom = order.visible.indexOf(drag.type)
                showDropMarker()
                // Android sends no more location events while the finger rests at an edge.
                val step = when {
                    event.x < scroller.left + dp(20) -> -dp(5)
                    event.x > scroller.right - dp(20) -> dp(5)
                    else -> 0
                }
                if (step != scrollStep) {
                    removeCallbacks(edgeScroll)
                    scrollStep = step
                    if (step != 0) postOnAnimation(edgeScroll)
                }
            }
            DragEvent.ACTION_DROP -> {
                stopDragFeedback()
                when {
                    overStrip -> place(drag.type, dropIndex(event.x, order.visible.indexOf(drag.type)))
                    drag.inStrip && event.y >= hint.bottom -> remove(drag.type)
                }
            }
            DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> stopDragFeedback()
        }
        return true
    }

    private fun place(type: ShortcutType, index: Int) {
        if (type !in order.shortcuts && (type == ShortcutType.VOICE_INPUT || type == ShortcutType.GEMMA_AUDIO) &&
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(context, R.string.shortcut_toolbar_voice_permission_denied, Toast.LENGTH_SHORT).show()
            return
        }
        order.place(type, index)
        render()
        strip.doOnLayout {
            val item = strip.getChildAt(index) ?: return@doOnLayout
            item.requestRectangleOnScreen(Rect(0, 0, item.width, item.height), true)
        }
    }

    private fun remove(type: ShortcutType) {
        if (order.remove(type)) render()
        else Toast.makeText(context, R.string.shortcut_toolbar_cannot_remove_last, Toast.LENGTH_SHORT).show()
    }
}

package com.kazumaproject.markdownhelperkeyboard.short_cut

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.kazumaproject.core.domain.extensions.dpToPx

/** The launcher pages horizontally. In edit mode the menu uses a single scrollable grid. */
internal class ShortcutMenuPages(
    context: Context,
    private val columns: Int,
    private val rowHeight: Int,
    editButton: View,
    color: Int,
    selectedColor: Int,
) : LinearLayout(context) {
    private val footerHeight = context.dpToPx(44)
    private val pager = ViewPager2(context)
    private var tiles = emptyList<View>()
    private var rows = 0
    private val dots = object : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val count = pager.adapter?.itemCount ?: 0
            if (count < 2) return
            val step = minOf(context.dpToPx(12).toFloat(), width.toFloat() / count)
            val selected = pager.currentItem
            for (i in 0 until count) {
                val index = if (layoutDirection == LAYOUT_DIRECTION_RTL) count - 1 - i else i
                val x = width / 2f + (index - (count - 1) / 2f) * step
                paint.color = if (i == selected) selectedColor else color
                canvas.drawCircle(x, height / 2f, step / 4, paint)
            }
        }
    }

    init {
        orientation = VERTICAL
        addView(pager, LayoutParams(MATCH_PARENT, 0, 1f))
        val footer = FrameLayout(context)
        val buttonWidth = context.dpToPx(48)
        footer.addView(dots, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
            setMargins(buttonWidth, 0, buttonWidth, 0)
        })
        footer.addView(editButton, FrameLayout.LayoutParams(buttonWidth, MATCH_PARENT, Gravity.END))
        addView(footer, MATCH_PARENT, footerHeight)
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) = dots.invalidate()
        })
    }

    fun submit(tiles: List<View>) {
        this.tiles = tiles
        rows = 0
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(heightMeasureSpec) - footerHeight
        val capacity = (available / rowHeight).coerceAtLeast(1)
        if (capacity != rows) {
            rows = capacity
            pager.adapter = Pages(tiles.chunked(rows * columns))
            dots.invalidate()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private class Page(val grid: LinearLayout) : RecyclerView.ViewHolder(grid)

    private inner class Pages(private val pages: List<List<View>>) : RecyclerView.Adapter<Page>() {
        override fun getItemCount() = pages.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Page(LinearLayout(context).apply {
            layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, MATCH_PARENT)
            orientation = VERTICAL
        })

        override fun onBindViewHolder(holder: Page, position: Int) {
            val gap = context.dpToPx(3)
            holder.grid.removeAllViews()
            repeat(rows) { y ->
                val row = LinearLayout(context)
                repeat(columns) { x ->
                    val tile = pages[position].getOrNull(y * columns + x) ?: View(context)
                    (tile.parent as? ViewGroup)?.removeView(tile)
                    row.addView(tile, LayoutParams(0, MATCH_PARENT, 1f).apply {
                        setMargins(gap, gap, gap, gap)
                    })
                }
                holder.grid.addView(row, LayoutParams(MATCH_PARENT, 0, 1f))
            }
        }
    }
}

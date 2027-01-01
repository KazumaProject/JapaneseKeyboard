package com.kazumaproject.adaptive_keyboard.render

import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeyRole
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.core.R
import com.kazumaproject.core.ui.skin.KeyboardSkin
import com.kazumaproject.core.ui.skin.SkinKeyRole
import com.kazumaproject.core.ui.skin.spaceConvertKeyStyle
import kotlin.math.abs
import kotlin.math.roundToInt

/** Standard key faces in display pixels for Stealth labels and their tap targets. */
internal class StealthKeyLayout(
    private val resources: Resources,
    val kind: AdaptiveLayoutKind,
    val keys: List<AdaptiveKeySpec>,
    val width: Int,
    val height: Int,
    val density: Float,
    val appearance: AdaptiveKeyAppearance,
) {
    val bounds = Array(keys.size) { Rect() }

    init {
        val slots = AdaptivePresets.createBaseKeys(kind)
        val rows = slots.groupBy { it.baseY }.toSortedMap().values.map { row -> row.sortedBy { it.baseX } }
        val halfRow = (rows[1].first().baseY - rows[0].first().baseY) / 2
        val occupants = assignSlots(slots)
        for ((row, entries) in rows.withIndex()) {
            for ((col, slot) in entries.withIndex()) {
                val index = occupants[slot.id] ?: continue
                val box = bounds[index]
                if (kind == AdaptiveLayoutKind.TENKEY) {
                    tenKeyBounds(box, row, col)
                    if (keys[index].id == AdaptivePresets.KEY_ID_SYM) splitNumberKey(box)
                } else {
                    qwertyBounds(box, row, col, entries, halfRow)
                }
            }
        }
    }

    // A free drag, a swapped wide key or a short row can put a different target under
    // the label. Protect the middle half of the face in each axis, leaving edges adaptive.
    fun keyAtLabel(x: Float, y: Float): AdaptiveKeySpec? {
        for ((index, box) in bounds.withIndex()) {
            if (abs(x - box.exactCenterX()) < box.width() / 4f &&
                abs(y - box.exactCenterY()) < box.height() / 4f
            ) return keys[index]
        }
        return null
    }

    private fun splitNumberKey(box: Rect) {
        val number = keys.indexOfFirst { it.id == AdaptivePresets.KEY_ID_NUMBER }
        if (number < 0) return
        val gap = (appearance.numberSymbolKeyGapDp * density).roundToInt()
            .coerceIn(0, (box.width() - 2).coerceAtLeast(0))
        val split = box.left + (box.width() - gap) / 2
        bounds[number].set(box.left, box.top, split, box.bottom)
        box.left = split + gap
    }

    // The editor saves both swaps and free drags as new anchors. Reserve the closest
    // matches first so a single drag never displaces an untouched neighbour.
    private fun assignSlots(slots: List<AdaptiveKeySpec>): Map<String, Int> {
        val split = keys.any { it.id == AdaptivePresets.KEY_ID_NUMBER }
        fun distance(key: AdaptiveKeySpec, slot: AdaptiveKeySpec): Float {
            val offset = if (split && key.id == AdaptivePresets.KEY_ID_SYM) AdaptivePresets.TWO_STATE_KEY_OFFSET_X else 0f
            val dx = key.baseX - offset - slot.baseX
            val dy = key.baseY - slot.baseY
            return dx * dx + dy * dy
        }
        val available = slots.toMutableList()
        val result = mutableMapOf<String, Int>()
        val indices = keys.indices.filter { keys[it].id != AdaptivePresets.KEY_ID_NUMBER }
        val nearest = indices.associateWith { i -> slots.minOf { distance(keys[i], it) } }
        for (index in indices.sortedBy { nearest.getValue(it) }) {
            val slot = available.minByOrNull { distance(keys[index], it) } ?: break
            result[slot.id] = index
            available.remove(slot)
        }
        return result
    }

    private fun tenKeyBounds(box: Rect, row: Int, col: Int) {
        // Same margin scale as TenKey.setKeySizeScale.
        fun margin(base: Int, percent: Int, cell: Int): Int {
            val delta = (100 - percent.coerceIn(60, 140)) / 40f
            val factor = 1f + if (delta > 0f) delta * 1.5f else delta
            return (base * factor).roundToInt().coerceAtMost(cell / 3)
        }
        fun horizontal(id: Int) = margin(resources.getDimensionPixelSize(id), appearance.tenKeyWidthPercent, width / 5)
        fun vertical(px: Int) = margin(px, appearance.tenKeyHeightPercent, height / 4)
        val top = vertical(resources.getDimensionPixelSize(R.dimen.key_margin_vertical_size))
        val bottom = if (row == 3) vertical((2 * density).roundToInt()) else top
        val left = horizontal(if (col == 0) R.dimen.key_margin_start_size else R.dimen.key_margin_horizontal_size)
        val right = horizontal(if (col == 4) R.dimen.key_margin_end_size else R.dimen.key_margin_horizontal_size)
        box.set(col * width / 5 + left, row * height / 4 + top,
            (col + 1) * width / 5 - right, (row + 1) * height / 4 - bottom)
    }

    private fun qwertyBounds(
        box: Rect, row: Int, col: Int, slots: List<AdaptiveKeySpec>, halfRow: Float,
    ) {
        val h = (appearance.qwertyHorizontalGapDp.toInt() * density).toInt().coerceIn(0, width / 35)
        val v = (appearance.qwertyVerticalMarginDp.toInt() * density).toInt().coerceIn(0, height / 12)
        val side = (appearance.qwertySideMarginDp * density).toInt().coerceIn(0, width / 12)
        // Fit has fixed letter anchors. Reflowing the home row with the regular keyboard's
        // indent can put the center of a letter inside its neighbour's touch target.
        fun edge(column: Int): Int = when (row) {
            0, 1 -> {
                val step = slots[1].baseX - slots[0].baseX
                ((slots[0].baseX + (column - 0.5f) * step) * width).roundToInt()
            }
            2 -> when (column) {
                0 -> side - h
                9 -> width - side + h
                else -> ((column + 0.5f) * width / 10).roundToInt()
            }
            else -> (BOTTOM_EDGES[column] * width).roundToInt()
        }
        val y = slots[col].baseY
        box.set(
            edge(col) + h, ((y - halfRow) * height).roundToInt() + v,
            edge(col + 1) - h, ((y + halfRow) * height).roundToInt() - v,
        )
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var activeSkin: KeyboardSkin? = null
    private val drawables = mutableMapOf<SkinKeyRole, Drawable>()

    fun draw(canvas: Canvas, theme: AdaptiveRenderTheme, pressedKeyId: String?) {
        val palette = theme.fieldPalette
        val skin = theme.skin
        val qwerty = kind == AdaptiveLayoutKind.QWERTY
        if (activeSkin !== skin) {
            drawables.clear()
            activeSkin = skin
        }
        canvas.drawColor(palette.backgroundArgb)
        for ((index, key) in keys.withIndex()) {
            val box = bounds[index]
            if (box.isEmpty) continue
            val pressed = key.id == pressedKeyId
            if (skin != null) {
                val role = skin.roleForKey(key, qwerty)
                val drawable = drawables.getOrPut(role) { skin.keyDrawable(resources, qwerty, role) }
                drawable.bounds = box
                drawable.state = if (pressed) PRESSED else ENABLED
                drawable.draw(canvas)
                continue
            }

            val round = !qwerty && (key.id == AdaptivePresets.KEY_ID_MODE || key.id == AdaptivePresets.KEY_ID_ENTER)
            val radius = (if (round) 32f else 8f) * density
            val ordinary = key.role == AdaptiveKeyRole.CHAR || (qwerty && key.id == AdaptivePresets.KEY_ID_SPACE)
            paint.style = Paint.Style.FILL
            paint.color = when {
                !pressed -> palette.keyColor(key)
                ordinary -> palette.pressedKeyArgb
                else -> palette.pressedSpecialKeyArgb
            }
            canvas.drawRoundRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(),
                radius, radius, paint)
            val stroke = palette.borderWidthPx ?: 0f
            if (stroke > 0f) {
                val inset = stroke / 2
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = stroke
                paint.color = palette.borderArgb
                canvas.drawRoundRect(box.left + inset, box.top + inset, box.right - inset, box.bottom - inset,
                    radius, radius, paint)
            }
        }
    }

    companion object {
        private val ENABLED = intArrayOf(android.R.attr.state_enabled)
        private val PRESSED = intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed)
        // Mode, symbols, globe, comma, space, period and return are always present on Fit.
        private val BOTTOM_EDGES = floatArrayOf(0f, .13f, .235f, .335f, .415f, .695f, .81f, 1f)
    }
}

internal fun KeyboardSkin.roleForKey(key: AdaptiveKeySpec, qwerty: Boolean): SkinKeyRole = when {
    key.id == AdaptivePresets.KEY_ID_SPACE -> if (qwerty) SkinKeyRole.SPACE else spaceConvertKeyStyle().role
    key.role == AdaptiveKeyRole.ACTION && hasActionKey -> SkinKeyRole.ACTION
    key.role == AdaptiveKeyRole.CHAR -> SkinKeyRole.CHARACTER
    else -> SkinKeyRole.MODIFIER
}

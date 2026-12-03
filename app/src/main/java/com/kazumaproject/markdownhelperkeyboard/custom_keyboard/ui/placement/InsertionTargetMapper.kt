package com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.placement

import com.kazumaproject.custom_keyboard.data.GridPlacement
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.data.KeyboardLayoutItem
import com.kazumaproject.custom_keyboard.data.SpacerItem
import com.kazumaproject.custom_keyboard.data.isDeletedKeySlot
import com.kazumaproject.custom_keyboard.data.isPlacementOverlapping
import com.kazumaproject.custom_keyboard.data.usesFlexiblePlacement
import com.kazumaproject.custom_keyboard.data.withCanonicalFlexibleBounds
import kotlin.math.floor

class InsertionTargetMapper {

    fun mapPointer(
        layout: KeyboardLayout,
        xPx: Float,
        yPx: Float,
        widthPx: Float,
        heightPx: Float,
        policy: InsertionPolicy = InsertionPolicy.PreferHorizontal,
        span: GridSpan = GridSpan(2, 2)
    ): InsertionTarget {
        val canonicalLayout = layout.withCanonicalFlexibleBounds()
        if (widthPx <= 0f || heightPx <= 0f) {
            return InsertionTarget.EmptyArea(GridPlacement(0, 0, 1, 1))
        }

        val xUnits = (xPx / widthPx) * canonicalLayout.columnUnitCount
        val yUnits = (yPx / heightPx) * canonicalLayout.rowUnitCount
        if (canonicalLayout.items.isEmpty()) {
            return InsertionTarget.EmptyArea(
                GridPlacement(
                    rowUnits = floor(yUnits).toInt().coerceIn(0, (canonicalLayout.rowUnitCount - 1).coerceAtLeast(0)),
                    columnUnits = snapHalfCellColumn(xUnits)
                        .coerceIn(0, (canonicalLayout.columnUnitCount - 1).coerceAtLeast(0)),
                    rowSpanUnits = 1,
                    columnSpanUnits = 1
                )
            )
        }
        val rows = canonicalLayout.items
            .groupBy { it.placement.rowUnits }
            .toSortedMap()
            .map { (top, items) ->
                RowGroup(
                    topRowUnits = top,
                    bottomRowUnits = items.maxOf { it.placement.rowUnits + it.placement.rowSpanUnits },
                    items = items.sortedWith(compareBy({ it.placement.columnUnits }, { it.id }))
                )
            }

        // Row groups can overlap vertically when a key spans multiple rows.
        // Resolve the actual occupied rectangle before considering row-level gaps.
        canonicalLayout.items.firstOrNull { item ->
            val p = item.placement
            xUnits >= p.columnUnits &&
                    xUnits < p.columnUnits + p.columnSpanUnits &&
                    yUnits >= p.rowUnits &&
                    yUnits < p.rowUnits + p.rowSpanUnits
        }?.let { item ->
            val p = item.placement
            val localY = (yUnits - p.rowUnits) / p.rowSpanUnits
            val localX = (xUnits - p.columnUnits) / p.columnSpanUnits
            return mapItem(item, localX, localY, policy, span)
        }

        rows.firstOrNull { yUnits >= it.topRowUnits && yUnits < it.bottomRowUnits }?.let { row ->
            // Reusing part of a wide restore slot leaves real, tappable space in the row.
            if (canonicalLayout.usesFlexiblePlacement() && xUnits >= 0f && xUnits < canonicalLayout.columnUnitCount) {
                val rowArea = GridPlacement(
                    row.topRowUnits, 0, row.bottomRowUnits - row.topRowUnits, canonicalLayout.columnUnitCount
                )
                val placement = rowArea.fitAt(xUnits, yUnits, span)
                if (canonicalLayout.items.none { isPlacementOverlapping(it.placement, placement) }) {
                    return InsertionTarget.EmptyArea(placement)
                }
            }
            val maxRight = row.items.maxOf { it.placement.columnUnits + it.placement.columnSpanUnits }
            if (xUnits >= maxRight) {
                return InsertionTarget.RowEnd(row.topRowUnits)
            }

            val next = row.items.firstOrNull { xUnits < it.placement.columnUnits }
            val previous = row.items.lastOrNull {
                xUnits >= it.placement.columnUnits + it.placement.columnSpanUnits
            }
            if (previous != null && next != null) {
                return InsertionTarget.BeforeItem(next.id)
            }
        }

        rows.zipWithNext().firstOrNull { (upper, lower) ->
            yUnits >= upper.bottomRowUnits && yUnits < lower.topRowUnits
        }?.let { (_, lower) ->
            return InsertionTarget.AboveRowGroup(lower.topRowUnits)
        }

        val bottom = rows.maxOf { it.bottomRowUnits }
        if (yUnits >= bottom) {
            return InsertionTarget.NewBottomRow(snapHalfCellColumn(xUnits))
        }

        return InsertionTarget.EmptyArea(
            GridPlacement(
                rowUnits = floor(yUnits).toInt().coerceAtLeast(0),
                columnUnits = snapHalfCellColumn(xUnits),
                rowSpanUnits = 1,
                columnSpanUnits = 1
            )
        )
    }

    fun mapItem(
        item: KeyboardLayoutItem,
        localX: Float,
        localY: Float,
        policy: InsertionPolicy,
        span: GridSpan
    ): InsertionTarget {
        if (item is SpacerItem && item.isDeletedKeySlot()) {
            val p = item.placement
            return InsertionTarget.EmptyArea(
                p.fitAt(p.columnUnits + localX * p.columnSpanUnits, p.rowUnits + localY * p.rowSpanUnits, span)
            )
        }
        return if (policy == InsertionPolicy.PreferVertical) {
            if (localY < 0.5f) {
                InsertionTarget.BeforeItem(item.id)
            } else {
                InsertionTarget.AfterItem(item.id)
            }
        } else {
            when {
                localY < 0.2f -> InsertionTarget.AboveRowGroup(item.placement.rowUnits)
                localY >= 0.8f -> InsertionTarget.BelowRowGroup(item.placement.rowUnits)
                localX < 0.5f -> InsertionTarget.BeforeItem(item.id)
                else -> InsertionTarget.AfterItem(item.id)
            }
        }
    }

    private fun GridPlacement.fitAt(xUnits: Float, yUnits: Float, span: GridSpan): GridPlacement {
        val lastColumn = columnUnits + (columnSpanUnits - span.columnSpanUnits).coerceAtLeast(0)
        val lastRow = rowUnits + (rowSpanUnits - span.rowSpanUnits).coerceAtLeast(0)
        return GridPlacement(
            rowUnits = floor(yUnits).toInt().coerceIn(rowUnits, lastRow),
            columnUnits = floor(xUnits).toInt().coerceIn(columnUnits, lastColumn),
            rowSpanUnits = span.rowSpanUnits,
            columnSpanUnits = span.columnSpanUnits
        )
    }

    private fun snapHalfCellColumn(xUnits: Float): Int =
        floor(xUnits).toInt().coerceAtLeast(0)

    private data class RowGroup(
        val topRowUnits: Int,
        val bottomRowUnits: Int,
        val items: List<KeyboardLayoutItem>
    )
}

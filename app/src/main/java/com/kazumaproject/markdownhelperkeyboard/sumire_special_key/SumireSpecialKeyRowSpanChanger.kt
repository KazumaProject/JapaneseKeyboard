package com.kazumaproject.markdownhelperkeyboard.sumire_special_key

import com.kazumaproject.custom_keyboard.data.KeyItem
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.data.KeyboardLayoutItem
import com.kazumaproject.custom_keyboard.data.copyWithItems
import com.kazumaproject.custom_keyboard.data.hasPlacementIssues
import com.kazumaproject.custom_keyboard.data.isPlacementOverlapping

/**
 * Changes how many rows a Sumire special key occupies.
 *
 * - The key grows downward from its default top row. When that crosses the bottom edge,
 *   it grows upward instead, so a bottom-row key like enter can span the rows above it.
 * - Special keys covered by the grown key are hidden.
 * - Hidden keys come back at their default placement once that area is free again.
 * - Overlapping a non-special (kana) key, a spacer or the keyboard edge is rejected.
 */
object SumireSpecialKeyRowSpanChanger {
    data class Result(
        val layout: KeyboardLayout,
        val hiddenKeyIds: Set<String>
    )

    /** Grid units that make up one visual row of [layout]. */
    fun rowUnitsPerRow(layout: KeyboardLayout): Int =
        if (layout.rowCount > 0) (layout.rowUnitCount / layout.rowCount).coerceAtLeast(1) else 1

    /** Largest row count the key can take. */
    fun maxRowCount(layout: KeyboardLayout, keyId: String): Int {
        if (layout.specialKeyItem(keyId) == null) return 0
        return layout.rowUnitCount / rowUnitsPerRow(layout)
    }

    /** Current row count of the key, rounded up to whole rows. */
    fun currentRowCount(layout: KeyboardLayout, keyId: String): Int {
        val item = layout.specialKeyItem(keyId) ?: return 0
        val unitsPerRow = rowUnitsPerRow(layout)
        return (item.placement.rowSpanUnits + unitsPerRow - 1) / unitsPerRow
    }

    /**
     * @param current layout with the user's overrides applied (hidden keys removed)
     * @param base default layout before any placement override
     * @param currentlyHiddenKeyIds special keys hidden by earlier changes
     * @return null when the change is not allowed
     */
    fun change(
        current: KeyboardLayout,
        base: KeyboardLayout,
        keyId: String,
        rowCount: Int,
        currentlyHiddenKeyIds: Set<String>
    ): Result? {
        if (rowCount <= 0) return null
        val target = current.specialKeyItem(keyId) ?: return null
        val newSpan = rowCount * rowUnitsPerRow(current)
        val newTop = minOf(anchorTop(target, base.specialKeyItem(keyId)), current.rowUnitCount - newSpan)
        if (newTop < 0) return null
        val newPlacement = target.placement.copy(rowUnits = newTop, rowSpanUnits = newSpan)

        val newlyHidden = mutableSetOf<String>()
        val remaining = mutableListOf<KeyboardLayoutItem>()
        for (item in current.items) {
            if (item === target) {
                remaining += target.copy(placement = newPlacement)
                continue
            }
            if (!isPlacementOverlapping(item.placement, newPlacement)) {
                remaining += item
                continue
            }
            val coveredId = (item as? KeyItem)
                ?.takeIf { it.keyData.isSpecialKey }
                ?.keyData?.keyId
                ?.takeIf(String::isNotBlank)
                ?: return null
            newlyHidden += coveredId
        }

        val stillHidden = mutableSetOf<String>()
        for (hiddenId in currentlyHiddenKeyIds) {
            if (hiddenId in newlyHidden) continue
            val baseItem = base.specialKeyItem(hiddenId)
            val fits = baseItem != null &&
                remaining.none { isPlacementOverlapping(it.placement, baseItem.placement) }
            if (fits) {
                remaining += baseItem!!
            } else {
                stillHidden += hiddenId
            }
        }

        if (hasPlacementIssues(remaining, current.rowUnitCount, current.columnUnitCount)) {
            return null
        }
        return Result(
            layout = current.copyWithItems(remaining),
            hiddenKeyIds = stillHidden + newlyHidden
        )
    }

    /**
     * Top row to grow from: the default top row while the key still covers it in the same column,
     * otherwise the key's current top row (e.g. after a swap).
     */
    private fun anchorTop(current: KeyItem, base: KeyItem?): Int {
        val p = current.placement
        val baseTop = base?.placement?.takeIf { it.columnUnits == p.columnUnits }?.rowUnits
            ?: return p.rowUnits
        return if (baseTop >= p.rowUnits && baseTop < p.rowUnits + p.rowSpanUnits) baseTop else p.rowUnits
    }

    private fun KeyboardLayout.specialKeyItem(keyId: String): KeyItem? =
        items.filterIsInstance<KeyItem>().firstOrNull {
            it.keyData.isSpecialKey && it.keyData.keyId == keyId
        }
}

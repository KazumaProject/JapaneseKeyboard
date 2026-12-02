package com.kazumaproject.tenkey

import com.kazumaproject.core.domain.key.Key
import com.kazumaproject.core.domain.key.KeyRect

/**
 * Hit-test resolver for the 5x4 12-key grid (`TenKey`).
 *
 * Applies a character-facing inner-edge guard band ([SIDE_KEY_INNER_GUARD_RATIO]) on side
 * function keys (Delete, Cursor Left/Right, Space, Enter, Mode, Dakuten/Small) so boundary
 * taps aimed at outer kana keys do not accidentally delete characters or move the cursor.
 */
internal object TenKeyHitTest {
    const val SIDE_KEY_INNER_GUARD_RATIO: Float = 0.18f

    private val CHARACTER_KEYS: Set<Key> = setOf(
        Key.KeyA,
        Key.KeyKA,
        Key.KeySA,
        Key.KeyTA,
        Key.KeyNA,
        Key.KeyHA,
        Key.KeyMA,
        Key.KeyYA,
        Key.KeyRA,
        Key.KeyWA,
        Key.KeyKutouten,
    )

    /** Left-column side keys whose right edge borders the 3x4 character grid. */
    private val LEFT_SIDE_KEYS: Set<Key> = setOf(
        Key.SideKeyPreviousChar,
        Key.SideKeyCursorLeft,
        Key.SideKeyInputMode,
        Key.SideKeySymbol,
        Key.SideKeyNumberMode,
        Key.KeyDakutenSmall,
    )

    /** Right-column side keys whose left edge borders the 3x4 character grid. */
    private val RIGHT_SIDE_KEYS: Set<Key> = setOf(
        Key.SideKeyDelete,
        Key.SideKeyCursorRight,
        Key.SideKeySpace,
        Key.SideKeyEnter,
    )

    /** Bottom-row function keys whose top edge borders a character key (`KeyMA`). */
    private val TOP_CHAR_BORDER_SIDE_KEYS: Set<Key> = setOf(
        Key.KeyDakutenSmall,
    )

    fun resolveKey(
        x: Float,
        y: Float,
        keyRects: List<KeyRect>,
        guardRatio: Float = SIDE_KEY_INNER_GUARD_RATIO,
    ): Key {
        if (keyRects.isEmpty()) return Key.NotSelected

        // 1. Exact hit inside any character key wins immediately.
        for (rect in keyRects) {
            if (rect.key in CHARACTER_KEYS && contains(rect, x, y)) {
                return rect.key
            }
        }

        // 2. Hit inside a side function key's guarded (non-character-border) area.
        for (rect in keyRects) {
            if (rect.key in CHARACTER_KEYS) continue
            val width = (rect.right - rect.left).coerceAtLeast(0)
            val height = (rect.bottom - rect.top).coerceAtLeast(0)
            val xInset = width * guardRatio
            val yInset = height * guardRatio
            val gLeft = if (rect.key in RIGHT_SIDE_KEYS) rect.left + xInset else rect.left.toFloat()
            val gRight = if (rect.key in LEFT_SIDE_KEYS) rect.right - xInset else rect.right.toFloat()
            val gTop = if (rect.key in TOP_CHAR_BORDER_SIDE_KEYS) rect.top + yInset else rect.top.toFloat()
            val gBottom = rect.bottom.toFloat()
            if (x >= gLeft && x <= gRight && y >= gTop && y <= gBottom) {
                return rect.key
            }
        }

        // 3. Touch landed in a side key's character-facing inner guard band:
        //    resolve to the nearest character key by edge distance.
        val hitSideGuardBand = keyRects.any { rect ->
            rect.key !in CHARACTER_KEYS && contains(rect, x, y)
        }
        if (hitSideGuardBand) {
            val nearestChar = keyRects
                .filter { it.key in CHARACTER_KEYS }
                .minByOrNull { rectEdgeDistSq(it, x, y) }
            if (nearestChar != null) return nearestChar.key
        }

        // 4. Fallback for inter-key gaps or touches outside the grid: nearest key center.
        return keyRects.minByOrNull { rect ->
            val cx = (rect.left + rect.right) / 2f
            val cy = (rect.top + rect.bottom) / 2f
            (x - cx) * (x - cx) + (y - cy) * (y - cy)
        }?.key ?: Key.NotSelected
    }

    private fun contains(rect: KeyRect, x: Float, y: Float): Boolean =
        x >= rect.left && x <= rect.right && y >= rect.top && y <= rect.bottom

    private fun rectEdgeDistSq(rect: KeyRect, x: Float, y: Float): Float {
        val dx = when {
            x < rect.left -> rect.left - x
            x > rect.right -> x - rect.right
            else -> 0f
        }
        val dy = when {
            y < rect.top -> rect.top - y
            y > rect.bottom -> y - rect.bottom
            else -> 0f
        }
        return dx * dx + dy * dy
    }
}

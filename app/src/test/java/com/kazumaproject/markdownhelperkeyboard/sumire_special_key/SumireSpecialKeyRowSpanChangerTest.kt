package com.kazumaproject.markdownhelperkeyboard.sumire_special_key

import com.kazumaproject.custom_keyboard.data.GridPlacement
import com.kazumaproject.custom_keyboard.data.KeyData
import com.kazumaproject.custom_keyboard.data.KeyItem
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Layout like the flick layout's right edge:
 * column 0 = kana keys, column 1 = delete / space / cursor_right / enter (2 units per row).
 */
class SumireSpecialKeyRowSpanChangerTest {
    @Test
    fun growingBottomEnterSpansUpwardAndHidesCursorRight() {
        val layout = testLayout()
        val result = SumireSpecialKeyRowSpanChanger.change(
            current = layout,
            base = layout,
            keyId = "enter_key",
            rowCount = 2,
            currentlyHiddenKeyIds = emptySet()
        )!!
        assertEquals(GridPlacement(4, 2, 4, 2), result.layout.special("enter_key")?.placement)
        assertNull(result.layout.special("cursor_right_key"))
        assertEquals(setOf("cursor_right_key"), result.hiddenKeyIds)

        val shrunk = SumireSpecialKeyRowSpanChanger.change(
            current = result.layout,
            base = layout,
            keyId = "enter_key",
            rowCount = 1,
            currentlyHiddenKeyIds = result.hiddenKeyIds
        )!!
        assertEquals(GridPlacement(6, 2, 2, 2), shrunk.layout.special("enter_key")?.placement)
        assertEquals(GridPlacement(4, 2, 2, 2), shrunk.layout.special("cursor_right_key")?.placement)
        assertTrue(shrunk.hiddenKeyIds.isEmpty())
    }

    @Test
    fun growingMiddleKeyDownwardHidesCoveredSpecialKey() {
        val layout = testLayout()
        val result = SumireSpecialKeyRowSpanChanger.change(
            current = layout,
            base = layout,
            keyId = "cursor_right_key",
            rowCount = 2,
            currentlyHiddenKeyIds = emptySet()
        )
        assertNotNull(result)
        result!!
        assertEquals(GridPlacement(4, 2, 4, 2), result.layout.special("cursor_right_key")?.placement)
        assertNull(result.layout.special("enter_key"))
        assertEquals(setOf("enter_key"), result.hiddenKeyIds)
    }

    @Test
    fun growingIntoKanaKeyIsRejected() {
        val layout = testLayout(kanaInRightColumnBottom = true)
        val result = SumireSpecialKeyRowSpanChanger.change(
            current = layout,
            base = layout,
            keyId = "cursor_right_key",
            rowCount = 2,
            currentlyHiddenKeyIds = emptySet()
        )
        assertNull(result)
    }

    @Test
    fun growingPastKeyboardHeightIsRejected() {
        val layout = testLayout()
        val result = SumireSpecialKeyRowSpanChanger.change(
            current = layout,
            base = layout,
            keyId = "enter_key",
            rowCount = 5,
            currentlyHiddenKeyIds = emptySet()
        )
        assertNull(result)
        assertEquals(4, SumireSpecialKeyRowSpanChanger.maxRowCount(layout, "enter_key"))
    }

    @Test
    fun shrinkingRestoresHiddenKeyAtDefaultPlacement() {
        val base = testLayout()
        val grown = SumireSpecialKeyRowSpanChanger.change(
            current = base,
            base = base,
            keyId = "cursor_right_key",
            rowCount = 2,
            currentlyHiddenKeyIds = emptySet()
        )!!
        val shrunk = SumireSpecialKeyRowSpanChanger.change(
            current = grown.layout,
            base = base,
            keyId = "cursor_right_key",
            rowCount = 1,
            currentlyHiddenKeyIds = grown.hiddenKeyIds
        )
        assertNotNull(shrunk)
        assertTrue(shrunk!!.hiddenKeyIds.isEmpty())
        assertEquals(GridPlacement(6, 2, 2, 2), shrunk.layout.special("enter_key")?.placement)
        assertEquals(1, SumireSpecialKeyRowSpanChanger.currentRowCount(shrunk.layout, "cursor_right_key"))
    }

    private fun testLayout(kanaInRightColumnBottom: Boolean = false): KeyboardLayout {
        val items = mutableListOf<KeyItem>()
        for (row in 0 until 4) {
            items += key("kana_$row", row, 0, special = false)
        }
        items += key("delete_key", 0, 1, special = true)
        items += key("space_key", 1, 1, special = true)
        items += key("cursor_right_key", 2, 1, special = true)
        items += if (kanaInRightColumnBottom) {
            key("kana_extra", 3, 1, special = false)
        } else {
            key("enter_key", 3, 1, special = true)
        }
        return KeyboardLayout(
            keys = items.map { it.keyData },
            flickKeyMaps = emptyMap(),
            columnCount = 2,
            rowCount = 4,
            items = items,
            columnUnitCount = 4,
            rowUnitCount = 8
        )
    }

    private fun key(id: String, row: Int, column: Int, special: Boolean) = KeyItem(
        id = id,
        keyData = KeyData(id, row, column, false, isSpecialKey = special, keyId = id),
        placement = GridPlacement(row * 2, column * 2, 2, 2)
    )

    private fun KeyboardLayout.special(keyId: String): KeyItem? =
        items.filterIsInstance<KeyItem>().firstOrNull {
            it.keyData.isSpecialKey && it.keyData.keyId == keyId
        }
}

package com.kazumaproject.custom_keyboard.layout

import com.kazumaproject.custom_keyboard.data.FlickAction
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.GridPlacement
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyData
import com.kazumaproject.custom_keyboard.data.KeyItem
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.data.SpacerItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardDefaultLayoutsDeleteFlickTest {

    @Test
    fun applyDeleteKeyFlickSettingsPreservesFlexibleBoundsHalfCellPlacementsAndSpacers() {
        val deleteKey = KeyData(
            label = "Delete",
            row = 0,
            column = 8,
            isFlickable = true,
            action = KeyAction.Delete,
            keyId = "flex-delete",
            isSpecialKey = true,
            keyType = KeyType.CROSS_FLICK
        )
        val cursorLeftKey = KeyData(
            label = "MoveCursorLeft",
            row = 1,
            column = 0,
            isFlickable = true,
            action = KeyAction.MoveCursorLeft,
            keyId = "flex-left",
            isSpecialKey = true,
            keyType = KeyType.CROSS_FLICK
        )
        val spacer = SpacerItem(
            id = "spacer-1",
            placement = GridPlacement(rowUnits = 0, columnUnits = 0, rowSpanUnits = 2, columnSpanUnits = 1)
        )
        val deleteItem = KeyItem(
            id = "flex-delete",
            keyData = deleteKey,
            placement = GridPlacement(rowUnits = 0, columnUnits = 16, rowSpanUnits = 2, columnSpanUnits = 3)
        )
        val cursorLeftItem = KeyItem(
            id = "flex-left",
            keyData = cursorLeftKey,
            placement = GridPlacement(rowUnits = 2, columnUnits = 1, rowSpanUnits = 2, columnSpanUnits = 3)
        )
        val layout = KeyboardLayout(
            keys = listOf(deleteKey, cursorLeftKey),
            flickKeyMaps = mapOf(
                "flex-delete" to listOf(
                    mapOf(
                        FlickDirection.TAP to FlickAction.Action(KeyAction.Delete),
                        FlickDirection.UP_LEFT to FlickAction.Action(KeyAction.DeleteUntilSymbol)
                    )
                ),
                "flex-left" to listOf(
                    mapOf(
                        FlickDirection.TAP to FlickAction.Action(KeyAction.MoveCursorLeft),
                        FlickDirection.UP to FlickAction.Action(KeyAction.MoveCursorUp)
                    )
                )
            ),
            columnCount = 10,
            rowCount = 3,
            items = listOf(spacer, deleteItem, cursorLeftItem),
            columnUnitCount = 19,
            rowUnitCount = 5,
            isFlexiblePlacementLayout = true
        )

        for (settings in listOf(
            KeyboardDefaultLayouts.DeleteKeyFlickSettings(left = true, up = false, down = true),
            KeyboardDefaultLayouts.DeleteKeyFlickSettings(left = false, up = false, down = false)
        )) {
            val updated = KeyboardDefaultLayouts.applyDeleteKeyFlickSettings(layout, settings)
            assertTrue(updated.isFlexiblePlacementLayout)
            assertEquals(19, updated.columnUnitCount)
            assertEquals(5, updated.rowUnitCount)
            assertEquals(listOf(spacer), updated.items.filterIsInstance<SpacerItem>())
            assertEquals(
                deleteItem.placement,
                updated.items.filterIsInstance<KeyItem>().single { it.id == "flex-delete" }.placement
            )
            assertEquals(
                cursorLeftItem.placement,
                updated.items.filterIsInstance<KeyItem>().single { it.id == "flex-left" }.placement
            )
            assertEquals(
                layout.flickKeyMaps["flex-left"],
                updated.flickKeyMaps["flex-left"]
            )
        }
    }
}

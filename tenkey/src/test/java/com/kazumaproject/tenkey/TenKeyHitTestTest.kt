package com.kazumaproject.tenkey

import com.kazumaproject.core.domain.key.Key
import com.kazumaproject.core.domain.key.KeyRect
import org.junit.Assert.assertEquals
import org.junit.Test

class TenKeyHitTestTest {

    // 5x4 grid, each key 100x100 px
    private val grid: List<KeyRect> = listOf(
        // Row 0
        KeyRect(Key.SideKeyPreviousChar, 0, 0, 100, 100),
        KeyRect(Key.KeyA, 100, 0, 200, 100),
        KeyRect(Key.KeyKA, 200, 0, 300, 100),
        KeyRect(Key.KeySA, 300, 0, 400, 100),
        KeyRect(Key.SideKeyDelete, 400, 0, 500, 100),
        // Row 1
        KeyRect(Key.SideKeyCursorLeft, 0, 100, 100, 200),
        KeyRect(Key.KeyTA, 100, 100, 200, 200),
        KeyRect(Key.KeyNA, 200, 100, 300, 200),
        KeyRect(Key.KeyHA, 300, 100, 400, 200),
        KeyRect(Key.SideKeyCursorRight, 400, 100, 500, 200),
        // Row 2
        KeyRect(Key.SideKeyInputMode, 0, 200, 100, 300),
        KeyRect(Key.KeyMA, 100, 200, 200, 300),
        KeyRect(Key.KeyYA, 200, 200, 300, 300),
        KeyRect(Key.KeyRA, 300, 200, 400, 300),
        KeyRect(Key.SideKeySpace, 400, 200, 500, 300),
        // Row 3
        KeyRect(Key.SideKeySymbol, 0, 300, 100, 400),
        KeyRect(Key.KeyDakutenSmall, 100, 300, 200, 400),
        KeyRect(Key.KeyWA, 200, 300, 300, 400),
        KeyRect(Key.KeyKutouten, 300, 300, 400, 400),
        KeyRect(Key.SideKeyEnter, 400, 300, 500, 400),
    )

    @Test
    fun innerGuardBandOnRightSideKeysProtectsAdjacentKanaKeys() {
        // Grazing 10px past KeySA right border (into SideKeyDelete inner guard band) -> KeySA
        assertEquals(Key.KeySA, TenKeyHitTest.resolveKey(410f, 50f, grid))
        // Grazing 12px past KeyHA right border (into SideKeyCursorRight guard band) -> KeyHA
        assertEquals(Key.KeyHA, TenKeyHitTest.resolveKey(412f, 150f, grid))
        // Intentional tap inside center/outer 82% of Delete and CursorRight still triggers them
        assertEquals(Key.SideKeyDelete, TenKeyHitTest.resolveKey(450f, 50f, grid))
        assertEquals(Key.SideKeyCursorRight, TenKeyHitTest.resolveKey(430f, 150f, grid))
    }

    @Test
    fun dakutenKeyGuardsBothRightAndTopCharacterBorders() {
        // Left-boundary drift from KeyWA into KeyDakutenSmall right guard band -> KeyWA
        assertEquals(Key.KeyWA, TenKeyHitTest.resolveKey(190f, 350f, grid))
        // Bottom-boundary drift from KeyMA into KeyDakutenSmall top guard band -> KeyMA
        assertEquals(Key.KeyMA, TenKeyHitTest.resolveKey(150f, 310f, grid))
        // Intentional center tap on KeyDakutenSmall still fires KeyDakutenSmall
        assertEquals(Key.KeyDakutenSmall, TenKeyHitTest.resolveKey(145f, 355f, grid))
    }

    @Test
    fun leftColumnSideKeysGuardCharacterFacingRightEdge() {
        // Left-boundary drift from KeyA into SideKeyPreviousChar -> KeyA
        assertEquals(Key.KeyA, TenKeyHitTest.resolveKey(92f, 50f, grid))
        // Center tap on SideKeyPreviousChar still fires SideKeyPreviousChar
        assertEquals(Key.SideKeyPreviousChar, TenKeyHitTest.resolveKey(50f, 50f, grid))
    }
}

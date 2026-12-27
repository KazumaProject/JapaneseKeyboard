package com.kazumaproject.markdownhelperkeyboard.short_cut

import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutMenuOrderTest {
    @Test fun movingAndAddingVisibleToolsPreservesUnavailableRegistrations() {
        val initial = listOf(SETTINGS, GEMMA_HANDWRITING, COPY, PASTE)
        val order = ShortcutMenuOrder(initial, hasGemma = true, handwritingAvailable = false, composing = false)
        assertEquals(listOf(SETTINGS, COPY, PASTE), order.visible)
        order.place(PASTE, 0)
        assertEquals(listOf(PASTE, GEMMA_HANDWRITING, SETTINGS, COPY), order.shortcuts)
        order.place(EMOJI, 2)
        order.place(SETTINGS, 20)
        assertEquals(listOf(PASTE, EMOJI, COPY, SETTINGS), order.visible)
        assertEquals(GEMMA_HANDWRITING, order.shortcuts[1])
        assertEquals(SETTINGS, initial.first())
    }

    @Test fun addingAndRemovingBeforeHiddenToolRestoresOriginalOrder() {
        val initial = listOf(SETTINGS, GEMMA_HANDWRITING, COPY)
        val order = ShortcutMenuOrder(initial, true, false, false)
        order.place(EMOJI, 0)
        assertEquals(listOf(EMOJI) + initial, order.shortcuts)
        assertTrue(order.remove(EMOJI))
        assertEquals(initial, order.shortcuts)
    }

    @Test fun cannotRemoveLastVisibleToolEvenWithHiddenRegistrations() {
        val order = ShortcutMenuOrder(listOf(GEMMA_HANDWRITING, COPY, PASTE), true, false, false)
        assertTrue(order.remove(COPY))
        assertFalse(order.remove(PASTE))
        assertFalse(order.remove(GEMMA_HANDWRITING))
        assertEquals(listOf(GEMMA_HANDWRITING, PASTE), order.shortcuts)
    }

    @Test fun liteAndComposingKeepIneligibleToolsOutOfTheMenuAndEdits() {
        val order = ShortcutMenuOrder(listOf(EMOJI), hasGemma = false, handwritingAvailable = true, composing = true)
        val excluded = listOf(
            GEMMA_AUDIO, GEMMA_IMAGE, GEMMA_HANDWRITING, SELECT_ALL, INPUT_BEHAVIOR_TOGGLE, TEMPLATE, DATE_PICKER,
        )
        for (type in excluded) {
            assertFalse(type in order.tools)
            order.place(type, 0)
        }
        assertEquals(listOf(EMOJI), order.shortcuts)
        assertEquals(ShortcutType.entries.toSet(), ShortcutMenuOrder(listOf(EMOJI), true, true, false).tools.toSet())
    }

    @Test fun editingDuringCompositionPreservesTemplateAndDateUntilInputIsCommitted() {
        val order = ShortcutMenuOrder(listOf(TEMPLATE, COPY, DATE_PICKER, SETTINGS), false, false, true)
        assertEquals(listOf(COPY, SETTINGS), order.visible)
        order.place(SETTINGS, 0)
        val reopened = ShortcutMenuOrder(order.shortcuts, false, false, false)
        assertEquals(listOf(TEMPLATE, SETTINGS, DATE_PICKER, COPY), reopened.visible)
    }
}

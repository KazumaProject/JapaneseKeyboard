package com.kazumaproject.markdownhelperkeyboard.short_cut

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class ShortcutMenuOrderTest {
    @Test fun movingBetweenStripAndGridLeavesExactlyOneCopyOfEachTool() {
        val order = ShortcutMenuOrder(listOf(SETTINGS, EMOJI), false, false, false)
        val initial = order.grid
        assertFalse(EMOJI in initial)
        assertTrue(order.placeInGrid(EMOJI, 2))
        assertEquals(listOf(SETTINGS), order.shortcuts)
        assertEquals(initial.take(2) + EMOJI + initial.drop(2), order.grid)
        assertFalse(order.placeInGrid(SETTINGS, 1))
        order.place(EMOJI, 0)
        assertEquals(listOf(EMOJI, SETTINGS), order.visible)
        assertEquals(initial, order.grid)
    }

    @Test fun gridReorderingAndAppendingDoNotChangeTheRegisteredOrder() {
        val initial = listOf(SETTINGS, GEMMA_HANDWRITING, COPY)
        val order = ShortcutMenuOrder(initial, true, false, false)
        val first = order.grid.first()
        assertTrue(order.placeInGrid(first, order.grid.size))
        assertEquals(first, order.grid.last())
        assertTrue(order.placeInGrid(DATE_PICKER, 0))
        assertEquals(DATE_PICKER, order.grid.first())
        assertFalse(order.placeInGrid(GEMMA_HANDWRITING, 0))
        assertEquals(initial, order.shortcuts)
    }

    @Test fun allToolsPinnedStillAllowsDroppingIntoAnEmptyGrid() {
        val order = ShortcutMenuOrder(ShortcutType.entries, true, true, false)
        assertTrue(order.grid.isEmpty())
        assertTrue(order.placeInGrid(SETTINGS, 0))
        assertEquals(listOf(SETTINGS), order.grid)
    }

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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShortcutMenuGridPersistenceTest {
    @Test fun onlySavedGridChangesSurviveReopeningAndHiddenItemsRetainTheirSlots() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val order = ShortcutMenuOrder(listOf(SETTINGS, COPY), false, false, true,
            gridOrder = listOf(PASTE, TEMPLATE, COPY, EMOJI, PASTE))
        assertTrue(order.placeInGrid(EMOJI, 0))
        assertTrue(ShortcutMenuOrder.loadGridOrder(context).isEmpty())
        order.saveGridOrder(context)
        // A later Settings change unpins COPY, pins PASTE, and composition has ended.
        val reopened = ShortcutMenuOrder(listOf(SETTINGS, PASTE), false, false, false,
            gridOrder = ShortcutMenuOrder.loadGridOrder(context))
        assertEquals(listOf(EMOJI, TEMPLATE, COPY), reopened.grid.take(3))
        assertEquals(reopened.tools.toSet(), (reopened.visible + reopened.grid).toSet())
        assertEquals(reopened.tools.size, reopened.visible.size + reopened.grid.size)
    }
}

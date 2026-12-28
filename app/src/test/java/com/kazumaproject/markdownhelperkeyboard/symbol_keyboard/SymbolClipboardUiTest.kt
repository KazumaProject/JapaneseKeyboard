package com.kazumaproject.markdownhelperkeyboard.symbol_keyboard

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.tabs.TabLayout
import com.kazumaproject.core.data.clicked_symbol.SymbolMode
import com.kazumaproject.core.data.clipboard.ClipboardItem
import com.kazumaproject.listeners.ClipboardItemAction
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.symbol_keyboard.ClipboardAdapter
import com.kazumaproject.symbol_keyboard.ClipboardContentClassifier
import com.kazumaproject.symbol_keyboard.ClipboardContentType
import com.kazumaproject.symbol_keyboard.CustomSymbolKeyboardView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import com.kazumaproject.symbol_keyboard.R as SymR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
class SymbolClipboardUiTest {

    private val sampleItems = listOf(
        ClipboardItem.Text(id = 1L, text = "Pinned memo", isPinned = true),
        ClipboardItem.Text(id = 2L, text = "https://developer.android.com", isPinned = false),
        ClipboardItem.Text(id = 3L, text = "user@example.jp", isPinned = false),
        ClipboardItem.Text(id = 4L, text = "Plain Japanese note", isPinned = false),
    )

    @Test
    fun planABottomBarRemainsVisibleAndHeaderSwapsAcrossModes() {
        withKeyboard { keyboard ->
            val categoryTab = keyboard.findViewById<TabLayout>(SymR.id.category_tab_layout)
            val headerContainer = keyboard.findViewById<View>(SymR.id.clipboard_header_container)
            val bottomBar = keyboard.findViewById<View>(SymR.id.bottom_bar)
            val modeTab = keyboard.findViewById<TabLayout>(SymR.id.mode_tab_layout)

            keyboard.setClipboardHistoryEnabled(true)
            keyboard.setSymbolLists(emptyList(), emptyList(), emptyList(), sampleItems, emptyList(), SymbolMode.CLIPBOARD)
            layout(keyboard)

            assertEquals(View.GONE, categoryTab.visibility)
            assertEquals(View.VISIBLE, headerContainer.visibility)
            assertEquals(View.VISIBLE, bottomBar.visibility)
            assertNotNull(keyboard.findViewById<View>(SymR.id.return_jp_keyboard_button))
            assertNotNull(keyboard.findViewById<View>(SymR.id.symbol_keyboard_delete_key))
            assertNotNull(keyboard.findViewById<SwitchMaterial>(SymR.id.clipboard_tab_switch))

            modeTab.getTabAt(SymbolMode.EMOJI.ordinal)?.select()
            layout(keyboard)

            assertEquals(View.VISIBLE, categoryTab.visibility)
            assertEquals(View.GONE, headerContainer.visibility)
        }
    }

    @Test
    fun programmaticHistorySyncDoesNotLoopToggleListenerAndUserToggleFiresIt() {
        withKeyboard { keyboard ->
            val switch = keyboard.findViewById<SwitchMaterial>(SymR.id.clipboard_tab_switch)
            val events = mutableListOf<Boolean>()
            keyboard.setOnClipboardHistoryToggleListener { events.add(it) }

            keyboard.setClipboardHistoryEnabled(true)
            keyboard.setClipboardHistoryEnabled(false)
            keyboard.setClipboardHistoryEnabled(true)
            assertTrue("Programmatic sync must not trigger listener", events.isEmpty())

            switch.performClick()
            assertEquals(listOf(false), events)
            assertFalse(switch.isChecked)

            keyboard.setSymbolLists(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), SymbolMode.CLIPBOARD)
            layout(keyboard)
            val cta = keyboard.findViewById<View>(SymR.id.clipboard_empty_cta_button)
            assertEquals(View.VISIBLE, cta.visibility)
            cta.performClick()
            assertEquals(listOf(false, true), events)
            assertTrue(switch.isChecked)

            // Paused with existing items -> banner CTA also re-enables history
            switch.performClick()
            keyboard.updateClipboardItems(sampleItems)
            layout(keyboard)
            val banner = keyboard.findViewById<View>(SymR.id.clipboard_paused_banner)
            val bannerCta = keyboard.findViewById<View>(SymR.id.clipboard_paused_banner_cta)
            assertEquals(View.VISIBLE, banner.visibility)
            bannerCta.performClick()
            assertEquals(listOf(false, true, false, true), events)
            assertTrue(switch.isChecked)
            assertEquals(View.GONE, banner.visibility)
        }
    }

    @Test
    fun historyOffAndEmptyStatesAndPopulatedMasonryPortrait() {
        withKeyboard { keyboard ->
            val emptyContainer = keyboard.findViewById<View>(SymR.id.clipboard_empty_state_container)
            val emptyCta = keyboard.findViewById<View>(SymR.id.clipboard_empty_cta_button)
            val pausedBanner = keyboard.findViewById<View>(SymR.id.clipboard_paused_banner)
            val recycler = keyboard.findViewById<RecyclerView>(SymR.id.symbol_candidate_recycler_view)

            // 1. History OFF with 0 items -> empty state + CTA visible, paused banner GONE
            keyboard.setClipboardHistoryEnabled(false)
            keyboard.setSymbolLists(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), SymbolMode.CLIPBOARD)
            layout(keyboard)
            assertEquals(View.VISIBLE, emptyContainer.visibility)
            assertEquals(View.VISIBLE, emptyCta.visibility)
            assertEquals(View.GONE, pausedBanner.visibility)
            assertEquals(View.GONE, recycler.visibility)

            // 2. History OFF with existing items -> items stay visible + paused banner VISIBLE
            keyboard.updateClipboardItems(sampleItems)
            layout(keyboard)
            assertEquals(View.GONE, emptyContainer.visibility)
            assertEquals(View.VISIBLE, pausedBanner.visibility)
            assertEquals(View.VISIBLE, recycler.visibility)
            assertTrue((recycler.adapter?.itemCount ?: 0) >= 1)

            // 3. History ON with 0 items -> empty state without CTA, paused banner GONE
            keyboard.setClipboardHistoryEnabled(true)
            keyboard.updateClipboardItems(emptyList())
            layout(keyboard)
            assertEquals(View.VISIBLE, emptyContainer.visibility)
            assertEquals(View.GONE, emptyCta.visibility)
            assertEquals(View.GONE, pausedBanner.visibility)
            assertEquals(View.GONE, recycler.visibility)

            // 4. History ON populated -> StaggeredGridLayoutManager with 2 spans + full-span headers + retention subtitle
            keyboard.setClipboardUnpinnedRetentionHours(3)
            keyboard.updateClipboardItems(sampleItems)
            layout(keyboard)

            assertEquals(View.GONE, emptyContainer.visibility)
            assertEquals(View.GONE, pausedBanner.visibility)
            assertEquals(View.VISIBLE, recycler.visibility)
            val lm = recycler.layoutManager as StaggeredGridLayoutManager
            assertEquals(2, lm.spanCount)

            val adapter = recycler.adapter as ClipboardAdapter
            assertTrue(adapter.isHeader(0))
            val pinnedHeaderView = recycler.findViewHolderForAdapterPosition(0)!!.itemView
            assertTrue((pinnedHeaderView.layoutParams as StaggeredGridLayoutManager.LayoutParams).isFullSpan)

            val recentHeaderPos = (0 until adapter.itemCount).first { pos ->
                pos > 0 && adapter.isHeader(pos)
            }
            val recentHeaderHolder = recycler.findViewHolderForAdapterPosition(recentHeaderPos)!!
            assertTrue((recentHeaderHolder.itemView.layoutParams as StaggeredGridLayoutManager.LayoutParams).isFullSpan)
            val subtitle = recentHeaderHolder.itemView.findViewById<TextView>(SymR.id.clipboard_section_subtitle)
            assertEquals(View.VISIBLE, subtitle.visibility)
            assertTrue(subtitle.text.toString().contains("3"))
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land")
    fun landscapeUsesThreeColumnStaggeredGrid() {
        withKeyboard { keyboard ->
            keyboard.setClipboardHistoryEnabled(true)
            keyboard.setSymbolLists(emptyList(), emptyList(), emptyList(), sampleItems, emptyList(), SymbolMode.CLIPBOARD)
            layout(keyboard)

            val recycler = keyboard.findViewById<RecyclerView>(SymR.id.symbol_candidate_recycler_view)
            val lm = recycler.layoutManager as StaggeredGridLayoutManager
            assertEquals(3, lm.spanCount)
        }
    }

    @Test
    fun typeChipsDefaultOnAndToggleableOffAndImageClassified() {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            assertEquals(
                ClipboardContentType.IMAGE,
                ClipboardContentClassifier.classify(ClipboardItem.Image(id = 99L, bitmap = bitmap)),
            )

            withKeyboard { keyboard ->
                keyboard.setClipboardHistoryEnabled(true)
                keyboard.setSymbolLists(emptyList(), emptyList(), emptyList(), sampleItems, emptyList(), SymbolMode.CLIPBOARD)
                layout(keyboard)

                val recycler = keyboard.findViewById<RecyclerView>(SymR.id.symbol_candidate_recycler_view)
                // Position 3 is URL item (0=pinned hdr, 1=pinned memo, 2=recent hdr, 3=URL)
                val urlHolder = recycler.findViewHolderForAdapterPosition(3)!!
                val urlChip = urlHolder.itemView.findViewById<TextView>(SymR.id.clipboard_type_chip)
                assertEquals(View.VISIBLE, urlChip.visibility)
                assertEquals("URL", urlChip.text.toString())

                // Plain text item at position 5 has no chip
                val plainHolder = recycler.findViewHolderForAdapterPosition(5)!!
                val plainChip = plainHolder.itemView.findViewById<TextView>(SymR.id.clipboard_type_chip)
                assertEquals(View.GONE, plainChip.visibility)

                // Toggle chips OFF
                keyboard.setShowClipboardTypeChips(false)
                layout(keyboard)
                val urlChipAfter = recycler.findViewHolderForAdapterPosition(3)!!
                    .itemView.findViewById<TextView>(SymR.id.clipboard_type_chip)
                assertEquals(View.GONE, urlChipAfter.visibility)
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun normalTapPastesAndMenuPopupIsNonFocusableAndDispatchesActions() {
        withKeyboard { keyboard ->
            val pasted = mutableListOf<Long>()
            val actions = mutableListOf<Pair<Long, ClipboardItemAction>>()
            keyboard.setOnClipboardItemClickListener { item ->
                pasted.add((item as ClipboardItem.Text).id)
            }
            keyboard.setOnClipboardItemLongClickListener { item, action ->
                actions.add((item as ClipboardItem.Text).id to action)
            }
            keyboard.setClipboardHistoryEnabled(true)
            keyboard.setSymbolLists(emptyList(), emptyList(), emptyList(), sampleItems, emptyList(), SymbolMode.CLIPBOARD)
            layout(keyboard)

            val recycler = keyboard.findViewById<RecyclerView>(SymR.id.symbol_candidate_recycler_view)
            val adapter = recycler.adapter as ClipboardAdapter
            val pinnedCard = recycler.findViewHolderForAdapterPosition(1)!!.itemView
            pinnedCard.performClick()
            assertEquals(listOf(1L), pasted)

            // Open popup via menu button
            val menuBtn = pinnedCard.findViewById<ImageView>(SymR.id.clipboard_card_menu_button)
            menuBtn.performClick()
            shadowOf(Looper.getMainLooper()).idle()

            val popup = ReflectionHelpers.getField<PopupWindow?>(adapter, "activeActionPopup")
            assertNotNull("Action popup should open", popup)
            assertFalse("Action popup must be non-focusable", popup!!.isFocusable)
            assertTrue(adapter.isActionPopupShowing())

            // Dismiss via explicit method
            keyboard.dismissClipboardPopupMenu()
            assertFalse(adapter.isActionPopupShowing())
            assertNull(ReflectionHelpers.getField<PopupWindow?>(adapter, "activeActionPopup"))

            // Open via long-click and verify dismiss on window hidden
            pinnedCard.performLongClick()
            assertTrue(adapter.isActionPopupShowing())
            keyboard.dispatchWindowVisibilityChanged(View.GONE)
            assertFalse(adapter.isActionPopupShowing())

            // Open and verify dismiss on mode switch
            keyboard.dispatchWindowVisibilityChanged(View.VISIBLE)
            pinnedCard.performLongClick()
            assertTrue(adapter.isActionPopupShowing())
            keyboard.findViewById<TabLayout>(SymR.id.mode_tab_layout)
                .getTabAt(SymbolMode.EMOJI.ordinal)?.select()
            layout(keyboard)
            assertFalse(adapter.isActionPopupShowing())
            assertTrue(actions.isEmpty())
        }
    }

    @Test
    fun editModeSupportsSelectAllBatchPinUnpinBatchDeletePruningAndAutoExit() {
        withKeyboard { keyboard ->
            val batchCalls = mutableListOf<Pair<List<Long>, ClipboardItemAction>>()
            keyboard.setOnClipboardBatchActionListener { items, action ->
                batchCalls.add(items.map { (it as ClipboardItem.Text).id } to action)
            }
            keyboard.setClipboardHistoryEnabled(true)
            keyboard.setSymbolLists(emptyList(), emptyList(), emptyList(), sampleItems, emptyList(), SymbolMode.CLIPBOARD)
            layout(keyboard)

            val editBtn = keyboard.findViewById<View>(SymR.id.clipboard_edit_button)
            val normalHeader = keyboard.findViewById<View>(SymR.id.clipboard_header_normal)
            val editHeader = keyboard.findViewById<View>(SymR.id.clipboard_header_edit)
            val selectAllBtn = keyboard.findViewById<TextView>(SymR.id.clipboard_edit_select_all_button)
            val pinBtn = keyboard.findViewById<View>(SymR.id.clipboard_edit_pin_button)
            val deleteBtn = keyboard.findViewById<View>(SymR.id.clipboard_edit_delete_button)
            val countText = keyboard.findViewById<TextView>(SymR.id.clipboard_edit_count_text)
            val recycler = keyboard.findViewById<RecyclerView>(SymR.id.symbol_candidate_recycler_view)

            // Enter edit mode -> 0 selected, pin & delete disabled
            editBtn.performClick()
            layout(keyboard)
            assertEquals(View.GONE, normalHeader.visibility)
            assertEquals(View.VISIBLE, editHeader.visibility)
            assertFalse(pinBtn.isEnabled)
            assertFalse(deleteBtn.isEnabled)

            // Select pinned item only -> batch action must be UNPIN
            recycler.findViewHolderForAdapterPosition(1)!!.itemView.performClick()
            layout(keyboard)
            assertTrue(pinBtn.isEnabled)
            assertTrue(countText.text.toString().contains("1"))
            pinBtn.performClick()
            assertEquals(listOf(listOf(1L) to ClipboardItemAction.UNPIN), batchCalls)
            assertEquals(View.VISIBLE, normalHeader.visibility)

            // Re-enter edit mode, Select All (mixed pinned + unpinned) -> batch action must be PIN
            batchCalls.clear()
            editBtn.performClick()
            selectAllBtn.performClick()
            layout(keyboard)
            assertTrue(countText.text.toString().contains("4"))
            pinBtn.performClick()
            assertEquals(1, batchCalls.size)
            assertEquals(ClipboardItemAction.PIN, batchCalls[0].second)
            assertEquals(setOf(1L, 2L, 3L, 4L), batchCalls[0].first.toSet())

            // Re-enter, select all, prune deleted IDs via updateClipboardItems
            editBtn.performClick()
            selectAllBtn.performClick()
            keyboard.updateClipboardItems(listOf(sampleItems[0], sampleItems[1]))
            layout(keyboard)
            assertTrue(countText.text.toString().contains("2"))

            // Batch delete dispatches remaining selected IDs and exits edit mode
            batchCalls.clear()
            deleteBtn.performClick()
            assertEquals(1, batchCalls.size)
            assertEquals(ClipboardItemAction.DELETE, batchCalls[0].second)
            assertEquals(setOf(1L, 2L), batchCalls[0].first.toSet())
            assertEquals(View.VISIBLE, normalHeader.visibility)

            // Updating to empty while in edit mode auto-exits edit mode
            editBtn.performClick()
            assertEquals(View.VISIBLE, editHeader.visibility)
            keyboard.updateClipboardItems(emptyList())
            assertEquals(View.VISIBLE, normalHeader.visibility)
        }
    }

    @Test
    fun releaseDismissesPopupAndClearsAllListeners() {
        withKeyboard { keyboard ->
            keyboard.setOnClipboardBatchActionListener { _, _ -> }
            keyboard.setOnClipboardItemClickListener { }
            keyboard.setOnClipboardItemLongClickListener { _, _ -> }
            keyboard.setClipboardHistoryEnabled(true)
            keyboard.setSymbolLists(emptyList(), emptyList(), emptyList(), sampleItems, emptyList(), SymbolMode.CLIPBOARD)
            layout(keyboard)

            val recycler = keyboard.findViewById<RecyclerView>(SymR.id.symbol_candidate_recycler_view)
            val adapter = recycler.adapter as ClipboardAdapter
            recycler.findViewHolderForAdapterPosition(1)!!.itemView.performLongClick()
            assertTrue(adapter.isActionPopupShowing())

            keyboard.release()

            assertFalse(adapter.isActionPopupShowing())
            assertEquals(0, adapter.itemCount)
            assertTrue(ReflectionHelpers.getField<List<*>>(keyboard, "clipBoardItems").isEmpty())
            assertNull(ReflectionHelpers.getField<Any?>(keyboard, "clipboardBatchActionListener"))
            assertNull(ReflectionHelpers.getField<Any?>(keyboard, "clipboardItemClickListener"))
            assertNull(ReflectionHelpers.getField<Any?>(keyboard, "clipboardItemLongClickListener"))
            assertNull(ReflectionHelpers.getField<Any?>(adapter, "onItemClickListener"))
            assertNull(ReflectionHelpers.getField<Any?>(adapter, "onItemActionListener"))
            assertNull(ReflectionHelpers.getField<Any?>(adapter, "onSelectionToggleListener"))
            assertNull(ReflectionHelpers.getField<Any?>(adapter, "onEnterSelectionModeListener"))
        }
    }

    @Test
    fun hidingViewDismissesActionPopup() {
        withKeyboard { keyboard ->
            keyboard.setClipboardHistoryEnabled(true)
            keyboard.setSymbolLists(emptyList(), emptyList(), emptyList(), sampleItems, emptyList(), SymbolMode.CLIPBOARD)
            layout(keyboard)

            val recycler = keyboard.findViewById<RecyclerView>(SymR.id.symbol_candidate_recycler_view)
            val adapter = recycler.adapter as ClipboardAdapter
            recycler.findViewHolderForAdapterPosition(1)!!.itemView.performLongClick()
            assertTrue(adapter.isActionPopupShowing())

            keyboard.visibility = View.GONE
            assertFalse(adapter.isActionPopupShowing())
            assertNull(ReflectionHelpers.getField<PopupWindow?>(adapter, "activeActionPopup"))
        }
    }

    @Test
    fun updatingClipboardItemsDismissesActionPopup() {
        withKeyboard { keyboard ->
            keyboard.setClipboardHistoryEnabled(true)
            keyboard.setSymbolLists(emptyList(), emptyList(), emptyList(), sampleItems, emptyList(), SymbolMode.CLIPBOARD)
            layout(keyboard)

            val recycler = keyboard.findViewById<RecyclerView>(SymR.id.symbol_candidate_recycler_view)
            val adapter = recycler.adapter as ClipboardAdapter
            recycler.findViewHolderForAdapterPosition(1)!!.itemView.performLongClick()
            assertTrue(adapter.isActionPopupShowing())

            keyboard.updateClipboardItems(listOf(sampleItems[0]))
            layout(keyboard)
            assertFalse(adapter.isActionPopupShowing())
            assertNull(ReflectionHelpers.getField<PopupWindow?>(adapter, "activeActionPopup"))
        }
    }

    @Test
    fun configurationChangeToLandscapeUpdatesSpanCountAndDismissesPopup() {
        withKeyboard { keyboard ->
            keyboard.setClipboardHistoryEnabled(true)
            keyboard.setSymbolLists(emptyList(), emptyList(), emptyList(), sampleItems, emptyList(), SymbolMode.CLIPBOARD)
            layout(keyboard)

            val recycler = keyboard.findViewById<RecyclerView>(SymR.id.symbol_candidate_recycler_view)
            val lm = recycler.layoutManager as StaggeredGridLayoutManager
            val adapter = recycler.adapter as ClipboardAdapter
            assertEquals(2, lm.spanCount)

            recycler.findViewHolderForAdapterPosition(1)!!.itemView.performLongClick()
            assertTrue(adapter.isActionPopupShowing())

            val landConfig = Configuration(keyboard.resources.configuration).apply {
                orientation = Configuration.ORIENTATION_LANDSCAPE
            }
            keyboard.dispatchConfigurationChanged(landConfig)

            assertEquals(3, lm.spanCount)
            assertFalse(adapter.isActionPopupShowing())
            assertNull(ReflectionHelpers.getField<PopupWindow?>(adapter, "activeActionPopup"))
        }
    }

    @Test
    fun recycledImageBitmapDoesNotCrashAndClearsImageView() {
        val recycledBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        recycledBitmap.recycle()

        withKeyboard { keyboard ->
            keyboard.setClipboardHistoryEnabled(true)
            keyboard.setSymbolLists(
                emptyList(),
                emptyList(),
                emptyList(),
                listOf(ClipboardItem.Image(id = 10L, bitmap = recycledBitmap)),
                emptyList(),
                SymbolMode.CLIPBOARD,
            )
            layout(keyboard)

            val recycler = keyboard.findViewById<RecyclerView>(SymR.id.symbol_candidate_recycler_view)
            val imageHolder = recycler.findViewHolderForAdapterPosition(1)!!
            val imageView = imageHolder.itemView.findViewById<ImageView>(SymR.id.clipboard_image_view)
            assertNull("Recycled bitmap must not be bound to ImageView", imageView.drawable)
        }
    }

    @Test
    fun addButtonRemainsEnabledWhenEmptyAndFiresCallback() {
        withKeyboard { keyboard ->
            var addClicks = 0
            keyboard.setOnClipboardAddClickListener { addClicks++ }
            keyboard.setClipboardHistoryEnabled(true)
            keyboard.setSymbolLists(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), SymbolMode.CLIPBOARD)
            layout(keyboard)

            val addBtn = keyboard.findViewById<View>(SymR.id.clipboard_add_button)
            assertTrue(addBtn.isEnabled)
            assertEquals(View.VISIBLE, addBtn.visibility)
            addBtn.performClick()
            assertEquals(1, addClicks)
        }
    }

    @Test
    fun actionPopupShowsEditOnlyForTextItemsWhenListenerIsSet() {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            withKeyboard { keyboard ->
                val edited = mutableListOf<Long>()
                keyboard.setOnClipboardEditItemListener { edited.add(it.id) }
                keyboard.setClipboardHistoryEnabled(true)
                keyboard.setSymbolLists(
                    emptyList(),
                    emptyList(),
                    emptyList(),
                    listOf(
                        ClipboardItem.Text(id = 1L, text = "editable text", isPinned = true),
                        ClipboardItem.Image(id = 2L, bitmap = bitmap, isPinned = false),
                    ),
                    emptyList(),
                    SymbolMode.CLIPBOARD,
                )
                layout(keyboard)

                val recycler = keyboard.findViewById<RecyclerView>(SymR.id.symbol_candidate_recycler_view)
                val adapter = recycler.adapter as ClipboardAdapter

                // Text card popup contains Edit button (5 buttons total)
                recycler.findViewHolderForAdapterPosition(1)!!.itemView.performLongClick()
                val textPopup = ReflectionHelpers.getField<PopupWindow?>(adapter, "activeActionPopup")!!
                val textRow = textPopup.contentView as android.widget.LinearLayout
                assertEquals(5, textRow.childCount)
                textRow.getChildAt(2).performClick()
                assertEquals(listOf(1L), edited)
                assertFalse(adapter.isActionPopupShowing())

                // Image card popup omits Edit button (4 buttons total)
                recycler.findViewHolderForAdapterPosition(3)!!.itemView.performLongClick()
                val imgPopup = ReflectionHelpers.getField<PopupWindow?>(adapter, "activeActionPopup")!!
                val imgRow = imgPopup.contentView as android.widget.LinearLayout
                assertEquals(4, imgRow.childCount)
                keyboard.dismissClipboardPopupMenu()
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun undoBarShowsDispatchesUndoAndDiscardsOnHideOrTimeout() {
        withKeyboard { keyboard ->
            var undoClicks = 0
            var dismissedCount = 0
            keyboard.setOnClipboardUndoDeleteListener { undoClicks++ }
            keyboard.setOnClipboardUndoDismissedListener { dismissedCount++ }
            keyboard.setClipboardHistoryEnabled(true)
            keyboard.setSymbolLists(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), SymbolMode.CLIPBOARD)
            layout(keyboard)

            val undoBar = keyboard.findViewById<View>(SymR.id.clipboard_undo_bar)
            val undoMsg = keyboard.findViewById<TextView>(SymR.id.clipboard_undo_message)
            val undoAction = keyboard.findViewById<View>(SymR.id.clipboard_undo_action_button)

            // Visible even when list becomes empty after deleting last item
            keyboard.showClipboardUndoBar(deletedCount = 1, durationMs = 5000L)
            assertEquals(View.VISIBLE, undoBar.visibility)
            assertTrue(undoMsg.text.toString().contains("1"))

            // Clicking Undo hides bar without firing dismissed callback
            undoAction.performClick()
            assertEquals(View.GONE, undoBar.visibility)
            assertEquals(1, undoClicks)
            assertEquals(0, dismissedCount)

            // Timeout hides bar and notifies dismissed callback
            keyboard.showClipboardUndoBar(deletedCount = 3, durationMs = 100L)
            assertTrue(undoMsg.text.toString().contains("3"))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))
            assertEquals(View.GONE, undoBar.visibility)
            assertEquals(1, dismissedCount)

            // Hiding keyboard view hides bar and notifies dismissed callback
            keyboard.showClipboardUndoBar(deletedCount = 2, durationMs = 5000L)
            keyboard.visibility = View.GONE
            assertEquals(View.GONE, undoBar.visibility)
            assertEquals(2, dismissedCount)

            // release() clears new listeners
            keyboard.release()
            assertNull(ReflectionHelpers.getField<Any?>(keyboard, "clipboardAddClickListener"))
            assertNull(ReflectionHelpers.getField<Any?>(keyboard, "clipboardUndoDeleteListener"))
            assertNull(ReflectionHelpers.getField<Any?>(keyboard, "clipboardUndoDismissedListener"))
            assertNull(ReflectionHelpers.getField<Any?>(keyboard.findViewById<RecyclerView>(SymR.id.symbol_candidate_recycler_view).adapter, "onEditItemListener"))
        }
    }

    private fun withKeyboard(block: (CustomSymbolKeyboardView) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val keyboard = CustomSymbolKeyboardView(
                ContextThemeWrapper(activity, R.style.Theme_MarkdownKeyboard),
            )
            activity.setContentView(keyboard)
            block(keyboard)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun layout(keyboard: CustomSymbolKeyboardView) {
        val density = keyboard.resources.displayMetrics.density
        keyboard.measure(
            View.MeasureSpec.makeMeasureSpec(
                (keyboard.resources.configuration.screenWidthDp * density).toInt(),
                View.MeasureSpec.EXACTLY,
            ),
            View.MeasureSpec.makeMeasureSpec((320 * density).toInt(), View.MeasureSpec.EXACTLY),
        )
        keyboard.layout(0, 0, keyboard.measuredWidth, keyboard.measuredHeight)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
    }
}

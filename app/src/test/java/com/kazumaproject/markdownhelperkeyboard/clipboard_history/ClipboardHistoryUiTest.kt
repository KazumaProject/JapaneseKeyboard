package com.kazumaproject.markdownhelperkeyboard.clipboard_history

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.data.clipboard.ClipboardItem
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardFileStore
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ItemType
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.ui.ClipboardHistoryAdapter
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.ui.ClipboardHistoryFilter
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.ui.ClipboardHistoryFragment
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.ui.ClipboardHistoryListItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.ui.ClipboardHistoryViewModel
import com.kazumaproject.markdownhelperkeyboard.repository.ClipboardHistoryRepository
import java.io.File
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
@OptIn(ExperimentalCoroutinesApi::class)
class ClipboardHistoryUiTest {

    private val testDispatcher = StandardTestDispatcher()

    private val sampleItems = listOf(
        ClipboardHistoryItem(
            id = 1L,
            itemType = ItemType.TEXT,
            preview = "kazuma@example.jp",
            contentPath = "/tmp/1.txt",
            timestamp = 4000L,
            isPinned = true,
        ),
        ClipboardHistoryItem(
            id = 2L,
            itemType = ItemType.TEXT,
            preview = "https://developer.android.com",
            contentPath = "/tmp/2.txt",
            timestamp = 3000L,
            isPinned = false,
        ),
        ClipboardHistoryItem(
            id = 3L,
            itemType = ItemType.IMAGE,
            preview = "[画像]",
            contentPath = "/tmp/nonexistent.png",
            timestamp = 2000L,
            isPinned = false,
        ),
        ClipboardHistoryItem(
            id = 4L,
            itemType = ItemType.TEXT,
            preview = "Meeting notes",
            contentPath = "/tmp/4.txt",
            timestamp = 1000L,
            isPinned = false,
        ),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun filterAndSectioningMatchQueriesAndFilterChips() {
        assertEquals(4, ClipboardHistoryViewModel.filterItems(sampleItems, "", ClipboardHistoryFilter.ALL).size)
        assertEquals(listOf(1L), ClipboardHistoryViewModel.filterItems(sampleItems, "", ClipboardHistoryFilter.PINNED).map { it.id })
        assertEquals(listOf(1L, 2L, 4L), ClipboardHistoryViewModel.filterItems(sampleItems, "", ClipboardHistoryFilter.TEXT).map { it.id })
        assertEquals(listOf(3L), ClipboardHistoryViewModel.filterItems(sampleItems, "", ClipboardHistoryFilter.IMAGE).map { it.id })
        assertEquals(listOf(2L), ClipboardHistoryViewModel.filterItems(sampleItems, "ANDROID", ClipboardHistoryFilter.TEXT).map { it.id })
        assertEquals(listOf(3L), ClipboardHistoryViewModel.filterItems(sampleItems, "image", ClipboardHistoryFilter.ALL).map { it.id })

        val sectioned = ClipboardHistoryViewModel.buildSectionedList(sampleItems)
        assertEquals(6, sectioned.size)
        assertEquals(
            ClipboardHistoryListItem.Header(ClipboardHistoryListItem.HeaderKind.PINNED, 1),
            sectioned[0],
        )
        assertEquals(
            ClipboardHistoryListItem.Header(ClipboardHistoryListItem.HeaderKind.RECENT, 3),
            sectioned[2],
        )
    }

    @Test
    fun adapterRendersFullSpanHeadersTypeChipsPinToggleAndClearsOnRelease() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val themed = ContextThemeWrapper(activity, R.style.Theme_MarkdownKeyboard)
            val recycler = RecyclerView(themed).apply {
                layoutManager = StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL)
            }
            val toggled = mutableListOf<Long>()
            val clicked = mutableListOf<Long>()
            val adapter = ClipboardHistoryAdapter(
                onItemClicked = { clicked.add(it.id) },
                onPinToggleClicked = { toggled.add(it.id) },
            )
            recycler.adapter = adapter
            adapter.submitList(ClipboardHistoryViewModel.buildSectionedList(sampleItems))
            activity.setContentView(recycler)
            recycler.measure(
                View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
            )
            recycler.layout(0, 0, 720, 1200)

            val pinnedHeader = recycler.findViewHolderForAdapterPosition(0)!!.itemView
            assertTrue((pinnedHeader.layoutParams as StaggeredGridLayoutManager.LayoutParams).isFullSpan)

            val emailHolder = recycler.findViewHolderForAdapterPosition(1)!!.itemView
            val emailChip = emailHolder.findViewById<TextView>(R.id.clipboard_type_chip)
            assertEquals(View.VISIBLE, emailChip.visibility)
            emailHolder.findViewById<View>(R.id.button_toggle_pin).performClick()
            assertEquals(listOf(1L), toggled)
            emailHolder.performClick()
            assertEquals(listOf(1L), clicked)

            val urlHolder = recycler.findViewHolderForAdapterPosition(3)!!.itemView
            assertEquals("URL", urlHolder.findViewById<TextView>(R.id.clipboard_type_chip).text.toString())

            // Plain text card hides type chip
            val plainHolder = recycler.findViewHolderForAdapterPosition(5)!!.itemView
            assertEquals(View.GONE, plainHolder.findViewById<TextView>(R.id.clipboard_type_chip).visibility)

            // Nonexistent image does not throw
            val imageHolder = recycler.findViewHolderForAdapterPosition(4)!!.itemView
            assertEquals(View.VISIBLE, imageHolder.findViewById<View>(R.id.clipboard_image_type_badge).visibility)

            adapter.clearCache()
            assertEquals(0, adapter.itemCount)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun viewModelSupportsAddPinBatchAndUndoDeletion() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = mock<ClipboardHistoryRepository>()
        val fileStore = mock<ClipboardFileStore>()
        whenever(repo.allHistory).thenReturn(MutableStateFlow(sampleItems))
        whenever(repo.getFullText(sampleItems[0])).thenReturn("full email text")
        val vm = ClipboardHistoryViewModel(repo, fileStore, context).apply {
            ioDispatcher = testDispatcher
        }

        vm.insertNewText("  new snippet  ", isPinned = true)
        advanceUntilIdle()
        verify(repo).insertClipboardItem(
            ClipboardItem.Text(id = 0L, text = "new snippet", isPinned = true),
            isPinned = true,
        )

        var deletedCount = 0
        vm.deleteWithUndo(listOf(sampleItems[0])) { deletedCount = it }
        advanceUntilIdle()
        assertEquals(1, deletedCount)
        verify(repo).deleteByIds(listOf(1L))

        vm.undoLastDeletion()
        advanceUntilIdle()
        verify(repo).insertClipboardItem(
            ClipboardItem.Text(id = 0L, text = "full email text", isPinned = true),
            isPinned = true,
        )

        vm.enterSelectionMode(1L)
        vm.toggleSelection(2L)
        assertEquals(setOf(1L, 2L), vm.selectedIds.value)
        vm.toggleSelectAll(listOf(1L, 2L))
        assertTrue(vm.selectedIds.value.isEmpty())
        vm.exitSelectionMode()
        vm.discardUndoBuffer()
    }

    @Test
    fun replacingSnackbarDoesNotDiscardSecondDeletion() = runTest {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val themed = ContextThemeWrapper(activity, R.style.Theme_MarkdownKeyboard)
            val repo = mock<ClipboardHistoryRepository>()
            whenever(repo.allHistory).thenReturn(MutableStateFlow(sampleItems))
            for (item in sampleItems.take(2)) {
                whenever(repo.getFullText(item)).thenReturn(item.preview)
            }
            val vm = ClipboardHistoryViewModel(repo, mock(), themed).apply {
                ioDispatcher = testDispatcher
            }
            val fragment = spy(ClipboardHistoryFragment())
            doReturn(themed).whenever(fragment).context
            val type = ClipboardHistoryFragment::class.java
            type.getDeclaredField("viewModel\$delegate").apply {
                isAccessible = true
                set(fragment, lazyOf(vm))
            }
            val root = fragment.onCreateView(LayoutInflater.from(themed), null, null)
            activity.setContentView(root)
            val main = shadowOf(Looper.getMainLooper())
            val delete = type.getDeclaredMethod("deleteItemsWithUndoSnackbar", List::class.java)
            delete.isAccessible = true
            for (item in sampleItems.take(2)) {
                delete.invoke(fragment, listOf(item))
                advanceUntilIdle()
                main.idleFor(Duration.ofMillis(650))
            }
            root.findViewById<View>(com.google.android.material.R.id.snackbar_action).performClick()
            advanceUntilIdle()
            main.idleFor(Duration.ofMillis(650))
            verify(repo).insertClipboardItem(
                ClipboardItem.Text(id = 0L, text = sampleItems[1].preview, isPinned = false),
                isPinned = false,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun failedStagingLeavesSelectedClipsIntact() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = mock<ClipboardHistoryRepository>()
        val source = File.createTempFile("clip-", ".png", context.filesDir)
        val blockedCache = object : ContextWrapper(context) {
            override fun getCacheDir() = source
        }
        val image = sampleItems[2].copy(contentPath = source.absolutePath)
        val selection = listOf(sampleItems[0], image)
        whenever(repo.allHistory).thenReturn(MutableStateFlow(selection))
        whenever(repo.getFullText(sampleItems[0])).thenReturn(sampleItems[0].preview)
        val vm = ClipboardHistoryViewModel(repo, mock(), blockedCache).apply {
            ioDispatcher = testDispatcher
        }
        var deleted = -1
        vm.deleteWithUndo(selection) { deleted = it }
        advanceUntilIdle()

        verify(repo, never()).deleteByIds(any())
        assertEquals(0, deleted)
    }
}

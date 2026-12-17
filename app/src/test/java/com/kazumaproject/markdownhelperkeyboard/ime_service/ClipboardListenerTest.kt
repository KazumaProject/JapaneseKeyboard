package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Looper
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ItemType
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.clipboard.ClipboardUtil
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipboardListenerTest {
    @Test fun duplicateCopyRefreshesPreviewWithoutSavingAnotherHistoryItem() = runBlocking {
        val ime = Robolectric.buildService(IMEService::class.java).get()
        val clipboard = ime.getSystemService(ClipboardManager::class.java)!!
        val text = "copy"
        val last = ClipboardHistoryItem(itemType = ItemType.TEXT, preview = text, contentPath = "last")
        try {
            AppPreference.init(ime)
            ime.appPreference = AppPreference
            ime.clipboardUtil = ClipboardUtil(ime)
            ime.clipboardHistoryRepository = mock()
            whenever(ime.clipboardHistoryRepository.getLatestItem()).thenReturn(last)
            whenever(ime.clipboardHistoryRepository.getFullText(last)).thenReturn(text)
            ReflectionHelpers.setField(ime, "isClipboardHistoryFeatureEnabled", true)
            ReflectionHelpers.setField(ime, "selectedEditorText", text)
            ReflectionHelpers.setField(ime, "editorTextSelected", true)
            clipboard.setPrimaryClip(ClipData.newPlainText(null, text))
            val listener = ReflectionHelpers.getField<ClipboardManager.OnPrimaryClipChangedListener>(
                ime, "clipboardListener"
            )
            listener.onPrimaryClipChanged()
            val main = shadowOf(Looper.getMainLooper())
            val deadline = System.nanoTime() + 5_000_000_000L
            fun preview() = (ReflectionHelpers.getField<CandidateStripContent>(
                ime, "currentCandidateStripContent"
            ) as? CandidateStripContent.EmptyState)?.clipboardPreview
            while (preview() == null && System.nanoTime() < deadline) {
                main.idle()
                if (preview() == null) Thread.sleep(10)
            }
            assertEquals(text, preview()?.text)
            verify(ime.clipboardHistoryRepository).getFullText(last)
            verify(ime.clipboardHistoryRepository, never()).insertFromClipboard(any(), any())
            Unit
        } finally {
            ReflectionHelpers.getField<CoroutineScope>(ime, "ioScope").cancel()
            ReflectionHelpers.getField<CoroutineScope>(ime, "scope").cancel()
            ReflectionHelpers.getField<ExecutorCoroutineDispatcher>(ime, "kanaKanjiConversionDispatcher").close()
        }
    }
}

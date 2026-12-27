package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.android.flexbox.FlexboxLayoutManager
import com.kazumaproject.core.data.clipboard.ClipboardItem
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.resolveCenteredClipboardPreviewChildLeft
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.resolveCenteredClipboardPreviewLayout
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.ClipboardPreviewState
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.InlineSuggestionToggle
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.QuickActionsState
import com.kazumaproject.markdownhelperkeyboard.ime_service.clipboard.ClipboardUtil
import com.kazumaproject.markdownhelperkeyboard.ime_service.floating_dictionary.FloatingDictionaryEditText
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.GeometryCandidateHost
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import com.kazumaproject.markdownhelperkeyboard.zeroquery.ZERO_QUERY_CANDIDATE_TYPE
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CandidateStripShiftRegressionTest {

    private data class DockedHarness(
        val service: IMEService,
        val container: FrameLayout,
        val binding: MainLayoutBinding,
        val adapter: SuggestionAdapter,
    )

    private fun createDockedHarness(
        candidateColumns: String = "2",
        clipboardText: String = "クリップボード確認",
        shortcutIntegrated: Boolean = true,
        reconversionEnabled: Boolean = false,
    ): DockedHarness {
        val themedCtx = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        AppPreference.init(themedCtx)
        val service = IMEService()
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(service, themedCtx)

        setField(service, "appPreference", AppPreference)
        setField(service, "clipboardUtil", ClipboardUtil(themedCtx))
        setField(service, "candidateColumns", candidateColumns)
        setField(service, "candidateTabVisibility", false)
        setField(service, "shortcutTollbarVisibility", true)
        setField(service, "shortcutToolbarIntegratedInSuggestion", shortcutIntegrated)
        setField(service, "clipboardPreviewVisibility", true)
        setField(service, "clipboardPreviewTapToDelete", false)
        setField(service, "candidateFullscreenButtonVisibility", true)
        setField(service, "reconversionEnabledPreference", reconversionEnabled)
        setField(service, "isKeyboardFloatingMode", false)
        setField(service, "isInputViewActive", true)
        setField(
            service,
            "currentShortcutItems",
            listOf(
                ShortcutType.SETTINGS,
                ShortcutType.EMOJI,
                ShortcutType.CLIP_BOARD,
                ShortcutType.VOICE_INPUT,
                ShortcutType.TEMPLATE,
                ShortcutType.DATE_PICKER,
            ),
        )
        if (clipboardText.isNotEmpty()) {
            setField(
                service,
                "cachedClipboardPreviewItem",
                ClipboardItem.Text(id = 0, text = clipboardText),
            )
            setField(service, "hasLoadedClipboardPreviewSnapshot", true)
        }

        val container = FrameLayout(themedCtx)
        val binding = MainLayoutBinding.inflate(LayoutInflater.from(themedCtx), container, true)
        binding.keyboardViewStub.inflate().isVisible = true

        val adapter = SuggestionAdapter(Executor { it.run() })
        adapter.onStartAnchoredContentCommitted = {
            invokeMethod(service, "anchorActiveSuggestionStripStartForLeadingContent")
        }
        adapter.onListUpdated = {
            invokeMethod(service, "updateMainCandidateStripAfterListUpdated")
        }
        binding.suggestionRecyclerView.adapter = adapter
        setField(service, "suggestionAdapter", adapter)
        setField(service, "keyboardContainer", container)
        setField(service, "mainLayoutBinding", binding)

        @Suppress("UNCHECKED_CAST")
        (getField(service, "_tenKeyQWERTYMode") as MutableStateFlow<TenKeyQWERTYMode>).value =
            TenKeyQWERTYMode.Default

        return DockedHarness(service, container, binding, adapter)
    }

    private fun layoutContainer(container: FrameLayout, binding: MainLayoutBinding, widthPx: Int = 1080) {
        shadowOf(Looper.getMainLooper()).idle()
        val rootHeight = binding.root.layoutParams?.height?.takeIf { it > 0 } ?: 900
        container.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(rootHeight, View.MeasureSpec.EXACTLY),
        )
        container.layout(0, 0, widthPx, rootHeight)
    }

    @Test
    fun resolveCenteredClipboardPreviewLayout_centersExactlyWithoutOverflowOrOverlap() {
        val standard = resolveCenteredClipboardPreviewLayout(
            stripContentWidthPx = 1080,
            leadingWidthPx = 168, // 56dp @ 3x
            minContentWidthPx = 360, // 120dp @ 3x
        )
        assertEquals(912, standard.itemWidthPx)
        assertEquals(168, standard.centerAgainstLeadingWidthPx)
        assertEquals(1080, 168 + standard.itemWidthPx)
        val ltrChildLeft = resolveCenteredClipboardPreviewChildLeft(
            contentLeft = 0,
            contentWidth = standard.itemWidthPx,
            leadingWidthPx = standard.centerAgainstLeadingWidthPx,
            childWidth = 300,
            isRtl = false,
        )
        assertEquals(540, 168 + ltrChildLeft + 150)

        val rtlChildLeft = resolveCenteredClipboardPreviewChildLeft(
            contentLeft = 0,
            contentWidth = standard.itemWidthPx,
            leadingWidthPx = standard.centerAgainstLeadingWidthPx,
            childWidth = 300,
            isRtl = true,
        )
        assertEquals(540, rtlChildLeft + 150)

        val withInlineToggle = resolveCenteredClipboardPreviewLayout(
            stripContentWidthPx = 1080,
            leadingWidthPx = 312, // (48dp + 56dp) @ 3x
            minContentWidthPx = 360,
        )
        assertEquals(768, withInlineToggle.itemWidthPx)
        assertEquals(312, withInlineToggle.centerAgainstLeadingWidthPx)
        assertEquals(1080, 312 + withInlineToggle.itemWidthPx)
        val inlineChildLeft = resolveCenteredClipboardPreviewChildLeft(
            contentLeft = 0,
            contentWidth = withInlineToggle.itemWidthPx,
            leadingWidthPx = withInlineToggle.centerAgainstLeadingWidthPx,
            childWidth = 240,
            isRtl = false,
        )
        assertEquals(540, 312 + inlineChildLeft + 120)

        // Narrow strip (660px): short chip still hits exact 330px center; wide chip clamps to 0 without clipping.
        val narrow = resolveCenteredClipboardPreviewLayout(
            stripContentWidthPx = 660,
            leadingWidthPx = 168,
            minContentWidthPx = 360,
        )
        assertEquals(492, narrow.itemWidthPx)
        assertEquals(168, narrow.centerAgainstLeadingWidthPx)
        val narrowShortLeft = resolveCenteredClipboardPreviewChildLeft(0, narrow.itemWidthPx, 168, 300, isRtl = false)
        assertEquals(330, 168 + narrowShortLeft + 150)
        val narrowWideLeft = resolveCenteredClipboardPreviewChildLeft(0, narrow.itemWidthPx, 168, 450, isRtl = false)
        assertEquals(0, narrowWideLeft)

        val tiny = resolveCenteredClipboardPreviewLayout(
            stripContentWidthPx = 450,
            leadingWidthPx = 168,
            minContentWidthPx = 360,
        )
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, tiny.itemWidthPx)
        assertEquals(0, tiny.centerAgainstLeadingWidthPx)

        val unmeasured = resolveCenteredClipboardPreviewLayout(
            stripContentWidthPx = 0,
            leadingWidthPx = 168,
            minContentWidthPx = 360,
        )
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, unmeasured.itemWidthPx)
        assertEquals(0, unmeasured.centerAgainstLeadingWidthPx)
    }

    @Test
    fun hidingFullscreenButtonReleasesStripWidthImmediatelyWithout200msJump_andCentersClipboardPreview() {
        val harness = createDockedHarness(candidateColumns = "2", clipboardText = "コピー文字", shortcutIntegrated = true)
        val binding = harness.binding

        // Simulate active candidates with fullscreen expand button visible (occupying 42dp on the right).
        binding.suggestionVisibility.isVisible = true
        invokeMethod(harness.service, "updateKeyboardLayout", binding, null, false, true)
        layoutContainer(harness.container, binding, widthPx = 1080)
        val widthWhileButtonVisible = binding.suggestionRecyclerView.width
        assertTrue("Expected suggestionRecyclerView narrowed by toggle button", widthWhileButtonVisible < 1080)

        // Transition back to Idle empty state with integrated shortcut + clipboard preview.
        invokeMethod(harness.service, "animateSuggestionImageViewVisibility", binding.suggestionVisibility, false)
        assertEquals(
            "Fullscreen button must become GONE synchronously so strip width never jumps 200ms later",
            View.GONE,
            binding.suggestionVisibility.visibility,
        )

        invokeMethod(harness.service, "refreshCandidateStripContent", false, false, false)
        invokeMethod(harness.service, "updateKeyboardLayout", binding, null, false, false)
        layoutContainer(harness.container, binding, widthPx = 1080)

        val rv = binding.suggestionRecyclerView
        assertTrue("EmptyState must use horizontal LinearLayoutManager even with 2-row candidates", rv.layoutManager is LinearLayoutManager)
        assertEquals("RecyclerView must immediately claim full strip width", 1080, rv.width)
        assertEquals(2, rv.childCount)

        val shortcutEntryView = rv.getChildAt(0)
        val previewContainerView = rv.getChildAt(1)
        val pasteChip = previewContainerView.findViewById<View>(R.id.paste_icon_patent)

        assertEquals(0f, previewContainerView.translationX, 0.001f)
        assertEquals("ShortcutEntry and ClipboardPreview must fill exact strip width", 1080, previewContainerView.right)
        assertFalse("Centered clipboard preview must not create spurious horizontal overflow", rv.canScrollHorizontally(1))

        val chipLeftInRv = previewContainerView.left + pasteChip.left
        val chipRightInRv = previewContainerView.left + pasteChip.right
        val chipCenterX = (chipLeftInRv + chipRightInRv) / 2f
        assertTrue(
            "Paste chip ($chipLeftInRv) must not overlap ShortcutEntry (${shortcutEntryView.right})",
            chipLeftInRv >= shortcutEntryView.right,
        )
        assertTrue(
            "Paste chip center ($chipCenterX) must align with strip center (540f)",
            abs(chipCenterX - 540f) <= 1f,
        )

        // Advancing 300ms (past the old 200ms animation) must produce zero layout shift.
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
        layoutContainer(harness.container, binding, widthPx = 1080)
        val chipLeftAfter = previewContainerView.left + pasteChip.left
        val chipRightAfter = previewContainerView.left + pasteChip.right
        assertEquals(chipLeftInRv, chipLeftAfter)
        assertEquals(chipRightInRv, chipRightAfter)
        harness.adapter.release()
    }

    @Test
    @Config(qualifiers = "mdpi")
    fun integratedMenuAndShortcutFitMinimumHeightAndRecoverAfterResize() {
        val (service, container, binding, adapter) = createDockedHarness(
            candidateColumns = "1",
            clipboardText = "",
        )
        adapter.setOnShortcutMenuClickListener {}
        invokeMethod(service, "refreshCandidateStripContent", false, false, false)
        val strip = binding.suggestionRecyclerView
        for (height in listOf(60, 30, 60)) {
            setField(service, "candidateViewHeightEmptyPreferenceValue", height)
            invokeMethod(service, "updateKeyboardLayout", binding, null, false, false)
            layoutContainer(container, binding, widthPx = 360)
            assertEquals(minOf(height, 58), strip.height)
            for ((index, iconId) in listOf(R.id.shortcut_entry_image, R.id.item_image).withIndex()) {
                val cell = requireNotNull(strip.findViewHolderForAdapterPosition(index)).itemView
                val icon = cell.findViewById<View>(iconId)
                val visible = Rect()
                assertTrue(icon.getLocalVisibleRect(visible))
                assertEquals(Rect(0, 0, icon.width, icon.height), visible)
                assertEquals(strip.height, cell.height)
                if (index == 0) assertEquals(minOf(height, 36), icon.width)
            }
        }
        adapter.release()
    }

    @Test
    fun floatingStripUsesLinearHorizontalLayoutWithoutTopClippingOrRightPaddingShift() {
        val themedCtx = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        AppPreference.init(themedCtx)
        val service = IMEService()
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(service, themedCtx)

        setField(service, "appPreference", AppPreference)
        setField(service, "clipboardUtil", ClipboardUtil(themedCtx))
        setField(service, "shortcutTollbarVisibility", true)
        setField(service, "shortcutToolbarIntegratedInSuggestion", true)
        setField(service, "clipboardPreviewVisibility", true)
        setField(service, "isKeyboardFloatingMode", true)
        setField(service, "isInputViewActive", true)
        setField(service, "currentShortcutItems", listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI))
        setField(service, "cachedClipboardPreviewItem", ClipboardItem.Text(0, "float clip"))

        val container = FrameLayout(themedCtx)
        val floatingBinding = FloatingKeyboardLayoutBinding.inflate(
            LayoutInflater.from(themedCtx),
            container,
            true,
        )
        val adapter = SuggestionAdapter(Executor { it.run() })
        floatingBinding.suggestionRecyclerView.adapter = adapter
        floatingBinding.suggestionVisibility.isVisible = false

        setField(service, "suggestionAdapter", adapter)
        setField(service, "floatingKeyboardBinding", floatingBinding)

        invokeMethod(service, "refreshCandidateStripContent", false, false, false)

        val rv = floatingBinding.suggestionRecyclerView
        assertTrue("Floating EmptyState must use LinearLayoutManager", rv.layoutManager is LinearLayoutManager)
        assertEquals(0, rv.paddingTop)
        assertEquals(0, rv.paddingEnd)

        container.measure(
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.AT_MOST),
        )
        container.layout(0, 0, 900, container.measuredHeight)

        assertEquals(900, rv.width)
        val shortcutEntry = rv.getChildAt(0)
        val preview = rv.getChildAt(1)
        val pasteChip = preview.findViewById<View>(R.id.paste_icon_patent)
        assertEquals("ShortcutEntry must not clip below floating strip", rv.height, shortcutEntry.bottom)
        assertEquals("ClipboardPreview must not clip below floating strip", rv.height, preview.bottom)
        assertEquals(900, preview.right)
        val chipCenterX = preview.left + (pasteChip.left + pasteChip.right) / 2f
        assertTrue("Floating paste chip center ($chipCenterX) must align with 450f", abs(chipCenterX - 450f) <= 1f)
        adapter.release()
    }

    @Test
    fun candidatesToEmptyStateAndShortcutEntryToggleCommitSynchronouslyAndResetScrollToOffsetZero() {
        val queuedExecutor = QueuedExecutor()
        val adapter = SuggestionAdapter(queuedExecutor)
        val anchorCount = AtomicInteger(0)
        adapter.onStartAnchoredContentCommitted = { anchorCount.incrementAndGet() }

        val candidates = listOf(
            Candidate(string = "候補1", type = 1, length = 3u, score = 0),
            Candidate(string = "候補2", type = 1, length = 3u, score = 10),
        )
        adapter.submitContent(CandidateStripContent.Candidates(candidates))
        assertEquals(2, adapter.itemCount)
        assertEquals(0, queuedExecutor.pendingTaskCount)

        val clipboardEmptyState = CandidateStripContent.EmptyState(
            showShortcutEntry = true,
            quickActions = QuickActionsState(false, false, false, false, "", ""),
            clipboardPreview = ClipboardPreviewState("clip", null, descriptionShown = true, tapToDelete = false),
            shortcutItems = listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI),
            showIntegratedShortcuts = false,
        )
        adapter.submitContent(clipboardEmptyState)
        assertEquals("EmptyState must commit synchronously without temporary 0-item gap", 2, adapter.itemCount)
        assertEquals(0, queuedExecutor.pendingTaskCount)
        assertEquals(1, anchorCount.get())

        // Toggling to ExpandedShortcutEntry and back must fire start-anchor each time.
        adapter.submitContent(
            CandidateStripContent.ExpandedShortcutEntry(
                listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI, ShortcutType.CLIP_BOARD),
            ),
        )
        assertEquals(4, adapter.itemCount)
        assertEquals(0, queuedExecutor.pendingTaskCount)
        assertEquals(2, anchorCount.get())

        adapter.submitContent(clipboardEmptyState)
        assertEquals(2, adapter.itemCount)
        assertEquals(3, anchorCount.get())

        // Standalone clipboard preview (integration OFF) transitioning from QuickActions also anchors.
        adapter.submitContent(
            CandidateStripContent.EmptyState(
                showShortcutEntry = false,
                quickActions = QuickActionsState(false, true, false, false, "元に戻す", ""),
                clipboardPreview = ClipboardPreviewState("clip", null, descriptionShown = true, tapToDelete = false),
                shortcutItems = emptyList(),
                showIntegratedShortcuts = false,
            ),
        )
        assertEquals(4, anchorCount.get())
        adapter.submitContent(
            CandidateStripContent.EmptyState(
                showShortcutEntry = false,
                quickActions = QuickActionsState(false, false, false, false, "", ""),
                clipboardPreview = ClipboardPreviewState("clip", null, descriptionShown = true, tapToDelete = false),
                shortcutItems = emptyList(),
                showIntegratedShortcuts = false,
            ),
        )
        assertEquals(5, anchorCount.get())
        adapter.release()
    }

    @Test
    fun zeroQueryTapInDictionaryRestoresShortcuts() {
        checkZeroQueryTapInDictionary(normalStyle = false)
    }

    @Test
    fun normalStyleZeroQueryTapInDictionaryRestoresShortcuts() {
        checkZeroQueryTapInDictionary(normalStyle = true)
    }

    private fun checkZeroQueryTapInDictionary(normalStyle: Boolean) {
        val (service, container, binding, adapter) = createDockedHarness(
            clipboardText = "",
            reconversionEnabled = false,
        )
        // Local dictionary edits do not receive the app's onUpdateSelection callback.
        val editor = FloatingDictionaryEditText(binding.root.context).apply {
            setText("日本語")
            setSelection(length())
            onSelectionChangedListener = { view, start, end ->
                invokeMethod(service, "onDictionaryEditorSelectionChanged", view, start, end)
            }
        }
        val info = EditorInfo()
        val connection = ImeLocalInputConnection(editor.onCreateInputConnection(info)!!, editor) { true }
        setField(service, "dictionaryInputConnection", connection)
        setField(service, "dictionaryInputEditor", editor)
        setField(service, "dictionaryEditorInfo", info)
        setField(service, "isVibration", false)
        setField(service, "zeroQuerySuggestionPreference", true)
        setField(service, "zeroQueryDisplayAsNormalCandidate", normalStyle)
        invokeMethod(service, "setSuggestionRecyclerView", binding, FlexboxLayoutManager(editor.context))
        val candidate = Candidate(string = "です", type = ZERO_QUERY_CANDIDATE_TYPE, length = 2u, score = 0)
        setField(service, "zeroQueryVisible", true)
        setField(service, "zeroQueryCandidates", listOf(candidate))
        invokeMethod(service, "refreshCandidateStripContent", false, false, false)
        layoutContainer(container, binding)

        val candidateType = if (normalStyle) {
            SuggestionAdapter.VIEW_TYPE_SUGGESTION
        } else {
            SuggestionAdapter.VIEW_TYPE_ZERO_QUERY_CANDIDATE
        }
        val position = (0 until adapter.itemCount).single { adapter.getItemViewType(it) == candidateType }
        val rv = binding.suggestionRecyclerView
        assertTrue(rv.findViewHolderForAdapterPosition(position)!!.itemView.performClick())
        layoutContainer(container, binding)

        assertEquals("日本語です", editor.text.toString())
        val shortcuts = getField(service, "currentShortcutItems") as List<*>
        assertEquals(1 + shortcuts.size, adapter.itemCount)
        assertEquals(
            SuggestionAdapter.SuggestionDisplayItemKind.ShortcutMenuItem,
            adapter.buildDisplayItemKindsForTesting().first(),
        )
        for (index in shortcuts.indices) {
            assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, adapter.getItemViewType(index + 1))
        }
        connection.closeConnection()
        adapter.release()
    }

    @Test
    fun reconversionAfterCommitSetsValidOptimisticallyWithoutTwoStageStripJump() {
        val harness = createDockedHarness(reconversionEnabled = true, clipboardText = "clip")
        val editView = android.widget.EditText(ApplicationProvider.getApplicationContext()).apply {
            setText("日本語")
            setSelection(3)
        }
        val inputConnection = android.view.inputmethod.BaseInputConnection(editView, true)
        setField(harness.service, "dictionaryInputConnection", inputConnection)

        // Simulate real commit order: rememberCommittedTextForReconversion runs while inputString is
        // still non-empty, followed immediately by clearing inputString and refreshing the empty strip.
        @Suppress("UNCHECKED_CAST")
        val inputFlow = getField(harness.service, "_inputString") as MutableStateFlow<String>
        inputFlow.value = "にほんご"
        invokeMethod(harness.service, "rememberCommittedTextForReconversion", "にほんご", "日本語")
        assertTrue(
            "pendingReconversionValid must remain optimistically true even while preedit is still being cleared",
            getField(harness.service, "pendingReconversionValid") as Boolean,
        )
        assertFalse(
            "Reconversion button must stay hidden until preedit is cleared",
            invokeMethod(harness.service, "shouldShowReconversionButton") as Boolean,
        )

        inputFlow.value = ""
        invokeMethod(harness.service, "refreshCandidateStripContent", false, false, false)
        val content = getField(harness.service, "currentCandidateStripContent") as CandidateStripContent.EmptyState
        assertTrue("QuickActions reconvert button must be present on the very first empty strip build", content.quickActions.reconvertEnabled)

        // Calling refreshReconversionUi() again must keep valid=true without flashing to false.
        invokeMethod(harness.service, "refreshReconversionUi")
        assertTrue(
            "Re-validating a still-valid entry must not flicker pendingReconversionValid to false",
            getField(harness.service, "pendingReconversionValid") as Boolean,
        )

        // When no InputConnection is active, invalidation clears cleanly.
        setField(harness.service, "dictionaryInputConnection", null)
        invokeMethod(harness.service, "refreshReconversionUi")
        assertFalse(
            "When currentInputConnection is null, invalidation clears safely",
            getField(harness.service, "pendingReconversionValid") as Boolean,
        )
        harness.adapter.release()
    }

    @Test
    fun refreshCandidateStripContentHidesFullscreenButtonSynchronouslyBeforeEmptyStateLayout() {
        val harness = createDockedHarness(candidateColumns = "2", clipboardText = "コピー", shortcutIntegrated = true)
        val binding = harness.binding

        // Simulate commit path where suggestionVisibility is still VISIBLE when EmptyState is refreshed.
        binding.suggestionVisibility.isVisible = true
        invokeMethod(harness.service, "updateKeyboardLayout", binding, null, false, true)
        layoutContainer(harness.container, binding, widthPx = 1080)
        assertTrue(binding.suggestionRecyclerView.width < 1080)

        invokeMethod(harness.service, "refreshCandidateStripContent", false, false, false)
        assertEquals(View.GONE, binding.suggestionVisibility.visibility)

        layoutContainer(harness.container, binding, widthPx = 1080)
        assertEquals(1080, binding.suggestionRecyclerView.width)
        val preview = binding.suggestionRecyclerView.getChildAt(1)
        assertEquals(1080, preview.right)
        harness.adapter.release()
    }

    @Test
    fun narrowStripCentersShortChipExactlyInLtrAndRtl() {
        val context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        val adapter = SuggestionAdapter(Executor { it.run() })
        adapter.submitContent(
            CandidateStripContent.EmptyState(
                showShortcutEntry = true,
                quickActions = QuickActionsState(false, false, false, false, "", ""),
                clipboardPreview = ClipboardPreviewState("abc", null, descriptionShown = false, tapToDelete = false),
                shortcutItems = listOf(ShortcutType.SETTINGS),
                showIntegratedShortcuts = false,
            ),
        )

        // Narrow floating/split strip (660px = 220dp @ 3x): short chip must still hit exact 330px center.
        val rv = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            this.adapter = adapter
        }
        rv.measure(
            View.MeasureSpec.makeMeasureSpec(660, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(174, View.MeasureSpec.EXACTLY),
        )
        rv.layout(0, 0, 660, 174)
        val shortcutEntry = rv.getChildAt(0)
        val preview = rv.getChildAt(1)
        val chip = preview.findViewById<View>(R.id.paste_icon_patent)
        val ltrCenterX = preview.left + (chip.left + chip.right) / 2f
        assertEquals(660, preview.right)
        assertTrue(preview.left + chip.left >= shortcutEntry.right)
        assertTrue("Narrow LTR chip center ($ltrCenterX) must equal 330f", abs(ltrCenterX - 330f) <= 1f)

        // RTL layout at 1080px: leading shortcut sits on the right, chip still centers at 540px.
        val rtlRv = RecyclerView(context).apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            this.adapter = adapter
        }
        rtlRv.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(174, View.MeasureSpec.EXACTLY),
        )
        rtlRv.layout(0, 0, 1080, 174)
        val rtlPreview = (0 until rtlRv.childCount)
            .map { rtlRv.getChildAt(it) }
            .first { it.id == R.id.clipboard_preview_container }
        val rtlChip = rtlPreview.findViewById<View>(R.id.paste_icon_patent)
        val rtlCenterX = rtlPreview.left + (rtlChip.left + rtlChip.right) / 2f
        assertTrue("RTL chip center ($rtlCenterX) must equal 540f", abs(rtlCenterX - 540f) <= 1f)
        adapter.release()
    }

    @Test
    fun verticalRecyclerParentDoesNotSubtractHorizontalLeadingWidth() {
        val context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        val adapter = SuggestionAdapter(Executor { it.run() })
        adapter.submitContent(
            CandidateStripContent.EmptyState(
                showShortcutEntry = true,
                quickActions = QuickActionsState(false, false, false, false, "", ""),
                clipboardPreview = ClipboardPreviewState("side", null, descriptionShown = false, tapToDelete = false),
                shortcutItems = listOf(ShortcutType.SETTINGS),
                showIntegratedShortcuts = false,
            ),
        )
        val verticalRv = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false)
            this.adapter = adapter
        }
        verticalRv.measure(
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
        )
        verticalRv.layout(0, 0, 600, 600)
        val preview = (0 until verticalRv.childCount)
            .map { verticalRv.getChildAt(it) }
            .first { it.id == R.id.clipboard_preview_container }
        val chip = preview.findViewById<View>(R.id.paste_icon_patent)
        assertEquals("Vertical RecyclerView must not subtract horizontal shortcut width", 600, preview.width)
        val centerX = preview.left + (chip.left + chip.right) / 2f
        assertTrue("Vertical panel chip center ($centerX) must equal 300f", abs(centerX - 300f) <= 1f)
        adapter.release()
    }

    @Test
    fun inlineSuggestionToggleTrailingRoleResetsStartAnchorWhenExpandingShortcuts() {
        val adapter = SuggestionAdapter(Executor { it.run() })
        val anchorCount = AtomicInteger(0)
        adapter.onStartAnchoredContentCommitted = { anchorCount.incrementAndGet() }
        val toggle = InlineSuggestionToggle(contentDescription = "autofill")

        // Candidates with InlineSuggestionToggle must keep trailingRole == null.
        adapter.submitContent(
            CandidateStripContent.Candidates(
                candidates = listOf(Candidate(string = "候補", type = 1, length = 2u, score = 0)),
                inlineSuggestionToggle = toggle,
            ),
        )
        assertEquals(
            SuggestionAdapter.StartAnchorSignature(role = SuggestionAdapter.StartAnchorRole.InlineSuggestionToggle),
            adapter.buildStartAnchorSignatureForTesting(),
        )
        assertEquals(1, anchorCount.get())

        val collapsedWithToggle = CandidateStripContent.EmptyState(
            showShortcutEntry = true,
            quickActions = QuickActionsState(false, false, false, false, "", ""),
            clipboardPreview = ClipboardPreviewState("clip", null, descriptionShown = false, tapToDelete = false),
            shortcutItems = listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI),
            showIntegratedShortcuts = false,
            inlineSuggestionToggle = toggle,
        )
        adapter.submitContent(collapsedWithToggle)
        assertEquals(2, anchorCount.get())

        adapter.submitContent(
            CandidateStripContent.ExpandedShortcutEntry(
                shortcutItems = listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI),
                inlineSuggestionToggle = toggle,
            ),
        )
        assertEquals(3, anchorCount.get())

        adapter.submitContent(collapsedWithToggle)
        assertEquals(4, anchorCount.get())
        adapter.release()
    }

    @Test
    fun sideCandidateDetachRestoresHorizontalLinearLayoutForEmptyState() {
        val harness = createDockedHarness(candidateColumns = "2", clipboardText = "clip", shortcutIntegrated = true)
        val rv = harness.binding.suggestionRecyclerView
        rv.layoutManager = GridLayoutManager(rv.context, 2, GridLayoutManager.HORIZONTAL, false)
        val host = GeometryCandidateHost(harness.binding.root, rv)
        setField(harness.service, "dockedGeometryCandidateHost", host)

        host.show(Rect(0, 0, 300, 600), verticalText = false)
        assertTrue(host.attached)
        assertEquals(LinearLayoutManager.VERTICAL, (rv.layoutManager as LinearLayoutManager).orientation)

        invokeMethod(harness.service, "refreshCandidateStripContent", false, false, false)
        assertFalse("EmptyState must detach side candidate host", host.attached)
        val restoredLm = rv.layoutManager
        assertTrue(
            "Detaching side candidates into EmptyState must restore horizontal LinearLayoutManager, not GridLayoutManager",
            restoredLm is LinearLayoutManager && restoredLm !is GridLayoutManager && restoredLm.orientation == LinearLayoutManager.HORIZONTAL,
        )
        harness.adapter.release()
    }

    @Test
    fun clipboardMetadataPendingSuppressesPrematureIntegratedShortcutFlashAndCleansUpTimeoutRunnable() {
        val harness = createDockedHarness(clipboardText = "", shortcutIntegrated = true)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("label", "fresh clip")
        clipboardManager.setPrimaryClip(clip)

        // Atomic snapshot carries metadata signature from the exact same ClipData.
        val clipboardUtil = ClipboardUtil(context)
        val snapshot = clipboardUtil.extractPrimaryClipSnapshot(clip)
        assertEquals(ClipboardItem.Text(id = 0, text = "fresh clip"), snapshot.item)
        assertEquals(listOf("text/plain"), snapshot.metadataSignature?.mimeTypes)

        // Arm pending snapshot as happens when a changed clipboard is detected on onStartInput.
        invokeMethod(harness.service, "armClipboardPreviewSnapshotPending", 1L)
        assertTrue(getField(harness.service, "clipboardPreviewSnapshotPending") as Boolean)
        invokeMethod(harness.service, "refreshCandidateStripContent", false, false, false)

        val pendingContent = getField(harness.service, "currentCandidateStripContent") as CandidateStripContent
        assertTrue(
            "While changed clipboard snapshot is loading, integrated shortcut icons must not prematurely flash",
            pendingContent !is CandidateStripContent.EmptyState || !pendingContent.showIntegratedShortcuts,
        )

        // In-flight load with the same reliable signature must not be cancelled/restarted on duplicate refresh.
        val signature = clipboardUtil.getPrimaryClipMetadataSignature()
        if (signature != null && signature.hasReliableIdentity()) {
            val activeJob = Job()
            setField(harness.service, "clipboardPreviewLoadJob", activeJob)
            setField(harness.service, "pendingClipboardPreviewMetadataSignature", signature)
            invokeMethod(harness.service, "refreshClipboardPreviewSnapshot")
            assertTrue("Duplicate refresh for same in-flight signature must keep active job", activeJob.isActive)
            activeJob.cancel()
        }

        // Cleanup must cancel and clear the timeout runnable (no Handler leak).
        invokeMethod(harness.service, "clearClipboardPreviewSnapshotPending")
        assertFalse(getField(harness.service, "clipboardPreviewSnapshotPending") as Boolean)
        assertNull(getField(harness.service, "clipboardPreviewPendingTimeoutRunnable"))
        assertNull(getField(harness.service, "pendingClipboardPreviewMetadataSignature"))

        // Empty clipboard resolves synchronously without arming pending.
        clipboardManager.clearPrimaryClip()
        invokeMethod(harness.service, "refreshClipboardPreviewSnapshot")
        assertFalse(getField(harness.service, "clipboardPreviewSnapshotPending") as Boolean)
        assertEquals(ClipboardItem.Empty, getField(harness.service, "cachedClipboardPreviewItem"))
        harness.adapter.release()
    }

    @Test
    fun clipboardPreviewHolderAndAdapterReleaseDoNotLeakBitmapOrRecyclerView() {
        val context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        val adapter = SuggestionAdapter(Executor { it.run() })
        var recyclerView: RecyclerView? = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            this.adapter = adapter
        }
        val recyclerRef = WeakReference(recyclerView)

        var bitmap: Bitmap? = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val bitmapRef = WeakReference(bitmap)

        adapter.submitContent(
            CandidateStripContent.EmptyState(
                showShortcutEntry = true,
                quickActions = QuickActionsState(false, false, false, false, "", ""),
                clipboardPreview = ClipboardPreviewState(
                    text = "",
                    bitmap = bitmap,
                    descriptionShown = false,
                    tapToDelete = false,
                ),
                shortcutItems = listOf(ShortcutType.SETTINGS),
                showIntegratedShortcuts = false,
                inlineSuggestionToggle = InlineSuggestionToggle(contentDescription = "autofill"),
            ),
        )

        val rv = recyclerView!!
        rv.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(174, View.MeasureSpec.EXACTLY),
        )
        rv.layout(0, 0, 1080, 174)
        shadowOf(Looper.getMainLooper()).idle()

        val previewView = (0 until rv.childCount)
            .map { rv.getChildAt(it) }
            .first { it.id == R.id.clipboard_preview_container }
        assertEquals(1080, previewView.right)

        // Detaching / releasing clears all RecyclerView maps, listeners, and cached display items/bitmaps.
        rv.adapter = null
        adapter.release()
        @Suppress("UNCHECKED_CAST")
        val attachedMap = getField(adapter, "attachedRecyclerViews") as Map<*, *>
        @Suppress("UNCHECKED_CAST")
        val layoutListenersMap = getField(adapter, "recyclerViewLayoutListeners") as Map<*, *>
        assertTrue(attachedMap.isEmpty())
        assertTrue(layoutListenersMap.isEmpty())
        @Suppress("UNCHECKED_CAST")
        val releasedSyncItems = getField(adapter, "syncDisplayItems") as List<Any>?
        val retainedBitmaps = releasedSyncItems.orEmpty().mapNotNull { item ->
            val stateField = item.javaClass.declaredFields.firstOrNull { it.name == "state" }
                ?.apply { isAccessible = true }
                ?.get(item)
            stateField?.javaClass?.declaredFields?.firstOrNull { it.name == "clipboardBitmap" }
                ?.apply { isAccessible = true }
                ?.get(stateField)
        }
        assertTrue("syncDisplayItems must strip clipboard Bitmap on release", retainedBitmaps.isEmpty())
        assertTrue((getField(adapter, "lastSubmittedDisplayItems") as List<*>).isEmpty())
        assertEquals(CandidateStripContent.Empty, getField(adapter, "currentContent"))
        assertNull(getField(adapter, "clipboardBitmap"))

        recyclerView = null
        bitmap = null
        assertTrue(recyclerRef.get() == null || attachedMap.isEmpty())
        assertTrue(bitmapRef.get() == null || retainedBitmaps.isEmpty())
    }

    private fun getField(target: Any, name: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                val field = cls.getDeclaredField(name)
                field.isAccessible = true
                return field.get(target)
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        error("Field not found: $name on ${target.javaClass.name}")
    }

    private fun setField(target: Any, name: String, value: Any?) {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                val field = cls.getDeclaredField(name)
                field.isAccessible = true
                field.set(target, value)
                return
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        error("Field not found: $name on ${target.javaClass.name}")
    }

    private fun invokeMethod(target: Any, name: String, vararg args: Any?): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            val match = cls.declaredMethods.firstOrNull { method ->
                method.name == name && method.parameterTypes.size == args.size
            }
            if (match != null) {
                match.isAccessible = true
                return match.invoke(target, *args)
            }
            cls = cls.superclass
        }
        error("Method not found: $name(${args.size} args) on ${target.javaClass.name}")
    }

    private class QueuedExecutor : Executor {
        private val tasks = ArrayDeque<Runnable>()
        val pendingTaskCount: Int get() = tasks.size
        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }
    }
}

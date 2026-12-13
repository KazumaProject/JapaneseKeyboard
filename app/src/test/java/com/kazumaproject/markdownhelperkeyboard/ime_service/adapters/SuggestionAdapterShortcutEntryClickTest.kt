package com.kazumaproject.markdownhelperkeyboard.ime_service.adapters

import android.content.Context
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.ClipboardPreviewState
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.InlineSuggestionToggle
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.QuickActionsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SuggestionAdapterShortcutEntryClickTest {

    @Test fun floatingIncognitoStatusHasNoCandidateBackground() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val adapter = SuggestionAdapter()
        adapter.setIncognitoIcon(android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE))
        adapter.submitContent(CandidateStripContent.EmptyState(
            showShortcutEntry = false,
            quickActions = QuickActionsState(true, false, false, false, "", ""),
            clipboardPreview = null,
            shortcutItems = emptyList(),
            showIntegratedShortcuts = false,
        ))
        drainMainUntilItemCount(adapter, 1)
        adapter.setFloatingPanelWidth(144)
        val parent = FrameLayout(context)
        val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
        adapter.onBindViewHolder(holder, 0)
        val icon = holder.itemView.findViewById<View>(com.kazumaproject.markdownhelperkeyboard.R.id.incognito_icon)
        assertEquals(View.VISIBLE, icon.visibility)
        org.junit.Assert.assertNull(holder.itemView.background)
        adapter.release()
    }

    @Test fun floatingShortcutIconsHaveOnlyAPressMaskAndKeepTheirClickActions() {
        val adapter = SuggestionAdapter()
        val shortcut = com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType.SETTINGS
        adapter.submitContent(CandidateStripContent.ExpandedShortcutEntry(listOf(shortcut)))
        drainMainUntilItemCount(adapter, 2)
        adapter.setFloatingPanelWidth(144)
        val parent = FrameLayout(ApplicationProvider.getApplicationContext<Context>())
        var entryClicked = false
        adapter.setOnShortcutEntryClickListener { entryClicked = true }
        for (index in 0..1) {
            val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(index))
            adapter.onBindViewHolder(holder, index)
            val ripple = holder.itemView.background as android.graphics.drawable.RippleDrawable
            assertEquals(1, ripple.numberOfLayers)
            org.junit.Assert.assertNotNull(ripple.findDrawableByLayerId(android.R.id.mask))
            holder.itemView.performClick()
        }
        assertTrue(entryClicked)
        // Shortcut click dispatch requires a bound RecyclerView position and is covered by its existing tests.
        adapter.release()
    }

    @Test
    fun shortcutEntryClickNotifiesListener() {
        val adapter = SuggestionAdapter()
        adapter.submitContent(
            CandidateStripContent.EmptyState(
                showShortcutEntry = true,
                quickActions = QuickActionsState(
                    incognitoVisible = false,
                    undoEnabled = false,
                    redoEnabled = false,
                    reconvertEnabled = false,
                    undoText = "",
                    redoText = "",
                ),
                clipboardPreview = ClipboardPreviewState(
                    text = "clip",
                    bitmap = null,
                    descriptionShown = true,
                    tapToDelete = false,
                ),
                shortcutItems = emptyList(),
                showIntegratedShortcuts = false,
            )
        )
        drainMainUntilItemCount(adapter, expectedItemCount = 2)

        var clicked = false
        adapter.setOnShortcutEntryClickListener {
            clicked = true
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val parent = FrameLayout(context)
        val holder = adapter.onCreateViewHolder(
            parent,
            SuggestionAdapter.VIEW_TYPE_SHORTCUT_ENTRY
        )
        adapter.onBindViewHolder(holder, 0)

        holder.itemView.performClick()

        assertTrue(clicked)
        adapter.release()
    }

    @Test
    fun zeroQueryCandidateClickNotifiesDedicatedListenerOnly() {
        val adapter = SuggestionAdapter()
        val zeroQueryCandidate = candidate("おめでとうございます")
        adapter.submitContent(
            CandidateStripContent.ZeroQuerySuggestions(
                candidates = listOf(zeroQueryCandidate)
            )
        )
        drainMainUntilItemCount(adapter, expectedItemCount = 2)

        var normalCandidateClicked = false
        var zeroQueryClicked: Candidate? = null
        adapter.setOnItemClickListener { _, _ ->
            normalCandidateClicked = true
        }
        adapter.setOnZeroQueryCandidateClickListener { candidate ->
            zeroQueryClicked = candidate
        }

        assertEquals(
            SuggestionAdapter.VIEW_TYPE_ZERO_QUERY_CANDIDATE,
            adapter.getItemViewType(1)
        )

        val holder = createSuggestionHolder(
            adapter,
            SuggestionAdapter.VIEW_TYPE_ZERO_QUERY_CANDIDATE
        )
        adapter.onBindViewHolder(holder, 1)

        holder.itemView.performClick()

        assertEquals(zeroQueryCandidate, zeroQueryClicked)
        assertFalse(normalCandidateClicked)
        adapter.release()
    }

    @Test
    fun zeroQueryItemsUseFixedCenteredLayout() {
        val adapter = SuggestionAdapter()
        adapter.submitContent(
            CandidateStripContent.ZeroQuerySuggestions(
                candidates = listOf(candidate("おめでとうございます"))
            )
        )
        drainMainUntilItemCount(adapter, expectedItemCount = 2)

        val closeHolder = createSuggestionHolder(
            adapter,
            SuggestionAdapter.VIEW_TYPE_ZERO_QUERY_CLOSE
        )
        val candidateHolder = createSuggestionHolder(
            adapter,
            SuggestionAdapter.VIEW_TYPE_ZERO_QUERY_CANDIDATE
        )

        assertFixedCenteredZeroQueryItem(closeHolder.itemView as LinearLayout)
        assertFixedCenteredZeroQueryItem(candidateHolder.itemView as LinearLayout)
        adapter.release()
    }

    @Test
    fun zeroQueryCloseClickNotifiesDedicatedListenerOnly() {
        val adapter = SuggestionAdapter()
        adapter.submitContent(
            CandidateStripContent.ZeroQuerySuggestions(
                candidates = listOf(candidate("おめでとうございます"))
            )
        )
        drainMainUntilItemCount(adapter, expectedItemCount = 2)

        var normalCandidateClicked = false
        var closeClicked = false
        adapter.setOnItemClickListener { _, _ ->
            normalCandidateClicked = true
        }
        adapter.setOnZeroQueryCloseClickListener {
            closeClicked = true
        }

        assertEquals(
            SuggestionAdapter.VIEW_TYPE_ZERO_QUERY_CLOSE,
            adapter.getItemViewType(0)
        )

        val holder = createSuggestionHolder(adapter, SuggestionAdapter.VIEW_TYPE_ZERO_QUERY_CLOSE)
        adapter.onBindViewHolder(holder, 0)

        holder.itemView.performClick()

        assertTrue(closeClicked)
        assertFalse(normalCandidateClicked)
        adapter.release()
    }

    @Test
    fun hiddenZeroQueryToggleClickNotifiesDedicatedListenerOnly() {
        val adapter = SuggestionAdapter()
        adapter.submitContent(
            CandidateStripContent.EmptyState(
                showShortcutEntry = false,
                quickActions = QuickActionsState(
                    incognitoVisible = false,
                    undoEnabled = false,
                    redoEnabled = false,
                    reconvertEnabled = false,
                    undoText = "",
                    redoText = "",
                ),
                clipboardPreview = null,
                shortcutItems = emptyList(),
                showIntegratedShortcuts = false,
                showZeroQueryToggle = true,
            )
        )
        drainMainUntilItemCount(adapter, expectedItemCount = 1)

        var normalCandidateClicked = false
        var closeClicked = false
        adapter.setOnItemClickListener { _, _ ->
            normalCandidateClicked = true
        }
        adapter.setOnZeroQueryCloseClickListener {
            closeClicked = true
        }

        assertEquals(
            SuggestionAdapter.VIEW_TYPE_ZERO_QUERY_CLOSE,
            adapter.getItemViewType(0)
        )

        val holder = createSuggestionHolder(adapter, SuggestionAdapter.VIEW_TYPE_ZERO_QUERY_CLOSE)
        adapter.onBindViewHolder(holder, 0)

        holder.itemView.performClick()

        assertTrue(closeClicked)
        assertFalse(normalCandidateClicked)
        adapter.release()
    }

    @Test
    fun inlineViewRebindingDetachesPreviousParentBeforeReuse() {
        val adapter = SuggestionAdapter()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val firstInlineView = View(context)
        val secondInlineView = View(context)
        val toggle = InlineSuggestionToggle(
            contentDescription = "通常候補を表示",
            badge = "⇄",
        )
        val content = CandidateStripContent.Candidates(
            candidates = listOf(candidate("通常候補")),
            inlineSuggestionToggle = toggle,
        )
        adapter.submitContent(
            content,
            InlineSuggestionStripState(
                views = listOf(firstInlineView, secondInlineView),
                showInlineSuggestions = true,
                toggle = toggle,
            ),
        )
        drainMainUntilItemCount(adapter, expectedItemCount = 3)

        val holder = adapter.onCreateViewHolder(
            FrameLayout(context),
            SuggestionAdapter.VIEW_TYPE_INLINE_SUGGESTION,
        ) as SuggestionAdapter.InlineSuggestionViewHolder
        adapter.onBindViewHolder(holder, 1)
        assertTrue(firstInlineView.parent === holder.container)

        adapter.onBindViewHolder(holder, 2)
        assertTrue(firstInlineView.parent == null)
        assertTrue(secondInlineView.parent === holder.container)

        adapter.onViewRecycled(holder)
        assertTrue(secondInlineView.parent == null)
        adapter.release()
    }

    @Test
    fun zeroQueryCandidateLongPressDoesNothing() {
        val adapter = SuggestionAdapter()
        adapter.submitContent(
            CandidateStripContent.ZeroQuerySuggestions(
                candidates = listOf(candidate("おめでとうございます"))
            )
        )
        drainMainUntilItemCount(adapter, expectedItemCount = 2)

        var normalCandidateLongClicked = false
        adapter.setOnItemLongClickListener { _, _ ->
            normalCandidateLongClicked = true
        }

        val holder = createSuggestionHolder(
            adapter,
            SuggestionAdapter.VIEW_TYPE_ZERO_QUERY_CANDIDATE
        )
        adapter.onBindViewHolder(holder, 1)

        assertTrue(holder.itemView.performLongClick())
        assertFalse(normalCandidateLongClicked)
        adapter.release()
    }

    @Test
    fun normalStyleZeroQueryUsesToggleViewTypeAndNormalSuggestionViewType() {
        val adapter = SuggestionAdapter(java.util.concurrent.Executor { it.run() })
        val zeroQueryCandidate = candidate("おめでとうございます")
        adapter.submitContent(
            CandidateStripContent.ZeroQuerySuggestions(
                candidates = listOf(zeroQueryCandidate),
                useNormalCandidateStyle = true,
            )
        )
        drainMainUntilItemCount(adapter, expectedItemCount = 2)

        var normalCandidateClicked = false
        var normalCandidateLongClicked = false
        var zeroQueryClicked: Candidate? = null
        var toggleClicked = false
        adapter.setOnItemClickListener { _, _ -> normalCandidateClicked = true }
        adapter.setOnItemLongClickListener { _, _ -> normalCandidateLongClicked = true }
        adapter.setOnZeroQueryCandidateClickListener { candidate -> zeroQueryClicked = candidate }
        adapter.setOnZeroQueryCloseClickListener { toggleClicked = true }

        assertEquals(SuggestionAdapter.VIEW_TYPE_ZERO_QUERY_TOGGLE, adapter.getItemViewType(0))
        assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, adapter.getItemViewType(1))

        val toggleHolder = createSuggestionHolder(adapter, SuggestionAdapter.VIEW_TYPE_ZERO_QUERY_TOGGLE)
        adapter.onBindViewHolder(toggleHolder, 0)
        toggleHolder.itemView.performClick()
        assertTrue(toggleClicked)
        assertFalse(normalCandidateClicked)

        val candidateHolder = createSuggestionHolder(adapter, SuggestionAdapter.VIEW_TYPE_SUGGESTION)
        adapter.onBindViewHolder(candidateHolder, 1)
        candidateHolder.itemView.performClick()
        assertEquals(zeroQueryCandidate, zeroQueryClicked)
        assertFalse(normalCandidateClicked)
        assertTrue(candidateHolder.itemView.performLongClick())
        assertFalse(normalCandidateLongClicked)

        // The old view may remain clickable for a frame while the new list is diffed.
        toggleClicked = false
        adapter.submitContent(CandidateStripContent.ZeroQuerySuggestions(
            candidates = listOf(zeroQueryCandidate),
            useNormalCandidateStyle = true,
            showToggle = false,
        ))
        toggleHolder.itemView.performClick()
        assertFalse(toggleClicked)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, adapter.itemCount)
        assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, adapter.getItemViewType(0))
        zeroQueryClicked = null
        adapter.onBindViewHolder(candidateHolder, 0)
        candidateHolder.itemView.performClick()
        assertEquals(zeroQueryCandidate, zeroQueryClicked)
        assertFalse(normalCandidateClicked)
        adapter.release()
    }

    @Test
    fun hiddenNormalZeroQueryToggleUsesNewToggleViewTypeAndInvokesCloseListener() {
        val adapter = SuggestionAdapter()
        adapter.submitContent(
            CandidateStripContent.EmptyState(
                showShortcutEntry = false,
                quickActions = QuickActionsState(
                    incognitoVisible = false,
                    undoEnabled = false,
                    redoEnabled = false,
                    reconvertEnabled = false,
                    undoText = "",
                    redoText = "",
                ),
                clipboardPreview = null,
                shortcutItems = emptyList(),
                showIntegratedShortcuts = false,
                showZeroQueryToggle = true,
                useNormalZeroQueryToggleIcon = true,
            )
        )
        drainMainUntilItemCount(adapter, expectedItemCount = 1)

        var toggleClicked = false
        adapter.setOnZeroQueryCloseClickListener { toggleClicked = true }

        assertEquals(SuggestionAdapter.VIEW_TYPE_ZERO_QUERY_TOGGLE, adapter.getItemViewType(0))
        val toggleHolder = createSuggestionHolder(adapter, SuggestionAdapter.VIEW_TYPE_ZERO_QUERY_TOGGLE)
        adapter.onBindViewHolder(toggleHolder, 0)
        toggleHolder.itemView.performClick()
        assertTrue(toggleClicked)
        adapter.release()
    }

    @Test
    fun zeroQueryToggleCentersInGridAndUsesIconColorInFloatingPanel() {
        val adapter = SuggestionAdapter()
        adapter.submitContent(
            CandidateStripContent.ZeroQuerySuggestions(
                candidates = listOf(candidate("おめでとうございます")),
                useNormalCandidateStyle = true,
            )
        )
        drainMainUntilItemCount(adapter, expectedItemCount = 2)

        val gridHolder = createSuggestionHolder(adapter, adapter.getItemViewType(0))
        gridHolder.itemView.layoutParams = androidx.recyclerview.widget.GridLayoutManager.LayoutParams(
            dp(48),
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        adapter.onBindViewHolder(gridHolder, 0)
        assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT, gridHolder.itemView.layoutParams.height)

        val colors = com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors(
            background = 1,
            candidate = 2,
            text = 3,
            pressed = 4,
            selection = 5,
            selectionText = 6,
            icon = 7,
        )
        adapter.setFloatingPanelColors(colors)
        adapter.setCandidateTextColor(colors.text)
        adapter.setShortcutIconColor(colors.icon)
        adapter.setFloatingPanelWidth(dp(248))
        val floatingHolder = createSuggestionHolder(adapter, adapter.getItemViewType(0))
        adapter.onBindViewHolder(floatingHolder, 0)
        val icon = floatingHolder.itemView.findViewById<android.widget.ImageView>(
            com.kazumaproject.markdownhelperkeyboard.R.id.suggestion_zero_query_toggle_icon
        )
        val divider = floatingHolder.itemView.findViewById<android.view.View>(
            com.kazumaproject.markdownhelperkeyboard.R.id.suggestion_zero_query_toggle_divider
        )
        assertEquals(colors.icon, icon.imageTintList?.defaultColor)
        assertEquals(android.view.View.GONE, divider.visibility)
        adapter.release()
    }

    @Test fun floatingCandidatesWrapWithoutChangingTheirActionsOrDockedStyle() {
        val adapter = SuggestionAdapter()
        val value = candidate("長い変換候補を省略せずに表示します")
        adapter.submitContent(CandidateStripContent.Candidates(listOf(value)))
        drainMainUntilItemCount(adapter, 1)
        val dockedType = adapter.getItemViewType(0)
        var clicked: Candidate? = null
        var longClicked: Candidate? = null
        adapter.setOnItemClickListener { candidate, _ -> clicked = candidate }
        adapter.setOnItemLongClickListener { candidate, _ -> longClicked = candidate }
        val colors = com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors(1, 2, 3, 4, 5, 6)
        adapter.setFloatingPanelColors(colors)
        adapter.setFloatingPanelWidth(dp(248))
        assertTrue(dockedType != adapter.getItemViewType(0))
        val holder = createSuggestionHolder(adapter, adapter.getItemViewType(0))
        adapter.onBindViewHolder(holder, 0)
        val text = holder.itemView.findViewById<android.widget.TextView>(com.kazumaproject.markdownhelperkeyboard.R.id.suggestion_item_text_view)
        assertEquals(value.string, text.text.toString())
        assertEquals(colors.selectionText, text.currentTextColor)
        assertEquals(Int.MAX_VALUE, text.maxLines)
        assertTrue(text.maxWidth < dp(248))
        holder.itemView.performClick()
        holder.itemView.performLongClick()
        assertEquals(value, clicked)
        assertEquals(value, longClicked)
        adapter.setFloatingPanelWidth(0)
        assertEquals(dockedType, adapter.getItemViewType(0))
        val restored = createSuggestionHolder(adapter, adapter.getItemViewType(0))
        adapter.onBindViewHolder(restored, 0)
        assertEquals(1, restored.itemView.findViewById<android.widget.TextView>(com.kazumaproject.markdownhelperkeyboard.R.id.suggestion_item_text_view).maxLines)
        adapter.release()
    }

    private fun createSuggestionHolder(
        adapter: SuggestionAdapter,
        viewType: Int = SuggestionAdapter.VIEW_TYPE_SUGGESTION
    ): androidx.recyclerview.widget.RecyclerView.ViewHolder {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val parent = FrameLayout(context)
        return adapter.onCreateViewHolder(
            parent,
            viewType
        )
    }

    private fun assertFixedCenteredZeroQueryItem(view: LinearLayout) {
        assertEquals(dp(58), view.layoutParams.height)
        assertTrue(view.gravity and Gravity.CENTER_VERTICAL == Gravity.CENTER_VERTICAL)
    }

    private fun dp(value: Int): Int {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return (value * context.resources.displayMetrics.density).toInt()
    }

    private fun candidate(text: String): Candidate =
        Candidate(
            string = text,
            type = 9.toByte(),
            length = text.length.toUByte(),
            score = 0,
            yomi = text
        )

    private fun drainMainUntilItemCount(adapter: SuggestionAdapter, expectedItemCount: Int) {
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            if (adapter.itemCount >= expectedItemCount) return
            Thread.sleep(10)
        }
    }
}

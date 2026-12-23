package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Rect
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.android.flexbox.FlexDirection
import com.kazumaproject.android.flexbox.FlexboxLayoutManager
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.InlineSuggestionStripState
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.QuickActionsState
import com.kazumaproject.markdownhelperkeyboard.ime_service.clipboard.ClipboardUtil
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.GeometryCandidateHost
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import com.kazumaproject.markdownhelperkeyboard.zeroquery.ZERO_QUERY_CANDIDATE_TYPE
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 35])
class ImeCandidateLeftClippingRegressionTest {

    private data class Harness(
        val context: Context,
        val service: IMEService,
        val container: FrameLayout,
        val binding: MainLayoutBinding,
        val adapter: SuggestionAdapter,
    )

    private fun createHarness(
        candidateColumns: String = "1",
    ): Harness {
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
        setField(service, "candidateColumnsLandscape", candidateColumns)
        setField(service, "candidateTabVisibility", false)
        setField(service, "shortcutTollbarVisibility", true)
        setField(service, "shortcutToolbarIntegratedInSuggestion", true)
        setField(service, "candidateFullscreenButtonVisibility", true)
        setField(service, "isKeyboardFloatingMode", false)
        setField(service, "isInputViewActive", true)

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
        binding.suggestionRecyclerView.layoutManager =
            LinearLayoutManager(themedCtx, LinearLayoutManager.HORIZONTAL, false)
        binding.suggestionRecyclerView.adapter = adapter

        setField(service, "suggestionAdapter", adapter)
        setField(service, "keyboardContainer", container)
        setField(service, "mainLayoutBinding", binding)

        @Suppress("UNCHECKED_CAST")
        (getField(service, "_tenKeyQWERTYMode") as MutableStateFlow<TenKeyQWERTYMode>).value =
            TenKeyQWERTYMode.Default

        return Harness(themedCtx, service, container, binding, adapter)
    }

    private fun layoutContainer(
        container: FrameLayout,
        binding: MainLayoutBinding,
        widthPx: Int,
        heightPx: Int = 960,
    ) {
        shadowOf(Looper.getMainLooper()).idle()
        val effectiveHeight = maxOf(heightPx, binding.root.layoutParams?.height ?: 0)
        container.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(effectiveHeight, View.MeasureSpec.EXACTLY),
        )
        container.layout(0, 0, widthPx, effectiveHeight)
    }

    @Test
    fun policy_preservesHorizontalSafeAreaAcrossCutoutNavbarAndNarrowContainers() {
        assertEquals(
            ImeWindowSafeInsets(0, 0, 0),
            ImeWindowSafeInsetsPolicy.normalizeInsets(
                supportsNavbarExtension = false,
                rawLeft = 120,
                rawRight = 144,
                rawBottom = 84,
            ),
        )

        val landscapeInsets = ImeWindowSafeInsetsPolicy.normalizeInsets(
            supportsNavbarExtension = true,
            rawLeft = 144, // Left 3-button nav bar or camera cutout on API 31
            rawRight = 96,
            rawBottom = 42,
        )
        val fullWidth = ImeWindowSafeInsetsPolicy.resolveHorizontalBounds(
            containerOuterWidthPx = 2400,
            insets = landscapeInsets,
            widthPercent = 100,
            userStartMarginPx = 0,
            userEndMarginPx = 0,
        )
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, fullWidth.finalKeyboardWidth)
        assertEquals(144, fullWidth.effectiveLeftMarginPx)
        assertEquals(96, fullWidth.effectiveRightMarginPx)
        assertEquals(2160, fullWidth.availableWidthPx)

        // Multi-window / split container narrower than displayMetrics, right-aligned 90% width + oversized end margin.
        val narrowRightAligned = ImeWindowSafeInsetsPolicy.resolveHorizontalBounds(
            containerOuterWidthPx = 900,
            insets = ImeWindowSafeInsets(left = 108, right = 0, bottom = 0),
            widthPercent = 90,
            userStartMarginPx = 0,
            userEndMarginPx = 200,
        )
        val simulatedRightGravityChildLeft =
            900 - narrowRightAligned.effectiveRightMarginPx - narrowRightAligned.desiredWidthPx
        assertTrue(
            "Right-aligned keyboard left edge ($simulatedRightGravityChildLeft) must stay >= left cutout (108)",
            simulatedRightGravityChildLeft >= 108,
        )

        // RTL swaps start/end user margins while keeping physical left/right system insets fixed.
        val rtlBounds = ImeWindowSafeInsetsPolicy.resolveHorizontalBounds(
            containerOuterWidthPx = 2000,
            insets = ImeWindowSafeInsets(left = 100, right = 50, bottom = 0),
            widthPercent = 80,
            userStartMarginPx = 30,
            userEndMarginPx = 70,
            layoutDirection = View.LAYOUT_DIRECTION_RTL,
        )
        assertEquals(100 + 70, rtlBounds.effectiveLeftMarginPx)
        assertEquals(50 + 30, rtlBounds.effectiveRightMarginPx)
    }

    @Test
    fun landscapeLeftCutoutAndNavbarInsets_keepFirstCandidateCompletelyVisibleAndSelectable() {
        val harness = createHarness(candidateColumns = "1")
        val clicked = mutableListOf<Pair<String, Int>>()
        harness.adapter.setOnItemClickListener { candidate, index ->
            clicked += candidate.string to index
        }

        // Simulate Android 31 landscape with left camera cutout / 3-button nav bar (144px) and right inset (72px).
        setField(harness.service, "systemLeftInset", 144)
        setField(harness.service, "systemRightInset", 72)
        setField(harness.service, "systemBottomInset", 36)

        val candidates = listOf(
            Candidate(string = "私", type = 1, length = 1u, score = 100),
            Candidate(string = "渡し", type = 1, length = 2u, score = 200),
            Candidate(string = "渡し船", type = 1, length = 3u, score = 300),
        )
        harness.adapter.submitContent(
            CandidateStripContent.Candidates(candidates = candidates),
            InlineSuggestionStripState(),
        )
        invokeMethod(harness.service, "setMainSuggestionColumn", harness.binding, null)
        invokeMethod(harness.service, "updateKeyboardLayout", harness.binding, null, false, false)
        layoutContainer(harness.container, harness.binding, widthPx = 2400, heightPx = 900)

        assertTrue(
            "IME root left (${harness.binding.root.left}) must clear left system/cutout inset (144px)",
            harness.binding.root.left >= 144,
        )
        assertTrue(
            "IME root right (${harness.binding.root.right}) must clear right system/cutout inset (2400 - 72 = 2328)",
            harness.binding.root.right <= 2400 - 72,
        )

        val firstView = harness.binding.suggestionRecyclerView.findViewHolderForAdapterPosition(0)?.itemView
        assertNotNull("Top candidate (position 0) view holder must be laid out and visible", firstView)
        val firstLeftInContainer =
            harness.binding.root.left +
                harness.binding.suggestionViewParent.left +
                harness.binding.suggestionRecyclerView.left +
                firstView!!.left
        assertTrue(
            "Top candidate left edge ($firstLeftInContainer) must never be clipped by left cutout/navbar (144px)",
            firstLeftInContainer >= 144,
        )

        firstView.performClick()
        assertEquals(listOf("私" to 0), clicked)
    }

    @Test
    fun narrowerContainerThanDisplayMetricsWithRightGravity_neverClipsFirstCandidateToNegativeX() {
        val harness = createHarness(candidateColumns = "1")
        setField(harness.service, "tenkeyWidthPreferenceValue", 92)
        setField(harness.service, "tenkeyEndMarginPreferenceValue", 24)
        setField(harness.service, "tenkeyPositionPreferenceValue", true) // Gravity.END (default)
        setField(harness.service, "systemLeftInset", 96)
        setField(harness.service, "systemRightInset", 0)

        // Initial layout in a narrow container (e.g. 820px split-screen window while displayMetrics is larger).
        layoutContainer(harness.container, harness.binding, widthPx = 820, heightPx = 900)
        invokeMethod(harness.service, "updateKeyboardLayout", harness.binding, null, false, false)
        harness.adapter.submitContent(
            CandidateStripContent.Candidates(
                candidates = listOf(
                    Candidate(string = "第一候補", type = 1, length = 4u, score = 50),
                    Candidate(string = "第二候補", type = 1, length = 4u, score = 100),
                )
            ),
            InlineSuggestionStripState(),
        )
        layoutContainer(harness.container, harness.binding, widthPx = 820, heightPx = 900)

        assertTrue(
            "Right-aligned keyboard root left (${harness.binding.root.left}) must remain >= left safe inset (96)",
            harness.binding.root.left >= 96,
        )
        val firstView = harness.binding.suggestionRecyclerView.findViewHolderForAdapterPosition(0)?.itemView
        assertNotNull(firstView)
        val firstLeftInContainer =
            harness.binding.root.left +
                harness.binding.suggestionViewParent.left +
                harness.binding.suggestionRecyclerView.left +
                firstView!!.left
        assertTrue(
            "First candidate left ($firstLeftInContainer) must stay inside safe visible container",
            firstLeftInContainer >= 96,
        )
    }

    @Test
    fun scrolledShortcutStrip_resetsToStartWhenTransitioningToZeroQueryCandidates() {
        val harness = createHarness(candidateColumns = "1")
        val recycler = harness.binding.suggestionRecyclerView

        val shortcuts = ShortcutType.entries.take(12)
        harness.adapter.submitContent(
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
                showIntegratedShortcuts = true,
                shortcutItems = shortcuts,
            ),
            InlineSuggestionStripState(),
        )
        layoutContainer(harness.container, harness.binding, widthPx = 480, heightPx = 900)
        recycler.scrollBy(320, 0)
        layoutContainer(harness.container, harness.binding, widthPx = 480, heightPx = 900)
        assertTrue("Precondition: strip should be scrolled right", recycler.computeHorizontalScrollOffset() > 0)

        // Transition to normal-style ZeroQuerySuggestions: must anchor position 0 back to left start!
        val zeroQueryCandidates = (1..8).map { idx ->
            Candidate(
                string = "後続候補$idx",
                type = ZERO_QUERY_CANDIDATE_TYPE,
                length = 5u,
                score = idx,
            )
        }
        harness.adapter.submitContent(
            CandidateStripContent.ZeroQuerySuggestions(
                candidates = zeroQueryCandidates,
                useNormalCandidateStyle = true,
                showToggle = false,
            ),
            InlineSuggestionStripState(),
        )
        layoutContainer(harness.container, harness.binding, widthPx = 480, heightPx = 900)

        val firstView = recycler.findViewHolderForAdapterPosition(0)?.itemView
        assertNotNull("First zero-query candidate must be visible at position 0", firstView)
        assertEquals(recycler.paddingLeft, firstView!!.left)

        // Round 3 check: Floating keyboard mode's suggestion strip must also snap back to position 0
        // when updateMainCandidateStripAfterListUpdated() fires after an async differ commit.
        val floatingBinding = com.kazumaproject.markdownhelperkeyboard.databinding
            .FloatingKeyboardLayoutBinding.inflate(LayoutInflater.from(harness.context))
        // Run the diff before layoutFloating drains the main looper and measures the strip.
        val floatingAdapter = SuggestionAdapter(Executor { it.run() }).apply {
            submitContent(
                CandidateStripContent.ZeroQuerySuggestions(
                    candidates = (1..16).map { idx ->
                        Candidate(
                            string = "フローティング後続候補$idx",
                            type = ZERO_QUERY_CANDIDATE_TYPE,
                            length = 10u,
                            score = idx,
                        )
                    },
                    useNormalCandidateStyle = true,
                    showToggle = false,
                ),
                InlineSuggestionStripState(),
            )
        }
        floatingBinding.suggestionRecyclerView.layoutManager =
            LinearLayoutManager(harness.context, LinearLayoutManager.HORIZONTAL, false)
        floatingBinding.suggestionRecyclerView.adapter = floatingAdapter
        val floatingContainer = FrameLayout(harness.context).apply {
            addView(floatingBinding.root, FrameLayout.LayoutParams(260, 600))
        }
        fun layoutFloating() {
            shadowOf(Looper.getMainLooper()).idle()
            floatingContainer.measure(
                View.MeasureSpec.makeMeasureSpec(260, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            )
            floatingContainer.layout(0, 0, 260, 600)
        }
        layoutFloating()
        floatingBinding.suggestionRecyclerView.scrollBy(220, 0)
        layoutFloating()
        assertTrue(floatingBinding.suggestionRecyclerView.computeHorizontalScrollOffset() > 0)

        setField(harness.service, "isKeyboardFloatingMode", true)
        setField(harness.service, "floatingKeyboardBinding", floatingBinding)
        invokeMethod(harness.service, "updateMainCandidateStripAfterListUpdated")
        layoutFloating()
        val firstFloatingItem = floatingBinding.suggestionRecyclerView.findViewHolderForAdapterPosition(0)?.itemView
        assertNotNull(firstFloatingItem)
        assertEquals(floatingBinding.suggestionRecyclerView.paddingLeft, firstFloatingItem!!.left)
        setField(harness.service, "floatingKeyboardBinding", null)
        setField(harness.service, "isKeyboardFloatingMode", false)
    }

    @Test
    fun floatingCandidates_afterScrollingKaAndTypingBa_showFirstKabaCandidateAtStart() {
        val harness = createHarness()
        val floating = FloatingKeyboardLayoutBinding.inflate(LayoutInflater.from(harness.context))
        val width = 96
        val height = 600
        val container = FrameLayout(harness.context).apply {
            addView(floating.root, FrameLayout.LayoutParams(width, height))
        }
        setField(harness.service, "isKeyboardFloatingMode", true)
        setField(harness.service, "floatingKeyboardBinding", floating)
        invokeMethod(harness.service, "configureFloatingSuggestionViews", floating)
        invokeMethod(harness.service, "bindSuggestionAdaptersForFloatingMode", harness.binding, true)
        val strip = floating.suggestionRecyclerView

        fun layoutFloating() {
            shadowOf(Looper.getMainLooper()).idle()
            container.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            container.layout(0, 0, width, height)
        }

        fun submit(input: String, vararg labels: String) {
            val content = CandidateStripContent.Candidates(
                candidates = labels.map { label ->
                    Candidate(string = label, type = 1, length = input.length.toUByte(), score = 100)
                },
            )
            setField(harness.service, "currentCandidateStripContent", content)
            invokeMethod(harness.service, "setFloatingSuggestionColumn", false)
            harness.adapter.submitContent(content, InlineSuggestionStripState())
            layoutFloating()
        }

        // Keep the list length unchanged so RecyclerView processes a range update on the scrolled strip.
        submit("か", "か", "化", "が", "家", "カ", "ｶ", "🉑", "🦟")
        val manager = strip.layoutManager as FlexboxLayoutManager
        assertEquals(FlexDirection.COLUMN, manager.flexDirection)
        assertEquals(strip.paddingLeft, strip.findViewHolderForAdapterPosition(0)!!.itemView.left)
        strip.scrollBy(strip.width, 0)
        layoutFloating()
        assertTrue("Precondition: first candidate must be off screen", manager.findFirstVisibleItemPosition() > 0)

        submit("かば", "カバ", "かば", "樺", "蒲", "🦛", "ｶﾊﾞ", "加波", "河馬")
        assertEquals("Updated candidates must start at the first item", 0, manager.findFirstVisibleItemPosition())
        val first = strip.findViewHolderForAdapterPosition(0)?.itemView
        assertNotNull(first)
        assertEquals(strip.paddingLeft, first!!.left)
    }

    @Test
    fun roundedOutlinePadding_syncsWithGeometryCandidateHostAndTeardownReleasesListeners() {
        val harness = createHarness(candidateColumns = "1")
        val recycler = harness.binding.suggestionRecyclerView
        val expectedRoundedPadding = harness.context.dpToPx(6)

        setField(harness.service, "isKeyboardRounded", true)
        harness.binding.root.clipToOutline = true
        invokeMethod(harness.service, "updateKeyboardLayout", harness.binding, null, false, false)
        layoutContainer(harness.container, harness.binding, widthPx = 1080, heightPx = 900)
        assertEquals(expectedRoundedPadding, recycler.paddingLeft)
        assertEquals(expectedRoundedPadding, recycler.paddingRight)
        assertEquals(expectedRoundedPadding, harness.binding.shortcutToolbarRecyclerview.paddingLeft)
        assertEquals(expectedRoundedPadding, harness.binding.shortcutToolbarRecyclerview.paddingRight)

        // Turning off rounded outline resets independent shortcut toolbar and candidate strip horizontal padding.
        harness.binding.root.clipToOutline = false
        invokeMethod(harness.service, "syncRoundedOutlineCandidateStripHorizontalPadding", harness.binding)
        assertEquals(0, recycler.paddingLeft)
        assertEquals(0, harness.binding.shortcutToolbarRecyclerview.paddingLeft)
        harness.binding.root.clipToOutline = true
        invokeMethod(harness.service, "syncRoundedOutlineCandidateStripHorizontalPadding", harness.binding)

        // Attaching GeometryCandidateHost clears top-bar rounded padding; detaching restores it.
        val host = GeometryCandidateHost(harness.binding.root, recycler) {
            invokeMethod(harness.service, "syncRoundedOutlineCandidateStripHorizontalPadding", harness.binding)
        }
        setField(harness.service, "dockedGeometryCandidateHost", host)
        harness.adapter.setBaseHorizontalPadding(recycler, 0)
        host.show(Rect(0, 120, 240, 600), verticalText = false)
        assertEquals(0, recycler.paddingLeft)
        host.detach()
        assertEquals(expectedRoundedPadding, recycler.paddingLeft)

        val weakRoot = createRegisterAndTeardownTransientRoot(harness.service, harness.context)
        repeat(3) {
            Runtime.getRuntime().gc()
            System.runFinalization()
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertNull("Detached MainLayoutBinding root must be garbage-collectable after teardown", weakRoot.get())
    }

    private fun createRegisterAndTeardownTransientRoot(
        service: IMEService,
        context: Context,
    ): WeakReference<View> {
        val transientContainer = FrameLayout(context)
        val listener = getField(service, "keyboardContainerLayoutListener") as View.OnLayoutChangeListener
        transientContainer.addOnLayoutChangeListener(listener)
        setField(service, "keyboardContainer", transientContainer)

        val transientBinding = MainLayoutBinding.inflate(LayoutInflater.from(context), transientContainer, true)
        ViewCompat.setOnApplyWindowInsetsListener(transientBinding.root) { _, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            assertTrue(insets.left >= 0)
            windowInsets
        }
        val testInsets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(80, 0, 0, 0))
            .build()
        ViewCompat.dispatchApplyWindowInsets(transientBinding.root, testInsets)

        invokeMethod(service, "teardownKeyboardViews", transientBinding, null)
        transientContainer.removeAllViews()
        setField(service, "keyboardContainer", null)
        return WeakReference(transientBinding.root)
    }

    private fun getField(target: Any, name: String): Any? {
        var current: Class<*>? = target.javaClass
        while (current != null) {
            try {
                return current.getDeclaredField(name).apply { isAccessible = true }.get(target)
            } catch (_: NoSuchFieldException) {
                current = current.superclass
            }
        }
        error("Field not found: $name")
    }

    private fun setField(target: Any, name: String, value: Any?) {
        var current: Class<*>? = target.javaClass
        while (current != null) {
            try {
                current.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
                return
            } catch (_: NoSuchFieldException) {
                current = current.superclass
            }
        }
        error("Field not found: $name")
    }

    private fun invokeMethod(target: Any, name: String, vararg args: Any?): Any? {
        val methods = generateSequence<Class<*>>(target.javaClass) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .filter { it.name == name && it.parameterTypes.size == args.size }
            .toList()
        val method = methods.firstOrNull() ?: error("Method not found: $name/${args.size}")
        method.isAccessible = true
        return method.invoke(target, *args)
    }
}

package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.android.flexbox.FlexDirection
import com.kazumaproject.android.flexbox.FlexboxLayoutManager
import com.kazumaproject.android.flexbox.JustifyContent
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.keyboard_pet.PetSettings
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshCoordinator
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.floating_cursor.CursorComposingExpectation
import com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.SystemVoiceInputPhase
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.SystemVoiceUiState
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.VoiceInputUiStyle
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import com.kazumaproject.markdownhelperkeyboard.ime_service.models.SymbolKeyboardState
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Regression tests ensuring expanding candidates to fullscreen (`_suggestionViewStatus = false`)
 * keeps the top candidate strip (`suggestionRecyclerView`), the expanded candidate grid
 * (`candidatesRowView`), and the toggle button (`suggestionVisibility`) visible and populated
 * across docked, floating, candidate-tab, voice-bar, symbol-keyboard, and zero-query states.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FullscreenCandidateStripRegressionTest {

    private data class Harness(
        val service: IMEService,
        val container: FrameLayout,
        val binding: MainLayoutBinding,
        val floatingBinding: FloatingKeyboardLayoutBinding?,
        val stripAdapter: SuggestionAdapter,
        val fullAdapter: SuggestionAdapter,
    )

    private fun createHarness(
        candidateTabVisible: Boolean = false,
        shortcutToolbarVisible: Boolean = true,
        shortcutToolbarIntegrated: Boolean = true,
        floatingMode: Boolean = false,
        zeroQueryNormalCandidate: Boolean = false,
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
        setField(service, "candidateTabVisibility", candidateTabVisible)
        setField(service, "shortcutTollbarVisibility", shortcutToolbarVisible)
        setField(service, "shortcutToolbarIntegratedInSuggestion", shortcutToolbarIntegrated)
        setField(service, "candidateFullscreenButtonVisibility", true)
        setField(service, "isKeyboardFloatingMode", floatingMode)
        setField(service, "zeroQuerySuggestionPreference", zeroQueryNormalCandidate)
        setField(service, "zeroQueryDisplayAsNormalCandidate", zeroQueryNormalCandidate)
        setField(
            service,
            "currentShortcutItems",
            listOf(ShortcutType.VOICE_INPUT, ShortcutType.SETTINGS),
        )
        setField(service, "isInputViewActive", true)

        val container = FrameLayout(themedCtx)
        val binding = MainLayoutBinding.inflate(LayoutInflater.from(themedCtx), container, true)
        binding.candidateTabLayout.addTab(binding.candidateTabLayout.newTab().setText("予測"))
        binding.candidateTabLayout.addTab(binding.candidateTabLayout.newTab().setText("変換"))
        binding.keyboardViewStub.inflate().isVisible = true
        binding.candidatesRowView.layoutManager = FlexboxLayoutManager(themedCtx).apply {
            flexDirection = FlexDirection.ROW
            justifyContent = JustifyContent.FLEX_START
        }

        val stripAdapter = SuggestionAdapter(Executor { it.run() })
        val fullAdapter = SuggestionAdapter(Executor { it.run() })

        val floatingBinding = if (floatingMode) {
            val floatingContainer = FrameLayout(themedCtx)
            FloatingKeyboardLayoutBinding.inflate(
                LayoutInflater.from(themedCtx),
                floatingContainer,
                true,
            ).also { fb ->
                fb.suggestionRecyclerView.layoutManager = FlexboxLayoutManager(themedCtx).apply {
                    flexDirection = FlexDirection.COLUMN
                }
                fb.candidatesRowView.layoutManager = FlexboxLayoutManager(themedCtx).apply {
                    flexDirection = FlexDirection.ROW
                    justifyContent = JustifyContent.FLEX_START
                }
                fb.suggestionRecyclerView.adapter = stripAdapter
                fb.candidatesRowView.adapter = fullAdapter
                fb.suggestionVisibility.isVisible = true
            }
        } else {
            binding.suggestionRecyclerView.adapter = stripAdapter
            binding.candidatesRowView.adapter = fullAdapter
            binding.suggestionVisibility.isVisible = true
            null
        }

        setField(service, "suggestionAdapter", stripAdapter)
        setField(service, "suggestionAdapterFull", fullAdapter)
        setField(service, "keyboardContainer", container)
        setField(service, "mainLayoutBinding", binding)
        setField(service, "floatingKeyboardBinding", floatingBinding)

        @Suppress("UNCHECKED_CAST")
        (getField(service, "_tenKeyQWERTYMode") as MutableStateFlow<TenKeyQWERTYMode>).value =
            TenKeyQWERTYMode.Default

        invokeMethod(service, "refreshCandidateStripContent", false, false, false)
        if (!floatingMode) {
            invokeMethod(service, "updateKeyboardLayout", binding, null, false, false)
            layoutContainer(container, binding)
        }
        return Harness(service, container, binding, floatingBinding, stripAdapter, fullAdapter)
    }

    private fun layoutContainer(container: FrameLayout, binding: MainLayoutBinding) {
        shadowOf(Looper.getMainLooper()).idle()
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val rootHeight = binding.root.layoutParams?.height?.takeIf { it > 0 } ?: 900
        val heightSpec = View.MeasureSpec.makeMeasureSpec(rootHeight, View.MeasureSpec.EXACTLY)
        container.measure(widthSpec, heightSpec)
        container.layout(0, 0, 1080, rootHeight)
    }

    private fun sampleCandidates(): List<Candidate> = listOf(
        Candidate(string = "混方", type = 1, length = 3u, score = 0),
        Candidate(string = "味方", type = 1, length = 3u, score = 10),
        Candidate(string = "魔型", type = 1, length = 3u, score = 20),
        Candidate(string = "馬潟", type = 1, length = 3u, score = 30),
        Candidate(string = "まかた", type = 1, length = 3u, score = 40),
        Candidate(string = "マカタ", type = 1, length = 3u, score = 50),
    )

    private fun publishComposingCandidates(harness: Harness, input: String = "まかた") {
        val candidates = sampleCandidates()
        @Suppress("UNCHECKED_CAST")
        (getField(harness.service, "_inputString") as MutableStateFlow<String>).value = input
        setField(harness.service, "shortcutToolbarHiddenForCandidates", true)
        setField(harness.service, "currentCandidateStripCandidates", candidates)
        setField(harness.service, "currentCandidateStripFullCandidates", candidates)
        setField(harness.service, "currentCandidateStripInput", input)
        invokeMethod(harness.service, "refreshCandidateStripContent", true, false, false)
        if (harness.floatingBinding == null) {
            invokeMethod(harness.service, "updateKeyboardLayout", harness.binding, null, false, true)
            layoutContainer(harness.container, harness.binding)
        } else {
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun petTogglesFullscreenWithOrWithoutTheArrowPreference() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val harness = createHarness(candidateTabVisible = true, shortcutToolbarIntegrated = false)
            val (service, container, binding) = harness
            PetSettings(enabled = true).save(activity.get())
            activity.get().setContentView(container)
            invokeMethod(service, "setSuggestionRecyclerView", binding, binding.candidatesRowView.layoutManager)
            layoutContainer(container, binding)
            val pet = binding.keyboardPet
            val collapsed = getField(service, "_suggestionViewStatus") as MutableStateFlow<*>
            val idleHeight = pet.height
            assertTrue(pet.isShown && idleHeight > 0)
            pet.performClick()
            assertEquals(true, collapsed.value)
            publishComposingCandidates(harness)
            assertEquals(idleHeight, pet.height)
            assertFalse(binding.suggestionVisibility.isShown)
            assertEquals(binding.suggestionRecyclerView.right, pet.left)
            binding.suggestionVisibility.isEnabled = false
            pet.performClick()
            assertEquals(true, collapsed.value)
            binding.suggestionVisibility.isEnabled = true
            for (showArrow in listOf(true, false)) {
                invokeMethod(service, "applyCandidateFullscreenButtonVisibility", showArrow)
                pet.performClick()
                assertEquals(false, collapsed.value)
                setFullscreenExpanded(harness, true)
                assertFalse(binding.suggestionVisibility.isShown)
                assertTrue(pet.isShown)
                pet.performClick()
                assertEquals(true, collapsed.value)
                setFullscreenExpanded(harness, false)
            }
        }
    }

    private fun setFullscreenExpanded(harness: Harness, expanded: Boolean) {
        @Suppress("UNCHECKED_CAST")
        (getField(harness.service, "_suggestionViewStatus") as MutableStateFlow<Boolean>).value = !expanded
        invokeMethod(harness.service, "updateSuggestionViewVisibility", harness.binding, !expanded)
        if (harness.floatingBinding == null) {
            layoutContainer(harness.container, harness.binding)
        } else {
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun assertDockedFullscreenPreservesCandidates(
        candidateTabVisible: Boolean,
        shortcutToolbarIntegrated: Boolean,
    ) {
        val harness = createHarness(
            candidateTabVisible = candidateTabVisible,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegrated = shortcutToolbarIntegrated,
        )
        assertFalse(harness.binding.suggestionVisibility.isVisible)
        publishComposingCandidates(harness)

        assertTrue(harness.binding.suggestionVisibility.isVisible)
        assertTrue(harness.binding.suggestionRecyclerView.isVisible)
        assertFalse(harness.binding.candidatesRowView.isVisible)

        // Expand candidates to fullscreen.
        setFullscreenExpanded(harness, expanded = true)

        assertTrue(
            "Top suggestionRecyclerView must remain visible during fullscreen candidate expansion",
            harness.binding.suggestionRecyclerView.isVisible,
        )
        assertTrue(
            "Expanded candidatesRowView must be visible during fullscreen candidate expansion",
            harness.binding.candidatesRowView.isVisible,
        )
        assertTrue(
            "Fullscreen toggle button must remain visible with selected state",
            harness.binding.suggestionVisibility.isVisible && harness.binding.suggestionVisibility.isSelected,
        )
        assertEquals(sampleCandidates().size, harness.stripAdapter.itemCount)
        assertEquals(sampleCandidates().size, harness.fullAdapter.itemCount)
        assertEquals(candidateTabVisible, harness.binding.candidateTabLayout.isVisible)
        assertFalse(harness.binding.shortcutToolbarRecyclerview.isVisible)
        if (candidateTabVisible) {
            assertTrue(
                "candidateTabLayout must sit cleanly above suggestionViewParent during fullscreen expansion",
                harness.binding.candidateTabLayout.bottom > 0 &&
                    harness.binding.candidateTabLayout.bottom <= harness.binding.suggestionViewParent.top,
            )
        }

        // Collapse fullscreen candidates back to keyboard.
        setFullscreenExpanded(harness, expanded = false)

        assertTrue(harness.binding.suggestionRecyclerView.isVisible)
        assertFalse(harness.binding.suggestionVisibility.isSelected)
    }

    @Test
    fun dockedFullscreen_preservesTopAndExpandedCandidates_allChromeMatrixCombinations() {
        for (candidateTab in listOf(false, true)) {
            for (integratedToolbar in listOf(false, true)) {
                assertDockedFullscreenPreservesCandidates(
                    candidateTabVisible = candidateTab,
                    shortcutToolbarIntegrated = integratedToolbar,
                )
            }
        }
    }

    @Test
    fun floatingFullscreen_preservesTopAndExpandedCandidates() {
        val harness = createHarness(floatingMode = true)
        val floating = harness.floatingBinding!!
        assertFalse(floating.suggestionVisibility.isVisible)
        publishComposingCandidates(harness)

        assertTrue(floating.suggestionVisibility.isVisible)
        assertTrue(floating.suggestionRecyclerView.isVisible)
        assertFalse(floating.candidatesRowView.isVisible)

        setFullscreenExpanded(harness, expanded = true)

        assertTrue(
            "Floating suggestionRecyclerView must remain visible when expanded to fullscreen",
            floating.suggestionRecyclerView.isVisible,
        )
        assertTrue(
            "Floating candidatesRowView must be visible when expanded to fullscreen",
            floating.candidatesRowView.isVisible,
        )
        assertTrue(
            "Floating fullscreen toggle button must remain visible when expanded",
            floating.suggestionVisibility.isVisible && floating.suggestionVisibility.isSelected,
        )
        assertEquals(sampleCandidates().size, harness.stripAdapter.itemCount)
        assertEquals(sampleCandidates().size, harness.fullAdapter.itemCount)
    }

    @Test
    fun liveRowKeepsTheExpandButtonVisibleButOnlyFreshResultsCanOpenIt() {
        assertLiveRowWhilePending(shortcutToolbarVisible = true, shortcutToolbarIntegrated = true)
    }

    @Test
    fun liveRowAndExpandButtonStayVisibleWithSeparateOrHiddenShortcuts() {
        assertLiveRowWhilePending(shortcutToolbarVisible = true, shortcutToolbarIntegrated = false)
        assertLiveRowWhilePending(shortcutToolbarVisible = false, shortcutToolbarIntegrated = false)
    }

    private fun assertLiveRowWhilePending(shortcutToolbarVisible: Boolean, shortcutToolbarIntegrated: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val harness = createHarness(
                shortcutToolbarVisible = shortcutToolbarVisible,
                shortcutToolbarIntegrated = shortcutToolbarIntegrated,
            )
            val (service, container, binding) = harness
            activity.get().setContentView(container)
            invokeMethod(service, "setSuggestionRecyclerView", binding, binding.candidatesRowView.layoutManager)
            val button = binding.suggestionVisibility
            val collapsed = getField(service, "_suggestionViewStatus") as MutableStateFlow<*>
            val coordinator = getField(service, "candidateRefreshCoordinator") as CandidateRefreshCoordinator
            val input = "まかた"
            fun awaitNextResult() {
                setField(service, "deferredLiveComposingInput", input)
                setField(service, "cursorWrittenComposing", CursorComposingExpectation(0, sampleCandidates().first().string))
                val request = coordinator.request(input, CandidateShowFlag.Updating)
                invokeMethod(service, "showPendingToolbar", request)
                layoutContainer(container, binding)
                assertTrue(harness.stripAdapter.suggestions.isEmpty())
                assertEquals(sampleCandidates().size, harness.stripAdapter.itemCount)
            }

            publishComposingCandidates(harness, input)
            assertTrue(button.isVisible && button.isEnabled)
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 5f, 5f, 0)
                button.dispatchTouchEvent(event)
                event.recycle()
            }
            touch(MotionEvent.ACTION_DOWN)
            assertTrue(button.isPressed)
            awaitNextResult()
            assertTrue(button.isVisible)
            // The next Updating emission can re-enter the active phase before results arrive.
            invokeMethod(service, "animateSuggestionImageViewVisibility", button, true)
            assertTrue(button.isVisible)
            assertFalse(button.isEnabled)
            assertFalse(button.isPressed)
            button.performClick()
            assertEquals(true, collapsed.value)

            // The same results may be published again without a RecyclerView update.
            publishComposingCandidates(harness, input)
            assertTrue(button.isVisible && button.isEnabled)
            touch(MotionEvent.ACTION_UP)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(true, collapsed.value)
            button.performClick()
            assertEquals(false, collapsed.value)
            button.performClick()
            assertEquals(true, collapsed.value)

            awaitNextResult()
            val editor = EditText(binding.root.context)
            ReflectionHelpers.setField(service, "mStartedInputConnection", editor.onCreateInputConnection(EditorInfo()))
            assertEquals(true, invokeMethod(service, "writeTrackedComposingText", input, 1))
            assertEquals(input, editor.text.toString())
            assertFalse(button.isVisible)

            publishComposingCandidates(harness, input)
            awaitNextResult()
            setField(service, "failedCandidateRefreshRevision", coordinator.requests.value.revision)
            invokeMethod(service, "refreshCandidateStripContent", true, false, false)
            assertFalse(button.isVisible)
            publishComposingCandidates(harness, input)
            assertTrue(button.isVisible && button.isEnabled)
        }
    }

    @Test
    fun publishingCandidatesKeepsDisabledFullscreenButtonHidden() {
        for (floating in listOf(false, true)) {
            val harness = createHarness(floatingMode = floating)
            invokeMethod(harness.service, "applyCandidateFullscreenButtonVisibility", false)
            publishComposingCandidates(harness)
            val button = harness.floatingBinding?.suggestionVisibility ?: harness.binding.suggestionVisibility
            assertFalse(button.isVisible)
        }
    }

    @Test
    fun voiceBarWithCandidates_fullscreenKeepsCandidatesAndCloseButton_andVoiceStopRelayoutsCleanly() {
        val harness = createHarness(
            candidateTabVisible = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegrated = true,
        )

        val listeningState = SystemVoiceUiState(
            phase = SystemVoiceInputPhase.LISTENING,
            rmsNormalized = 0.5f,
            continuous = true,
            uiStyle = VoiceInputUiStyle.BAR,
        )
        invokeMethod(harness.service, "onSystemVoiceUiStateChanged", listeningState)
        layoutContainer(harness.container, harness.binding)

        assertFalse(harness.binding.suggestionRecyclerView.isVisible)
        assertFalse(harness.binding.suggestionVisibility.isVisible)

        // Publish voice candidates while voice bar is active.
        @Suppress("UNCHECKED_CAST")
        (getField(harness.service, "_inputString") as MutableStateFlow<String>).value = "まかた"
        invokeMethod(harness.service, "publishVoiceCandidatesOnMain", "まかた", sampleCandidates())
        harness.binding.suggestionVisibility.isVisible = true
        layoutContainer(harness.container, harness.binding)

        assertTrue(harness.binding.suggestionRecyclerView.isVisible)

        // Expand candidates to fullscreen while voice bar stays active.
        setFullscreenExpanded(harness, expanded = true)

        assertTrue(
            "Top candidate strip must stay visible during voice-bar fullscreen expansion",
            harness.binding.suggestionRecyclerView.isVisible,
        )
        assertTrue(
            "Expanded candidate list must stay visible during voice-bar fullscreen expansion",
            harness.binding.candidatesRowView.isVisible,
        )
        assertTrue(
            "Close button (▲) must NOT disappear during voice-bar fullscreen expansion",
            harness.binding.suggestionVisibility.isVisible && harness.binding.suggestionVisibility.isSelected,
        )
        assertEquals(sampleCandidates().size, harness.fullAdapter.itemCount)

        // Voice bar ends while fullscreen candidates remain open -> candidate tab must appear cleanly without overlap.
        invokeMethod(harness.service, "onSystemVoiceUiStateChanged", SystemVoiceUiState())
        layoutContainer(harness.container, harness.binding)

        assertFalse(harness.binding.voiceInputBarContainer.isVisible)
        assertTrue(harness.binding.suggestionRecyclerView.isVisible)
        assertTrue(harness.binding.candidatesRowView.isVisible)
        assertTrue(harness.binding.candidateTabLayout.isVisible)
        assertTrue(
            "candidateTabLayout must not overlap suggestionViewParent after voice bar stops during fullscreen",
            harness.binding.candidateTabLayout.bottom > 0 &&
                harness.binding.candidateTabLayout.bottom <= harness.binding.suggestionViewParent.top,
        )
    }

    @Test
    fun voiceBarLosingCandidates_collapsesFullscreenAndHidesStripAndButton() {
        val harness = createHarness(
            candidateTabVisible = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegrated = true,
        )
        publishComposingCandidates(harness)
        setFullscreenExpanded(harness, expanded = true)
        assertTrue(harness.binding.candidatesRowView.isVisible)

        // Clear candidates and enter voice bar listening state with no candidates.
        @Suppress("UNCHECKED_CAST")
        (getField(harness.service, "_inputString") as MutableStateFlow<String>).value = ""
        setField(harness.service, "currentCandidateStripCandidates", emptyList<Candidate>())
        setField(harness.service, "currentCandidateStripFullCandidates", emptyList<Candidate>())
        setField(harness.service, "shortcutToolbarHiddenForCandidates", false)

        val listeningState = SystemVoiceUiState(
            phase = SystemVoiceInputPhase.LISTENING,
            rmsNormalized = 0.4f,
            continuous = true,
            uiStyle = VoiceInputUiStyle.BAR,
        )
        invokeMethod(harness.service, "onSystemVoiceUiStateChanged", listeningState)
        layoutContainer(harness.container, harness.binding)

        @Suppress("UNCHECKED_CAST")
        val suggestionViewStatus =
            (getField(harness.service, "_suggestionViewStatus") as MutableStateFlow<Boolean>).value
        assertTrue("Fullscreen state must reset when voice bar hides the strip", suggestionViewStatus)
        assertFalse(harness.binding.suggestionRecyclerView.isVisible)
        assertFalse(harness.binding.suggestionVisibility.isVisible)
    }

    @Test
    fun dockedSymbolKeyboard_stripRefreshNeverReshowsSuggestionRecyclerView() {
        val harness = createHarness()
        @Suppress("UNCHECKED_CAST")
        (getField(harness.service, "_keyboardSymbolViewState") as MutableStateFlow<SymbolKeyboardState>).value =
            SymbolKeyboardState(isShown = true)
        harness.binding.suggestionRecyclerView.isVisible = false

        invokeMethod(harness.service, "refreshCandidateStripContent", false, false, false)
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(
            "Docked symbol keyboard must keep suggestionRecyclerView hidden across strip refreshes",
            harness.binding.suggestionRecyclerView.isVisible,
        )
    }

    @Test
    fun zeroQueryNormalCandidateFullscreen_keepsStripAndExpandedCandidatesVisible() {
        val harness = createHarness(zeroQueryNormalCandidate = true)
        val zeroQuery = listOf(
            Candidate(string = "です", type = 1, length = 2u, score = 0),
            Candidate(string = "ます", type = 1, length = 2u, score = 10),
            Candidate(string = "ました", type = 1, length = 3u, score = 20),
        )
        setField(harness.service, "zeroQueryCandidates", zeroQuery)
        setField(harness.service, "zeroQueryVisible", true)
        invokeMethod(harness.service, "refreshCandidateStripContent", false, false, false)
        layoutContainer(harness.container, harness.binding)

        val content = getField(harness.service, "currentCandidateStripContent") as CandidateStripContent
        assertTrue("Expected ZeroQuerySuggestions content, got $content", content is CandidateStripContent.ZeroQuerySuggestions)

        setFullscreenExpanded(harness, expanded = true)

        assertTrue(
            "Top suggestionRecyclerView must remain visible when zero-query candidates expand to fullscreen",
            harness.binding.suggestionRecyclerView.isVisible,
        )
        assertTrue(
            "Expanded candidatesRowView must be visible for zero-query fullscreen",
            harness.binding.candidatesRowView.isVisible,
        )
        assertTrue(harness.fullAdapter.itemCount >= zeroQuery.size)
    }

    private fun getField(target: Any, name: String): Any? =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)

    private fun setField(target: Any, name: String, value: Any?) {
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
    }

    private fun invokeMethod(target: Any, name: String, vararg args: Any?): Any? {
        val method = target.javaClass.declaredMethods.first { m ->
            m.name == name && m.parameterCount == args.size
        }
        method.isAccessible = true
        return method.invoke(target, *args)
    }
}

package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Inflates the real [MainLayoutBinding] (`main_layout.xml`) inside [IMEService] and verifies
 * measured/laid-out bounds across every combination of:
 * - `candidateTabVisibility` (ON / OFF)
 * - `shortcutToolbarIntegratedInSuggestion` (ON / OFF)
 * - Voice Bar active (before speech, with voice candidates, after stop/cancel)
 * - Dedicated Voice Keyboard (`TenKeyQWERTYMode.Voice`) with voice candidates
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceCandidateTabAndShortcutLayoutTest {

    private data class Harness(
        val service: IMEService,
        val container: FrameLayout,
        val binding: MainLayoutBinding,
    )

    private fun createHarness(
        candidateTabVisible: Boolean,
        shortcutToolbarVisible: Boolean,
        shortcutToolbarIntegrated: Boolean,
        mode: TenKeyQWERTYMode = TenKeyQWERTYMode.Default,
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

        // Inflate the active keyboard surface so updateKeyboardLayout sees a real visible keyboard.
        when (mode) {
            TenKeyQWERTYMode.Voice -> {
                val stub = binding.voiceViewStub
                val voiceView = stub.inflate()
                voiceView.isVisible = true
            }
            else -> {
                val stub = binding.keyboardViewStub
                val tenKeyView = stub.inflate()
                tenKeyView.isVisible = true
            }
        }

        val adapter = SuggestionAdapter()
        binding.suggestionRecyclerView.adapter = adapter
        setField(service, "suggestionAdapter", adapter)
        setField(service, "keyboardContainer", container)
        setField(service, "mainLayoutBinding", binding)

        @Suppress("UNCHECKED_CAST")
        val qwertyModeFlow = getField(service, "_tenKeyQWERTYMode") as MutableStateFlow<TenKeyQWERTYMode>
        qwertyModeFlow.value = mode

        // Run initial idle layout so root/keyboard/candidate margins match real startup.
        invokeMethod(service, "refreshCandidateStripContent", false, false, false)
        invokeMethod(service, "updateKeyboardLayout", binding, null, false, false)
        layoutContainer(container, binding)
        return Harness(service, container, binding)
    }

    private fun layoutContainer(container: FrameLayout, binding: MainLayoutBinding) {
        shadowOf(Looper.getMainLooper()).idle()
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val rootHeight = binding.root.layoutParams?.height?.takeIf { it > 0 } ?: 900
        val heightSpec = View.MeasureSpec.makeMeasureSpec(rootHeight, View.MeasureSpec.EXACTLY)
        container.measure(widthSpec, heightSpec)
        container.layout(0, 0, 1080, rootHeight)
    }

    private fun sampleVoiceCandidates(): List<Candidate> = listOf(
        Candidate(string = "今日は", type = 1, length = 3u, score = 0),
        Candidate(string = "こんにちは", type = 1, length = 5u, score = 10),
        Candidate(string = "今日", type = 1, length = 2u, score = 20),
    )

    private fun assertAllFourMatrixCombinations(
        candidateTabVisible: Boolean,
        shortcutToolbarIntegrated: Boolean,
        showLanguageSelector: Boolean = true,
    ) {
        val harness = createHarness(
            candidateTabVisible = candidateTabVisible,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegrated = shortcutToolbarIntegrated,
            mode = TenKeyQWERTYMode.Default,
        )
        AppPreference.voice_input_show_language_selector = showLanguageSelector
        val service = harness.service
        val binding = harness.binding

        // 0. Idle state before voice input:
        //    - Integrated OFF -> independent shortcut toolbar is visible
        //    - Integrated ON  -> independent shortcut toolbar is hidden, integrated items exist in strip
        assertEquals(!shortcutToolbarIntegrated, binding.shortcutToolbarRecyclerview.isVisible)
        assertFalse(binding.candidateTabLayout.isVisible)
        if (shortcutToolbarIntegrated) {
            val content = getField(service, "currentCandidateStripContent") as CandidateStripContent
            assertTrue(
                "Expected integrated shortcut items in idle strip, got $content",
                content is CandidateStripContent.EmptyState &&
                    content.showIntegratedShortcuts &&
                    content.shortcutItems.isNotEmpty(),
            )
        }

        // 1. User taps Voice mic in Bar mode (listening, no candidates yet)
        val listeningState = SystemVoiceUiState(
            phase = SystemVoiceInputPhase.LISTENING,
            rmsNormalized = 0.4f,
            continuous = true,
            uiStyle = VoiceInputUiStyle.BAR,
            activeLanguage = "ja-JP",
            quickLanguages = listOf("ja-JP", "en-US", "ko-KR"),
            showLanguageSelector = showLanguageSelector,
        )
        invokeMethod(service, "onSystemVoiceUiStateChanged", listeningState)
        layoutContainer(harness.container, binding)

        assertTrue("Voice bar container must be visible while listening", binding.voiceInputBarContainer.isVisible)
        assertFalse("Independent shortcut toolbar must be hidden while voice bar is active", binding.shortcutToolbarRecyclerview.isVisible)
        assertFalse("Candidate tab must be hidden while voice bar is active", binding.candidateTabLayout.isVisible)
        assertFalse(
            "Suggestion RecyclerView (including integrated shortcut toolbar icons) must be hidden while voice bar has no candidates",
            binding.suggestionRecyclerView.isVisible,
        )
        val listeningContent = getField(service, "currentCandidateStripContent") as CandidateStripContent
        if (listeningContent is CandidateStripContent.EmptyState) {
            assertFalse(
                "Integrated shortcuts must be disabled while voice bar is active",
                listeningContent.showIntegratedShortcuts,
            )
            assertFalse(
                "Integrated shortcut entry must be disabled while voice bar is active",
                listeningContent.showShortcutEntry,
            )
        }

        // 2. Voice segment finalizes while continuous voice bar stays open -> candidates appear BELOW voice bar with ZERO overlap
        @Suppress("UNCHECKED_CAST")
        (getField(service, "_inputString") as MutableStateFlow<String>).value = "今日は"
        invokeMethod(service, "publishVoiceCandidatesOnMain", "今日は", sampleVoiceCandidates())
        layoutContainer(harness.container, binding)

        assertTrue(binding.voiceInputBarContainer.isVisible)
        assertTrue(binding.suggestionRecyclerView.isVisible)
        assertFalse(binding.candidateTabLayout.isVisible)
        assertFalse(binding.shortcutToolbarRecyclerview.isVisible)
        assertTrue(
            "Voice bar (bottom=${binding.voiceInputBarContainer.bottom}) must sit above suggestions (top=${binding.suggestionRecyclerView.top}) with zero overlap",
            binding.voiceInputBarContainer.bottom > 0 &&
                binding.voiceInputBarContainer.bottom <= binding.suggestionRecyclerView.top,
        )

        // 3. Voice stops (IDLE) while voice candidates remain in composing:
        //    - If candidateTabVisible == true -> candidate tab MUST sit cleanly ABOVE suggestionViewParent with ZERO overlap!
        invokeMethod(service, "onSystemVoiceUiStateChanged", SystemVoiceUiState())
        layoutContainer(harness.container, binding)

        assertFalse(binding.voiceInputBarContainer.isVisible)
        assertTrue(binding.suggestionRecyclerView.isVisible)
        assertEquals(candidateTabVisible, binding.candidateTabLayout.isVisible)
        assertFalse(binding.shortcutToolbarRecyclerview.isVisible)
        if (candidateTabVisible) {
            assertTrue(
                "candidateTabLayout (bottom=${binding.candidateTabLayout.bottom}) must not overlap suggestionViewParent (top=${binding.suggestionViewParent.top})",
                binding.candidateTabLayout.bottom > 0 &&
                    binding.candidateTabLayout.bottom <= binding.suggestionViewParent.top,
            )
            assertTrue(
                "suggestionViewParent must have usable non-zero height below candidateTabLayout, got ${binding.suggestionViewParent.height}",
                binding.suggestionViewParent.height > 0,
            )
        }

        // 4. Voice cancelled/cleared -> returns cleanly to idle shortcut toolbar state
        @Suppress("UNCHECKED_CAST")
        (getField(service, "_inputString") as MutableStateFlow<String>).value = ""
        setField(service, "currentCandidateStripCandidates", emptyList<Candidate>())
        setField(service, "shortcutToolbarHiddenForCandidates", false)
        invokeMethod(service, "cancelVoiceInput", false)
        layoutContainer(harness.container, binding)

        assertFalse(binding.voiceInputBarContainer.isVisible)
        assertFalse(binding.candidateTabLayout.isVisible)
        assertTrue(binding.suggestionRecyclerView.isVisible)
        assertEquals(!shortcutToolbarIntegrated, binding.shortcutToolbarRecyclerview.isVisible)
        if (shortcutToolbarIntegrated) {
            val restoredContent = getField(service, "currentCandidateStripContent") as CandidateStripContent
            assertTrue(
                "Integrated shortcut items must be restored after voice ends, got $restoredContent",
                restoredContent is CandidateStripContent.EmptyState &&
                    restoredContent.showIntegratedShortcuts &&
                    restoredContent.shortcutItems.isNotEmpty(),
            )
        }
    }

    @Test
    fun matrix_candidateTabOn_integratedToolbarOn() {
        assertAllFourMatrixCombinations(candidateTabVisible = true, shortcutToolbarIntegrated = true)
    }

    @Test
    fun matrix_candidateTabOn_integratedToolbarOff() {
        assertAllFourMatrixCombinations(candidateTabVisible = true, shortcutToolbarIntegrated = false)
    }

    @Test
    fun matrix_candidateTabOff_integratedToolbarOn() {
        assertAllFourMatrixCombinations(candidateTabVisible = false, shortcutToolbarIntegrated = true)
    }

    @Test
    fun matrix_candidateTabOff_integratedToolbarOff() {
        assertAllFourMatrixCombinations(candidateTabVisible = false, shortcutToolbarIntegrated = false)
    }

    @Test
    fun matrix_languageSelectorHidden_candidateTabOn_integratedToolbarOn() {
        assertAllFourMatrixCombinations(candidateTabVisible = true, shortcutToolbarIntegrated = true, showLanguageSelector = false)
    }

    @Test
    fun matrix_languageSelectorHidden_candidateTabOn_integratedToolbarOff() {
        assertAllFourMatrixCombinations(candidateTabVisible = true, shortcutToolbarIntegrated = false, showLanguageSelector = false)
    }

    @Test
    fun matrix_languageSelectorHidden_candidateTabOff_integratedToolbarOn() {
        assertAllFourMatrixCombinations(candidateTabVisible = false, shortcutToolbarIntegrated = true, showLanguageSelector = false)
    }

    @Test
    fun matrix_languageSelectorHidden_candidateTabOff_integratedToolbarOff() {
        assertAllFourMatrixCombinations(candidateTabVisible = false, shortcutToolbarIntegrated = false, showLanguageSelector = false)
    }

    @Test
    fun togglingLanguageSelectorShrinksBarHeightWithoutOverlap() {
        val harness = createHarness(
            candidateTabVisible = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegrated = true,
            mode = TenKeyQWERTYMode.Default,
        )
        val service = harness.service
        val binding = harness.binding
        AppPreference.voice_input_show_language_selector = true
        invokeMethod(
            service,
            "onSystemVoiceUiStateChanged",
            SystemVoiceUiState(
                phase = SystemVoiceInputPhase.LISTENING,
                continuous = true,
                uiStyle = VoiceInputUiStyle.BAR,
            ),
        )
        @Suppress("UNCHECKED_CAST")
        (getField(service, "_inputString") as MutableStateFlow<String>).value = "今日は"
        invokeMethod(service, "publishVoiceCandidatesOnMain", "今日は", sampleVoiceCandidates())
        layoutContainer(harness.container, binding)
        val heightShown = binding.voiceInputBarContainer.height
        assertTrue(binding.voiceInputBarContainer.bottom <= binding.suggestionRecyclerView.top)

        AppPreference.voice_input_show_language_selector = false
        invokeMethod(
            service,
            "onSystemVoiceUiStateChanged",
            SystemVoiceUiState(
                phase = SystemVoiceInputPhase.LISTENING,
                continuous = true,
                uiStyle = VoiceInputUiStyle.BAR,
            ),
        )
        layoutContainer(harness.container, binding)
        val heightHidden = binding.voiceInputBarContainer.height
        assertTrue(
            "Expected 2-row voice bar ($heightShown) > 1-row voice bar ($heightHidden)",
            heightShown > heightHidden,
        )
        assertTrue(binding.voiceInputBarContainer.bottom <= binding.suggestionRecyclerView.top)
        AppPreference.voice_input_show_language_selector = true
    }

    @Test
    fun dedicatedVoiceKeyboard_candidateTabOn_neverOverlapsVoiceCandidates() {
        val harness = createHarness(
            candidateTabVisible = true,
            shortcutToolbarVisible = true,
            shortcutToolbarIntegrated = true,
            mode = TenKeyQWERTYMode.Voice,
        )
        val service = harness.service
        val binding = harness.binding

        @Suppress("UNCHECKED_CAST")
        (getField(service, "_inputString") as MutableStateFlow<String>).value = "今日は"
        invokeMethod(service, "publishVoiceCandidatesOnMain", "今日は", sampleVoiceCandidates())
        layoutContainer(harness.container, binding)

        assertFalse("Voice bar must not appear on dedicated Voice Keyboard", binding.voiceInputBarContainer.isVisible)
        assertTrue("Candidate tab must be visible when enabled", binding.candidateTabLayout.isVisible)
        assertTrue("Voice candidates must be visible", binding.suggestionRecyclerView.isVisible)
        assertTrue(
            "candidateTabLayout (bottom=${binding.candidateTabLayout.bottom}) must not overlap suggestionViewParent (top=${binding.suggestionViewParent.top})",
            binding.candidateTabLayout.bottom > 0 &&
                binding.candidateTabLayout.bottom <= binding.suggestionViewParent.top,
        )
        assertTrue(
            "suggestionViewParent must have usable height below candidateTabLayout, got ${binding.suggestionViewParent.height}",
            binding.suggestionViewParent.height > 0,
        )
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

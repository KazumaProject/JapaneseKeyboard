package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.text.Editable
import android.text.Selection
import android.text.SpannableString
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.inline.InlineContentView
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.android.flexbox.FlexDirection
import com.kazumaproject.android.flexbox.FlexboxLayoutManager
import com.kazumaproject.android.flexbox.JustifyContent
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshCoordinator
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidateSurfaceHost
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.GeometryCandidateHost
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.GeometryCandidatePlacement
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.GeometryKeyboard
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.KeyboardGeometryPreference
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.KeyboardGeometryPreferences
import com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag
import com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard.SplitKeyboardController
import com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard.SplitKeyboardSelection
import com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard.SplitSlot
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.spy
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.lang.ref.WeakReference
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Regression tests verifying that switching script via Katakana toggle (`KeyAction.ToggleKatakana`)
 * or F6-F10 conversion while composing text never flashes integrated shortcut icons or hides the
 * fullscreen expand button across docked (1-row / multi-row), floating, split, Henkan, and
 * Bunsetsu conversion states.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KatakanaToggleCandidateStripFlickerRegressionTest {

    private class RecordingEditTextConnection(
        private val editText: EditText,
        private val onSelectionChanged: (oldSel: Int, newSel: Int, compStart: Int, compEnd: Int) -> Unit,
    ) : BaseInputConnection(editText, true) {
        private var lastSel = 0

        override fun getEditable(): Editable = editText.text

        override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText {
            val content = editable
            return ExtractedText().apply {
                text = content.toString()
                startOffset = 0
                selectionStart = Selection.getSelectionStart(content).coerceAtLeast(0)
                selectionEnd = Selection.getSelectionEnd(content).coerceAtLeast(0)
            }
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val ok = super.setComposingText(text, newCursorPosition)
            val content = editable
            val sel = Selection.getSelectionStart(content).coerceAtLeast(0)
            val old = lastSel
            lastSel = sel
            onSelectionChanged(old, sel, getComposingSpanStart(content), getComposingSpanEnd(content))
            return ok
        }
    }

    private data class Harness(
        val service: IMEService,
        val editText: EditText,
        val container: FrameLayout,
        val mainBinding: MainLayoutBinding,
        val floatingBinding: FloatingKeyboardLayoutBinding?,
        val adapter: SuggestionAdapter,
        val inputCollectorJob: Job,
    )

    private val cleanupActions = mutableListOf<() -> Unit>()

    @After
    fun tearDown() {
        cleanupActions.asReversed().forEach { runCatching(it) }
        cleanupActions.clear()
    }

    private fun createHarness(
        activity: Activity,
        mode: TenKeyQWERTYMode = TenKeyQWERTYMode.Sumire,
        liveConversion: Boolean = true,
        flickOnly: Boolean = true,
        candidateColumns: String = "1",
        floatingMode: Boolean = false,
        shortcutIntegrated: Boolean = true,
    ): Harness {
        val themedCtx = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        AppPreference.init(themedCtx)
        val editText = EditText(themedCtx)
        lateinit var serviceRef: IMEService
        val ic = RecordingEditTextConnection(editText) { oldSel, newSel, compStart, compEnd ->
            serviceRef.onUpdateSelection(oldSel, oldSel, newSel, newSel, compStart, compEnd)
        }
        val service = spy(IMEService::class.java).also {
            ReflectionHelpers.callInstanceMethod<Unit>(
                it,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, themedCtx),
            )
            serviceRef = it
            doReturn(ic).`when`(it).getCurrentInputConnection()
            ReflectionHelpers.setField(
                it,
                "composingTextArbiter",
                ComposingTextArbiter(
                    writeComposingText = { text, cursorPosition ->
                        ReflectionHelpers.callInstanceMethod<Boolean>(
                            it,
                            "writeTrackedComposingText",
                            ClassParameter.from(CharSequence::class.java, text),
                            ClassParameter.from(Int::class.javaPrimitiveType, cursorPosition),
                        )
                    },
                    finishComposingText = {
                        val finished = ic.finishComposingText()
                        if (finished) ReflectionHelpers.setField(it, "cursorWrittenComposing", null)
                        finished
                    },
                    copyText = { text -> SpannableString(text) },
                ),
            )
            it.appPreference = AppPreference
            it.zenzRuntimeClient = mock()
            ReflectionHelpers.setField(it, "listAdapter", mock(FloatingCandidateListAdapter::class.java))
            ReflectionHelpers.setField(
                it,
                "runtimeInputSharedPreferences",
                PreferenceManager.getDefaultSharedPreferences(themedCtx),
            )
            ReflectionHelpers.setField(it, "qwertyGlideInputCoordinator", mock(QwertyGlideInputCoordinator::class.java))
            ReflectionHelpers.getField<MutableStateFlow<TenKeyQWERTYMode>>(it, "_tenKeyQWERTYMode").value = mode
            ReflectionHelpers.setField(it, "isLiveConversionEnable", liveConversion)
            ReflectionHelpers.setField(it, "liveConversionStartLength", 1)
            ReflectionHelpers.setField(it, "isFlickOnlyMode", flickOnly)
            ReflectionHelpers.setField(it, "delayTime", 500)
            ReflectionHelpers.setField(it, "currentInputModeForSession", InputMode.ModeJapanese)
            ReflectionHelpers.setField(it, "stringInTail", AtomicReference(""))
            ReflectionHelpers.setField(it, "candidateColumns", candidateColumns)
            ReflectionHelpers.setField(it, "candidateTabVisibility", false)
            ReflectionHelpers.setField(it, "shortcutTollbarVisibility", true)
            ReflectionHelpers.setField(it, "shortcutToolbarIntegratedInSuggestion", shortcutIntegrated)
            ReflectionHelpers.setField(it, "candidateFullscreenButtonVisibility", true)
            ReflectionHelpers.setField(it, "isKeyboardFloatingMode", floatingMode)
            ReflectionHelpers.setField(it, "isInputViewActive", true)
            ReflectionHelpers.setField(
                it,
                "currentShortcutItems",
                listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI, ShortcutType.CLIP_BOARD),
            )
        }

        val container = FrameLayout(activity)
        val themedActivity = ContextThemeWrapper(activity, R.style.Theme_MarkdownKeyboard)
        val mainBinding = MainLayoutBinding.inflate(LayoutInflater.from(themedActivity), container, true)
        mainBinding.keyboardViewStub.inflate().isVisible = true
        mainBinding.candidatesRowView.layoutManager = FlexboxLayoutManager(themedActivity).apply {
            flexDirection = FlexDirection.ROW
            justifyContent = JustifyContent.FLEX_START
        }

        val adapter = SuggestionAdapter()
        val floatingBinding = if (floatingMode) {
            val floatingContainer = FrameLayout(themedActivity)
            container.addView(floatingContainer)
            FloatingKeyboardLayoutBinding.inflate(
                LayoutInflater.from(themedActivity),
                floatingContainer,
                true,
            ).also { fb ->
                fb.suggestionRecyclerView.layoutManager = FlexboxLayoutManager(themedActivity).apply {
                    flexDirection = FlexDirection.COLUMN
                }
                fb.suggestionRecyclerView.itemAnimator = null
                fb.suggestionRecyclerView.adapter = adapter
                fb.candidatesRowView.layoutManager = FlexboxLayoutManager(themedActivity).apply {
                    flexDirection = FlexDirection.ROW
                    justifyContent = JustifyContent.FLEX_START
                }
                fb.suggestionVisibility.isVisible = true
                ReflectionHelpers.callInstanceMethod<Unit>(
                    service,
                    "configureFloatingSuggestionViews",
                    ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, fb),
                )
            }
        } else {
            mainBinding.suggestionRecyclerView.layoutManager = if (candidateColumns == "1") {
                LinearLayoutManager(themedActivity, RecyclerView.HORIZONTAL, false)
            } else {
                GridLayoutManager(themedActivity, candidateColumns.toInt(), GridLayoutManager.HORIZONTAL, false)
            }
            mainBinding.suggestionRecyclerView.itemAnimator = null
            mainBinding.suggestionRecyclerView.adapter = adapter
            mainBinding.suggestionVisibility.isVisible = true
            null
        }
        activity.setContentView(container)
        layoutHost(container)

        ReflectionHelpers.setField(service, "suggestionAdapter", adapter)
        ReflectionHelpers.setField(service, "keyboardContainer", container)
        ReflectionHelpers.setField(service, "mainLayoutBinding", mainBinding)
        ReflectionHelpers.setField(service, "floatingKeyboardBinding", floatingBinding)

        val scope = ReflectionHelpers.getField<CoroutineScope>(service, "scope")
        val inputFlow = inputFlow(service)
        var skipInitialEmpty = true
        val collectorJob = scope.launch(Dispatchers.Main.immediate) {
            inputFlow.collect { value ->
                if (skipInitialEmpty && value.isEmpty()) {
                    skipInitialEmpty = false
                    return@collect
                }
                skipInitialEmpty = false
                ReflectionHelpers.callInstanceMethod<Unit>(
                    service,
                    "processInputString",
                    ClassParameter.from(String::class.java, value),
                    ClassParameter.from(MainLayoutBinding::class.java, mainBinding),
                )
            }
        }

        cleanupActions.add {
            collectorJob.cancel()
            floatingBinding?.suggestionRecyclerView?.adapter = null
            mainBinding.suggestionRecyclerView.adapter = null
            adapter.release()
            runCatching { ReflectionHelpers.callInstanceMethod<Unit>(service, "resetCustomToggleState") }
            listOf("scope", "ioScope").forEach { field ->
                runCatching { ReflectionHelpers.getField<CoroutineScope>(service, field).cancel() }
            }
        }

        return Harness(service, editText, container, mainBinding, floatingBinding, adapter, collectorJob)
    }

    private fun layoutHost(container: FrameLayout) {
        shadowOf(Looper.getMainLooper()).idle()
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY)
        container.measure(widthSpec, heightSpec)
        container.layout(0, 0, 1080, 900)
    }

    private fun inputFlow(service: IMEService): MutableStateFlow<String> =
        ReflectionHelpers.getField(service, "_inputString")

    private fun coordinator(service: IMEService): CandidateRefreshCoordinator =
        ReflectionHelpers.getField(service, "candidateRefreshCoordinator")

    private fun publishCandidates(
        service: IMEService,
        reading: String,
        vararg texts: String,
        commitInitialCandidates: Boolean = true,
    ): List<Candidate> {
        val candidates = texts.mapIndexed { idx, text ->
            Candidate(string = text, type = 1, length = reading.length.toUByte(), score = 100 + idx)
        }
        ReflectionHelpers.setField(service, "shortcutToolbarHiddenForCandidates", true)
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "publishSuggestionCandidates",
            ClassParameter.from(String::class.java, reading),
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(Boolean::class.javaPrimitiveType, commitInitialCandidates),
        )
        return candidates
    }

    private fun triggerToggleKatakana(service: IMEService) {
        ReflectionHelpers.callInstanceMethod<Unit>(service, "handleToggleKatakanaAction")
    }

    private fun assertShowingRetainedCandidatesWithoutShortcuts(
        harness: Harness,
        expandButton: View,
        stepLabel: String,
    ) {
        assertTrue("$stepLabel: suggestions must be empty while awaiting", harness.adapter.suggestions.isEmpty())
        assertTrue("$stepLabel: adapter must retain candidates read-only", harness.adapter.showingRetainedCandidates)
        assertEquals(
            "$stepLabel: item 0 must stay VIEW_TYPE_SUGGESTION immediately (no shortcut flash)",
            SuggestionAdapter.VIEW_TYPE_SUGGESTION,
            harness.adapter.getItemViewType(0),
        )
        assertTrue("$stepLabel: expand button must remain visible", expandButton.isVisible)
        assertFalse("$stepLabel: expand button must be disabled while awaiting", expandButton.isEnabled)

        // Advance well beyond one vsync frame (60Hz/120Hz) to verify Choreographer never flashes shortcuts.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
        layoutHost(harness.container)
        assertTrue("$stepLabel: adapter must still retain candidates after frame", harness.adapter.showingRetainedCandidates)
        assertEquals(
            "$stepLabel: item 0 must still be VIEW_TYPE_SUGGESTION after frame (no shortcut flash)",
            SuggestionAdapter.VIEW_TYPE_SUGGESTION,
            harness.adapter.getItemViewType(0),
        )
        assertTrue("$stepLabel: expand button must stay visible after frame", expandButton.isVisible)
        assertFalse("$stepLabel: expand button must stay disabled after frame", expandButton.isEnabled)
    }

    @Test
    fun katakanaToggleCycleNeverFlashesIntegratedShortcutsAcrossLiveFlickAndColumnModes() {
        for (liveConversion in listOf(true, false)) {
            for (flickOnly in listOf(true, false)) {
                for (columns in listOf("1", "2")) {
                    Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                        val harness = createHarness(
                            activity = controller.get(),
                            mode = TenKeyQWERTYMode.Sumire,
                            liveConversion = liveConversion,
                            flickOnly = flickOnly,
                            candidateColumns = columns,
                            shortcutIntegrated = true,
                        )
                        val clicks = mutableListOf<String>()
                        harness.adapter.setOnItemClickListener { item, _ -> clicks.add(item.string) }
                        val button = harness.mainBinding.suggestionVisibility
                        val labelPrefix = "live=$liveConversion flick=$flickOnly cols=$columns"

                        inputFlow(harness.service).value = "てすと"
                        publishCandidates(harness.service, "てすと", "テスト", "てすと")
                        layoutHost(harness.container)
                        assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, harness.adapter.getItemViewType(0))
                        assertTrue(button.isVisible && button.isEnabled)

                        // 1st toggle: hiragana -> full-width katakana
                        triggerToggleKatakana(harness.service)
                        assertEquals("テスト", inputFlow(harness.service).value)
                        assertEquals("テスト", harness.editText.text.toString())
                        assertShowingRetainedCandidatesWithoutShortcuts(harness, button, "$labelPrefix step1")
                        val retainedHolder = harness.mainBinding.suggestionRecyclerView.findViewHolderForAdapterPosition(0)
                        retainedHolder?.itemView?.performClick()
                        assertTrue("$labelPrefix step1: retained candidate clicks must be rejected", clicks.isEmpty())

                        publishCandidates(harness.service, "テスト", "テスト", "ﾃｽﾄ")
                        layoutHost(harness.container)
                        assertFalse(harness.adapter.showingRetainedCandidates)
                        assertTrue(button.isVisible && button.isEnabled)

                        // 2nd toggle: full-width katakana -> half-width katakana
                        triggerToggleKatakana(harness.service)
                        assertEquals("ﾃｽﾄ", inputFlow(harness.service).value)
                        assertEquals("ﾃｽﾄ", harness.editText.text.toString())
                        assertShowingRetainedCandidatesWithoutShortcuts(harness, button, "$labelPrefix step2")

                        publishCandidates(harness.service, "ﾃｽﾄ", "ﾃｽﾄ", "テスト")
                        layoutHost(harness.container)
                        assertFalse(harness.adapter.showingRetainedCandidates)
                        assertTrue(button.isVisible && button.isEnabled)

                        // 3rd toggle: half-width katakana -> hiragana
                        triggerToggleKatakana(harness.service)
                        assertEquals("てすと", inputFlow(harness.service).value)
                        assertEquals("てすと", harness.editText.text.toString())
                        assertShowingRetainedCandidatesWithoutShortcuts(harness, button, "$labelPrefix step3")

                        publishCandidates(harness.service, "てすと", "テスト", "てすと")
                        layoutHost(harness.container)
                        assertFalse(harness.adapter.showingRetainedCandidates)
                        assertTrue(button.isVisible && button.isEnabled)

                        // Returning to Idle cleanly restores integrated shortcuts.
                        inputFlow(harness.service).value = ""
                        ReflectionHelpers.setField(harness.service, "shortcutToolbarHiddenForCandidates", false)
                        ReflectionHelpers.setField(harness.service, "currentCandidateStripCandidates", emptyList<Candidate>())
                        ReflectionHelpers.setField(harness.service, "currentCandidateStripFullCandidates", emptyList<Candidate>())
                        ReflectionHelpers.callInstanceMethod<Unit>(
                            harness.service,
                            "refreshCandidateStripContent",
                            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
                            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                        )
                        layoutHost(harness.container)
                        assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, harness.adapter.getItemViewType(0))
                    }
                    tearDown()
                }
            }
        }
    }

    @Test
    fun nextKatakanaToggleBeforeDrawDoesNotFlashSupersededResults() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(controller.get(), liveConversion = false)
            val list = harness.mainBinding.suggestionRecyclerView
            fun visibleRow(): List<String> {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                layoutHost(harness.container)
                return (0 until harness.adapter.itemCount).map { position ->
                    val holder = list.findViewHolderForAdapterPosition(position) as SuggestionAdapter.SuggestionViewHolder
                    holder.text.text.toString().trim()
                }
            }

            inputFlow(harness.service).value = "きょう"
            publishCandidates(harness.service, "きょう", "今日", "京")
            val original = visibleRow()
            assertEquals(listOf("今日", "京"), original)

            triggerToggleKatakana(harness.service)
            publishCandidates(harness.service, "キョウ", "キョウ", "ｷｮｳ", commitInitialCandidates = false)
            // The next key arrives before the queued full-width row reaches the screen.
            triggerToggleKatakana(harness.service)
            assertEquals("ｷｮｳ", harness.editText.text.toString())
            assertEquals(original, visibleRow())
            assertTrue(harness.adapter.suggestions.isEmpty())

            val latest = publishCandidates(harness.service, "ｷｮｳ", "ｷｮｳ", "キョウ", commitInitialCandidates = false)
            assertEquals(latest.map { it.string }, visibleRow())
            assertEquals(latest, harness.adapter.suggestions)
        }
    }

    @Test
    fun rapidConsecutiveKatakanaTogglesAndInFlightRetainedRowNeverFlashShortcuts() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(
                activity = controller.get(),
                mode = TenKeyQWERTYMode.Sumire,
                liveConversion = true,
                flickOnly = true,
                candidateColumns = "1",
                shortcutIntegrated = true,
            )
            val button = harness.mainBinding.suggestionVisibility

            // Type "てす" -> publish live candidate "です", then type "てすと" (deferred live row retained).
            inputFlow(harness.service).value = "てす"
            publishCandidates(harness.service, "てす", "です", "てす")
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "applyFirstSuggestion",
                ClassParameter.from(Candidate::class.java, Candidate("です", 1, 2u, 100)),
            )
            layoutHost(harness.container)

            inputFlow(harness.service).value = "てすと"
            assertShowingRetainedCandidatesWithoutShortcuts(harness, button, "in-flight live row before toggle")

            // Press Katakana 3 times rapidly before any search finishes.
            triggerToggleKatakana(harness.service)
            assertEquals("テスト", inputFlow(harness.service).value)
            assertShowingRetainedCandidatesWithoutShortcuts(harness, button, "rapid toggle 1")

            triggerToggleKatakana(harness.service)
            assertEquals("ﾃｽﾄ", inputFlow(harness.service).value)
            assertShowingRetainedCandidatesWithoutShortcuts(harness, button, "rapid toggle 2")

            triggerToggleKatakana(harness.service)
            assertEquals("てすと", inputFlow(harness.service).value)
            assertShowingRetainedCandidatesWithoutShortcuts(harness, button, "rapid toggle 3")

            // Final result arrives -> strip switches seamlessly to fresh candidates.
            publishCandidates(harness.service, "てすと", "テスト", "てすと")
            layoutHost(harness.container)
            assertFalse(harness.adapter.showingRetainedCandidates)
            assertEquals(listOf("テスト", "てすと"), harness.adapter.suggestions.map { it.string })
            assertTrue(button.isVisible && button.isEnabled)
        }
    }

    @Test
    fun katakanaToggleFromHenkanAndBunsetsuSessionNeverFlashesShortcuts() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(
                activity = controller.get(),
                mode = TenKeyQWERTYMode.Sumire,
                liveConversion = true,
                flickOnly = true,
                candidateColumns = "2",
                shortcutIntegrated = true,
            )
            val button = harness.mainBinding.suggestionVisibility
            val isHenkan = ReflectionHelpers.getField<AtomicBoolean>(harness.service, "isHenkan")
            val tailRef = ReflectionHelpers.getField<AtomicReference<String>>(harness.service, "stringInTail")

            // 1. Active Henkan with highlighted candidate -> Katakana toggle clears highlight & Henkan without shortcut flash.
            inputFlow(harness.service).value = "きょう"
            publishCandidates(harness.service, "きょう", "今日", "京")
            layoutHost(harness.container)
            isHenkan.set(true)
            harness.adapter.updateHighlightPosition(1)

            triggerToggleKatakana(harness.service)
            assertFalse("ToggleKatakana must exit isHenkan", isHenkan.get())
            assertEquals("キョウ", inputFlow(harness.service).value)
            assertShowingRetainedCandidatesWithoutShortcuts(harness, button, "from henkan")

            publishCandidates(harness.service, "キョウ", "キョウ", "ｷｮｳ")
            layoutHost(harness.container)

            // 2. Active Bunsetsu conversion session -> direct transition to full katakana without empty-list shortcut flash.
            ReflectionHelpers.setField(harness.service, "bunsetsuSeparation", true)
            ReflectionHelpers.setField(harness.service, "bunsetsuCursorMove", true)
            inputFlow(harness.service).value = "きょう"
            publishCandidates(harness.service, "きょう", "今日", "京")
            layoutHost(harness.container)
            val bunsetsuSession = IMEService.BunsetsuConversionSession(
                rawInput = "きょうのてんき",
                conversionInput = "きょうのてんき",
                segments = listOf(
                    BunsetsuSegmentState(reading = "きょう", displayText = "今日"),
                    BunsetsuSegmentState(reading = "のてんき", displayText = "の天気"),
                ),
                generation = 1L,
                conversionSnapshot = null,
            )
            ReflectionHelpers.setField(harness.service, "bunsetsuConversionSession", bunsetsuSession)
            ReflectionHelpers.setField(harness.service, "countToggleKatakana", 0)
            isHenkan.set(true)
            tailRef.set("のてんき")

            triggerToggleKatakana(harness.service)
            assertNull(ReflectionHelpers.getField<Any?>(harness.service, "bunsetsuConversionSession"))
            assertFalse(isHenkan.get())
            assertEquals("キョウノテンキ", inputFlow(harness.service).value)
            assertEquals("", tailRef.get())
            assertEquals("キョウノテンキ", harness.editText.text.toString())
            assertShowingRetainedCandidatesWithoutShortcuts(harness, button, "from bunsetsu session")

            // 3. Equal-value dedup while isHenkan=true (countToggleKatakana == 2 on hiragana input)
            publishCandidates(harness.service, "キョウノテンキ", "キョウノテンキ")
            layoutHost(harness.container)
            inputFlow(harness.service).value = "きょう"
            publishCandidates(harness.service, "きょう", "今日", "きょう")
            layoutHost(harness.container)
            isHenkan.set(true)
            ReflectionHelpers.setField(harness.service, "countToggleKatakana", 2)

            triggerToggleKatakana(harness.service)
            assertFalse(isHenkan.get())
            assertEquals("きょう", inputFlow(harness.service).value)
            assertEquals("きょう", harness.editText.text.toString())
            assertShowingRetainedCandidatesWithoutShortcuts(harness, button, "equal-value dedup")
        }
    }

    @Test
    fun hiddenAutofillViewsAllowRepeatedTogglesUntilReturningToInlineSuggestions() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val h = createHarness(controller.get(), liveConversion = false)
            val inline = ReflectionHelpers.callConstructor(
                InlineContentView::class.java, ClassParameter.from(Context::class.java, controller.get()),
            )
            ReflectionHelpers.callInstanceMethod<Unit>(
                h.service, "renderInlineSuggestionViews", ClassParameter.from(List::class.java, listOf(inline)),
            )
            assertTrue(h.adapter.isInlineSuggestionStripShown())
            ReflectionHelpers.callInstanceMethod<Unit>(h.service, "toggleInlineSuggestionSurface")
            inputFlow(h.service).value = "てすと"
            publishCandidates(h.service, "てすと", "テスト", "てすと")
            layoutHost(h.container)

            triggerToggleKatakana(h.service)
            assertTrue(h.adapter.showingRetainedCandidates)
            triggerToggleKatakana(h.service)
            layoutHost(h.container)
            assertEquals(SuggestionAdapter.VIEW_TYPE_INLINE_TOGGLE, h.adapter.getItemViewType(0))
            assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, h.adapter.getItemViewType(1))
            assertTrue(h.adapter.showingRetainedCandidates)
            assertTrue(h.mainBinding.suggestionVisibility.isVisible)
            assertFalse(h.mainBinding.suggestionVisibility.isEnabled)

            ReflectionHelpers.callInstanceMethod<Unit>(h.service, "toggleInlineSuggestionSurface")
            assertTrue(h.adapter.isInlineSuggestionStripShown())
            assertFalse(h.adapter.showingRetainedCandidates)
        }
    }

    @Test
    fun independentSplitPanesRejectStaleTapsAndKeepTheRowWhenHighlightClearingIsQueued() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val h = createHarness(controller.get(), liveConversion = false)
            val service = h.service
            val context = h.mainBinding.root.context
            ReflectionHelpers.setField(service, "isKeyboardFloatingMode", true)
            ReflectionHelpers.setField(service, "splitController", mock(SplitKeyboardController::class.java))
            val inputs = ReflectionHelpers.getField<MutableMap<SplitSlot, Any>>(service, "splitInputs")
            val constructor = Class.forName(IMEService::class.java.name + "\$SplitInputState")
                .declaredConstructors.single { it.parameterTypes.last().name.endsWith("DefaultConstructorMarker") }
                .apply { isAccessible = true }
            val strips = SplitSlot.entries.map { slot ->
                val binding = FloatingKeyboardLayoutBinding.inflate(LayoutInflater.from(context))
                val pane = SuggestionAdapter()
                val args = constructor.parameterTypes.map<Class<*>, Any?> {
                    when (it) {
                        Boolean::class.javaPrimitiveType -> false
                        Int::class.javaPrimitiveType -> 0
                        else -> null
                    }
                }.toTypedArray()
                arrayOf(slot, SplitKeyboardSelection(KeyboardType.SUMIRE), binding, pane,
                    TenKeyQWERTYMode.Sumire, InputMode.ModeJapanese, false).copyInto(args)
                args[args.lastIndex - 1] = -128 // Use defaults after the seven required arguments.
                inputs[slot] = constructor.newInstance(*args)
                binding.suggestionRecyclerView.apply {
                    (parent as ViewGroup).removeView(this)
                    layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
                    adapter = pane
                    itemAnimator = null
                    h.container.addView(this, FrameLayout.LayoutParams(530, 180).apply { leftMargin = slot.ordinal * 540 })
                    cleanupActions.add {
                        adapter = null
                        pane.release()
                    }
                }
            }
            val actions = mutableListOf<String>()
            h.adapter.setOnItemClickListener { item, _ -> actions.add(item.string) }
            h.adapter.setOnItemLongClickListener { item, _ -> actions.add(item.string) }
            inputFlow(service).value = "きょう"
            publishCandidates(service, "きょう", "今日", "京")
            ReflectionHelpers.callInstanceMethod<Unit>(service, "scheduleSplitCandidates")
            layoutHost(h.container)

            fun assertReadOnly() {
                strips.forEach { strip ->
                    val pane = strip.adapter as SuggestionAdapter
                    assertTrue(pane.suggestions.isEmpty())
                    assertEquals(SuggestionAdapter.VIEW_TYPE_SUGGESTION, pane.getItemViewType(0))
                    val view = requireNotNull(strip.findViewHolderForAdapterPosition(0)).itemView
                    view.performClick()
                    view.performLongClick()
                }
                assertTrue(actions.isEmpty())
            }
            triggerToggleKatakana(service)
            assertReadOnly()
            // An identical result list does not produce a RecyclerView diff.
            publishCandidates(service, "キョウ", "今日", "京")
            layoutHost(h.container)
            strips.forEach { requireNotNull(it.findViewHolderForAdapterPosition(0)).itemView.performClick() }
            assertEquals(listOf("今日", "今日"), actions)
            actions.clear()

            // Also cover the queued mirror refresh from clearing an active conversion highlight.
            ReflectionHelpers.getField<AtomicBoolean>(service, "isHenkan").set(true)
            h.adapter.updateHighlightPosition(0)
            triggerToggleKatakana(service)
            ReflectionHelpers.callInstanceMethod<Unit>(service, "scheduleSplitCandidates")
            layoutHost(h.container)
            assertReadOnly()
        }
    }

    @Test
    fun floatingModeKatakanaToggleRetainsCandidatesAndDisablesExpandButtonWithoutFlicker() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(
                activity = controller.get(),
                mode = TenKeyQWERTYMode.Sumire,
                liveConversion = true,
                flickOnly = true,
                floatingMode = true,
                shortcutIntegrated = true,
            )
            val floatingButton = requireNotNull(harness.floatingBinding).suggestionVisibility
            val collapsedFlow = ReflectionHelpers.getField<MutableStateFlow<Boolean>>(harness.service, "_suggestionViewStatus")

            inputFlow(harness.service).value = "てすと"
            publishCandidates(harness.service, "てすと", "テスト", "てすと")
            layoutHost(harness.container)
            assertTrue(floatingButton.isVisible && floatingButton.isEnabled)

            triggerToggleKatakana(harness.service)
            assertEquals("テスト", inputFlow(harness.service).value)
            assertShowingRetainedCandidatesWithoutShortcuts(harness, floatingButton, "floating katakana toggle")

            // Clicking disabled floating expand button while awaiting must not expand fullscreen.
            floatingButton.performClick()
            assertTrue("Fullscreen state must stay collapsed while awaiting", collapsedFlow.value)

            publishCandidates(harness.service, "テスト", "テスト", "ﾃｽﾄ")
            layoutHost(harness.container)
            assertFalse(harness.adapter.showingRetainedCandidates)
            assertTrue(floatingButton.isVisible && floatingButton.isEnabled)
        }
    }

    @Test
    fun functionKeyF7F8AndIntegratedToggleInputRetainRowAndClearOnDeleteOrFailure() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(
                activity = controller.get(),
                mode = TenKeyQWERTYMode.Default,
                liveConversion = true,
                flickOnly = false,
                candidateColumns = "1",
                shortcutIntegrated = true,
            )
            val button = harness.mainBinding.suggestionVisibility

            // 1. Toggle input with integrated shortcuts ON keeps candidates on reading extension.
            inputFlow(harness.service).value = "あし"
            publishCandidates(harness.service, "あし", "足", "あし")
            layoutHost(harness.container)

            inputFlow(harness.service).value = "あした"
            assertShowingRetainedCandidatesWithoutShortcuts(harness, button, "integrated toggle extension")

            // 2. Deleting back to shorter reading also retains candidates read-only without flashing shortcuts.
            inputFlow(harness.service).value = "あし"
            assertShowingRetainedCandidatesWithoutShortcuts(harness, button, "backspace shrink")

            publishCandidates(harness.service, "あし", "足", "あし")
            layoutHost(harness.container)

            // 3. F7 full-width katakana conversion retains candidates without shortcut flash.
            ReflectionHelpers.callInstanceMethod<Boolean>(
                harness.service,
                "handleConversionKeyFloating",
                ClassParameter.from(Int::class.javaPrimitiveType, KeyEvent.KEYCODE_F7),
                ClassParameter.from(String::class.java, "あし"),
            )
            assertEquals("アシ", inputFlow(harness.service).value)
            assertShowingRetainedCandidatesWithoutShortcuts(harness, button, "F7 conversion")

            // 4. Candidate search failure releases retained row cleanly.
            val req = coordinator(harness.service).requests.value
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "restoreRawComposingTextAfterCandidateFailure",
                ClassParameter.from(req.javaClass, req),
            )
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
            assertFalse(harness.adapter.showingRetainedCandidates)
            assertFalse(button.isVisible)
        }
    }

    @Test
    fun katakanaToggleStateAndDetachedAdapterReleaseCleanlyWithoutMemoryLeaks() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(
                activity = controller.get(),
                mode = TenKeyQWERTYMode.Sumire,
                liveConversion = false,
                flickOnly = true,
                candidateColumns = "2",
                shortcutIntegrated = true,
            )

            inputFlow(harness.service).value = "てすと"
            publishCandidates(harness.service, "てすと", "テスト", "てすと")
            layoutHost(harness.container)

            triggerToggleKatakana(harness.service)
            assertTrue(harness.adapter.showingRetainedCandidates)
            assertTrue(ReflectionHelpers.getField<Any?>(harness.service, "pendingReadingRow") != null)

            // Detaching RecyclerView and releasing adapter while retaining candidates must release all view hooks.
            val rvRef = WeakReference(harness.mainBinding.suggestionRecyclerView)
            harness.mainBinding.suggestionRecyclerView.adapter = null
            harness.adapter.release()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))

            assertTrue(
                "attachedRecyclerViews must be empty after detach",
                ReflectionHelpers.getField<Map<*, *>>(harness.adapter, "attachedRecyclerViews").isEmpty(),
            )
            assertTrue(
                "stripTouchGuards must be empty after detach",
                ReflectionHelpers.getField<Map<*, *>>(harness.adapter, "stripTouchGuards").isEmpty(),
            )
            assertTrue(
                "inlineScrollListeners must be empty after detach",
                ReflectionHelpers.getField<Map<*, *>>(harness.adapter, "inlineScrollListeners").isEmpty(),
            )
            assertTrue(
                "recyclerViewLayoutListeners must be empty after detach",
                ReflectionHelpers.getField<Map<*, *>>(harness.adapter, "recyclerViewLayoutListeners").isEmpty(),
            )
            assertNull(
                "pendingStripCommit must be cleared after release",
                ReflectionHelpers.getField<Any?>(harness.adapter, "pendingStripCommit"),
            )
            assertTrue(rvRef.get() != null)

            // Resetting IME flags clears pendingReadingRow and retain flags without leaking request references.
            ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "resetAllFlags")
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(ReflectionHelpers.getField<Any?>(harness.service, "pendingReadingRow"))
            assertFalse(ReflectionHelpers.getField<Boolean>(harness.service, "retainCandidateRowOnNextRefresh"))
            assertTrue(ReflectionHelpers.getField<Boolean>(harness.service, "pendingReadingRowRequiresLiveConversion"))
        }
    }

    @Test
    fun verticalFloatingCandidateSurfaceKeepsVerticalLayoutAcrossKatakanaToggleAndResetsOnFailure() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(
                activity = controller.get(),
                mode = TenKeyQWERTYMode.Sumire,
                liveConversion = true,
                flickOnly = true,
                candidateColumns = "1",
                shortcutIntegrated = true,
            )
            val surfaceHost = mock(CandidateSurfaceHost::class.java)
            doReturn(true).`when`(surfaceHost).attached
            ReflectionHelpers.setField(harness.service, "candidateSurfaceHost", surfaceHost)

            inputFlow(harness.service).value = "てすと"
            publishCandidates(harness.service, "てすと", "テスト", "てすと")
            layoutHost(harness.container)

            assertEquals(true, ReflectionHelpers.getField<Boolean?>(harness.service, "floatingCandidateVertical"))
            val layoutManagerBeforeToggle = harness.mainBinding.suggestionRecyclerView.layoutManager
            assertTrue(layoutManagerBeforeToggle is FlexboxLayoutManager)

            triggerToggleKatakana(harness.service)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
            assertTrue(harness.adapter.showingRetainedCandidates)
            assertEquals(true, ReflectionHelpers.getField<Boolean?>(harness.service, "floatingCandidateVertical"))
            assertTrue(
                "Vertical floating candidate LayoutManager must not be recreated during Katakana toggle",
                harness.mainBinding.suggestionRecyclerView.layoutManager === layoutManagerBeforeToggle,
            )

            // Search failure must cleanly drop retained row and update floatingCandidateVertical.
            val req = coordinator(harness.service).requests.value
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "restoreRawComposingTextAfterCandidateFailure",
                ClassParameter.from(req.javaClass, req),
            )
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
            assertFalse(harness.adapter.showingRetainedCandidates)
            assertEquals(false, ReflectionHelpers.getField<Boolean?>(harness.service, "floatingCandidateVertical"))
        }
    }

    @Test
    fun explicitClearPasswordGuardAndComposingExpirationDetachGeometryHostCleanly() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(
                activity = controller.get(),
                mode = TenKeyQWERTYMode.Sumire,
                liveConversion = false,
                flickOnly = true,
                candidateColumns = "2",
                shortcutIntegrated = true,
            )

            // 1. Explicit setSuggestionAdaptersOnMain(emptyList()) clears pendingReadingRow and retained row.
            inputFlow(harness.service).value = "てすと"
            publishCandidates(harness.service, "てすと", "テスト", "てすと")
            layoutHost(harness.container)
            triggerToggleKatakana(harness.service)
            assertTrue(harness.adapter.showingRetainedCandidates)
            assertTrue(ReflectionHelpers.getField<Any?>(harness.service, "pendingReadingRow") != null)

            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "setSuggestionAdaptersOnMain",
                ClassParameter.from(List::class.java, emptyList<Candidate>()),
                ClassParameter.from(List::class.java, emptyList<Candidate>()),
                ClassParameter.from(String::class.java, null),
            )
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
            assertNull(ReflectionHelpers.getField<Any?>(harness.service, "pendingReadingRow"))
            assertFalse(harness.adapter.showingRetainedCandidates)
            assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, harness.adapter.getItemViewType(0))

            // 2. Expiring retained row via writeTrackedComposingText detaches an attached GeometryCandidateHost.
            ReflectionHelpers.getField<MutableStateFlow<TenKeyQWERTYMode>>(
                harness.service,
                "_tenKeyQWERTYMode",
            ).value = TenKeyQWERTYMode.Default
            val geometryPrefs = ReflectionHelpers.callInstanceMethod<KeyboardGeometryPreferences>(
                harness.service,
                "getKeyboardGeometryPreferences",
            )
            geometryPrefs.save(
                GeometryKeyboard.TENKEY,
                false,
                KeyboardGeometryPreference(
                    candidates = GeometryCandidatePlacement.LEFT,
                    sideCandidateWidthPercent = 25,
                ),
            )
            val keyboardBody = requireNotNull(harness.mainBinding.keyboardViewOrNull)
            keyboardBody.layoutParams = (keyboardBody.layoutParams as android.view.ViewGroup.MarginLayoutParams).apply {
                width = 680
                leftMargin = 400
            }
            layoutHost(harness.container)

            publishCandidates(harness.service, "テスト", "テスト", "ﾃｽﾄ")
            layoutHost(harness.container)
            val geometryHost = requireNotNull(
                ReflectionHelpers.getField<GeometryCandidateHost?>(harness.service, "dockedGeometryCandidateHost")
            )
            assertTrue("Side geometry host must attach for active candidates", geometryHost.attached)

            triggerToggleKatakana(harness.service)
            assertTrue(harness.adapter.showingRetainedCandidates)
            assertTrue(
                "Geometry host must stay attached while retained candidates are displayed",
                geometryHost.attached,
            )

            // Non-matching editor write expires retained row and detaches geometry host so shortcuts never stay in side slot.
            assertEquals(
                true,
                ReflectionHelpers.callInstanceMethod<Boolean>(
                    harness.service,
                    "writeTrackedComposingText",
                    ClassParameter.from(CharSequence::class.java, "別入力"),
                    ClassParameter.from(Int::class.javaPrimitiveType, 1),
                ),
            )
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
            assertFalse(harness.adapter.showingRetainedCandidates)
            assertFalse("Geometry host must detach when retained row expires", geometryHost.attached)
            geometryPrefs.save(GeometryKeyboard.TENKEY, false, KeyboardGeometryPreference())

            // 3. Password / non-Japanese mode never sets pendingReadingRow on script toggle.
            ReflectionHelpers.setField(harness.service, "currentInputType", InputTypeForIME.TextPassword)
            ReflectionHelpers.setField(harness.service, "retainCandidateRowOnNextRefresh", true)
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "requestCandidateRefresh",
                ClassParameter.from(CandidateShowFlag::class.java, CandidateShowFlag.Updating),
                ClassParameter.from(String::class.java, "ﾃｽﾄ"),
                ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            )
            assertNull(ReflectionHelpers.getField<Any?>(harness.service, "pendingReadingRow"))
            ReflectionHelpers.setField(harness.service, "currentInputType", InputTypeForIME.Text)
            ReflectionHelpers.setField(harness.service, "currentInputModeForSession", InputMode.ModeEnglish)
            ReflectionHelpers.setField(harness.service, "retainCandidateRowOnNextRefresh", true)
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "requestCandidateRefresh",
                ClassParameter.from(CandidateShowFlag::class.java, CandidateShowFlag.Updating),
                ClassParameter.from(String::class.java, "abc"),
                ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            )
            assertNull(ReflectionHelpers.getField<Any?>(harness.service, "pendingReadingRow"))

            // 4. Lifecycle window hide clears pendingReadingRow even when hadActiveComposing is false.
            val fakeDialog = mock(android.app.Dialog::class.java)
            doReturn(fakeDialog).`when`(harness.service).getWindow()
            ReflectionHelpers.setField(harness.service, "currentInputModeForSession", InputMode.ModeJapanese)
            ReflectionHelpers.setField(harness.service, "countToggleKatakana", 0)
            inputFlow(harness.service).value = "てすと"
            publishCandidates(harness.service, "てすと", "テスト", "てすと")
            layoutHost(harness.container)
            triggerToggleKatakana(harness.service)
            assertTrue(ReflectionHelpers.getField<Any?>(harness.service, "pendingReadingRow") != null)
            harness.service.onWindowHidden()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(ReflectionHelpers.getField<Any?>(harness.service, "pendingReadingRow"))
            assertFalse(ReflectionHelpers.getField<Boolean>(harness.service, "retainCandidateRowOnNextRefresh"))
            assertTrue(ReflectionHelpers.getField<Boolean>(harness.service, "pendingReadingRowRequiresLiveConversion"))
        }
    }
}

package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.Selection
import android.text.SpannableString
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.view.allViews
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.android.flexbox.FlexDirection
import com.kazumaproject.android.flexbox.FlexboxLayoutManager
import com.kazumaproject.android.flexbox.JustifyContent
import com.kazumaproject.core.data.floating_candidate.CandidateItem
import com.kazumaproject.core.domain.physical_keyboard.PhysicalCandidateCommit
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.candidate_order.database.CandidateOrderOverrideDao
import com.kazumaproject.markdownhelperkeyboard.candidate_order.database.CandidateOrderOverrideEntity
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_ENGLISH
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_ENGLISH_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TEXT_MACRO
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryResult
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.InlineSuggestionStripState
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar.BunsetsuEditBarSessionController
import com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar.BunsetsuEditBarWindow
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshCoordinator
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRequestToken
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.QuickActionsState
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidateSurfaceHost
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.ComposingGuideSettings
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.GeometryCandidateHost
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.GeometryCandidatePlacement
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.GeometryKeyboard
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.KeyboardGeometryPreference
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.KeyboardGeometryPreferences
import com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateReranker
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider
import com.kazumaproject.markdownhelperkeyboard.kana_typo.QwertyEnTypoResult
import com.kazumaproject.markdownhelperkeyboard.kana_typo.QwertyTypoCorrector
import com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord
import com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWordMatchMode
import com.kazumaproject.markdownhelperkeyboard.repository.CandidateOrderOverrideRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import com.kazumaproject.markdownhelperkeyboard.text_macro.ExpandedMacro
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.spy
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.lang.ref.WeakReference
import java.time.Duration
import java.util.ArrayDeque
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Comprehensive zero-flicker regression and lifecycle/leak test suite verifying Gboard-style
 * atomic candidate strip updates across all user operations and surfaces:
 *
 * - Bunsetsu cursor-move split tap commit (with and without tail), Enter commit, and cancel
 * - Non-bunsetsu `stringInTail` split commit & `onUpdateSelection` tail promotion
 * - Normal typing & Backspace across live conversion ON/OFF, flick-only ON/OFF, 1/2-row,
 *   floating keyboard, floating vertical candidate panel, and integrated shortcuts ON/OFF
 * - Live conversion preview writes during retained row
 * - Forward delete in composition & text macro commit with remaining tail
 * - Multi-bunsetsu auto-split skipping unsplit full-tail candidate flash
 * - Post-commit ZeroQuery grace retention & synchronous ZeroQuery / SelectionActions / Picker diffs
 * - Physical keyboard floating candidate window stability & failure dismissal
 * - Zero memory / callback leaks across lifecycle teardown (`onWindowHidden`, `onFinishInputView`, `resetAllFlags`)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CandidateStripZeroFlickerRegressionTest {

    private class RecordingEditTextConnection(
        private val editText: EditText,
        var emitSelectionOnCommit: Boolean = true,
        private val coalesceBatchEdits: Boolean = true,
        private val onSelectionChanged: (oldSel: Int, newSel: Int, compStart: Int, compEnd: Int) -> Unit,
    ) : BaseInputConnection(editText, true) {
        private var lastSel = 0
        private var batchDepth = 0
        private var pendingSelectionNotify = false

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

        override fun beginBatchEdit(): Boolean {
            batchDepth++
            return super.beginBatchEdit()
        }

        override fun endBatchEdit(): Boolean {
            val result = super.endBatchEdit()
            if (batchDepth > 0) batchDepth--
            if (batchDepth == 0 && pendingSelectionNotify) {
                pendingSelectionNotify = false
                notifySelectionNow()
            }
            return result
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val ok = super.setComposingText(text, newCursorPosition)
            notifySelection()
            return ok
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val ok = super.commitText(text, newCursorPosition)
            if (emitSelectionOnCommit) {
                notifySelection()
            }
            return ok
        }

        fun emitDelayedSelectionUpdate() {
            notifySelectionNow()
        }

        private fun notifySelection() {
            if (coalesceBatchEdits && batchDepth > 0) {
                pendingSelectionNotify = true
                return
            }
            notifySelectionNow()
        }

        private fun notifySelectionNow() {
            val content = editable
            val sel = Selection.getSelectionStart(content).coerceAtLeast(0)
            val old = lastSel
            lastSel = sel
            onSelectionChanged(old, sel, getComposingSpanStart(content), getComposingSpanEnd(content))
        }
    }

    private data class Harness(
        val service: IMEService,
        val editText: EditText,
        val connection: RecordingEditTextConnection,
        val container: FrameLayout,
        val mainBinding: MainLayoutBinding,
        val floatingBinding: FloatingKeyboardLayoutBinding?,
        val adapter: SuggestionAdapter,
        val inputCollectorJob: Job,
    )

    private class StripFlickerRecorder(private val adapter: SuggestionAdapter) : RecyclerView.AdapterDataObserver() {
        var sawZeroItems = false
        var sawShortcutItem = false

        private fun inspect() {
            if (adapter.itemCount == 0) {
                sawZeroItems = true
            } else {
                for (i in 0 until adapter.itemCount) {
                    if (adapter.getItemViewType(i) == SuggestionAdapter.VIEW_TYPE_SHORTCUT) {
                        sawShortcutItem = true
                    }
                }
            }
        }

        override fun onChanged() = inspect()
        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = inspect()
        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = inspect()
        override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = inspect()
    }

    private val cleanupActions = mutableListOf<() -> Unit>()

    @After
    fun tearDown() {
        cleanupActions.asReversed().forEach { runCatching(it) }
        cleanupActions.clear()
    }

    private fun createHarness(
        activity: Activity,
        mode: TenKeyQWERTYMode = TenKeyQWERTYMode.Default,
        liveConversion: Boolean = false,
        flickOnly: Boolean = true,
        candidateColumns: String = "1",
        floatingMode: Boolean = false,
        shortcutIntegrated: Boolean = true,
        candidateTabVisible: Boolean = true,
        emitSelectionOnCommit: Boolean = true,
        coalesceBatchEdits: Boolean = true,
    ): Harness {
        val themedCtx = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        AppPreference.init(themedCtx)
        val editText = EditText(themedCtx)
        lateinit var serviceRef: IMEService
        val ic = RecordingEditTextConnection(editText, emitSelectionOnCommit, coalesceBatchEdits) { oldSel, newSel, compStart, compEnd ->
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
            // These tests supply their own candidates. Avoid starting the native model on the host JVM.
            ReflectionHelpers.setField(it, "candidateRerankerInstance", CandidateReranker.NO_OP)
            it.zenzRuntimeClient = mock()
            it.userDictionaryRepository = mock()
            it.userTemplateRepository = mock()
            it.learnRepository = mock()
            it.ngWordRepository = mock()
            ReflectionHelpers.setField(it, "isLearnDictionaryMode", false)
            ReflectionHelpers.setField(it, "isUserTemplateEnable", false)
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
            ReflectionHelpers.setField(it, "candidateTabVisibility", candidateTabVisible)
            ReflectionHelpers.setField(it, "shortcutTollbarVisibility", true)
            ReflectionHelpers.setField(it, "shortcutToolbarIntegratedInSuggestion", shortcutIntegrated)
            ReflectionHelpers.setField(it, "candidateFullscreenButtonVisibility", true)
            ReflectionHelpers.setField(it, "isKeyboardFloatingMode", floatingMode)
            ReflectionHelpers.setField(it, "isInputViewActive", true)
            ReflectionHelpers.setField(it, "bunsetsuSeparation", true)
            ReflectionHelpers.setField(it, "bunsetsuCursorMove", true)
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
            runCatching { ReflectionHelpers.callInstanceMethod<Unit>(service, "clearZeroQueryRetentionGrace") }
            runCatching { ReflectionHelpers.callInstanceMethod<Unit>(service, "resetCustomToggleState") }
            listOf("scope", "ioScope").forEach { field ->
                runCatching { ReflectionHelpers.getField<CoroutineScope>(service, field).cancel() }
            }
        }

        return Harness(service, editText, ic, container, mainBinding, floatingBinding, adapter, collectorJob)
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

    private fun tailRef(service: IMEService): AtomicReference<String> =
        ReflectionHelpers.getField(service, "stringInTail")

    private fun isHenkanRef(service: IMEService): AtomicBoolean =
        ReflectionHelpers.getField(service, "isHenkan")

    private fun coordinator(service: IMEService): CandidateRefreshCoordinator =
        ReflectionHelpers.getField(service, "candidateRefreshCoordinator")

    private fun candidate(string: String, readingLength: Int = string.length, score: Int = 100): Candidate =
        Candidate(string = string, type = 1, length = readingLength.toUByte(), score = score, yomi = string)

    private fun publishCandidates(service: IMEService, reading: String, vararg texts: String): List<Candidate> {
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
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        return candidates
    }

    private fun seedBunsetsuSession(
        harness: Harness,
        tailText: String = "",
    ): Pair<IMEService.BunsetsuConversionSession, List<Candidate>> {
        val seg1Candidates = listOf(
            candidate("今日は", readingLength = 4, score = 100),
            candidate("京は", readingLength = 4, score = 200),
        )
        val seg2Candidates = listOf(
            candidate("いい", readingLength = 2, score = 100),
            candidate("良い", readingLength = 2, score = 200),
        )
        val seg3Candidates = listOf(
            candidate("天気", readingLength = 3, score = 100),
            candidate("転機", readingLength = 3, score = 200),
        )
        val segments = listOf(
            BunsetsuSegmentState("きょうは", "今日は", seg1Candidates, selectedIndex = 0, hasConvertedDisplay = true, candidatesLoaded = true),
            BunsetsuSegmentState("いい", "いい", seg2Candidates, selectedIndex = 0, hasConvertedDisplay = true, candidatesLoaded = true),
            BunsetsuSegmentState("てんき", "天気", seg3Candidates, selectedIndex = 0, hasConvertedDisplay = true, candidatesLoaded = true),
        )
        val rawInput = "きょうはいいてんき$tailText"
        val session = IMEService.BunsetsuConversionSession(
            rawInput = rawInput,
            conversionInput = "きょうはいいてんき",
            segments = segments,
            generation = 1L,
            conversionSnapshot = null,
            tailText = tailText,
            focusedIndex = 0,
            splitPatterns = listOf(listOf(4, 6)),
            activeSplitPatternIndex = 0,
        )
        inputFlow(harness.service).value = "きょうはいいてんき"
        publishCandidates(harness.service, "きょうはいいてんき", "今日はいい天気", "きょうはいいてんき")
        layoutHost(harness.container)

        isHenkanRef(harness.service).set(true)
        ReflectionHelpers.setField(harness.service, "henkanPressedWithBunsetsuDetect", true)
        ReflectionHelpers.setField(harness.service, "bunsetusMultipleDetect", true)
        ReflectionHelpers.setField(harness.service, "bunsetsuSessionGeneration", 1L)
        ReflectionHelpers.setField(harness.service, "bunsetsuConversionSession", session)
        ReflectionHelpers.callInstanceMethod<Unit>(
            harness.service,
            "renderBunsetsuConversionSession",
            ClassParameter.from(MainLayoutBinding::class.java, harness.mainBinding),
            ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, harness.floatingBinding),
        )
        layoutHost(harness.container)
        return session to seg1Candidates
    }

    @Test
    fun bunsetsuCursorMoveTapCommitRetainsRowWithoutBlankOrShortcutFlashAcrossSurfaces() {
        data class SurfaceConfig(
            val label: String,
            val candidateColumns: String,
            val floatingMode: Boolean,
            val shortcutIntegrated: Boolean,
            val verticalFloatingSurface: Boolean,
            val coalesceBatchEdits: Boolean = true,
        )
        val configs = listOf(
            SurfaceConfig("docked-1row-integrated", "1", false, true, false, coalesceBatchEdits = true),
            SurfaceConfig("docked-1row-non-coalescing-editor", "1", false, true, false, coalesceBatchEdits = false),
            SurfaceConfig("docked-1row-separate", "1", false, false, false),
            SurfaceConfig("docked-2row-integrated", "2", false, true, false),
            SurfaceConfig("floating-keyboard", "1", true, true, false),
            SurfaceConfig("floating-vertical-panel", "1", false, true, true),
        )
        for (cfg in configs) {
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val harness = createHarness(
                    activity = controller.get(),
                    liveConversion = false,
                    flickOnly = true,
                    candidateColumns = cfg.candidateColumns,
                    floatingMode = cfg.floatingMode,
                    shortcutIntegrated = cfg.shortcutIntegrated,
                    candidateTabVisible = true,
                    coalesceBatchEdits = cfg.coalesceBatchEdits,
                )
                if (cfg.verticalFloatingSurface) {
                    val surfaceHost = mock(CandidateSurfaceHost::class.java)
                    doReturn(true).`when`(surfaceHost).attached
                    ReflectionHelpers.setField(harness.service, "candidateSurfaceHost", surfaceHost)
                }

                val (_, seg1Candidates) = seedBunsetsuSession(harness)
                val layoutManagerBeforeTap = harness.mainBinding.suggestionRecyclerView.layoutManager
                val button = harness.floatingBinding?.suggestionVisibility ?: harness.mainBinding.suggestionVisibility
                val recorder = StripFlickerRecorder(harness.adapter)
                harness.adapter.registerAdapterDataObserver(recorder)

                // User taps the first segment candidate in conversion mode -> next word enters composingText.
                ReflectionHelpers.callInstanceMethod<Unit>(
                    harness.service,
                    "setCandidateClick",
                    ClassParameter.from(Candidate::class.java, seg1Candidates[0]),
                    ClassParameter.from(String::class.java, inputFlow(harness.service).value),
                    ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
                    ClassParameter.from(Int::class.javaPrimitiveType, 0),
                    ClassParameter.from(List::class.java, seg1Candidates),
                )
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))

                assertEquals("${cfg.label}: next reading must enter inputString", "いいてんき", inputFlow(harness.service).value)
                assertFalse("${cfg.label}: strip must never flash 0 items (blank)", recorder.sawZeroItems)
                assertFalse("${cfg.label}: strip must never flash shortcut items", recorder.sawShortcutItem)
                assertTrue("${cfg.label}: strip must retain candidates read-only", harness.adapter.showingRetainedCandidates)
                assertTrue("${cfg.label}: clickable suggestions must be revoked while awaiting", harness.adapter.suggestions.isEmpty())
                assertTrue("${cfg.label}: candidate tab must remain visible", harness.mainBinding.candidateTabLayout.isVisible)
                if (!cfg.verticalFloatingSurface) {
                    assertTrue("${cfg.label}: fullscreen expand arrow must stay visible", button.isVisible)
                    assertFalse("${cfg.label}: fullscreen expand arrow must be disabled while awaiting", button.isEnabled)
                } else {
                    assertSame(
                        "${cfg.label}: floating vertical panel LayoutManager must not recreate",
                        layoutManagerBeforeTap,
                        harness.mainBinding.suggestionRecyclerView.layoutManager,
                    )
                }

                // New candidates for next reading swap in atomically and restore interaction.
                publishCandidates(harness.service, "いいてんき", "いい天気", "良い天気")
                layoutHost(harness.container)
                assertFalse("${cfg.label}: retained state ends on publish", harness.adapter.showingRetainedCandidates)
                assertEquals(2, harness.adapter.suggestions.size)
                if (!cfg.verticalFloatingSurface) {
                    assertTrue(button.isVisible && button.isEnabled)
                }
                harness.adapter.unregisterAdapterDataObserver(recorder)
            }
        }
    }

    @Test
    fun bunsetsuCursorMoveTapCommitWithRemainingTailPreventsStaleTapWithoutFlashingBlank() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(activity = controller.get(), liveConversion = false)
            val (_, seg1Candidates) = seedBunsetsuSession(harness, tailText = "ですね")
            val recorder = StripFlickerRecorder(harness.adapter)
            harness.adapter.registerAdapterDataObserver(recorder)

            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "setCandidateClick",
                ClassParameter.from(Candidate::class.java, seg1Candidates[0]),
                ClassParameter.from(String::class.java, inputFlow(harness.service).value),
                ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
                ClassParameter.from(Int::class.javaPrimitiveType, 0),
                ClassParameter.from(List::class.java, seg1Candidates),
            )
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))

            assertEquals("いいてんき", inputFlow(harness.service).value)
            assertEquals("ですね", tailRef(harness.service).get())
            assertFalse("Must never flash blank when tail remains", recorder.sawZeroItems)
            assertFalse("Must never flash shortcuts when tail remains", recorder.sawShortcutItem)
            assertTrue("Adapter keeps visible items until new candidates arrive", harness.adapter.itemCount > 0)
            assertTrue("Adapter must retain row read-only even when tail remains", harness.adapter.showingRetainedCandidates)
            assertTrue("Clickable suggestions must be revoked even when tail remains", harness.adapter.suggestions.isEmpty())
            assertTrue("Fullscreen arrow must remain visible", harness.mainBinding.suggestionVisibility.isVisible)
            assertFalse("Fullscreen arrow must be disabled while awaiting with tail", harness.mainBinding.suggestionVisibility.isEnabled)
            val staleClicks = mutableListOf<String>()
            harness.adapter.setOnItemClickListener { item, _ -> staleClicks += item.string }
            harness.mainBinding.suggestionRecyclerView.findViewHolderForAdapterPosition(0)?.itemView?.performClick()
            assertTrue("Tapping retained row while tail remains must not dispatch stale click", staleClicks.isEmpty())

            publishCandidates(harness.service, "いいてんき", "いい天気")
            layoutHost(harness.container)
            assertEquals("いい天気", harness.adapter.suggestions.first().string)
            harness.adapter.unregisterAdapterDataObserver(recorder)
        }
    }

    @Test
    fun failedRefreshAfterPartialCommitWithTailReleasesReadOnlyRow() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(activity = controller.get(), liveConversion = false)
            val (_, candidates) = seedBunsetsuSession(harness, tailText = "ですね")
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "setCandidateClick",
                ClassParameter.from(Candidate::class.java, candidates.first()),
                ClassParameter.from(String::class.java, inputFlow(harness.service).value),
                ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
                ClassParameter.from(Int::class.javaPrimitiveType, 0),
                ClassParameter.from(List::class.java, candidates),
            )
            layoutHost(harness.container)
            assertTrue(harness.adapter.showingRetainedCandidates)
            val request = coordinator(harness.service).requests.value
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "restoreRawComposingTextAfterCandidateFailure",
                ClassParameter.from(request.javaClass, request),
            )
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            assertEquals("いいてんき", inputFlow(harness.service).value)
            assertEquals("ですね", tailRef(harness.service).get())
            assertFalse(harness.adapter.showingRetainedCandidates)
            assertTrue(harness.adapter.suggestions.isEmpty())
        }
    }

    @Test
    fun bunsetsuCursorMoveEnterCommitWithTailAndCancelRetainRowWithoutFlashing() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(activity = controller.get(), liveConversion = false)
            seedBunsetsuSession(harness, tailText = "ですね")
            val recorder = StripFlickerRecorder(harness.adapter)
            harness.adapter.registerAdapterDataObserver(recorder)

            // 1. Enter commit in bunsetsu mode with remaining tailText promotes tail without blank/shortcut flash.
            val committed = ReflectionHelpers.callInstanceMethod<Boolean>(harness.service, "commitBunsetsuConversionSession")
            assertTrue(committed)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
            assertEquals("ですね", inputFlow(harness.service).value)
            assertEquals("", tailRef(harness.service).get())
            assertFalse("Enter commit with tail must not flash blank", recorder.sawZeroItems)
            assertFalse("Enter commit with tail must not flash shortcuts", recorder.sawShortcutItem)
            assertTrue(harness.adapter.showingRetainedCandidates)

            publishCandidates(harness.service, "ですね", "ですね", "デスネ")
            layoutHost(harness.container)

            // 2. Cancelling a bunsetsu session back to rawInput retains row without flashing blank/shortcuts.
            seedBunsetsuSession(harness)
            recorder.sawZeroItems = false
            recorder.sawShortcutItem = false
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "restoreRawInputFromBunsetsuSession",
                ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            )
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
            assertEquals("きょうはいいてんき", inputFlow(harness.service).value)
            assertFalse("Bunsetsu cancel must not flash blank", recorder.sawZeroItems)
            assertFalse("Bunsetsu cancel must not flash shortcuts", recorder.sawShortcutItem)
            assertTrue(harness.adapter.showingRetainedCandidates)
            harness.adapter.unregisterAdapterDataObserver(recorder)
        }
    }

    @Test
    fun nonBunsetsuTailSplitTapCommitNeverEmitsIdleOrFlashesTabOrShortcuts() {
        for (multipleDetect in listOf(false, true)) {
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val harness = createHarness(
                    activity = controller.get(),
                    liveConversion = false,
                    candidateTabVisible = true,
                    shortcutIntegrated = true,
                    emitSelectionOnCommit = false,
                )
                ReflectionHelpers.setField(harness.service, "bunsetsuCursorMove", false)
                ReflectionHelpers.setField(harness.service, "bunsetusMultipleDetect", multipleDetect)

                inputFlow(harness.service).value = "きょうは"
                tailRef(harness.service).set("いいてんき")
                val headCandidates = publishCandidates(harness.service, "きょうは", "今日は", "京は")
                layoutHost(harness.container)
                isHenkanRef(harness.service).set(true)
                ReflectionHelpers.setField(harness.service, "suggestionClickNum", 1)

                val recorder = StripFlickerRecorder(harness.adapter)
                harness.adapter.registerAdapterDataObserver(recorder)

                // Step 1: User taps split candidate; editor selection callback has not arrived yet.
                ReflectionHelpers.callInstanceMethod<Unit>(
                    harness.service,
                    "setCandidateClick",
                    ClassParameter.from(Candidate::class.java, headCandidates[0]),
                    ClassParameter.from(String::class.java, "きょうは"),
                    ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
                    ClassParameter.from(Int::class.javaPrimitiveType, 0),
                    ClassParameter.from(List::class.java, headCandidates),
                )
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))

                assertEquals(
                    "multipleDetect=$multipleDetect: must never emit Idle while tail promotion is pending",
                    CandidateShowFlag.Updating,
                    coordinator(harness.service).requests.value.flag,
                )
                assertTrue(
                    "multipleDetect=$multipleDetect: candidate tab must stay visible during tail promotion",
                    harness.mainBinding.candidateTabLayout.isVisible,
                )
                assertFalse("Must not flash blank before onUpdateSelection", recorder.sawZeroItems)
                assertFalse("Must not flash shortcuts before onUpdateSelection", recorder.sawShortcutItem)

                // Step 2: Editor reports selection update -> promotes stringInTail to inputString.
                harness.connection.emitDelayedSelectionUpdate()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))

                assertEquals("いいてんき", inputFlow(harness.service).value)
                assertEquals("", tailRef(harness.service).get())
                assertFalse("Must not flash blank on tail promotion", recorder.sawZeroItems)
                assertFalse("Must not flash shortcuts on tail promotion", recorder.sawShortcutItem)
                assertTrue("Retained row stays read-only until promoted tail candidates arrive", harness.adapter.showingRetainedCandidates)
                assertTrue(harness.adapter.suggestions.isEmpty())

                publishCandidates(harness.service, "いいてんき", "いい天気")
                layoutHost(harness.container)
                assertFalse(harness.adapter.showingRetainedCandidates)
                assertEquals("いい天気", harness.adapter.suggestions.first().string)
                harness.adapter.unregisterAdapterDataObserver(recorder)
            }
        }
    }

    @Test
    fun bunsetsuEditBarStaysVisibleButReadOnlyWhileTypingUntilResultsOrFailure() {
        for (live in listOf(false, true)) for (separate in listOf(false, true)) {
            val mode = "live=$live, separate=$separate"
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val harness = createHarness(controller.get(), liveConversion = live)
                val service = harness.service
                ReflectionHelpers.setField(service, "bunsetsuSeparation", separate)
                ReflectionHelpers.setField(
                    service, "bunsetsuEditBarConfig",
                    BunsetsuEditBarConfig(enabled = true, hideCandidatesUntilFocus = false),
                )
                val session = ReflectionHelpers.getField<BunsetsuEditBarSessionController>(
                    service, "bunsetsuEditBarController",
                )
                val bar = harness.mainBinding.bunsetsuEditBarContainer
                val input = inputFlow(service)
                fun publish(surface: String) {
                    val reading = input.value
                    session.updateFromConversion(reading, listOf(BunsetsuSegmentState(reading, surface)), null)
                    publishCandidates(service, reading, surface, reading)
                    layoutHost(harness.container)
                }

                input.value = "き"
                publish("木")
                assertTrue(mode, bar.isShown && bar.height > 0)
                val originalHeight = bar.height
                input.value = "きょう"
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
                layoutHost(harness.container)
                assertTrue("$mode: bar disappeared while awaiting candidates", bar.isShown)
                assertEquals(mode, originalHeight, bar.height)
                assertTrue(mode, harness.mainBinding.suggestionRecyclerView.isShown)
                assertTrue(mode, harness.adapter.showingRetainedCandidates)

                val beforeTap = harness.editText.text.toString()
                val oldSegment = bar.context.getString(R.string.bunsetsu_edit_bar_segment_cd, "木", "き")
                bar.allViews.single { it.contentDescription == oldSegment }.performClick()
                assertEquals(mode, -1, session.currentState().focusedIndex)
                bar.findViewById<View>(R.id.bunsetsu_bar_confirm_button).performClick()
                assertEquals(mode, "きょう", input.value)
                assertEquals(mode, beforeTap, harness.editText.text.toString())

                publish("今日")
                val newSegment = bar.context.getString(R.string.bunsetsu_edit_bar_segment_cd, "今日", "きょう")
                assertTrue(mode, bar.allViews.any { it.isShown && it.contentDescription == newSegment })
                assertFalse(mode, harness.adapter.showingRetainedCandidates)

                input.value = "きょうは"
                layoutHost(harness.container)
                assertTrue(mode, bar.isShown)
                val request = coordinator(service).requests.value
                ReflectionHelpers.callInstanceMethod<Unit>(
                    service, "restoreRawComposingTextAfterCandidateFailure",
                    ClassParameter.from(request.javaClass, request),
                )
                layoutHost(harness.container)
                assertFalse("$mode: stale bar after refresh failure", bar.isVisible)
            }
        }
    }

    @Test
    fun floatingBunsetsuEditBarKeepsKeyboardHeightRejectsStaleTapsAndDetaches() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(controller.get())
            val service = harness.service
            val binding = harness.mainBinding
            val input = inputFlow(service)
            val session = ReflectionHelpers.getField<BunsetsuEditBarSessionController>(
                service, "bunsetsuEditBarController",
            )
            fun display(config: BunsetsuEditBarConfig) {
                ReflectionHelpers.setField(service, "bunsetsuEditBarConfig", config)
                ReflectionHelpers.callInstanceMethod<Unit>(service, "refreshBunsetsuEditBarAppearanceAndLayout")
                layoutHost(harness.container)
            }

            input.value = "き"
            publishCandidates(service, "き", "木", "き")
            display(BunsetsuEditBarConfig())
            val heightWithoutBar = binding.root.height
            PreferenceManager.getDefaultSharedPreferences(service).edit()
                .putBoolean(ComposingGuideSettings.TEXT_ENABLED, true).apply()
            val integrated = BunsetsuEditBarConfig(enabled = true, textSizeSp = 24)
            display(integrated)
            fun guideExclusion() = ReflectionHelpers.callInstanceMethod<Rect?>(service, "bunsetsuEditBarBounds")
            val beforeFirstSegment = requireNotNull(guideExclusion())
            val guideHostHeight = harness.container.layoutParams.height
            assertEquals(heightWithoutBar, binding.root.height)
            assertTrue(guideHostHeight > heightWithoutBar)

            session.updateFromConversion("き", listOf(BunsetsuSegmentState("き", "木")), null)
            val floating = integrated.copy(floating = true)
            display(floating)
            val panel = ReflectionHelpers.getField<BunsetsuEditBarWindow>(service, "bunsetsuBarWindow")
            assertTrue(panel.bar.isAttachedToWindow)
            assertFalse(binding.bunsetsuEditBarContainer.isVisible)
            assertTrue(binding.suggestionRecyclerView.isShown)
            assertEquals(heightWithoutBar, binding.root.height)

            display(integrated)
            assertEquals(guideHostHeight, harness.container.layoutParams.height)
            assertEquals(beforeFirstSegment, guideExclusion())
            assertFalse(panel.isShowing)
            assertNull(panel.bar.parent)
            assertTrue(binding.bunsetsuEditBarContainer.isShown)
            assertTrue(binding.root.height > heightWithoutBar)

            display(floating)
            assertEquals(heightWithoutBar, binding.root.height)
            input.value = "きょう"
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
            assertTrue(panel.bar.isShown)
            assertFalse(panel.bar.isEnabled)
            val beforeTap = harness.editText.text.toString()
            val oldLabel = service.getString(R.string.bunsetsu_edit_bar_segment_cd, "木", "き")
            panel.bar.allViews.single { it.contentDescription == oldLabel }.performClick()
            panel.bar.findViewById<View>(R.id.bunsetsu_bar_confirm_button).performClick()
            assertEquals(-1, session.currentState().focusedIndex)
            assertEquals("きょう", input.value)
            assertEquals(beforeTap, harness.editText.text.toString())

            session.updateFromConversion("きょう", listOf(BunsetsuSegmentState("きょう", "今日")), null)
            publishCandidates(service, "きょう", "今日", "きょう")
            layoutHost(harness.container)
            assertTrue(panel.bar.isShown && panel.bar.isEnabled)
            doReturn(mock(android.app.Dialog::class.java)).`when`(service).getWindow()
            service.onWindowHidden()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(panel.isShowing)
            assertNull(panel.bar.parent)
        }
    }

    @Test
    fun bunsetsuEditBarCandidateTapUpdatesOnlyTheFocusedSegmentAndRestoresItsSelection() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(controller.get(), liveConversion = true, candidateTabVisible = false)
            val service = harness.service
            val binding = harness.mainBinding
            ReflectionHelpers.setField(service, "isVibration", false)
            ReflectionHelpers.setField(service, "bunsetsuSeparation", false)
            ReflectionHelpers.setField(
                service, "bunsetsuEditBarConfig", BunsetsuEditBarConfig(enabled = true, tapToSplit = false),
            )
            // Install the actual strip listener. Calling setCandidateClick directly bypasses its stale-input check.
            ReflectionHelpers.callInstanceMethod<Unit>(
                service, "setSuggestionRecyclerView",
                ClassParameter.from(MainLayoutBinding::class.java, binding),
                ClassParameter.from(FlexboxLayoutManager::class.java, FlexboxLayoutManager(controller.get())),
            )
            val session = ReflectionHelpers.getField<BunsetsuEditBarSessionController>(
                service, "bunsetsuEditBarController",
            )
            fun segment(reading: String, text: String) = BunsetsuSegmentState(
                reading, text, listOf(candidate(text, reading.length), candidate(reading)),
                hasConvertedDisplay = true, candidatesLoaded = true,
            )
            val first = segment("にげながら", "逃げながら")
            val second = segment("めざ", "メザ")
            val reading = first.reading + second.reading
            inputFlow(service).value = reading
            session.updateFromConversion(reading, listOf(first, second), null)
            val whole = publishCandidates(service, reading, "逃げながら目指す", reading)
            ReflectionHelpers.setField(
                service, "latestBunsetsuConversionSnapshot", BunsetsuConversionSnapshot(reading, whole, emptyMap()),
            )
            layoutHost(harness.container)

            fun tapSegment(segment: BunsetsuSegmentState, text: String = segment.displayText) {
                val bar = binding.bunsetsuEditBarContainer
                val label = bar.context.getString(R.string.bunsetsu_edit_bar_segment_cd, text, segment.reading)
                assertTrue(bar.allViews.filterIsInstance<TextView>().any {
                    it.isShown && it.text.toString() == segment.reading
                })
                assertTrue(bar.allViews.single { it.contentDescription == label }.performClick())
                layoutHost(harness.container)
                val expected = if (session.currentState().focusedIndex < 0) whole else segment.candidates
                assertEquals(expected, harness.adapter.suggestions)
            }
            fun candidateView(index: Int) =
                requireNotNull(binding.suggestionRecyclerView.findViewHolderForAdapterPosition(index)).itemView
            fun candidateColor(index: Int): Int {
                val drawable = requireNotNull(candidateView(index).background).current as GradientDrawable
                return requireNotNull(drawable.color).defaultColor
            }

            tapSegment(first)
            tapSegment(first)
            assertEquals(-1, session.currentState().focusedIndex)
            assertEquals("逃げながら目指す", harness.editText.text.toString())
            assertFalse(candidateView(0).isSelected)
            tapSegment(first)
            assertTrue(candidateView(1).performClick())
            layoutHost(harness.container)
            candidateView(1).isPressed = false
            assertTrue(candidateView(1).isSelected)
            assertFalse(candidateView(0).isSelected)
            val selectedColor = candidateColor(1)
            assertNotEquals(candidateColor(0), selectedColor)
            assertEquals("にげながらメザ", harness.editText.text.toString())
            assertEquals(1, session.currentState().segments[0].state.selectedIndex)
            assertEquals(0, session.currentState().segments[1].state.selectedIndex)
            assertEquals(reading, inputFlow(service).value)

            tapSegment(first, "にげながら")
            assertEquals(-1, session.currentState().focusedIndex)
            assertEquals("にげながらメザ", harness.editText.text.toString())
            assertFalse(candidateView(1).isSelected)
            tapSegment(second)
            tapSegment(first, "にげながら")
            assertTrue(candidateView(1).isSelected)
            assertEquals(selectedColor, candidateColor(1))
            assertTrue(candidateView(0).performClick())
            assertEquals("逃げながらメザ", harness.editText.text.toString())
            assertEquals(0, session.currentState().segments[0].state.selectedIndex)

            // Drag the boundary one kana left. Only conversion results are supplied by the test.
            val converter = mock(KanaKanjiConversionSession::class.java)
            runBlocking {
                whenever(converter.query(any())).thenAnswer {
                    val query = it.getArgument<KanaKanjiQueryRequest>(0).input
                    KanaKanjiQueryResult(when (query) {
                        "にげなが" -> listOf(candidate("逃げなが"), candidate("逃げ名が"))
                        "らめざ" -> listOf(candidate("ラメ座"))
                        else -> error("Unexpected segment: $query")
                    })
                }
            }
            ReflectionHelpers.setField(service, "kanaKanjiConversionSession", converter)
            ReflectionHelpers.getField<CompletableDeferred<KanaKanjiEngine>>(service, "kanaKanjiEngineReady")
                .complete(mock(KanaKanjiEngine::class.java))
            ReflectionHelpers.getField<ExecutorCoroutineDispatcher>(service, "kanaKanjiConversionDispatcher").close()
            ReflectionHelpers.setField(
                service, "kanaKanjiConversionDispatcher", Executor { it.run() }.asCoroutineDispatcher(),
            )
            layoutHost(harness.container)
            val bar = binding.bunsetsuEditBarContainer
            val label = bar.context.getString(R.string.bunsetsu_edit_bar_boundary_cd, "逃げながら", "メザ")
            val boundary = bar.allViews.single { it.contentDescription == label }
            val start = SystemClock.uptimeMillis()
            val step = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, boundary.resources.displayMetrics)
            fun touch(action: Int, x: Float) {
                val event = MotionEvent.obtain(start, start, action, x, 10f, 0)
                try { boundary.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN, step)
            touch(MotionEvent.ACTION_MOVE, 0f)
            touch(MotionEvent.ACTION_UP, 0f)
            layoutHost(harness.container)
            assertEquals("にげなが", session.currentState().focusedSegment?.reading)
            assertEquals(listOf("逃げなが", "逃げ名が"), harness.adapter.suggestions.map { it.string })
            assertTrue(candidateView(0).isSelected)
            assertEquals(selectedColor, candidateColor(0))
            assertEquals("逃げながラメ座", harness.editText.text.toString())
            assertTrue(candidateView(1).performClick())
            assertEquals("逃げ名がラメ座", harness.editText.text.toString())
            assertEquals(reading, inputFlow(service).value)
        }
    }

    @Test
    fun normalTypingBackspaceAndLiveConversionPreviewNeverFlashAcrossModesAndSettings() {
        data class TypingConfig(
            val liveConversion: Boolean,
            val flickOnly: Boolean,
            val shortcutIntegrated: Boolean,
            val candidateColumns: String,
        )
        val configs = listOf(
            TypingConfig(false, true, true, "1"),
            TypingConfig(false, true, false, "1"),
            TypingConfig(false, false, true, "2"),
            TypingConfig(true, true, true, "1"),
            TypingConfig(true, true, false, "2"),
            TypingConfig(true, false, true, "2"),
        )
        for (cfg in configs) {
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val harness = createHarness(
                    activity = controller.get(),
                    liveConversion = cfg.liveConversion,
                    flickOnly = cfg.flickOnly,
                    shortcutIntegrated = cfg.shortcutIntegrated,
                    candidateColumns = cfg.candidateColumns,
                )
                inputFlow(harness.service).value = "き"
                publishCandidates(harness.service, "き", "木", "気")
                layoutHost(harness.container)

                val recorder = StripFlickerRecorder(harness.adapter)
                harness.adapter.registerAdapterDataObserver(recorder)
                val clicks = mutableListOf<String>()
                harness.adapter.setOnItemClickListener { item, _ -> clicks += item.string }

                // Extend reading -> retain row read-only without flashing blank or shortcuts.
                inputFlow(harness.service).value = "きょう"
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
                assertTrue("$cfg: must retain row on typing", harness.adapter.showingRetainedCandidates)
                assertFalse("$cfg: must not flash blank on typing", recorder.sawZeroItems)
                assertFalse("$cfg: must not flash shortcuts on typing", recorder.sawShortcutItem)

                // Live conversion preview write before candidate list arrives must NOT self-destruct retained row.
                if (cfg.liveConversion) {
                    ReflectionHelpers.callInstanceMethod<Unit>(
                        harness.service,
                        "applyFirstSuggestion",
                        ClassParameter.from(Candidate::class.java, candidate("今日", readingLength = 3)),
                    )
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                    assertTrue("$cfg: live preview write must keep retained row", harness.adapter.showingRetainedCandidates)
                    assertFalse("$cfg: live preview write must not flash shortcuts", recorder.sawShortcutItem)
                }

                publishCandidates(harness.service, "きょう", "今日", "京")
                layoutHost(harness.container)

                // Backspace to shorter reading -> retain row read-only without flashing blank or shortcuts.
                inputFlow(harness.service).value = "きょ"
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
                assertTrue("$cfg: must retain row on backspace", harness.adapter.showingRetainedCandidates)
                assertFalse("$cfg: must not flash blank on backspace", recorder.sawZeroItems)
                assertFalse("$cfg: must not flash shortcuts on backspace", recorder.sawShortcutItem)

                // Tapping retained holder must not invoke click listener.
                harness.mainBinding.suggestionRecyclerView.findViewHolderForAdapterPosition(0)?.itemView?.performClick()
                assertTrue("$cfg: clicks must be blocked on retained row", clicks.isEmpty())

                harness.adapter.unregisterAdapterDataObserver(recorder)
            }
        }
    }

    @Test
    fun forwardDeleteInCompositionAndTextMacroWithTailNeverFlashIdleOrEmpty() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(activity = controller.get(), liveConversion = false)
            inputFlow(harness.service).value = "きょうは"
            tailRef(harness.service).set("あめ")
            publishCandidates(harness.service, "きょうは", "今日は", "京は")
            layoutHost(harness.container)

            val recorder = StripFlickerRecorder(harness.adapter)
            harness.adapter.registerAdapterDataObserver(recorder)

            // 1. Forward delete one grapheme from tail while beforeInput is non-empty.
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "deleteAfterCursorInComposition",
                ClassParameter.from(String::class.java, "きょうは"),
                ClassParameter.from(String::class.java, "あめ"),
            )
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
            assertEquals("きょうは", inputFlow(harness.service).value)
            assertEquals("め", tailRef(harness.service).get())
            assertEquals(CandidateShowFlag.Updating, coordinator(harness.service).requests.value.flag)
            assertFalse("Forward delete in composition must not flash blank", recorder.sawZeroItems)
            assertFalse("Forward delete in composition must not flash shortcuts", recorder.sawShortcutItem)

            // 2. Text macro commit with remaining tail promotes tail without emitting Idle or blank flash.
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "commitExpandedTextMacro",
                ClassParameter.from(android.view.inputmethod.InputConnection::class.java, harness.connection),
                ClassParameter.from(ExpandedMacro::class.java, ExpandedMacro("2026-12-26", "2026-12-26".length)),
                ClassParameter.from(String::class.java, "きょうは"),
            )
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
            assertEquals("め", inputFlow(harness.service).value)
            assertEquals("", tailRef(harness.service).get())
            assertEquals(CandidateShowFlag.Updating, coordinator(harness.service).requests.value.flag)
            assertFalse("Text macro commit with tail must not flash blank", recorder.sawZeroItems)
            assertFalse("Text macro commit with tail must not flash shortcuts", recorder.sawShortcutItem)
            assertTrue(harness.adapter.showingRetainedCandidates)
            harness.adapter.unregisterAdapterDataObserver(recorder)
        }
    }

    @Test
    fun zeroQueryPostCommitGraceTransitionsDirectlyWithoutShortcutFlashAndFallsBackCleanly() {
        for (normalStyle in listOf(false, true)) {
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val harness = createHarness(
                    activity = controller.get(),
                    liveConversion = false,
                    shortcutIntegrated = true,
                )
                ReflectionHelpers.setField(harness.service, "zeroQuerySuggestionPreference", true)
                ReflectionHelpers.setField(harness.service, "zeroQueryDisplayAsNormalCandidate", normalStyle)

                inputFlow(harness.service).value = "きょう"
                val candidates = publishCandidates(harness.service, "きょう", "今日", "京")
                layoutHost(harness.container)

                val recorder = StripFlickerRecorder(harness.adapter)
                harness.adapter.registerAdapterDataObserver(recorder)
                val clicks = mutableListOf<String>()
                harness.adapter.setOnItemClickListener { item, _ -> clicks += item.string }

                // Commit candidate with ZeroQuery enabled -> arms 48ms grace window (no shortcut flash!).
                ReflectionHelpers.callInstanceMethod<Unit>(
                    harness.service,
                    "commitCandidateWithZeroQuery",
                    ClassParameter.from(String::class.java, "今日"),
                    ClassParameter.from(String::class.java, "きょう"),
                    ClassParameter.from(Candidate::class.java, candidates[0]),
                )
                ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "resetFlagsSuggestionClick")
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))

                assertTrue("normalStyle=$normalStyle: grace must retain row read-only", harness.adapter.showingRetainedCandidates)
                assertTrue("normalStyle=$normalStyle: grace flag must be active", harness.adapter.retainedForPendingZeroQuery)
                assertFalse("normalStyle=$normalStyle: must not flash blank during ZeroQuery lookup", recorder.sawZeroItems)
                assertFalse("normalStyle=$normalStyle: must not flash shortcuts during ZeroQuery lookup", recorder.sawShortcutItem)
                assertTrue("normalStyle=$normalStyle: clicks must be blocked during grace", harness.adapter.suggestions.isEmpty())
                if (normalStyle) {
                    assertTrue(harness.mainBinding.suggestionVisibility.isVisible)
                    assertFalse(harness.mainBinding.suggestionVisibility.isEnabled)
                }

                // Simulated ZeroQuery result arrival swaps directly to ZeroQuerySuggestions with zero blank/shortcut flash.
                ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "clearZeroQueryRetentionGrace")
                ReflectionHelpers.setField(harness.service, "zeroQueryCandidates", listOf(candidate("は", 1), candidate("の", 1)))
                ReflectionHelpers.setField(harness.service, "zeroQueryVisible", true)
                ReflectionHelpers.callInstanceMethod<Unit>(
                    harness.service,
                    "refreshCandidateStripContent",
                    ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                    ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                    ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                )
                layoutHost(harness.container)

                assertFalse(harness.adapter.showingRetainedCandidates)
                assertFalse(harness.adapter.retainedForPendingZeroQuery)
                assertFalse("Must never flash blank on Candidates -> ZeroQuery", recorder.sawZeroItems)
                assertFalse("Must never flash shortcuts on Candidates -> ZeroQuery", recorder.sawShortcutItem)
                assertTrue(
                    ReflectionHelpers.getField<CandidateStripContent>(harness.service, "currentCandidateStripContent")
                        is CandidateStripContent.ZeroQuerySuggestions
                )

                // Typing 1st char while ZeroQuerySuggestions is displayed retains the row without flashing shortcuts.
                inputFlow(harness.service).value = "あ"
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                assertTrue("Typing from ZeroQuery must retain row read-only", harness.adapter.showingRetainedCandidates)
                assertFalse("Typing from ZeroQuery must not flash blank", recorder.sawZeroItems)
                assertFalse("Typing from ZeroQuery must not flash shortcuts", recorder.sawShortcutItem)

                // Commit again and let the 48ms grace timeout expire with no results -> falls back to shortcuts cleanly.
                publishCandidates(harness.service, "あ", "あ", "亜")
                layoutHost(harness.container)
                ReflectionHelpers.callInstanceMethod<Unit>(
                    harness.service,
                    "commitCandidateWithZeroQuery",
                    ClassParameter.from(String::class.java, "あ"),
                    ClassParameter.from(String::class.java, "あ"),
                    ClassParameter.from(Candidate::class.java, candidate("あ", 1)),
                )
                ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "resetFlagsSuggestionClick")
                assertTrue(harness.adapter.retainedForPendingZeroQuery)

                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(80))
                assertFalse("Grace timeout must release retained row", harness.adapter.showingRetainedCandidates)
                assertFalse("Grace timeout must clear zero-query flag", harness.adapter.retainedForPendingZeroQuery)
                assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, harness.adapter.getItemViewType(0))
                harness.adapter.unregisterAdapterDataObserver(recorder)
            }
        }
    }

    @Test
    fun zeroQuerySelectionActionsAndCustomLayoutPickerCommitSynchronouslyWithoutBlankGap() {
        val executor = QueuedExecutor()
        val adapter = SuggestionAdapter(executor)
        val recorder = StripFlickerRecorder(adapter)
        adapter.registerAdapterDataObserver(recorder)

        val emptyState = CandidateStripContent.EmptyState(
            showShortcutEntry = false,
            quickActions = QuickActionsState(false, false, false, false, "", ""),
            clipboardPreview = null,
            shortcutItems = listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI),
            showIntegratedShortcuts = true,
        )
        adapter.submitContent(emptyState)
        assertEquals(0, executor.pendingTaskCount)
        assertEquals(2, adapter.itemCount)

        recorder.sawZeroItems = false
        val zeroQuery = CandidateStripContent.ZeroQuerySuggestions(
            candidates = listOf(candidate("は"), candidate("の")),
            useNormalCandidateStyle = false,
            showToggle = true,
        )
        adapter.submitContent(zeroQuery)
        assertEquals(0, executor.pendingTaskCount)
        assertFalse("EmptyState -> ZeroQuery must never pass through 0 items", recorder.sawZeroItems)
        assertEquals(3, adapter.itemCount)

        val selectionActions = CandidateStripContent.SelectionActions(
            actions = listOf(candidate("翻訳"), candidate("要約")),
            showShortcutEntry = true,
        )
        adapter.submitContent(selectionActions)
        assertEquals(0, executor.pendingTaskCount)
        assertFalse("ZeroQuery -> SelectionActions must never pass through 0 items", recorder.sawZeroItems)
        assertEquals(3, adapter.itemCount)

        val picker = CandidateStripContent.CustomLayoutPicker(
            layouts = listOf(CustomKeyboardLayout(name = "Custom", columnCount = 5, rowCount = 4)),
        )
        adapter.submitContent(picker)
        assertEquals(0, executor.pendingTaskCount)
        assertFalse("SelectionActions -> CustomLayoutPicker must never pass through 0 items", recorder.sawZeroItems)
        assertEquals(1, adapter.itemCount)

        // Verify ZeroQuery click listeners are blocked while retained read-only.
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val list = RecyclerView(controller.get()).apply {
                layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
                itemAnimator = null
                this.adapter = adapter
            }
            controller.get().setContentView(list)
            val zeroQueryClicks = mutableListOf<String>()
            var closeClicks = 0
            adapter.setOnZeroQueryCandidateClickListener { zeroQueryClicks += it.string }
            adapter.setOnZeroQueryCloseClickListener { closeClicks++ }

            adapter.submitContent(zeroQuery, InlineSuggestionStripState())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            adapter.submitContent(
                CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS)),
                InlineSuggestionStripState(),
                keepRowWhileTyping = true,
            )
            assertTrue(adapter.showingRetainedCandidates)
            for (i in 0 until list.childCount) {
                list.getChildAt(i).performClick()
            }
            assertTrue("ZeroQuery candidate clicks must be blocked while retained", zeroQueryClicks.isEmpty())
            assertEquals("ZeroQuery close clicks must be blocked while retained", 0, closeClicks)
            list.adapter = null
        }

        adapter.unregisterAdapterDataObserver(recorder)
        adapter.release()
    }

    @Test
    fun physicalKeyboardFloatingWindowDoesNotDismissOnSplitOrPartialCommitAndDismissesOnFailure() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(activity = controller.get(), liveConversion = false)
            ReflectionHelpers.setField(harness.service, "bunsetsuCursorMove", false)
            ReflectionHelpers.getField<MutableSharedFlow<Boolean>>(harness.service, "_physicalKeyboardEnable").tryEmit(true)
            val popup = mock(PopupWindow::class.java)
            ReflectionHelpers.setField(harness.service, "floatingCandidateWindow", popup)
            ReflectionHelpers.setField(
                harness.service,
                "fullSuggestionsList",
                listOf(CandidateItem("今日はいい天気", 9.toUByte())),
            )
            ReflectionHelpers.setField(harness.service, "currentFloatingSuggestionsInput", "きょうはいいてんき")
            inputFlow(harness.service).value = "きょうはいいてんき"

            // 1. Splitting in physical keyboard mode marks floating candidates stale without dismissing popup.
            val splitApplied = ReflectionHelpers.callInstanceMethod<Boolean>(
                harness.service,
                "applyPhysicalBunsetsuSplit",
                ClassParameter.from(String::class.java, "きょうはいいてんき"),
                ClassParameter.from(List::class.java, listOf(4, 6)),
            )
            assertTrue(splitApplied)
            verify(popup, never()).dismiss()
            assertTrue(
                ReflectionHelpers.callInstanceMethod<Boolean>(
                    harness.service,
                    "isFloatingCandidatesStaleForInput",
                    ClassParameter.from(String::class.java, "きょうは"),
                )
            )

            // 2. Partial physical commit with remaining reading keeps popup open (stale) until next results arrive.
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "applyPhysicalCandidateCommit",
                ClassParameter.from(PhysicalCandidateCommit::class.java, PhysicalCandidateCommit("今日は", "いいてんき")),
                ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            )
            verify(popup, never()).dismiss()
            assertTrue(
                ReflectionHelpers.callInstanceMethod<Boolean>(
                    harness.service,
                    "isFloatingCandidatesStaleForInput",
                    ClassParameter.from(String::class.java, "いいてんき"),
                )
            )

            // 3. Candidate search failure dismisses the stale physical floating popup cleanly.
            val req = coordinator(harness.service).requests.value
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "restoreRawComposingTextAfterCandidateFailure",
                ClassParameter.from(req.javaClass, req),
            )
            shadowOf(Looper.getMainLooper()).idle()
            verify(popup).dismiss()
        }
    }

    @Test
    fun zeroQueryGraceTimerAndRetainedStateReleaseCleanlyWithoutMemoryLeaks() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(
                activity = controller.get(),
                liveConversion = false,
                shortcutIntegrated = true,
            )
            ReflectionHelpers.setField(harness.service, "zeroQuerySuggestionPreference", true)
            ReflectionHelpers.setField(harness.service, "zeroQueryDisplayAsNormalCandidate", true)

            inputFlow(harness.service).value = "きょう"
            val candidates = publishCandidates(harness.service, "きょう", "今日", "京")
            layoutHost(harness.container)

            // Arm the 48ms ZeroQuery grace fallback runnable on mainHandler.
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "commitCandidateWithZeroQuery",
                ClassParameter.from(String::class.java, "今日"),
                ClassParameter.from(String::class.java, "きょう"),
                ClassParameter.from(Candidate::class.java, candidates[0]),
            )
            ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "resetFlagsSuggestionClick")
            val mainHandler = ReflectionHelpers.getField<Handler>(harness.service, "mainHandler")
            val fallbackRunnable = ReflectionHelpers.getField<Runnable>(harness.service, "zeroQueryRetentionFallbackRunnable")
            assertTrue("Grace fallback callback must be queued on mainHandler", mainHandler.hasCallbacks(fallbackRunnable))
            assertTrue(ReflectionHelpers.getField<Boolean>(harness.service, "retainingStripForZeroQueryLookup"))

            // Window hide must immediately cancel callback and clear retention state without leaking.
            val fakeDialog = mock(android.app.Dialog::class.java)
            doReturn(fakeDialog).`when`(harness.service).getWindow()
            harness.service.onWindowHidden()
            shadowOf(Looper.getMainLooper()).idle()

            assertFalse("onWindowHidden must remove pending grace callback", mainHandler.hasCallbacks(fallbackRunnable))
            assertFalse(ReflectionHelpers.getField<Boolean>(harness.service, "retainingStripForZeroQueryLookup"))
            assertNull(ReflectionHelpers.getField<Any?>(harness.service, "pendingReadingRow"))
            assertFalse(ReflectionHelpers.getField<Boolean>(harness.service, "applyingLiveConversionComposingWrite"))

            // Re-arm and verify resetAllFlags + detach + release leave zero callbacks or attached view hooks.
            inputFlow(harness.service).value = "きょう"
            publishCandidates(harness.service, "きょう", "今日", "京")
            layoutHost(harness.container)
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "armZeroQueryRetentionGraceIfEligible",
                ClassParameter.from(String::class.java, "今日"),
                ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            )
            assertTrue(mainHandler.hasCallbacks(fallbackRunnable))

            val rvRef = WeakReference(harness.mainBinding.suggestionRecyclerView)
            ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "resetAllFlags")
            harness.mainBinding.suggestionRecyclerView.adapter = null
            harness.adapter.release()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

            assertFalse("resetAllFlags must remove pending grace callback", mainHandler.hasCallbacks(fallbackRunnable))
            assertFalse(ReflectionHelpers.getField<Boolean>(harness.service, "retainingStripForZeroQueryLookup"))
            assertFalse(harness.adapter.retainedForPendingZeroQuery)
            assertTrue(ReflectionHelpers.getField<Map<*, *>>(harness.adapter, "attachedRecyclerViews").isEmpty())
            assertTrue(ReflectionHelpers.getField<Map<*, *>>(harness.adapter, "stripTouchGuards").isEmpty())
            assertNotNull(rvRef.get())
        }
    }

    @Test
    fun cachedEnglishCorrectionKeepsOriginalsAndRespectsNgWordsGlideAndSavedOrder() = runBlocking {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val service = createHarness(controller.get(), mode = TenKeyQWERTYMode.TenKeyQWERTY).service
            val input = "hellp"
            val length = input.length.toUByte()
            val existing = Candidate("hello", CANDIDATE_TYPE_ENGLISH_CORRECTION, length, 100)
            val literal = Candidate(input, CANDIDATE_TYPE_ENGLISH, length, 200)
            val originals = listOf(existing, literal)
            val correction = Candidate("help", CANDIDATE_TYPE_KANA_TYPO_CORRECTION, length, Int.MIN_VALUE, yomi = "help")
            val dao = mock(CandidateOrderOverrideDao::class.java)
            whenever(dao.findByInputs(any())).thenReturn(listOf(
                CandidateOrderOverrideEntity(input = input, candidate = existing.string, rank = 1, createdAt = 0, updatedAt = 0)
            ))
            service.candidateOrderOverrideRepository = CandidateOrderOverrideRepository(dao)
            AppPreference.enable_joint_ime_reranker_preference = false
            AppPreference.candidate_order_override_enable_preference = false
            ReflectionHelpers.setField(service, "currentInputModeForSession", InputMode.ModeEnglish)
            ReflectionHelpers.setField(service, "enableTypoCorrectionQwertyEnglishKeyboardPreference", true)
            ReflectionHelpers.setField(service, "isNgWordEnable", true)
            val blocked = ReflectionHelpers.getField<MutableStateFlow<List<NgWord>>>(service, "_ngWordsList")
            service.englishEngine = mock()
            whenever(service.englishEngine.isDictionaryWarm(includeGrammar = false)).thenReturn(true)
            whenever(service.userDictionaryRepository.exactMatchesForConversion(input)).thenReturn(emptyList())
            val corrector = mock(QwertyTypoCorrector::class.java)
            whenever(corrector.isInitialized).thenReturn(true)
            whenever(corrector.correctEnglish(any(), any(), any(), any(), any(), any(), any())).thenReturn(
                QwertyEnTypoResult(input, "help", listOf("help"), "auto", 1f, passesExecuted = 1, latencyMs = 1)
            )
            ReflectionHelpers.setField(service, "qwertyEnTypoCorrectorInstance", corrector)
            inputFlow(service).value = input

            val update = IMEService::class.java.getDeclaredMethod(
                "updateDisplayedCandidates", String::class.java, List::class.java,
                CandidateRequestToken::class.java, kotlinx.coroutines.Deferred::class.java,
                Long::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Continuation::class.java,
            ).apply { isAccessible = true }
            suspend fun refresh(candidates: List<Candidate> = originals): List<Candidate> = requireNotNull(
                suspendCoroutineUninterceptedOrReturn<List<Candidate>?> { continuation ->
                    update.invoke(service, input, candidates, null, null, 0L, false, continuation)
                }
            )

            val enabled = CandidateRerankerProvider.isSupported
            val normal = if (enabled) listOf(correction) + originals else originals
            assertEquals(normal, refresh())
            assertEquals(normal, refresh())

            // A macro executes its body. Its label can also be a selectable dictionary or model result.
            for (label in listOf(existing.string, correction.string)) {
                val macro = Candidate(
                    string = label, type = CANDIDATE_TYPE_TEXT_MACRO, length = length,
                    score = Int.MIN_VALUE + 52, yomi = input, sourceId = 1L,
                )
                assertEquals("Macro named $label", listOf(macro) + normal, refresh(listOf(macro) + originals))
            }

            for (mode in NgWordMatchMode.entries) {
                blocked.value = listOf(NgWord(yomi = input, tango = correction.string, matchMode = mode))
                assertEquals(originals, refresh())
            }
            blocked.value = emptyList()
            assertEquals(normal, refresh())

            ReflectionHelpers.setField(service, "currentQwertyGlideCompositionText", input)
            assertEquals(originals, refresh())
            ReflectionHelpers.setField(service, "currentQwertyGlideCompositionText", null)
            assertEquals(normal, refresh())

            AppPreference.candidate_order_override_enable_preference = true
            val reordered = refresh()
            verify(corrector, times(if (enabled) 1 else 0))
                .correctEnglish(any(), any(), any(), any(), any(), any(), any())
            assertEquals(if (enabled) listOf(existing, correction, literal) else originals, reordered)
        }
    }

    @Test
    fun multiBunsetsuAutoSplitSkipsUnsplitFullTailCandidateFlash() = runBlocking {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(activity = controller.get(), liveConversion = false)
            ReflectionHelpers.setField(harness.service, "bunsetsuCursorMove", false)
            ReflectionHelpers.setField(harness.service, "bunsetsuSeparation", true)
            ReflectionHelpers.setField(harness.service, "bunsetusMultipleDetect", true)

            // Seed previous segment candidates before promoting the remaining multi-bunsetsu tail.
            inputFlow(harness.service).value = "きょうは"
            publishCandidates(harness.service, "きょうは", "今日は", "京は")
            layoutHost(harness.container)

            // Promote remaining reading "いいてんきですね" and mark split boundary at 5 ("いいてんき" | "ですね").
            inputFlow(harness.service).value = "いいてんきですね"
            ReflectionHelpers.setField(harness.service, "bunsetsuPositionList", listOf(5))
            val recorder = StripFlickerRecorder(harness.adapter)
            val publishedSnapshotTexts = mutableListOf<String>()
            val publishObserver = object : RecyclerView.AdapterDataObserver() {
                override fun onChanged() = recordFirst()
                override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = recordFirst()
                override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = recordFirst()
                private fun recordFirst() {
                    harness.adapter.suggestions.firstOrNull()?.string?.let(publishedSnapshotTexts::add)
                }
            }
            harness.adapter.registerAdapterDataObserver(recorder)
            harness.adapter.registerAdapterDataObserver(publishObserver)

            val fullTailCandidates = listOf(candidate("いい天気ですね", readingLength = 8))
            @Suppress("UNCHECKED_CAST")
            val displayed = suspendCoroutineUninterceptedOrReturn<List<Candidate>?> { continuation ->
                IMEService::class.java.getDeclaredMethod(
                    "updateDisplayedCandidates",
                    String::class.java,
                    List::class.java,
                    CandidateRequestToken::class.java,
                    kotlinx.coroutines.Deferred::class.java,
                    Long::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    Continuation::class.java,
                ).apply { isAccessible = true }.invoke(
                    harness.service,
                    "いいてんきですね",
                    fullTailCandidates,
                    null,
                    null,
                    0L,
                    true,
                    continuation,
                )
            }
            assertNotNull(displayed)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(
                "Unsplit full-tail candidate must NOT be published before multi-bunsetsu auto-split",
                publishedSnapshotTexts.contains("いい天気ですね"),
            )
            assertTrue("Row stays retained read-only until split head candidates arrive", harness.adapter.showingRetainedCandidates)
            assertTrue("Suggestions remain revoked until split head candidates arrive", harness.adapter.suggestions.isEmpty())

            // Software multi-bunsetsu continuation still splits immediately even though strip input was not updated.
            val continued = suspendCoroutineUninterceptedOrReturn<Boolean> { continuation ->
                IMEService::class.java.getDeclaredMethod(
                    "tryContinueSoftwareMultiBunsetsuSplitOnMain",
                    MainLayoutBinding::class.java,
                    List::class.java,
                    String::class.java,
                    CandidateRequestToken::class.java,
                    Continuation::class.java,
                ).apply { isAccessible = true }.invoke(
                    harness.service,
                    harness.mainBinding,
                    displayed!!,
                    "いいてんきですね",
                    null,
                    continuation,
                )
            }
            assertTrue("Multi-bunsetsu continuation must split into head + tail", continued)
            assertEquals("いいてんき", inputFlow(harness.service).value)
            assertEquals("ですね", tailRef(harness.service).get())
            assertFalse("Multi-bunsetsu auto-split must never flash blank", recorder.sawZeroItems)
            assertFalse("Multi-bunsetsu auto-split must never flash shortcuts", recorder.sawShortcutItem)

            harness.adapter.unregisterAdapterDataObserver(publishObserver)
            harness.adapter.unregisterAdapterDataObserver(recorder)
        }
    }

    @Test
    fun splitKeyboardMirroringAndGeometryCandidateHostRetainWithoutFlickerAcrossBunsetsuAndZeroQuery() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(
                activity = controller.get(),
                liveConversion = false,
                shortcutIntegrated = true,
            )
            ReflectionHelpers.setField(harness.service, "zeroQuerySuggestionPreference", true)
            ReflectionHelpers.setField(harness.service, "zeroQueryDisplayAsNormalCandidate", true)

            // Attach side GeometryCandidateHost.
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

            // Attach a mirrored split-pane adapter to verify dual-pane retention sync.
            val splitPaneAdapter = SuggestionAdapter()
            val splitRv = RecyclerView(controller.get()).apply {
                layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
                itemAnimator = null
                adapter = splitPaneAdapter
            }
            harness.container.addView(splitRv)
            layoutHost(harness.container)

            val (_, seg1Candidates) = seedBunsetsuSession(harness)
            splitPaneAdapter.mirrorSplitRowFrom(harness.adapter)
            val geometryHost = requireNotNull(
                ReflectionHelpers.getField<GeometryCandidateHost?>(harness.service, "dockedGeometryCandidateHost")
            )
            assertTrue("Side geometry host must attach during bunsetsu candidates", geometryHost.attached)

            // 1. Bunsetsu tap commit retains both primary + mirrored split pane + side geometry host.
            val splitRecorder = StripFlickerRecorder(splitPaneAdapter)
            splitPaneAdapter.registerAdapterDataObserver(splitRecorder)
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "setCandidateClick",
                ClassParameter.from(Candidate::class.java, seg1Candidates[0]),
                ClassParameter.from(String::class.java, inputFlow(harness.service).value),
                ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
                ClassParameter.from(Int::class.javaPrimitiveType, 0),
                ClassParameter.from(List::class.java, seg1Candidates),
            )
            splitPaneAdapter.mirrorSplitRowFrom(harness.adapter)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))

            assertTrue("Primary adapter retains row", harness.adapter.showingRetainedCandidates)
            assertTrue("Mirrored split pane retains row", splitPaneAdapter.showingRetainedCandidates)
            assertTrue("Mirrored split pane revokes clicks", splitPaneAdapter.suggestions.isEmpty())
            assertTrue("GeometryCandidateHost stays attached during bunsetsu transition", geometryHost.attached)
            assertFalse("Mirrored split pane must never flash blank", splitRecorder.sawZeroItems)
            assertFalse("Mirrored split pane must never flash shortcuts", splitRecorder.sawShortcutItem)

            // 2. Commit final candidate with ZeroQuery enabled -> mirrored split pane + geometry host stay retained during grace.
            val finalCandidates = publishCandidates(harness.service, "いいてんき", "いい天気")
            splitPaneAdapter.mirrorSplitRowFrom(harness.adapter)
            layoutHost(harness.container)
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "commitCandidateWithZeroQuery",
                ClassParameter.from(String::class.java, "いい天気"),
                ClassParameter.from(String::class.java, "いいてんき"),
                ClassParameter.from(Candidate::class.java, finalCandidates[0]),
            )
            ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "resetFlagsSuggestionClick")
            splitPaneAdapter.mirrorSplitRowFrom(harness.adapter)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))

            assertTrue("Primary retains for ZeroQuery grace", harness.adapter.retainedForPendingZeroQuery)
            assertTrue("Mirrored split pane retains for ZeroQuery grace", splitPaneAdapter.retainedForPendingZeroQuery)
            assertTrue("Mirrored split pane stays showingRetainedCandidates", splitPaneAdapter.showingRetainedCandidates)
            assertTrue("GeometryCandidateHost stays attached during ZeroQuery grace", geometryHost.attached)
            assertFalse("Mirrored split pane must not flash blank during grace", splitRecorder.sawZeroItems)
            assertFalse("Mirrored split pane must not flash shortcuts during grace", splitRecorder.sawShortcutItem)

            // Grace timeout cleanly releases both primary, mirrored split pane, and detaches side geometry host.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(80))
            splitPaneAdapter.mirrorSplitRowFrom(harness.adapter)
            assertFalse(harness.adapter.showingRetainedCandidates)
            assertFalse(splitPaneAdapter.showingRetainedCandidates)
            assertFalse(splitPaneAdapter.retainedForPendingZeroQuery)
            assertFalse("GeometryCandidateHost must detach when returning to shortcuts", geometryHost.attached)

            splitPaneAdapter.unregisterAdapterDataObserver(splitRecorder)
            splitRv.adapter = null
            splitPaneAdapter.release()
        }
    }

    @Test
    fun explicitClearAndTypingDuringZeroQueryGraceImmediatelyCancelStaleGraceState() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(
                activity = controller.get(),
                liveConversion = false,
                shortcutIntegrated = true,
            )
            ReflectionHelpers.setField(harness.service, "zeroQuerySuggestionPreference", true)
            ReflectionHelpers.setField(harness.service, "zeroQueryDisplayAsNormalCandidate", true)
            val mainHandler = ReflectionHelpers.getField<Handler>(harness.service, "mainHandler")
            val fallbackRunnable = ReflectionHelpers.getField<Runnable>(harness.service, "zeroQueryRetentionFallbackRunnable")

            // 1. Typing during the 48ms ZeroQuery grace window cancels grace immediately and keeps row seamlessly.
            inputFlow(harness.service).value = "きょう"
            val candidates = publishCandidates(harness.service, "きょう", "今日", "京")
            layoutHost(harness.container)

            val recorder = StripFlickerRecorder(harness.adapter)
            harness.adapter.registerAdapterDataObserver(recorder)
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "commitCandidateWithZeroQuery",
                ClassParameter.from(String::class.java, "今日"),
                ClassParameter.from(String::class.java, "きょう"),
                ClassParameter.from(Candidate::class.java, candidates[0]),
            )
            ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "resetFlagsSuggestionClick")
            assertTrue(harness.adapter.retainedForPendingZeroQuery)
            assertTrue(mainHandler.hasCallbacks(fallbackRunnable))

            // Immediately start typing "あ" before 48ms expires -> stays retained without flashing shortcuts,
            // and cancels the ZeroQuery grace flag + callback immediately!
            // Also verify property setters like setUndoEnabled / setClipboardPreview never break retained state.
            harness.adapter.setUndoEnabled(true)
            harness.adapter.setReconvertEnabled(true)
            harness.adapter.setClipboardPreview("copied")
            assertTrue("Property setters must not break ZeroQuery grace retention", harness.adapter.showingRetainedCandidates)
            assertTrue(harness.adapter.retainedForPendingZeroQuery)
            assertFalse("Property setters must not flash shortcuts during grace", recorder.sawShortcutItem)

            inputFlow(harness.service).value = "あ"
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            assertFalse("Typing must cancel retainingStripForZeroQueryLookup immediately", ReflectionHelpers.getField<Boolean>(harness.service, "retainingStripForZeroQueryLookup"))
            assertFalse("Typing must remove grace timeout callback", mainHandler.hasCallbacks(fallbackRunnable))
            assertFalse("Adapter must switch from ZeroQuery grace to AwaitingCandidates retention", harness.adapter.retainedForPendingZeroQuery)
            assertTrue("Adapter must keep row retained read-only across grace -> typing", harness.adapter.showingRetainedCandidates)
            assertFalse("Grace -> typing must never flash blank", recorder.sawZeroItems)
            assertFalse("Grace -> typing must never flash shortcuts", recorder.sawShortcutItem)

            // Deleting back to empty immediately shows shortcuts (never wrongly held by stale grace).
            inputFlow(harness.service).value = ""
            ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "clearSuggestionStateAfterCommit")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            assertFalse(harness.adapter.showingRetainedCandidates)
            assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, harness.adapter.getItemViewType(0))

            // 2. Direct non-commit setSuggestionAdaptersOnMain(emptyList()) immediately cancels grace.
            inputFlow(harness.service).value = "きょう"
            publishCandidates(harness.service, "きょう", "今日", "京")
            layoutHost(harness.container)
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "commitCandidateWithZeroQuery",
                ClassParameter.from(String::class.java, "今日"),
                ClassParameter.from(String::class.java, "きょう"),
                ClassParameter.from(Candidate::class.java, candidates[0]),
            )
            ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "resetFlagsSuggestionClick")
            assertTrue(ReflectionHelpers.getField<Boolean>(harness.service, "retainingStripForZeroQueryLookup"))

            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "setSuggestionAdaptersOnMain",
                ClassParameter.from(List::class.java, emptyList<Candidate>()),
                ClassParameter.from(List::class.java, emptyList<Candidate>()),
                ClassParameter.from(String::class.java, null),
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Explicit clear must immediately cancel ZeroQuery grace", ReflectionHelpers.getField<Boolean>(harness.service, "retainingStripForZeroQueryLookup"))
            assertFalse("Explicit clear must remove pending grace callback", mainHandler.hasCallbacks(fallbackRunnable))
            assertFalse(harness.adapter.showingRetainedCandidates)
            assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, harness.adapter.getItemViewType(0))

            harness.adapter.unregisterAdapterDataObserver(recorder)
        }
    }

    @Test
    fun consumePendingZeroQueryEarlyReturnsAndSelectionJumpImmediatelyReleaseGrace() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(
                activity = controller.get(),
                liveConversion = false,
                shortcutIntegrated = true,
            )
            ReflectionHelpers.setField(harness.service, "zeroQuerySuggestionPreference", true)
            ReflectionHelpers.setField(harness.service, "zeroQueryDisplayAsNormalCandidate", true)
            val mainHandler = ReflectionHelpers.getField<Handler>(harness.service, "mainHandler")
            val fallbackRunnable = ReflectionHelpers.getField<Runnable>(harness.service, "zeroQueryRetentionFallbackRunnable")

            // 1. consumePendingZeroQueryAfterCommit with null pending key releases grace immediately (without waiting 48ms).
            inputFlow(harness.service).value = "きょう"
            val candidates = publishCandidates(harness.service, "きょう", "今日", "京")
            layoutHost(harness.container)
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "commitCandidateWithZeroQuery",
                ClassParameter.from(String::class.java, "今日"),
                ClassParameter.from(String::class.java, "きょう"),
                ClassParameter.from(Candidate::class.java, candidates[0]),
            )
            ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "resetFlagsSuggestionClick")
            ReflectionHelpers.setField(harness.service, "pendingZeroQueryKeyAfterCommit", null)
            assertTrue(ReflectionHelpers.getField<Boolean>(harness.service, "retainingStripForZeroQueryLookup"))

            ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "consumePendingZeroQueryAfterCommit")
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Null pending key must release grace immediately", ReflectionHelpers.getField<Boolean>(harness.service, "retainingStripForZeroQueryLookup"))
            assertFalse("Null pending key must remove fallback callback", mainHandler.hasCallbacks(fallbackRunnable))
            assertFalse(harness.adapter.showingRetainedCandidates)
            assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, harness.adapter.getItemViewType(0))

            // 2. consumePendingZeroQueryAfterCommit with null InputConnection releases grace immediately.
            inputFlow(harness.service).value = "きょう"
            publishCandidates(harness.service, "きょう", "今日", "京")
            layoutHost(harness.container)
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "commitCandidateWithZeroQuery",
                ClassParameter.from(String::class.java, "今日"),
                ClassParameter.from(String::class.java, "きょう"),
                ClassParameter.from(Candidate::class.java, candidates[0]),
            )
            ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "resetFlagsSuggestionClick")
            doReturn(null).`when`(harness.service).getCurrentInputConnection()
            assertTrue(ReflectionHelpers.getField<Boolean>(harness.service, "retainingStripForZeroQueryLookup"))

            ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "consumePendingZeroQueryAfterCommit")
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Null InputConnection must release grace immediately", ReflectionHelpers.getField<Boolean>(harness.service, "retainingStripForZeroQueryLookup"))
            assertFalse(mainHandler.hasCallbacks(fallbackRunnable))
            assertFalse(harness.adapter.showingRetainedCandidates)
            assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, harness.adapter.getItemViewType(0))

            // 3. Unrelated editor selection move during grace releases grace immediately even when pending key is null.
            doReturn(harness.connection).`when`(harness.service).getCurrentInputConnection()
            inputFlow(harness.service).value = "きょう"
            publishCandidates(harness.service, "きょう", "今日", "京")
            layoutHost(harness.container)
            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "commitCandidateWithZeroQuery",
                ClassParameter.from(String::class.java, "今日"),
                ClassParameter.from(String::class.java, "きょう"),
                ClassParameter.from(Candidate::class.java, candidates[0]),
            )
            ReflectionHelpers.callInstanceMethod<Unit>(harness.service, "resetFlagsSuggestionClick")
            ReflectionHelpers.setField(harness.service, "pendingZeroQueryKeyAfterCommit", null)
            ReflectionHelpers.setField(harness.service, "zeroQuerySelectionUpdateSuppressCount", 0)
            assertTrue(ReflectionHelpers.getField<Boolean>(harness.service, "retainingStripForZeroQueryLookup"))

            ReflectionHelpers.callInstanceMethod<Unit>(
                harness.service,
                "handleZeroQueryOnUpdateSelection",
                ClassParameter.from(Int::class.javaPrimitiveType, 2),
                ClassParameter.from(Int::class.javaPrimitiveType, 2),
                ClassParameter.from(Int::class.javaPrimitiveType, 0),
                ClassParameter.from(Int::class.javaPrimitiveType, 0),
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Editor selection jump must release grace immediately", ReflectionHelpers.getField<Boolean>(harness.service, "retainingStripForZeroQueryLookup"))
            assertFalse(mainHandler.hasCallbacks(fallbackRunnable))
            assertFalse(harness.adapter.showingRetainedCandidates)
            assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, harness.adapter.getItemViewType(0))
        }
    }

    @Test
    fun physicalMultiBunsetsuWithoutMatchingSnapshotStillPublishesCandidates() = runBlocking {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val harness = createHarness(activity = controller.get(), liveConversion = false)
            ReflectionHelpers.setField(harness.service, "bunsetsuCursorMove", false)
            ReflectionHelpers.setField(harness.service, "bunsetsuSeparation", true)
            ReflectionHelpers.setField(harness.service, "bunsetusMultipleDetect", true)
            ReflectionHelpers.getField<MutableSharedFlow<Boolean>>(harness.service, "_physicalKeyboardEnable").tryEmit(true)
            isHenkanRef(harness.service).set(true)
            inputFlow(harness.service).value = "いいてんきですね"
            // Stale bunsetsuPositionList without a matching latestBunsetsuConversionSnapshot must NOT skip physical publish.
            ReflectionHelpers.setField(harness.service, "bunsetsuPositionList", listOf(5))
            ReflectionHelpers.setField(harness.service, "latestBunsetsuConversionSnapshot", null)

            val fullCandidates = listOf(candidate("いい天気ですね", readingLength = 8))
            @Suppress("UNCHECKED_CAST")
            val displayed = suspendCoroutineUninterceptedOrReturn<List<Candidate>?> { continuation ->
                IMEService::class.java.getDeclaredMethod(
                    "updateDisplayedCandidates",
                    String::class.java,
                    List::class.java,
                    CandidateRequestToken::class.java,
                    kotlinx.coroutines.Deferred::class.java,
                    Long::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    Continuation::class.java,
                ).apply { isAccessible = true }.invoke(
                    harness.service,
                    "いいてんきですね",
                    fullCandidates,
                    null,
                    null,
                    0L,
                    true,
                    continuation,
                )
            }
            assertNotNull(displayed)
            assertEquals(
                "Physical floating candidates must be published when no matching bunsetsu snapshot exists",
                "いいてんきですね",
                ReflectionHelpers.getField<String?>(harness.service, "currentFloatingSuggestionsInput"),
            )
        }
    }

    private class QueuedExecutor : Executor {
        private val tasks = ArrayDeque<Runnable>()
        val pendingTaskCount: Int get() = tasks.size
        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }
    }
}

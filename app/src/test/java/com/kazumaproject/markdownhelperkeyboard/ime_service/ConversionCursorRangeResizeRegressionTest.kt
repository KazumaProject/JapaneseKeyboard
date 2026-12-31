package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.text.SpannableString
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import com.kazumaproject.core.domain.key.Key
import com.kazumaproject.core.domain.state.GestureType
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshCoordinator
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRequestToken
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.PreeditSnapshot
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.spy
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConversionCursorRangeResizeRegressionTest {

    private class FakeEditorState {
        var beforeCursor: String = ""
        var afterCursor: String = ""
        var composing: CharSequence = ""
        val composingHistory = mutableListOf<String>()

        fun createConnection(): InputConnection = mock<InputConnection>().also { ic ->
            doAnswer { true }.whenever(ic).beginBatchEdit()
            doAnswer { true }.whenever(ic).endBatchEdit()
            doAnswer { inv ->
                val text = inv.getArgument<CharSequence?>(0) ?: ""
                composing = text
                composingHistory.add(text.toString())
                true
            }.whenever(ic).setComposingText(any(), any())
            doAnswer {
                beforeCursor += composing.toString()
                composing = ""
                true
            }.whenever(ic).finishComposingText()
            doAnswer { inv ->
                val text = inv.getArgument<CharSequence?>(0) ?: ""
                val newCursorPos = inv.getArgument<Int>(1)
                composing = ""
                if (newCursorPos > 0) {
                    beforeCursor += text.toString()
                } else {
                    afterCursor = text.toString() + afterCursor
                }
                true
            }.whenever(ic).commitText(any(), any())
            doAnswer { inv ->
                val n = inv.getArgument<Int>(0)
                beforeCursor.takeLast(n)
            }.whenever(ic).getTextBeforeCursor(any(), any())
            doAnswer { inv ->
                val n = inv.getArgument<Int>(0)
                afterCursor.take(n)
            }.whenever(ic).getTextAfterCursor(any(), any())
        }
    }

    private lateinit var activity: Activity
    private lateinit var context: Context
    private lateinit var editorState: FakeEditorState
    private lateinit var editor: InputConnection
    private lateinit var service: IMEService
    private lateinit var binding: MainLayoutBinding
    private lateinit var suggestionAdapter: SuggestionAdapter
    private lateinit var collectorScope: CoroutineScope

    private val inputFlow get() = Reflect.getField<MutableStateFlow<String>>(service, "_inputString")
    private val tailRef get() = Reflect.getField<AtomicReference<String>>(service, "stringInTail")
    private val isHenkanRef get() = Reflect.getField<AtomicBoolean>(service, "isHenkan")
    private val pendingResizeInput get() = Reflect.getField<String?>(service, "pendingConversionRangeResizeAutoApplyInput")
    private fun highlightedPos(): Int = Reflect.getField(suggestionAdapter, "highlightedPosition")

    private val candidates4 = listOf(
        Candidate("今日は", 1.toByte(), 4.toUByte(), 100),
        Candidate("きょうは", 1.toByte(), 4.toUByte(), 200),
        Candidate("今日", 5.toByte(), 3.toUByte(), 300),
    )
    private val candidates3 = listOf(
        Candidate("今日", 1.toByte(), 3.toUByte(), 100),
        Candidate("京", 1.toByte(), 3.toUByte(), 200),
    )
    private val candidates2 = listOf(
        Candidate("居", 1.toByte(), 2.toUByte(), 100),
        Candidate("巨", 1.toByte(), 2.toUByte(), 200),
    )
    private val candidates1 = listOf(
        Candidate("木", 1.toByte(), 1.toUByte(), 100),
        Candidate("気", 1.toByte(), 1.toUByte(), 200),
    )

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        context = ContextThemeWrapper(activity, R.style.Theme_MarkdownKeyboard)
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
        editorState = FakeEditorState()
        editor = editorState.createConnection()

        service = spy(IMEService().also {
            Reflect.callInstanceMethod<Unit>(
                it,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, context),
            )
            it.appPreference = AppPreference
            it.zenzRuntimeClient = mock()
            Reflect.setField(it, "listAdapter", mock<FloatingCandidateListAdapter>())
            Reflect.setField(it, "isFlickOnlyMode", true)
            Reflect.setField(it, "isLiveConversionEnable", false)
            Reflect.setField(it, "bunsetsuSeparation", false)
            Reflect.setField(it, "bunsetsuCursorMove", false)
            Reflect.setField(it, "keepComposingTextOnConversion", false)
            Reflect.setField(it, "conversionCursorResizeRange", false)
            Reflect.setField(it, "delayTime", 500)
            Reflect.setField(it, "isLearnDictionaryMode", false)
            Reflect.setField(
                it,
                "runtimeInputSharedPreferences",
                PreferenceManager.getDefaultSharedPreferences(context),
            )
        }).also { spied ->
            doReturn(mock<android.app.Dialog>()).whenever(spied).window
            doReturn(EditorInfo().apply { inputType = 1 }).`when`(spied).getCurrentInputEditorInfo()
            doReturn(editor).`when`(spied).getCurrentInputConnection()
            Reflect.setField(
                spied,
                "composingTextArbiter",
                com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter(
                    writeComposingText = { text, cursorPosition ->
                        Reflect.callInstanceMethod<Boolean>(
                            spied,
                            "writeTrackedComposingText",
                            ClassParameter.from(CharSequence::class.java, text),
                            ClassParameter.from(Int::class.javaPrimitiveType, cursorPosition),
                        )
                    },
                    finishComposingText = {
                        val finished = editor.finishComposingText()
                        if (finished) Reflect.setField(spied, "cursorWrittenComposing", null)
                        finished
                    },
                    copyText = { text -> SpannableString(text) },
                ),
            )
        }

        binding = MainLayoutBinding.inflate(LayoutInflater.from(context)).also {
            activity.setContentView(it.root)
            Reflect.setField(service, "mainLayoutBinding", it)
            Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
                TenKeyQWERTYMode.Default
            Reflect.setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
        }

        suggestionAdapter = SuggestionAdapter()
        Reflect.setField(service, "suggestionAdapter", suggestionAdapter)
        binding.suggestionRecyclerView.adapter = suggestionAdapter
        collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    @After
    fun tearDown() {
        collectorScope.cancel()
        listOf("scope", "ioScope").forEach { Reflect.getField<CoroutineScope>(service, it).cancel() }
    }

    private fun seedConversionMode(
        input: String = "きょうは",
        tail: String = "",
        candidates: List<Candidate> = candidates4,
    ) {
        tailRef.set(tail)
        inputFlow.value = input
        Reflect.callInstanceMethod<Boolean>(
            service,
            "writeTrackedComposingText",
            ClassParameter.from(CharSequence::class.java, input + tail),
            ClassParameter.from(Int::class.javaPrimitiveType, 1),
        )
        Reflect.setField(service, "currentCandidateStripInput", input)
        Reflect.setField(service, "currentCandidateStripCandidates", candidates)
        Reflect.setField(service, "currentCandidateStripContent", CandidateStripContent.Candidates(candidates))
        suggestionAdapter.submitContent(CandidateStripContent.Candidates(candidates))
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleSpaceKeyClick",
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ClassParameter.from(String::class.java, input),
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun deliverCandidatesForResize(input: String, candidates: List<Candidate>): Boolean {
        Reflect.setField(service, "currentCandidateStripInput", input)
        Reflect.setField(service, "currentCandidateStripCandidates", candidates)
        Reflect.setField(service, "currentCandidateStripContent", CandidateStripContent.Candidates(candidates))
        suggestionAdapter.submitContent(CandidateStripContent.Candidates(candidates))
        val applied = service.applyPendingConversionRangeResizeCandidateNowOnMain(
            candidates = candidates,
            insertString = input,
            token = null,
        )
        shadowOf(Looper.getMainLooper()).idle()
        return applied
    }

    private fun pressTenkeyCursor(key: Key) {
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleTapAndFlick",
            ClassParameter.from(Key::class.java, key),
            ClassParameter.from(Char::class.javaObjectType, null),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ClassParameter.from(GestureType::class.java, GestureType.Tap),
            ClassParameter.from(List::class.java, suggestionAdapter.suggestions),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun defaultOffBehaviorKeepsCursorKeysCyclingCandidatesUnchanged() {
        Reflect.setField(service, "conversionCursorResizeRange", false)
        seedConversionMode()

        assertTrue(isHenkanRef.get())
        assertEquals("今日は", editorState.composing.toString())
        assertEquals(0, highlightedPos())

        pressTenkeyCursor(Key.SideKeyCursorRight)
        assertEquals("きょうは", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals(1, highlightedPos())
        assertEquals("きょうは", editorState.composing.toString())

        pressTenkeyCursor(Key.SideKeyCursorLeft)
        assertEquals("きょうは", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals(0, highlightedPos())
        assertEquals("今日は", editorState.composing.toString())
    }

    @Test
    fun enabledModeShrinksAndExtendsComposingRangeWhileKeepingConversionActive() {
        Reflect.setField(service, "conversionCursorResizeRange", true)
        seedConversionMode()
        assertEquals("今日は", editorState.composing.toString())

        // Shrink 4 -> 3 chars
        pressTenkeyCursor(Key.SideKeyCursorLeft)
        assertTrue("Must remain in conversion mode", isHenkanRef.get())
        assertEquals("きょう", inputFlow.value)
        assertEquals("は", tailRef.get())
        assertEquals("きょう", pendingResizeInput)

        assertTrue(deliverCandidatesForResize("きょう", candidates3))
        assertNull(pendingResizeInput)
        assertEquals("今日は", editorState.composing.toString())
        assertEquals(0, highlightedPos())
        assertEquals(1, Reflect.getField<Int>(service, "suggestionClickNum"))

        // Shrink 3 -> 2 -> 1 and verify clamp at 1 char does NOT fall back to candidate cycling
        pressTenkeyCursor(Key.SideKeyCursorLeft)
        assertEquals("きょ", inputFlow.value)
        assertEquals("うは", tailRef.get())
        assertTrue(deliverCandidatesForResize("きょ", candidates2))
        assertEquals("居うは", editorState.composing.toString())

        pressTenkeyCursor(Key.SideKeyCursorLeft)
        assertEquals("き", inputFlow.value)
        assertEquals("ょうは", tailRef.get())
        assertTrue(deliverCandidatesForResize("き", candidates1))
        assertEquals("木ょうは", editorState.composing.toString())
        assertEquals(0, highlightedPos())

        // Extra ◀ at 1-char minimum must be a no-op (clamped, not candidate cycling)
        pressTenkeyCursor(Key.SideKeyCursorLeft)
        assertEquals("き", inputFlow.value)
        assertEquals("ょうは", tailRef.get())
        assertEquals(0, highlightedPos())
        assertEquals("木ょうは", editorState.composing.toString())

        // Extend ▶ 1 -> 2 -> 3 -> 4 and verify clamp at empty tail
        pressTenkeyCursor(Key.SideKeyCursorRight)
        assertEquals("きょ", inputFlow.value)
        assertEquals("うは", tailRef.get())
        assertTrue(deliverCandidatesForResize("きょ", candidates2))
        assertEquals("居うは", editorState.composing.toString())

        pressTenkeyCursor(Key.SideKeyCursorRight)
        pressTenkeyCursor(Key.SideKeyCursorRight)
        assertEquals("きょうは", inputFlow.value)
        assertEquals("", tailRef.get())
        assertTrue(deliverCandidatesForResize("きょうは", candidates4))
        assertEquals("今日は", editorState.composing.toString())

        // Extra ▶ at full length must be a no-op (not cycle to candidate #2)
        pressTenkeyCursor(Key.SideKeyCursorRight)
        assertEquals("きょうは", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals(0, highlightedPos())
        assertEquals("今日は", editorState.composing.toString())
    }

    @Test
    fun syncCacheDeliveryInsideHandleDefaultInputIsNotOverwrittenBackToHiragana() {
        Reflect.setField(service, "conversionCursorResizeRange", true)
        seedConversionMode()

        // Hook candidateRefreshCoordinator so emitting a refresh delivers candidates synchronously
        val coordinator = Reflect.getField<CandidateRefreshCoordinator>(service, "candidateRefreshCoordinator")
        collectorScope.launch {
            coordinator.requests.collect { req ->
                if (req.input == "きょう" && pendingResizeInput == "きょう") {
                    deliverCandidatesForResize("きょう", candidates3)
                }
            }
        }
        // Hook inputFlow.collect -> processInputString
        collectorScope.launch {
            inputFlow.collect { str ->
                if (str == "きょう") {
                    Reflect.callInstanceMethod<Unit>(
                        service,
                        "handleDefaultInput",
                        ClassParameter.from(String::class.java, str),
                    )
                }
            }
        }

        pressTenkeyCursor(Key.SideKeyCursorLeft)
        assertEquals("きょう", inputFlow.value)
        assertEquals("は", tailRef.get())
        assertNull(pendingResizeInput)
        // Must show converted candidate "今日" + tail "は", NOT overwritten back to raw "きょうは"
        assertEquals("今日は", editorState.composing.toString())
    }

    @Test
    fun staleCandidatesFromEarlierRapidResizeTapAreIgnored() {
        Reflect.setField(service, "conversionCursorResizeRange", true)
        seedConversionMode()

        // Rapid double ◀: きょうは -> きょう -> きょ before candidates arrive
        pressTenkeyCursor(Key.SideKeyCursorLeft)
        assertEquals("きょう", pendingResizeInput)
        pressTenkeyCursor(Key.SideKeyCursorLeft)
        assertEquals("きょ", pendingResizeInput)
        assertEquals("きょ", inputFlow.value)
        assertEquals("うは", tailRef.get())

        // Late arrival for "きょう" must be ignored
        assertFalse(deliverCandidatesForResize("きょう", candidates3))
        assertEquals("きょ", pendingResizeInput)

        // Arrival for current "きょ" applies cleanly
        assertTrue(deliverCandidatesForResize("きょ", candidates2))
        assertNull(pendingResizeInput)
        assertEquals("居うは", editorState.composing.toString())
    }

    @Test
    fun enterKeyWhileResizeCandidatesAreStillInFlightCommitsOnlyActiveRangeAndPreservesTail() {
        Reflect.setField(service, "conversionCursorResizeRange", true)
        seedConversionMode()

        pressTenkeyCursor(Key.SideKeyCursorLeft)
        assertEquals("きょう", inputFlow.value)
        assertEquals("は", tailRef.get())
        assertEquals("きょう", pendingResizeInput)

        // Candidates are still stale (for "きょうは") when Enter is pressed
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleHenkanModeEnterKey",
            ClassParameter.from(List::class.java, candidates4),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(String::class.java, "きょう"),
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("きょう", editorState.beforeCursor)
        assertEquals("は", tailRef.get())
        assertTrue(Reflect.getField<Boolean>(service, "pendingTailPromotionAfterCommit"))
        assertNull(pendingResizeInput)
    }

    @Test
    fun keepComposingTextOnConversionSynergyUpdatesHighlightBoundaryWithoutReplacingReading() {
        Reflect.setField(service, "conversionCursorResizeRange", true)
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        seedConversionMode()

        assertEquals("きょうは", editorState.composing.toString())

        pressTenkeyCursor(Key.SideKeyCursorLeft)
        assertEquals("きょう", inputFlow.value)
        assertEquals("は", tailRef.get())
        assertTrue(deliverCandidatesForResize("きょう", candidates3))

        // Composing text stays raw hiragana reading while candidate #0 ("今日") is highlighted
        assertEquals("きょうは", editorState.composing.toString())
        assertEquals(0, highlightedPos())
        val spanned = editorState.composing as SpannableString
        val bgSpans = spanned.getSpans(0, spanned.length, android.text.style.BackgroundColorSpan::class.java)
        assertEquals(1, bgSpans.size)
        assertEquals(0, spanned.getSpanStart(bgSpans[0]))
        assertEquals(3, spanned.getSpanEnd(bgSpans[0]))
    }

    @Test
    fun physicalDpadRespectsFloatingCandidatePriorityAndWorksWhenFloatingInactive() {
        Reflect.setField(service, "conversionCursorResizeRange", true)
        seedConversionMode()

        // Physical floating inactive -> D-pad Left resizes conversion range
        val physicalFlow = Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable")
        physicalFlow.tryEmit(false)
        val leftEvent = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)
        val handledSoftware = Reflect.callInstanceMethod<Boolean>(
            service,
            "handleJapaneseDpadLeft",
            ClassParameter.from(KeyEvent::class.java, leftEvent),
            ClassParameter.from(String::class.java, inputFlow.value),
        )
        assertTrue(handledSoftware)
        assertEquals("きょう", inputFlow.value)
        assertEquals("は", tailRef.get())

        // Physical floating active -> policy defers to floating candidate navigation
        physicalFlow.tryEmit(true)
        assertFalse(
            Reflect.callInstanceMethod<Boolean>(
                service,
                "shouldResizeConversionRangeOnCursorKey",
                ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            ),
        )
    }

    @Test
    fun partialCandidateHighlightBoundaryIsUsedWhenExpandingOrShrinking() {
        Reflect.setField(service, "conversionCursorResizeRange", true)
        seedConversionMode()

        // Highlight candidate index 2: partial "今日" (type=5, length=3) over "きょうは"
        Reflect.setField(service, "suggestionClickNum", 3)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSuggestionComposingText",
            ClassParameter.from(List::class.java, candidates4),
            ClassParameter.from(String::class.java, "きょうは"),
        )
        assertEquals("今日は", editorState.composing.toString())

        // Pressing ◀ shrinks from visual boundary 3 -> 2 ("きょ" | "うは")
        pressTenkeyCursor(Key.SideKeyCursorLeft)
        assertEquals("きょ", inputFlow.value)
        assertEquals("うは", tailRef.get())

        // Reset to partial candidate index 2 and press ▶ -> expands back to full 4-char candidate #0 ("今日は")
        seedConversionMode()
        Reflect.setField(service, "suggestionClickNum", 3)
        pressTenkeyCursor(Key.SideKeyCursorRight)
        assertEquals("きょうは", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals(0, highlightedPos())
        assertEquals("今日は", editorState.composing.toString())
    }

    @Test
    fun editorDragDuringConversionKeepsRangeEvenWhenCursorKeyResizeIsEnabled() {
        Reflect.setField(service, "conversionCursorResizeRange", true)
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        Reflect.setField(service, "cursorNativeComposingRange", 0..4)
        doReturn(true).whenever(editor).setSelection(4, 4)
        service.setComposingText("きょうは", 1)
        seedConversionMode()

        assertEquals("きょうは", editorState.composing.toString())
        service.onUpdateSelection(4, 4, 1, 3, 0, 4)
        service.onUpdateSelection(1, 3, 4, 4, 0, 4)
        service.onUpdateSelection(4, 4, 3, 3, 0, 4)
        shadowOf(Looper.getMainLooper()).idle()

        verify(editor).setSelection(4, 4)
        assertTrue(isHenkanRef.get())
        assertEquals("きょうは", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("きょうは", editorState.composing.toString())

        pressTenkeyCursor(Key.SideKeyCursorLeft)
        assertEquals("きょう", inputFlow.value)
        assertEquals("は", tailRef.get())
    }

    @Test
    fun runtimePreferenceSyncUpdatesConversionCursorResizeRangeLive() {
        val runtimeKeys = Reflect.getField<Set<String>>(service, "runtimeInputPreferenceKeys")
        assertTrue(AppPreference.CONVERSION_CURSOR_RESIZE_RANGE_KEY in runtimeKeys)
        assertFalse(Reflect.getField(service, "conversionCursorResizeRange"))

        AppPreference.conversion_cursor_resize_range_preference = true
        Reflect.callInstanceMethod<Unit>(service, "syncRuntimeInputPreferences")
        assertTrue(Reflect.getField(service, "conversionCursorResizeRange"))

        AppPreference.conversion_cursor_resize_range_preference = false
        Reflect.callInstanceMethod<Unit>(service, "syncRuntimeInputPreferences")
        assertFalse(Reflect.getField(service, "conversionCursorResizeRange"))
    }

    @Test
    fun floatingTenkeyCursorKeysResizeRangeWhenEnabled() {
        Reflect.setField(service, "conversionCursorResizeRange", true)
        val floatingBinding = FloatingKeyboardLayoutBinding.inflate(LayoutInflater.from(context))
        Reflect.setField(service, "floatingKeyboardBinding", floatingBinding)
        Reflect.setField(service, "isKeyboardFloatingMode", true)
        floatingBinding.suggestionRecyclerView.adapter = suggestionAdapter
        seedConversionMode()

        Reflect.callInstanceMethod<Unit>(
            service,
            "handleTapAndFlickFloating",
            ClassParameter.from(Key::class.java, Key.SideKeyCursorLeft),
            ClassParameter.from(Char::class.javaObjectType, null),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ClassParameter.from(GestureType::class.java, GestureType.Tap),
            ClassParameter.from(List::class.java, suggestionAdapter.suggestions),
            ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, floatingBinding),
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(isHenkanRef.get())
        assertEquals("きょう", inputFlow.value)
        assertEquals("は", tailRef.get())
        assertTrue(deliverCandidatesForResize("きょう", candidates3))
        assertEquals("今日は", editorState.composing.toString())

        Reflect.callInstanceMethod<Unit>(
            service,
            "handleTapAndFlickFloating",
            ClassParameter.from(Key::class.java, Key.SideKeyCursorRight),
            ClassParameter.from(Char::class.javaObjectType, null),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ClassParameter.from(GestureType::class.java, GestureType.Tap),
            ClassParameter.from(List::class.java, suggestionAdapter.suggestions),
            ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, floatingBinding),
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("きょうは", inputFlow.value)
        assertEquals("", tailRef.get())
    }

    @Test
    fun bunsetsuCursorMoveSessionTakesPriorityOverRangeResize() {
        Reflect.setField(service, "conversionCursorResizeRange", true)
        Reflect.setField(service, "bunsetsuSeparation", true)
        Reflect.setField(service, "bunsetsuCursorMove", true)
        seedConversionMode()

        val segment1 = BunsetsuSegmentState(
            reading = "きょうは",
            displayText = "今日は",
            candidates = candidates4,
            selectedIndex = 0,
        )
        val segment2 = BunsetsuSegmentState(
            reading = "てんき",
            displayText = "天気",
            candidates = listOf(Candidate("天気", 1.toByte(), 3.toUByte(), 100)),
            selectedIndex = 0,
        )
        val session = IMEService.BunsetsuConversionSession(
            rawInput = "きょうはてんき",
            conversionInput = "きょうはてんき",
            segments = listOf(segment1, segment2),
            generation = 0L,
            conversionSnapshot = null,
            tailText = "",
            focusedIndex = 0,
        )
        Reflect.setField(service, "bunsetsuConversionSession", session)

        assertFalse(
            Reflect.callInstanceMethod<Boolean>(
                service,
                "shouldResizeConversionRangeOnCursorKey",
                ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ),
        )
    }

    @Test
    fun backspaceAfterRangeResizeCancelsConversionWhilePreservingFullReadingAndTail() {
        Reflect.setField(service, "conversionCursorResizeRange", true)
        Reflect.setField(service, "deleteKeyHighLight", false)
        seedConversionMode()

        pressTenkeyCursor(Key.SideKeyCursorLeft)
        assertTrue(deliverCandidatesForResize("きょう", candidates3))
        assertTrue(isHenkanRef.get())

        Reflect.callInstanceMethod<Unit>(
            service,
            "handleDeleteKeyTap",
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(List::class.java, suggestionAdapter.suggestions),
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(isHenkanRef.get())
        assertEquals("きょう", inputFlow.value)
        assertEquals("は", tailRef.get())
        assertEquals("きょうは", editorState.composing.toString())
    }
}

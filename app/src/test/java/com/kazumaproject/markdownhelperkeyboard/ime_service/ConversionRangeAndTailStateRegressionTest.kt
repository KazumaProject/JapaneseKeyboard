package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.UnderlineSpan
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.kazumaproject.core.domain.state.GestureType
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
import org.mockito.Mockito.spy
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConversionRangeAndTailStateRegressionTest {

    private class FakeEditorState {
        var beforeCursor: String = ""
        var afterCursor: String = ""
        var composing: CharSequence = ""
        var composingSetCount: Int = 0
        val composingHistory = mutableListOf<String>()

        fun reset() {
            beforeCursor = ""
            afterCursor = ""
            composing = ""
            composingSetCount = 0
            composingHistory.clear()
        }

        fun fullText(): String = beforeCursor + composing.toString() + afterCursor

        fun highlightBoundary(): Int? {
            val seq = composing as? SpannableString ?: return null
            val bg = seq.getSpans(0, seq.length, BackgroundColorSpan::class.java).firstOrNull()
                ?: return null
            return seq.getSpanEnd(bg)
        }

        fun underlineEnd(): Int? {
            val seq = composing as? SpannableString ?: return null
            val ul = seq.getSpans(0, seq.length, UnderlineSpan::class.java).firstOrNull()
                ?: return null
            return seq.getSpanEnd(ul)
        }

        fun createConnection(): InputConnection = mock<InputConnection>().also { ic ->
            doAnswer { true }.whenever(ic).beginBatchEdit()
            doAnswer { true }.whenever(ic).endBatchEdit()
            doAnswer { inv ->
                val text = inv.getArgument<CharSequence?>(0) ?: ""
                composing = text
                composingSetCount += 1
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

    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val context = ContextThemeWrapper(activity, R.style.Theme_MarkdownKeyboard)
    private val editorState = FakeEditorState()
    private val editor = editorState.createConnection()

    private val service = spy(IMEService().also {
        Reflect.callInstanceMethod<Unit>(
            it,
            "attachBaseContext",
            ClassParameter.from(Context::class.java, context),
        )
        AppPreference.init(context)
        it.appPreference = AppPreference
        it.zenzRuntimeClient = mock()
        Reflect.setField(it, "listAdapter", mock<FloatingCandidateListAdapter>())
        Reflect.setField(it, "isFlickOnlyMode", true)
        Reflect.setField(it, "isLiveConversionEnable", false)
        Reflect.setField(it, "delayTime", 500)
    }).also {
        doReturn(EditorInfo().apply { inputType = 1 }).`when`(it).getCurrentInputEditorInfo()
        doReturn(editor).`when`(it).getCurrentInputConnection()
        Reflect.setField(
            it,
            "composingTextArbiter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter(
                writeComposingText = { text, cursorPosition ->
                    Reflect.callInstanceMethod<Boolean>(
                        it,
                        "writeTrackedComposingText",
                        ClassParameter.from(CharSequence::class.java, text),
                        ClassParameter.from(Int::class.javaPrimitiveType, cursorPosition),
                    )
                },
                finishComposingText = {
                    val finished = editor.finishComposingText()
                    if (finished) Reflect.setField(it, "cursorWrittenComposing", null)
                    finished
                },
                copyText = { text -> SpannableString(text) },
            ),
        )
    }

    private val binding = MainLayoutBinding.inflate(LayoutInflater.from(context)).also {
        activity.setContentView(it.root)
        Reflect.setField(service, "mainLayoutBinding", it)
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Sumire
        Reflect.callInstanceMethod<Unit>(
            service,
            "setupCustomKeyboardListeners",
            ClassParameter.from(MainLayoutBinding::class.java, it),
        )
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSumireLayoutTo",
            ClassParameter.from(FlickKeyboardView::class.java, it.inflateCustomLayoutDefault()),
        )
    }

    private val listener
        get() = Reflect.getField<FlickKeyboardView.OnKeyboardActionListener>(
            binding.inflateCustomLayoutDefault(),
            "listener",
        )
    private val inputFlow get() = Reflect.getField<MutableStateFlow<String>>(service, "_inputString")
    private val tailRef get() = Reflect.getField<AtomicReference<String>>(service, "stringInTail")
    private val isHenkanRef get() = Reflect.getField<AtomicBoolean>(service, "isHenkan")
    private val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private fun startImmediateInputCollector() {
        collectorScope.launch(Dispatchers.Main.immediate) {
            inputFlow.collect { s ->
                Reflect.callInstanceMethod<Unit>(
                    service,
                    "processInputString",
                    ClassParameter.from(String::class.java, s),
                    ClassParameter.from(MainLayoutBinding::class.java, binding),
                )
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        collectorScope.cancel()
        listOf("scope", "ioScope").forEach { Reflect.getField<CoroutineScope>(service, it).cancel() }
    }

    @Test
    fun rightCursorExtendNeverDuplicatesTailAcrossModesAndSettings() {
        startImmediateInputCollector()

        data class SettingCase(
            val label: String,
            val mode: TenKeyQWERTYMode,
            val flickOnly: Boolean,
            val customComposingColor: Boolean,
        )

        val cases = listOf(
            SettingCase("Sumire flickOnly=true", TenKeyQWERTYMode.Sumire, true, false),
            SettingCase("Sumire flickOnly=false", TenKeyQWERTYMode.Sumire, false, false),
            SettingCase("Sumire customColor=true", TenKeyQWERTYMode.Sumire, true, true),
            SettingCase("Default(TenKey) flickOnly=true", TenKeyQWERTYMode.Default, true, false),
            SettingCase("Default(TenKey) flickOnly=false", TenKeyQWERTYMode.Default, false, false),
            SettingCase("TenKeyQWERTY flickOnly=false", TenKeyQWERTYMode.TenKeyQWERTY, false, false),
            SettingCase("TenKeyQWERTYRomaji flickOnly=false", TenKeyQWERTYMode.TenKeyQWERTYRomaji, false, false),
            SettingCase("Custom flickOnly=true", TenKeyQWERTYMode.Custom, true, false),
            SettingCase("Gojuon flickOnly=true", TenKeyQWERTYMode.Gojuon, true, false),
            SettingCase("Gojuon flickOnly=false", TenKeyQWERTYMode.Gojuon, false, false),
            SettingCase("Morse flickOnly=false", TenKeyQWERTYMode.Morse, false, false),
            SettingCase("Number flickOnly=true", TenKeyQWERTYMode.Number, true, false),
        )

        for (c in cases) {
            editorState.reset()
            tailRef.set("")
            inputFlow.value = ""
            isHenkanRef.set(false)
            Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value = c.mode
            Reflect.setField(service, "isFlickOnlyMode", c.flickOnly)
            Reflect.setField(service, "isLiveConversionEnable", false)
            Reflect.setField(service, "customComposingTextPreference", c.customComposingColor)

            // Input "あいうえお"
            inputFlow.value = "あいうえお"
            assertEquals(c.label, "あいうえお", editorState.composing.toString())
            assertEquals(c.label, 5, editorState.highlightBoundary())

            // Left x2 -> "あいう・えお"
            Reflect.callInstanceMethod<Unit>(
                service,
                "handleLeftKeyPress",
                ClassParameter.from(GestureType::class.java, GestureType.Tap),
                ClassParameter.from(String::class.java, inputFlow.value),
            )
            Reflect.callInstanceMethod<Unit>(
                service,
                "handleLeftKeyPress",
                ClassParameter.from(GestureType::class.java, GestureType.Tap),
                ClassParameter.from(String::class.java, inputFlow.value),
            )
            assertEquals(c.label, "あいう", inputFlow.value)
            assertEquals(c.label, "えお", tailRef.get())
            assertEquals(c.label, "あいうえお", editorState.composing.toString())
            assertEquals(c.label, 3, editorState.highlightBoundary())
            assertEquals(c.label, 5, editorState.underlineEnd())

            // Right #1 -> "あいうえ・お" (MUST NOT duplicate 'え')
            Reflect.callInstanceMethod<Unit>(
                service,
                "actionInRightKeyPressed",
                ClassParameter.from(GestureType::class.java, GestureType.Tap),
                ClassParameter.from(String::class.java, inputFlow.value),
            )
            assertEquals(c.label, "あいうえ", inputFlow.value)
            assertEquals(c.label, "お", tailRef.get())
            assertEquals(c.label, "あいうえお", editorState.composing.toString())
            assertEquals(c.label, 4, editorState.highlightBoundary())
            assertEquals(c.label, 5, editorState.underlineEnd())

            // Right #2 -> "あいうえお・" (MUST NOT duplicate 'お')
            Reflect.callInstanceMethod<Unit>(
                service,
                "actionInRightKeyPressed",
                ClassParameter.from(GestureType::class.java, GestureType.Tap),
                ClassParameter.from(String::class.java, inputFlow.value),
            )
            assertEquals(c.label, "あいうえお", inputFlow.value)
            assertEquals(c.label, "", tailRef.get())
            assertEquals(c.label, "あいうえお", editorState.composing.toString())
            assertEquals(c.label, 5, editorState.highlightBoundary())
            assertEquals(c.label, 5, editorState.underlineEnd())

            // Right #3 -> no-op at end
            Reflect.callInstanceMethod<Unit>(
                service,
                "actionInRightKeyPressed",
                ClassParameter.from(GestureType::class.java, GestureType.Tap),
                ClassParameter.from(String::class.java, inputFlow.value),
            )
            assertEquals(c.label, "あいうえお", editorState.composing.toString())

            // Verify delayed finalize timer (when flickOnly=false) also preserves exact text
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
            assertEquals(c.label, "あいうえお", editorState.composing.toString())

            // Enter commits exact "あいうえお"
            Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
            assertEquals(c.label, "あいうえお", editorState.fullText())
            assertEquals(c.label, "", editorState.composing.toString())
            assertEquals(c.label, "", inputFlow.value)
            assertEquals(c.label, "", tailRef.get())
        }
    }

    @Test
    fun sumireListenerLeftAllTheWayToZeroAndRightBackIncludingLongPress() {
        startImmediateInputCollector()

        listener.onAction(KeyAction.Text("あいうえお"), false)
        assertEquals("あいうえお", editorState.composing.toString())

        // Shrink all 5 chars to tail
        repeat(5) { listener.onAction(KeyAction.MoveCursorLeft, false) }
        assertEquals("", inputFlow.value)
        assertEquals("あいうえお", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())

        // Expand back 1 char via tap (empty input branch), then 2 via tap, then 2 via long-press (handleNonHenkan)
        listener.onAction(KeyAction.MoveCursorRight, false)
        assertEquals("あ", inputFlow.value)
        assertEquals("いうえお", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())
        assertEquals(1, editorState.highlightBoundary())

        listener.onAction(KeyAction.MoveCursorRight, false)
        listener.onAction(KeyAction.MoveCursorRight, false)
        assertEquals("あいう", inputFlow.value)
        assertEquals("えお", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())
        assertEquals(3, editorState.highlightBoundary())

        // Long-press helper path (actionInRightKeyPressed(String) -> handleNonHenkan)
        Reflect.callInstanceMethod<Unit>(
            service,
            "actionInRightKeyPressed",
            ClassParameter.from(String::class.java, inputFlow.value),
        )
        assertEquals("あいうえ", inputFlow.value)
        assertEquals("お", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())
        assertEquals(4, editorState.highlightBoundary())

        Reflect.callInstanceMethod<Unit>(
            service,
            "actionInRightKeyPressed",
            ClassParameter.from(String::class.java, inputFlow.value),
        )
        assertEquals("あいうえお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())
        assertEquals(5, editorState.highlightBoundary())
    }

    @Test
    fun enterWithNonEmptyTailCommitsEntireComposingWithoutDataLoss() {
        startImmediateInputCollector()

        // Case 1: Live conversion OFF, shrink with Left x2, then press Enter
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("あいう", inputFlow.value)
        assertEquals("えお", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())

        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("あいうえお", editorState.fullText())
        assertEquals("", editorState.composing.toString())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())

        // Case 2: Live conversion ON, live candidate applied ("愛飢" + tail "えお"), then press Enter
        editorState.reset()
        Reflect.setField(service, "isLiveConversionEnable", true)
        Reflect.setField(service, "liveConversionStartLength", 2)
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        // Simulate live conversion applying candidate "愛飢" for "あいう"
        Reflect.callInstanceMethod<Unit>(
            service,
            "applyFirstSuggestion",
            ClassParameter.from(
                Candidate::class.java,
                Candidate(string = "愛飢", type = 1.toByte(), length = 3.toUByte(), score = 0),
            ),
        )
        assertEquals("愛飢えお", editorState.composing.toString())

        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("愛飢えお", editorState.fullText())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())

        // Case 3: Live conversion ON, deferred (not yet written), press Enter -> commits reading + tail
        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("あいう", Reflect.getField<String?>(service, "deferredLiveComposingInput"))

        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("あいうえお", editorState.fullText())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
    }

    @Test
    fun liveConversionOnRangeExtendAppliesTailCorrectly() {
        startImmediateInputCollector()
        Reflect.setField(service, "isLiveConversionEnable", true)
        Reflect.setField(service, "isFlickOnlyMode", true)
        Reflect.setField(service, "liveConversionStartLength", 2)

        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("あいう", inputFlow.value)
        assertEquals("えお", tailRef.get())

        // Extend right -> deferred for "あいうえ" with tail "お"
        listener.onAction(KeyAction.MoveCursorRight, false)
        assertEquals("あいうえ", inputFlow.value)
        assertEquals("お", tailRef.get())
        assertEquals("あいうえ", Reflect.getField<String?>(service, "deferredLiveComposingInput"))

        // Simulate live conversion result for "あいうえ"
        Reflect.callInstanceMethod<Unit>(
            service,
            "applyFirstSuggestion",
            ClassParameter.from(
                Candidate::class.java,
                Candidate(string = "愛飢え", type = 1.toByte(), length = 4.toUByte(), score = 0),
            ),
        )
        assertEquals("愛飢えお", editorState.composing.toString())
        assertEquals(3, editorState.highlightBoundary())
        assertEquals(4, editorState.underlineEnd())
    }

    @Test
    fun candidateCommitAndOnUpdateSelectionTailPromotionNeverDuplicatesTail() {
        startImmediateInputCollector()

        // Narrow to "あいう・えお", commit "愛飢", then simulate editor onUpdateSelection(no composing)
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        val historyBeforeCommit = editorState.composingHistory.size

        Reflect.callInstanceMethod<Unit>(
            service,
            "commitLearnedCandidate",
            ClassParameter.from(String::class.java, "あいう"),
            ClassParameter.from(String::class.java, "愛飢"),
        )
        assertEquals("愛飢", editorState.beforeCursor)
        assertEquals("えお", tailRef.get())
        // Must NOT emit a spurious setComposingText("えお", 1) flicker before commitText("愛飢", 1).
        assertEquals(historyBeforeCommit, editorState.composingHistory.size)

        // Editor reports composing finished -> onUpdateSelection promotes tail "えお" into _inputString
        service.onUpdateSelection(0, 0, 2, 2, -1, -1)
        assertEquals("えお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("えお", editorState.composing.toString())
        assertEquals("愛飢えお", editorState.fullText())

        // Partial candidate commit WITH existing tail: "あいうえ・お", pick candidate "愛" (len=2)
        // Must preserve both remaining input ("うえ") AND existing tail ("お") -> "うえお".
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("あいうえ", inputFlow.value)
        assertEquals("お", tailRef.get())
        val historyBeforePartialCommit = editorState.composingHistory.size

        Reflect.callInstanceMethod<Unit>(
            service,
            "handlePartialOrExcessLength",
            ClassParameter.from(String::class.java, "あいうえ"),
            ClassParameter.from(
                Candidate::class.java,
                Candidate(string = "愛", type = 1.toByte(), length = 2.toUByte(), score = 0),
            ),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
        )
        assertEquals("愛", editorState.beforeCursor)
        assertEquals("うえお", tailRef.get())
        assertEquals(historyBeforePartialCommit, editorState.composingHistory.size)

        service.onUpdateSelection(0, 0, 1, 1, -1, -1)
        assertEquals("うえお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("うえお", editorState.composing.toString())
        assertEquals("愛うえお", editorState.fullText())
    }

    @Test
    fun bunsetsuSpaceSplitKeepsTailAndEntersHenkanBeforeComposingRender() {
        startImmediateInputCollector()
        Reflect.setField(service, "bunsetsuSeparation", true)
        Reflect.setField(service, "bunsetsuCursorMove", false)
        Reflect.setField(service, "bunsetsuPositionList", listOf(2, 5))

        listener.onAction(KeyAction.Text("あいうえお"), false)
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleJapaneseModeSpaceKeyWithBunsetsu",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(List::class.java, emptyList<Candidate>()),
            ClassParameter.from(String::class.java, "あいうえお"),
        )

        assertTrue(isHenkanRef.get())
        assertEquals("あい", inputFlow.value)
        assertEquals("うえお", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())
        assertEquals(2, editorState.highlightBoundary())
        assertEquals(5, editorState.underlineEnd())
    }

    @Test
    fun commitAndInsertSpaceWithTailDoesNotReinsertTailAsComposing() {
        startImmediateInputCollector()
        listener.onAction(KeyAction.Text("abcde"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("abc", inputFlow.value)
        assertEquals("de", tailRef.get())

        Reflect.callInstanceMethod<Unit>(service, "handleCommitAndInsertSpace")

        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("", editorState.composing.toString())
        assertEquals("abc de", editorState.fullText())
    }

    @Test
    fun deleteWithTailAndDeleteDeferredSingleCharBehaveCleanly() {
        startImmediateInputCollector()

        // Backspace in middle of composing ("あいう・えお")
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.Delete, false)
        assertEquals("あい", inputFlow.value)
        assertEquals("えお", tailRef.get())
        assertEquals("あいえお", editorState.composing.toString())
        assertEquals(2, editorState.highlightBoundary())
        assertEquals(4, editorState.underlineEnd())

        // Delete remaining two chars before tail -> composing becomes "えお" (no highlight)
        listener.onAction(KeyAction.Delete, false)
        listener.onAction(KeyAction.Delete, false)
        assertEquals("", inputFlow.value)
        assertEquals("えお", tailRef.get())
        assertEquals("えお", editorState.composing.toString())

        // Right extends back into "え・お" and Enter commits "えお"
        listener.onAction(KeyAction.MoveCursorRight, false)
        assertEquals("え", inputFlow.value)
        assertEquals("お", tailRef.get())
        assertEquals("えお", editorState.composing.toString())
        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("えお", editorState.fullText())

        // Deferred live conversion single-char delete must not emit spurious setComposingText("", 0)
        editorState.reset()
        Reflect.setField(service, "isLiveConversionEnable", true)
        Reflect.setField(service, "isFlickOnlyMode", true)
        Reflect.setField(service, "liveConversionStartLength", 1)
        listener.onAction(KeyAction.Text("あ"), false)
        assertEquals("あ", Reflect.getField<String?>(service, "deferredLiveComposingInput"))
        val writesBeforeDelete = editorState.composingSetCount

        Reflect.callInstanceMethod<Unit>(
            service,
            "deleteStringCommon",
            ClassParameter.from(String::class.java, "あ"),
        )
        assertEquals("", inputFlow.value)
        assertNull(Reflect.getField<String?>(service, "deferredLiveComposingInput"))
        assertEquals(writesBeforeDelete, editorState.composingSetCount)
    }

    @Test
    fun helperTransitionsWithTailNeverCorruptEditorComposing() {
        startImmediateInputCollector()

        // 1. restoreCompositionState (Undo/Redo)
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        Reflect.callInstanceMethod<Unit>(
            service,
            "restoreCompositionState",
            ClassParameter.from(String::class.java, "かき"),
            ClassParameter.from(String::class.java, "くけ"),
        )
        assertEquals("かき", inputFlow.value)
        assertEquals("くけ", tailRef.get())
        assertEquals("かきくけ", editorState.composing.toString())
        assertEquals(2, editorState.highlightBoundary())
        assertEquals(4, editorState.underlineEnd())

        // 2. commitUtilityCandidate with non-empty tail
        editorState.reset()
        Reflect.callInstanceMethod<Unit>(
            service,
            "commitUtilityCandidate",
            ClassParameter.from(String::class.java, "42"),
        )
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("42", editorState.fullText())
        assertEquals("", editorState.composing.toString())
        assertFalse(editorState.composingHistory.contains("くけ"))

        // 3. setKeyTouch while in Henkan mode with tail
        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setKeyTouch",
            ClassParameter.from(Char::class.javaPrimitiveType, 'か'),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
        )
        assertFalse(isHenkanRef.get())
        assertEquals("か", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("か", editorState.composing.toString())
        assertEquals("あいうえおか", editorState.fullText())

        // 4. prepareForGemmaHandwriting with non-empty tail must NOT re-insert tail after finishComposingText
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        Reflect.callInstanceMethod<Unit>(service, "prepareForGemmaHandwriting")
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("", editorState.composing.toString())
        assertEquals("あいうえお", editorState.fullText())

        // 5. SwitchToNextIme with non-empty tail and active henkan clears henkan & commits entire composing
        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        isHenkanRef.set(true)
        listener.onAction(KeyAction.SwitchToNextIme, false)
        assertFalse(isHenkanRef.get())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("", editorState.composing.toString())
        assertEquals("あいうえお", editorState.fullText())

        // 6. cancelFloatingCandidateConversion with non-empty tail must NOT append old tail to restoredInput
        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "cancelFloatingCandidateConversion",
            ClassParameter.from(String::class.java, "あいうえお"),
        )
        assertFalse(isHenkanRef.get())
        assertEquals("あいうえお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())

        // 7. setComposingTextAfterEdit defensively clamps span bounds even if stringInTail outlives spannable
        editorState.reset()
        tailRef.set("えお")
        Reflect.callInstanceMethod<Unit>(
            service,
            "setComposingTextAfterEdit",
            ClassParameter.from(String::class.java, "えお"),
            ClassParameter.from(SpannableString::class.java, SpannableString("えお")),
            ClassParameter.from(Int::class.javaPrimitiveType, 0xFF0000FF.toInt()),
            ClassParameter.from(Int::class.javaObjectType, null),
        )
        assertEquals("えお", editorState.composing.toString())
        assertEquals(2, editorState.underlineEnd())
        tailRef.set("")
    }

    @Test
    fun zigzagRangeMovesSingleCharAndEmojiPreserveEveryCharacter() {
        startImmediateInputCollector()

        // 1. Long zigzag sequence across 10 characters
        val original = "あいうえおかきくけこ"
        listener.onAction(KeyAction.Text(original), false)
        assertEquals(original, editorState.composing.toString())

        val deltas = listOf(-1, -1, -1, -1, -1, -1, +1, +1, -1, -1, -1, +1, +1, +1, +1, +1, -1, -1, -1, -1, -1, -1, -1, -1, -1, +1, +1, +1, +1, +1, +1, +1, +1, +1, +1, +1)
        var expectedLen = original.length
        for (d in deltas) {
            if (d < 0) {
                listener.onAction(KeyAction.MoveCursorLeft, false)
                expectedLen = (expectedLen - 1).coerceAtLeast(0)
            } else {
                listener.onAction(KeyAction.MoveCursorRight, false)
                expectedLen = (expectedLen + 1).coerceAtMost(original.length)
            }
            assertEquals(original.substring(0, expectedLen), inputFlow.value)
            assertEquals(original.substring(expectedLen), tailRef.get())
            assertEquals(original, editorState.composing.toString())
            if (expectedLen > 0) {
                assertEquals(expectedLen, editorState.highlightBoundary())
                assertEquals(original.length, editorState.underlineEnd())
            }
        }
        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals(original, editorState.fullText())

        // 2. Single-character boundary ("あ")
        editorState.reset()
        listener.onAction(KeyAction.Text("あ"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("", inputFlow.value)
        assertEquals("あ", tailRef.get())
        assertEquals("あ", editorState.composing.toString())
        listener.onAction(KeyAction.MoveCursorRight, false)
        assertEquals("あ", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あ", editorState.composing.toString())
        listener.onAction(KeyAction.MoveCursorRight, false)
        assertEquals("あ", editorState.composing.toString())
        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("あ", editorState.fullText())

        // 3. Emoji surrogate-pair range moves never split or lose characters
        editorState.reset()
        listener.onAction(KeyAction.Text("あ😀い"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("あ😀", inputFlow.value)
        assertEquals("い", tailRef.get())
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("あ", inputFlow.value)
        assertEquals("😀い", tailRef.get())
        listener.onAction(KeyAction.MoveCursorRight, false)
        assertEquals("あ😀", inputFlow.value)
        assertEquals("い", tailRef.get())
        assertEquals("あ😀い", editorState.composing.toString())
        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("あ😀い", editorState.fullText())
    }

    @Test
    fun midComposingTypingDakutenForwardDeleteAndEmptyInputEnterPreserveAllText() {
        startImmediateInputCollector()

        // 1. Typing in middle of composing ("あいう・えお" + "か" -> "あいうか・えお")
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.Text("か"), false)
        assertEquals("あいうか", inputFlow.value)
        assertEquals("えお", tailRef.get())
        assertEquals("あいうかえお", editorState.composing.toString())
        assertEquals(4, editorState.highlightBoundary())

        // 2. Dakuten toggle while tail is non-empty ("あいうか・えお" -> "あいうが・えお")
        listener.onAction(KeyAction.ToggleDakuten, false)
        assertEquals("あいうが", inputFlow.value)
        assertEquals("えお", tailRef.get())
        assertEquals("あいうがえお", editorState.composing.toString())

        // 3. Forward delete eats tail one char at a time without losing prefix
        Reflect.callInstanceMethod<Unit>(service, "handleDeleteAfterCursor")
        assertEquals("あいうが", inputFlow.value)
        assertEquals("お", tailRef.get())
        assertEquals("あいうがお", editorState.composing.toString())
        Reflect.callInstanceMethod<Unit>(service, "handleDeleteAfterCursor")
        assertEquals("あいうが", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あいうが", editorState.composing.toString())
        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("あいうが", editorState.fullText())

        // 4. Typing at position 0 (input="", tail="あいう") inserts before tail
        editorState.reset()
        listener.onAction(KeyAction.Text("あいう"), false)
        repeat(3) { listener.onAction(KeyAction.MoveCursorLeft, false) }
        assertEquals("", inputFlow.value)
        assertEquals("あいう", tailRef.get())
        listener.onAction(KeyAction.Text("か"), false)
        assertEquals("か", inputFlow.value)
        assertEquals("あいう", tailRef.get())
        assertEquals("かあいう", editorState.composing.toString())
        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("かあいう", editorState.fullText())

        // 5. Enter when input="" and tail="あいうえお" commits full tail without duplication
        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        repeat(5) { listener.onAction(KeyAction.MoveCursorLeft, false) }
        assertEquals("", inputFlow.value)
        assertEquals("あいうえお", tailRef.get())
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleEmptyInputEnterKey",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
        // Simulate editor selection update right after finishComposingText
        service.onUpdateSelection(0, 0, 5, 5, -1, -1)
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("", editorState.composing.toString())
        assertEquals("あいうえお", editorState.fullText())
    }

    @Test
    fun henkanCancelPreservesRealTailAndClearsOnlySyntheticPartialTail() {
        startImmediateInputCollector()

        // Case A: User narrowed range ("あいう・えお"), entered Henkan, then cancels with Delete
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        isHenkanRef.set(true)
        Reflect.setField(service, "isFirstClickHasStringTail", true)
        Reflect.setField(service, "suggestionClickNum", 1)

        Reflect.callInstanceMethod<Unit>(service, "cancelHenkanByLongPressDeleteKey")
        assertFalse(isHenkanRef.get())
        assertEquals("あいう", inputFlow.value)
        assertEquals("えお", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())

        // Case B: Bunsetsu split ("きょうは・いいてんき"), then cancels with Delete -> keeps "いいてんき"
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        Reflect.setField(service, "bunsetsuSeparation", true)
        Reflect.setField(service, "bunsetsuCursorMove", false)
        Reflect.setField(service, "bunsetsuPositionList", listOf(4, 9))
        listener.onAction(KeyAction.Text("きょうはいいてんき"), false)
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleJapaneseModeSpaceKeyWithBunsetsu",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(List::class.java, emptyList<Candidate>()),
            ClassParameter.from(String::class.java, "きょうはいいてんき"),
        )
        assertEquals("きょうは", inputFlow.value)
        assertEquals("いいてんき", tailRef.get())

        Reflect.callInstanceMethod<Unit>(service, "cancelHenkanByLongPressDeleteKey")
        assertFalse(isHenkanRef.get())
        assertEquals("きょうは", inputFlow.value)
        assertEquals("いいてんき", tailRef.get())
        assertEquals("きょうはいいてんき", editorState.composing.toString())
    }

    @Test
    fun chainedMultiSegmentCommitsProduceExactFinalSentence() {
        startImmediateInputCollector()

        // "あいうえお" -> narrow "あい・うえお" -> commit "愛" -> narrow "うえ・お" -> commit "上" -> Enter "お"
        listener.onAction(KeyAction.Text("あいうえお"), false)
        repeat(3) { listener.onAction(KeyAction.MoveCursorLeft, false) }
        assertEquals("あい", inputFlow.value)
        assertEquals("うえお", tailRef.get())

        Reflect.callInstanceMethod<Unit>(
            service,
            "commitLearnedCandidate",
            ClassParameter.from(String::class.java, "あい"),
            ClassParameter.from(String::class.java, "愛"),
        )
        service.onUpdateSelection(0, 0, 1, 1, -1, -1)
        assertEquals("うえお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("うえお", editorState.composing.toString())

        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("うえ", inputFlow.value)
        assertEquals("お", tailRef.get())
        Reflect.callInstanceMethod<Unit>(
            service,
            "commitLearnedCandidate",
            ClassParameter.from(String::class.java, "うえ"),
            ClassParameter.from(String::class.java, "上"),
        )
        service.onUpdateSelection(1, 1, 2, 2, -1, -1)
        assertEquals("お", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("お", editorState.composing.toString())

        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("", editorState.composing.toString())
        assertEquals("愛上お", editorState.fullText())
    }

    @Test
    fun suppressSuggestionsPasswordModePreservesTailAcrossRangeResizeAndEnter() {
        startImmediateInputCollector()
        Reflect.setField(service, "suppressSuggestions", true)

        listener.onAction(KeyAction.Text("abcde"), false)
        assertEquals("abcde", editorState.composing.toString())

        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("abc", inputFlow.value)
        assertEquals("de", tailRef.get())
        assertEquals("abcde", editorState.composing.toString())

        listener.onAction(KeyAction.MoveCursorRight, false)
        assertEquals("abcd", inputFlow.value)
        assertEquals("e", tailRef.get())
        assertEquals("abcde", editorState.composing.toString())

        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("abcde", editorState.fullText())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
    }

    @Test
    fun liveConversionStartLengthThresholdsAndToggleModePreserveAllText() {
        startImmediateInputCollector()

        for (flickOnly in listOf(true, false)) {
            for (startLen in listOf(1, 2, 4)) {
                editorState.reset()
                tailRef.set("")
                inputFlow.value = ""
                isHenkanRef.set(false)
                Reflect.setField(service, "isLiveConversionEnable", true)
                Reflect.setField(service, "isFlickOnlyMode", flickOnly)
                Reflect.setField(service, "liveConversionStartLength", startLen)
                val label = "flickOnly=$flickOnly startLen=$startLen"

                listener.onAction(KeyAction.Text("あいうえお"), false)
                // Shrink down to 1 char (below threshold when startLen > 1)
                repeat(4) { listener.onAction(KeyAction.MoveCursorLeft, false) }
                assertEquals(label, "あ", inputFlow.value)
                assertEquals(label, "いうえお", tailRef.get())

                // Extend back across threshold to 4 chars ("あいうえ・お")
                repeat(3) { listener.onAction(KeyAction.MoveCursorRight, false) }
                assertEquals(label, "あいうえ", inputFlow.value)
                assertEquals(label, "お", tailRef.get())

                if (!flickOnly) {
                    // Toggle mode writes pre-edit immediately even with Live Conversion ON
                    assertEquals(label, "あいうえお", editorState.composing.toString())
                    assertEquals(label, 4, editorState.highlightBoundary())
                }

                // Enter before live candidate arrives must never lose any character
                Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
                assertEquals(label, "あいうえお", editorState.fullText())
                assertEquals(label, "", inputFlow.value)
                assertEquals(label, "", tailRef.get())
            }
        }
    }

    @Test
    fun floatingModeAndLongPressLeftRightInterleavingPreserveAllText() {
        startImmediateInputCollector()
        Reflect.setField(service, "isKeyboardFloatingMode", true)
        Reflect.setField(service, "isFlickOnlyMode", true)
        Reflect.setField(service, "isLiveConversionEnable", false)

        listener.onAction(KeyAction.Text("かきくけこ"), false)
        assertEquals("かきくけこ", editorState.composing.toString())

        // Long-press Left x4 via updateLeftInputString -> "か・きくけこ"
        repeat(4) {
            Reflect.callInstanceMethod<Unit>(
                service,
                "updateLeftInputString",
                ClassParameter.from(String::class.java, inputFlow.value),
            )
            assertEquals("かきくけこ", editorState.composing.toString())
        }
        assertEquals("か", inputFlow.value)
        assertEquals("きくけこ", tailRef.get())

        // Long-press Right x2 via actionInRightKeyPressed(String) -> "かきく・けこ"
        repeat(2) {
            Reflect.callInstanceMethod<Unit>(
                service,
                "actionInRightKeyPressed",
                ClassParameter.from(String::class.java, inputFlow.value),
            )
            assertEquals("かきくけこ", editorState.composing.toString())
        }
        assertEquals("かきく", inputFlow.value)
        assertEquals("けこ", tailRef.get())
        assertEquals(3, editorState.highlightBoundary())

        // Long-press Left x3 to 0 -> "・かきくけこ"
        repeat(3) {
            Reflect.callInstanceMethod<Unit>(
                service,
                "updateLeftInputString",
                ClassParameter.from(String::class.java, inputFlow.value),
            )
            assertEquals("かきくけこ", editorState.composing.toString())
        }
        assertEquals("", inputFlow.value)
        assertEquals("かきくけこ", tailRef.get())

        // Long-press Right x5 all the way to end -> "かきくけこ・"
        repeat(5) {
            Reflect.callInstanceMethod<Unit>(
                service,
                "actionInRightKeyPressed",
                ClassParameter.from(String::class.java, inputFlow.value),
            )
            assertEquals("かきくけこ", editorState.composing.toString())
        }
        assertEquals("かきくけこ", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals(5, editorState.highlightBoundary())

        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("かきくけこ", editorState.fullText())
    }

    @Test
    fun englishSpaceKeyPhysicalBunsetsuSplitAndDeleteKeyHighlightSettingWorkWithTail() {
        startImmediateInputCollector()

        // 1. English/Number space key with non-empty input & tail
        listener.onAction(KeyAction.Text("abcde"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSpaceKeyActionEnglishAndNumberNotEmpty",
            ClassParameter.from(String::class.java, "abc"),
            ClassParameter.from(String::class.java, " "),
        )
        assertFalse(isHenkanRef.get())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("", editorState.composing.toString())
        assertEquals("abc de", editorState.fullText())

        // 2. English/Number space key with empty input & non-empty tail
        editorState.reset()
        listener.onAction(KeyAction.Text("de"), false)
        repeat(2) { listener.onAction(KeyAction.MoveCursorLeft, false) }
        assertEquals("", inputFlow.value)
        assertEquals("de", tailRef.get())
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSpaceKeyActionEnglishAndNumberEmpty",
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("", editorState.composing.toString())
        assertEquals(" de", editorState.fullText())

        // 3. Physical keyboard bunsetsu split + cancelFloatingCandidateConversion
        editorState.reset()
        listener.onAction(KeyAction.Text("きょうはいいてんき"), false)
        val splitApplied = Reflect.callInstanceMethod<Boolean>(
            service,
            "applyPhysicalBunsetsuSplit",
            ClassParameter.from(String::class.java, "きょうはいいてんき"),
            ClassParameter.from(List::class.java, listOf(4, 9)),
        )
        assertTrue(splitApplied)
        assertTrue(isHenkanRef.get())
        assertEquals("きょうは", inputFlow.value)
        assertEquals("いいてんき", tailRef.get())
        assertEquals("きょうはいいてんき", editorState.composing.toString())
        assertEquals(4, editorState.highlightBoundary())

        Reflect.callInstanceMethod<Unit>(
            service,
            "cancelFloatingCandidateConversion",
            ClassParameter.from(String::class.java, "きょうはいいてんき"),
        )
        assertFalse(isHenkanRef.get())
        assertEquals("きょうはいいてんき", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("きょうはいいてんき", editorState.composing.toString())

        // 4. deleteKeyHighLight = false cancels Henkan on Delete tap and preserves real tail
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        Reflect.setField(service, "deleteKeyHighLight", false)
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        isHenkanRef.set(true)
        Reflect.setField(service, "isFirstClickHasStringTail", true)
        Reflect.setField(service, "suggestionClickNum", 1)
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleDeleteKeyTap",
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(List::class.java, emptyList<Candidate>()),
        )
        assertFalse(isHenkanRef.get())
        assertEquals("あいう", inputFlow.value)
        assertEquals("えお", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())
    }
}

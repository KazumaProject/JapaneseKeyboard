package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.os.SystemClock
import android.text.Selection
import android.text.SpannableStringBuilder
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.spy
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LongTextCursorJumpAndOrphanedComposingTest {

    private class WindowedFakeEditor(
        initialText: String = "",
        var windowStartOffset: Int = 0,
        var forceNullExtractedText: Boolean = false,
        var selectAllContextActionResult: Boolean = true,
    ) : BaseInputConnection(View(ApplicationProvider.getApplicationContext()), true) {
        val content = SpannableStringBuilder(initialText)
        val setSelectionCalls = mutableListOf<Pair<Int, Int>>()
        var selectAllContextActionCalls = 0
        var finishComposingCalls = 0

        init {
            Selection.setSelection(content, initialText.length)
        }

        override fun getEditable() = content

        override fun setSelection(start: Int, end: Int): Boolean {
            setSelectionCalls.add(start to end)
            return super.setSelection(start, end)
        }

        override fun finishComposingText(): Boolean {
            finishComposingCalls++
            return super.finishComposingText()
        }

        override fun performContextMenuAction(id: Int): Boolean {
            if (id == android.R.id.selectAll) {
                selectAllContextActionCalls++
                if (selectAllContextActionResult) {
                    Selection.setSelection(content, 0, content.length)
                    return true
                }
                return false
            }
            return super.performContextMenuAction(id)
        }

        override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? {
            if (forceNullExtractedText) return null
            val start = windowStartOffset.coerceIn(0, content.length)
            val selStart = Selection.getSelectionStart(content)
            val selEnd = Selection.getSelectionEnd(content)
            return ExtractedText().apply {
                startOffset = start
                partialStartOffset = -1
                partialEndOffset = -1
                text = content.subSequence(start, content.length)
                selectionStart = (selStart - start).coerceAtLeast(0)
                selectionEnd = (selEnd - start).coerceAtLeast(0)
            }
        }

        fun composingStart(): Int = getComposingSpanStart(content)
        fun composingEnd(): Int = getComposingSpanEnd(content)
        fun selectionStart(): Int = Selection.getSelectionStart(content)
        fun selectionEnd(): Int = Selection.getSelectionEnd(content)
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val testScope = CoroutineScope(Dispatchers.Main.immediate)

    private fun createService(editor: WindowedFakeEditor): IMEService {
        return spy(
            IMEService().also { raw ->
                ReflectionHelpers.callInstanceMethod<Unit>(
                    raw,
                    "attachBaseContext",
                    ClassParameter.from(Context::class.java, context),
                )
            }
        ).also { svc ->
            doReturn(editor).`when`(svc).getCurrentInputConnection()
            doReturn(org.mockito.Mockito.mock(android.app.Dialog::class.java)).`when`(svc).window
            ReflectionHelpers.setField(svc, "ioScope", testScope)
            ReflectionHelpers.setField(
                svc,
                "listAdapter",
                org.mockito.Mockito.mock(
                    com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter::class.java
                ),
            )
            ReflectionHelpers.setField(
                svc,
                "composingTextArbiter",
                ComposingTextArbiter(
                    writeComposingText = { text, cursorPosition -> editor.setComposingText(text, cursorPosition) },
                    finishComposingText = { editor.finishComposingText() },
                ),
            )
            ReflectionHelpers.setField(svc, "scope", testScope)
            svc.appPreference = org.mockito.Mockito.mock(AppPreference::class.java)
            svc.zenzRuntimeClient = org.mockito.Mockito.mock(
                com.kazumaproject.markdownhelperkeyboard.zenz.runtime.ZenzRuntimeClient::class.java,
            )
            ReflectionHelpers.setField(svc, "cursorInputTracking", false)
        }
    }

    @After
    fun tearDown() {
        testScope.cancel()
    }

    @Test
    fun orphanedComposingSpanOutsideSelectionIsFinishedInsteadOfSnappingCursorTenLinesBack() {
        val lines = (1..20).joinToString("\n") { "これは長いメモの${it}行目の文章です。" }
        val editor = WindowedFakeEditor(lines)
        val service = createService(editor)
        val inputFlow = ReflectionHelpers.getField<MutableStateFlow<String>>(service, "_inputString")
        val tailRef = ReflectionHelpers.getField<AtomicReference<String>>(service, "stringInTail")

        // Compose on line 5, leaving an active SPAN_COMPOSING ~10 lines above the bottom.
        val line5Pos = lines.indexOf("5行目")
        Selection.setSelection(editor.content, line5Pos)
        inputFlow.value = "てすと"
        tailRef.set("のこり")
        service.setComposingText("てすとのこり", 1)
        val compStart = editor.composingStart()
        val compEnd = editor.composingEnd()
        assertEquals(line5Pos, compStart)
        assertEquals(line5Pos + 6, compEnd)

        // Simulate Google Keep moving Selection ~10 lines down to the bottom of the note while
        // leaving the old SPAN_COMPOSING intact (candidatesStart/End != -1).
        val bottomPos = editor.content.length
        Selection.setSelection(editor.content, bottomPos)
        service.onUpdateSelection(
            oldSelStart = compEnd,
            oldSelEnd = compEnd,
            newSelStart = bottomPos,
            newSelEnd = bottomPos,
            candidatesStart = compStart,
            candidatesEnd = compEnd,
        )

        // Orphaned SPAN_COMPOSING must be stripped immediately and local preedit/tail cleared.
        assertEquals("Orphaned composing span must be cleared", -1, editor.composingStart())
        assertEquals("Orphaned composing span end must be cleared", -1, editor.composingEnd())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())

        // Typing at the bottom must insert at bottomPos, NOT snap back 10 lines up to line5Pos!
        inputFlow.value = "か"
        service.setComposingText("か", 1)
        assertEquals("Cursor must stay at bottom after typing", bottomPos + 1, editor.selectionStart())
        assertTrue(
            "Typed text must be appended at the bottom of the note",
            editor.content.toString().endsWith("か"),
        )

        // Delayed async onUpdateSelection(bottomPos, bottomPos, bottomPos, bottomPos, -1, -1) echo
        // from finishComposingText() must NOT wipe the newly started "_inputString = か"!
        service.onUpdateSelection(
            oldSelStart = bottomPos,
            oldSelEnd = bottomPos,
            newSelStart = bottomPos,
            newSelEnd = bottomPos,
            candidatesStart = -1,
            candidatesEnd = -1,
        )
        assertEquals("Delayed finishComposingText echo must not wipe new preedit", "か", inputFlow.value)
    }

    @Test
    fun windowedLongTextSelectionOperationsRespectExtractedTextStartOffset() {
        val prefix = "あ".repeat(600) // Simulates >10 lines before the ExtractedText window
        val suffix = "テスト「」"
        val editor = WindowedFakeEditor(prefix + suffix, windowStartOffset = 500)
        val service = createService(editor)

        // 1. moveCursorLeftBySelection after committing paired brackets "「」" must move to
        //    absStart - 1 (604), NOT relStart - 1 (104, which jumps 500 chars / ~10 lines back!).
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "moveCursorLeftBySelection",
            ClassParameter.from(String::class.java, "「」"),
        )
        // Allow IO coroutine to complete and dispatch back onto Main looper.
        Thread.sleep(100)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(
            "moveCursorLeftBySelection must add extracted.startOffset",
            prefix.length + suffix.length - 1,
            editor.selectionStart(),
        )

        // 2. extendOrShrinkLeftOneChar / extendOrShrinkSelectionRight / clearSelection must add startOffset.
        val posBeforeExtend = editor.selectionStart()
        ReflectionHelpers.callInstanceMethod<Unit>(service, "extendOrShrinkLeftOneChar")
        assertEquals(posBeforeExtend - 1, editor.selectionStart())
        assertEquals(posBeforeExtend, editor.selectionEnd())

        ReflectionHelpers.callInstanceMethod<Unit>(service, "extendOrShrinkSelectionRight")
        assertEquals(posBeforeExtend, editor.selectionStart())
        assertEquals(posBeforeExtend, editor.selectionEnd())

        // Create a selection and clear it via clearSelection() -> must collapse at absEnd, not relEnd.
        ReflectionHelpers.callInstanceMethod<Unit>(service, "extendOrShrinkLeftOneChar")
        ReflectionHelpers.callInstanceMethod<Unit>(service, "clearSelection")
        assertEquals(posBeforeExtend, editor.selectionStart())
        assertEquals(posBeforeExtend, editor.selectionEnd())

        // 3. selectAllText() must use performContextMenuAction(selectAll) so windowed long text selects all.
        ReflectionHelpers.callInstanceMethod<Unit>(service, "selectAllText")
        assertEquals(1, editor.selectAllContextActionCalls)
        assertEquals(0, editor.selectionStart())
        assertEquals(editor.content.length, editor.selectionEnd())

        // Fallback when performContextMenuAction returns false must still add startOffset.
        editor.selectAllContextActionResult = false
        Selection.setSelection(editor.content, posBeforeExtend)
        ReflectionHelpers.callInstanceMethod<Unit>(service, "selectAllText")
        assertEquals(0, editor.selectionStart())
        assertEquals(editor.content.length, editor.selectionEnd())
    }

    @Test
    fun setSpaceKeyActionEnglishAndNumberNotEmptyRespectsStartOffsetAndNullExtractedText() {
        val prefix = "A".repeat(400)
        val editor = WindowedFakeEditor(prefix, windowStartOffset = 300)
        val service = createService(editor)
        val tailRef = ReflectionHelpers.getField<AtomicReference<String>>(service, "stringInTail")
        val inputFlow = ReflectionHelpers.getField<MutableStateFlow<String>>(service, "_inputString")

        // Compose "hello" + tail "world" at end of long text.
        inputFlow.value = "hello"
        tailRef.set("world")
        service.setComposingText("helloworld", 1)

        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "setSpaceKeyActionEnglishAndNumberNotEmpty",
            ClassParameter.from(String::class.java, "hello"),
            ClassParameter.from(String::class.java, " "),
        )
        assertEquals(
            "Cursor must land after 'hello ' using startOffset, not jump 300 chars back",
            prefix.length + "hello ".length,
            editor.selectionStart(),
        )

        // When getExtractedText returns null, coordinate-free commitText(tail, 0) + commitText(insert+space, 1)
        // must still place the caret cleanly between "foo " and "bar" without jumping to offset 0!
        editor.forceNullExtractedText = true
        editor.setSelectionCalls.clear()
        val endBeforeSecond = editor.content.length
        Selection.setSelection(editor.content, endBeforeSecond)
        inputFlow.value = "foo"
        tailRef.set("bar")
        service.setComposingText("foobar", 1)
        // Also simulate followPreeditBoundary == true (caret between "foo" and "bar")
        Selection.setSelection(editor.content, endBeforeSecond + 3)
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "setSpaceKeyActionEnglishAndNumberNotEmpty",
            ClassParameter.from(String::class.java, "foo"),
            ClassParameter.from(String::class.java, " "),
        )
        assertTrue(
            "Must not call setSelection when using coordinate-free batch commit",
            editor.setSelectionCalls.isEmpty(),
        )
        assertEquals(
            "Caret must land cleanly after 'foo ' before 'bar'",
            endBeforeSecond + "foo ".length,
            editor.selectionStart(),
        )
        assertTrue(editor.content.toString().endsWith("foo bar"))
    }

    @Test
    fun windowHiddenAndFinishInputViewStripActiveComposingSpan() {
        val editor = WindowedFakeEditor("前文")
        val service = createService(editor)
        val inputFlow = ReflectionHelpers.getField<MutableStateFlow<String>>(service, "_inputString")
        val isHenkanRef = ReflectionHelpers.getField<AtomicBoolean>(service, "isHenkan")

        inputFlow.value = "てすと"
        isHenkanRef.set(true)
        service.setComposingText("テスト", 1)
        assertEquals(2, editor.composingStart())

        service.onWindowHidden()

        assertEquals("onWindowHidden must strip active SPAN_COMPOSING", -1, editor.composingStart())
        assertEquals("", inputFlow.value)
        assertEquals(false, isHenkanRef.get())

        // Also when inputString is empty but editor has preview/voice composing span tracked via cursorWrittenComposing:
        service.setComposingText("音声", 1)
        assertTrue(editor.composingStart() >= 0)
        service.onWindowHidden()
        assertEquals("onWindowHidden must strip preview/voice SPAN_COMPOSING even when inputString is empty", -1, editor.composingStart())
    }

    @Test
    fun customFlickKeyboardCursorModeInitializesFromLastTouchCoordinatesInsteadOfOrigin() {
        val flickView = FlickKeyboardView(context)
        val dispatched = mutableListOf<KeyAction>()
        flickView.setOnKeyboardActionListener(object : FlickKeyboardView.OnKeyboardActionListener {
            override fun onPress(action: KeyAction) = Unit
            override fun onAction(action: KeyAction, isFlick: Boolean) {
                dispatched.add(action)
            }
            override fun onActionLongPress(action: KeyAction) = Unit
            override fun onActionUpAfterLongPress(action: KeyAction) = Unit
            override fun onFlickDirectionChanged(direction: com.kazumaproject.custom_keyboard.data.FlickDirection) = Unit
            override fun onFlickActionLongPress(action: KeyAction) = Unit
            override fun onFlickActionUpAfterLongPress(action: KeyAction, isFlick: Boolean) = Unit
        })

        val downTime = SystemClock.uptimeMillis()
        // Finger presses Space key far from (0, 0), e.g. (500f, 600f).
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 500f, 600f, 0)
        flickView.dispatchTouchEvent(down)
        down.recycle()

        // Long-press activates cursor mode while finger is still at (500f, 600f).
        flickView.setCursorMode(true)

        // Small jitter move to (505f, 605f) (< 30px threshold) MUST NOT jump cursor from (0, 0)!
        val move = MotionEvent.obtain(downTime, downTime + 400, MotionEvent.ACTION_MOVE, 505f, 605f, 0)
        flickView.dispatchTouchEvent(move)
        move.recycle()

        assertTrue(
            "First small move after setCursorMode(true) must not emit spurious cursor jumps, got=$dispatched",
            dispatched.isEmpty(),
        )
    }
}

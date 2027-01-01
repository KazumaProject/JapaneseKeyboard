package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.os.Looper
import android.text.Selection
import android.text.SpannableStringBuilder
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.SurroundingText
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.flick.FlickTextPreviewEvent
import com.kazumaproject.core.domain.flick.FlickTextSelection
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TEXT_MACRO
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshCoordinator
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.FlickPreviewSource
import com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.zenz.runtime.ZenzRuntimeClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.spy
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IMEServiceComposingSwipeLiveConversionTest {

    private class FakeEditor : BaseInputConnection(View(ApplicationProvider.getApplicationContext()), true) {
        val content = SpannableStringBuilder()
        var setComposingCalls = 0
        var rejectNextWrite = false
        private var batchDepth = 0
        var exposeSurroundingText = true

        override fun getSurroundingText(beforeLength: Int, afterLength: Int, flags: Int): SurroundingText? =
            if (exposeSurroundingText) super.getSurroundingText(beforeLength, afterLength, flags) else null

        init {
            Selection.setSelection(content, 0)
        }

        override fun getEditable() = content

        override fun beginBatchEdit(): Boolean {
            batchDepth++
            return super.beginBatchEdit()
        }

        override fun endBatchEdit(): Boolean {
            batchDepth = (batchDepth - 1).coerceAtLeast(0)
            return super.endBatchEdit()
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            setComposingCalls++
            if (rejectNextWrite) {
                rejectNextWrite = false
                return false
            }
            return super.setComposingText(text, newCursorPosition)
        }

        fun composingStart(): Int = getComposingSpanStart(content)
        fun composingEnd(): Int = getComposingSpanEnd(content)
        fun selectionStart(): Int = Selection.getSelectionStart(content)
        fun selectionEnd(): Int = Selection.getSelectionEnd(content)
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val editor = FakeEditor()
    private var nowUptimeMs = 10_000L

    private val service = spy(
        IMEService().also { raw ->
            ReflectionHelpers.callInstanceMethod<Unit>(
                raw,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, context),
            )
        }
    ).also {
        doReturn(editor).`when`(it).getCurrentInputConnection()
        ReflectionHelpers.setField(it, "editorSelectionDispatcher", Dispatchers.Unconfined)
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
                    val finished = editor.finishComposingText()
                    if (finished) ReflectionHelpers.setField(it, "cursorWrittenComposing", null)
                    finished
                },
                copyText = { text -> android.text.SpannableString(text) },
            ),
        )
        it.appPreference = mock(AppPreference::class.java)
        it.zenzRuntimeClient = mock(ZenzRuntimeClient::class.java)
        ReflectionHelpers.setField(it, "listAdapter", mock(FloatingCandidateListAdapter::class.java))
        ReflectionHelpers.setField(
            it,
            "runtimeInputSharedPreferences",
            PreferenceManager.getDefaultSharedPreferences(context),
        )
        ReflectionHelpers.setField(it, "qwertyGlideInputCoordinator", mock(QwertyGlideInputCoordinator::class.java))
        ReflectionHelpers.setField(it, "isLiveConversionEnable", true)
        ReflectionHelpers.setField(it, "liveConversionStartLength", 1)
        ReflectionHelpers.setField(it, "isFlickOnlyMode", true)
        ReflectionHelpers.setField(it, "delayTime", 500)
        it.uptimeMillisProvider = { nowUptimeMs }
    }

    private val inputFlow: MutableStateFlow<String>
        get() = ReflectionHelpers.getField(service, "_inputString")
    private val tailRef: AtomicReference<String>
        get() = ReflectionHelpers.getField(service, "stringInTail")
    private val refreshCoordinator: CandidateRefreshCoordinator
        get() = ReflectionHelpers.getField(service, "candidateRefreshCoordinator")

    @After
    fun cleanup() {
        listOf("scope", "ioScope").forEach {
            ReflectionHelpers.getField<CoroutineScope>(service, it).cancel()
        }
    }

    private fun applyLiveCandidate(
        reading: String,
        candidate: Candidate,
        tail: String = "",
        cachedSegments: Map<String, List<CandidateConversionSegment>> = emptyMap(),
    ) {
        inputFlow.value = reading
        tailRef.set(tail)
        if (cachedSegments.isNotEmpty()) {
            ReflectionHelpers.setField(service, "latestCandidateSegmentInput", reading)
            ReflectionHelpers.setField(service, "latestCandidateSegmentsByString", cachedSegments)
        }
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "applyFirstSuggestion",
            ClassParameter.from(Candidate::class.java, candidate),
        )
        // Deliver editor's confirmation for the composing write.
        val start = editor.composingStart()
        val end = editor.composingEnd()
        val sel = editor.selectionStart()
        service.onUpdateSelection(sel, sel, sel, sel, start, end)
    }

    private fun liveDelayMs(): Long =
        ReflectionHelpers.callInstanceMethod(service, "liveConversionApplyDelayMillis")

    private fun swipeCaretTo(offset: Int) {
        val prevSel = editor.selectionStart()
        val start = editor.composingStart()
        val end = editor.composingEnd()
        val target = start + offset
        Selection.setSelection(editor.content, target)
        service.onUpdateSelection(prevSel, prevSel, target, target, start, end)
        shadowOf(Looper.getMainLooper()).idle()
        // Echo back the composing text update if IMEService rewrote it.
        val nextStart = editor.composingStart()
        val nextEnd = editor.composingEnd()
        val nextSel = editor.selectionStart()
        if (nextStart != start || nextEnd != end || nextSel != target) {
            service.onUpdateSelection(target, target, nextSel, nextSel, nextStart, nextEnd)
        }
    }

    @Test
    fun tappingPrefixCandidatePromotesTailOnceEvenWhenInputIsRenderedImmediately() = runBlocking {
        ReflectionHelpers.setField(service, "isLiveConversionEnable", false)
        inputFlow.value = "あした"
        tailRef.set("はいいてんき")
        service.setComposingText("あしたはいいてんき", 1)

        // Mirror Main.immediate: render each change before the StateFlow setter returns.
        val mainView = mock(MainLayoutBinding::class.java)
        val observer = launch(Dispatchers.Unconfined) {
            inputFlow.drop(1).collect { input ->
                ReflectionHelpers.callInstanceMethod<Unit>(
                    service,
                    "processInputString",
                    ClassParameter.from(String::class.java, input),
                    ClassParameter.from(MainLayoutBinding::class.java, mainView),
                )
            }
        }
        val candidate = Candidate(string = "明日", type = 1, length = 3u, score = 100)
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "setCandidateClick",
            ClassParameter.from(Candidate::class.java, candidate),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, listOf(candidate)),
        )
        assertEquals("明日", editor.content.toString())
        service.onUpdateSelection(9, 9, 2, 2, -1, -1)
        observer.cancel()

        assertEquals("明日はいいてんき", editor.content.toString())
        assertEquals(2, editor.composingStart())
        assertEquals(8, editor.composingEnd())
        assertEquals("はいいてんき", inputFlow.value)
        assertEquals("", tailRef.get())
    }

    @Test
    fun draggingInsidePreeditMovesTheBoundaryInBothDirectionsWithoutSelectingText() {
        editor.commitText("前後", 1)
        editor.setSelection(1, 1)
        inputFlow.value = "あいうえお"
        service.setComposingText(inputFlow.value, 1)
        service.onUpdateSelection(1, 1, 6, 6, 1, 6)

        // EditText first selects a word, then reports individual caret moves.
        Selection.setSelection(editor.content, 2, 5)
        service.onUpdateSelection(6, 6, 2, 5, 1, 6)
        assertEquals(1, editor.composingStart())
        assertEquals(6, editor.composingEnd())
        assertEquals(2, editor.selectionStart())
        assertEquals(2, editor.selectionEnd())
        assertEquals("あ", inputFlow.value)
        assertEquals("いうえお", tailRef.get())
        service.onUpdateSelection(2, 5, 2, 2, 1, 6)

        for (offset in listOf(2, 4, 0, 5, 2)) {
            swipeCaretTo(offset)
            assertEquals("あいうえお".take(offset), inputFlow.value)
            assertEquals("あいうえお".drop(offset), tailRef.get())
            assertEquals(1 + offset, editor.selectionStart())
            assertEquals(1 + offset, editor.selectionEnd())
            assertEquals("前あいうえお後", editor.content.toString())
        }
    }

    @Test
    fun delayedDragNotificationsDoNotRewriteAnEarlierSplitOrBlockARealReversal() {
        val reading = "あしたはとうきょうにいきます"
        editor.commitText("前後", 1)
        editor.setSelection(1, 1)
        inputFlow.value = reading
        service.setComposingText(reading, 1)
        service.onUpdateSelection(1, 1, 15, 15, 1, 15)
        swipeCaretTo(8)

        // The editor has received both moves before the IME handles the first notification.
        editor.setSelection(8, 8)
        editor.setSelection(7, 7)
        val writes = editor.setComposingCalls
        service.onUpdateSelection(9, 9, 8, 8, 1, 15)
        // The next notification has not reached the IME even after the main queue drains.
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(writes, editor.setComposingCalls)
        assertEquals(7, editor.selectionStart())
        service.onUpdateSelection(8, 8, 7, 7, 1, 15)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(reading.take(6), inputFlow.value)
        assertEquals(reading.drop(6), tailRef.get())

        // Returning to a previously visited position is a real edit when the caret is there.
        swipeCaretTo(7)
        assertEquals(reading.take(7), inputFlow.value)
        assertEquals(reading.drop(7), tailRef.get())
        assertEquals("前${reading}後", editor.content.toString())
        assertEquals(8, editor.selectionStart())
    }

    @Test
    fun finalMoveInTheSameFrameIsNotOverwrittenByThePreviousCaret() {
        // Keep the vsync clock separate from draining the main message queue.
        ShadowChoreographer.setPaused(true)
        inputFlow.value = "あいうえお"
        service.setComposingText(inputFlow.value, 1)
        service.onUpdateSelection(0, 0, 5, 5, 0, 5)
        val writes = editor.setComposingCalls
        editor.setSelection(4, 4)
        service.onUpdateSelection(5, 5, 4, 4, 0, 5)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(writes, editor.setComposingCalls)

        // The last MOVE reaches the editor one main-loop turn later, before touch-up.
        editor.setSelection(3, 3)
        service.onUpdateSelection(4, 4, 3, 3, 0, 5)
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        repeat(2) { main.idleFor(ShadowChoreographer.getFrameDelay().plusMillis(1)) }
        assertEquals(writes + 1, editor.setComposingCalls)
        assertEquals(3, editor.selectionStart())
        assertEquals("あいう", inputFlow.value)
        assertEquals("えお", tailRef.get())
    }

    @Test
    fun queuedMovesSettleAfterReleaseEvenWithoutEditorSnapshots() {
        val reading = "あしたはとうきょうにいきます"
        inputFlow.value = reading
        service.setComposingText(reading, 1)
        service.onUpdateSelection(0, 0, 14, 14, 0, 14)

        val reads = StandardTestDispatcher()
        ReflectionHelpers.setField(service, "editorSelectionDispatcher", reads)
        editor.exposeSurroundingText = false
        val writes = editor.setComposingCalls
        editor.setSelection(9, 9)
        service.onUpdateSelection(14, 14, 9, 9, 0, 14)
        shadowOf(Looper.getMainLooper()).idle()

        // Two more moves arrive while the first read is in flight. A write to 9 or 6
        // would move the caret back and generate another notification after release.
        editor.setSelection(3, 3)
        service.onUpdateSelection(9, 9, 6, 6, 0, 14)
        service.onUpdateSelection(6, 6, 3, 3, 0, 14)
        shadowOf(Looper.getMainLooper()).idle()
        reads.scheduler.runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(writes, editor.setComposingCalls)
        reads.scheduler.runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3, editor.selectionStart())
        assertEquals(reading.take(3), inputFlow.value)
        assertEquals(reading.drop(3), tailRef.get())
        assertEquals(writes + 1, editor.setComposingCalls)
    }

    @Test
    fun pendingDragCannotSplitANewReadingWhileTheEditorReturnsItsSelection() {
        val reads = StandardTestDispatcher()
        ReflectionHelpers.setField(service, "editorSelectionDispatcher", reads)
        val reading = "あしたはとうきょうにいきます"
        inputFlow.value = reading
        service.setComposingText(reading, 1)
        service.onUpdateSelection(0, 0, 14, 14, 0, 14)
        editor.setSelection(3, 3)
        service.onUpdateSelection(14, 14, 3, 3, 0, 14)

        // While the editor read is in flight, the next key can change the reading
        // before live conversion writes the corresponding display.
        shadowOf(Looper.getMainLooper()).idle()
        val writes = editor.setComposingCalls
        inputFlow.value = reading + "お"
        reads.scheduler.runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(reading + "お", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals(writes, editor.setComposingCalls)
    }

    @Test
    fun tenKeyInputKeepsTheCaretAtTheSplitBeforeTheGestureFinishes() {
        val reading = "あしたはとうきょうにいきます"
        inputFlow.value = reading
        service.setComposingText(reading, 1)
        service.onUpdateSelection(0, 0, 14, 14, 0, 14)
        swipeCaretTo(3)

        fun preview(event: FlickTextPreviewEvent) {
            ReflectionHelpers.callInstanceMethod<Unit>(
                service,
                "handleFlickTextPreview",
                ClassParameter.from(FlickTextPreviewEvent::class.java, event),
                ClassParameter.from(FlickPreviewSource::class.java, FlickPreviewSource.TENKEY),
            )
        }
        val selection = FlickTextSelection("ち", isFlick = true)
        preview(FlickTextPreviewEvent.Started(1L, selection))
        preview(FlickTextPreviewEvent.CommitPending(1L, selection))
        // TenKey dispatches the key synchronously before emitting Finished.
        inputFlow.value += "ち"
        service.setComposingText(inputFlow.value + tailRef.get(), 1)
        preview(FlickTextPreviewEvent.Finished(1L))
        assertEquals("あしたちはとうきょうにいきます", editor.content.toString())
        assertEquals(4, editor.selectionStart())
        assertEquals(4, editor.selectionEnd())
    }

    @Test
    fun retryingARejectedWordSelectionWriteKeepsTheNewSplit() {
        inputFlow.value = "あしたは"
        service.setComposingText(inputFlow.value, 1)
        service.onUpdateSelection(0, 0, 4, 4, 0, 4)
        Selection.setSelection(editor.content, 2, 4)
        editor.rejectNextWrite = true
        service.onUpdateSelection(4, 4, 2, 4, 0, 4)
        assertEquals("あし", inputFlow.value)
        assertEquals("たは", tailRef.get())
        assertEquals(2, editor.selectionStart())
        assertEquals(2, editor.selectionEnd())
    }

    @Test
    fun wordSelectionStartingAtTheCurrentBoundaryDoesNotExpandItBeforeTheDrag() {
        val reading = "あしたはとうきょうにいきます"
        inputFlow.value = reading
        service.setComposingText(reading, 1)
        service.onUpdateSelection(0, 0, 14, 14, 0, 14)
        swipeCaretTo(6)
        Selection.setSelection(editor.content, 6, 9)
        service.onUpdateSelection(6, 6, 6, 9, 0, 14)
        assertEquals(6, editor.selectionStart())
        assertEquals(6, editor.selectionEnd())
        assertEquals("あしたはとう", inputFlow.value)
        assertEquals("きょうにいきます", tailRef.get())
    }

    @Test
    fun selectingBackToAnExistingKeyboardSplitLeavesNoNativeSelection() {
        inputFlow.value = "あした"
        tailRef.set("はとう")
        service.setComposingText("あしたはとう", 1)
        service.onUpdateSelection(0, 0, 6, 6, 0, 6)
        Selection.setSelection(editor.content, 6, 3)
        service.onUpdateSelection(6, 6, 6, 3, 0, 6)
        assertEquals(3, editor.selectionStart())
        assertEquals(3, editor.selectionEnd())
        assertEquals("あした", inputFlow.value)
        assertEquals("はとう", tailRef.get())
    }

    @Test
    fun selectionCrossingThePreeditBoundaryStillFinishesComposition() {
        editor.commitText("前後", 1)
        editor.setSelection(1, 1)
        inputFlow.value = "あいうえお"
        service.setComposingText(inputFlow.value, 1)
        service.onUpdateSelection(1, 1, 6, 6, 1, 6)

        Selection.setSelection(editor.content, 3, 7)
        service.onUpdateSelection(6, 6, 3, 7, 1, 6)
        assertEquals(-1, editor.composingStart())
        assertEquals("", inputFlow.value)
        assertEquals(3, editor.selectionStart())
        assertEquals(7, editor.selectionEnd())
    }

    @Test
    fun continuousSwipeOnLiveConvertedTextHoldsLiveConversionUntilFingerSettles() {
        val reading = "あしたはとうきょうにいきます"
        val segments = listOf(
            CandidateConversionSegment(0, 3, "明日"),
            CandidateConversionSegment(3, 4, "は"),
            CandidateConversionSegment(4, 9, "東京"),
            CandidateConversionSegment(9, 10, "に"),
            CandidateConversionSegment(10, 12, "行き"),
            CandidateConversionSegment(12, 14, "ます"),
        )
        applyLiveCandidate(
            reading = reading,
            candidate = Candidate(
                string = "明日は東京に行きます",
                type = 1,
                length = reading.length.toUByte(),
                score = 100,
                conversionSegments = segments,
            ),
        )
        assertEquals("明日は東京に行きます", editor.content.toString())
        assertEquals(0L, liveDelayMs())

        // First swipe step moves left from 10 to 8 ("明日は東京に行き|ます").
        swipeCaretTo(8)
        assertEquals("あしたはとうきょうにいき", inputFlow.value)
        assertEquals("ます", tailRef.get())
        assertEquals(reading, editor.content.toString())
        assertEquals(12, editor.selectionStart())
        assertEquals(300L, liveDelayMs())

        // Continuing to swipe 100ms later keeps stable raw text and extends the settle hold.
        nowUptimeMs += 100L
        swipeCaretTo(10)
        assertEquals("あしたはとうきょうに", inputFlow.value)
        assertEquals("いきます", tailRef.get())
        assertEquals(reading, editor.content.toString())
        assertEquals(10, editor.selectionStart())
        assertEquals(300L, liveDelayMs())

        // After 250ms, still holding; after 300ms, live conversion can apply.
        nowUptimeMs += 250L
        assertEquals(50L, liveDelayMs())
        nowUptimeMs += 50L
        assertEquals(0L, liveDelayMs())
    }

    @Test
    fun learnedAndZenzCandidatesWithoutInlineSegmentsRemainSwipable() {
        val reading = "あしたはとうきょう"
        val cachedSegments = mapOf(
            "明日は東京" to listOf(
                CandidateConversionSegment(0, 3, "明日"),
                CandidateConversionSegment(3, 4, "は"),
                CandidateConversionSegment(4, 9, "東京"),
            )
        )
        // Learned candidate has conversionSegments = emptyList(), but cached engine segments exist.
        applyLiveCandidate(
            reading = reading,
            candidate = Candidate(
                string = "明日は東京",
                type = 2,
                length = reading.length.toUByte(),
                score = 50,
                conversionSegments = emptyList(),
            ),
            cachedSegments = cachedSegments,
        )
        swipeCaretTo(1)
        assertEquals("あした", inputFlow.value)
        assertEquals("はとうきょう", tailRef.get())
        assertEquals(3, editor.selectionStart())

        // Zenz / unsegmented live candidate with no cached segments at all still allows swiping.
        ReflectionHelpers.setField(service, "latestCandidateSegmentInput", "")
        ReflectionHelpers.setField(service, "latestCandidateSegmentsByString", emptyMap<String, List<CandidateConversionSegment>>())
        applyLiveCandidate(
            reading = reading,
            candidate = Candidate(
                string = "明日は東京",
                type = 33,
                length = reading.length.toUByte(),
                score = 10,
                conversionSegments = emptyList(),
            ),
        )
        swipeCaretTo(3)
        assertTrue("Expected prefix to shrink below full reading, got '${inputFlow.value}'", inputFlow.value.length in 1 until reading.length)
        assertEquals(reading, inputFlow.value + tailRef.get())
        assertEquals(inputFlow.value.length, editor.selectionStart())
    }

    @Test
    fun swipingLeftIntoFinalConvertedSegmentShrinksPrefixInsteadOfNoOp() {
        applyLiveCandidate(
            reading = "あした",
            tail = "はとうきょう",
            candidate = Candidate(
                string = "明日",
                type = 1,
                length = 3u,
                score = 100,
                conversionSegments = listOf(CandidateConversionSegment(0, 3, "明日")),
            ),
        )
        ReflectionHelpers.setField(service, "followPreeditBoundary", true)
        // Move caret to boundary (offset 2, after "明日") and sync expectation.
        Selection.setSelection(editor.content, 2)
        service.onUpdateSelection(8, 8, 2, 2, 0, 8)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("あした", inputFlow.value)

        // Now swipe left into "明日" (offset 1). It should shrink to "あ" + "したはとうきょう".
        swipeCaretTo(1)
        assertEquals("あ", inputFlow.value)
        assertEquals("したはとうきょう", tailRef.get())
        assertEquals("あしたはとうきょう", editor.content.toString())
        assertEquals(1, editor.selectionStart())
    }

    @Test
    fun rapidBackAndForthSwipePublishesCandidateRefreshAndAvoidsDuplicateComposingWrite() {
        val reading = "あしたはとうきょう"
        inputFlow.value = reading
        tailRef.set("")
        service.setComposingText(reading, 1)
        service.onUpdateSelection(0, 0, reading.length, reading.length, 0, reading.length)

        // Rapidly swipe 9 -> 4 -> 3 -> 4 before inputString.collect runs.
        swipeCaretTo(4)
        val rev1 = refreshCoordinator.requests.value
        assertEquals(CandidateShowFlag.Updating, rev1.flag)
        assertEquals("あしたは", rev1.input)

        swipeCaretTo(3)
        swipeCaretTo(4)
        val rev3 = refreshCoordinator.requests.value
        assertEquals(CandidateShowFlag.Updating, rev3.flag)
        assertEquals("あしたは", rev3.input)
        assertTrue(rev3.revision > rev1.revision)

        // When processInputString runs for the matched boundary, it must not write composing text again
        // nor clear the live-conversion settle hold.
        val callsBefore = editor.setComposingCalls
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "processInputString",
            ClassParameter.from(String::class.java, "あしたは"),
            ClassParameter.from(MainLayoutBinding::class.java, mock(MainLayoutBinding::class.java)),
        )
        assertEquals(callsBefore, editor.setComposingCalls)
        assertEquals(300L, liveDelayMs())

        // A real typing edit clears the settle hold immediately.
        inputFlow.value = "あしたはか"
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "processInputString",
            ClassParameter.from(String::class.java, "あしたはか"),
            ClassParameter.from(MainLayoutBinding::class.java, mock(MainLayoutBinding::class.java)),
        )
        assertEquals(0L, liveDelayMs())
    }

    @Test
    fun coalescedRangeChangeWithUserDragIsProcessedWhileUnbatchedEndEchoIsIgnored() {
        val reading = "あしたはとうきょうにいきます"
        val segments = listOf(
            CandidateConversionSegment(0, 3, "明日"),
            CandidateConversionSegment(3, 4, "は"),
            CandidateConversionSegment(4, 9, "東京"),
            CandidateConversionSegment(9, 10, "に"),
            CandidateConversionSegment(10, 12, "行き"),
            CandidateConversionSegment(12, 14, "ます"),
        )
        applyLiveCandidate(
            reading = reading,
            candidate = Candidate(
                string = "明日は東京に行きます",
                type = 1,
                length = reading.length.toUByte(),
                score = 100,
                conversionSegments = segments,
            ),
        )
        // First swipe to 8 writes raw 14-char text with caret at 12, while cursorNativeComposingRange is still 0..10.
        Selection.setSelection(editor.content, 8)
        service.onUpdateSelection(10, 10, 8, 8, 0, 10)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("あしたはとうきょうにいき", inputFlow.value)
        assertEquals(12, editor.selectionStart())

        // Unbatched intermediate setComposingText(..., 1) echo at offset 14 (text.length) must be ignored.
        service.onUpdateSelection(8, 8, 14, 14, 0, 14)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("あしたはとうきょうにいき", inputFlow.value)
        assertEquals("ます", tailRef.get())

        // Reset cursorNativeComposingRange to 0..10 to simulate a coalesced range-change + user drag to 11.
        ReflectionHelpers.setField(service, "cursorNativeComposingRange", 0..10)
        Selection.setSelection(editor.content, 11)
        service.onUpdateSelection(8, 8, 11, 11, 0, 14)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("あしたはとうきょうにい", inputFlow.value)
        assertEquals("きます", tailRef.get())
    }

    @Test
    fun tappingStalePreSwipeCandidateBeforeRefreshIsIgnoredUntilNewRangeCandidatesPublish() {
        val tokyo = Candidate(
            string = "東京",
            type = 1,
            length = 5u,
            score = 100,
            conversionSegments = listOf(CandidateConversionSegment(0, 5, "東京")),
        )
        applyLiveCandidate(
            reading = "とうきょう",
            candidate = tokyo,
        )
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "publishSuggestionCandidates",
            ClassParameter.from(String::class.java, "とうきょう"),
            ClassParameter.from(List::class.java, listOf(tokyo)),
            ClassParameter.from(List::class.java, listOf(tokyo)),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        assertEquals("東京", editor.content.toString())

        // Shrink range inside "東京" (offset 1) -> prefix "とう", tail "きょう".
        swipeCaretTo(1)
        assertEquals("とう", inputFlow.value)
        assertEquals("きょう", tailRef.get())
        assertEquals("とうきょう", editor.content.toString())

        // Before candidate refresh for "とう" completes, tapping stale "東京" must NOT commit it.
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "setCandidateClick",
            ClassParameter.from(Candidate::class.java, tokyo),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, listOf(tokyo)),
        )
        assertEquals("とう", inputFlow.value)
        assertEquals("きょう", tailRef.get())
        assertEquals("とうきょう", editor.content.toString())
        assertEquals(0, editor.composingStart())
        assertEquals(5, editor.composingEnd())

        // Once candidates for the resized range "とう" are published, tapping a still-visible old
        // "東京" row mid-transition must still be ignored, while tapping fresh "東" commits cleanly.
        val tou = Candidate(
            string = "東",
            type = 1,
            length = 2u,
            score = 100,
            conversionSegments = listOf(CandidateConversionSegment(0, 2, "東")),
        )
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "publishSuggestionCandidates",
            ClassParameter.from(String::class.java, "とう"),
            ClassParameter.from(List::class.java, listOf(tou)),
            ClassParameter.from(List::class.java, listOf(tou)),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "setCandidateClick",
            ClassParameter.from(Candidate::class.java, tokyo),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, listOf(tokyo)),
        )
        assertEquals("とう", inputFlow.value)
        assertEquals("きょう", tailRef.get())
        assertEquals("とうきょう", editor.content.toString())
        assertEquals(0, editor.composingStart())
        assertEquals(5, editor.composingEnd())

        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "setCandidateClick",
            ClassParameter.from(Candidate::class.java, tou),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, listOf(tou)),
        )
        assertEquals("東", editor.content.toString())
        assertEquals("", inputFlow.value)
        assertEquals("きょう", tailRef.get())
    }

    @Test
    fun tappingStaleReadingTextMacroAfterRangeShrinkIsIgnored() {
        val tokyo = Candidate(
            string = "東京",
            type = 1,
            length = 5u,
            score = 100,
            conversionSegments = listOf(CandidateConversionSegment(0, 5, "東京")),
        )
        val macro = Candidate(
            string = "東京都",
            type = CANDIDATE_TYPE_TEXT_MACRO,
            length = 5u,
            score = 0,
            sourceId = 42L,
        )
        applyLiveCandidate(
            reading = "とうきょう",
            candidate = tokyo,
        )
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "publishSuggestionCandidates",
            ClassParameter.from(String::class.java, "とうきょう"),
            ClassParameter.from(List::class.java, listOf(macro, tokyo)),
            ClassParameter.from(List::class.java, listOf(macro, tokyo)),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )

        // Shrink range to "とう" + tail "きょう".
        swipeCaretTo(1)
        assertEquals("とう", inputFlow.value)
        assertEquals("きょう", tailRef.get())
        assertEquals("とうきょう", editor.content.toString())

        // Tapping the stale reading macro before refresh completes must not execute or clear tail.
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "setCandidateClick",
            ClassParameter.from(Candidate::class.java, macro),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, listOf(macro, tokyo)),
        )
        assertEquals("とう", inputFlow.value)
        assertEquals("きょう", tailRef.get())
        assertEquals("とうきょう", editor.content.toString())
        assertEquals(0, editor.composingStart())
        assertEquals(5, editor.composingEnd())

        // Even after new candidates for "とう" publish, tapping the old macro row must stay ignored.
        val tou = Candidate(
            string = "東",
            type = 1,
            length = 2u,
            score = 100,
            conversionSegments = listOf(CandidateConversionSegment(0, 2, "東")),
        )
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "publishSuggestionCandidates",
            ClassParameter.from(String::class.java, "とう"),
            ClassParameter.from(List::class.java, listOf(tou)),
            ClassParameter.from(List::class.java, listOf(tou)),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "setCandidateClick",
            ClassParameter.from(Candidate::class.java, macro),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, listOf(macro, tokyo)),
        )
        assertEquals("とう", inputFlow.value)
        assertEquals("きょう", tailRef.get())
        assertEquals("とうきょう", editor.content.toString())
    }

    @Test
    fun suggestionAdapterIgnoresClickOnBoundRowAfterNewCandidatesAreSubmitted() {
        val tokyo = Candidate(string = "東京", type = 1, length = 5u, score = 100)
        val tou = Candidate(string = "東", type = 1, length = 2u, score = 100)
        val clicked = mutableListOf<Candidate>()
        val themed = android.view.ContextThemeWrapper(
            context,
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard,
        )
        val adapter = SuggestionAdapter().apply {
            setOnItemClickListener { candidate, _ -> clicked += candidate }
            suggestions = listOf(tokyo)
        }
        val parent = android.widget.FrameLayout(themed)
        val holder = adapter.onCreateViewHolder(parent, 1)
        val oldItem = ReflectionHelpers.getField<List<Any>>(adapter, "lastSubmittedDisplayItems").single()
        ReflectionHelpers.callInstanceMethod<Unit>(
            adapter,
            "onBindSuggestionViewHolder",
            ClassParameter.from(SuggestionAdapter.SuggestionViewHolder::class.java, holder),
            ClassParameter.from(oldItem.javaClass, oldItem),
        )

        // Submit new candidates ("東") without rebinding the already-visible "東京" ViewHolder.
        adapter.suggestions = listOf(tou)
        holder.itemView.performClick()
        assertTrue("Expected stale bound row click to be ignored, got $clicked", clicked.isEmpty())

        // After rebinding to the new submitted item ("東"), clicking fires normally.
        val newItem = ReflectionHelpers.getField<List<Any>>(adapter, "lastSubmittedDisplayItems").single()
        ReflectionHelpers.callInstanceMethod<Unit>(
            adapter,
            "onBindSuggestionViewHolder",
            ClassParameter.from(SuggestionAdapter.SuggestionViewHolder::class.java, holder),
            ClassParameter.from(newItem.javaClass, newItem),
        )
        holder.itemView.performClick()
        assertEquals(listOf(tou), clicked)
    }
}

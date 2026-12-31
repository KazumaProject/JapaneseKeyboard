package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.Selection
import android.text.SpannableString
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.widget.EditText
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.tabs.TabLayout
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PREDICTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar.BunsetsuEditBarSessionController
import com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar.BunsetsuEditBarUiState
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshCoordinator
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRequestToken
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRequestTracker
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter
import com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CustomKeyboardLiveConversionComposingTest {

    private class RecordingEditTextConnection(
        private val editText: EditText,
        private val onSelectionChanged: (oldSel: Int, newSel: Int, compStart: Int, compEnd: Int) -> Unit,
    ) : BaseInputConnection(editText, true) {
        val setComposingTexts = mutableListOf<String>()
        val commits = mutableListOf<String>()
        var delaySelection = false
        var externalSetTextCount = 0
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

        private fun notifySelection() {
            val content = editable
            val sel = Selection.getSelectionStart(content).coerceAtLeast(0)
            val compStart = getComposingSpanStart(content)
            val compEnd = getComposingSpanEnd(content)
            val old = lastSel
            lastSel = sel
            onSelectionChanged(old, sel, compStart, compEnd)
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            commits.add(text.toString())
            return super.commitText(text, newCursorPosition)
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val ok = super.setComposingText(text, newCursorPosition)
            setComposingTexts.add(text?.toString().orEmpty())
            if (!delaySelection) notifySelection()
            return ok
        }

        fun syncExternalSetText(newText: String) {
            val old = lastSel
            externalSetTextCount++
            editText.setText(newText)
            editText.setSelection(newText.length)
            lastSel = newText.length
            onSelectionChanged(
                old,
                newText.length,
                getComposingSpanStart(editText.text),
                getComposingSpanEnd(editText.text),
            )
        }
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val servicesToCleanup = mutableListOf<IMEService>()

    @After
    fun tearDown() {
        servicesToCleanup.forEach { svc ->
            runCatching { ReflectionHelpers.callInstanceMethod<Unit>(svc, "resetCustomToggleState") }
            listOf("scope", "ioScope").forEach { field ->
                runCatching { ReflectionHelpers.getField<CoroutineScope>(svc, field).cancel() }
            }
        }
        servicesToCleanup.clear()
    }

    private fun createHarness(
        editText: EditText,
        mode: TenKeyQWERTYMode = TenKeyQWERTYMode.Custom,
        liveConversion: Boolean = true,
        flickOnly: Boolean = true,
        delayTimeMs: Int = 1000,
        liveStartLength: Int = 1,
    ): Pair<IMEService, RecordingEditTextConnection> {
        lateinit var serviceRef: IMEService
        val ic = RecordingEditTextConnection(editText) { oldSel, newSel, compStart, compEnd ->
            serviceRef.onUpdateSelection(oldSel, oldSel, newSel, newSel, compStart, compEnd)
        }
        // The input flow captures its owning service. Construct the spy in place so
        // beforeInputStringChange sees the same state as processInputString.
        val service = spy(IMEService::class.java).also {
            ReflectionHelpers.callInstanceMethod<Unit>(
                it,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, context),
            )
            serviceRef = it
            servicesToCleanup.add(it)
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
            it.appPreference = mock(AppPreference::class.java)
            it.zenzRuntimeClient = mock()
            ReflectionHelpers.setField(it, "listAdapter", mock(FloatingCandidateListAdapter::class.java))
            ReflectionHelpers.setField(it, "suggestionAdapter", mock(SuggestionAdapter::class.java))
            ReflectionHelpers.setField(
                it,
                "runtimeInputSharedPreferences",
                PreferenceManager.getDefaultSharedPreferences(context),
            )
            ReflectionHelpers.setField(it, "qwertyGlideInputCoordinator", mock(QwertyGlideInputCoordinator::class.java))
            ReflectionHelpers.getField<MutableStateFlow<TenKeyQWERTYMode>>(it, "_tenKeyQWERTYMode").value = mode
            ReflectionHelpers.setField(it, "isLiveConversionEnable", liveConversion)
            ReflectionHelpers.setField(it, "liveConversionStartLength", liveStartLength)
            ReflectionHelpers.setField(it, "isFlickOnlyMode", flickOnly)
            ReflectionHelpers.setField(it, "delayTime", delayTimeMs)
            ReflectionHelpers.setField(it, "currentInputModeForSession", InputMode.ModeJapanese)
            ReflectionHelpers.setField(it, "stringInTail", AtomicReference(""))
            ReflectionHelpers.setField(it, "customComposingTextPreference", true)
            ReflectionHelpers.setField(it, "inputCompositionBackgroundColor", 0x44112233)
            ReflectionHelpers.setField(it, "inputCompositionAfterBackgroundColor", 0x77556677)
        }
        return service to ic
    }

    private fun inputFlow(service: IMEService): MutableStateFlow<String> =
        ReflectionHelpers.getField(service, "_inputString")

    private fun refreshCoordinator(service: IMEService): CandidateRefreshCoordinator =
        ReflectionHelpers.getField(service, "candidateRefreshCoordinator")

    private fun processInput(
        service: IMEService,
        mainView: MainLayoutBinding,
        reading: String,
        beforeRefresh: () -> Unit = {},
    ) {
        inputFlow(service).value = reading
        beforeRefresh()
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "processInputString",
            ClassParameter.from(String::class.java, reading),
            ClassParameter.from(MainLayoutBinding::class.java, mainView),
        )
    }

    private fun applyLiveCandidate(service: IMEService, reading: String, surface: String) =
        applyLiveCandidate(service, reading, Candidate(surface, 1, reading.length.toUByte(), 100))

    private fun applyLiveCandidate(service: IMEService, reading: String, candidate: Candidate) {
        assertEquals(reading, inputFlow(service).value)
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "applyFirstSuggestion",
            ClassParameter.from(Candidate::class.java, candidate),
        )
    }

    private fun displayRankedCandidates(service: IMEService, reading: String, candidates: List<Candidate>) {
        publishStripCandidates(service, reading, candidates)
        val selected = ReflectionHelpers.callInstanceMethod<Candidate?>(
            service, "candidateForAutomaticApplication",
            ClassParameter.from(String::class.java, reading),
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        applyLiveCandidate(service, reading, requireNotNull(selected))
        val strip = stripContent(service) as CandidateStripContent.Candidates
        assertEquals(candidates, strip.candidates)
        assertEquals(strip.candidates.first(), selected)
    }

    private fun shouldDefer(service: IMEService, input: String): Boolean =
        ReflectionHelpers.callInstanceMethod(
            service,
            "shouldDeferComposingForLiveConversion",
            ClassParameter.from(String::class.java, input),
        )

    private fun stripContent(service: IMEService): CandidateStripContent =
        ReflectionHelpers.getField(service, "currentCandidateStripContent")

    private fun publishStripCandidates(service: IMEService, reading: String, surface: String?): List<Candidate> {
        val candidates = listOfNotNull(surface?.let { Candidate(it, 1, reading.length.toUByte(), 100) })
        return publishStripCandidates(service, reading, candidates)
    }

    private fun publishStripCandidates(service: IMEService, reading: String, candidates: List<Candidate>): List<Candidate> {
        ReflectionHelpers.callInstanceMethod<Unit>(
            service, "publishSuggestionCandidates",
            ClassParameter.from(String::class.java, reading),
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        return candidates
    }

    @Test
    fun eachEditShowsOnlyShortcutsUntilItsCandidatesArriveWithoutDelayingLiveConversion() {
        val mainView = mock(MainLayoutBinding::class.java)
        val (service, ic) = createHarness(EditText(context))
        ReflectionHelpers.setField(service, "isInputViewActive", true)
        val shortcuts = listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI)
        ReflectionHelpers.setField(service, "shortcutTollbarVisibility", true)
        ReflectionHelpers.setField(service, "shortcutToolbarIntegratedInSuggestion", true)
        ReflectionHelpers.setField(service, "currentShortcutItems", shortcuts)
        val waiting = CandidateStripContent.AwaitingCandidates(shortcuts)
        fun publish(reading: String, surface: String) {
            applyLiveCandidate(service, reading, surface)
            val candidates = publishStripCandidates(service, reading, surface)
            assertEquals(CandidateStripContent.Candidates(candidates), stripContent(service))
        }

        processInput(service, mainView, "て")
        assertEquals(waiting, stripContent(service))
        publish("て", "手")
        processInput(service, mainView, "てす")
        assertEquals(waiting, stripContent(service))
        assertTrue(ReflectionHelpers.getField<List<Candidate>>(service, "currentCandidateStripCandidates").isEmpty())
        assertTrue(ReflectionHelpers.getField<List<Candidate>>(service, "currentCandidateStripFullCandidates").isEmpty())
        val superseded = refreshCoordinator(service).requests.value
        processInput(service, mainView, "てすと")
        assertEquals(waiting, stripContent(service))
        assertEquals(listOf("手"), ic.setComposingTexts)
        assertEquals(1L, ReflectionHelpers.getField<Long>(service, "candidatePublishVersion"))

        publish("てすと", "テスト")
        val visible = stripContent(service)
        ReflectionHelpers.callInstanceMethod<Unit>(
            service, "restoreRawComposingTextAfterCandidateFailure",
            ClassParameter.from(superseded.javaClass, superseded),
        )
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(visible, stripContent(service))
        assertEquals(listOf("手", "テスト"), ic.setComposingTexts)

        // A pause must not leave the previous list available on the next edit.
        processInput(service, mainView, "てすとに")
        assertEquals(waiting, stripContent(service))
        publish("てすとに", "テストに")
        assertEquals(listOf("手", "テスト", "テストに"), ic.setComposingTexts)

        // Deleting back to the same reading must wait for the current request's candidates.
        processInput(service, mainView, "てすとにゆ")
        processInput(service, mainView, "てすとに")
        assertEquals(waiting, stripContent(service))
        publish("てすとに", "テスト二")
    }

    @Test
    fun spaceRejectsThePreviousListWhileWaitingAndUsesTheCurrentListWhenReady() {
        val mainView = mock(MainLayoutBinding::class.java)
        val (service, _) = createHarness(EditText(context))
        ReflectionHelpers.setField(service, "isInputViewActive", true)
        fun forSpace(items: List<Candidate>) = ReflectionHelpers.callInstanceMethod<List<Candidate>>(
            service, "candidatesForSpace",
            ClassParameter.from(String::class.java, "てす"),
            ClassParameter.from(List::class.java, items),
            ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, null),
        )
        processInput(service, mainView, "て")
        val previous = publishStripCandidates(service, "て", "手")
        processInput(service, mainView, "てす")
        assertTrue(forSpace(previous).isEmpty())
        val visible = publishStripCandidates(service, "てす", "です")
        assertEquals(visible, forSpace(visible))
        assertEquals(CandidateStripContent.Candidates(visible), stripContent(service))
    }

    @Test
    fun confirmingThenReenteringTheSameReadingWaitsForNewCandidates() {
        val mainView = mock(MainLayoutBinding::class.java)
        val edit = EditText(context)
        val (service, _) = createHarness(edit)
        ReflectionHelpers.setField(service, "isInputViewActive", true)
        processInput(service, mainView, "て")
        processInput(service, mainView, "てす")
        applyLiveCandidate(service, "てす", "です")
        val visible = publishStripCandidates(service, "てす", "です")
        assertEquals(CandidateStripContent.Candidates(visible), stripContent(service))

        ReflectionHelpers.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("", inputFlow(service).value)
        assertEquals("です", edit.text.toString())
        assertEquals(CandidateStripContent.Empty, stripContent(service))

        processInput(service, mainView, "てす")
        assertEquals(CandidateStripContent.AwaitingCandidates(), stripContent(service))
        val next = publishStripCandidates(service, "てす", "テス")
        assertEquals(CandidateStripContent.Candidates(next), stripContent(service))
        processInput(service, mainView, "てすと")
        val subsequent = publishStripCandidates(service, "てすと", "テスト")
        assertEquals(CandidateStripContent.Candidates(subsequent), stripContent(service))
    }

    @Test
    fun deletingAllInputEndsTheWaitEvenWhenTheLastResultWasEmpty() {
        val mainView = mock(MainLayoutBinding::class.java)
        val (service, _) = createHarness(EditText(context))
        ReflectionHelpers.setField(service, "isInputViewActive", true)
        processInput(service, mainView, "て")
        processInput(service, mainView, "てす")
        publishStripCandidates(service, "てす", null)
        assertEquals(CandidateStripContent.AwaitingCandidates(), stripContent(service))

        processInput(service, mainView, "")
        assertEquals(CandidateShowFlag.Idle, refreshCoordinator(service).requests.value.flag)
        processInput(service, mainView, "て")
        val next = publishStripCandidates(service, "て", "手")
        assertEquals(CandidateStripContent.Candidates(next), stripContent(service))
    }

    @Test
    fun awaitingCandidatesExcludesPasswordsAndSurvivesSearchFailure() {
        val mainView = mock(MainLayoutBinding::class.java)
        for (mode in listOf(
            TenKeyQWERTYMode.Default, TenKeyQWERTYMode.Sumire, TenKeyQWERTYMode.Custom,
            TenKeyQWERTYMode.TenKeyQWERTY, TenKeyQWERTYMode.TenKeyQWERTYRomaji,
            TenKeyQWERTYMode.Gojuon, TenKeyQWERTYMode.Morse,
        )) {
            val (service, ic) = createHarness(EditText(context), mode = mode)
            ReflectionHelpers.setField(service, "isInputViewActive", true)
            ReflectionHelpers.setField(service, "currentInputType", InputTypeForIME.TextPassword)
            processInput(service, mainView, "て")
            processInput(service, mainView, "てす")
            assertEquals(CandidateStripContent.Empty, stripContent(service))
            ReflectionHelpers.setField(service, "currentInputType", InputTypeForIME.Text)
            processInput(service, mainView, "てすと")
            assertEquals(CandidateStripContent.AwaitingCandidates(), stripContent(service))
            val request = refreshCoordinator(service).requests.value
            ReflectionHelpers.callInstanceMethod<Unit>(
                service, "restoreRawComposingTextAfterCandidateFailure",
                ClassParameter.from(request.javaClass, request),
            )
            assertEquals(listOf("てすと"), ic.setComposingTexts)
            assertEquals(CandidateStripContent.AwaitingCandidates(), stripContent(service))
        }
    }

    @Test
    fun overlappingEditsWithoutLiveConversionKeepTheReadingInTheEditorAndShowShortcutsUntilReady() {
        val mainView = mock(MainLayoutBinding::class.java)
        val edit = EditText(context)
        val (service, _) = createHarness(edit, liveConversion = false)
        ReflectionHelpers.setField(service, "isInputViewActive", true)
        ReflectionHelpers.setField(service, "shortcutTollbarVisibility", true)
        ReflectionHelpers.setField(service, "shortcutToolbarIntegratedInSuggestion", true)
        ReflectionHelpers.setField(service, "currentShortcutItems", listOf(ShortcutType.SETTINGS))
        processInput(service, mainView, "て")
        processInput(service, mainView, "てす")
        val waiting = CandidateStripContent.AwaitingCandidates(listOf(ShortcutType.SETTINGS))
        assertEquals(waiting, stripContent(service))
        assertEquals("てす", edit.text.toString())
        assertEquals(CandidateShowFlag.Updating, refreshCoordinator(service).requests.value.flag)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertEquals(waiting, stripContent(service))
        val visible = publishStripCandidates(service, "てす", "です")
        assertEquals(CandidateStripContent.Candidates(visible), stripContent(service))
        assertEquals("てす", edit.text.toString())
        assertEquals(0, BaseInputConnection.getComposingSpanStart(edit.text))
        assertEquals(CandidateShowFlag.Updating, refreshCoordinator(service).requests.value.flag)
    }

    @Test
    fun customKeyboardNonToggleKeysDeferRawComposingAndPreventPrematureCommitInAsyncSearchEditor() {
        val mainView = mock(MainLayoutBinding::class.java)
        val handler = Handler(Looper.getMainLooper())
        val mviRoundTripMs = 30L

        for (flickOnly in listOf(true, false)) {
            val editText = EditText(context)
            lateinit var icRef: RecordingEditTextConnection
            var suppressWatcher = false
            editText.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (suppressWatcher) return
                    val emittedQuery = s?.toString().orEmpty()
                    handler.postDelayed({
                        if (editText.text.toString() != emittedQuery) {
                            suppressWatcher = true
                            try {
                                icRef.syncExternalSetText(emittedQuery)
                            } finally {
                                suppressWatcher = false
                            }
                        }
                    }, mviRoundTripMs)
                }
            })

            val (service, ic) = createHarness(
                editText = editText,
                mode = TenKeyQWERTYMode.Custom,
                liveConversion = true,
                flickOnly = flickOnly,
                delayTimeMs = 1000,
                liveStartLength = 1,
            )
            icRef = ic

            val sequence = listOf(
                "て" to "て",
                "てす" to "です",
                "てすと" to "テスト",
                "てすとに" to "テストに",
                "てすとにゆ" to "テストにゆ",
                "てすとにゅ" to "テストニュ",
                "てすとにゅう" to "テストにゅう",
                "てすとにゅうり" to "テストにゅうり",
                "てすとにゅうりよ" to "テストにゅうりよ",
                "てすとにゅうりょ" to "テストにゅう呂",
                "てすとにゅうりょく" to "テスト入力",
            )

            for ((reading, liveSurface) in sequence) {
                val writesBefore = ic.setComposingTexts.size
                processInput(service, mainView, reading)
                // Must NOT write raw hiragana during handleDefaultInput on Custom non-toggle keys.
                assertEquals(
                    "Unexpected raw composing write for reading=$reading (flickOnly=$flickOnly)",
                    writesBefore,
                    ic.setComposingTexts.size,
                )
                assertEquals(CandidateShowFlag.Updating, refreshCoordinator(service).requests.value.flag)
                assertEquals(reading, refreshCoordinator(service).requests.value.input)

                // Live conversion arrives ~10ms later (< 30ms MVI roundtrip) as the single write.
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
                applyLiveCandidate(service, reading, liveSurface)
                assertEquals(writesBefore + 1, ic.setComposingTexts.size)
                assertEquals(liveSurface, ic.setComposingTexts.last())

                // Editor async state sync arrives 30ms later -> text matches -> no setText / no premature commit.
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(120))
                assertEquals(0, ic.externalSetTextCount)
                assertEquals(liveSurface, editText.text.toString())
                assertEquals(0, BaseInputConnection.getComposingSpanStart(editText.text))
                assertEquals(liveSurface.length, BaseInputConnection.getComposingSpanEnd(editText.text))
                assertEquals(reading, inputFlow(service).value)
            }
        }
    }

    @Test
    fun customKeyboardToggleKeyRendersImmediatelyWhileWaitingAndDoesNotDoubleWriteOnTimeout() {
        val editText = EditText(context)
        val mainView = mock(MainLayoutBinding::class.java)
        val (service, ic) = createHarness(
            editText = editText,
            mode = TenKeyQWERTYMode.Custom,
            liveConversion = true,
            flickOnly = true,
            delayTimeMs = 200,
            liveStartLength = 1,
        )

        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "handleCustomToggleText",
            ClassParameter.from(String::class.java, "key_a"),
            ClassParameter.from(List::class.java, listOf("あ", "い")),
            ClassParameter.from(List::class.java, listOf("あ", "い")),
            ClassParameter.from(MainLayoutBinding::class.java, mainView),
        )
        assertEquals("あ", inputFlow(service).value)
        assertFalse("Toggle waiting must not defer composing", shouldDefer(service, "あ"))
        assertEquals("あ", editText.text.toString())
        val preEditBg = editText.text
            .getSpans(0, editText.text.length, BackgroundColorSpan::class.java)
            .last()
            .backgroundColor
        assertEquals(0x44112233, preEditBg)

        val writesDuringWait = ic.setComposingTexts.size
        // When toggle timeout expires while Live Conversion is active, customToggleFinalizeJob
        // must not fire an extra applyRawComposingFallback write that races applyFirstSuggestion.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(210))
        assertEquals(writesDuringWait, ic.setComposingTexts.size)
        assertTrue("After toggle timeout, non-toggle defer applies", shouldDefer(service, "あ"))
    }

    @Test
    fun customKeyboardDoesNotDeferComposingWhenIneligible() {
        val editText = EditText(context)
        val (service, _) = createHarness(
            editText = editText,
            mode = TenKeyQWERTYMode.Custom,
            liveConversion = true,
            flickOnly = true,
            delayTimeMs = 1000,
            liveStartLength = 2,
        )

        // Shorter than liveConversionStartLength
        assertFalse(shouldDefer(service, "て"))
        assertTrue(shouldDefer(service, "てす"))

        // Live conversion OFF
        ReflectionHelpers.setField(service, "isLiveConversionEnable", false)
        assertFalse(shouldDefer(service, "てす"))
        ReflectionHelpers.setField(service, "isLiveConversionEnable", true)

        // English mode
        ReflectionHelpers.setField(service, "currentInputModeForSession", InputMode.ModeEnglish)
        assertFalse(shouldDefer(service, "test"))
        ReflectionHelpers.setField(service, "currentInputModeForSession", InputMode.ModeJapanese)

        // Romaji custom layout with pending trailing ASCII letter vs converted kana
        ReflectionHelpers.setField(service, "isCustomLayoutRomajiMode", true)
        assertFalse(shouldDefer(service, "あk"))
        assertTrue(shouldDefer(service, "あか"))
        ReflectionHelpers.setField(service, "isCustomLayoutRomajiMode", false)

        // Direct mode
        ReflectionHelpers.setField(service, "isCustomLayoutDirectMode", true)
        assertFalse(shouldDefer(service, "てす"))
        ReflectionHelpers.setField(service, "isCustomLayoutDirectMode", false)

        // Guards matching setSuggestionOnView / live conversion skip conditions
        ReflectionHelpers.setField(service, "hasConvertedKatakana", true)
        assertFalse(shouldDefer(service, "てす"))
        ReflectionHelpers.setField(service, "hasConvertedKatakana", false)

        ReflectionHelpers.setField(service, "suppressSuggestions", true)
        assertFalse(shouldDefer(service, "てす"))
        ReflectionHelpers.setField(service, "suppressSuggestions", false)

        ReflectionHelpers.setField(service, "suggestionClickNum", 1)
        assertFalse(shouldDefer(service, "てす"))
        ReflectionHelpers.setField(service, "suggestionClickNum", 0)

        ReflectionHelpers.getField<AtomicBoolean>(service, "isHenkan").set(true)
        assertFalse(shouldDefer(service, "てす"))
        ReflectionHelpers.getField<AtomicBoolean>(service, "isHenkan").set(false)

        // Editor boundary swipe hold active
        service.uptimeMillisProvider = { 10_000L }
        ReflectionHelpers.setField(service, "editorBoundaryLiveConversionNotBeforeUptimeMs", 10_300L)
        assertFalse(shouldDefer(service, "てす"))
        ReflectionHelpers.setField(service, "editorBoundaryLiveConversionNotBeforeUptimeMs", 0L)
        assertTrue(shouldDefer(service, "てす"))
    }

    @Test
    fun customKeyboardRestoresRawComposingTextOnCandidateFailureInBothFlickModes() {
        val mainView = mock(MainLayoutBinding::class.java)
        for (flickOnly in listOf(true, false)) {
            val editText = EditText(context)
            val (service, ic) = createHarness(
                editText = editText,
                mode = TenKeyQWERTYMode.Custom,
                liveConversion = true,
                flickOnly = flickOnly,
                delayTimeMs = 1000,
                liveStartLength = 1,
            )

            processInput(service, mainView, "てすと")
            assertEquals("Raw composing was deferred", 0, ic.setComposingTexts.size)
            val request = refreshCoordinator(service).requests.value

            ReflectionHelpers.callInstanceMethod<Unit>(
                service,
                "restoreRawComposingTextAfterCandidateFailure",
                ClassParameter.from(request.javaClass, request),
            )
            assertEquals("てすと", editText.text.toString())
            assertEquals(0, BaseInputConnection.getComposingSpanStart(editText.text))
            assertEquals(3, BaseInputConnection.getComposingSpanEnd(editText.text))
        }
    }

    @Test
    fun toggleInputWritesEachReadingImmediatelyButKeepsThePreviousRowDisplayOnly() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val mainView = mock(MainLayoutBinding::class.java)
            val edit = EditText(context)
            val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default, flickOnly = false)
            val adapter = SuggestionAdapter()
            ReflectionHelpers.setField(service, "suggestionAdapter", adapter)
            ReflectionHelpers.setField(service, "isInputViewActive", true)
            ReflectionHelpers.setField(service, "shortcutTollbarVisibility", true)
            ReflectionHelpers.setField(service, "shortcutToolbarIntegratedInSuggestion", false)
            val strip = RecyclerView(controller.get()).apply {
                layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
                itemAnimator = null
                this.adapter = adapter
            }
            controller.get().setContentView(strip)
            val clicks = mutableListOf<String>()
            adapter.setOnItemClickListener { item, _ -> clicks.add(item.string) }
            adapter.setOnItemLongClickListener { item, _ -> clicks.add(item.string) }

            fun firstAfterFrame(expected: String) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                val item = strip.findViewHolderForAdapterPosition(0)?.itemView
                assertEquals(expected, item?.findViewById<TextView>(R.id.suggestion_item_text_view)?.text?.toString()?.trim())
                requireNotNull(item).performClick()
                item.performLongClick()
            }

            try {
                processInput(service, mainView, "あし")
                publishStripCandidates(service, "あし", "足")
                firstAfterFrame("足")
                assertEquals(listOf("足", "足"), clicks)
                clicks.clear()

                for (reading in listOf("あした", "あしたは")) {
                    processInput(service, mainView, reading)
                    assertEquals(reading, edit.text.toString())
                    assertTrue(adapter.suggestions.isEmpty())
                    firstAfterFrame("足")
                    assertTrue(clicks.isEmpty())
                }
                assertEquals(listOf("あし", "あした", "あしたは"), connection.setComposingTexts)
                publishStripCandidates(service, "あしたは", "明日は")
                firstAfterFrame("明日は")
                assertEquals(listOf("明日は", "明日は"), clicks)

                // Deleting back to a shorter reading retains the row display-only without flashing blank,
                // while immediately revoking candidate selection until the shorter reading's results arrive.
                clicks.clear()
                processInput(service, mainView, "あした")
                assertTrue(adapter.suggestions.isEmpty())
                firstAfterFrame("明日は")
                assertTrue(clicks.isEmpty())
                publishStripCandidates(service, "あした", "明日")
                firstAfterFrame("明日")
                assertEquals(listOf("明日", "明日"), clicks)
                clicks.clear()
                processInput(service, mainView, "あしたは")
                firstAfterFrame("明日")
                val request = refreshCoordinator(service).requests.value
                ReflectionHelpers.callInstanceMethod<Unit>(
                    service, "restoreRawComposingTextAfterCandidateFailure",
                    ClassParameter.from(request.javaClass, request),
                )
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                assertEquals(0, adapter.itemCount)
                assertEquals("あしたは", edit.text.toString())
            } finally {
                strip.adapter = null
                adapter.release()
            }
        }
    }

    private fun beginCandidateRequest(service: IMEService, reading: String): CandidateRequestToken {
        val tracker = ReflectionHelpers.getField<CandidateRequestTracker>(service, "candidateRequestTracker")
        val revision = ReflectionHelpers.getField<EditorMutationRevision>(service, "editorMutationRevision")
        return tracker.begin(reading, CandidateQueryMode.NO_TAB_DEFAULT, ConversionBackend.LEGACY, revision.current())
    }

    private fun pendingRanking(
        service: IMEService,
        reading: String,
        candidates: List<Candidate>,
        token: CandidateRequestToken = beginCandidateRequest(service, reading),
    ): () -> Unit {
        require(token.input == reading)
        val expectedRevision = refreshCoordinator(service).requests.value.cancelRevision
        return {
            ReflectionHelpers.callInstanceMethod<Unit>(
                service, "stageLiveRanking",
                ClassParameter.from(token.javaClass, token),
                ClassParameter.from(List::class.java, candidates),
                ClassParameter.from(List::class.java, candidates.toList()),
                ClassParameter.from(Long::class.javaPrimitiveType, expectedRevision),
            )
        }
    }

    private fun forEachNazunaSetting(test: (Boolean) -> Unit) {
        test(false)
        if (CandidateRerankerProvider.isSupported) test(true)
    }

    private fun configureNazuna(service: IMEService, enabled: Boolean = true) {
        if (enabled) assumeTrue(CandidateRerankerProvider.isSupported)
        ReflectionHelpers.setField(service, "isInputViewActive", true)
        val preferences = service.appPreference
        doReturn(enabled).`when`(preferences).enable_joint_ime_reranker_preference
    }

    private fun confirm(service: IMEService, mode: InputMode = InputMode.ModeJapanese) {
        ReflectionHelpers.callInstanceMethod<Unit>(
            service, "confirmNonEmptyInput",
            ClassParameter.from(List::class.java, emptyList<Candidate>()),
            ClassParameter.from(String::class.java, inputFlow(service).value),
            ClassParameter.from(InputMode::class.java, mode),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
    }

    @Test
    fun enterAfterChangingReadingCannotCommitPreviousBunsetsuEdit() = forEachNazunaSetting { nazuna ->
        for (live in listOf(false, true)) {
            val main = mock(MainLayoutBinding::class.java)
            val edit = EditText(context)
            val (service, _) = createHarness(edit, TenKeyQWERTYMode.Default, liveConversion = live)
            configureNazuna(service, nazuna)
            ReflectionHelpers.setField(service, "bunsetsuEditBarConfig", BunsetsuEditBarConfig(enabled = true))
            processInput(service, main, "はし")
            val controller = ReflectionHelpers.getField<BunsetsuEditBarSessionController>(
                service, "bunsetsuEditBarController",
            )
            controller.updateFromConversion("はし", listOf(BunsetsuSegmentState("はし", "橋")), null)
            controller.toggleFocus(0)
            val chosen = Candidate("箸", 1, 2u, 100)
            val state = requireNotNull(controller.selectCandidateForFocusedSegment(chosen, 1, "箸", true))
            ReflectionHelpers.callInstanceMethod<Unit>(
                service, "applyBunsetsuEditBarComposingText",
                ClassParameter.from(BunsetsuEditBarUiState::class.java, state),
            )
            assertEquals("箸", edit.text.toString())
            processInput(service, main, "はしを")
            confirm(service)
            assertEquals("はしを", edit.text.toString())
        }
    }

    @Test
    fun enterBeforeRankingCommitsTheFullReadingAndAcceptsFollowingKeysImmediately() = forEachNazunaSetting { nazuna ->
        val main = mock(MainLayoutBinding::class.java)
        val edit = EditText(context)
        val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default)
        configureNazuna(service, nazuna)
        processInput(service, main, "てす")
        applyLiveCandidate(service, "てす", "です")
        processInput(service, main, "てすと")
        confirm(service)
        assertEquals("てすと", edit.text.toString())
        assertEquals("", inputFlow(service).value)
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(edit.text))

        for (reading in listOf("あ", "わ", "たあ")) {
            val action: () -> Unit = { processInput(service, main, reading) }
            assertFalse(ReflectionHelpers.callInstanceMethod<Boolean>(
                service, "deferCursorInput", ClassParameter.from(Function0::class.java, action),
            ))
            action()
            confirm(service)
        }
        assertEquals(listOf("です"), connection.setComposingTexts)
        assertEquals(listOf("てすと", "あ", "わ", "たあ"), connection.commits)
        assertEquals("てすとあわたあ", edit.text.toString())
    }

    @Test
    fun enterDuringRankingCommitsReadingAndRejectsLateResults() {
        val main = mock(MainLayoutBinding::class.java)
        val edit = EditText(context)
        val (service, connection) = createHarness(edit)
        configureNazuna(service)
        processInput(service, main, "てすと")
        val candidates = listOf(Candidate("テスト", 1, 3u, 100))
        val token = beginCandidateRequest(service, "てすと")
        val late = pendingRanking(service, "てすと", candidates, token)
        fun canApplyResult() = ReflectionHelpers.callInstanceMethod<Boolean>(
            service, "shouldApplyCandidateResult",
            ClassParameter.from(String::class.java, token.input),
            ClassParameter.from(CandidateRequestToken::class.java, token),
        )
        assertTrue(canApplyResult())
        confirm(service)
        assertEquals(listOf("てすと"), connection.commits)
        processInput(service, main, "てすと")
        assertFalse(canApplyResult())
        late()
        processInput(service, main, "てすとに")
        assertTrue(connection.setComposingTexts.isEmpty())
        assertEquals("てすと", edit.text.toString())
        assertEquals("てすとに", inputFlow(service).value)
    }

    @Test
    fun enterConfirmsTheVisibleTextBeforeAndAfterLiveConversion() = forEachNazunaSetting { nazuna ->
        val main = mock(MainLayoutBinding::class.java)
        for (converted in listOf(false, true)) {
            val edit = EditText(context)
            val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default, flickOnly = false)
            configureNazuna(service, nazuna)
            processInput(service, main, "てすと")
            if (converted) applyLiveCandidate(service, "てすと", "テスト")
            val expected = if (converted) "テスト" else "てすと"
            assertEquals(expected, edit.text.toString())
            val writes = connection.setComposingTexts.toList()
            confirm(service)
            assertEquals(writes, connection.setComposingTexts)
            assertEquals(expected, edit.text.toString())
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(edit.text))
            assertTrue(connection.commits.isEmpty())
        }
    }

    @Test
    fun failedRankingAfterEnterDoesNotRewriteTheCommittedReading() {
        val main = mock(MainLayoutBinding::class.java)
        val edit = EditText(context)
        val (service, connection) = createHarness(edit)
        configureNazuna(service)
        processInput(service, main, "てすと")
        val request = refreshCoordinator(service).requests.value
        confirm(service)
        assertEquals(listOf("てすと"), connection.commits)
        ReflectionHelpers.callInstanceMethod<Unit>(
            service, "restoreRawComposingTextAfterCandidateFailure",
            ClassParameter.from(request.javaClass, request),
        )
        assertTrue(connection.setComposingTexts.isEmpty())
        assertEquals("てすと", edit.text.toString())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(edit.text))
    }

    @Test
    fun japaneseSoftwareKeyboardsCommitTheFullReadingWithoutWaitingForRanking() = forEachNazunaSetting { nazuna ->
        val main = mock(MainLayoutBinding::class.java)
        for (keyboard in listOf(
            TenKeyQWERTYMode.Sumire, TenKeyQWERTYMode.Gojuon, TenKeyQWERTYMode.Morse,
            TenKeyQWERTYMode.TenKeyQWERTYRomaji, TenKeyQWERTYMode.TenKeyQWERTY,
            TenKeyQWERTYMode.AdaptiveTenKey, TenKeyQWERTYMode.AdaptiveQwerty,
        )) {
            val (service, connection) = createHarness(EditText(context), keyboard)
            configureNazuna(service, nazuna)
            processInput(service, main, "てすと")
            confirm(service)
            assertEquals(keyboard.javaClass.simpleName, listOf("てすと"), connection.commits)
            assertTrue(keyboard.javaClass.simpleName, connection.setComposingTexts.isEmpty())
        }
    }

    @Test
    fun liveCommitTracksTheEndOfTheDisplayedTextAcrossEngines() = forEachNazunaSetting { nazuna ->
        val edit = EditText(context)
        val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default)
        configureNazuna(service, nazuna)
        processInput(service, mock(MainLayoutBinding::class.java), "きょう")
        applyLiveCandidate(service, "きょう", "今日")
        confirm(service)

        assertEquals("今日", edit.text.toString())
        assertTrue(connection.commits.isEmpty())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(edit.text))
        assertTrue(ReflectionHelpers.getField<Boolean>(service, "staleCommitRequiresMatchingCaret"))
        assertEquals(edit.selectionStart, ReflectionHelpers.getField<Int>(service, "staleCommitMinPostComposingStart"))
    }

    @Test
    fun lateFinishEchoCannotEraseTheFirstConvertedCharacterOfTheNextReading() = forEachNazunaSetting { nazuna ->
        for (echo in listOf(true, false)) {
            val edit = EditText(context)
            val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default)
            val main = mock(MainLayoutBinding::class.java)
            configureNazuna(service, nazuna)
            processInput(service, main, "てすと")
            applyLiveCandidate(service, "てすと", "テスト")
            confirm(service)
            assertTrue(connection.commits.isEmpty())
            connection.delaySelection = true
            processInput(service, main, "わ")
            applyLiveCandidate(service, "わ", "わ")
            if (echo) {
                service.onUpdateSelection(3, 3, 3, 3, -1, -1)
                assertEquals("わ", inputFlow(service).value)
                service.onUpdateSelection(3, 3, 4, 4, 3, 4)
            }
            service.onUpdateSelection(4, 4, 0, 0, -1, -1)
            assertEquals("", inputFlow(service).value)
        }
    }

    @Test
    fun liveOffFinishEchoAfterNextKeyPreservesOnlyTheNewReading() {
        val main = mock(MainLayoutBinding::class.java)
        val edit = EditText(context)
        edit.setText("既存")
        edit.setSelection(2)
        val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default, liveConversion = false)
        processInput(service, main, "てすと")
        confirm(service)
        connection.delaySelection = true
        processInput(service, main, "わ")
        service.onUpdateSelection(4, 4, 5, 5, -1, -1)
        processInput(service, main, inputFlow(service).value + "た")
        assertEquals("既存てすとわた", edit.text.toString())
        assertEquals("わた", inputFlow(service).value)
        service.onUpdateSelection(5, 5, 7, 7, 5, 7)
        service.onUpdateSelection(7, 7, 5, 5, -1, -1)
        assertEquals("", inputFlow(service).value)
    }

    @Test
    fun enterBeforeFirstComposingEchoKeepsTheNextReading() {
        val main = mock(MainLayoutBinding::class.java)
        val edit = EditText(context)
        edit.setText("既存")
        edit.setSelection(2)
        val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default, liveConversion = false)
        service.onUpdateSelection(2, 2, 2, 2, -1, -1)
        connection.delaySelection = true
        processInput(service, main, "あ")
        confirm(service)
        assertEquals("既存あ", edit.text.toString())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(edit.text))
        processInput(service, main, "わ")
        service.onUpdateSelection(2, 2, 3, 3, 2, 3)
        service.onUpdateSelection(3, 3, 3, 3, -1, -1)
        processInput(service, main, inputFlow(service).value + "た")
        assertEquals("既存あわた", edit.text.toString())
        assertEquals("わた", inputFlow(service).value)
        service.onUpdateSelection(3, 3, 5, 5, 3, 5)
        service.onUpdateSelection(5, 5, 3, 3, -1, -1)
        assertEquals("", inputFlow(service).value)
    }

    @Test
    fun lateComposingRangeDoesNotBecomeTheStartOfTheNextCommit() {
        val main = mock(MainLayoutBinding::class.java)
        val edit = EditText(context)
        edit.setText("既存")
        edit.setSelection(2)
        val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default, liveConversion = false)
        connection.delaySelection = true
        processInput(service, main, "あ")
        service.onUpdateSelection(2, 2, 3, 3, 2, 3)
        processInput(service, main, "あた")
        confirm(service)
        processInput(service, main, "わ")
        service.onUpdateSelection(3, 3, 4, 4, 2, 4)
        service.onUpdateSelection(4, 4, 4, 4, -1, -1)
        assertEquals("わ", inputFlow(service).value)
        confirm(service)
        processInput(service, main, "た")
        service.onUpdateSelection(4, 4, 5, 5, 4, 5)
        service.onUpdateSelection(5, 5, 5, 5, -1, -1)
        processInput(service, main, inputFlow(service).value + "あ")
        assertEquals("既存あたわたあ", edit.text.toString())
        assertEquals("たあ", inputFlow(service).value)
    }

    @Test
    fun liveOffFinishDoesNotSwallowRealCursorMovesOrSelections() {
        for (end in listOf(0, 3)) {
            val main = mock(MainLayoutBinding::class.java)
            val (service, connection) = createHarness(EditText(context), TenKeyQWERTYMode.Default, liveConversion = false)
            processInput(service, main, "てすと")
            confirm(service)
            connection.delaySelection = true
            processInput(service, main, "わ")
            service.onUpdateSelection(3, 3, 0, end, -1, -1)
            assertEquals("", inputFlow(service).value)
        }
    }

    @Test
    fun completedRankingDisplaysAndConfirmsTheFirstPrediction() = forEachNazunaSetting { nazuna ->
        val reading = "にげながらめざ"
        val surface = "逃げながら目指す"
        val length = reading.length.toUByte()
        for (prediction in listOf(
            Candidate(surface, 1, length, 90, yomi = reading + "す", correctionMask = ConversionCorrection.TAIL_PREDICTION),
            Candidate(surface, CANDIDATE_TYPE_PREDICTION, (reading.length + 1).toUByte(), 90, yomi = reading + "す"),
        )) {
            val edit = EditText(context)
            val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default)
            configureNazuna(service, nazuna)
            processInput(service, mock(MainLayoutBinding::class.java), reading)
            val candidates = listOf(prediction, Candidate("逃げながらメザ", 1, length, 100))
            displayRankedCandidates(service, reading, candidates)
            assertEquals(listOf(surface), connection.setComposingTexts)
            assertEquals(reading, inputFlow(service).value)
            assertEquals(surface, edit.text.toString())
            assertEquals(0, BaseInputConnection.getComposingSpanStart(edit.text))
            assertEquals(surface.length, BaseInputConnection.getComposingSpanEnd(edit.text))
            confirm(service)
            assertEquals(surface, edit.text.toString())
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(edit.text))
        }
    }

    @Test
    fun englishKeysKeepTheConvertedPrefixUntilTheRankedResultArrives() = forEachNazunaSetting { nazuna ->
        val main = mock(MainLayoutBinding::class.java)
        for (waitForResults in listOf(false, true)) {
            val edit = EditText(context)
            val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default)
            configureNazuna(service, nazuna)
            processInput(service, main, "てすと")
            displayRankedCandidates(service, "てすと", listOf(Candidate("テスト", 1, 3u, 100)))
            ReflectionHelpers.setField(service, "currentInputModeForSession", InputMode.ModeEnglish)

            for (suffix in listOf("a", "ab", "abc")) {
                val reading = "てすと$suffix"
                val visible = "テスト$suffix"
                val before = connection.setComposingTexts.size
                processInput(service, main, reading)
                assertEquals(listOf(visible), connection.setComposingTexts.drop(before))
                assertEquals(visible, edit.text.toString())
                assertEquals(reading, inputFlow(service).value)
                if (waitForResults) {
                    val length = reading.length.toUByte()
                    val ranked = if (suffix == "abc") "テストABC" else visible
                    val alternative = if (ranked == visible) reading else visible
                    displayRankedCandidates(service, reading, listOf(
                        Candidate(ranked, 1, length, 100), Candidate(alternative, 1, length, 200),
                    ))
                    assertEquals(ranked, edit.text.toString())
                    val writes = if (ranked == visible) listOf(visible) else listOf(visible, ranked)
                    assertEquals(writes, connection.setComposingTexts.drop(before))
                }
            }
            confirm(service, InputMode.ModeEnglish)
            assertEquals(if (waitForResults) "テストABC" else "テストabc", edit.text.toString())
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(edit.text))
        }
    }

    @Test
    fun togglingEnglishKeyKeepsConvertedPrefixOnImmediateConfirm() =
        checkEnglishSuffixEdit(flickOnly = false, expected = "テストb")

    @Test
    fun deletingEnglishKeyKeepsConvertedPrefixOnImmediateConfirm() =
        checkEnglishSuffixEdit(flickOnly = true, expected = "テストa")

    private fun checkEnglishSuffixEdit(flickOnly: Boolean, expected: String) = forEachNazunaSetting { nazuna ->
        val main = mock(MainLayoutBinding::class.java)
        for (waitForResults in listOf(false, true)) {
            val edit = EditText(context)
            val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default, flickOnly = flickOnly)
            configureNazuna(service, nazuna)
            ReflectionHelpers.setField(service, "currentInputType", InputTypeForIME.Text)
            processInput(service, main, "てすと")
            displayRankedCandidates(service, "てすと", listOf(Candidate("テスト", 1, 3u, 100)))
            ReflectionHelpers.setField(service, "currentInputModeForSession", InputMode.ModeEnglish)
            connection.setComposingTexts.clear()

            val flow = inputFlow(service)
            repeat(2) { index ->
                ReflectionHelpers.callInstanceMethod<Unit>(
                    service, "sendCharTap",
                    ClassParameter.from(Char::class.javaPrimitiveType, 'a'),
                    ClassParameter.from(String::class.java, flow.value),
                    ClassParameter.from(StringBuilder::class.java, StringBuilder()),
                )
                processInput(service, main, flow.value)
                if (waitForResults && (index == 0 || flickOnly)) {
                    val surface = if (index == 0) "テストa" else "テストaa"
                    displayRankedCandidates(service, flow.value, listOf(Candidate(surface, 1, flow.value.length.toUByte(), 100)))
                }
            }
            if (flickOnly) {
                ReflectionHelpers.callInstanceMethod<Unit>(
                    service, "deleteStringCommon",
                    ClassParameter.from(String::class.java, flow.value),
                    ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                )
                processInput(service, main, flow.value)
            }
            assertEquals("てすと" + expected.last(), flow.value)
            assertEquals(expected, edit.text.toString())
            assertTrue(connection.setComposingTexts.none { it.startsWith("てすと") })
            confirm(service, InputMode.ModeEnglish)
            assertEquals(expected, edit.text.toString())
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(edit.text))
        }
    }

    @Test
    fun interruptedRankingDoesNotReplaceTheReleasedFlickPreview() {
        val main = mock(MainLayoutBinding::class.java)
        val edit = EditText(context)
        val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default)
        configureNazuna(service)
        ReflectionHelpers.setField(service, "shortcutToolbarHiddenForCandidates", true)
        ReflectionHelpers.setField(service, "flickEditorPreviewPreference", true)
        processInput(service, main, "てす")
        pendingRanking(service, "てす", listOf(Candidate("です", 1, 2u, 100))).invoke()
        val arbiter = ReflectionHelpers.getField<ComposingTextArbiter>(service, "composingTextArbiter")
        assertTrue(arbiter.showPreview("てすと", 1))
        arbiter.releasePreview(leaveDisplayedText = true)

        processInput(service, main, "てすと")
        assertEquals(listOf("てすと"), connection.setComposingTexts)
        displayRankedCandidates(service, "てすと", listOf(Candidate("テスト", 1, 3u, 100)))
        ReflectionHelpers.setField(service, "currentInputModeForSession", InputMode.ModeEnglish)
        processInput(service, main, "てすとa")
        assertEquals(listOf("てすと", "テスト", "テストa"), connection.setComposingTexts)
        confirm(service, InputMode.ModeEnglish)
        assertEquals("テストa", edit.text.toString())
    }

    @Test
    fun mixedFlickPreviewUsesReadingOffsetsAndRestoresTheConvertedPrefixOnCancel() {
        val main = mock(MainLayoutBinding::class.java)
        val edit = EditText(context)
        val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default)
        processInput(service, main, "きょう")
        displayRankedCandidates(service, "きょう", listOf(
            Candidate("今日", 1, 3u, 100, conversionSegments = listOf(CandidateConversionSegment(0, 3, "今日"))),
        ))
        ReflectionHelpers.setField(service, "currentInputModeForSession", InputMode.ModeEnglish)
        val arbiter = ReflectionHelpers.getField<ComposingTextArbiter>(service, "composingTextArbiter")
        fun preview(reading: String) {
            val text = ReflectionHelpers.callInstanceMethod<CharSequence>(
                service, "createFlickPreviewComposingText",
                ClassParameter.from(String::class.java, reading),
                ClassParameter.from(String::class.java, ""),
            )
            assertTrue(arbiter.showPreview(text, 1))
        }

        preview("きょうa")
        assertEquals("今日a", edit.text.toString())
        assertTrue(arbiter.cancelPreviewAndRestore())
        assertEquals("今日", edit.text.toString())
        preview("きょうa")
        preview("きょうb")
        assertEquals("今日b", edit.text.toString())
        arbiter.releasePreview(leaveDisplayedText = true)
        processInput(service, main, "きょうb")
        confirm(service, InputMode.ModeEnglish)
        assertEquals("今日b", edit.text.toString())
        assertTrue(connection.setComposingTexts.none { it.startsWith("きょう") })
    }

    @Test
    fun englishKeyDoesNotCarryAnUntypedPredictionIntoTheNextReading() {
        val main = mock(MainLayoutBinding::class.java)
        for (prediction in listOf(
            Candidate("行きました", 1, 3u, 90, correctionMask = ConversionCorrection.TAIL_PREDICTION),
            Candidate("行きました", CANDIDATE_TYPE_PREDICTION, 5u, 90),
        )) {
            val edit = EditText(context)
            val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default)
            processInput(service, main, "いきま")
            displayRankedCandidates(service, "いきま", listOf(prediction))
            ReflectionHelpers.setField(service, "currentInputModeForSession", InputMode.ModeEnglish)
            processInput(service, main, "いきまa")
            assertEquals(listOf("行きました", "いきまa"), connection.setComposingTexts)
            confirm(service, InputMode.ModeEnglish)
            assertEquals("いきまa", edit.text.toString())
        }
    }

    @Test
    fun pureEnglishAndLiveOffMixedInputStillShowEveryKeystrokeImmediately() {
        val main = mock(MainLayoutBinding::class.java)
        ReflectionHelpers.setField(main, "candidateTabLayout", mock(TabLayout::class.java))
        for (live in listOf(true, false)) {
            val (service, connection) = createHarness(EditText(context), TenKeyQWERTYMode.Default, liveConversion = live)
            val prefix = if (live) "" else "てすと"
            if (prefix.isNotEmpty()) processInput(service, main, prefix)
            ReflectionHelpers.setField(service, "currentInputModeForSession", InputMode.ModeEnglish)
            connection.setComposingTexts.clear()
            val readings = listOf("a", "ab", "abc").map { prefix + it }
            for (reading in readings) processInput(service, main, reading)
            assertEquals(readings, connection.setComposingTexts)
        }
    }

    @Test
    fun enterDuringRankingUsesTypedReadingWithoutAutomaticallyAcceptingPredictedSuffix() {
        val main = mock(MainLayoutBinding::class.java)
        val reading = "わたしはきのうあたらしいみせにいきま"
        val length = reading.length.toUByte()
        val exact = Candidate("私は昨日新しい店に行きま", 1, length, 100)
        val suffix = "私は昨日新しい店に行きました"
        for (prediction in listOf(
            Candidate(suffix, 1, length, 90, correctionMask = ConversionCorrection.TAIL_PREDICTION),
            Candidate(suffix, CANDIDATE_TYPE_PREDICTION, (reading.length + 2).toUByte(), 90),
        )) {
            val (service, connection) = createHarness(EditText(context), TenKeyQWERTYMode.Default)
            configureNazuna(service)
            processInput(service, main, reading)
            pendingRanking(service, reading, listOf(prediction, exact)).invoke()
            confirm(service)
            assertEquals(listOf(reading), connection.commits)
            assertTrue(connection.setComposingTexts.isEmpty())
        }
    }

    @Test
    fun interruptedTailPredictionKeepsTheLastDisplayUntilTheNextResult() {
        val main = mock(MainLayoutBinding::class.java)
        val predictions = listOf(
            Candidate("店に行きました", 1, 6u, 90, correctionMask = ConversionCorrection.TAIL_PREDICTION),
            Candidate("店にいきま", 1, 6u, 100),
        )
        for (enter in listOf(false, true)) {
            val (service, connection) = createHarness(EditText(context), TenKeyQWERTYMode.Default)
            configureNazuna(service)
            ReflectionHelpers.setField(service, "shortcutToolbarHiddenForCandidates", true)
            processInput(service, main, "みせにいき")
            publishStripCandidates(service, "みせにいき", "店に行き")
            applyLiveCandidate(service, "みせにいき", "店に行き")
            processInput(service, main, "みせにいきま")
            pendingRanking(service, "みせにいきま", predictions).invoke()
            if (enter) {
                confirm(service)
                assertEquals(listOf("みせにいきま"), connection.commits)
            } else {
                processInput(service, main, "みせにいきまし") {
                    assertEquals(listOf("店に行き"), connection.setComposingTexts)
                    assertTrue(stripContent(service) is CandidateStripContent.AwaitingCandidates)
                }
                displayRankedCandidates(service, "みせにいきまし", listOf(
                    Candidate("店に行きました", 1, 7u, 90, correctionMask = ConversionCorrection.TAIL_PREDICTION),
                ))
                assertEquals(listOf("店に行き", "店に行きました"), connection.setComposingTexts)
            }
        }
    }

    @Test
    fun interruptedRankingNeverPublishesAnUntypedSuffixOrAnUnrankedAlternative() {
        val main = mock(MainLayoutBinding::class.java)
        val (service, connection) = createHarness(EditText(context), TenKeyQWERTYMode.Default)
        configureNazuna(service)
        ReflectionHelpers.setField(service, "shortcutToolbarHiddenForCandidates", true)
        val candidates = listOf(
            Candidate("行きました", 1, 3u, 100, correctionMask = ConversionCorrection.TAIL_PREDICTION),
            Candidate("行きます", 1, 3u, 110, correctionMask = ConversionCorrection.TAIL_PREDICTION or ConversionCorrection.OMISSION),
            Candidate("行きま", 1, 3u, 120),
        )
        processInput(service, main, "いきま")
        pendingRanking(service, "いきま", candidates).invoke()
        processInput(service, main, "いきまし") {
            assertTrue(connection.setComposingTexts.isEmpty())
            assertTrue(stripContent(service) is CandidateStripContent.AwaitingCandidates)
        }
        confirm(service)
        assertEquals(listOf("いきまし"), connection.commits)
    }

    @Test
    fun typingThroughADisplayedCompletionDoesNotFlashAShorterProvisionalResult() {
        val main = mock(MainLayoutBinding::class.java)
        val (service, connection) = createHarness(EditText(context), TenKeyQWERTYMode.Default)
        configureNazuna(service)
        ReflectionHelpers.setField(service, "shortcutToolbarHiddenForCandidates", true)
        val prediction = Candidate(
            "行きました", 1, 3u, 100, yomi = "いきました", correctionMask = ConversionCorrection.TAIL_PREDICTION,
        )
        processInput(service, main, "いきま")
        displayRankedCandidates(service, "いきま", listOf(prediction))
        processInput(service, main, "いきまし")
        pendingRanking(service, "いきまし", listOf(Candidate("行きまし", 1, 4u, 100))).invoke()
        processInput(service, main, "いきました") {
            assertEquals(listOf("行きました"), connection.setComposingTexts)
            assertTrue(stripContent(service) is CandidateStripContent.AwaitingCandidates)
        }
        displayRankedCandidates(service, "いきました", listOf(Candidate("行きました", 1, 5u, 100)))
        assertTrue(connection.setComposingTexts.all { it == "行きました" })
    }

    @Test
    fun liveOffConfirmsTheVisibleReadingImmediately() = forEachNazunaSetting { nazuna ->
        val edit = EditText(context)
        val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default, liveConversion = false)
        configureNazuna(service, nazuna)
        processInput(service, mock(MainLayoutBinding::class.java), "てすと")
        confirm(service)
        assertEquals("てすと", edit.text.toString())
        assertEquals("", inputFlow(service).value)
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(edit.text))
        assertTrue(connection.commits.isEmpty())
    }

    @Test
    fun interruptedRankingWritesOnceAndCompletedRankingNeverShowsItsPreliminaryOrder() {
        val mainView = mock(MainLayoutBinding::class.java)
        val edit = EditText(context)
        val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default)
        ReflectionHelpers.setField(service, "isInputViewActive", true)
        ReflectionHelpers.setField(service, "shortcutToolbarHiddenForCandidates", true)

        fun begin(reading: String, surface: String): () -> Unit {
            processInput(service, mainView, reading)
            return pendingRanking(service, reading, listOf(Candidate(surface, 1, reading.length.toUByte(), 100)))
        }

        val start = "わたしはきのうあたらしいみせにいき"
        val surface = "私は昨日新しい店に行き"
        val first = begin(start, surface)
        first()
        assertTrue(connection.setComposingTexts.isEmpty())
        assertTrue(stripContent(service) is CandidateStripContent.AwaitingCandidates)

        val second = begin(start + "ま", surface + "ま")
        assertEquals(surface, edit.text.toString())
        second()
        first()
        begin(start + "まし", surface + "まし").invoke()
        assertEquals(listOf(surface, surface + "ま"), connection.setComposingTexts)

        // A completed rerank can pick a different result. Only that result is written.
        val ranked = "私は昨日新しい店にいきまし"
        publishStripCandidates(service, start + "まし", ranked)
        applyLiveCandidate(service, start + "まし", ranked)
        begin(start + "ました", surface + "ました").invoke()
        assertEquals(listOf(surface, surface + "ま", ranked), connection.setComposingTexts)

        // Deletion and a late result for an earlier revision cannot publish stale text.
        begin(start + "まし", surface + "まし").invoke()
        second()
        assertTrue(stripContent(service) is CandidateStripContent.AwaitingCandidates)
        assertEquals(ranked, edit.text.toString())
        assertEquals(3, connection.setComposingTexts.size)
    }

    @Test
    fun interruptedKanaExtensionKeepsConvertedWordUntilEnterCommitsTheFullReading() {
        val main = mock(MainLayoutBinding::class.java)
        val (service, connection) = createHarness(EditText(context), TenKeyQWERTYMode.Default)
        configureNazuna(service)
        ReflectionHelpers.setField(service, "shortcutToolbarHiddenForCandidates", true)
        val start = "わたしはきのうあ"
        processInput(service, main, start)
        applyLiveCandidate(service, start, "私は昨日あ")
        val current = start + "た"
        processInput(service, main, current)
        val provisional = listOf(
            Candidate("私は機能当たり", 1, current.length.toUByte(), 90, correctionMask = ConversionCorrection.TAIL_PREDICTION),
            Candidate("私は機能アタ", 1, current.length.toUByte(), 100),
        )
        pendingRanking(service, current, provisional).invoke()
        val next = current + "ら"
        processInput(service, main, next) {
            assertEquals(listOf("私は昨日あ"), connection.setComposingTexts)
            assertTrue(stripContent(service) is CandidateStripContent.AwaitingCandidates)
        }
        pendingRanking(service, next, listOf(Candidate("私は機能アタラ", 1, next.length.toUByte(), 100))).invoke()
        val last = next + "し"
        processInput(service, main, last)
        assertEquals(listOf("私は昨日あ"), connection.setComposingTexts)
        assertTrue(stripContent(service) is CandidateStripContent.AwaitingCandidates)
        confirm(service)
        assertEquals(listOf(last), connection.commits)
    }

    @Test
    fun interruptedKanaExtensionMustStillAllowAWordToCompleteAcrossThePreviousBoundary() {
        val main = mock(MainLayoutBinding::class.java)
        val (service, connection) = createHarness(EditText(context), TenKeyQWERTYMode.Default)
        configureNazuna(service)
        ReflectionHelpers.setField(service, "shortcutToolbarHiddenForCandidates", true)
        val start = "わたしはきのうあたらし"
        processInput(service, main, start)
        applyLiveCandidate(service, start, "私は昨日当たらし")
        val reading = start + "い"
        processInput(service, main, reading)
        val completed = Candidate("私は昨日新しい", 1, reading.length.toUByte(), 100)
        pendingRanking(service, reading, listOf(completed)).invoke()
        processInput(service, main, reading + "み")
        assertEquals(completed.string, connection.setComposingTexts.last())
    }

    @Test
    fun interruptedRankingKeepsTheLastWordOnlyWhenBothPathsStartANewSegment() {
        val previous = CandidateConversionSegment(0, 3, "昨日")
        val alternative = CandidateConversionSegment(0, 3, "機能")
        val next = CandidateConversionSegment(3, 4, "あ")
        fun candidate(vararg segments: CandidateConversionSegment) = Candidate(
            segments.joinToString("") { it.output }, 1, 4u, 100, conversionSegments = segments.toList(),
        )
        val top = candidate(alternative, next)
        val matching = candidate(previous, next)
        fun retained(first: Candidate, second: Candidate, input: String = "きのうあ") =
            continuingLiveCandidate(input, listOf(first, second), "きのう", "昨日", listOf(previous))

        assertEquals(matching, retained(top, matching))
        assertEquals(null, retained(top, matching, "きのこあ"))
        assertEquals(null, retained(top, candidate(previous, next.copy(output = "ア"))))
        val merged = candidate(alternative.copy(inputEnd = 2), next.copy(inputStart = 2))
        assertEquals(null, retained(merged, matching))
    }

    @Test
    fun interruptedRankingPreservesConvertedPrefixInEditorAndBothCandidateLists() {
        verifyInterruptedPrefix(previousHasPath = true)
    }

    @Test
    fun interruptedRankingCanFollowBeamResultWithoutNodeOffsets() {
        verifyInterruptedPrefix(previousHasPath = false)
    }

    private fun verifyInterruptedPrefix(previousHasPath: Boolean) {
        val mainView = mock(MainLayoutBinding::class.java)
        val edit = EditText(context)
        val (service, connection) = createHarness(edit, TenKeyQWERTYMode.Default)
        ReflectionHelpers.setField(service, "isInputViewActive", true)
        ReflectionHelpers.setField(service, "shortcutToolbarHiddenForCandidates", true)

        val start = "きのうのよるおそ"
        val prefix = CandidateConversionSegment(0, 6, "昨日の夜")
        val previous = Candidate(
            "昨日の夜遅", 1, start.length.toUByte(), 100,
            conversionSegments = if (previousHasPath) {
                listOf(prefix, CandidateConversionSegment(6, 8, "遅"))
            } else emptyList(),
        )
        processInput(service, mainView, start)
        publishStripCandidates(service, start, listOf(previous))
        applyLiveCandidate(service, start, previous)

        val reading = start + "く"
        val ending = CandidateConversionSegment(6, 9, "遅く")
        val unranked = Candidate(
            "機能の夜遅く", 1, reading.length.toUByte(), 100,
            conversionSegments = listOf(
                CandidateConversionSegment(0, 3, "機能"),
                CandidateConversionSegment(3, 4, "の"),
                CandidateConversionSegment(4, 6, "夜"),
                ending,
            ),
        )
        val matching = Candidate(
            "昨日の夜遅く", 1, reading.length.toUByte(), 100,
            conversionSegments = listOf(prefix, ending),
        )
        processInput(service, mainView, reading)
        pendingRanking(service, reading, listOf(unranked, matching)).invoke()
        assertEquals(listOf(previous.string), connection.setComposingTexts)

        val next = reading + "ま"
        processInput(service, mainView, next) {
            // The next refresh invalidates the selectable lists, so inspect the interrupted publication first.
            assertEquals(matching.string, edit.text.toString())
            val expected = listOf(matching, unranked)
            assertEquals(expected, (stripContent(service) as CandidateStripContent.Candidates).candidates)
            val full = ReflectionHelpers.getField<List<Candidate>>(service, "currentCandidateStripFullCandidates")
            assertEquals(expected, full)
        }
        assertTrue(stripContent(service) is CandidateStripContent.AwaitingCandidates)
        val preliminary = Candidate("機能の夜遅く混", 1, next.length.toUByte(), 100)
        pendingRanking(service, next, listOf(preliminary)).invoke()
        val ranked = "昨日の夜遅くま"
        val finalCandidates = publishStripCandidates(service, next, ranked)
        applyLiveCandidate(service, next, ranked)
        assertEquals(CandidateStripContent.Candidates(finalCandidates), stripContent(service))
        assertEquals(ranked, edit.text.toString())
        assertEquals(listOf(previous.string, matching.string, ranked), connection.setComposingTexts)
    }

    @Test
    fun standardTenKeyPreservesFlickOnlyDeferAndTogglePreEditBehavior() {
        val mainView = mock(MainLayoutBinding::class.java)

        val editToggle = EditText(context)
        val (serviceToggle, icToggle) = createHarness(
            editText = editToggle,
            mode = TenKeyQWERTYMode.Default,
            liveConversion = true,
            flickOnly = false,
            delayTimeMs = 1000,
            liveStartLength = 1,
        )
        processInput(serviceToggle, mainView, "てすと")
        assertEquals(listOf("てすと"), icToggle.setComposingTexts)
        assertEquals("てすと", editToggle.text.toString())

        val editFlickOnly = EditText(context)
        val (serviceFlickOnly, icFlickOnly) = createHarness(
            editText = editFlickOnly,
            mode = TenKeyQWERTYMode.Default,
            liveConversion = true,
            flickOnly = true,
            delayTimeMs = 1000,
            liveStartLength = 1,
        )
        processInput(serviceFlickOnly, mainView, "てすと")
        assertTrue(icFlickOnly.setComposingTexts.isEmpty())
    }

    @Test
    fun inFlightSelectionUpdateWithCursorTrackingDisabledDoesNotWipeDeferredFirstChar() {
        val mainView = mock(MainLayoutBinding::class.java)
        val editText = EditText(context)
        editText.setText("前の")
        editText.setSelection(2)
        val (service, ic) = createHarness(
            editText = editText,
            mode = TenKeyQWERTYMode.Custom,
            liveConversion = true,
            flickOnly = true,
            delayTimeMs = 1000,
            liveStartLength = 1,
        )
        ReflectionHelpers.setField(service, "cursorInputTracking", false)

        // 1st character is deferred (nothing written to editor yet).
        processInput(service, mainView, "て")
        assertEquals(0, ic.setComposingTexts.size)
        assertEquals("て", inputFlow(service).value)

        // In-flight selection update from previous commit arrives before live conversion writes.
        service.onUpdateSelection(0, 0, 2, 2, -1, -1)
        assertEquals("Deferred 1st char must not be wiped", "て", inputFlow(service).value)

        // Live conversion arrives and writes the composing text.
        applyLiveCandidate(service, "て", "て")
        assertEquals("前のて", editText.text.toString())
        assertEquals(1, ic.setComposingTexts.size)

        // Once composing text is written, a genuine cursor move without composing clears input.
        service.onUpdateSelection(3, 3, 0, 0, -1, -1)
        assertEquals("", inputFlow(service).value)
    }

    @Test
    fun enterDuringDeferredComposingCommitsFullPendingTextInsteadOfDroppingOrCommittingStale() {
        val mainView = mock(MainLayoutBinding::class.java)

        // Case 1: 1st char deferred (no composing span in editor yet).
        val editFirst = EditText(context)
        editFirst.setText("既存")
        editFirst.setSelection(2)
        val (serviceFirst, icFirst) = createHarness(editText = editFirst)
        processInput(serviceFirst, mainView, "て")
        assertEquals(0, icFirst.setComposingTexts.size)
        ReflectionHelpers.callInstanceMethod<Unit>(serviceFirst, "finishInputEnterKey")
        assertEquals("既存て", editFirst.text.toString())
        assertEquals("", inputFlow(serviceFirst).value)
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editFirst.text))

        // Case 2: Subsequent char deferred while editor still holds previous live surface "です".
        val editNext = EditText(context)
        val (serviceNext, _) = createHarness(editText = editNext)
        processInput(serviceNext, mainView, "てす")
        applyLiveCandidate(serviceNext, "てす", "です")
        assertEquals("です", editNext.text.toString())

        processInput(serviceNext, mainView, "てすと")
        // Enter pressed before live conversion for "てすと" arrives.
        ReflectionHelpers.callInstanceMethod<Unit>(serviceNext, "finishInputEnterKey")
        assertEquals("てすと", editNext.text.toString())
        assertEquals("", inputFlow(serviceNext).value)
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editNext.text))
    }

    @Test
    fun deleteDuringDeferredFirstCharDoesNotDeleteCommittedText() {
        val mainView = mock(MainLayoutBinding::class.java)

        // Long-press final delete path
        val editLongPress = EditText(context)
        editLongPress.setText("既存")
        editLongPress.setSelection(2)
        val (serviceLongPress, _) = createHarness(editText = editLongPress)
        processInput(serviceLongPress, mainView, "て")
        inputFlow(serviceLongPress).value = ""
        ReflectionHelpers.callInstanceMethod<Unit>(
            serviceLongPress,
            "clearStyledComposingTextAfterFinalDelete",
            ClassParameter.from(String::class.java, "て"),
        )
        assertEquals("Committed text must not be deleted", "既存", editLongPress.text.toString())

        // Single-tap delete path
        val editTap = EditText(context)
        editTap.setText("既存")
        editTap.setSelection(2)
        val (serviceTap, icTap) = createHarness(editText = editTap)
        processInput(serviceTap, mainView, "て")
        ReflectionHelpers.callInstanceMethod<Unit>(
            serviceTap,
            "deleteStringCommon",
            ClassParameter.from(String::class.java, "て"),
        )
        assertEquals("既存", editTap.text.toString())
        assertEquals("", inputFlow(serviceTap).value)
        assertEquals(0, icTap.setComposingTexts.size)
    }

    @Test
    fun customToggleSingleWriteInRealFlowAndCandidateFailureRestoresColorAtTimeout() {
        val mainView = mock(MainLayoutBinding::class.java)
        val editText = EditText(context)
        val (service, ic) = createHarness(
            editText = editText,
            mode = TenKeyQWERTYMode.Custom,
            liveConversion = true,
            flickOnly = true,
            delayTimeMs = 200,
            liveStartLength = 1,
        )

        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "handleCustomToggleText",
            ClassParameter.from(String::class.java, "key_a"),
            ClassParameter.from(List::class.java, listOf("あ", "い")),
            ClassParameter.from(List::class.java, listOf("あ", "い")),
            ClassParameter.from(MainLayoutBinding::class.java, mainView),
        )
        assertEquals(1, ic.setComposingTexts.size)

        // Simulating the StateFlow collector running processInputString("あ") right after toggle:
        // must NOT issue a redundant second setComposingText("あ").
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "processInputString",
            ClassParameter.from(String::class.java, "あ"),
            ClassParameter.from(MainLayoutBinding::class.java, mainView),
        )
        assertEquals(
            "processInputString after toggle must not double-write identical pre-edit text",
            1,
            ic.setComposingTexts.size,
        )

        // Candidate refresh throws during toggle wait: keep pre-edit color while waiting,
        // then restore after-edit color once the toggle timeout expires.
        val request = refreshCoordinator(service).requests.value
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "restoreRawComposingTextAfterCandidateFailure",
            ClassParameter.from(request.javaClass, request),
        )
        assertEquals(
            0x44112233,
            editText.text.getSpans(0, editText.text.length, BackgroundColorSpan::class.java).last().backgroundColor,
        )

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(210))
        assertEquals(
            "Failed candidate refresh during toggle wait must restore after-edit color on timeout",
            0x77556677,
            editText.text.getSpans(0, editText.text.length, BackgroundColorSpan::class.java).last().backgroundColor,
        )
    }

    @Test
    fun customRomajiPendingLatinInputSkipsAutoLiveConversionToPreventDoubleWrite() {
        val mainView = mock(MainLayoutBinding::class.java)
        val editText = EditText(context)
        val (service, ic) = createHarness(
            editText = editText,
            mode = TenKeyQWERTYMode.Custom,
            liveConversion = true,
            flickOnly = true,
            delayTimeMs = 1000,
            liveStartLength = 1,
        )
        ReflectionHelpers.setField(service, "isCustomLayoutRomajiMode", true)

        val shouldStartPending = ReflectionHelpers.callInstanceMethod<Boolean>(
            service,
            "shouldStartLiveConversion",
            ClassParameter.from(String::class.java, "てs"),
        )
        assertFalse("Pending Latin consonant must skip auto live conversion", shouldStartPending)
        assertFalse(shouldDefer(service, "てs"))

        processInput(service, mainView, "てs")
        assertEquals(listOf("てs"), ic.setComposingTexts)

        // Once vowel completes kana "てす", live conversion resumes and raw composing is deferred.
        val shouldStartKana = ReflectionHelpers.callInstanceMethod<Boolean>(
            service,
            "shouldStartLiveConversion",
            ClassParameter.from(String::class.java, "てす"),
        )
        assertTrue(shouldStartKana)
        assertTrue(shouldDefer(service, "てす"))
    }

    @Test
    fun livePreviewDeduplicationRecognizesRawFallbackForUtilityCandidates() {
        val editText = EditText(context)
        val (service, _) = createHarness(editText = editText)

        val appliedPreviewClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$AppliedLivePreview"
        )
        val rawFallback = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$AppliedLivePreview\$RawFallback"
        ).getField("INSTANCE").get(null)
        val candidateCommitCtor = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$AppliedLivePreview\$CandidateCommit"
        ).getDeclaredConstructor(String::class.java).apply { isAccessible = true }
        val commitTest = candidateCommitCtor.newInstance("テスト")

        fun isAlreadyApplied(preview: Any?, topCandidate: Candidate?): Boolean =
            ReflectionHelpers.callInstanceMethod(
                service,
                "isLivePreviewAlreadyApplied",
                ClassParameter.from(appliedPreviewClass, preview),
                ClassParameter.from(Candidate::class.java, topCandidate),
            )

        val normalCandidate = Candidate(string = "テスト", type = 1, length = 3u, score = 100)
        val otherCandidate = Candidate(string = "別", type = 1, length = 3u, score = 100)

        assertTrue("Utility RawFallback preview matches null topCandidate", isAlreadyApplied(rawFallback, null))
        assertFalse("RawFallback preview must not suppress a real topCandidate", isAlreadyApplied(rawFallback, normalCandidate))
        assertTrue("CandidateCommit matches identical topCandidate", isAlreadyApplied(commitTest, normalCandidate))
        assertFalse("CandidateCommit does not match different topCandidate", isAlreadyApplied(commitTest, otherCandidate))
        assertFalse("CandidateCommit does not match null topCandidate", isAlreadyApplied(commitTest, null))
        assertFalse("Null preview is never already applied", isAlreadyApplied(null, normalCandidate))
        assertFalse("Null preview is never already applied for null candidate", isAlreadyApplied(null, null))
    }

    @Test
    fun finishCustomToggleForActionSupportsSkippingRedundantWriteBeforeMutatingAction() {
        val mainView = mock(MainLayoutBinding::class.java)
        val editText = EditText(context)
        val (service, ic) = createHarness(
            editText = editText,
            mode = TenKeyQWERTYMode.Custom,
            liveConversion = true,
            flickOnly = true,
            delayTimeMs = 200,
            liveStartLength = 1,
        )

        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "handleCustomToggleText",
            ClassParameter.from(String::class.java, "key_a"),
            ClassParameter.from(List::class.java, listOf("あ", "い")),
            ClassParameter.from(List::class.java, listOf("あ", "い")),
            ClassParameter.from(MainLayoutBinding::class.java, mainView),
        )
        assertEquals(1, ic.setComposingTexts.size)

        // Mutating action path: finishCustomToggleForAction(false) cancels toggle without extra write.
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "finishCustomToggleForAction",
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        assertEquals("Skipping color restore must avoid redundant setComposingText", 1, ic.setComposingTexts.size)
        assertEquals(
            0L,
            ReflectionHelpers.callInstanceMethod<Long>(service, "customToggleRemainingMillis"),
        )
    }
}

package com.kazumaproject.markdownhelperkeyboard.ime_service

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
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshCoordinator
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter
import com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.spy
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

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val ok = super.setComposingText(text, newCursorPosition)
            setComposingTexts.add(text?.toString().orEmpty())
            notifySelection()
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
        val service = spy(
            IMEService().also { raw ->
                ReflectionHelpers.callInstanceMethod<Unit>(
                    raw,
                    "attachBaseContext",
                    ClassParameter.from(Context::class.java, context),
                )
            }
        ).also {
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

    private fun processInput(service: IMEService, mainView: MainLayoutBinding, reading: String) {
        inputFlow(service).value = reading
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "processInputString",
            ClassParameter.from(String::class.java, reading),
            ClassParameter.from(MainLayoutBinding::class.java, mainView),
        )
    }

    private fun applyLiveCandidate(service: IMEService, reading: String, surface: String) {
        assertEquals(reading, inputFlow(service).value)
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "applyFirstSuggestion",
            ClassParameter.from(
                Candidate::class.java,
                Candidate(string = surface, type = 1, length = reading.length.toUByte(), score = 100),
            ),
        )
    }

    private fun shouldDefer(service: IMEService, input: String): Boolean =
        ReflectionHelpers.callInstanceMethod(
            service,
            "shouldDeferComposingForLiveConversion",
            ClassParameter.from(String::class.java, input),
        )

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
}

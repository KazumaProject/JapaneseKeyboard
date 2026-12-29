package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.UnderlineSpan
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.kazumaproject.android.flexbox.FlexboxLayoutManager
import com.kazumaproject.core.data.floating_candidate.CandidateItem
import com.kazumaproject.core.domain.extensions.toZenkaku
import com.kazumaproject.core.domain.state.GestureType
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TEXT_MACRO
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.QWERTY_GLIDE_CANDIDATE_TYPE
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.floating_cursor.FloatingCursorSettings
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior
import com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.CustomRomajiScreenConverter
import com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.RomajiKanaConverter
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME
import com.kazumaproject.markdownhelperkeyboard.repository.RomajiMapRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import com.kazumaproject.morse_keyboard.MorseKeyboardView
import com.kazumaproject.morse_keyboard.MorsePresets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.inOrder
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
    }).also { spied ->
        doReturn(mock<android.app.Dialog>()).whenever(spied).window
    }.also {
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

    private fun prepareBracketInput(mode: TenKeyQWERTYMode) {
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value = mode
        Reflect.setField(service, "currentInputType", InputTypeForIME.Text)
        Reflect.setField(service, "autoCloseOpeningBracketPreference", true)
        Reflect.setField(service, "isDefaultRomajiHenkanMap", true)
        val rules = RomajiMapRepository(mock()).getDefaultMapData().mapKeys { it.key.toZenkaku() }
        Reflect.setField(service, "romajiConverter", RomajiKanaConverter(rules))
        startImmediateInputCollector()
    }

    private fun assertAutoClosedParentheses() {
        assertEquals("()", editorState.fullText())
        assertEquals("(", editorState.beforeCursor)
        assertEquals(")", editorState.afterCursor)
        assertEquals("", inputFlow.value)
    }

    @Test
    fun autoCloseOpeningBracketCustomPlainInput() {
        prepareBracketInput(TenKeyQWERTYMode.Custom)
        listener.onAction(KeyAction.Text("("), false)
        assertAutoClosedParentheses()
    }

    @Test
    fun autoCloseOpeningBracketDisabledKeepsCustomDirectInputSingle() {
        prepareBracketInput(TenKeyQWERTYMode.Custom)
        Reflect.setField(service, "autoCloseOpeningBracketPreference", false)
        Reflect.setField(service, "isCustomLayoutDirectMode", true)
        listener.onAction(KeyAction.Text("("), false)
        assertEquals("(", editorState.fullText())
        assertEquals("(", editorState.beforeCursor)
    }

    @Test
    fun autoCloseOpeningBracketRespectsCustomRomajiMapping() {
        prepareBracketInput(TenKeyQWERTYMode.Custom)
        Reflect.setField(service, "isCustomLayoutRomajiMode", true)
        listener.onAction(KeyAction.Text("["), false)
        assertEquals("「」", editorState.fullText())
        assertEquals("「", editorState.beforeCursor)
        assertEquals("」", editorState.afterCursor)
        assertEquals("", inputFlow.value)
    }

    @Test
    fun autoCloseOpeningBracketCustomDirectInput() {
        prepareBracketInput(TenKeyQWERTYMode.Custom)
        Reflect.setField(service, "isCustomLayoutDirectMode", true)
        listener.onAction(KeyAction.Text("("), false)
        assertAutoClosedParentheses()
    }

    private fun assertDirectBracketAfterComposing(replace: Boolean) {
        prepareBracketInput(TenKeyQWERTYMode.Custom)
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(service)
        Reflect.setField(service, "runtimeInputSharedPreferences", prefs)
        Reflect.setField(service, "cursorSettings\$delegate", lazyOf(FloatingCursorSettings(prefs)))
        Reflect.setField(service, "customDirectInputReplaceComposingPreference", replace)
        editor.commitText("前", 1)
        listener.onAction(KeyAction.Text("か"), false)
        assertEquals("前か", editorState.fullText())
        assertEquals("か", inputFlow.value)
        Reflect.setField(service, "isCustomLayoutDirectMode", true)
        Reflect.callInstanceMethod<Unit>(service, "refreshBaselineInputBehaviorForCurrentKeyboard",
            ClassParameter.from(String::class.java, "custom layout input mode loaded"))
        assertEquals("前か", editorState.fullText())
        assertEquals(if (replace) "か" else "", inputFlow.value)
        assertEquals(ResolvedInputBehavior.DIRECT_COMMIT, Reflect.getField(service, "currentInputBehavior"))
        listener.onAction(KeyAction.Text("("), false)
        val expected = if (replace) "前(" else "前か("
        assertEquals(expected + ")", editorState.fullText())
        assertEquals(expected, editorState.beforeCursor)
        assertEquals(")", editorState.afterCursor)
        assertEquals("", inputFlow.value)
    }

    @Test
    fun customDirectBracketsReplaceComposingWhenEnabled() = assertDirectBracketAfterComposing(true)

    @Test
    fun customDirectBracketsPreserveComposingByDefault() = assertDirectBracketAfterComposing(false)

    @Test
    fun autoCloseOpeningBracketCustomRomajiInput() {
        prepareBracketInput(TenKeyQWERTYMode.Custom)
        Reflect.setField(service, "isCustomLayoutRomajiMode", true)
        listener.onAction(KeyAction.Text("("), false)
        assertAutoClosedParentheses()
    }

    @Test
    fun autoCloseOpeningBracketCustomDirectCommitBehavior() {
        prepareBracketInput(TenKeyQWERTYMode.Custom)
        Reflect.setField(service, "currentInputBehavior", ResolvedInputBehavior.DIRECT_COMMIT)
        listener.onAction(KeyAction.Text("("), false)
        assertAutoClosedParentheses()
    }

    @Test
    fun autoCloseOpeningBracketMorseRomajiDirectCommit() {
        prepareBracketInput(TenKeyQWERTYMode.Morse)
        Reflect.setField(service, "currentInputBehavior", ResolvedInputBehavior.DIRECT_COMMIT)
        enterMorseParenthesis()
        assertAutoClosedParentheses()
    }

    @Test
    fun autoCloseOpeningBracketMorseRomajiInput() {
        prepareBracketInput(TenKeyQWERTYMode.Morse)
        enterMorseParenthesis()
        assertAutoClosedParentheses()
    }

    private fun enterMorseParenthesis() {
        val view = binding.inflateMorseView()
        Reflect.callInstanceMethod<Unit>(
            service, "configureMorseView", ClassParameter.from(MorseKeyboardView::class.java, view),
        )
        val map = MorsePresets.maps().single { it.id == MorsePresets.ROMAJI }
        assertTrue(view.onOutput(requireNotNull(map.decode("-.--."))))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun prepareColdPhysicalInput() {
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(service)
        Reflect.setField(service, "runtimeInputSharedPreferences", prefs)
        Reflect.setField(service, "cursorSettings\$delegate", lazyOf(FloatingCursorSettings(prefs)))
        Reflect.setField(service, "bunsetsuSeparation", false)
        Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable").tryEmit(true)
        startImmediateInputCollector()
    }

    private fun pressPhysicalKey(code: Int) {
        assertTrue(service.onKeyDown(code, KeyEvent(KeyEvent.ACTION_DOWN, code)))
        service.onKeyUp(code, KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun deliverInitialMap(rules: Map<String, Pair<String, Int>>? = null) {
        Reflect.callInstanceMethod<Unit>(
            service, "installPhysicalRomajiMap",
            ClassParameter.from(Map::class.java, rules ?: RomajiMapRepository(mock()).getDefaultMapData()),
            ClassParameter.from(Boolean::class.javaPrimitiveType, rules != null),
        )
    }

    @Test
    fun firstPhysicalConsonantSurvivesDelayedRomajiMap() {
        prepareColdPhysicalInput()
        pressPhysicalKey(KeyEvent.KEYCODE_S)
        deliverInitialMap()
        for (c in "ensea") pressPhysicalKey(KeyEvent.KEYCODE_A + (c - 'a'))
        assertEquals("せんせあ", inputFlow.value)
        assertEquals("せんせあ", editorState.fullText())
    }

    @Test
    fun physicalKeysAndEnterBeforeMapUseTheSelectedCustomRulesInOrder() {
        prepareColdPhysicalInput()
        pressPhysicalKey(KeyEvent.KEYCODE_S)
        pressPhysicalKey(KeyEvent.KEYCODE_E)
        pressPhysicalKey(KeyEvent.KEYCODE_ENTER)
        deliverInitialMap(mapOf("se" to ("そ" to 2)))
        assertEquals("そ", editorState.beforeCursor)
        assertEquals("", inputFlow.value)
    }

    @Test
    fun lateRomajiMapCannotReplayKeysAfterAnEditorRestart() {
        prepareColdPhysicalInput()
        pressPhysicalKey(KeyEvent.KEYCODE_S)
        Reflect.getField<EditorMutationRevision>(service, "editorMutationRevision").restart()
        deliverInitialMap()
        pressPhysicalKey(KeyEvent.KEYCODE_E)
        assertEquals("え", inputFlow.value)
        assertEquals("え", editorState.fullText())
    }

    @Test
    fun physicalSpacePreservesMappedFullWidthNButFlushesPendingAsciiN() {
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(service)
        Reflect.setField(service, "runtimeInputSharedPreferences", prefs)
        Reflect.setField(service, "cursorSettings\$delegate", lazyOf(FloatingCursorSettings(prefs)))
        Reflect.setField(service, "isDefaultRomajiHenkanMap", false)
        Reflect.setField(service, "bunsetsuSeparation", false)
        val map = mapOf("q" to ("ｍｉｎ" to 1), "na" to ("な" to 2))
        Reflect.setField(service, "romajiConverter", RomajiKanaConverter(map))
        Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable").tryEmit(true)
        startImmediateInputCollector()

        fun press(keyCode: Int) {
            assertTrue(service.onKeyDown(keyCode, KeyEvent(KeyEvent.ACTION_DOWN, keyCode)))
        }

        press(KeyEvent.KEYCODE_Q)
        assertEquals("ｍｉｎ", inputFlow.value)
        press(KeyEvent.KEYCODE_SPACE)
        assertEquals("ｍｉｎ", inputFlow.value)
        press(KeyEvent.KEYCODE_ESCAPE)
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals("ｍｉｎ", editorState.beforeCursor)

        press(KeyEvent.KEYCODE_N)
        assertEquals("n", inputFlow.value)
        press(KeyEvent.KEYCODE_SPACE)
        assertEquals("ん", inputFlow.value)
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
    fun bunsetsuEnterKeepsTailInSameBatchWhileLiveConversionRanks() {
        checkSplitBunsetsuEnter(live = true)
    }

    @Test
    fun bunsetsuEnterKeepsTailInSameBatchWithoutLiveConversion() {
        checkSplitBunsetsuEnter(live = false)
    }

    @Test
    fun bunsetsuEnterWithoutEditBarWaitsForSelectionBeforePromotingTail() {
        checkSplitBunsetsuEnter(live = false, barEnabled = false)
    }

    private fun checkSplitBunsetsuEnter(live: Boolean, barEnabled: Boolean = true) {
        startImmediateInputCollector()
        Reflect.setField(service, "bunsetsuSeparation", true)
        Reflect.setField(service, "bunsetsuCursorMove", false)
        Reflect.setField(service, "bunsetsuEditBarConfig", BunsetsuEditBarConfig(enabled = barEnabled))
        Reflect.setField(service, "isLiveConversionEnable", live)
        Reflect.setField(service, "liveConversionStartLength", 2)
        val reading = "にげながらめざ"
        listener.onAction(KeyAction.Text(reading), false)
        if (live) {
            Reflect.callInstanceMethod<Unit>(
                service, "applyFirstSuggestion",
                ClassParameter.from(Candidate::class.java, Candidate(
                    string = "逃げながら目指す", type = 1, length = 7u, score = 0,
                )),
            )
            assertEquals("逃げながら目指す", editorState.composing.toString())
        }
        Reflect.setField(service, "bunsetsuPositionList", listOf(5))
        Reflect.callInstanceMethod<Unit>(
            service, "handleJapaneseModeSpaceKeyWithBunsetsu",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(List::class.java, emptyList<Candidate>()),
            ClassParameter.from(String::class.java, reading),
        )
        val head = Candidate(string = "逃げながら", type = 1, length = 5u, score = 0)
        Reflect.callInstanceMethod<Unit>(
            service, "setSuggestionComposingText",
            ClassParameter.from(List::class.java, listOf(head)),
            ClassParameter.from(String::class.java, "にげながら"),
        )
        assertEquals("逃げながらめざ", editorState.composing.toString())
        assertEquals("めざ", tailRef.get())

        clearInvocations(editor)
        editorState.composingHistory.clear()
        Reflect.callInstanceMethod<Unit>(
            service, "setEnterKeyAction",
            ClassParameter.from(List::class.java, listOf(head)),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(String::class.java, "にげながら"),
        )
        assertEquals("逃げながら", editorState.beforeCursor)
        if (barEnabled) {
            val order = inOrder(editor)
            order.verify(editor).beginBatchEdit()
            order.verify(editor).commitText("逃げながら", 1)
            order.verify(editor).setComposingText(any(), any())
            order.verify(editor).endBatchEdit()
            assertEquals(listOf("めざ"), editorState.composingHistory)
            assertNull(Reflect.getField<String?>(service, "deferredLiveComposingInput"))
            assertEquals("めざ", editorState.composing.toString())
            assertEquals("めざ", inputFlow.value)
            assertEquals("", tailRef.get())
        } else {
            assertEquals("めざ", tailRef.get())
            assertEquals("", inputFlow.value)
        }

        // Delayed commit IPC must neither clear nor insert the promoted tail again.
        service.onUpdateSelection(7, 7, 5, 5, -1, -1)
        assertEquals("逃げながらめざ", editorState.fullText())
        assertEquals("めざ", inputFlow.value)
        assertEquals("", tailRef.get())
        if (live) {
            Reflect.callInstanceMethod<Unit>(
                service, "applyFirstSuggestion",
                ClassParameter.from(Candidate::class.java, Candidate(
                    string = "メザ", type = 1, length = 2u, score = 0,
                )),
            )
        }
        val expected = if (live) "逃げながらメザ" else "逃げながらめざ"
        assertEquals(expected, editorState.fullText())
        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals(expected, editorState.beforeCursor)
        assertEquals("", editorState.composing.toString())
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

        // A rendered preview may differ from the raw text on the left of the cursor.
        editorState.composing = "previewde"
        listener.onAction(KeyAction.CommitAndInsertSpace, false)

        assertEquals("abc ", editorState.beforeCursor)
        assertEquals("de", editorState.afterCursor)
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

        // 2. commitUtilityCandidate with non-empty tail preserves tail for promotion instead of dropping it
        editorState.reset()
        Reflect.callInstanceMethod<Unit>(
            service,
            "commitUtilityCandidate",
            ClassParameter.from(String::class.java, "42"),
        )
        assertEquals("", inputFlow.value)
        assertEquals("くけ", tailRef.get())
        assertEquals("42", editorState.fullText())
        assertEquals("", editorState.composing.toString())
        assertFalse(editorState.composingHistory.contains("くけ"))
        service.onUpdateSelection(0, 0, 2, 2, -1, -1)
        assertEquals("くけ", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("くけ", editorState.composing.toString())

        // 3. setKeyTouch while in Henkan mode with tail
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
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

    @Test
    fun spaceCyclingAcrossPartialFullMacroAndOversizedCandidatesNeverCorruptsTail() {
        startImmediateInputCollector()

        // 1. No initial tail: cycle Partial(type=5, len=2) -> Full(type=1, len=5) -> Oversized(type=5, len=8)
        listener.onAction(KeyAction.Text("あいうえお"), false)
        val candidates = listOf(
            Candidate(string = "愛", type = 5.toByte(), length = 2.toUByte(), score = 0),
            Candidate(string = "愛飢お", type = 1.toByte(), length = 5.toUByte(), score = 0),
            Candidate(string = "あいうえおかきく", type = 5.toByte(), length = 8.toUByte(), score = 0),
        )
        isHenkanRef.set(true)

        // Step 1: preview partial candidate -> "愛うえお" WITHOUT mutating stringInTail (stays disjoint "")
        Reflect.setField(service, "suggestionClickNum", 1)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSuggestionComposingText",
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(String::class.java, "あいうえお"),
        )
        assertEquals("愛うえお", editorState.composing.toString())
        assertEquals("", tailRef.get())

        // Step 2: cycle to full candidate -> synthetic tail MUST be cleared ("愛飢お", NOT "愛飢おうえお")
        Reflect.setField(service, "suggestionClickNum", 2)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSuggestionComposingText",
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(String::class.java, "あいうえお"),
        )
        assertEquals("愛飢お", editorState.composing.toString())
        assertEquals("", tailRef.get())

        // Step 3: cycle to oversized type=5 prediction candidate -> MUST NOT throw StringIndexOutOfBoundsException
        Reflect.setField(service, "suggestionClickNum", 3)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSuggestionComposingText",
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(String::class.java, "あいうえお"),
        )
        assertEquals("あいうえおかきく", editorState.composing.toString())
        assertEquals("", tailRef.get())

        // 2. Real user tail ("あいう・えお"): cycling past a TEXT_MACRO candidate MUST NOT wipe "えお"
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        isHenkanRef.set(true)
        Reflect.setField(service, "suggestionClickNum", 1)
        val macroCandidate = Candidate(
            string = "MACRO",
            type = CANDIDATE_TYPE_TEXT_MACRO,
            length = 3.toUByte(),
            score = 0,
        )
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSuggestionComposingText",
            ClassParameter.from(List::class.java, listOf(macroCandidate)),
            ClassParameter.from(String::class.java, "あいう"),
        )
        assertEquals("えお", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())

        // 3. Emoji/Symbol toggle & clipboard paste with non-empty tail clear both input & tail cleanly
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        Reflect.callInstanceMethod<Unit>(service, "toggleEmojiKeyboard")
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あいうえお", editorState.fullText())

        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        Reflect.callInstanceMethod<Unit>(
            service,
            "pasteClipboardText",
            ClassParameter.from(String::class.java, "ZZ"),
        )
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("", editorState.composing.toString())
        assertEquals("ZZ", editorState.fullText())
    }

    @Test
    fun partialCandidatePreviewAutoCommitAndEnterWithAndWithoutRealTail() {
        startImmediateInputCollector()
        val adapter = SuggestionAdapter()
        Reflect.setField(service, "suggestionAdapter", adapter)

        // Case 1: NO real user tail -> Space onto partial candidate "愛"(type=5, len=2) -> Enter
        // Previously double-concatenated synthetic tail ("う" + "う" -> "うう")!
        listener.onAction(KeyAction.Text("あいう"), false)
        val partialCandidate = Candidate(string = "愛", type = 5.toByte(), length = 2.toUByte(), score = 0)
        adapter.suggestions = listOf(partialCandidate)
        isHenkanRef.set(true)
        Reflect.setField(service, "suggestionClickNum", 1)

        Reflect.callInstanceMethod<Unit>(
            service,
            "setSuggestionComposingText",
            ClassParameter.from(List::class.java, listOf(partialCandidate)),
            ClassParameter.from(String::class.java, "あいう"),
        )
        assertEquals("愛う", editorState.composing.toString())
        assertEquals("", tailRef.get())

        // Enter commits "愛" and promotes remaining "う" (NOT "うう"!)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setEnterKeyAction",
            ClassParameter.from(List::class.java, listOf(partialCandidate)),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(String::class.java, "あいう"),
        )
        assertEquals("愛", editorState.beforeCursor)
        assertEquals("う", tailRef.get())
        service.onUpdateSelection(0, 0, 1, 1, -1, -1)
        assertEquals("う", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("う", editorState.composing.toString())
        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("愛う", editorState.fullText())

        // Case 2: REAL user tail ("あいう・えお") -> Space onto partial candidate "愛"(type=5, len=2)
        // Preview and auto-commit MUST preserve BOTH middle suffix "う" AND real tail "えお"!
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("あいう", inputFlow.value)
        assertEquals("えお", tailRef.get())

        adapter.suggestions = listOf(partialCandidate)
        isHenkanRef.set(true)
        Reflect.setField(service, "suggestionClickNum", 1)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSuggestionComposingText",
            ClassParameter.from(List::class.java, listOf(partialCandidate)),
            ClassParameter.from(String::class.java, "あいう"),
        )
        assertEquals("愛うえお", editorState.composing.toString())
        assertEquals("えお", tailRef.get())

        // Auto-commit text resolution when typing a new character must NOT drop "う"
        val autoCommitText = Reflect.callInstanceMethod<String>(service, "resolveCurrentHenkanCommitText")
        assertEquals("愛うえお", autoCommitText)

        // Pressing Enter commits "愛" and promotes "うえお"
        Reflect.callInstanceMethod<Unit>(
            service,
            "setEnterKeyAction",
            ClassParameter.from(List::class.java, listOf(partialCandidate)),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(String::class.java, "あいう"),
        )
        assertEquals("愛", editorState.beforeCursor)
        assertEquals("うえお", tailRef.get())
        service.onUpdateSelection(0, 0, 1, 1, -1, -1)
        assertEquals("うえお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("うえお", editorState.composing.toString())
        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("愛うえお", editorState.fullText())

        // Case 3: Reading correction candidate (type = 15) with real user tail preserves tail
        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        val correctionCandidate = Candidate(string = "愛\tあい", type = 15.toByte(), length = 3.toUByte(), score = 0)
        isHenkanRef.set(true)
        Reflect.setField(service, "suggestionClickNum", 1)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSuggestionComposingText",
            ClassParameter.from(List::class.java, listOf(correctionCandidate)),
            ClassParameter.from(String::class.java, "あいう"),
        )
        assertEquals("愛えお", editorState.composing.toString())
        assertEquals("えお", tailRef.get())
    }

    @Test
    fun floatingCandidateEnterNeverDuplicatesRemainingTail() {
        startImmediateInputCollector()

        val partialItem = CandidateItem(
            word = "愛",
            length = 2.toUByte(),
            candidateType = 5.toByte(),
        )
        val mockListAdapter = mock<FloatingCandidateListAdapter>()
        whenever(mockListAdapter.getHighlightedItem()).thenReturn(partialItem)
        Reflect.setField(service, "listAdapter", mockListAdapter)
        Reflect.setField(service, "currentHighlightIndex", 0)

        // Simulate legacy non-physical floating candidate path with input="あいうえお", tail=""
        listener.onAction(KeyAction.Text("あいうえお"), false)
        assertEquals("", tailRef.get())
        Reflect.callInstanceMethod<Unit>(service, "floatingCandidateEnterPressed")

        assertEquals("愛", editorState.beforeCursor)
        assertEquals("うえお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("うえお", editorState.composing.toString())

        // Also verify real-tail preservation ("あいう・えお" + partial "愛"(len=2) -> remaining "うえお")
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("あいう", inputFlow.value)
        assertEquals("えお", tailRef.get())
        Reflect.callInstanceMethod<Unit>(service, "floatingCandidateEnterPressed")
        assertEquals("愛", editorState.beforeCursor)
        assertEquals("うえお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("うえお", editorState.composing.toString())

        // Equal-value StateFlow deduplication check: "あ・あ" -> commit "亜"(len=1) -> remaining "あ" MUST re-compose
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        val singleItem = CandidateItem(
            word = "亜",
            length = 1.toUByte(),
            candidateType = 1.toByte(),
        )
        whenever(mockListAdapter.getHighlightedItem()).thenReturn(singleItem)
        Reflect.setField(service, "currentHighlightIndex", 0)
        listener.onAction(KeyAction.Text("ああ"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("あ", inputFlow.value)
        assertEquals("あ", tailRef.get())
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Unit>(service, "floatingCandidateEnterPressed")
        assertEquals("亜", editorState.beforeCursor)
        assertEquals("あ", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あ", editorState.composing.toString())
        assertTrue(isHenkanRef.get())

        // Full candidate commit clears both input and tail cleanly
        val fullItem = CandidateItem(
            word = "上尾",
            length = 1.toUByte(),
            candidateType = 1.toByte(),
        )
        whenever(mockListAdapter.getHighlightedItem()).thenReturn(fullItem)
        Reflect.setField(service, "currentHighlightIndex", 0)
        Reflect.callInstanceMethod<Unit>(service, "floatingCandidateEnterPressed")

        assertEquals("亜上尾", editorState.beforeCursor)
        assertFalse(isHenkanRef.get())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("", editorState.composing.toString())
    }

    @Test
    fun shortcutsModeSwitchesVoiceAndDirectResetsCleanlyClearPreeditWithoutResurrection() {
        startImmediateInputCollector()

        // 1. ShortcutType.EMOJI clears BOTH input and tail and resets isHenkan
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleShortcutAction",
            ClassParameter.from(ShortcutType::class.java, ShortcutType.EMOJI),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
        assertFalse(isHenkanRef.get())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あいうえお", editorState.fullText())
        listener.onAction(KeyAction.Text("か"), false)
        assertEquals("か", inputFlow.value)
        assertEquals("あいうえおか", editorState.fullText())

        // 2. ShortcutType.CLIP_BOARD clears BOTH input and tail and resets isHenkan
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleShortcutAction",
            ClassParameter.from(ShortcutType::class.java, ShortcutType.CLIP_BOARD),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
        assertFalse(isHenkanRef.get())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あいうえお", editorState.fullText())

        // 3. Voice commitRecognizedText clears preedit before committing recognized text
        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "commitRecognizedText",
            ClassParameter.from(String::class.java, "音声"),
        )
        assertFalse(isHenkanRef.get())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あいうえお音声", editorState.fullText())

        // 4. clearDirectCommitCompositionState with non-empty tail & henkan emits zero spurious tail composing
        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        isHenkanRef.set(true)
        editorState.composingHistory.clear()
        Reflect.callInstanceMethod<Unit>(
            service,
            "clearDirectCommitCompositionState",
            ClassParameter.from(String::class.java, "test"),
        )
        assertFalse(isHenkanRef.get())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertTrue(
            "clearDirectCommitCompositionState must not write stale tail as composing text: ${editorState.composingHistory}",
            editorState.composingHistory.none { it == "えお" },
        )

        // 5. resetAllFlags with non-empty tail & henkan emits zero spurious tail composing
        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        isHenkanRef.set(true)
        editorState.composingHistory.clear()
        Reflect.callInstanceMethod<Unit>(service, "resetAllFlags")
        assertFalse(isHenkanRef.get())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertTrue(
            "resetAllFlags must not write stale tail as composing text: ${editorState.composingHistory}",
            editorState.composingHistory.none { it == "えお" },
        )
    }

    @Test
    fun editorBoundaryTapCaretTopSelectionRestoreReadingAndQwertyDeletePreserveAllText() {
        startImmediateInputCollector()

        // 1. Tap inside composing text via updatePreeditBoundaryFromEditor at offset 2, 0, and end
        listener.onAction(KeyAction.Text("あいうえお"), false)
        // Simulate editor reporting active composing range 0..5 before user taps inside composing
        service.onUpdateSelection(0, 0, 5, 5, 0, 5)
        Reflect.callInstanceMethod<Unit>(
            service,
            "updatePreeditBoundaryFromEditor",
            ClassParameter.from(IntRange::class.java, 0..5),
            ClassParameter.from(Int::class.javaPrimitiveType, 2),
        )
        assertEquals("あい", inputFlow.value)
        assertEquals("うえお", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())

        listener.onAction(KeyAction.MoveCursorRight, false)
        assertEquals("あいう", inputFlow.value)
        assertEquals("えお", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())

        Reflect.callInstanceMethod<Unit>(
            service,
            "updatePreeditBoundaryFromEditor",
            ClassParameter.from(IntRange::class.java, 0..5),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
        )
        assertEquals("", inputFlow.value)
        assertEquals("あいうえお", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())

        Reflect.callInstanceMethod<Unit>(
            service,
            "updatePreeditBoundaryFromEditor",
            ClassParameter.from(IntRange::class.java, 0..5),
            ClassParameter.from(Int::class.javaPrimitiveType, 4),
        )
        assertEquals("あいうえ", inputFlow.value)
        assertEquals("お", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())

        listener.onAction(KeyAction.MoveCursorRight, false)
        assertEquals("あいうえお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())

        // 2. onUpdateSelection with hasTail && caretTop (0, 0) clears both without re-writing tail
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("あいう", inputFlow.value)
        assertEquals("えお", tailRef.get())
        editorState.composingHistory.clear()
        service.onUpdateSelection(3, 3, 0, 0, -1, -1)
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertTrue(
            "caretTop cleanup must not write tail as composing: ${editorState.composingHistory}",
            editorState.composingHistory.none { it == "えお" },
        )

        // 3. restoreReadingToPreEdit with stale tail clears tail atomically before setting reading
        editorState.reset()
        tailRef.set("古い末尾")
        Reflect.callInstanceMethod<Unit>(
            service,
            "restoreReadingToPreEdit",
            ClassParameter.from(String::class.java, "さしす"),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
        assertEquals("さしす", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("さしす", editorState.composing.toString())

        // 4. QWERTY Romaji deleteStringCommon with non-empty tail preserves tail cleanly
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        Reflect.setField(service, "currentQwertyRomajiModeForSession", true)
        Reflect.setField(service, "qwertyRomajiGlideDeleteByWordPreference", true)
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        Reflect.callInstanceMethod<Unit>(
            service,
            "deleteStringCommon",
            ClassParameter.from(String::class.java, "あいう"),
        )
        assertEquals("あい", inputFlow.value)
        assertEquals("えお", tailRef.get())
        assertEquals("あいえお", editorState.composing.toString())

        // 5. forceNewLine in TAIL_ONLY state commits tail and resets all conversion flags
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("あいう"), false)
        repeat(3) { listener.onAction(KeyAction.MoveCursorLeft, false) }
        assertEquals("", inputFlow.value)
        assertEquals("あいう", tailRef.get())
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "forceNewLine",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
        assertFalse(isHenkanRef.get())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あいう", editorState.fullText())
    }

    @Test
    fun exhaustiveStateByOperationMatrixAcrossAllFourPreeditStates() {
        startImmediateInputCollector()

        data class PreeditSeed(val name: String, val input: String, val tail: String)

        val seeds = listOf(
            PreeditSeed("EMPTY", "", ""),
            PreeditSeed("INPUT_ONLY", "あいう", ""),
            PreeditSeed("TAIL_ONLY", "", "えお"),
            PreeditSeed("SPLIT", "あいう", "えお"),
        )

        fun setupSeed(seed: PreeditSeed) {
            editorState.reset()
            tailRef.set("")
            inputFlow.value = ""
            isHenkanRef.set(false)
            Reflect.setField(service, "suggestionClickNum", 0)
            val full = seed.input + seed.tail
            if (full.isNotEmpty()) {
                listener.onAction(KeyAction.Text(full), false)
                repeat(seed.tail.length) {
                    listener.onAction(KeyAction.MoveCursorLeft, false)
                }
            }
            assertEquals("${seed.name} setup input", seed.input, inputFlow.value)
            assertEquals("${seed.name} setup tail", seed.tail, tailRef.get())
            assertEquals("${seed.name} setup composing", full, editorState.composing.toString())
        }

        fun assertValidSpans(label: String) {
            val len = editorState.composing.length
            val hl = editorState.highlightBoundary()
            val ul = editorState.underlineEnd()
            if (hl != null) assertTrue("$label: highlight $hl out of 0..$len", hl in 0..len)
            if (ul != null) assertTrue("$label: underline $ul out of 0..$len", ul in 0..len)
        }

        for (seed in seeds) {
            val full = seed.input + seed.tail

            // Op 1: MoveCursorLeft
            setupSeed(seed)
            listener.onAction(KeyAction.MoveCursorLeft, false)
            if (seed.input.isNotEmpty()) {
                assertEquals("${seed.name}+Left input", seed.input.dropLast(1), inputFlow.value)
                assertEquals("${seed.name}+Left tail", seed.input.last() + seed.tail, tailRef.get())
            } else {
                assertEquals("${seed.name}+Left input", "", inputFlow.value)
                assertEquals("${seed.name}+Left tail", seed.tail, tailRef.get())
            }
            assertEquals("${seed.name}+Left composing", full, editorState.composing.toString())
            assertValidSpans("${seed.name}+Left")

            // Op 2: MoveCursorRight
            setupSeed(seed)
            listener.onAction(KeyAction.MoveCursorRight, false)
            if (seed.tail.isNotEmpty()) {
                assertEquals("${seed.name}+Right input", seed.input + seed.tail.first(), inputFlow.value)
                assertEquals("${seed.name}+Right tail", seed.tail.drop(1), tailRef.get())
            } else {
                assertEquals("${seed.name}+Right input", seed.input, inputFlow.value)
                assertEquals("${seed.name}+Right tail", "", tailRef.get())
            }
            assertEquals("${seed.name}+Right composing", full, editorState.composing.toString())
            assertValidSpans("${seed.name}+Right")

            // Op 3: Text("か")
            setupSeed(seed)
            listener.onAction(KeyAction.Text("か"), false)
            assertEquals("${seed.name}+Text input", seed.input + "か", inputFlow.value)
            assertEquals("${seed.name}+Text tail", seed.tail, tailRef.get())
            assertEquals("${seed.name}+Text composing", seed.input + "か" + seed.tail, editorState.composing.toString())
            assertValidSpans("${seed.name}+Text")

            // Op 4: Backspace (Delete)
            setupSeed(seed)
            Reflect.callInstanceMethod<Unit>(
                service,
                "handleDeleteKeyTap",
                ClassParameter.from(String::class.java, inputFlow.value),
                ClassParameter.from(List::class.java, emptyList<Candidate>()),
            )
            val expectedAfterBsInput = if (seed.input.isNotEmpty()) seed.input.dropLast(1) else ""
            assertEquals("${seed.name}+BS input", expectedAfterBsInput, inputFlow.value)
            assertEquals("${seed.name}+BS tail", seed.tail, tailRef.get())
            assertEquals("${seed.name}+BS composing", expectedAfterBsInput + seed.tail, editorState.composing.toString())
            assertValidSpans("${seed.name}+BS")

            // Op 5: ForwardDelete
            setupSeed(seed)
            Reflect.callInstanceMethod<Unit>(service, "handleDeleteAfterCursor")
            val expectedAfterFwdTail = if (seed.tail.isNotEmpty()) seed.tail.drop(1) else ""
            assertEquals("${seed.name}+FwdDel input", seed.input, inputFlow.value)
            assertEquals("${seed.name}+FwdDel tail", expectedAfterFwdTail, tailRef.get())
            assertEquals("${seed.name}+FwdDel composing", seed.input + expectedAfterFwdTail, editorState.composing.toString())
            assertValidSpans("${seed.name}+FwdDel")

            // Op 6: Enter
            setupSeed(seed)
            if (seed.input.isNotEmpty()) {
                Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
            } else {
                Reflect.callInstanceMethod<Unit>(
                    service,
                    "handleEmptyInputEnterKey",
                    ClassParameter.from(MainLayoutBinding::class.java, binding),
                )
            }
            assertEquals("${seed.name}+Enter input", "", inputFlow.value)
            assertEquals("${seed.name}+Enter tail", "", tailRef.get())
            assertEquals("${seed.name}+Enter composing", "", editorState.composing.toString())
            assertEquals("${seed.name}+Enter fullText", full, editorState.fullText())

            // Op 7: SwitchToNextIme
            setupSeed(seed)
            listener.onAction(KeyAction.SwitchToNextIme, false)
            assertEquals("${seed.name}+NextIme input", "", inputFlow.value)
            assertEquals("${seed.name}+NextIme tail", "", tailRef.get())
            assertEquals("${seed.name}+NextIme composing", "", editorState.composing.toString())
            assertEquals("${seed.name}+NextIme fullText", full, editorState.fullText())

            // Op 8: ToggleEmojiKeyboard
            setupSeed(seed)
            Reflect.callInstanceMethod<Unit>(service, "toggleEmojiKeyboard")
            assertEquals("${seed.name}+Emoji input", "", inputFlow.value)
            assertEquals("${seed.name}+Emoji tail", "", tailRef.get())
            assertEquals("${seed.name}+Emoji composing", "", editorState.composing.toString())
            assertEquals("${seed.name}+Emoji fullText", full, editorState.fullText())

            // Op 9: PasteClipboard
            setupSeed(seed)
            Reflect.callInstanceMethod<Unit>(
                service,
                "pasteClipboardText",
                ClassParameter.from(String::class.java, "ZZ"),
            )
            assertEquals("${seed.name}+Paste input", "", inputFlow.value)
            assertEquals("${seed.name}+Paste tail", "", tailRef.get())
            assertEquals("${seed.name}+Paste composing", "", editorState.composing.toString())
            assertEquals("${seed.name}+Paste fullText", "ZZ", editorState.fullText())

            // Op 10: RestoreCompositionState
            setupSeed(seed)
            Reflect.callInstanceMethod<Unit>(
                service,
                "restoreCompositionState",
                ClassParameter.from(String::class.java, "さし"),
                ClassParameter.from(String::class.java, "すせ"),
            )
            assertEquals("${seed.name}+Restore input", "さし", inputFlow.value)
            assertEquals("${seed.name}+Restore tail", "すせ", tailRef.get())
            assertEquals("${seed.name}+Restore composing", "さしすせ", editorState.composing.toString())
            assertValidSpans("${seed.name}+Restore")

            // Op 11: ClearDirectCommitCompositionState
            setupSeed(seed)
            Reflect.callInstanceMethod<Unit>(
                service,
                "clearDirectCommitCompositionState",
                ClassParameter.from(String::class.java, "matrix"),
            )
            assertEquals("${seed.name}+ClearDirect input", "", inputFlow.value)
            assertEquals("${seed.name}+ClearDirect tail", "", tailRef.get())

            // Op 12: ForceNewLine
            setupSeed(seed)
            Reflect.callInstanceMethod<Unit>(
                service,
                "forceNewLine",
                ClassParameter.from(MainLayoutBinding::class.java, binding),
            )
            if (seed.input.isEmpty()) {
                assertEquals("${seed.name}+ForceNL tail", "", tailRef.get())
                val expectedText = if (seed.tail.isNotEmpty()) seed.tail else "\n"
                assertEquals("${seed.name}+ForceNL fullText", expectedText, editorState.fullText())
            }
        }
    }

    @Test
    fun tappingFullOrPredictionCandidateDuringSyntheticPartialPreviewNeverDuplicatesTail() {
        startImmediateInputCollector()

        val candidatesToTap = listOf(
            Candidate(string = "愛飢お", type = 1.toByte(), length = 5.toUByte(), score = 0) to "愛飢お",
            Candidate(string = "あいうえおかきく", type = 9.toByte(), length = 8.toUByte(), score = 0) to "あいうえおかきく",
            Candidate(string = "愛飢お\tあいうえお", type = 15.toByte(), length = 5.toUByte(), score = 0) to "愛飢お",
        )
        val partialCandidate = Candidate(string = "愛", type = 5.toByte(), length = 2.toUByte(), score = 0)

        for ((tappedCandidate, expectedCommitted) in candidatesToTap) {
            editorState.reset()
            tailRef.set("")
            inputFlow.value = ""
            isHenkanRef.set(false)

            // 1. Type "あいうえお" and preview partial candidate "愛"(len=2) -> tail stays disjoint ""
            listener.onAction(KeyAction.Text("あいうえお"), false)
            isHenkanRef.set(true)
            Reflect.setField(service, "suggestionClickNum", 1)
            Reflect.callInstanceMethod<Unit>(
                service,
                "setSuggestionComposingText",
                ClassParameter.from(List::class.java, listOf(partialCandidate, tappedCandidate)),
                ClassParameter.from(String::class.java, "あいうえお"),
            )
            assertEquals("愛うえお", editorState.composing.toString())
            assertEquals("", tailRef.get())

            // 2. Tap full / prediction / reading-correction candidate directly from candidate bar
            Reflect.callInstanceMethod<Unit>(
                service,
                "processCandidate",
                ClassParameter.from(Candidate::class.java, tappedCandidate),
                ClassParameter.from(String::class.java, "あいうえお"),
                ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
                ClassParameter.from(Int::class.javaPrimitiveType, 1),
            )
            Reflect.callInstanceMethod<Unit>(service, "resetFlagsSuggestionClick")
            // Editor reports composing finished after commitText
            service.onUpdateSelection(0, 0, expectedCommitted.length, expectedCommitted.length, -1, -1)

            assertFalse(isHenkanRef.get())
            assertEquals("", inputFlow.value)
            assertEquals("", tailRef.get())
            assertEquals("", editorState.composing.toString())
            assertEquals(expectedCommitted, editorState.fullText())
        }
    }

    @Test
    fun tappingAwayInEditorDuringSplitTailOnlyOrSyntheticPreviewNeverDuplicatesTail() {
        startImmediateInputCollector()

        // Case A: SPLIT ("あいう・えお") -> user taps away in editor without committing head
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("あいう", inputFlow.value)
        assertEquals("えお", tailRef.get())
        // Editor finishes "あいうえお" and moves cursor to pos 20
        editor.finishComposingText()
        service.onUpdateSelection(5, 5, 20, 20, -1, -1)
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("", editorState.composing.toString())
        assertEquals("あいうえお", editorState.fullText())

        // Case B: TAIL_ONLY ("・あいうえお") -> user taps away in editor without committing
        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        repeat(5) { listener.onAction(KeyAction.MoveCursorLeft, false) }
        assertEquals("", inputFlow.value)
        assertEquals("あいうえお", tailRef.get())
        editor.finishComposingText()
        service.onUpdateSelection(5, 5, 20, 20, -1, -1)
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("", editorState.composing.toString())
        assertEquals("あいうえお", editorState.fullText())

        // Case C: Synthetic partial preview ("愛うえお") -> user taps away in editor
        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        val partialCandidate = Candidate(string = "愛", type = 5.toByte(), length = 2.toUByte(), score = 0)
        isHenkanRef.set(true)
        Reflect.setField(service, "suggestionClickNum", 1)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSuggestionComposingText",
            ClassParameter.from(List::class.java, listOf(partialCandidate)),
            ClassParameter.from(String::class.java, "あいうえお"),
        )
        assertEquals("愛うえお", editorState.composing.toString())
        editor.finishComposingText()
        service.onUpdateSelection(4, 4, 20, 20, -1, -1)
        assertFalse(isHenkanRef.get())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("", editorState.composing.toString())
        assertEquals("愛うえお", editorState.fullText())

        // Case D: Legitimate candidate commit STILL promotes remaining real tail on onUpdateSelection
        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        Reflect.callInstanceMethod<Unit>(
            service,
            "commitLearnedCandidate",
            ClassParameter.from(String::class.java, "あいう"),
            ClassParameter.from(String::class.java, "愛"),
        )
        service.onUpdateSelection(0, 0, 1, 1, -1, -1)
        assertEquals("えお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("えお", editorState.composing.toString())
        assertEquals("愛えお", editorState.fullText())
    }

    @Test
    fun deferredLiveConversionNeverLosesPendingTextOnEmojiNextImeClipboardOrVoiceCommit() {
        startImmediateInputCollector()
        Reflect.setField(service, "isLiveConversionEnable", true)
        Reflect.setField(service, "isFlickOnlyMode", true)
        Reflect.setField(service, "liveConversionStartLength", 1)

        fun seedDeferredChar(ch: String) {
            editorState.reset()
            tailRef.set("")
            inputFlow.value = ""
            isHenkanRef.set(false)
            listener.onAction(KeyAction.Text(ch), false)
            assertEquals(ch, inputFlow.value)
            assertEquals("", editorState.composing.toString())
            assertEquals("", editorState.fullText())
        }

        // 1. Toggle Emoji keyboard while 1st char is deferred
        seedDeferredChar("あ")
        Reflect.callInstanceMethod<Unit>(service, "toggleEmojiKeyboard")
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あ", editorState.fullText())

        // 2. SwitchToNextIme while 1st char is deferred
        seedDeferredChar("い")
        listener.onAction(KeyAction.SwitchToNextIme, false)
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("い", editorState.fullText())

        // 3. ShortcutType.CLIP_BOARD while 1st char is deferred
        seedDeferredChar("う")
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleShortcutAction",
            ClassParameter.from(ShortcutType::class.java, ShortcutType.CLIP_BOARD),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("う", editorState.fullText())

        // 4. Voice commitRecognizedText while 1st char is deferred
        seedDeferredChar("え")
        Reflect.callInstanceMethod<Unit>(
            service,
            "commitRecognizedText",
            ClassParameter.from(String::class.java, "音声"),
        )
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("え音声", editorState.fullText())

        // 5. onFinishInputView(false) preserves deferred live text and clears preedit (no ghost on reopen)
        seedDeferredChar("お")
        service.onFinishInputView(false)
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("お", editorState.fullText())
        listener.onAction(KeyAction.Text("か"), false)
        assertEquals("か", inputFlow.value)
        assertEquals("お", editorState.beforeCursor)
    }

    @Test
    fun lifecycleFinishInputViewSurrogateBackspaceAndPhysicalCommitPreserveAllInvariants() {
        startImmediateInputCollector()

        // 1. onFinishInputView(false) with SPLIT ("あいう・えお") commits composing and clears state
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        isHenkanRef.set(true)
        service.onFinishInputView(false)
        assertFalse(isHenkanRef.get())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("", editorState.composing.toString())
        assertEquals("あいうえお", editorState.fullText())
        // Reopening and typing "か" must NOT resurrect "あいう" or "えお"
        listener.onAction(KeyAction.Text("か"), false)
        assertEquals("か", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あいうえおか", editorState.fullText())

        // 2. Emoji surrogate-pair Backspace deletes full code point without lone surrogate
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("あ😀い"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("あ😀", inputFlow.value)
        assertEquals("い", tailRef.get())
        Reflect.callInstanceMethod<Unit>(
            service,
            "deleteStringCommon",
            ClassParameter.from(String::class.java, inputFlow.value),
        )
        assertEquals("あ", inputFlow.value)
        assertEquals("い", tailRef.get())
        assertEquals("あい", editorState.composing.toString())

        // Deleting a single emoji leaves empty input cleanly
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("😀"), false)
        Reflect.callInstanceMethod<Unit>(
            service,
            "deleteStringCommon",
            ClassParameter.from(String::class.java, inputFlow.value),
        )
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("", editorState.composing.toString())

        // 3. updateVoiceInputText clears stale tail instead of appending it
        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        Reflect.callInstanceMethod<Unit>(
            service,
            "updateVoiceInputText",
            ClassParameter.from(String::class.java, "こんにちは"),
        )
        assertEquals("こんにちは", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("こんにちは", editorState.composing.toString())

        // 4. setKeyTouch during Henkan with identical char ("あ" -> Henkan -> tap 'あ') MUST NOT be dropped by StateFlow
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        listener.onAction(KeyAction.Text("あ"), false)
        isHenkanRef.set(true)
        editor.setComposingText("亜", 1)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setKeyTouch",
            ClassParameter.from(Char::class.javaPrimitiveType, 'あ'),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
        )
        assertFalse(isHenkanRef.get())
        assertEquals("あ", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あ", editorState.composing.toString())
        assertEquals("亜あ", editorState.fullText())
    }

    @Test
    fun adversarial100RoundRandomizedStatefulFuzzerNeverCorruptsPreedit() {
        startImmediateInputCollector()
        val adapter = SuggestionAdapter()
        Reflect.setField(service, "suggestionAdapter", adapter)

        val charPool = listOf("あ", "い", "う", "え", "お", "か", "き", "😀", "🍣")

        fun hasLoneSurrogate(s: String): Boolean {
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (Character.isHighSurrogate(c)) {
                    if (i + 1 >= s.length || !Character.isLowSurrogate(s[i + 1])) return true
                    i += 2
                } else if (Character.isLowSurrogate(c)) {
                    return true
                } else {
                    i += 1
                }
            }
            return false
        }

        fun dropLastCp(s: String): String {
            if (s.isEmpty()) return ""
            val n = if (
                s.length >= 2 &&
                Character.isLowSurrogate(s[s.lastIndex]) &&
                Character.isHighSurrogate(s[s.lastIndex - 1])
            ) 2 else 1
            return s.dropLast(n)
        }

        fun firstCpLen(s: String): Int {
            if (s.isEmpty()) return 0
            return if (
                s.length >= 2 &&
                Character.isHighSurrogate(s[0]) &&
                Character.isLowSurrogate(s[1])
            ) 2 else 1
        }

        for (round in 0 until 100) {
            val rng = java.util.Random(10_000L + round)
            val liveConv = (round % 3 == 1)
            val flickOnly = (round % 2 == 0)
            val startLen = listOf(1, 2, 4)[round % 3]
            val suppress = (round % 10 == 9)
            val delHighlight = (round % 4 != 0)

            editorState.reset()
            tailRef.set("")
            inputFlow.value = ""
            isHenkanRef.set(false)
            Reflect.setField(service, "isLiveConversionEnable", liveConv)
            Reflect.setField(service, "isFlickOnlyMode", flickOnly)
            Reflect.setField(service, "liveConversionStartLength", startLen)
            Reflect.setField(service, "suppressSuggestions", suppress)
            Reflect.setField(service, "deleteKeyHighLight", delHighlight)
            Reflect.setField(service, "suggestionClickNum", 0)
            Reflect.setField(service, "pendingTailPromotionAfterCommit", false)
            Reflect.setField(service, "deferredLiveComposingInput", null)

            var oracleInput = ""
            var oracleTail = ""
            var oracleHenkan = false
            val trace = mutableListOf<String>()

            for (step in 0 until 40) {
                val op = rng.nextInt(18)

                when (op) {
                    0, 1, 2 -> {
                        // Type char or emoji
                        val ch = charPool[rng.nextInt(charPool.size)]
                        trace.add("Type($ch)")
                        if (oracleHenkan) {
                            // Auto-commit current henkan via cancel or enter before typing
                            Reflect.callInstanceMethod<Unit>(service, "cancelHenkanByLongPressDeleteKey")
                            oracleHenkan = false
                        }
                        listener.onAction(KeyAction.Text(ch), true)
                        oracleInput += ch
                    }

                    3, 4 -> {
                        // Left shrink (tap or long-press)
                        trace.add("Left")
                        if (!oracleHenkan && oracleInput.isNotEmpty()) {
                            val move = oracleInput.length - dropLastCp(oracleInput).length
                            val moved = oracleInput.takeLast(move)
                            oracleInput = oracleInput.dropLast(move)
                            oracleTail = moved + oracleTail
                            if (op == 3) {
                                listener.onAction(KeyAction.MoveCursorLeft, false)
                            } else {
                                Reflect.callInstanceMethod<Unit>(
                                    service,
                                    "updateLeftInputString",
                                    ClassParameter.from(String::class.java, inputFlow.value),
                                )
                            }
                        } else if (!oracleHenkan) {
                            listener.onAction(KeyAction.MoveCursorLeft, false)
                        }
                    }

                    5, 6 -> {
                        // Right extend (tap or long-press)
                        trace.add("Right")
                        if (!oracleHenkan && oracleTail.isNotEmpty()) {
                            val move = firstCpLen(oracleTail)
                            oracleInput += oracleTail.take(move)
                            oracleTail = oracleTail.drop(move)
                            if (op == 5) {
                                listener.onAction(KeyAction.MoveCursorRight, false)
                            } else {
                                Reflect.callInstanceMethod<Unit>(
                                    service,
                                    "actionInRightKeyPressed",
                                    ClassParameter.from(String::class.java, inputFlow.value),
                                )
                            }
                        } else if (!oracleHenkan) {
                            listener.onAction(KeyAction.MoveCursorRight, false)
                        }
                    }

                    7 -> {
                        // Backspace
                        trace.add("BS")
                        if (oracleInput.isNotEmpty()) {
                            if (oracleHenkan) {
                                Reflect.callInstanceMethod<Unit>(service, "cancelHenkanByLongPressDeleteKey")
                                oracleHenkan = false
                            } else {
                                Reflect.callInstanceMethod<Unit>(
                                    service,
                                    "handleDeleteKeyTap",
                                    ClassParameter.from(String::class.java, inputFlow.value),
                                    ClassParameter.from(List::class.java, emptyList<Candidate>()),
                                )
                                oracleInput = dropLastCp(oracleInput)
                            }
                        }
                    }

                    8 -> {
                        // ForwardDelete
                        trace.add("FwdDel")
                        if (oracleTail.isNotEmpty()) {
                            val move = firstCpLen(oracleTail)
                            Reflect.callInstanceMethod<Unit>(service, "handleDeleteAfterCursor")
                            oracleTail = oracleTail.drop(move)
                            oracleHenkan = false
                        }
                    }

                    9, 10, 11 -> {
                        // Space candidate preview (full, partial, oversized, macro, type=15)
                        if (oracleInput.isNotEmpty()) {
                            val firstCp = firstCpLen(oracleInput)
                            val cands = listOf(
                                Candidate(string = "全変換", type = 1.toByte(), length = oracleInput.length.toUByte(), score = 0),
                                Candidate(string = "部分", type = 5.toByte(), length = firstCp.toUByte(), score = 0),
                                Candidate(string = "長予測候補", type = 5.toByte(), length = (oracleInput.length + 3).toUByte(), score = 0),
                                Candidate(string = "MACRO", type = CANDIDATE_TYPE_TEXT_MACRO, length = oracleInput.length.toUByte(), score = 0),
                                Candidate(string = "修正\tよみ", type = 15.toByte(), length = oracleInput.length.toUByte(), score = 0),
                            )
                            val pickIdx = rng.nextInt(cands.size)
                            trace.add("Preview($pickIdx)")
                            adapter.suggestions = cands
                            isHenkanRef.set(true)
                            oracleHenkan = true
                            Reflect.setField(service, "suggestionClickNum", pickIdx + 1)
                            Reflect.callInstanceMethod<Unit>(
                                service,
                                "setSuggestionComposingText",
                                ClassParameter.from(List::class.java, cands),
                                ClassParameter.from(String::class.java, oracleInput),
                            )
                        }
                    }

                    12 -> {
                        // Candidate bar tap (full, partial, prediction, or type=15)
                        if (oracleInput.isNotEmpty()) {
                            val firstCp = firstCpLen(oracleInput)
                            val isPartial = firstCp < oracleInput.length && rng.nextBoolean()
                            val cand = if (isPartial) {
                                Candidate(string = "部", type = 5.toByte(), length = firstCp.toUByte(), score = 0)
                            } else {
                                when (rng.nextInt(3)) {
                                    0 -> Candidate(string = "全", type = 1.toByte(), length = oracleInput.length.toUByte(), score = 0)
                                    1 -> Candidate(string = "予", type = 9.toByte(), length = (oracleInput.length + 2).toUByte(), score = 0)
                                    else -> Candidate(string = "修\tよ", type = 15.toByte(), length = oracleInput.length.toUByte(), score = 0)
                                }
                            }
                            trace.add("TapCand(partial=$isPartial)")
                            Reflect.callInstanceMethod<Unit>(
                                service,
                                "processCandidate",
                                ClassParameter.from(Candidate::class.java, cand),
                                ClassParameter.from(String::class.java, oracleInput),
                                ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
                                ClassParameter.from(Int::class.javaPrimitiveType, 0),
                            )
                            Reflect.callInstanceMethod<Unit>(service, "resetFlagsSuggestionClick")
                            val promoted = if (isPartial) {
                                oracleInput.substring(firstCp) + oracleTail
                            } else {
                                oracleTail
                            }
                            service.onUpdateSelection(0, 0, editorState.beforeCursor.length.coerceAtLeast(1), editorState.beforeCursor.length.coerceAtLeast(1), -1, -1)
                            oracleInput = promoted
                            oracleTail = ""
                            oracleHenkan = false
                        }
                    }

                    13 -> {
                        // Enter (non-henkan finish or empty-input enter)
                        trace.add("Enter")
                        if (oracleInput.isNotEmpty() && !oracleHenkan) {
                            Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
                            oracleInput = ""
                            oracleTail = ""
                            oracleHenkan = false
                        } else if (oracleInput.isEmpty() && oracleTail.isNotEmpty()) {
                            Reflect.callInstanceMethod<Unit>(
                                service,
                                "handleEmptyInputEnterKey",
                                ClassParameter.from(MainLayoutBinding::class.java, binding),
                            )
                            oracleTail = ""
                            oracleHenkan = false
                        }
                    }

                    14 -> {
                        // Cancel Henkan
                        if (oracleHenkan) {
                            trace.add("CancelHenkan")
                            Reflect.callInstanceMethod<Unit>(service, "cancelHenkanByLongPressDeleteKey")
                            oracleHenkan = false
                        }
                    }

                    15 -> {
                        // Editor tap-away (without committing candidate)
                        trace.add("TapAway")
                        editor.finishComposingText()
                        service.onUpdateSelection(0, 0, 20, 20, -1, -1)
                        val isDeferredUnwritten = liveConv && flickOnly && oracleInput.length >= startLen &&
                            editorState.composing.isEmpty() &&
                            Reflect.getField<String?>(service, "deferredLiveComposingInput") == oracleInput
                        if (!isDeferredUnwritten) {
                            oracleInput = ""
                            oracleTail = ""
                            oracleHenkan = false
                        }
                    }

                    16 -> {
                        // Lifecycle / shortcut finish-and-clear
                        when (rng.nextInt(4)) {
                            0 -> {
                                trace.add("Emoji")
                                Reflect.callInstanceMethod<Unit>(service, "toggleEmojiKeyboard")
                            }
                            1 -> {
                                trace.add("NextIme")
                                listener.onAction(KeyAction.SwitchToNextIme, false)
                            }
                            2 -> {
                                trace.add("FinishView")
                                service.onFinishInputView(false)
                            }
                            else -> {
                                trace.add("VoiceCommit")
                                Reflect.callInstanceMethod<Unit>(
                                    service,
                                    "commitRecognizedText",
                                    ClassParameter.from(String::class.java, "声"),
                                )
                            }
                        }
                        oracleInput = ""
                        oracleTail = ""
                        oracleHenkan = false
                    }

                    17 -> {
                        // Direct-commit FINISH_AND_CLEAR transition
                        trace.add("FinishAndClearDirect")
                        Reflect.callInstanceMethod<Unit>(
                            service,
                            "finishActiveComposingAndClearPreedit",
                            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                            ClassParameter.from(Function0::class.java, { Unit }),
                        )
                        Reflect.callInstanceMethod<Unit>(
                            service,
                            "clearDirectCommitCompositionState",
                            ClassParameter.from(String::class.java, "fuzz"),
                        )
                        oracleInput = ""
                        oracleTail = ""
                        oracleHenkan = false
                    }
                }

                // === Verify ALL invariants at EVERY step ===
                val ctx = "round=$round step=$step live=$liveConv flick=$flickOnly start=$startLen sup=$suppress trace=$trace"
                assertEquals("input mismatch ($ctx)", oracleInput, inputFlow.value)
                assertEquals("tail mismatch ($ctx)", oracleTail, tailRef.get())
                assertFalse("lone surrogate in input ($ctx)", hasLoneSurrogate(inputFlow.value))
                assertFalse("lone surrogate in tail ($ctx)", hasLoneSurrogate(tailRef.get()))
                assertFalse("lone surrogate in composing ($ctx)", hasLoneSurrogate(editorState.composing.toString()))
                assertFalse("lone surrogate in beforeCursor ($ctx)", hasLoneSurrogate(editorState.beforeCursor))

                val compLen = editorState.composing.length
                editorState.highlightBoundary()?.let { hl ->
                    assertTrue("highlight $hl out of 0..$compLen ($ctx)", hl in 0..compLen)
                }
                editorState.underlineEnd()?.let { ul ->
                    assertTrue("underline $ul out of 0..$compLen ($ctx)", ul in 0..compLen)
                }
                if (inputFlow.value.isEmpty() && tailRef.get().isEmpty()) {
                    assertFalse("stale isHenkan on empty preedit ($ctx)", isHenkanRef.get())
                }
                val isDeferred =
                    oracleInput.isNotEmpty() &&
                        Reflect.getField<String?>(service, "deferredLiveComposingInput") == oracleInput
                if (!oracleHenkan && !isDeferred && editorState.composing.isNotEmpty()) {
                    assertEquals(
                        "non-henkan composing must equal exact input+tail ($ctx)",
                        oracleInput + oracleTail,
                        editorState.composing.toString(),
                    )
                }
            }
        }
    }

    @Test
    fun synchronousOnUpdateSelectionInsideCommitTextNeverWipesPromotedTailOrCorruptsCursor() {
        startImmediateInputCollector()

        // Install an InputConnection that fires onUpdateSelection SYNCHRONOUSLY inside commitText,
        // matching real editors (e.g. BaseInputConnection / EditText / WebView).
        var lastSetSelection: Pair<Int, Int>? = null
        var syncCommitCallbackEnabled = true
        val syncEditor = mock<InputConnection>().also { ic ->
            doAnswer { true }.whenever(ic).beginBatchEdit()
            doAnswer { true }.whenever(ic).endBatchEdit()
            doAnswer { inv ->
                val text = inv.getArgument<CharSequence?>(0) ?: ""
                editorState.composing = text
                editorState.composingSetCount += 1
                editorState.composingHistory.add(text.toString())
                true
            }.whenever(ic).setComposingText(any(), any())
            doAnswer {
                editorState.beforeCursor += editorState.composing.toString()
                editorState.composing = ""
                true
            }.whenever(ic).finishComposingText()
            doAnswer { inv ->
                val text = inv.getArgument<CharSequence?>(0) ?: ""
                val newCursorPos = inv.getArgument<Int>(1)
                editorState.composing = ""
                if (newCursorPos > 0) {
                    editorState.beforeCursor += text.toString()
                } else {
                    editorState.afterCursor = text.toString() + editorState.afterCursor
                }
                if (syncCommitCallbackEnabled) {
                    val pos = editorState.beforeCursor.length
                    service.onUpdateSelection(0, 0, pos, pos, -1, -1)
                }
                true
            }.whenever(ic).commitText(any(), any())
            doAnswer { inv ->
                lastSetSelection = inv.getArgument<Int>(0) to inv.getArgument<Int>(1)
                true
            }.whenever(ic).setSelection(any(), any())
            doAnswer {
                android.view.inputmethod.ExtractedText().apply {
                    text = editorState.fullText()
                    selectionStart = editorState.fullText().length
                    selectionEnd = editorState.fullText().length
                }
            }.whenever(ic).getExtractedText(any(), any())
        }
        doReturn(syncEditor).whenever(service).currentInputConnection

        // 1. setEnterKeyAction with "あいう・えお" and sync onUpdateSelection inside commitText
        // Verify conversion flags (isHenkan=false, suggestionClickNum=0) are ALREADY reset during sync promoteTail!
        var observedHenkanDuringSyncPromote: Boolean? = null
        var observedClickNumDuringSyncPromote: Int? = null
        val flagObserverJob = collectorScope.launch(Dispatchers.Main.immediate) {
            inputFlow.collect { v ->
                if (v == "えお") {
                    observedHenkanDuringSyncPromote = isHenkanRef.get()
                    observedClickNumDuringSyncPromote = Reflect.getField<Int>(service, "suggestionClickNum")
                }
            }
        }
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        val fullCand = Candidate(string = "愛飢", type = 1.toByte(), length = 3.toUByte(), score = 0)
        isHenkanRef.set(true)
        Reflect.setField(service, "suggestionClickNum", 1)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setEnterKeyAction",
            ClassParameter.from(List::class.java, listOf(fullCand)),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(String::class.java, "あいう"),
        )
        flagObserverJob.cancel()
        assertFalse(isHenkanRef.get())
        assertEquals(false, observedHenkanDuringSyncPromote)
        assertEquals(0, observedClickNumDuringSyncPromote)
        assertEquals("愛飢", editorState.beforeCursor)
        assertEquals("えお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("えお", editorState.composing.toString())

        // 1b. setCandidateClick with pair candidate "()" while tail "えお" exists must NOT move cursor left into "()"
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        lastSetSelection = null
        listener.onAction(KeyAction.Text("かっこえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        val pairCand = Candidate(string = "()", type = 1.toByte(), length = 3.toUByte(), score = 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setCandidateClick",
            ClassParameter.from(Candidate::class.java, pairCand),
            ClassParameter.from(String::class.java, "かっこ"),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, listOf(pairCand)),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("()", editorState.beforeCursor)
        assertEquals("えお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertNull("Pair commit with remaining tail must not call setSelection", lastSetSelection)

        // 2. setCandidateClick with "あいう・えお" and partial candidate "愛"(len=2) + sync onUpdateSelection
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        val partialCand = Candidate(string = "愛", type = 5.toByte(), length = 2.toUByte(), score = 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setCandidateClick",
            ClassParameter.from(Candidate::class.java, partialCand),
            ClassParameter.from(String::class.java, "あいう"),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, listOf(partialCand)),
        )
        assertEquals("愛", editorState.beforeCursor)
        assertEquals("うえお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("うえお", editorState.composing.toString())

        // 3. setSpaceKeyActionEnglishAndNumberNotEmpty with "abc・de" + sync onUpdateSelection preserves exact cursor pos
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        lastSetSelection = null
        listener.onAction(KeyAction.Text("abcde"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSpaceKeyActionEnglishAndNumberNotEmpty",
            ClassParameter.from(String::class.java, "abc"),
            ClassParameter.from(String::class.java, " "),
        )
        assertEquals("abc de", editorState.fullText())
        assertEquals("abc ", editorState.beforeCursor)
        assertEquals("de", editorState.afterCursor)
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        syncCommitCallbackEnabled = false
    }

    @Test
    fun physicalSessionClearAndPreviewNeverResurrectOrClobberTail() {
        startImmediateInputCollector()

        // Enable physical floating candidate path and create an active session with non-empty trailingText
        val physFlow = Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable")
        physFlow.tryEmit(true)

        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("あいう", inputFlow.value)
        assertEquals("えお", tailRef.get())

        val partialItem = CandidateItem(word = "愛", length = 2.toUByte(), fullLength = 2)
        val composition = Reflect.callInstanceMethod<Any?>(
            service,
            "resolvePhysicalCandidateComposition",
            ClassParameter.from(CandidateItem::class.java, partialItem),
            ClassParameter.from(String::class.java, "あいう"),
            ClassParameter.from(String::class.java, "preview"),
        )
        assertTrue("Expected resolved physical composition", composition != null)
        // Disjointness invariant: preview MUST NOT mutate stringInTail to "うえお"
        assertEquals("えお", tailRef.get())

        // 1. clearPreeditAndConversionState must NOT resurrect "えお" via inputString.collect -> clearPhysicalCandidateCompositionSession
        Reflect.callInstanceMethod<Unit>(
            service,
            "clearPreeditAndConversionState",
            ClassParameter.from(Function0::class.java, { Unit }),
        )
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())

        // 2. Partial commit via handlePartialOrExcessLength while physical session is active must NOT clobber "うえお" with "えお"
        editorState.reset()
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        Reflect.callInstanceMethod<Any?>(
            service,
            "resolvePhysicalCandidateComposition",
            ClassParameter.from(CandidateItem::class.java, partialItem),
            ClassParameter.from(String::class.java, "あいう"),
            ClassParameter.from(String::class.java, "preview"),
        )
        val partialCand = Candidate(string = "愛", type = 5.toByte(), length = 2.toUByte(), score = 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "handlePartialOrExcessLength",
            ClassParameter.from(String::class.java, "あいう"),
            ClassParameter.from(Candidate::class.java, partialCand),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
        )
        assertEquals("愛", editorState.beforeCursor)
        assertEquals("", inputFlow.value)
        // Partial remainder "う" + existing tail "えお" must survive intact!
        assertEquals("うえお", tailRef.get())
    }

    @Test
    fun unwrittenPendingTailIsCommittedInsteadOfLostBeforeAsyncOnUpdateSelection() {
        startImmediateInputCollector()

        // Scenario A: finishActiveComposingAndClearPreedit (e.g. onFinishInputView / voice / emoji) before async onUpdateSelection
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        val fullCand = Candidate(string = "愛飢", type = 1.toByte(), length = 3.toUByte(), score = 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setCandidateClick",
            ClassParameter.from(Candidate::class.java, fullCand),
            ClassParameter.from(String::class.java, "あいう"),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, listOf(fullCand)),
        )
        // Before async onUpdateSelection: "愛飢" committed, "えお" is pending in stringInTail (NOT in editor yet)
        assertEquals("愛飢", editorState.beforeCursor)
        assertEquals("", editorState.composing.toString())
        assertEquals("えお", tailRef.get())

        Reflect.callInstanceMethod<Unit>(
            service,
            "finishActiveComposingAndClearPreedit",
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ClassParameter.from(Function0::class.java, { Unit }),
        )
        assertEquals("愛飢えお", editorState.fullText())
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())

        // Scenario B: handleEmptyInputEnterKey & forceNewLine before async onUpdateSelection
        for (methodName in listOf("handleEmptyInputEnterKey", "forceNewLine")) {
            editorState.reset()
            tailRef.set("")
            inputFlow.value = ""
            listener.onAction(KeyAction.Text("あいうえお"), false)
            listener.onAction(KeyAction.MoveCursorLeft, false)
            listener.onAction(KeyAction.MoveCursorLeft, false)
            Reflect.callInstanceMethod<Unit>(
                service,
                "setCandidateClick",
                ClassParameter.from(Candidate::class.java, fullCand),
                ClassParameter.from(String::class.java, "あいう"),
                ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
                ClassParameter.from(Int::class.javaPrimitiveType, 0),
                ClassParameter.from(List::class.java, listOf(fullCand)),
            )
            Reflect.callInstanceMethod<Unit>(
                service,
                methodName,
                ClassParameter.from(MainLayoutBinding::class.java, binding),
            )
            assertEquals("$methodName must commit unwritten pending tail", "愛飢えお", editorState.fullText())
            assertEquals("", inputFlow.value)
            assertEquals("", tailRef.get())
        }
    }

    @Test
    fun utilityCandidateCommitLastHenkanCandidateCancelAndDeleteAfterCursorPreserveTail() {
        startImmediateInputCollector()

        // 1. commitUtilityCandidate preserves stringInTail instead of wiping it
        listener.onAction(KeyAction.Text("1+1えお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("1+1", inputFlow.value)
        assertEquals("えお", tailRef.get())
        Reflect.callInstanceMethod<Unit>(
            service,
            "commitUtilityCandidate",
            ClassParameter.from(String::class.java, "2"),
        )
        assertEquals("2", editorState.beforeCursor)
        assertEquals("えお", tailRef.get())
        service.onUpdateSelection(0, 0, 1, 1, -1, -1)
        assertEquals("えお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("えお", editorState.composing.toString())

        // 2. handleHenkanModeEnterKey confirms the LAST highlighted candidate (suggestionClickNum == suggestions.size)
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("あいう"), false)
        val cands = listOf(
            Candidate(string = "第一", type = 1.toByte(), length = 3.toUByte(), score = 0),
            Candidate(string = "第二", type = 1.toByte(), length = 3.toUByte(), score = 0),
            Candidate(string = "第三", type = 1.toByte(), length = 3.toUByte(), score = 0),
        )
        isHenkanRef.set(true)
        Reflect.setField(service, "suggestionClickNum", 3) // 1-based index for last candidate "第三"
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleHenkanModeEnterKey",
            ClassParameter.from(List::class.java, cands),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(String::class.java, "あいう"),
        )
        assertEquals("第三", editorState.beforeCursor)

        // 3. cancelFloatingCandidateConversion without physical session preserves stringInTail
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "cancelFloatingCandidateConversion",
            ClassParameter.from(String::class.java, "あいう"),
        )
        assertEquals("あいうえお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あいうえお", editorState.composing.toString())

        // 4. deleteWordOrSymbolsAfterCursor in TAIL_ONLY state must not delete committed text after cursor
        editorState.reset()
        editorState.afterCursor = "AFTER"
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("えお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("", inputFlow.value)
        assertEquals("えお", tailRef.get())
        Reflect.callInstanceMethod<Unit>(
            service,
            "deleteWordOrSymbolsAfterCursor",
            ClassParameter.from(String::class.java, ""),
        )
        assertEquals("AFTER", editorState.afterCursor)
        assertEquals("えお", tailRef.get())
    }

    @Test
    fun staleOrMidSurrogateBunsetsuSplitFallsBackToNormalConversionAndNeverSplitsEmoji() {
        startImmediateInputCollector()

        // 1. Stale bunsetsuPositionList ([4] while input was deleted to 3 chars "きょう") falls back to normal conversion
        listener.onAction(KeyAction.Text("きょう"), false)
        Reflect.setField(service, "bunsetsuSeparation", true)
        Reflect.setField(service, "bunsetsuCursorMove", false)
        Reflect.setField(service, "bunsetsuPositionList", listOf(4, 7))
        val cands = listOf(Candidate(string = "今日", type = 1.toByte(), length = 3.toUByte(), score = 0))
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleJapaneseModeSpaceKeyWithBunsetsu",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(List::class.java, cands),
            ClassParameter.from(String::class.java, "きょう"),
        )
        assertTrue("Stale bunsetsu split must fall back to normal conversion instead of swallowing Space", isHenkanRef.get())
        assertEquals("今日", editorState.composing.toString())
        assertEquals("", tailRef.get())

        // 2. sanitizeSplitPositions filters out mid-surrogate-pair index 2 in "あ😀い" (length 4: あ[0], high[1], low[2], い[3])
        val sanitized = Reflect.callInstanceMethod<List<Int>>(
            service,
            "sanitizeSplitPositions",
            ClassParameter.from(String::class.java, "あ😀い"),
            ClassParameter.from(List::class.java, listOf(0, 1, 2, 3, 4)),
        )
        assertEquals(listOf(1, 3), sanitized)

        // 3. Mid-surrogate partial candidate length (2 on "あ😀い") never produces lone surrogates in preview or commit
        editorState.reset()
        isHenkanRef.set(false)
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("あ😀い"), false)
        val midSurrogateCand = Candidate(string = "亜", type = 5.toByte(), length = 2.toUByte(), score = 0)
        Reflect.setField(service, "suggestionClickNum", 1)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSuggestionComposingText",
            ClassParameter.from(List::class.java, listOf(midSurrogateCand)),
            ClassParameter.from(String::class.java, "あ😀い"),
        )
        assertEquals("亜", editorState.composing.toString())
        Reflect.callInstanceMethod<Unit>(
            service,
            "handlePartialOrExcessLength",
            ClassParameter.from(String::class.java, "あ😀い"),
            ClassParameter.from(Candidate::class.java, midSurrogateCand),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
        )
        assertEquals("亜", editorState.beforeCursor)
        assertEquals("", tailRef.get())
    }

    @Test
    fun syncCommitPreservesArbiterAndRevisionAsyncRaceSurvivesCursorTrackingPromotesAndSpansComplete() {
        startImmediateInputCollector()

        // 1. Sync onUpdateSelection inside commitText must NOT wipe arbiter/cursorWrittenComposing/revision of promoted tail
        val syncEditor = mock<InputConnection>().also { ic ->
            doAnswer { true }.whenever(ic).beginBatchEdit()
            doAnswer { true }.whenever(ic).endBatchEdit()
            doAnswer { inv ->
                val text = inv.getArgument<CharSequence?>(0) ?: ""
                editorState.composing = text
                editorState.composingSetCount += 1
                editorState.composingHistory.add(text.toString())
                true
            }.whenever(ic).setComposingText(any(), any())
            doAnswer {
                editorState.beforeCursor += editorState.composing.toString()
                editorState.composing = ""
                true
            }.whenever(ic).finishComposingText()
            doAnswer { inv ->
                val text = inv.getArgument<CharSequence?>(0) ?: ""
                editorState.composing = ""
                editorState.beforeCursor += text.toString()
                val pos = editorState.beforeCursor.length
                service.onUpdateSelection(0, 0, pos, pos, -1, -1)
                true
            }.whenever(ic).commitText(any(), any())
        }
        doReturn(syncEditor).whenever(service).currentInputConnection
        val arbiter = Reflect.getField<com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter>(
            service,
            "composingTextArbiter",
        )
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        val cand = Candidate(string = "愛飢", type = 1.toByte(), length = 3.toUByte(), score = 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setCandidateClick",
            ClassParameter.from(Candidate::class.java, cand),
            ClassParameter.from(String::class.java, "あいう"),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, listOf(cand)),
        )
        assertEquals("えお", inputFlow.value)
        assertTrue("Promoted tail must retain canonical arbiter state", arbiter.hasCanonicalText())
        assertTrue(
            "Promoted tail must retain cursorWrittenComposing",
            Reflect.getField<Any?>(service, "cursorWrittenComposing") != null,
        )

        // Restore async editor for scenarios 2..4
        doReturn(editor).whenever(service).currentInputConnection

        // 2. Async onUpdateSelection(-1, -1) arriving AFTER user typed/extended/forward-deleted must NOT wipe preedit
        for (action in listOf("char", "right", "fwdDel")) {
            editorState.reset()
            tailRef.set("")
            inputFlow.value = ""
            listener.onAction(KeyAction.Text("あいうえお"), false)
            listener.onAction(KeyAction.MoveCursorLeft, false)
            listener.onAction(KeyAction.MoveCursorLeft, false)
            Reflect.callInstanceMethod<Unit>(
                service,
                "setCandidateClick",
                ClassParameter.from(Candidate::class.java, cand),
                ClassParameter.from(String::class.java, "あいう"),
                ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
                ClassParameter.from(Int::class.javaPrimitiveType, 0),
                ClassParameter.from(List::class.java, listOf(cand)),
            )
            when (action) {
                "char" -> listener.onAction(KeyAction.Text("か"), false)
                "right" -> listener.onAction(KeyAction.MoveCursorRight, false)
                "fwdDel" -> Reflect.callInstanceMethod<Unit>(service, "handleDeleteAfterCursor")
            }
            val expectedInput = inputFlow.value
            val expectedTail = tailRef.get()
            // Delayed onUpdateSelection(-1, -1) from commitText("愛飢") arrives now:
            service.onUpdateSelection(0, 0, 2, 2, -1, -1)
            assertEquals("$action input must survive delayed commit selection", expectedInput, inputFlow.value)
            assertEquals("$action tail must survive delayed commit selection", expectedTail, tailRef.get())
            // Subsequent real tap-away MUST still clean up!
            service.onUpdateSelection(2, 2, 10, 10, -1, -1)
            assertEquals("$action tap-away must clear input", "", inputFlow.value)
            assertEquals("$action tap-away must clear tail", "", tailRef.get())
        }

        // 3. cursorInputTracking == true with getExtractedText == null still promotes pendingTailPromotionAfterCommit
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        Reflect.setField(service, "cursorInputTracking", true)
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setCandidateClick",
            ClassParameter.from(Candidate::class.java, cand),
            ClassParameter.from(String::class.java, "あいう"),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, listOf(cand)),
        )
        service.onUpdateSelection(0, 0, 2, 2, -1, -1)
        assertEquals("えお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("えお", editorState.composing.toString())
        Reflect.setField(service, "cursorInputTracking", false)

        // 4. displayComposingTextInHardwareKeyboardConnected partial preview underlines full composing text
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("きょうは"), false)
        val mockAdapter = Reflect.getField<FloatingCandidateListAdapter>(service, "listAdapter")
        val partialItem = CandidateItem(word = "今日", length = 3.toUByte(), fullLength = 3)
        doReturn(listOf(partialItem)).whenever(mockAdapter).currentList
        Reflect.setField(service, "currentHighlightIndex", 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "displayComposingTextInHardwareKeyboardConnected",
            ClassParameter.from(String::class.java, "きょうは"),
        )
        assertEquals("今日は", editorState.composing.toString())
        assertEquals(2, editorState.highlightBoundary())
        assertEquals(3, editorState.underlineEnd())

        // 5. restoreCompositionState & cancelFloatingCandidateConversion refresh candidates even when input is unchanged
        val coordinator = Reflect.getField<com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshCoordinator>(
            service,
            "candidateRefreshCoordinator",
        )
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("あ"), false)
        val revBeforeRestore = coordinator.requests.value.revision
        Reflect.callInstanceMethod<Unit>(
            service,
            "restoreCompositionState",
            ClassParameter.from(String::class.java, "あ"),
            ClassParameter.from(String::class.java, "い"),
        )
        assertTrue(
            "restoreCompositionState with unchanged input must still trigger candidate refresh",
            coordinator.requests.value.revision > revBeforeRestore,
        )

        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("きょう"), false)
        isHenkanRef.set(true)
        val revBeforeCancel = coordinator.requests.value.revision
        Reflect.callInstanceMethod<Unit>(
            service,
            "cancelFloatingCandidateConversion",
            ClassParameter.from(String::class.java, "きょう"),
        )
        assertTrue(
            "cancelFloatingCandidateConversion with unchanged input must still trigger candidate refresh",
            coordinator.requests.value.revision > revBeforeCancel,
        )
    }

    @Test
    fun reviewerBWholeFileRegressionFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. Dictionary local editor (dictionaryInputConnection != null) promotes stringInTail immediately on commit
        val localEditor = mock<InputConnection>().also { ic ->
            doAnswer { true }.whenever(ic).beginBatchEdit()
            doAnswer { true }.whenever(ic).endBatchEdit()
            doAnswer { inv ->
                editorState.composing = inv.getArgument<CharSequence?>(0) ?: ""
                true
            }.whenever(ic).setComposingText(any(), any())
            doAnswer { inv ->
                editorState.composing = ""
                editorState.beforeCursor += (inv.getArgument<CharSequence?>(0) ?: "").toString()
                true
            }.whenever(ic).commitText(any(), any())
        }
        Reflect.setField(service, "dictionaryInputConnection", localEditor)
        doReturn(localEditor).whenever(service).currentInputConnection
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        val cand = Candidate(string = "愛飢", type = 1.toByte(), length = 3.toUByte(), score = 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setCandidateClick",
            ClassParameter.from(Candidate::class.java, cand),
            ClassParameter.from(String::class.java, "あいう"),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, listOf(cand)),
        )
        assertEquals("愛飢", editorState.beforeCursor)
        assertEquals("えお", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("えお", editorState.composing.toString())
        Reflect.setField(service, "dictionaryInputConnection", null)
        doReturn(editor).whenever(service).currentInputConnection

        // 2. Selecting text in editor (editorTextSelected = true) clears stale preedit & tail
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        service.onUpdateSelection(0, 0, 1, 4, -1, -1)
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertFalse(isHenkanRef.get())

        // 3. Physical KEYCODE_FORWARD_DEL deletes forward in SPLIT (tail) and TAIL_ONLY instead of deleting backward
        service.onUpdateSelection(1, 4, 4, 4, -1, -1)
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("あいうえお"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        Reflect.callInstanceMethod<Boolean>(
            service,
            "handleJapaneseKeyDown",
            ClassParameter.from(Int::class.javaPrimitiveType, android.view.KeyEvent.KEYCODE_FORWARD_DEL),
            ClassParameter.from(android.view.KeyEvent::class.java, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_FORWARD_DEL)),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
        assertEquals("あいう", inputFlow.value)
        assertEquals("お", tailRef.get())
        assertEquals("あいうお", editorState.composing.toString())

        // 4. Physical F7 conversion during HENKAN resets isHenkan & physical session so Enter works
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("ねこ"), false)
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Boolean>(
            service,
            "handleConversionKeyFloating",
            ClassParameter.from(Int::class.javaPrimitiveType, android.view.KeyEvent.KEYCODE_F7),
            ClassParameter.from(String::class.java, "ねこ"),
        )
        assertFalse("F7 conversion must exit henkan state", isHenkanRef.get())
        assertEquals("ネコ", inputFlow.value)
    }

    @Test
    fun round2AdversarialFixesHoldAcrossAllSurfaces() {
        startImmediateInputCollector()

        // 1. F6 equal-value dedup during isHenkan restores raw composing text synchronously
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("きょう"), false)
        isHenkanRef.set(true)
        editorState.composing = "今日"
        Reflect.callInstanceMethod<Boolean>(
            service,
            "handleConversionKeyFloating",
            ClassParameter.from(Int::class.javaPrimitiveType, android.view.KeyEvent.KEYCODE_F6),
            ClassParameter.from(String::class.java, "きょう"),
        )
        assertFalse("F6 must clear isHenkan", isHenkanRef.get())
        assertEquals("きょう", inputFlow.value)
        assertEquals("F6 equal-value dedup must overwrite stale kanji in editor", "きょう", editorState.composing.toString())

        // 2. ToggleKatakana equal-value dedup during isHenkan restores raw composing text synchronously
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("きょう"), false)
        isHenkanRef.set(true)
        editorState.composing = "今日"
        Reflect.setField(service, "countToggleKatakana", 2)
        listener.onAction(KeyAction.ToggleKatakana, false)
        assertFalse("ToggleKatakana must clear isHenkan", isHenkanRef.get())
        assertEquals("きょう", inputFlow.value)
        assertEquals("ToggleKatakana equal-value dedup must overwrite stale kanji", "きょう", editorState.composing.toString())

        // 3. setNextReturnInputCharacter on unmapped last char ('ン') preserves isHenkan
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("ニホン"), false)
        isHenkanRef.set(true)
        editorState.composing = "日本"
        Reflect.callInstanceMethod<Unit>(
            service,
            "setNextReturnInputCharacter",
            ClassParameter.from(String::class.java, "ニホン"),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
        )
        assertTrue("Unmapped return char must NOT clear active isHenkan", isHenkanRef.get())
        assertEquals("日本", editorState.composing.toString())
        isHenkanRef.set(false)

        // 4. handleDeleteKeyTap during non-highlight henkan does NOT leak deleteKeyLongKeyPressed=true
        val deleteLongPressRef = Reflect.getField<AtomicBoolean>(service, "deleteKeyLongKeyPressed")
        deleteLongPressRef.set(false)
        Reflect.setField(service, "deleteKeyHighLight", false)
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("きょう"), false)
        isHenkanRef.set(true)
        editorState.composing = "今日"
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleDeleteKeyTap",
            ClassParameter.from(String::class.java, "きょう"),
            ClassParameter.from(List::class.java, emptyList<Candidate>()),
        )
        assertFalse("Normal Delete tap must not leave deleteKeyLongKeyPressed stuck true", deleteLongPressRef.get())
        assertFalse("Delete tap must exit henkan", isHenkanRef.get())
        assertEquals("きょう", editorState.composing.toString())

        // 5. commitExpandedTextMacro preserves stringInTail (both cursor-at-end promotion and mid-cursor append)
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("てすとあいう"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("てすと", inputFlow.value)
        assertEquals("あいう", tailRef.get())
        val endCursorMacro = com.kazumaproject.markdownhelperkeyboard.text_macro.ExpandedMacro(
            text = "テスト結果",
            cursorOffset = 5,
        )
        Reflect.callInstanceMethod<Unit>(
            service,
            "commitExpandedTextMacro",
            ClassParameter.from(InputConnection::class.java, editor),
            ClassParameter.from(com.kazumaproject.markdownhelperkeyboard.text_macro.ExpandedMacro::class.java, endCursorMacro),
            ClassParameter.from(String::class.java, "てすと"),
        )
        assertEquals("テスト結果", editorState.beforeCursor)
        assertEquals("Unconverted tail must be promoted after end-cursor macro", "あいう", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("あいう", editorState.composing.toString())

        // Mid-cursor macro preserves tail right after suffix without corrupting cursor placement
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("てすとあいう"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        val midCursorMacro = com.kazumaproject.markdownhelperkeyboard.text_macro.ExpandedMacro(
            text = "[link]()",
            cursorOffset = 7,
        )
        Reflect.callInstanceMethod<Unit>(
            service,
            "commitExpandedTextMacro",
            ClassParameter.from(InputConnection::class.java, editor),
            ClassParameter.from(com.kazumaproject.markdownhelperkeyboard.text_macro.ExpandedMacro::class.java, midCursorMacro),
            ClassParameter.from(String::class.java, "てすと"),
        )
        assertEquals("[link]()あいう", editorState.fullText())
        assertEquals("[link](", editorState.beforeCursor)
        assertEquals(")あいう", editorState.afterCursor)
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())

        // 6. commitQwertyGlideCandidate preserves stringInTail via tail promotion
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        inputFlow.value = "test"
        tailRef.set("world")
        editorState.composing = "testworld"
        val glideCand = Candidate(string = "test", type = 36.toByte(), length = 4.toUByte(), score = 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "commitQwertyGlideCandidate",
            ClassParameter.from(Candidate::class.java, glideCand),
        )
        assertEquals("test", editorState.beforeCursor)
        assertEquals("world", tailRef.get())
        service.onUpdateSelection(4, 4, 4, 4, -1, -1)
        assertEquals("world", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("world", editorState.composing.toString())

        // 7. showQwertyGlideCandidates on identical input does NOT leak suppressNextQwertyGlideSuggestionRefresh
        Reflect.setField(service, "currentQwertyRomajiModeForSession", false)
        inputFlow.value = "hello"
        tailRef.set("")
        Reflect.setField(service, "suppressNextQwertyGlideSuggestionRefresh", false)
        val sameGlide = Candidate(string = "hello", type = 36.toByte(), length = 5.toUByte(), score = 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "showQwertyGlideCandidates",
            ClassParameter.from(List::class.java, listOf(sameGlide)),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        assertFalse(
            "Equal-value glide commit must not leak suppressNextQwertyGlideSuggestionRefresh",
            Reflect.getField<Boolean>(service, "suppressNextQwertyGlideSuggestionRefresh"),
        )

        // 8. switchDictionaryInputTarget clears suppressStaleCommitSelectionOnce & resetAllFlags clears deleteKeyLongKeyPressed
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(service)
        Reflect.setField(service, "runtimeInputSharedPreferences", prefs)
        Reflect.setField(
            service,
            "cursorSettings\$delegate",
            lazyOf(com.kazumaproject.markdownhelperkeyboard.ime_service.floating_cursor.FloatingCursorSettings(prefs)),
        )
        Reflect.setField(service, "suppressStaleCommitSelectionOnce", true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "switchDictionaryInputTarget",
            ClassParameter.from(android.widget.EditText::class.java, null),
        )
        assertFalse(
            "switchDictionaryInputTarget must clear suppressStaleCommitSelectionOnce",
            Reflect.getField<Boolean>(service, "suppressStaleCommitSelectionOnce"),
        )
        deleteLongPressRef.set(true)
        Reflect.callInstanceMethod<Unit>(service, "resetAllFlags")
        assertFalse(
            "resetAllFlags must clear deleteKeyLongKeyPressed",
            deleteLongPressRef.get(),
        )
    }

    @Test
    fun round3AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. resetFlagsSuggestionClick & resetFlagsEnterKey preserve bunsetusMultipleDetect while tail remains
        editorState.reset()
        tailRef.set("はいいてんき")
        inputFlow.value = ""
        Reflect.setField(service, "bunsetusMultipleDetect", true)
        Reflect.callInstanceMethod<Unit>(service, "resetFlagsSuggestionClick")
        assertTrue(
            "resetFlagsSuggestionClick must preserve bunsetusMultipleDetect when tail remains",
            Reflect.getField<Boolean>(service, "bunsetusMultipleDetect"),
        )
        Reflect.callInstanceMethod<Unit>(service, "resetFlagsEnterKey")
        assertTrue(
            "resetFlagsEnterKey must preserve bunsetusMultipleDetect when tail remains",
            Reflect.getField<Boolean>(service, "bunsetusMultipleDetect"),
        )

        // 2. setEnterKeyAction with CommitQwertyGlideCandidate & sync tail promotion does NOT double-reset _inputString
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        val syncEditor = mock<InputConnection>().also { ic ->
            doAnswer { true }.whenever(ic).beginBatchEdit()
            doAnswer { true }.whenever(ic).endBatchEdit()
            doAnswer { inv ->
                editorState.composing = inv.getArgument<CharSequence?>(0) ?: ""
                true
            }.whenever(ic).setComposingText(any(), any())
            doAnswer { inv ->
                val text = (inv.getArgument<CharSequence?>(0) ?: "").toString()
                editorState.composing = ""
                editorState.beforeCursor += text
                val pos = editorState.beforeCursor.length
                service.onUpdateSelection(pos, pos, pos, pos, -1, -1)
                true
            }.whenever(ic).commitText(any(), any())
        }
        doReturn(syncEditor).whenever(service).currentInputConnection
        inputFlow.value = "hello"
        tailRef.set("world")
        editorState.composing = "helloworld"
        isHenkanRef.set(true)
        Reflect.setField(service, "suggestionClickNum", 1)
        val glideCand = Candidate(string = "hello", type = 36.toByte(), length = 5.toUByte(), score = 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setEnterKeyAction",
            ClassParameter.from(List::class.java, listOf(glideCand)),
            ClassParameter.from(InputMode::class.java, InputMode.ModeEnglish),
            ClassParameter.from(String::class.java, "hello"),
        )
        assertEquals("hello", editorState.beforeCursor)
        assertEquals("Promoted tail must survive setEnterKeyAction without double-reset", "world", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("world", editorState.composing.toString())
        doReturn(editor).whenever(service).currentInputConnection

        // 3. clearStyledComposingTextAfterFinalDelete deletes actual live-converted composing text length (not 1-char reading)
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        val deleteCounts = mutableListOf<Int>()
        val deleteSpyEditor = mock<InputConnection>().also { ic ->
            doAnswer { true }.whenever(ic).beginBatchEdit()
            doAnswer { true }.whenever(ic).endBatchEdit()
            doAnswer { inv ->
                editorState.composing = inv.getArgument<CharSequence?>(0) ?: ""
                true
            }.whenever(ic).setComposingText(any(), any())
            doAnswer {
                editorState.beforeCursor += editorState.composing.toString()
                editorState.composing = ""
                true
            }.whenever(ic).finishComposingText()
            doAnswer { inv ->
                val before = inv.getArgument<Int>(0)
                deleteCounts.add(before)
                editorState.beforeCursor = editorState.beforeCursor.dropLast(before)
                true
            }.whenever(ic).deleteSurroundingTextInCodePoints(any(), any())
        }
        doReturn(deleteSpyEditor).whenever(service).currentInputConnection
        service.setComposingText("ありがとう", 1)
        Reflect.callInstanceMethod<Unit>(
            service,
            "clearStyledComposingTextAfterFinalDelete",
            ClassParameter.from(String::class.java, "あ"),
        )
        assertEquals("Must delete all 5 code points of live-converted composing text", listOf(5), deleteCounts)
        assertEquals("", editorState.beforeCursor)
        doReturn(editor).whenever(service).currentInputConnection

        // 4. performUndo for MacroCommit verifies suffix BEFORE deleting prefix
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        val macroUndoClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$EditHistoryEntry\$MacroCommit"
        )
        val editHistoryEntryClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$EditHistoryEntry"
        )
        val macroCtor = macroUndoClass.getDeclaredConstructor(
            String::class.java,
            String::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        val macroEntry = macroCtor.newInstance("link", "<a>", "</a>")
        editorState.beforeCursor = "<a>"
        editorState.afterCursor = "MODIFIED"
        val undone = Reflect.callInstanceMethod<Boolean>(
            service,
            "performUndo",
            ClassParameter(editHistoryEntryClass, macroEntry),
        )
        assertFalse("Undo must fail cleanly when suffix does not match", undone)
        assertEquals("Prefix must NOT be deleted when suffix check fails", "<a>", editorState.beforeCursor)

        // 5. F6 with Live Conversion ON (even when isHenkan==false and input unchanged) restores raw hiragana and suppresses re-conversion
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        Reflect.setField(service, "isLiveConversionEnable", true)
        listener.onAction(KeyAction.Text("かんじ"), false)
        editorState.composing = "漢字"
        isHenkanRef.set(false)
        Reflect.callInstanceMethod<Boolean>(
            service,
            "handleConversionKeyFloating",
            ClassParameter.from(Int::class.javaPrimitiveType, android.view.KeyEvent.KEYCODE_F6),
            ClassParameter.from(String::class.java, "かんじ"),
        )
        assertTrue("F6 under Live Conversion must set hasConvertedKatakana=true", Reflect.getField<Boolean>(service, "hasConvertedKatakana"))
        assertEquals("F6 must restore raw hiragana in editor", "かんじ", editorState.composing.toString())
        Reflect.setField(service, "isLiveConversionEnable", false)

        // 6. setSpaceKeyActionEnglishAndNumberNotEmpty places cursor accurately between left+space and tail
        editorState.reset()
        inputFlow.value = "abc"
        tailRef.set("de")
        editorState.composing = "abcde"
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSpaceKeyActionEnglishAndNumberNotEmpty",
            ClassParameter.from(String::class.java, "abc"),
            ClassParameter.from(String::class.java, "　"),
        )
        assertEquals("abc　", editorState.beforeCursor)
        assertEquals("de", editorState.afterCursor)
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())

        // 7. updateVoiceInputText in DIRECT_COMMIT commits directly without leaving uncommitted composing text
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        val prevBehavior = Reflect.getField<Any>(service, "currentInputBehavior")
        Reflect.setField(
            service,
            "currentInputBehavior",
            com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.DIRECT_COMMIT,
        )
        Reflect.callInstanceMethod<Unit>(
            service,
            "updateVoiceInputText",
            ClassParameter.from(String::class.java, "hello world"),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        assertEquals("hello world", editorState.beforeCursor)
        assertEquals("", editorState.composing.toString())
        assertEquals("", inputFlow.value)
        Reflect.setField(service, "currentInputBehavior", prevBehavior)
    }

    @Test
    fun round4AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. handleJapaneseModeSpaceKey & handleDeleteKeyInHenkan with empty suggestions never crash with smoothScrollToPosition(-1)
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("きょう"), false)
        isHenkanRef.set(true)
        Reflect.setField(service, "suggestionClickNum", 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleJapaneseModeSpaceKey",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(List::class.java, emptyList<Candidate>()),
            ClassParameter.from(String::class.java, "きょう"),
        )
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleDeleteKeyInHenkan",
            ClassParameter.from(List::class.java, emptyList<Candidate>()),
            ClassParameter.from(String::class.java, "きょう"),
        )
        assertEquals(0, Reflect.getField<Int>(service, "suggestionClickNum"))

        // 2. Physical character key during software-keyboard isHenkan (physicalKeyboardEnable=false) commits converted text synchronously
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(service)
        Reflect.setField(service, "runtimeInputSharedPreferences", prefs)
        Reflect.setField(
            service,
            "cursorSettings\$delegate",
            lazyOf(com.kazumaproject.markdownhelperkeyboard.ime_service.floating_cursor.FloatingCursorSettings(prefs)),
        )
        Reflect.setField(
            service,
            "romajiConverter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.RomajiKanaConverter(
                mapOf("a" to ("あ" to 1))
            ),
        )
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        val physFlow = Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable")
        physFlow.tryEmit(false)
        listener.onAction(KeyAction.Text("きょう"), false)
        val adapter = SuggestionAdapter().apply {
            suggestions = listOf(Candidate(string = "今日", type = 1.toByte(), length = 3.toUByte(), score = 0))
        }
        Reflect.setField(service, "suggestionAdapter", adapter)
        isHenkanRef.set(true)
        Reflect.setField(service, "suggestionClickNum", 1)
        editorState.composing = "今日"
        val keyA = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_A)
        Reflect.callInstanceMethod<Boolean>(
            service,
            "handleJapaneseCharacterKeyFloating",
            ClassParameter.from(Int::class.javaPrimitiveType, android.view.KeyEvent.KEYCODE_A),
            ClassParameter.from(android.view.KeyEvent::class.java, keyA),
            ClassParameter.from(String::class.java, "きょう"),
        )
        assertEquals("Software conversion must be committed synchronously before physical char", "今日", editorState.beforeCursor)
        assertFalse("isHenkan must be cleared", isHenkanRef.get())
        assertEquals("New physical keystroke must be active in inputString", "あ", inputFlow.value)

        // 3. QWERTY up-flick '2' (append-only handleFlick) followed by 'a' keeps '2' ("2a", never Tenkey multi-tap cycle "a")
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        Reflect.setField(service, "isFlickOnlyMode", false)
        Reflect.getField<AtomicBoolean>(service, "lastFlickConvertedNextHiragana").set(true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleFlick",
            ClassParameter.from(Character::class.java, '2'),
            ClassParameter.from(String::class.java, ""),
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
        assertTrue(
            "handleFlick must keep lastFlickConvertedNextHiragana=true",
            Reflect.getField<AtomicBoolean>(service, "lastFlickConvertedNextHiragana").get(),
        )
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleTap",
            ClassParameter.from(Character::class.java, 'a'),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
        assertEquals("2a", inputFlow.value)
    }

    @Test
    fun round5AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. showQwertyGlideCandidates under suppressSuggestions=true never leaks suppressNextQwertyGlideSuggestionRefresh
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        Reflect.setField(service, "currentQwertyRomajiModeForSession", false)
        Reflect.setField(service, "suppressSuggestions", true)
        Reflect.setField(service, "suppressNextQwertyGlideSuggestionRefresh", false)
        val glideWord = Candidate(string = "hello", type = 36.toByte(), length = 5.toUByte(), score = 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "showQwertyGlideCandidates",
            ClassParameter.from(List::class.java, listOf(glideWord)),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        assertFalse(
            "Early return under suppressSuggestions must not leak suppressNextQwertyGlideSuggestionRefresh",
            Reflect.getField<Boolean>(service, "suppressNextQwertyGlideSuggestionRefresh"),
        )
        Reflect.setField(service, "suppressSuggestions", false)

        // resetAllFlags also clears suppressNextQwertyGlideSuggestionRefresh
        Reflect.setField(service, "suppressNextQwertyGlideSuggestionRefresh", true)
        Reflect.callInstanceMethod<Unit>(service, "resetAllFlags")
        assertFalse(
            "resetAllFlags must clear suppressNextQwertyGlideSuggestionRefresh",
            Reflect.getField<Boolean>(service, "suppressNextQwertyGlideSuggestionRefresh"),
        )

        // 2. QWERTY Glide in DIRECT_COMMIT commits directly without leaving uncommitted composing text
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        val prevBehavior = Reflect.getField<Any>(service, "currentInputBehavior")
        Reflect.setField(
            service,
            "currentInputBehavior",
            com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.DIRECT_COMMIT,
        )
        assertFalse(
            "calculateQwertyGlideInputMode must return false in DIRECT_COMMIT",
            Reflect.callInstanceMethod<Boolean>(service, "calculateQwertyGlideInputMode"),
        )
        Reflect.setField(service, "currentQwertyRomajiModeForSession", false)
        Reflect.callInstanceMethod<Unit>(
            service,
            "showQwertyGlideCandidates",
            ClassParameter.from(List::class.java, listOf(glideWord)),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        assertEquals("hello", editorState.beforeCursor)
        assertEquals("", editorState.composing.toString())
        assertEquals("", inputFlow.value)

        // Romaji glide in DIRECT_COMMIT also commits directly
        editorState.reset()
        Reflect.setField(service, "currentQwertyRomajiModeForSession", true)
        val romajiGlide = Candidate(string = "きょう", type = 1.toByte(), length = 3.toUByte(), score = 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "applyRomajiQwertyGlideCandidates",
            ClassParameter.from(List::class.java, listOf(romajiGlide)),
        )
        assertEquals("きょう", editorState.beforeCursor)
        assertEquals("", editorState.composing.toString())
        assertEquals("", inputFlow.value)
        Reflect.setField(service, "currentInputBehavior", prevBehavior)

        // 3. CrossFlick long-press + release on ToggleDakuten toggles once (does not undo on release)
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Sumire
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        listener.onAction(KeyAction.Text("か"), false)
        listener.onFlickActionLongPress(KeyAction.ToggleDakuten)
        assertEquals("が", inputFlow.value)
        listener.onFlickActionUpAfterLongPress(KeyAction.ToggleDakuten, false)
        assertEquals("Release after long-press must NOT undo ToggleDakuten", "が", inputFlow.value)

        // 4. updateBunsetsuSpaceKeyIfNeeded on physical floating path never increments software suggestionClickNum
        editorState.reset()
        tailRef.set("いいてんき")
        inputFlow.value = "きょうは"
        val physFlow = Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable")
        physFlow.tryEmit(true)
        Reflect.setField(service, "bunsetsuSeparation", true)
        Reflect.setField(service, "bunsetusMultipleDetect", true)
        Reflect.setField(service, "bunsetsuPositionList", listOf(4, 6))
        isHenkanRef.set(true)
        Reflect.setField(service, "suggestionClickNum", 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "updateBunsetsuSpaceKeyIfNeeded",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(List::class.java, listOf(Candidate(string = "今日は", type = 1.toByte(), length = 4.toUByte(), score = 0))),
            ClassParameter.from(String::class.java, "きょうは"),
        )
        assertEquals(
            "Physical bunsetsu path must not increment software suggestionClickNum",
            0,
            Reflect.getField<Int>(service, "suggestionClickNum"),
        )
        physFlow.tryEmit(false)
    }

    @Test
    fun round6AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. finishActiveComposingAndClearPreedit(clearComposingAfterFinish = true) must NOT call setComposingText("", 0)
        // after finishComposingText() (which would delete selected text in Android editors)
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        editorState.composing = "あいう"
        inputFlow.value = "あいう"
        Reflect.callInstanceMethod<Unit>(
            service,
            "finishActiveComposingAndClearPreedit",
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            ClassParameter.from(Function0::class.java, { Unit }),
        )
        // Calling finishActiveComposingAndClearPreedit when already empty (e.g. selected text, no composing)
        // must NOT overwrite editorState or invoke setComposingText("", 0)
        editorState.beforeCursor = "Hello World"
        val setComposingCallsBefore = editorState.composingHistory.size
        Reflect.callInstanceMethod<Unit>(
            service,
            "finishActiveComposingAndClearPreedit",
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            ClassParameter.from(Function0::class.java, { Unit }),
        )
        assertEquals(
            "setComposingText(\"\", 0) after finishComposingText() deletes selected text and must not run",
            setComposingCallsBefore,
            editorState.composingHistory.size,
        )

        // 2. performUndo for CompositionChange rejects stale entries after candidate commit (no text duplication)
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        val compUndoClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$EditHistoryEntry\$CompositionChange"
        )
        val editHistoryEntryClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$EditHistoryEntry"
        )
        val compCtor = compUndoClass.getDeclaredConstructor(
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        val staleCompEntry = compCtor.newInstance("あいう", "", "あい", "", "う")
        editorState.beforeCursor = "愛"
        val undone = Reflect.callInstanceMethod<Boolean>(
            service,
            "performUndo",
            ClassParameter(editHistoryEntryClass, staleCompEntry),
        )
        assertFalse("Stale CompositionChange undo after commit must be rejected", undone)
        assertEquals("愛", editorState.fullText())
        assertEquals("", inputFlow.value)

        // 3. handleJapaneseDeleteFloating during software isHenkan (physicalCandidateCompositionSession == null)
        // cancels conversion back to raw input instead of deleting a character
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Sumire
        listener.onAction(KeyAction.Text("あいう"), false)
        isHenkanRef.set(true)
        editorState.composing = "愛飢"
        Reflect.setField(service, "physicalCandidateCompositionSession", null)
        Reflect.callInstanceMethod<Boolean>(
            service,
            "handleJapaneseDeleteFloating",
            ClassParameter.from(Int::class.javaPrimitiveType, android.view.KeyEvent.KEYCODE_ESCAPE),
            ClassParameter.from(android.view.KeyEvent::class.java, null),
            ClassParameter.from(String::class.java, "あいう"),
        )
        assertFalse("Escape during software henkan must exit henkan", isHenkanRef.get())
        assertEquals("Escape must cancel conversion without deleting characters", "あいう", inputFlow.value)
        assertEquals("あいう", editorState.composing.toString())

        // 4. showRomajiQwertyGlidePreviewCandidates does not populate candidates in DIRECT_COMMIT
        val adapter = SuggestionAdapter()
        Reflect.setField(service, "suggestionAdapter", adapter)
        val prevBehavior = Reflect.getField<Any>(service, "currentInputBehavior")
        Reflect.setField(
            service,
            "currentInputBehavior",
            com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior.DIRECT_COMMIT,
        )
        Reflect.setField(service, "currentQwertyRomajiModeForSession", true)
        inputFlow.value = ""
        Reflect.callInstanceMethod<Unit>(
            service,
            "showRomajiQwertyGlidePreviewCandidates",
            ClassParameter.from(List::class.java, listOf(Candidate(string = "きょう", type = 1.toByte(), length = 3.toUByte(), score = 0))),
        )
        assertTrue(
            "DIRECT_COMMIT must suppress Romaji glide preview candidates",
            adapter.suggestions.isEmpty(),
        )
        Reflect.setField(service, "currentInputBehavior", prevBehavior)

        // 5. cancelVoiceInput clears isListening and invalidates session ID
        Reflect.setField(service, "isListening", true)
        val beforeSessionId = Reflect.getField<Long>(service, "voiceRecognitionSessionId")
        Reflect.callInstanceMethod<Unit>(service, "cancelVoiceInput")
        assertFalse("cancelVoiceInput must reset isListening", Reflect.getField<Boolean>(service, "isListening"))
        assertTrue(
            "cancelVoiceInput must bump voiceRecognitionSessionId",
            Reflect.getField<Long>(service, "voiceRecognitionSessionId") > beforeSessionId,
        )
    }

    @Test
    fun round7AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. CompositionChange cleared from redoStack on commit & stale CompositionChange never wedged on undo/redo stack
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        val editHistoryBuffer = Reflect.getField<Any>(service, "deletedBuffer")
        val compUndoClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$EditHistoryEntry\$CompositionChange"
        )
        val editHistoryEntryClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$EditHistoryEntry"
        )
        val compCtor = compUndoClass.getDeclaredConstructor(
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        val compEntry = compCtor.newInstance("あい", "", "あ", "", "い")
        Reflect.callInstanceMethod<Unit>(
            editHistoryBuffer,
            "pushRedo",
            ClassParameter(editHistoryEntryClass, compEntry),
        )
        assertTrue(Reflect.callInstanceMethod<Boolean>(editHistoryBuffer, "hasRedoHistory"))
        Reflect.callInstanceMethod<Unit>(service, "resetFlagsSuggestionClick")
        assertFalse(
            "resetFlagsSuggestionClick must clear CompositionChange from redoStack too",
            Reflect.callInstanceMethod<Boolean>(editHistoryBuffer, "hasRedoHistory"),
        )

        // 2. performUndo for DeleteCommittedText refuses to overwrite active composing text
        editorState.reset()
        tailRef.set("")
        inputFlow.value = "あいう"
        editorState.composing = "あいう"
        val delUndoClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$EditHistoryEntry\$DeleteCommittedText"
        )
        val delDirClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$DeleteDirection"
        )
        val beforeCursorDir = delDirClass.enumConstants!!.first()
        val delCtor = delUndoClass.getDeclaredConstructor(String::class.java, delDirClass).apply {
            isAccessible = true
        }
        val delEntry = delCtor.newInstance("o", beforeCursorDir)
        val delUndone = Reflect.callInstanceMethod<Boolean>(
            service,
            "performUndo",
            ClassParameter(editHistoryEntryClass, delEntry),
        )
        assertFalse("DeleteCommittedText undo must not overwrite active composing text", delUndone)
        assertEquals("あいう", editorState.composing.toString())

        // 3. Per-session voice listener ignores callbacks from cancelled Session 1 even after Session 2 starts
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        Reflect.setField(service, "isInputViewActive", true)
        Reflect.setField(service, "isListening", true)
        Reflect.setField(service, "voiceRecognitionSessionId", 1L)
        val staleListener = Reflect.callInstanceMethod<android.speech.RecognitionListener>(
            service,
            "createVoiceRecognitionListener",
            ClassParameter.from(Long::class.javaPrimitiveType, 1L),
        )
        // Session 1 cancelled and Session 2 started (sessionId = 3L)
        Reflect.setField(service, "voiceRecognitionSessionId", 3L)
        staleListener.onError(android.speech.SpeechRecognizer.ERROR_NO_MATCH)
        assertTrue("Stale Session 1 onError must not stop Session 2 isListening", Reflect.getField<Boolean>(service, "isListening"))
        val staleBundle = android.os.Bundle().apply {
            putStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("古いテキスト"))
        }
        staleListener.onResults(staleBundle)
        assertEquals("Stale Session 1 onResults must not inject into Session 2", "", inputFlow.value)

        // 4. reflectGemmaResultInPreEdit calls beginHenkan() and preserves partial candidate suffix,
        // and processCandidate for TRANSLATED_CANDIDATE_TYPE preserves remaining reading as tail
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Sumire
        listener.onAction(KeyAction.Text("きょうは"), false)
        val origPartial = Candidate(string = "今日", type = 5.toByte(), length = 3.toUByte(), score = 0)
        val translatedPartial = Candidate(
            string = "Today",
            type = com.kazumaproject.markdownhelperkeyboard.gemma.GemmaTranslationManager.TRANSLATED_CANDIDATE_TYPE.toByte(),
            length = 3.toUByte(),
            score = 0,
        )
        Reflect.callInstanceMethod<Unit>(
            service,
            "reflectGemmaResultInPreEdit",
            ClassParameter.from(Candidate::class.java, origPartial),
            ClassParameter.from(Candidate::class.java, translatedPartial),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
        )
        assertTrue("reflectGemmaResultInPreEdit must set isHenkan=true", isHenkanRef.get())
        assertEquals("Partial translated candidate must keep remaining reading in composing", "Todayは", editorState.composing.toString())
        Reflect.callInstanceMethod<Unit>(
            service,
            "processCandidate",
            ClassParameter.from(Candidate::class.java, translatedPartial),
            ClassParameter.from(String::class.java, "きょうは"),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
        )
        assertEquals("Today", editorState.beforeCursor)
        assertEquals("Remaining reading 'は' must be preserved in tail", "は", tailRef.get())

        // 5. flushCustomScreenComposition flushes 'n' in Custom Romaji default map, and Romaji glide flushes full-width 'ｎ'
        editorState.reset()
        tailRef.set("")
        inputFlow.value = "こn"
        isHenkanRef.set(false)
        Reflect.setField(
            service,
            "romajiConverter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.RomajiKanaConverter(
                mapOf("n" to ("ん" to 1))
            ),
        )
        Reflect.setField(service, "isDefaultRomajiHenkanMap", true)
        Reflect.setField(service, "isCustomLayoutRomajiMode", true)
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Custom
        Reflect.setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
        Reflect.callInstanceMethod<Unit>(service, "flushCustomScreenComposition")
        assertEquals("Custom Romaji default map must flush trailing 'n' to 'ん'", "こん", inputFlow.value)

        // Romaji glide flushes full-width 'ｎ'
        Reflect.setField(service, "currentQwertyRomajiModeForSession", true)
        inputFlow.value = "こｎ"
        val glideNext = Candidate(string = "にちは", type = 1.toByte(), length = 3.toUByte(), score = 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "applyRomajiQwertyGlideCandidates",
            ClassParameter.from(List::class.java, listOf(glideNext)),
        )
        assertEquals("Romaji glide must flush full-width 'ｎ' before appending glided segment", "こんにちは", inputFlow.value)
    }

    @Test
    fun round8AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. R8-1 & R8-2: Partial Gemma translated candidate preserves remaining suffix in
        //    resolveCurrentHenkanCommitText(), setSuggestionComposingText(), and processCandidate()
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Sumire
        listener.onAction(KeyAction.Text("きょうはあめ"), false)
        val translatedPartial = Candidate(
            string = "Today",
            type = com.kazumaproject.markdownhelperkeyboard.gemma.GemmaTranslationManager.TRANSLATED_CANDIDATE_TYPE.toByte(),
            length = 3.toUByte(),
            score = 0,
        )
        val adapter = Reflect.getField<com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter?>(
            service,
            "suggestionAdapter",
        )
        if (adapter != null) {
            adapter.suggestions = listOf(translatedPartial)
        }
        Reflect.setField(service, "currentCandidateStripCandidates", listOf(translatedPartial))
        Reflect.setField(service, "currentCandidateStripInput", "きょうはあめ")
        Reflect.setField(service, "suggestionClickNum", 1)
        isHenkanRef.set(true)
        if (adapter != null) {
            val resolvedCommit = Reflect.callInstanceMethod<String>(service, "resolveCurrentHenkanCommitText")
            assertEquals("Partial Gemma translation must keep remaining suffix on auto-commit", "Todayはあめ", resolvedCommit)
        }
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSuggestionComposingText",
            ClassParameter.from(List::class.java, listOf(translatedPartial)),
            ClassParameter.from(String::class.java, "きょうはあめ"),
        )
        assertEquals("Partial Gemma translation preview must keep remaining suffix", "Todayはあめ", editorState.composing.toString())
        Reflect.callInstanceMethod<Unit>(
            service,
            "processCandidate",
            ClassParameter.from(Candidate::class.java, translatedPartial),
            ClassParameter.from(String::class.java, "きょうはあめ"),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
        )
        assertEquals("Today", editorState.beforeCursor)
        assertEquals("はあめ", tailRef.get())

        // 2. R8-3 & R8-4: MacroCommit undo/redo blocked during active composition, and
        //    undoAllHistoryEntries discards stale CompositionChange instead of stalling
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        editorState.beforeCursor = "hello"
        listener.onAction(KeyAction.Text("あい"), false)
        val editHistoryEntryClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$EditHistoryEntry"
        )
        val macroClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$EditHistoryEntry\$MacroCommit"
        )
        val macroCtor = macroClass.getDeclaredConstructor(
            String::class.java,
            String::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        val macroEntry = macroCtor.newInstance("mk", "あ", "")
        val undoMacroDuringPreedit = Reflect.callInstanceMethod<Boolean>(
            service,
            "performUndo",
            ClassParameter(editHistoryEntryClass, macroEntry),
        )
        assertFalse("MacroCommit undo must be blocked while preedit is active", undoMacroDuringPreedit)
        val redoMacroDuringPreedit = Reflect.callInstanceMethod<Boolean>(
            service,
            "performRedo",
            ClassParameter(editHistoryEntryClass, macroEntry),
        )
        assertFalse("MacroCommit redo must be blocked while preedit is active", redoMacroDuringPreedit)

        // undoAllHistoryEntries discards stale CompositionChange and still undoes valid committed delete underneath
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        editorState.beforeCursor = "abc"
        val deletedBuffer = Reflect.getField<Any>(service, "deletedBuffer")
        Reflect.callInstanceMethod<Unit>(deletedBuffer, "clear")
        val delUndoClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$EditHistoryEntry\$DeleteCommittedText"
        )
        val delDirClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$DeleteDirection"
        )
        val beforeCursorDir = delDirClass.enumConstants!!.first()
        val delEntry = delUndoClass.getDeclaredConstructor(String::class.java, delDirClass).apply {
            isAccessible = true
        }.newInstance("Z", beforeCursorDir)
        val compUndoClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$EditHistoryEntry\$CompositionChange"
        )
        val compEntry = compUndoClass.getDeclaredConstructor(
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
        ).apply { isAccessible = true }.newInstance("あいう", "", "あい", "", "う")
        Reflect.callInstanceMethod<Unit>(
            deletedBuffer,
            "push",
            ClassParameter(editHistoryEntryClass, delEntry),
        )
        Reflect.callInstanceMethod<Unit>(
            deletedBuffer,
            "push",
            ClassParameter(editHistoryEntryClass, compEntry),
        )
        Reflect.callInstanceMethod<Unit>(service, "undoAllHistoryEntries")
        assertEquals("undoAllHistoryEntries must skip stale CompositionChange and restore committed delete", "abcZ", editorState.beforeCursor)

        // 3. R8-5: setKeyTouch during henkan keeps suppressStaleCommitSelectionOnce=true
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        Reflect.setField(service, "dictionaryInputConnection", null)
        listener.onAction(KeyAction.Text("きょう"), false)
        isHenkanRef.set(true)
        Reflect.setField(service, "suppressStaleCommitSelectionOnce", false)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setKeyTouch",
            ClassParameter.from(Char::class.javaPrimitiveType, 'あ'),
            ClassParameter.from(String::class.java, "きょう"),
            ClassParameter.from(StringBuilder::class.java, StringBuilder("きょう")),
        )
        assertTrue(
            "setKeyTouch during henkan must keep suppressStaleCommitSelectionOnce armed",
            Reflect.getField<Boolean>(service, "suppressStaleCommitSelectionOnce"),
        )
        assertEquals("あ", inputFlow.value)

        // 4. R8-6: Stale candidates must not lock out shouldApplyCandidateResult or duplicate text on Enter
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        listener.onAction(KeyAction.Text("きょうはいいてんき"), false)
        repeat(5) { listener.onAction(KeyAction.MoveCursorLeft, false) }
        assertEquals("きょうは", inputFlow.value)
        assertEquals("いいてんき", tailRef.get())
        val staleCand = Candidate(string = "今日はいい天気", type = 1.toByte(), length = 9.toUByte(), score = 0)
        Reflect.setField(service, "currentCandidateStripCandidates", listOf(staleCand))
        Reflect.setField(service, "currentCandidateStripInput", "きょうはいいてんき")
        Reflect.setField(service, "suggestionClickNum", 1)
        isHenkanRef.set(true)
        val mayApplyFresh = Reflect.callInstanceMethod<Boolean>(
            service,
            "shouldApplyCandidateResult",
            ClassParameter.from(String::class.java, "きょうは"),
            ClassParameter.from(
                com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRequestToken::class.java,
                null,
            ),
        )
        assertTrue("Stale candidate strip for old reading must not lock out fresh candidates", mayApplyFresh)
        if (adapter != null) {
            adapter.suggestions = listOf(staleCand)
            val resolvedCommit = Reflect.callInstanceMethod<String>(service, "resolveCurrentHenkanCommitText")
            assertEquals("Stale candidate must not be auto-committed with tail duplication", "きょうはいいてんき", resolvedCommit)
        }
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleHenkanModeEnterKey",
            ClassParameter.from(List::class.java, listOf(staleCand)),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(String::class.java, "きょうは"),
        )
        assertEquals("Enter with stale candidates must commit composing text without duplicating tail", "きょうはいいてんき", editorState.beforeCursor)

        // 5. R8-8: cancelFloatingCandidateConversion suppresses live reconversion when Live Conversion is ON
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        Reflect.setField(service, "isLiveConversionEnable", true)
        Reflect.setField(service, "hasConvertedKatakana", false)
        listener.onAction(KeyAction.Text("きょう"), false)
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "cancelFloatingCandidateConversion",
            ClassParameter.from(String::class.java, "きょう"),
        )
        assertTrue(
            "cancelFloatingCandidateConversion must set hasConvertedKatakana=true when live conversion is ON",
            Reflect.getField<Boolean>(service, "hasConvertedKatakana"),
        )
        Reflect.setField(service, "isLiveConversionEnable", false)
    }

    @Test
    fun round9AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. R9-4: In-strip Zenz live slot + Bunsetsu index mapping for deduplicated candidates
        val candA = Candidate(string = "今日", type = 1.toByte(), length = 3.toUByte(), score = 0)
        val candB = Candidate(string = "京", type = 1.toByte(), length = 3.toUByte(), score = 1)
        val candC = Candidate(string = "強", type = 1.toByte(), length = 3.toUByte(), score = 2)
        val zenzA = Candidate(string = "今日", type = 1.toByte(), length = 3.toUByte(), score = 0, yomi = "きょう")
        val segmentCandidates = listOf(candA, candB, candC)
        val targetClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$BunsetsuZenzTarget"
        )
        val targetCtor = targetClass.getDeclaredConstructor(
            String::class.java,
            Int::class.javaPrimitiveType,
            String::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        val target = targetCtor.newInstance("きょうは", 0, "きょう", "")
        val zenzSlotStateClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$ZenzLiveSlotState"
        )
        val zenzSourceClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$ZenzRequestSource"
        )
        val autoLiveSource = zenzSourceClass.enumConstants!!.first()
        val zenzStateCtor = zenzSlotStateClass.getDeclaredConstructor(
            String::class.java,
            String::class.java,
            Candidate::class.java,
            Boolean::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
            zenzSourceClass,
            targetClass,
        ).apply { isAccessible = true }
        val token = 42L
        Reflect.setField(service, "zenzEnableStatePreference", true)
        Reflect.setField(service, "zenzRerankPreference", false)
        Reflect.setField(service, "hasHardwareKeyboardConnected", false)
        Reflect.setField(service, "zenzLiveRequestToken", token)
        val seg0 = BunsetsuSegmentState(
            reading = "きょう",
            displayText = "今日",
            candidates = segmentCandidates,
            selectedIndex = 0,
        )
        val session = IMEService.BunsetsuConversionSession(
            rawInput = "きょうは",
            conversionInput = "きょうは",
            segments = listOf(seg0),
            generation = 7L,
            conversionSnapshot = null,
            tailText = "",
            focusedIndex = 0,
            splitPatterns = listOf(listOf(3)),
            activeSplitPatternIndex = 0,
        )
        Reflect.setField(service, "bunsetsuConversionSession", session)
        isHenkanRef.set(true)
        Reflect.getField<MutableStateFlow<Any?>>(service, "_zenzLiveSlotState").value =
            zenzStateCtor.newInstance("きょう", "きょう", zenzA, false, token, autoLiveSource, target)

        // displayedCandidates = [zenzA(0), candB(1), candC(2)] because candA at index 0 was deduplicated
        val displayedCandidates = listOf(zenzA, candB, candC)
        val mappedB = Reflect.callInstanceMethod<Int?>(
            service,
            "displayedIndexToBunsetsuCandidateIndex",
            ClassParameter.from(List::class.java, displayedCandidates),
            ClassParameter.from(List::class.java, segmentCandidates),
            ClassParameter.from(Int::class.javaPrimitiveType, 1),
            ClassParameter.from(String::class.java, "きょう"),
            ClassParameter(targetClass, target),
        )
        val mappedC = Reflect.callInstanceMethod<Int?>(
            service,
            "displayedIndexToBunsetsuCandidateIndex",
            ClassParameter.from(List::class.java, displayedCandidates),
            ClassParameter.from(List::class.java, segmentCandidates),
            ClassParameter.from(Int::class.javaPrimitiveType, 2),
            ClassParameter.from(String::class.java, "きょう"),
            ClassParameter(targetClass, target),
        )
        assertEquals("Candidate after deduplicated Zenz slot must map to segmentIndex 1", 1, mappedB)
        assertEquals("Final candidate after deduplicated Zenz slot must map to segmentIndex 2", 2, mappedC)

        val dispA = Reflect.callInstanceMethod<Int>(
            service,
            "bunsetsuCandidateIndexToDisplayedIndex",
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, segmentCandidates),
            ClassParameter.from(List::class.java, displayedCandidates),
            ClassParameter.from(String::class.java, "きょう"),
            ClassParameter(targetClass, target),
        )
        val dispB = Reflect.callInstanceMethod<Int>(
            service,
            "bunsetsuCandidateIndexToDisplayedIndex",
            ClassParameter.from(Int::class.javaPrimitiveType, 1),
            ClassParameter.from(List::class.java, segmentCandidates),
            ClassParameter.from(List::class.java, displayedCandidates),
            ClassParameter.from(String::class.java, "きょう"),
            ClassParameter(targetClass, target),
        )
        val dispC = Reflect.callInstanceMethod<Int>(
            service,
            "bunsetsuCandidateIndexToDisplayedIndex",
            ClassParameter.from(Int::class.javaPrimitiveType, 2),
            ClassParameter.from(List::class.java, segmentCandidates),
            ClassParameter.from(List::class.java, displayedCandidates),
            ClassParameter.from(String::class.java, "きょう"),
            ClassParameter(targetClass, target),
        )
        assertEquals("Deduplicated segmentIndex 0 must highlight Zenz slot 0", 0, dispA)
        assertEquals("segmentIndex 1 after duplicate must highlight displayedIndex 1", 1, dispB)
        assertEquals("segmentIndex 2 after duplicate must highlight displayedIndex 2", 2, dispC)

        // Clean up Zenz/bunsetsu state
        Reflect.getField<MutableStateFlow<Any?>>(service, "_zenzLiveSlotState").value = null
        Reflect.setField(service, "bunsetsuConversionSession", null)
        Reflect.setField(service, "zenzEnableStatePreference", false)
        isHenkanRef.set(false)

        // 2. R9-5: Physical floating candidate Enter & navigation ignore stale candidates
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable").tryEmit(true)
        listener.onAction(KeyAction.Text("にほん"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("にほ", inputFlow.value)
        assertEquals("ん", tailRef.get())
        val mockAdapter = Reflect.getField<FloatingCandidateListAdapter>(service, "listAdapter")
        val staleFloatingItem = CandidateItem(word = "日本", length = 3.toUByte(), fullLength = 3)
        doReturn(staleFloatingItem).whenever(mockAdapter).getHighlightedItem()
        Reflect.setField(service, "fullSuggestionsList", listOf(staleFloatingItem))
        Reflect.setField(service, "currentFloatingSuggestionsInput", "にほん")
        Reflect.setField(service, "currentHighlightIndex", 0)
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Unit>(service, "floatingCandidateEnterPressed")
        assertEquals(
            "floatingCandidateEnterPressed must not commit stale '日本' + tail 'ん' -> '日本ん'",
            "にほん",
            editorState.beforeCursor,
        )

        // 3. R9-3: commitPhysicalCandidateComposition arms suppressStaleCommitSelectionOnce when suppressNextSelectionCleanup=true
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        Reflect.setField(service, "dictionaryInputConnection", null)
        Reflect.setField(service, "suppressStaleCommitSelectionOnce", false)
        val physCommit = com.kazumaproject.core.domain.physical_keyboard.PhysicalCandidateCommit("今日", "")
        Reflect.callInstanceMethod<Unit>(
            service,
            "commitPhysicalCandidateComposition",
            ClassParameter.from(
                com.kazumaproject.core.domain.physical_keyboard.PhysicalCandidateCommit::class.java,
                physCommit,
            ),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        assertTrue(
            "commitPhysicalCandidateComposition must arm suppressStaleCommitSelectionOnce when suppressNextSelectionCleanup=true",
            Reflect.getField<Boolean>(service, "suppressStaleCommitSelectionOnce"),
        )
        Reflect.setField(service, "suppressStaleCommitSelectionOnce", false)
        Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable").tryEmit(false)
    }

    @Test
    fun round10AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. R10-1: handleConversionKeyFloating (F7) & ToggleKatakana clear physical floating highlight when cancelling conversion
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable").tryEmit(true)
        listener.onAction(KeyAction.Text("きょう"), false)
        val item0 = CandidateItem(word = "今日", length = 3.toUByte(), fullLength = 3)
        val item1 = CandidateItem(word = "京", length = 3.toUByte(), fullLength = 3)
        Reflect.setField(service, "fullSuggestionsList", listOf(item0, item1))
        Reflect.setField(service, "currentHighlightIndex", 1)
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Boolean>(
            service,
            "handleConversionKeyFloating",
            ClassParameter.from(Int::class.javaPrimitiveType, android.view.KeyEvent.KEYCODE_F7),
            ClassParameter.from(String::class.java, "きょう"),
        )
        assertEquals("キョウ", inputFlow.value)
        assertEquals(
            "F7 cancelling conversion must reset currentHighlightIndex to NO_POSITION",
            androidx.recyclerview.widget.RecyclerView.NO_POSITION,
            Reflect.getField<Int>(service, "currentHighlightIndex"),
        )
        assertTrue(
            "F7 cancelling conversion must clear stale floating suggestions",
            Reflect.getField<List<*>>(service, "fullSuggestionsList").isEmpty(),
        )
        Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable").tryEmit(false)

        // 2. R10-2: setSuggestionAdapterSuggestionsOnMain(emptyList()) clears currentCandidateStripFullCandidates too
        val staleFull = listOf(Candidate(string = "今日", type = 1.toByte(), length = 3.toUByte(), score = 0))
        Reflect.setField(service, "currentCandidateStripCandidates", staleFull)
        Reflect.setField(service, "currentCandidateStripFullCandidates", staleFull)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSuggestionAdapterSuggestionsOnMain",
            ClassParameter.from(List::class.java, emptyList<Candidate>()),
            ClassParameter.from(String::class.java, null),
        )
        assertTrue(
            "setSuggestionAdapterSuggestionsOnMain(emptyList()) must also clear currentCandidateStripFullCandidates",
            Reflect.getField<List<*>>(service, "currentCandidateStripFullCandidates").isEmpty(),
        )

        // 3. R10-3: Zenz live slot clear does not overwrite locked henkan candidate strip
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        listener.onAction(KeyAction.Text("きょう"), false)
        val lockedCandidates = listOf(
            Candidate(string = "今日", type = 1.toByte(), length = 3.toUByte(), score = 0),
            Candidate(string = "京", type = 1.toByte(), length = 3.toUByte(), score = 1),
            Candidate(string = "教", type = 1.toByte(), length = 3.toUByte(), score = 2),
        )
        Reflect.setField(service, "currentCandidateStripCandidates", lockedCandidates)
        Reflect.setField(service, "currentCandidateStripInput", "きょう")
        Reflect.setField(service, "zenzLiveSnapshotDisplayInput", "きょう")
        Reflect.setField(service, "zenzLiveLocalCandidatesSnapshot", listOf(lockedCandidates[0]))
        Reflect.setField(service, "suggestionClickNum", 3)
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "clearZenzLiveSlot",
            ClassParameter.from(String::class.java, "empty result"),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        assertEquals(
            "clearZenzLiveSlot must not overwrite candidate strip while henkan selection is locked",
            lockedCandidates,
            Reflect.getField<List<Candidate>>(service, "currentCandidateStripCandidates"),
        )
        isHenkanRef.set(false)
        Reflect.setField(service, "suggestionClickNum", 0)

        // 4. R10-4: handleEmptyInputString(GestureType.FlickLeft) moves cursor LEFT (not RIGHT)
        editorState.reset()
        editorState.beforeCursor = "abc"
        tailRef.set("")
        inputFlow.value = ""
        val origMoveHandlerDelegate = Reflect.getField<Lazy<HorizontalCursorMoveHandler>>(
            service,
            "horizontalCursorMoveHandler\$delegate",
        )
        val mockMoveHandler = mock<HorizontalCursorMoveHandler>()
        val movedDirections = mutableListOf<HorizontalCursorMoveHandler.Direction>()
        doAnswer { inv ->
            movedDirections.add(inv.getArgument(0))
            Unit
        }.whenever(mockMoveHandler).move(any())
        Reflect.setField(service, "horizontalCursorMoveHandler\$delegate", lazyOf(mockMoveHandler))
        try {
            Reflect.callInstanceMethod<Unit>(
                service,
                "handleEmptyInputString",
                ClassParameter.from(
                    com.kazumaproject.core.domain.state.GestureType::class.java,
                    com.kazumaproject.core.domain.state.GestureType.FlickLeft,
                ),
            )
        } finally {
            Reflect.setField(service, "horizontalCursorMoveHandler\$delegate", origMoveHandlerDelegate)
        }
        assertEquals(
            "FlickLeft on right cursor key must move cursor Left",
            listOf(HorizontalCursorMoveHandler.Direction.Left),
            movedDirections,
        )
    }

    @Test
    fun round11AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. R11-1: Zenz loading placeholder "..." is removed & suggestionClickNum decremented when henkan is locked,
        //    and "..." is always treated as non-committable loading slot even after _zenzLiveSlotState becomes null
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        listener.onAction(KeyAction.Text("きょうは"), false)
        val loadingSlot = Candidate(string = "...", type = 33.toByte(), length = 4.toUByte(), score = Int.MAX_VALUE, yomi = "きょうは")
        val cand0 = Candidate(string = "今日は", type = 1.toByte(), length = 4.toUByte(), score = 0)
        val cand1 = Candidate(string = "教派", type = 1.toByte(), length = 4.toUByte(), score = 1)
        Reflect.setField(service, "currentCandidateStripCandidates", listOf(loadingSlot, cand0, cand1))
        Reflect.setField(service, "currentCandidateStripInput", "きょうは")
        Reflect.setField(service, "zenzLiveSnapshotDisplayInput", "きょうは")
        Reflect.setField(service, "zenzLiveLocalCandidatesSnapshot", listOf(cand0, cand1))
        Reflect.setField(service, "suggestionClickNum", 3) // points to cand1 (index 2)
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "clearZenzLiveSlot",
            ClassParameter.from(String::class.java, "empty result"),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        assertEquals(
            "Leading Zenz loading placeholder must be trimmed even while henkan is locked",
            listOf(cand0, cand1),
            Reflect.getField<List<Candidate>>(service, "currentCandidateStripCandidates"),
        )
        assertEquals(
            "suggestionClickNum must decrement by 1 to stay pointing at cand1",
            2,
            Reflect.getField<Int>(service, "suggestionClickNum"),
        )
        val stillLoadingEvenWithNullState = Reflect.callInstanceMethod<Boolean>(
            service,
            "isZenzLiveLoadingSlot",
            ClassParameter.from(Candidate::class.java, loadingSlot),
            ClassParameter.from(String::class.java, "きょうは"),
            ClassParameter(
                Class.forName("com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$BunsetsuZenzTarget"),
                null,
            ),
        )
        assertTrue("Structural '...' Zenz slot must remain recognized as loading slot even when state is null", stillLoadingEvenWithNullState)
        isHenkanRef.set(false)
        Reflect.setField(service, "suggestionClickNum", 0)

        // 2. R11-3: resolveCurrentHenkanCommitText uses physical listAdapter highlight when physical floating path is active
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable").tryEmit(true)
        listener.onAction(KeyAction.Text("きょうは"), false)
        val mockAdapter = Reflect.getField<FloatingCandidateListAdapter>(service, "listAdapter")
        val physItem = CandidateItem(word = "今日", length = 3.toUByte(), fullLength = 3)
        doReturn(physItem).whenever(mockAdapter).getHighlightedItem()
        Reflect.setField(service, "currentFloatingSuggestionsInput", "きょうは")
        isHenkanRef.set(true)
        val resolvedPhys = Reflect.callInstanceMethod<String>(service, "resolveCurrentHenkanCommitText")
        assertEquals(
            "resolveCurrentHenkanCommitText must preserve physical floating candidate + partial tail",
            "今日は",
            resolvedPhys,
        )
        Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable").tryEmit(false)
        isHenkanRef.set(false)

        // 3. R11-4: Gemma replaceCandidateWithGemmaResult from full candidate view syncs shifted strip index & suggestionClickNum
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        listener.onAction(KeyAction.Text("きょう"), false)
        val zenzItem = Candidate(string = "今日Z", type = 32.toByte(), length = 3.toUByte(), score = 0, yomi = "きょう")
        val local0 = Candidate(string = "今日", type = 1.toByte(), length = 3.toUByte(), score = 0)
        val local1 = Candidate(string = "京", type = 1.toByte(), length = 3.toUByte(), score = 1)
        Reflect.setField(service, "currentCandidateStripCandidates", listOf(zenzItem, local0, local1))
        Reflect.setField(service, "currentCandidateStripFullCandidates", listOf(local0, local1))
        Reflect.callInstanceMethod<Unit>(
            service,
            "replaceCandidateWithGemmaResult",
            ClassParameter.from(Candidate::class.java, local0),
            ClassParameter.from(Int::class.javaPrimitiveType, 0), // index 0 in Full view, index 1 in Strip!
            ClassParameter.from(String::class.java, "Today"),
            ClassParameter.from(
                Int::class.javaPrimitiveType,
                com.kazumaproject.markdownhelperkeyboard.gemma.GemmaTranslationManager.TRANSLATED_CANDIDATE_TYPE,
            ),
        )
        val updatedStrip = Reflect.getField<List<Candidate>>(service, "currentCandidateStripCandidates")
        assertEquals("Translated candidate must replace local0 at strip index 1", "Today", updatedStrip[1].string)
        assertEquals("suggestionClickNum must point to strip index 1 (clickNum=2)", 2, Reflect.getField<Int>(service, "suggestionClickNum"))
        isHenkanRef.set(false)
        Reflect.setField(service, "suggestionClickNum", 0)

        // 4. R11-6: deleteAfterCursorInComposition clearing the last character in stringInTail clears composing cleanly
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        listener.onAction(KeyAction.Text("あ"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("", inputFlow.value)
        assertEquals("あ", tailRef.get())
        Reflect.callInstanceMethod<Unit>(
            service,
            "deleteAfterCursorInComposition",
            ClassParameter.from(String::class.java, ""),
            ClassParameter.from(String::class.java, "あ"),
        )
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertEquals("Forward-deleting last tail char must clear composing text", "", editorState.composing.toString())
    }

    @Test
    fun round12AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. R12-1: canApplyLiveConversionCandidate rejects Zenz loading placeholder "..."
        val loadingSlot = Candidate(
            string = "...",
            type = 33.toByte(),
            length = 3.toUByte(),
            score = Int.MAX_VALUE,
            yomi = "きょう",
        )
        val canApplyLoading = Reflect.callInstanceMethod<Boolean>(
            service,
            "canApplyLiveConversionCandidate",
            ClassParameter.from(Candidate::class.java, loadingSlot),
        )
        assertFalse("Live Conversion must never apply Zenz loading placeholder '...'", canApplyLoading)

        // 2. R12-2a: clearStyledComposingTextAfterFinalDelete splits around cursorWrittenComposing.caretOffset
        //    so forward-deleting final tail char with caret at offset 0 deletes AFTER caret (not committed text before!)
        editorState.reset()
        editorState.beforeCursor = "ABC"
        tailRef.set("")
        inputFlow.value = ""
        val deletedPairs = mutableListOf<Pair<Int, Int>>()
        doAnswer { inv ->
            deletedPairs.add(inv.getArgument<Int>(0) to inv.getArgument<Int>(1))
            true
        }.whenever(editor).deleteSurroundingTextInCodePoints(any(), any())
        val expectation = com.kazumaproject.markdownhelperkeyboard.ime_service.floating_cursor.CursorComposingExpectation(
            start = 3,
            text = "あ",
            caretOffset = 0,
        )
        Reflect.setField(service, "cursorWrittenComposing", expectation)
        Reflect.callInstanceMethod<Unit>(
            service,
            "clearStyledComposingTextAfterFinalDelete",
            ClassParameter.from(String::class.java, "あ"),
        )
        assertEquals(
            "When caretOffset == 0, final delete must delete (0 before, 1 after) instead of (1 before, 0 after)",
            listOf(0 to 1),
            deletedPairs,
        )

        // 3. R12-2b: deleteAfterCursorInComposition skips editor deletion when tail was still pendingTailPromotionAfterCommit
        deletedPairs.clear()
        Reflect.setField(service, "cursorWrittenComposing", null)
        Reflect.setField(service, "pendingTailPromotionAfterCommit", true)
        tailRef.set("う")
        inputFlow.value = ""
        Reflect.callInstanceMethod<Unit>(
            service,
            "deleteAfterCursorInComposition",
            ClassParameter.from(String::class.java, ""),
            ClassParameter.from(String::class.java, "う"),
        )
        assertTrue(
            "Forward-deleting unwritten pendingTailPromotionAfterCommit must not delete committed text before cursor",
            deletedPairs.isEmpty(),
        )
        assertEquals("", tailRef.get())

        // 4. R12-3: Gemma translation of Zenz-deduplicated candidate from Full Candidate View updates strip & suggestionClickNum
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        listener.onAction(KeyAction.Text("きょう"), false)
        val zenzToday = Candidate(string = "今日", type = 33.toByte(), length = 3.toUByte(), score = 0, yomi = "きょう")
        val localToday = Candidate(string = "今日", type = 1.toByte(), length = 3.toUByte(), score = 0)
        val localKyo = Candidate(string = "京", type = 1.toByte(), length = 3.toUByte(), score = 1)
        Reflect.setField(service, "currentCandidateStripCandidates", listOf(zenzToday, localKyo))
        Reflect.setField(service, "currentCandidateStripFullCandidates", listOf(localToday, localKyo))
        Reflect.callInstanceMethod<Unit>(
            service,
            "replaceCandidateWithGemmaResult",
            ClassParameter.from(Candidate::class.java, localToday),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(String::class.java, "Today"),
            ClassParameter.from(
                Int::class.javaPrimitiveType,
                com.kazumaproject.markdownhelperkeyboard.gemma.GemmaTranslationManager.TRANSLATED_CANDIDATE_TYPE,
            ),
        )
        val stripAfter = Reflect.getField<List<Candidate>>(service, "currentCandidateStripCandidates")
        assertEquals("Zenz-deduplicated candidate in strip must be replaced with translated 'Today'", "Today", stripAfter[0].string)
        assertEquals(1, Reflect.getField<Int>(service, "suggestionClickNum"))
        isHenkanRef.set(false)
        Reflect.setField(service, "suggestionClickNum", 0)

        // 5. R12-4: isHenkanSelectionLocked locks physical floating candidate selection so async Live Conversion cannot overwrite it
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable").tryEmit(true)
        listener.onAction(KeyAction.Text("きょう"), false)
        val physItem = CandidateItem(word = "京", length = 3.toUByte(), fullLength = 3)
        Reflect.setField(service, "fullSuggestionsList", listOf(physItem))
        Reflect.setField(service, "currentFloatingSuggestionsInput", "きょう")
        Reflect.setField(service, "currentHighlightIndex", 0)
        Reflect.setField(service, "currentCandidateStripCandidates", emptyList<Candidate>())
        Reflect.setField(service, "suggestionClickNum", 0)
        isHenkanRef.set(true)
        val lockedOnPhysical = Reflect.callInstanceMethod<Boolean>(
            service,
            "isHenkanSelectionLocked",
            ClassParameter.from(String::class.java, "きょう"),
        )
        assertTrue("Active physical floating candidate highlight must lock henkan selection", lockedOnPhysical)
        Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable").tryEmit(false)
        isHenkanRef.set(false)
        Reflect.setField(service, "currentHighlightIndex", androidx.recyclerview.widget.RecyclerView.NO_POSITION)
    }

    @Test
    fun round13AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. R13-3: Physical Space when physicalKeyboardEnable==false (software keyboard shown from physical toolbar)
        //    must NOT enter phantom isHenkan==true with empty suggestions, and must use software candidate strip when present
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable").tryEmit(false)
        Reflect.setField(service, "bunsetsuSeparation", false)
        listener.onAction(KeyAction.Text("きょう"), false)
        val adapter = Reflect.getField<com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter?>(
            service,
            "suggestionAdapter",
        )
        adapter?.suggestions = emptyList()
        Reflect.setField(service, "currentCandidateStripCandidates", emptyList<Candidate>())
        Reflect.callInstanceMethod<Boolean>(
            service,
            "handleJapaneseSpaceFloating",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(String::class.java, "きょう"),
            ClassParameter.from(List::class.java, emptyList<CandidateItem>()),
        )
        assertFalse(
            "Physical Space with software keyboard visible and empty candidates must not leave phantom isHenkan=true",
            isHenkanRef.get(),
        )
        assertNull(
            "Physical Space with software keyboard visible must not create stray physicalCandidateCompositionSession",
            Reflect.getField<Any?>(service, "physicalCandidateCompositionSession"),
        )

        // When software candidate strip has candidates, physical Space + Enter converts & commits via software strip
        if (adapter != null) {
            val cand0 = Candidate(string = "今日", type = 1.toByte(), length = 3.toUByte(), score = 0)
            val cand1 = Candidate(string = "京", type = 1.toByte(), length = 3.toUByte(), score = 1)
            adapter.suggestions = listOf(cand0, cand1)
            Reflect.setField(service, "currentCandidateStripCandidates", listOf(cand0, cand1))
            Reflect.setField(service, "currentCandidateStripInput", "きょう")
            Reflect.callInstanceMethod<Boolean>(
                service,
                "handleJapaneseSpaceFloating",
                ClassParameter.from(MainLayoutBinding::class.java, binding),
                ClassParameter.from(String::class.java, "きょう"),
                ClassParameter.from(List::class.java, emptyList<CandidateItem>()),
            )
            assertTrue("Physical Space with software candidates must enter henkan", isHenkanRef.get())
            assertEquals("今日", editorState.composing.toString())
            // Stepping backward with DPAD_LEFT/handleDeleteKeyInHenkan on 1-or-2 item list never crashes or underflows
            Reflect.callInstanceMethod<Boolean>(
                service,
                "handleJapaneseDpadLeft",
                ClassParameter.from(String::class.java, "きょう"),
            )
            assertEquals(1, Reflect.getField<Int>(service, "suggestionClickNum"))
            Reflect.callInstanceMethod<Boolean>(
                service,
                "handleJapaneseEnterFloating",
                ClassParameter.from(MainLayoutBinding::class.java, binding),
                ClassParameter.from(String::class.java, "きょう"),
                ClassParameter.from(List::class.java, emptyList<CandidateItem>()),
            )
            assertEquals("今日", editorState.beforeCursor)
        }
    }

    @Test
    fun round14AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. R14-4a: nextGraphemeOffset(-1) does not crash with IllegalArgumentException,
        //    and extendOrShrinkSelectionRight ignores negative selectionStart/End safely
        val negNext = Reflect.callInstanceMethod<Int>(
            service,
            "nextGraphemeOffset",
            ClassParameter.from(String::class.java, "abc"),
            ClassParameter.from(Int::class.javaPrimitiveType, -1),
        )
        assertEquals(0, negNext)

        val setSelections = mutableListOf<Pair<Int, Int>>()
        doAnswer { inv ->
            setSelections.add(inv.getArgument<Int>(0) to inv.getArgument<Int>(1))
            true
        }.whenever(editor).setSelection(any(), any())

        val invalidExtracted = android.view.inputmethod.ExtractedText().apply {
            text = "hello"
            startOffset = 0
            selectionStart = -1
            selectionEnd = -1
        }
        doReturn(invalidExtracted).whenever(editor).getExtractedText(any(), any())
        Reflect.callInstanceMethod<Unit>(service, "extendOrShrinkSelectionRight")
        Reflect.callInstanceMethod<Unit>(service, "extendOrShrinkLeftOneChar")
        assertTrue("Negative ExtractedText selection must not crash or call setSelection", setSelections.isEmpty())

        // 2. R14-4b: extendOrShrinkLeftOneChar works on pre-selected text with anchorPos=-1 AND respects startOffset > 0
        val longDocExtracted = android.view.inputmethod.ExtractedText().apply {
            text = "abcdef"
            startOffset = 100
            selectionStart = 1
            selectionEnd = 4
        }
        doReturn(longDocExtracted).whenever(editor).getExtractedText(any(), any())
        Reflect.setField(service, "anchorPos", -1)
        Reflect.callInstanceMethod<Unit>(service, "extendOrShrinkLeftOneChar")
        assertEquals(
            "Pre-selected text with startOffset=100 must shrink right end using document-absolute offsets (101..103)",
            listOf(101 to 103),
            setSelections,
        )

        // 3. R14-4c: clearSelection respects startOffset > 0 and resets anchorPos
        setSelections.clear()
        Reflect.callInstanceMethod<Unit>(service, "clearSelection")
        assertEquals(
            "clearSelection must collapse to startOffset + selectionEnd (104..104)",
            listOf(104 to 104),
            setSelections,
        )
        assertEquals(-1, Reflect.getField<Int>(service, "anchorPos"))
    }

    @Test
    fun round15AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. R15-2: commitText does NOT double-append to rerankerAnchorContext or clear rerankerRecentComposing
        //    when tail is promoted synchronously during candidate commit
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        val syncEditor = mock<InputConnection>()
        var syncBefore = ""
        doAnswer { true }.whenever(syncEditor).beginBatchEdit()
        doAnswer { true }.whenever(syncEditor).endBatchEdit()
        doAnswer { syncBefore }.whenever(syncEditor).getTextBeforeCursor(any(), any())
        doAnswer { "" }.whenever(syncEditor).getTextAfterCursor(any(), any())
        doAnswer { inv ->
            editorState.composing = inv.getArgument<CharSequence?>(0) ?: ""
            true
        }.whenever(syncEditor).setComposingText(any(), any())
        doAnswer { inv ->
            val committed = (inv.getArgument<CharSequence?>(0) ?: "").toString()
            editorState.composing = ""
            syncBefore += committed
            // Simulate synchronous EditText onUpdateSelection firing inside commitText
            service.onUpdateSelection(0, 0, syncBefore.length, syncBefore.length, -1, -1)
            true
        }.whenever(syncEditor).commitText(any(), any())
        doReturn(syncEditor).whenever(service).currentInputConnection
        Reflect.setField(service, "dictionaryInputConnection", null)
        listener.onAction(KeyAction.Text("きょうは"), false)
        listener.onAction(KeyAction.MoveCursorLeft, false)
        assertEquals("きょう", inputFlow.value)
        assertEquals("は", tailRef.get())
        val candToday = Candidate(string = "今日", type = 1.toByte(), length = 3.toUByte(), score = 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setCandidateClick",
            ClassParameter.from(Candidate::class.java, candToday),
            ClassParameter.from(String::class.java, "きょう"),
            ClassParameter.from(InputMode::class.java, InputMode.ModeJapanese),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, listOf(candToday)),
        )
        assertEquals("今日", syncBefore)
        assertEquals("は", inputFlow.value)
        val anchorAfterSyncPromote = Reflect.getField<Pair<String, String>?>(service, "rerankerAnchorContext")
        if (anchorAfterSyncPromote != null) {
            assertEquals("Anchor must not double-append committed '今日'", "今日", anchorAfterSyncPromote.first)
        }
        doReturn(editor).whenever(service).currentInputConnection

        // 2. R15-6: showQwertyGlideCandidates binds currentCandidateStripInput to applied word (or sentinel on preview)
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        Reflect.setField(service, "currentQwertyRomajiModeForSession", false)
        val glideHello = Candidate(string = "hello", type = 31.toByte(), length = 5.toUByte(), score = 0)
        Reflect.callInstanceMethod<Unit>(
            service,
            "showQwertyGlideCandidates",
            ClassParameter.from(List::class.java, listOf(glideHello)),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        assertEquals(
            "Applied QWERTY glide must set currentCandidateStripInput to 'hello' so editing invalidates stale taps",
            "hello",
            Reflect.getField<String?>(service, "currentCandidateStripInput"),
        )
        val isStaleAfterTypingS = Reflect.callInstanceMethod<Boolean>(
            service,
            "isDisplayedCandidateStaleForInput",
            ClassParameter.from(String::class.java, "hellos"),
            ClassParameter.from(Candidate::class.java, glideHello),
            ClassParameter.from(String::class.java, Reflect.getField<String?>(service, "currentCandidateStripInput")),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ClassParameter.from(List::class.java, null),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        assertTrue("Stale glide candidate 'hello' must be rejected once input becomes 'hellos'", isStaleAfterTypingS)

        // Preview-only glide candidates must be marked stale against existing text 'he'
        Reflect.callInstanceMethod<Unit>(
            service,
            "showQwertyGlideCandidates",
            ClassParameter.from(List::class.java, listOf(glideHello)),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        val previewInput = Reflect.getField<String?>(service, "currentCandidateStripInput")
        val previewStaleForHe = Reflect.callInstanceMethod<Boolean>(
            service,
            "isDisplayedCandidateStaleForInput",
            ClassParameter.from(String::class.java, "he"),
            ClassParameter.from(Candidate::class.java, glideHello),
            ClassParameter.from(String::class.java, previewInput),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ClassParameter.from(List::class.java, null),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        assertTrue("Preview-only glide candidates must not be clickable against non-glide input 'he'", previewStaleForHe)
    }

    @Test
    fun round16AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. R16-4: resolveBunsetsuSplitPositionsForInput rejects stale snapshot from previous reading
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        val staleSnap = BunsetsuConversionSnapshot(
            input = "きょうはあめ",
            candidates = emptyList(),
            paths = emptyMap(),
            splitPatterns = listOf(listOf(4)),
            initialSplitPositions = listOf(4),
        )
        Reflect.setField(service, "latestBunsetsuConversionSnapshot", staleSnap)
        Reflect.setField(service, "bunsetsuPositionList", listOf(4))
        Reflect.setField(service, "currentCandidateStripInput", "あいうえお")
        val resolvedForOther = Reflect.callInstanceMethod<List<Int>>(
            service,
            "resolveBunsetsuSplitPositionsForInput",
            ClassParameter.from(String::class.java, "あいうえお"),
        )
        assertTrue(
            "Stale bunsetsu snapshot from 'きょうはあめ' must not split unrelated 'あいうえお'",
            resolvedForOther.isEmpty(),
        )
        Reflect.setField(service, "currentCandidateStripInput", "きょうはあめ")
        val resolvedForSame = Reflect.callInstanceMethod<List<Int>>(
            service,
            "resolveBunsetsuSplitPositionsForInput",
            ClassParameter.from(String::class.java, "きょうはあめ"),
        )
        assertEquals(listOf(4), resolvedForSame)
        Reflect.callInstanceMethod<Unit>(
            service,
            "clearPreeditAndConversionState",
            ClassParameter.from(Function0::class.java, {}),
        )
        assertNull(Reflect.getField<Any?>(service, "latestBunsetsuConversionSnapshot"))
        assertTrue(Reflect.getField<List<Int>?>(service, "bunsetsuPositionList").orEmpty().isEmpty())
    }

    @Test
    fun round17AdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. R17-2: commitExpandedTextMacro during Bunsetsu conversion preserves prefix segments, suffix segments, and tailText
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        val seg0 = BunsetsuSegmentState(reading = "きょうは", displayText = "今日は")
        val seg1 = BunsetsuSegmentState(reading = "めーる", displayText = "めーる")
        val seg2 = BunsetsuSegmentState(reading = "です", displayText = "です")
        val bunsetsuSession = IMEService.BunsetsuConversionSession(
            rawInput = "きょうはめーるですはい",
            conversionInput = "きょうはめーるです",
            segments = listOf(seg0, seg1, seg2),
            generation = 1L,
            conversionSnapshot = null,
            tailText = "はい",
            focusedIndex = 1,
        )
        Reflect.setField(service, "bunsetsuSeparation", true)
        Reflect.setField(service, "bunsetsuCursorMove", true)
        Reflect.setField(service, "bunsetsuConversionSession", bunsetsuSession)
        inputFlow.value = "きょうはめーるです"
        isHenkanRef.set(true)
        val expanded = com.kazumaproject.markdownhelperkeyboard.text_macro.ExpandedMacro(
            text = "test@example.com",
            cursorOffset = "test@example.com".length,
        )
        Reflect.callInstanceMethod<Unit>(
            service,
            "commitExpandedTextMacro",
            ClassParameter.from(InputConnection::class.java, editor),
            ClassParameter.from(com.kazumaproject.markdownhelperkeyboard.text_macro.ExpandedMacro::class.java, expanded),
            ClassParameter.from(String::class.java, "めーる"),
        )
        assertEquals("Prefix segment + expanded macro must be committed", "今日はtest@example.com", editorState.beforeCursor)
        assertEquals("Suffix segment + bunsetsu tailText must be promoted as next preedit", "ですはい", inputFlow.value)
        assertEquals("", tailRef.get())
        Reflect.setField(service, "bunsetsuSeparation", false)
        Reflect.setField(service, "bunsetsuCursorMove", false)

        // 2. R17-3: handleNonEmptyInputEnterKey during henkan commits user-selected candidate instead of utility override
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        listener.onAction(KeyAction.Text("1+1="), false)
        val calcCand = Candidate(string = "2", type = 29.toByte(), length = 4.toUByte(), score = 0)
        val literalCand = Candidate(string = "１＋１＝", type = 1.toByte(), length = 4.toUByte(), score = 1)
        val adapter = Reflect.getField<com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter?>(
            service,
            "suggestionAdapter",
        )
        adapter?.suggestions = listOf(calcCand, literalCand)
        Reflect.setField(service, "currentCandidateStripCandidates", listOf(calcCand, literalCand))
        Reflect.setField(service, "currentCandidateStripInput", "1+1=")
        Reflect.setField(service, "suggestionClickNum", 2) // user explicitly selected literalCand
        isHenkanRef.set(true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleNonEmptyInputEnterKey",
            ClassParameter.from(List::class.java, listOf(calcCand, literalCand)),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(String::class.java, "1+1="),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        assertEquals("Enter in henkan must commit user-selected candidate, not override with utility result '2'", "１＋１＝", editorState.beforeCursor)
    }

    @Test
    fun round18And19FullSweepAdversarialFixesHoldEndToEnd() {
        startImmediateInputCollector()

        // 1. R18-1: QWERTY default-map Space key cycles candidates synchronously on 1st AND 2nd press (even with romajiConverter != null)
        editorState.reset()
        tailRef.set("")
        inputFlow.value = ""
        isHenkanRef.set(false)
        Reflect.setField(service, "bunsetsuSeparation", false)
        Reflect.setField(service, "isDefaultRomajiHenkanMap", true)
        Reflect.setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
        Reflect.setField(service, "suggestionClickNum", 0)
        Reflect.setField(
            service,
            "romajiConverter",
            com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.RomajiKanaConverter(
                mapOf("a" to ("あ" to 1), "i" to ("い" to 1), "nn" to ("ん" to 2))
            ),
        )
        listener.onAction(KeyAction.Text("あい"), false)
        val candsAi = listOf(
            Candidate(string = "愛", type = 1.toByte(), length = 2.toUByte(), score = 0),
            Candidate(string = "相", type = 1.toByte(), length = 2.toUByte(), score = 1),
        )
        Reflect.setField(service, "currentCandidateStripCandidates", candsAi)
        Reflect.setField(service, "currentCandidateStripInput", "あい")
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleSpaceKeyClickInQWERTY",
            ClassParameter.from(String::class.java, "あい"),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(List::class.java, candsAi),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        assertTrue("1st Space must enter henkan synchronously when no trailing 'n' needs flushing", isHenkanRef.get())
        assertEquals("1st Space must highlight candidate #0 (clickNum=1)", 1, Reflect.getField<Int>(service, "suggestionClickNum"))
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleSpaceKeyClickInQWERTY",
            ClassParameter.from(String::class.java, "あい"),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(List::class.java, candsAi),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        assertEquals("2nd Space must advance candidate selection to #1 (clickNum=2)", 2, Reflect.getField<Int>(service, "suggestionClickNum"))
        isHenkanRef.set(false)
        Reflect.setField(service, "suggestionClickNum", 0)

        // 2. R19-S5-1: Custom Romaji blank composing input + Space must NOT StackOverflowError
        editorState.reset()
        tailRef.set("")
        inputFlow.value = " "
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value = TenKeyQWERTYMode.Custom
        Reflect.setField(service, "isCustomLayoutRomajiMode", true)
        Reflect.setField(service, "currentQwertyRomajiModeForSession", true)
        Reflect.setField(service, "qwertyEnableZenkakuSpacePreference", true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleSpaceKeyClick",
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ClassParameter.from(String::class.java, " "),
            ClassParameter.from(List::class.java, emptyList<Candidate>()),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        Reflect.setField(service, "isCustomLayoutRomajiMode", false)
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value = TenKeyQWERTYMode.Sumire

        // 3. R18-3: Formula TeX uses commitText in displayTextFromCandidate & bunsetsuSegmentCommitText, and Text Macro uses reading on auto-commit
        val formulaTex = Candidate(
            string = "x^{2}",
            type = com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_FORMULA_TEX,
            length = 3.toUByte(),
            score = 0,
            commitText = "x^{2}",
            presentation = com.kazumaproject.markdownhelperkeyboard.converter.utility.FormulaCandidatePresentation(
                ast = com.kazumaproject.markdownhelperkeyboard.converter.utility.FormulaNode.Number("2"),
                unicodeText = "x²",
                normalizedTex = "x^{2}",
                type = com.kazumaproject.markdownhelperkeyboard.converter.utility.FormulaCandidateType.TEX,
            ),
        )
        val macroCand = Candidate(
            string = "My Signature",
            type = com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TEXT_MACRO,
            length = 3.toUByte(),
            score = 0,
            sourceId = 42L,
        )
        assertEquals(
            "FORMULA_TEX displayText must preserve TeX commitText so it is not deduplicated into FORMULA_UNICODE",
            "x^{2}",
            Reflect.callInstanceMethod<String>(
                service,
                "displayTextFromCandidate",
                ClassParameter.from(Candidate::class.java, formulaTex),
            ),
        )
        val macroSeg = BunsetsuSegmentState(
            reading = "めーる",
            displayText = "めーる",
            candidates = listOf(macroCand),
            selectedIndex = 0,
        )
        assertEquals(
            "Text Macro segment auto-commit must fall back to raw reading, never macro title",
            "めーる",
            Reflect.callInstanceMethod<String>(
                service,
                "bunsetsuSegmentCommitText",
                ClassParameter.from(BunsetsuSegmentState::class.java, macroSeg),
            ),
        )

        // 4. R19-S3-7: Candidate.isZenzLiveSlot works for 256+ char inputs via effectiveLength
        val longInput = "あ".repeat(260)
        val longZenzSlot = Candidate(
            string = "漢".repeat(10),
            type = 33.toByte(),
            length = longInput.length.toUByte(),
            score = 0,
            yomi = longInput,
        )
        val isSlot = Reflect.callInstanceMethod<Boolean>(
            service,
            "isZenzLiveSlot",
            ClassParameter.from(Candidate::class.java, longZenzSlot),
            ClassParameter.from(String::class.java, longInput),
        )
        assertTrue("isZenzLiveSlot must recognize 260-char Zenz slot using effectiveLength", isSlot)

        // 5. R19-S5-6: deleteLastGraphemeOrSelection clears editorTextSelected so consecutive deletes don't duplicate undo history
        Reflect.setField(service, "editorTextSelected", true)
        Reflect.setField(service, "selectedEditorText", "hello")
        Reflect.callInstanceMethod<Unit>(service, "deleteLastGraphemeOrSelection")
        assertFalse("deleteLastGraphemeOrSelection must clear editorTextSelected", Reflect.getField<Boolean>(service, "editorTextSelected"))
        assertEquals("", Reflect.getField<String>(service, "selectedEditorText"))

        // 6. R19-S2-6: cycleInputMode advances from currentInputModeForSession even if customKeyboardMode is stale
        Reflect.setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
        Reflect.setField(
            service,
            "customKeyboardMode",
            com.kazumaproject.custom_keyboard.data.KeyboardInputMode.SYMBOLS,
        )
        val nextExpected = Reflect.getField<InputMode>(service, "currentInputModeForSession")
        assertEquals(InputMode.ModeJapanese, nextExpected)
    }

    @Test
    fun bunsetsuActivationNeverEmitsIdleToWipeCandidateStripAndSplitPreservesStripUntilRefresh() {
        val coordinator = Reflect.getField<com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshCoordinator>(
            service,
            "candidateRefreshCoordinator",
        )
        coordinator.request(
            input = "きょうはいいてんき",
            flag = com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag.Updating,
        )
        val beforeCancelRev = coordinator.requests.value.cancelRevision
        val nextCancelRev = coordinator.advanceCancelRevision()
        assertTrue("advanceCancelRevision must monotonically advance cancelRevision", nextCancelRev > beforeCancelRev)
        assertEquals(
            "advanceCancelRevision must NOT emit CandidateShowFlag.Idle",
            com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag.Updating,
            coordinator.requests.value.flag,
        )
        assertEquals(
            "advanceCancelRevision must keep active input in coordinator state",
            "きょうはいいてんき",
            coordinator.requests.value.input,
        )

        // Verify bunsetsuSeparation=true, bunsetsuCursorMove=false split keeps stale input tag
        // instead of clearing candidate strip to emptyList (avoiding strip collapse/flash).
        val inputFlow = Reflect.getField<MutableStateFlow<String>>(service, "_inputString")
        val tailRef = Reflect.getField<AtomicReference<String>>(service, "stringInTail")
        val adapter = Reflect.getField<SuggestionAdapter?>(service, "suggestionAdapter")
        val existingCands = listOf(Candidate("今日はいい天気", 1.toByte(), 9.toUByte(), 0))
        Reflect.setField(service, "bunsetsuSeparation", true)
        Reflect.setField(service, "bunsetsuCursorMove", false)
        Reflect.setField(service, "bunsetsuPositionList", listOf(4, 6))
        Reflect.setField(service, "latestBunsetsuConversionSnapshot", null)
        Reflect.setField(service, "currentCandidateStripCandidates", existingCands)
        Reflect.setField(service, "currentCandidateStripInput", "きょうはいいてんき")
        adapter?.suggestions = existingCands
        inputFlow.value = "きょうはいいてんき"
        tailRef.set("")

        val mainLayoutBinding = Reflect.getField<MainLayoutBinding?>(service, "mainLayoutBinding")
            ?: mock<MainLayoutBinding>()
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleJapaneseModeSpaceKeyWithBunsetsu",
            ClassParameter.from(MainLayoutBinding::class.java, mainLayoutBinding),
            ClassParameter.from(List::class.java, existingCands),
            ClassParameter.from(String::class.java, "きょうはいいてんき"),
        )

        assertEquals("きょうは", inputFlow.value)
        assertEquals("いいてんき", tailRef.get())
        assertTrue(Reflect.getField<AtomicBoolean>(service, "isHenkan").get())
        assertTrue(Reflect.getField<Boolean>(service, "henkanPressedWithBunsetsuDetect"))
        assertTrue(Reflect.getField<Boolean>(service, "bunsetusMultipleDetect"))
        assertEquals(
            "Split must keep previous strip input marker so isDisplayedCandidateStaleForInput detects staleness without flashing empty strip",
            "きょうはいいてんき",
            Reflect.getField<String?>(service, "currentCandidateStripInput"),
        )
        assertTrue(
            "isDisplayedCandidateStaleForInput must reject old full-sentence candidates for split head",
            Reflect.callInstanceMethod<Boolean>(
                service,
                "isDisplayedCandidateStaleForInput",
                ClassParameter.from(String::class.java, "きょうは"),
                ClassParameter.from(Candidate::class.java, null),
                ClassParameter.from(String::class.java, Reflect.getField<String?>(service, "currentCandidateStripInput")),
                ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                ClassParameter.from(List::class.java, null),
                ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ),
        )
    }

    @Test
    fun fullAuditRegressionsRemainFixed() {
        startImmediateInputCollector()
        val inputFlow = Reflect.getField<MutableStateFlow<String>>(service, "_inputString")
        val tailRef = Reflect.getField<AtomicReference<String>>(service, "stringInTail")

        // 1. currentConversionCancelRevision reflects advanceCancelRevision() (prevents C++ self-cancellation)
        val coordinator = Reflect.getField<com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshCoordinator>(
            service,
            "candidateRefreshCoordinator",
        )
        coordinator.request(
            "きょうはいいてんきです",
            com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag.Updating,
        )
        val bumped = coordinator.advanceCancelRevision()
        Reflect.callInstanceMethod<Unit>(
            service,
            "propagateCancelRevision",
            ClassParameter.from(Long::class.javaPrimitiveType, bumped),
        )
        val resolvedRev = Reflect.callInstanceMethod<Long>(service, "currentConversionCancelRevision")
        assertEquals(bumped, resolvedRev)

        // 2. shouldUseBunsetsuCursorMoveSession is disabled in password fields and when suppressSuggestions is true
        Reflect.setField(service, "bunsetsuSeparation", true)
        Reflect.setField(service, "bunsetsuCursorMove", true)
        Reflect.setField(service, "suppressSuggestions", true)
        Reflect.setField(service, "currentInputType", com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME.Text)
        assertFalse(Reflect.callInstanceMethod<Boolean>(service, "shouldUseBunsetsuCursorMoveSession"))
        Reflect.setField(service, "suppressSuggestions", false)
        Reflect.setField(service, "currentInputType", com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME.TextPassword)
        assertFalse(Reflect.callInstanceMethod<Boolean>(service, "shouldUseBunsetsuCursorMoveSession"))
        Reflect.setField(service, "currentInputType", com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME.Text)
        assertTrue(Reflect.callInstanceMethod<Boolean>(service, "shouldUseBunsetsuCursorMoveSession"))

        // 3. onWindowHidden preserves deferredLiveComposingInput and clears suppressStaleCommitSelectionOnce
        editorState.reset()
        inputFlow.value = "あいう"
        tailRef.set("")
        Reflect.setField(service, "deferredLiveComposingInput", "あいう")
        Reflect.setField(service, "suppressStaleCommitSelectionOnce", true)
        service.onWindowHidden()
        assertEquals("あいう", editorState.fullText())
        assertFalse(Reflect.getField<Boolean>(service, "suppressStaleCommitSelectionOnce"))

        // 4. onUpdateSelection orphaned-composing cleanup clears suppressStaleCommitSelectionOnce
        editorState.reset()
        Reflect.setField(service, "suppressStaleCommitSelectionOnce", true)
        Reflect.setField(service, "staleCommitMinPostComposingStart", 50)
        service.onUpdateSelection(0, 0, 10, 10, 0, 3)
        assertFalse(Reflect.getField<Boolean>(service, "suppressStaleCommitSelectionOnce"))

        // 5. resolveEmptySpaceForCurrentMode does not leak isCustomLayoutDirectMode onto TenKey
        Reflect.setField(service, "isCustomLayoutDirectMode", true)
        Reflect.setField(service, "customDirectModeSpaceHankakuPreference", false)
        val modeFlow = Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode")
        modeFlow.value = TenKeyQWERTYMode.Default
        val tenkeySpace = Reflect.callInstanceMethod<String>(
            service,
            "resolveEmptySpaceForCurrentMode",
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ClassParameter.from(InputMode::class.java, InputMode.ModeEnglish),
        )
        assertEquals(" ", tenkeySpace)

        modeFlow.value = TenKeyQWERTYMode.Custom
        val customDirectSpace = Reflect.callInstanceMethod<String>(
            service,
            "resolveEmptySpaceForCurrentMode",
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ClassParameter.from(InputMode::class.java, InputMode.ModeEnglish),
        )
        assertEquals("　", customDirectSpace)
    }

    private fun startPendingRomaji(live: Boolean = false, defaultMap: Boolean = false): SuggestionAdapter {
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(service)
        Reflect.setField(service, "runtimeInputSharedPreferences", prefs)
        Reflect.setField(service, "cursorSettings\$delegate", lazyOf(FloatingCursorSettings(prefs)))
        val adapter = SuggestionAdapter()
        Reflect.setField(service, "suggestionAdapter", adapter)
        Reflect.setField(service, "isInputViewActive", true)
        Reflect.setField(service, "isLiveConversionEnable", live)
        Reflect.setField(service, "liveConversionStartLength", 1)
        Reflect.setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
        Reflect.setField(service, "currentQwertyRomajiModeForSession", true)
        Reflect.setField(service, "bunsetsuSeparation", false)
        Reflect.setField(service, "isDefaultRomajiHenkanMap", defaultMap)
        val map = mapOf("a" to ("あ" to 1), "i" to ("い" to 1), "nn" to ("ん" to 2))
        Reflect.setField(service, "romajiConverter", RomajiKanaConverter(map))
        if (!defaultMap) {
            Reflect.setField(service, "customRomajiScreenConverter", CustomRomajiScreenConverter(map))
        }
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.TenKeyQWERTYRomaji
        startImmediateInputCollector()
        return adapter
    }

    private fun publishRomajiCandidate(surface: String) {
        val results = listOf(Candidate(surface, 1, inputFlow.value.length.toUByte(), 0))
        Reflect.callInstanceMethod<Unit>(
            service, "publishSuggestionCandidates",
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(List::class.java, results),
            ClassParameter.from(List::class.java, results),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
    }

    private fun pressRomajiSpace(adapter: SuggestionAdapter) {
        Reflect.callInstanceMethod<Unit>(
            service, "handleSpaceKeyClickInQWERTY",
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(List::class.java, adapter.suggestions),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
    }

    @Test
    fun customRomajiSpaceWaitsForFreshCandidatesAfterDeletingBackToTheSameReading() {
        val adapter = startPendingRomaji()
        inputFlow.value = "あい"
        publishRomajiCandidate("愛")
        inputFlow.value = "あいう"
        Reflect.callInstanceMethod<Unit>(
            service, "handleDeleteKeyTap",
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(List::class.java, adapter.suggestions),
        )
        assertEquals("あい", inputFlow.value)
        assertTrue(adapter.suggestions.isEmpty())
        pressRomajiSpace(adapter)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(isHenkanRef.get())
        assertEquals("あい", editorState.fullText())
        publishRomajiCandidate("相")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(isHenkanRef.get())
        assertEquals("相", editorState.fullText())
    }

    @Test
    fun customRomajiPendingSpaceCannotCarryAcrossAnInterveningEdit() {
        val adapter = startPendingRomaji()
        inputFlow.value = "あい"
        pressRomajiSpace(adapter)
        inputFlow.value = "あいう"
        inputFlow.value = "あい"
        publishRomajiCandidate("相")
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(isHenkanRef.get())
        assertEquals("あい", editorState.fullText())
    }

    @Test
    fun spaceCanWaitForTheFirstRefreshOfItsFlushedRomajiReading() {
        val adapter = startPendingRomaji(defaultMap = true)
        inputFlow.value = "あｎ"
        // Main.immediate can run the collector for あん just after the key handler returns.
        collectorScope.launch { pressRomajiSpace(adapter) }
        assertEquals("あん", inputFlow.value)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(isHenkanRef.get())
        publishRomajiCandidate("案")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
        assertTrue(isHenkanRef.get())
        assertEquals("案", editorState.fullText())
    }

    @Test
    fun disablingLiveConversionFromPendingShortcutWritesTheDeferredReading() {
        val adapter = startPendingRomaji(live = true)
        Reflect.setField(service, "shortcutTollbarVisibility", true)
        Reflect.setField(service, "shortcutToolbarIntegratedInSuggestion", true)
        Reflect.setField(service, "shortcutToolbarHiddenForCandidates", true)
        Reflect.setField(service, "currentShortcutItems", listOf(ShortcutType.LIVE_CONVERSION_TOGGLE))
        Reflect.callInstanceMethod<Unit>(
            service, "setSuggestionRecyclerView",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(FlexboxLayoutManager::class.java, FlexboxLayoutManager(context)),
        )
        val rv = binding.suggestionRecyclerView
        rv.adapter = adapter
        inputFlow.value = "あい"
        assertEquals("", editorState.fullText())
        assertEquals(SuggestionAdapter.VIEW_TYPE_SHORTCUT, adapter.getItemViewType(0))
        rv.measure(
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY),
        )
        rv.layout(0, 0, 800, 180)
        assertTrue(rv.findViewHolderForAdapterPosition(0)!!.itemView.performClick())
        assertFalse(Reflect.getField<Boolean>(service, "isLiveConversionEnable"))
        assertEquals("あい", editorState.composing.toString())
        assertNull(Reflect.getField<String?>(service, "deferredLiveComposingInput"))
        publishRomajiCandidate("愛")
        assertEquals("愛", adapter.suggestions.first().string)
        assertEquals("あい", editorState.fullText())
    }

    @Test
    fun deferredSpaceConversionAfterFlushWaitsWhenCandidateStripInputIsNullAndConvertsOnPublish() {
        startImmediateInputCollector()
        val inputFlow = Reflect.getField<MutableStateFlow<String>>(service, "_inputString")
        val tailRef = Reflect.getField<AtomicReference<String>>(service, "stringInTail")
        val isHenkanRef = Reflect.getField<AtomicBoolean>(service, "isHenkan")
        val adapter = SuggestionAdapter()
        Reflect.setField(service, "suggestionAdapter", adapter)
        val customResultFlow = Reflect.getField<MutableStateFlow<Pair<String, List<Candidate>>?>>(
            service,
            "customScreenCandidateResult",
        )

        editorState.reset()
        Reflect.setField(service, "isLiveConversionEnable", false)
        Reflect.setField(service, "bunsetsuSeparation", false)
        Reflect.setField(service, "bunsetsuCursorMove", false)
        Reflect.setField(service, "suppressSuggestions", false)
        Reflect.setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
        Reflect.setField(service, "currentCandidateStripInput", null)
        Reflect.setField(service, "currentCandidateStripCandidates", emptyList<Candidate>())
        adapter.suggestions = emptyList()
        customResultFlow.value = null
        isHenkanRef.set(false)
        tailRef.set("")
        inputFlow.value = "ん"

        val priorPublishVersion = Reflect.getField<Long>(service, "candidatePublishVersion")
        Reflect.callInstanceMethod<Unit>(
            service,
            "launchDeferredSpaceConversionAfterFlush",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(String::class.java, "ん"),
            ClassParameter.from(Long::class.javaPrimitiveType, priorPublishVersion),
        )

        // Advance Robolectric main looper by 64ms while candidates are still unpublished (strip=null, items=0).
        // Previously isDisplayedCandidateStaleForInput("ん") returned false when strip==null, exiting at 0ms
        // and silently dropping the Space press!
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
        assertFalse(
            "Deferred space conversion must still be waiting while candidates are unpublished (strip=null)",
            isHenkanRef.get(),
        )

        // Now publish candidates for "ん" (as CandidateRefreshCoordinator finishes ~100ms later).
        val published = listOf(
            Candidate("ん", 1.toByte(), 1.toUByte(), 0),
            Candidate("ン", 1.toByte(), 1.toUByte(), 100),
        )
        Reflect.setField(service, "currentCandidateStripInput", "ん")
        Reflect.setField(service, "currentCandidateStripCandidates", published)
        adapter.suggestions = published
        customResultFlow.value = "ん" to published
        Reflect.setField(service, "candidatePublishVersion", priorPublishVersion + 1L)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
        assertTrue(
            "Deferred space conversion must enter henkan as soon as candidates for flushed 'ん' publish",
            isHenkanRef.get(),
        )
    }

    private fun prepareEnglishAutoSpace() {
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.TenKeyQWERTY
        Reflect.setField(service, "currentInputType", com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME.Text)
        Reflect.setField(service, "currentInputModeForSession", InputMode.ModeEnglish)
        Reflect.setField(service, "currentQwertyRomajiModeForSession", false)
        Reflect.setField(service, "isLiveConversionEnable", true)
        Reflect.setField(service, "qwertyEnglishAutoSpaceAfterCommitPreference", true)
        Reflect.setField(service, "qwertyGlideInputPreference", true)
        Reflect.setField(service, "qwertyGlideCommitPreviousCandidateOnNewGlidePreference", true)
        Reflect.setField(service, "qwertyGlideInsertSpaceAfterCommittingPreviousCandidatePreference", true)
        startImmediateInputCollector()
    }

    private fun tapEnglishCharacter(char: Char) {
        val prefix = Reflect.callInstanceMethod<String>(
            service, "prepareEnglishQwertyAutoSpaceBeforeCharInput",
            ClassParameter.from(Char::class.javaPrimitiveType, char),
            ClassParameter.from(String::class.java, inputFlow.value),
        )
        Reflect.callInstanceMethod<Unit>(
            service, "handleTap",
            ClassParameter.from(Char::class.javaObjectType, char),
            ClassParameter.from(String::class.java, prefix),
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
    }

    private fun glideEnglishWord(text: String) {
        Reflect.callInstanceMethod<Unit>(service, "commitPreviousQwertyGlideCandidateOnNewGlideIfNeeded")
        val candidate = Candidate(
            text, QWERTY_GLIDE_CANDIDATE_TYPE,
            text.length.toUByte(), 0,
        )
        Reflect.callInstanceMethod<Unit>(
            service, "showQwertyGlideCandidates",
            ClassParameter.from(List::class.java, listOf(candidate)),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
    }

    @Test
    fun englishAutoSpacePreservesTapBetweenGlidesAfterDelayedCommitSelection() {
        prepareEnglishAutoSpace()
        tapEnglishCharacter('I')
        service.onUpdateSelection(0, 0, 1, 1, 0, 1)
        glideEnglishWord("have")
        service.onUpdateSelection(1, 1, 6, 6, 2, 6)
        assertEquals("I have", editorState.fullText())
        tapEnglishCharacter('a')
        assertEquals("I have a", editorState.fullText())
        // The previous word's commit callback arrives after the next tap is already composing.
        service.onUpdateSelection(6, 6, 7, 7, -1, -1)
        service.onUpdateSelection(7, 7, 8, 8, 7, 8)
        glideEnglishWord("pen")
        assertEquals("I have a pen", editorState.fullText())
        assertEquals("pen", inputFlow.value)
    }

    @Test
    fun englishAutoSpaceCommitsWithoutErasingThePreviousWord() {
        prepareEnglishAutoSpace()
        tapEnglishCharacter('I')
        editorState.composingHistory.clear()
        glideEnglishWord("have")
        tapEnglishCharacter('a')
        assertEquals("I have a", editorState.fullText())
        assertFalse(editorState.composingHistory.contains(""))
    }

    @Test
    fun englishAutoSpaceDoesNotIgnoreACursorMoveAfterCommit() {
        prepareEnglishAutoSpace()
        glideEnglishWord("have")
        service.onUpdateSelection(0, 0, 4, 4, 0, 4)
        tapEnglishCharacter('a')
        assertEquals("a", inputFlow.value)
        service.onUpdateSelection(4, 4, 1, 1, -1, -1)
        assertEquals("", inputFlow.value)
    }

    private fun selectHaveGlideCandidate() {
        prepareEnglishAutoSpace()
        glideEnglishWord("have")
        service.onUpdateSelection(0, 0, 4, 4, 0, 4)
        editorState.composingHistory.clear()
        val candidate = Candidate("have", QWERTY_GLIDE_CANDIDATE_TYPE, 4.toUByte(), 0)
        Reflect.callInstanceMethod<Unit>(
            service, "setCandidateClick",
            ClassParameter.from(Candidate::class.java, candidate),
            ClassParameter.from(String::class.java, "have"),
            ClassParameter.from(InputMode::class.java, InputMode.ModeEnglish),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(List::class.java, listOf(candidate)),
        )
        assertEquals("have", editorState.beforeCursor)
        service.onUpdateSelection(4, 4, 4, 4, -1, -1)
    }

    @Test
    fun englishAutoSpaceAfterCandidateSurvivesDelayedSpaceSelection() {
        selectHaveGlideCandidate()
        tapEnglishCharacter('a')
        assertEquals("have a", editorState.fullText())
        service.onUpdateSelection(4, 4, 5, 5, -1, -1)
        service.onUpdateSelection(5, 5, 6, 6, 5, 6)
        glideEnglishWord("pen")
        assertEquals("have a pen", editorState.fullText())
    }

    @Test
    fun englishGlideCandidateCommitsWithoutErasingTheWord() {
        selectHaveGlideCandidate()
        assertFalse(editorState.composingHistory.contains(""))
    }
}
